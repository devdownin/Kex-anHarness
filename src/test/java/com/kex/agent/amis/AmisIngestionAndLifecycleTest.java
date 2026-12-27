// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.kex.agent.amis.AmisModels.AlertInstance;
import com.kex.agent.amis.AmisModels.AlertStatus;
import com.kex.agent.amis.AmisModels.EventOrigin;
import com.kex.agent.amis.AmisModels.FormatType;
import com.kex.agent.amis.AmisModels.HealthState;
import com.kex.agent.amis.AmisModels.MappingConfidence;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.NotificationStatus;
import com.kex.agent.amis.AmisModels.ParseResult;
import com.kex.agent.amis.AmisModels.ParseStatus;
import com.kex.agent.amis.AmisModels.ParserSupportResult;
import com.kex.agent.amis.AmisModels.QuarantineItem;
import com.kex.agent.amis.AmisModels.QuarantineReason;
import com.kex.agent.amis.AmisModels.QuarantineStatus;
import com.kex.agent.amis.AmisModels.RawStoragePolicy;
import com.kex.agent.amis.AmisModels.Severity;
import com.kex.agent.amis.AmisModels.SourceType;
import com.kex.agent.tools.ToolOutputScrubber;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests unitaires et d'acceptation Lots 1 & 2 AMIS v3.0 ({@code docs/ARGOS-SUPERVISION-AMIS.md}
 * §20.1–§20.4) : multi-tenant, SSRF, double clé, HMAC anti-rejeu, gzip zip-bomb, profondeur JSON,
 * masquage/AES-GCM, Go zero {@code endsAt}, overflow en 202, Watchdog, {@code external_labels},
 * garde anti-désordre, ambiguïté de parseurs, quarantaine et chaîne d'audit.
 */
class AmisIngestionAndLifecycleTest {

    private static final Instant T0 = Instant.parse("2026-12-27T05:00:00Z");

    private AtomicReference<Instant> now;
    private Clock mutableClock;
    private ObjectMapper mapper;
    private AmisProperties props;
    private InMemoryAmisStore store;
    private SimpleMeterRegistry meters;
    private AmisMetrics metrics;
    private AmisEndpointValidator validator;
    private AmisSecretStore secretStore;
    private AmisAuditService audit;
    private SourceRegistryService registry;
    private ParserRegistry parserRegistry;
    private CanonicalNormalizer normalizer;
    private AlertLifecycleService lifecycle;
    private WebhookIngestionService ingestion;

    @BeforeEach
    void setUp() {
        now = new AtomicReference<>(T0);
        mutableClock = new Clock() {
            @Override
            public ZoneOffset getZone() { return ZoneOffset.UTC; }

            @Override
            public Clock withZone(java.time.ZoneId zone) { return this; }

            @Override
            public Instant instant() { return now.get(); }
        };
        mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        byte[] keyBytes = new byte[32];
        new SecureRandom().nextBytes(keyBytes);
        String encKey = Base64.getEncoder().encodeToString(keyBytes);
        props = new AmisProperties(true, 16_384, 4, 32, 4096, 100,
                Duration.ofMinutes(5), Duration.ofDays(7), 5, 64,
                Duration.ofMinutes(5), false, List.of(), encKey);
        store = new InMemoryAmisStore();
        meters = new SimpleMeterRegistry();
        metrics = new AmisMetrics(meters);
        validator = new AmisEndpointValidator(props, host -> switch (host) {
            case "prom.public.example" -> new InetAddress[] { InetAddress.getByName("93.184.216.34") };
            case "metadata.internal" -> new InetAddress[] { InetAddress.getByName("169.254.169.254") };
            case "localhost" -> new InetAddress[] { InetAddress.getByName("127.0.0.1") };
            default -> new InetAddress[] { InetAddress.getByName("10.0.0.5") };
        });
        secretStore = new AmisSecretStore(props, mutableClock);
        audit = new AmisAuditService(store, mutableClock);
        registry = new SourceRegistryService(store, validator, secretStore, audit, metrics, props, mutableClock);
        parserRegistry = new ParserRegistry(List.of(new AlertmanagerV4Parser(), new GenericAlertParser()));
        normalizer = new CanonicalNormalizer(props, new ToolOutputScrubber());
        lifecycle = new AlertLifecycleService(store, parserRegistry, normalizer, registry, audit, metrics, mutableClock);
        ingestion = new WebhookIngestionService(store, secretStore, registry, lifecycle, audit, metrics,
                new ToolOutputScrubber(), props, mapper, mutableClock);
    }

    @Test
    void validation_source_ssrf_et_contrainte_stale_after() {
        assertThatThrownBy(() -> validator.validate("http://prom.public.example"))
                .isInstanceOf(AmisEndpointValidator.SecurityException.class);
        assertThatThrownBy(() -> validator.validate("https://metadata.internal"))
                .isInstanceOf(AmisEndpointValidator.SecurityException.class);
        assertThatThrownBy(() -> validator.validate("https://localhost:9090"))
                .isInstanceOf(AmisEndpointValidator.SecurityException.class);
        assertThatThrownBy(() -> validator.validate("https://user:pass@prom.public.example"))
                .isInstanceOf(AmisEndpointValidator.SecurityException.class);
        assertThat(validator.validate("https://prom.public.example").getHost()).isEqualTo("prom.public.example");

        // staleAfter < 2 * expectedRepeatInterval refusé (§4.2)
        assertThatThrownBy(() -> registry.create("tenant-a", "admin",
                alertmanagerCmd("am-bad", RawStoragePolicy.SCRUBBED_BEFORE_STORE,
                        Duration.ofHours(4), Duration.ofHours(6), null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("staleAfter");
    }

    @Test
    void rotation_double_cle_sans_coupure_et_401_uniforme() {
        var created = registry.create("tenant-a", "admin",
                alertmanagerCmd("am-prod", RawStoragePolicy.SCRUBBED_BEFORE_STORE,
                        Duration.ofHours(4), Duration.ofHours(12), null, null));
        String ep = created.source().webhookEndpointId();
        assertThat(ep).hasSizeGreaterThanOrEqualTo(32);

        String payload = """
                {"version":"4","status":"firing","receiver":"ops","alerts":[
                  {"status":"firing","labels":{"alertname":"DiskFull","severity":"critical"},
                   "startsAt":"2026-12-27T05:00:00Z","endsAt":"0001-01-01T00:00:00Z"}]}""";

        // 401 uniforme : endpoint inconnu vs mauvais secret
        var unknownEp = post(ep + "x", "Bearer " + created.issuedWebhookSecret(), payload);
        var badSecret = post(ep, "Bearer wrong-token", payload);
        assertThat(unknownEp.httpStatus()).isEqualTo(401);
        assertThat(badSecret.httpStatus()).isEqualTo(401);
        assertThat(unknownEp.errorCode()).isEqualTo(badSecret.errorCode());
        assertThat(unknownEp.detail()).isEqualTo(badSecret.detail());

        // Rotation double clé : primaire et secondaire passent toutes deux
        var rotated = registry.startSecretRotation("tenant-a", "admin", created.source().id(), null, "rotation 90j");
        assertThat(post(ep, "Bearer " + created.issuedWebhookSecret(), payload).httpStatus()).isEqualTo(202);
        assertThat(post(ep, "Bearer " + rotated.issuedSecret(), payload).httpStatus()).isEqualTo(202);

        var done = registry.completeSecretRotation("tenant-a", "admin", created.source().id(), "terminé");
        assertThat(done.secondaryUsed()).isTrue();
        assertThat(done.warning()).isNull();
        // L'ancienne clé est révoquée, la nouvelle fonctionne
        assertThat(post(ep, "Bearer " + created.issuedWebhookSecret(), payload).httpStatus()).isEqualTo(401);
        assertThat(post(ep, "Bearer " + rotated.issuedSecret(), payload).httpStatus()).isEqualTo(202);

        // Si une rotation est clôturée sans usage de la secondaire, un avertissement explicite est émis
        registry.startSecretRotation("tenant-a", "admin", created.source().id(), null, "test");
        var unused = registry.completeSecretRotation("tenant-a", "admin", created.source().id(), "force");
        assertThat(unused.secondaryUsed()).isFalse();
        assertThat(unused.warning()).contains("jamais été utilisée");
    }

    @Test
    void alertmanager_v4_ends_at_zero_go_lot_mixte_overflow_202_et_scrubbing_url() {
        var created = registry.create("tenant-a", "admin",
                alertmanagerCmd("am-prod", RawStoragePolicy.SCRUBBED_BEFORE_STORE,
                        Duration.ofHours(4), Duration.ofHours(12), "Watchdog", Duration.ofMinutes(1)));
        String ep = created.source().webhookEndpointId();
        String auth = "Bearer " + created.issuedWebhookSecret();

        // Lot de 6 alertes (plafond 4) : 1 valide, 1 sans alertname, 1 Watchdog, 1 sévérité inconnue + 2 overflow
        String payload = """
                {
                  "version": "4",
                  "status": "firing",
                  "receiver": "argos-critical",
                  "truncatedAlerts": 3,
                  "customVendorField": "keep-me",
                  "alerts": [
                    {
                      "status": "firing",
                      "labels": {"alertname": "KafkaConsumerLag", "severity": "warning", "app": "payment", "topic": "demo.orders"},
                      "annotations": {"summary": "Lag élevé"},
                      "startsAt": "2026-12-27T05:00:00Z",
                      "endsAt": "0001-01-01T00:00:00Z",
                      "generatorURL": "https://prom.internal/graph?token=supersecret123456&expr=lag",
                      "fingerprint": "fp-1"
                    },
                    {
                      "status": "firing",
                      "labels": {"severity": "critical"},
                      "startsAt": "2026-12-27T05:00:00Z"
                    },
                    {
                      "status": "firing",
                      "labels": {"alertname": "Watchdog"},
                      "startsAt": "2026-12-27T05:00:00Z"
                    },
                    {
                      "status": "firing",
                      "labels": {"alertname": "WeirdAlert", "severity": "banane"},
                      "startsAt": "2026-12-27T05:00:00Z",
                      "endsAt": "0001-01-01T00:00:00Z"
                    },
                    {"status": "firing", "labels": {"alertname": "Overflow1"}, "startsAt": "2026-12-27T05:00:00Z"},
                    {"status": "firing", "labels": {"alertname": "Overflow2"}, "startsAt": "2026-12-27T05:00:00Z"}
                  ]
                }""";

        var outcome = post(ep, auth, payload);
        assertThat(outcome.httpStatus()).isEqualTo(202);
        assertThat(outcome.truncatedBySender()).isEqualTo(3);
        assertThat(outcome.overflowCount()).isEqualTo(2);

        // Le secret d'URL n'existe nulle part dans le brut stocké ni dans l'événement
        var storedNotif = store.findNotification("tenant-a", outcome.notificationId()).orElseThrow();
        assertThat(storedNotif.storedPayload()).doesNotContain("supersecret123456");
        assertThat(storedNotif.status()).isEqualTo(NotificationStatus.PARTIAL);
        assertThat(storedNotif.detectedFormat()).isEqualTo(FormatType.PROMETHEUS_ALERTMANAGER_CUSTOM);

        // 2 instances métier créées (Watchdog consommé, pas promu en alerte métier)
        List<AlertInstance> instances = store.listAlertInstances("tenant-a", null, null, null, 20);
        assertThat(instances).hasSize(2);

        AlertInstance lag = instances.stream().filter(i -> i.alertName().equals("KafkaConsumerLag")).findFirst().orElseThrow();
        assertThat(lag.endsAt()).isNull(); // 0001-01-01T00:00:00Z -> null
        assertThat(lag.severityNormalized()).isEqualTo(Severity.WARNING);
        assertThat(lag.resource().application()).isEqualTo("payment");
        assertThat(lag.resource().topic()).isEqualTo("demo.orders");
        assertThat(lag.resource().mappingConfidence()).isEqualTo(MappingConfidence.EXACT);
        assertThat(lag.instanceSeq()).isEqualTo(1L);

        AlertInstance weird = instances.stream().filter(i -> i.alertName().equals("WeirdAlert")).findFirst().orElseThrow();
        assertThat(weird.severityNormalized()).isEqualTo(Severity.UNKNOWN); // jamais INFO

        // 2 éléments de quarantaine : MISSING_REQUIRED_FIELD + ALERT_OVERFLOW
        List<QuarantineItem> quarantined = store.listQuarantine("tenant-a", QuarantineStatus.OPEN, null, 20);
        assertThat(quarantined).extracting(QuarantineItem::reason)
                .containsExactlyInAnyOrder(QuarantineReason.MISSING_REQUIRED_FIELD, QuarantineReason.ALERT_OVERFLOW);

        // Watchdog a bien mis à jour lastWatchdogAt ; puis expiration -> DEGRADED -> DOWN
        assertThat(registry.health("tenant-a", created.source().id()).orElseThrow().lastWatchdogAt()).isEqualTo(T0);
        now.set(T0.plus(Duration.ofMinutes(3)));
        var degraded = registry.evaluateWatchdog(created.source());
        assertThat(degraded).isPresent();
        assertThat(degraded.get().currentState()).isEqualTo(HealthState.DEGRADED);
        now.set(T0.plus(Duration.ofMinutes(5)));
        var down = registry.evaluateWatchdog(created.source());
        assertThat(down).isPresent();
        assertThat(down.get().currentState()).isEqualTo(HealthState.DOWN);

        // Compteurs Micrometer
        assertThat(meters.get("argos.amis.webhook.truncated.alerts").counter().count()).isEqualTo(3.0);
        assertThat(meters.get("argos.amis.webhook.overflow.alerts").counter().count()).isEqualTo(2.0);
    }

    @Test
    void garde_anti_desordre_et_cle_canonique_push_pull_avec_external_labels() {
        var prom = registry.create("tenant-a", "admin", new SourceRegistryService.CreateSourceCommand(
                "prom-paris", "Prometheus Paris", SourceType.PROMETHEUS, "https://prom.public.example",
                null, "PRODUCTION", "PARIS", true, RawStoragePolicy.SCRUBBED_BEFORE_STORE,
                null, null, null, null, Map.of("cluster", "kafka-prod", "prometheus_replica", "r0"),
                List.of("pod_uid"), Map.of(), null, null, null,
                Duration.ofHours(4), Duration.ofHours(12), null, null, null, null, null, null, List.of(), null));
        var am = registry.create("tenant-a", "admin", new SourceRegistryService.CreateSourceCommand(
                "am-paris", "Alertmanager Paris", SourceType.ALERTMANAGER, null,
                prom.source().id(), "PRODUCTION", "PARIS", true, RawStoragePolicy.SCRUBBED_BEFORE_STORE,
                null, null, null, "paris-ha", Map.of(), List.of("pod_uid"), Map.of(), null, null, null,
                Duration.ofHours(4), Duration.ofHours(12), null, null, null, null, null, null, List.of(), null));

        // Clé canonique Push (avec external_labels) == Clé canonique Pull (sans external_labels)
        String pushKey = CanonicalNormalizer.computeCanonicalKey("tenant-a", "paris-ha", "HighLag",
                Map.of("alertname", "HighLag", "topic", "orders", "cluster", "kafka-prod", "pod_uid", "abc"),
                List.of("pod_uid"), Map.of("cluster", "kafka-prod"), EventOrigin.ALERTMANAGER_PUSH);
        String pullKey = CanonicalNormalizer.computeCanonicalKey("tenant-a", "paris-ha", "HighLag",
                Map.of("alertname", "HighLag", "topic", "orders", "pod_uid", "xyz"),
                List.of("pod_uid"), Map.of("cluster", "kafka-prod"), EventOrigin.PROMETHEUS_PULL);
        assertThat(pushKey).isEqualTo(pullKey);

        String ep = am.source().webhookEndpointId();
        String auth = "Bearer " + am.issuedWebhookSecret();

        // 1. FIRING à T0 -> seq 1
        post(ep, auth, alertJson("firing", "2026-12-27T05:00:00Z", "0001-01-01T00:00:00Z", "p1"));
        // 2. RESOLVED à T0 + 5m -> seq 2
        now.set(T0.plusSeconds(300));
        post(ep, auth, alertJson("resolved", "2026-12-27T05:00:00Z", "2026-12-27T05:05:00Z", "p1"));
        // 3. Répétition FIRING retardée (startsAt = T0 <= lastEndsAt T0+5m) -> ignorée (LATE_DUPLICATE)
        now.set(T0.plusSeconds(360));
        post(ep, auth, alertJson("firing", "2026-12-27T05:00:00Z", "0001-01-01T00:00:00Z", "p2"));

        AlertInstance afterLate = store.listAlertInstances("tenant-a", null, null, null, 10).get(0);
        assertThat(afterLate.status()).isEqualTo(AlertStatus.RESOLVED);
        assertThat(afterLate.instanceSeq()).isEqualTo(2L);
        String firstCycle = afterLate.cycleId();

        // 4. Nouveau cycle légitime (startsAt = T0+10m > lastEndsAt T0+5m) -> seq 3, nouveau cycleId
        now.set(T0.plusSeconds(600));
        post(ep, auth, alertJson("firing", "2026-12-27T05:10:00Z", "0001-01-01T00:00:00Z", "p3"));
        AlertInstance reopened = store.listAlertInstances("tenant-a", null, null, null, 10).get(0);
        assertThat(reopened.status()).isEqualTo(AlertStatus.FIRING);
        assertThat(reopened.instanceSeq()).isEqualTo(3L);
        assertThat(reopened.cycleId()).isNotEqualTo(firstCycle);
        assertThat(store.listTransitions("tenant-a", reopened.id())).hasSize(3);

        // 5. Expiration stale_after (12h) sans nouvelle observation -> STALE (jamais RESOLVED)
        now.set(T0.plus(Duration.ofHours(14)));
        List<AlertInstance> staled = lifecycle.evaluateStaleInstances(am.source());
        assertThat(staled).hasSize(1);
        assertThat(staled.get(0).status()).isEqualTo(AlertStatus.STALE);
    }

    @Test
    void securite_rejets_gzip_zipbomb_profondeur_json_hmac_et_encrypted_raw() throws Exception {
        var created = registry.create("tenant-sec", "admin", new SourceRegistryService.CreateSourceCommand(
                "wh-sec", "Webhook générique chiffré", SourceType.WEBHOOK_GENERIC, null, null,
                "PRODUCTION", null, true, RawStoragePolicy.ENCRYPTED_RAW,
                null, null, null, null, Map.of(), List.of(), Map.of(), null, null, null,
                Duration.ofHours(4), Duration.ofHours(12), null, null, 16_384, 50, null, null, List.of(), null));
        String ep = created.source().webhookEndpointId();
        String secret = created.issuedWebhookSecret();

        // 415 Content-Type invalide
        var wrongCt = ingestion.ingest(new WebhookIngestionService.InboundRequest(
                ep, "Bearer " + secret, null, null, "text/plain", null, "10.1.1.1", "{}".getBytes()));
        assertThat(wrongCt.httpStatus()).isEqualTo(415);

        // 413 zip bomb gzip (> 16 KiB décompressé) + registre de rejets sans corps
        byte[] bomb = gzip(("{\"x\":\"" + "A".repeat(25_000) + "\"}").getBytes(StandardCharsets.UTF_8));
        var zipBomb = ingestion.ingest(new WebhookIngestionService.InboundRequest(
                ep, "Bearer " + secret, null, null, "application/json", "gzip", "10.1.1.1", bomb));
        assertThat(zipBomb.httpStatus()).isEqualTo(413);

        // 400 profondeur JSON > 32 + registre de rejets
        String deep = "[".repeat(40) + "1" + "]".repeat(40);
        var tooDeep = post(ep, "Bearer " + secret, deep);
        assertThat(tooDeep.httpStatus()).isEqualTo(400);
        assertThat(store.listRejections("tenant-sec", 10)).hasSize(2);

        // HMAC-SHA256 avec anti-rejeu exact + stockage chiffré AES-256-GCM
        String genericBody = """
                {"alertName":"QueueStuck","status":"firing","severity":"high","secretNote":"token=rawsecret999"}""";
        byte[] bodyBytes = genericBody.getBytes(StandardCharsets.UTF_8);
        String ts = String.valueOf(T0.getEpochSecond());
        String sig = "sha256=" + hmacHex(secret, ts + "." + genericBody);

        var okHmac = ingestion.ingest(new WebhookIngestionService.InboundRequest(
                ep, null, ts, sig, "application/json", null, "10.1.1.1", bodyBytes));
        assertThat(okHmac.httpStatus()).isEqualTo(202);

        // Rejeu exact de la même signature -> 401
        var replayed = ingestion.ingest(new WebhookIngestionService.InboundRequest(
                ep, null, ts, sig, "application/json", null, "10.1.1.1", bodyBytes));
        assertThat(replayed.httpStatus()).isEqualTo(401);

        // Au repos le payload est chiffré ; sa lecture exige un motif et est auditée
        var notif = store.findNotification("tenant-sec", okHmac.notificationId()).orElseThrow();
        assertThat(notif.storedPayload()).startsWith("enc:v1:");
        assertThat(notif.storedPayload()).doesNotContain("rawsecret999");

        assertThatThrownBy(() -> ingestion.readRawPayload("tenant-sec", "reader1", notif.id(), ""))
                .isInstanceOf(IllegalArgumentException.class);
        String decrypted = ingestion.readRawPayload("tenant-sec", "reader1", notif.id(), "investigation #42");
        assertThat(decrypted).contains("rawsecret999");
        assertThat(audit.verifyIntegrity("tenant-sec").valid()).isTrue();
    }

    @Test
    void format_inconnu_structure_hash_identique_et_ambiguite_parseurs() {
        var created = registry.create("tenant-a", "admin",
                alertmanagerCmd("am-unk", RawStoragePolicy.SCRUBBED_BEFORE_STORE,
                        Duration.ofHours(4), Duration.ofHours(12), null, null));
        String ep = created.source().webhookEndpointId();
        String auth = "Bearer " + created.issuedWebhookSecret();

        // Deux payloads inconnus de tailles de tableau différentes -> même structure_hash
        post(ep, auth, """
                {"vendor":"custom-x","items":[{"code":1,"msg":"a"}]}""");
        post(ep, auth, """
                {"vendor":"custom-x","items":[{"code":2,"msg":"b"},{"code":3,"msg":"c"}]}""");

        var groups = store.listUnknownFormatGroups("tenant-a");
        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).count()).isEqualTo(2L);

        // Ambiguïté entre deux parseurs de même priorité -> quarantaine AMBIGUOUS_PARSER
        AlertPayloadParser p1 = stubParser("p1", 50);
        AlertPayloadParser p2 = stubParser("p2", 50);
        ParserRegistry ambigReg = new ParserRegistry(List.of(p1, p2));
        JsonNode node = mapper.createObjectNode().put("foo", "bar");
        var res = ambigReg.resolve(node, created.source());
        assertThat(res.ambiguous()).isTrue();
        assertThat(res.parser()).isEmpty();

        // Isolation inter-tenant : tenant-b ne voit rien de tenant-a
        assertThat(store.listUnknownFormatGroups("tenant-b")).isEmpty();
        assertThat(store.listSources("tenant-b")).isEmpty();
    }

    private WebhookIngestionService.IngestionOutcome post(String endpointId, String auth, String json) {
        return ingestion.ingest(new WebhookIngestionService.InboundRequest(
                endpointId, auth, null, null, "application/json", null, "127.0.0.1",
                json.getBytes(StandardCharsets.UTF_8)));
    }

    private static SourceRegistryService.CreateSourceCommand alertmanagerCmd(
            String key, RawStoragePolicy policy, Duration repeat, Duration stale,
            String watchdog, Duration watchdogInterval) {
        return new SourceRegistryService.CreateSourceCommand(
                key, "Source " + key, SourceType.ALERTMANAGER, null, null,
                "PRODUCTION", "PARIS", true, policy, null, null, null, null,
                Map.of(), List.of("pod_uid"), Map.of(), null, null, null,
                repeat, stale, watchdog, watchdogInterval, 16_384, 4, null, null, List.of(), null);
    }

    private static String alertJson(String status, String startsAt, String endsAt, String podUid) {
        return """
                {"version":"4","status":"%s","receiver":"ops","alerts":[
                  {"status":"%s","labels":{"alertname":"HighLag","topic":"orders","cluster":"kafka-prod","pod_uid":"%s","severity":"critical"},
                   "startsAt":"%s","endsAt":"%s"}]}""".formatted(status, status, podUid, startsAt, endsAt);
    }

    private static byte[] gzip(byte[] data) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(data);
        }
        return out.toByteArray();
    }

    private static String hmacHex(String secret, String message) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
    }

    private static AlertPayloadParser stubParser(String id, int priority) {
        return new AlertPayloadParser() {
            @Override
            public String parserId() { return id; }

            @Override
            public String parserVersion() { return "1.0.0"; }

            @Override
            public int priority() { return priority; }

            @Override
            public FormatType formatType() { return FormatType.CUSTOM_DECLARED_FORMAT; }

            @Override
            public ParserSupportResult supports(JsonNode payload, MonitoringSource source) {
                return new ParserSupportResult(true, 0.9, List.of("stub"));
            }

            @Override
            public ParseResult parse(JsonNode payload, ParseContext context) {
                return new ParseResult(ParseStatus.SUCCESS, List.of(), List.of(), List.of());
            }
        };
    }
}
