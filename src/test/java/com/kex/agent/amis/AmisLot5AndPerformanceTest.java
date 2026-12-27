// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.kex.agent.amis.AmisModels.AlertEvent;
import com.kex.agent.amis.AmisModels.AlertEventType;
import com.kex.agent.amis.AmisModels.AlertPayload;
import com.kex.agent.amis.AmisModels.AlertStatus;
import com.kex.agent.amis.AmisModels.DeclarativeParserDefinition;
import com.kex.agent.amis.AmisModels.EventOrigin;
import com.kex.agent.amis.AmisModels.FieldMapping;
import com.kex.agent.amis.AmisModels.HealthState;
import com.kex.agent.amis.AmisModels.ParserLifecycleState;
import com.kex.agent.amis.AmisModels.Provenance;
import com.kex.agent.amis.AmisModels.QuarantineStatus;
import com.kex.agent.amis.AmisModels.RawStoragePolicy;
import com.kex.agent.amis.AmisModels.ReconciliationState;
import com.kex.agent.amis.AmisModels.ResourceRef;
import com.kex.agent.amis.AmisModels.Severity;
import com.kex.agent.amis.AmisModels.SourceRef;
import com.kex.agent.amis.AmisModels.SourceType;
import com.kex.agent.amis.AmisModels.SuppressionState;
import com.kex.agent.investigation.AlertIntake;
import com.kex.agent.investigation.FileInvestigationRepository;
import com.kex.agent.investigation.HypothesisEngine;
import com.kex.agent.investigation.Investigation;
import com.kex.agent.investigation.InvestigationBudget;
import com.kex.agent.investigation.InvestigationEngine;
import com.kex.agent.investigation.InvestigationRunner;
import com.kex.agent.requirement.PrometheusClient;
import com.kex.agent.tools.ToolOutputScrubber;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests d'intégration et de performance Option 1 (D1–D4) + AMIS v3.0 Lot 5 :
 * <ul>
 *   <li>D1 : cache des parseurs DSL compilés par {@code (id, updatedAt)} ;</li>
 *   <li>D2 : agrégats et lectures groupées sans N+1 ;</li>
 *   <li>D3 : verrouillage à bandes ({@code AlertLifecycleService}) et {@code ReadWriteLock}
 *       ({@code AmisSecretStore}) sous forte concurrence ;</li>
 *   <li>D4 : évaluation ENF parallèle sur Virtual Threads préservant l'ordre ;</li>
 *   <li>5.1 : pont {@link AmisAlertIntakeBridge} vers {@link AlertIntake} ;</li>
 *   <li>5.2 : adaptateur multi-Prometheus {@link AmisPrometheusClientAdapter} ;</li>
 *   <li>5.3 : proposition de mapping en {@code DRAFT} {@link AmisUnknownFormatProposer}.</li>
 * </ul>
 */
class AmisLot5AndPerformanceTest {

    private static final Instant T0 = Instant.parse("2026-12-27T08:00:00Z");

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    // ── D1 : Cache des parseurs déclaratifs compilés ──

    @Test
    void d1_cache_parseur_dsl_evite_recompilation_sur_chemin_chaud() throws Exception {
        Clock clock = Clock.fixed(T0, ZoneOffset.UTC);
        AmisStore store = new InMemoryAmisStore();
        AmisAuditService audit = new AmisAuditService(store, clock);
        AmisMetrics metrics = new AmisMetrics(new SimpleMeterRegistry());
        DeclarativeParserService service = new DeclarativeParserService(store, audit, metrics, clock);

        DeclarativeParserDefinition draft = service.createDraft("tenant-a", "alice",
                new DeclarativeParserService.CreateDeclarativeParserCommand(
                        "cached-dsl", "1.0.0", 50, null, null, List.of("/alertName"), null,
                        new FieldMapping("/alertName", List.of(), null),
                        new FieldMapping(null, List.of(), "firing"),
                        null, null, null, null, null, Map.of(), Map.of()));
        assertThat(service.compileCount()).isEqualTo(1L);

        service.transition("tenant-a", "alice", draft.id(), ParserLifecycleState.TESTED, null,
                List.of(mapper.readTree("{\"alertName\":\"CpuHigh\"}")));
        service.transition("tenant-a", "alice", draft.id(), ParserLifecycleState.SHADOW, null, List.of());
        service.transition("tenant-a", "bob", draft.id(), ParserLifecycleState.ACTIVE, "ok", List.of());

        // 50 lectures répétées sur le chemin chaud : zéro recompilation supplémentaire !
        for (int i = 0; i < 50; i++) {
            List<AlertPayloadParser> active = service.activeParsersFor("tenant-a");
            assertThat(active).hasSize(1);
        }
        assertThat(service.compileCount()).isEqualTo(1L);

        // Retrait -> éviction propre du cache
        service.transition("tenant-a", "bob", draft.id(), ParserLifecycleState.RETIRED, "obsolète", List.of());
        assertThat(service.activeParsersFor("tenant-a")).isEmpty();
    }

    // ── D2 : Agrégats & lectures groupées InMemoryAmisStore ──

    @Test
    void d2_agregats_et_lectures_groupees_in_memory_isolent_les_locataires() throws Exception {
        Clock clock = Clock.fixed(T0, ZoneOffset.UTC);
        AmisStore store = new InMemoryAmisStore();
        AmisProperties props = AmisProperties.DEFAULTS;
        AmisEndpointValidator validator = new AmisEndpointValidator(props,
                host -> new InetAddress[] { InetAddress.getByName("93.184.216.34") });
        AmisSecretStore secrets = new AmisSecretStore(props, clock);
        AmisAuditService audit = new AmisAuditService(store, clock);
        AmisMetrics metrics = new AmisMetrics(new SimpleMeterRegistry());
        SourceRegistryService registry = new SourceRegistryService(
                store, validator, secrets, audit, metrics, props, clock);
        AlertLifecycleService lifecycle = new AlertLifecycleService(
                store, new ParserRegistry(List.of(new AlertmanagerV4Parser(), new GenericAlertParser())),
                new CanonicalNormalizer(props, new ToolOutputScrubber()), registry, audit, metrics, clock);
        WebhookIngestionService ingestion = new WebhookIngestionService(
                store, secrets, registry, lifecycle, audit, metrics,
                new ToolOutputScrubber(), props, mapper, clock);

        var srcA = registry.create("tenant-a", "alice", sourceCmd("am-a", SourceType.ALERTMANAGER, null));
        var srcB = registry.create("tenant-b", "bob", sourceCmd("am-b", SourceType.ALERTMANAGER, null));

        ingestion.ingest(new WebhookIngestionService.InboundRequest(
                srcA.source().webhookEndpointId(), "Bearer " + srcA.issuedWebhookSecret(),
                null, null, "application/json", null, "10.0.0.1",
                "{\"unknown\":123}".getBytes(StandardCharsets.UTF_8)));
        ingestion.ingest(new WebhookIngestionService.InboundRequest(
                srcA.source().webhookEndpointId(), "Bearer " + srcA.issuedWebhookSecret(),
                null, null, "application/json", null, "10.0.0.1",
                "{invalid".getBytes(StandardCharsets.UTF_8)));

        assertThat(store.countSourcesByHealth("tenant-a").get(HealthState.UP)).isEqualTo(1L);
        assertThat(store.countSourcesByHealth("tenant-b").get(HealthState.UNKNOWN)).isEqualTo(1L);
        assertThat(store.countQuarantine("tenant-a", QuarantineStatus.OPEN)).isEqualTo(1L);
        assertThat(store.countQuarantine("tenant-b", QuarantineStatus.OPEN)).isZero();
        assertThat(store.countRejections("tenant-a")).isEqualTo(1L);
        assertThat(store.countRejections("tenant-b")).isZero();

        var notifs = store.listNotifications("tenant-a", null, 10);
        assertThat(store.findDetections("tenant-a", notifs.stream().map(AmisModels.RawNotification::id).toList()))
                .hasSize(1);
        assertThat(srcB.source().tenantId()).isEqualTo("tenant-b");
    }

    // ── D3 : Verrouillage à bandes & ReadWriteLock sous concurrence ──

    @Test
    void d3_concurrence_verrouillage_a_bandes_et_secret_store_sans_course() throws Exception {
        Clock clock = Clock.fixed(T0, ZoneOffset.UTC);
        AmisStore store = new InMemoryAmisStore();
        AmisProperties props = AmisProperties.DEFAULTS;
        AmisEndpointValidator validator = new AmisEndpointValidator(props,
                host -> new InetAddress[] { InetAddress.getByName("93.184.216.34") });
        AmisSecretStore secrets = new AmisSecretStore(props, clock);
        AmisAuditService audit = new AmisAuditService(store, clock);
        AmisMetrics metrics = new AmisMetrics(new SimpleMeterRegistry());
        SourceRegistryService registry = new SourceRegistryService(
                store, validator, secrets, audit, metrics, props, clock);
        AlertLifecycleService lifecycle = new AlertLifecycleService(
                store, new ParserRegistry(List.of(new AlertmanagerV4Parser(), new GenericAlertParser())),
                new CanonicalNormalizer(props, new ToolOutputScrubber()), registry, audit, metrics, clock);
        WebhookIngestionService ingestion = new WebhookIngestionService(
                store, secrets, registry, lifecycle, audit, metrics,
                new ToolOutputScrubber(), props, mapper, clock);

        var src = registry.create("tenant-a", "alice", sourceCmd("am-conc", SourceType.ALERTMANAGER, null));
        String ep = src.source().webhookEndpointId();
        String tok = src.issuedWebhookSecret();

        // 24 webhooks concurrents sur la même alerte + vérifications concurrentes de jeton
        int threads = 24;
        String payload = """
                {"version":"4","status":"firing","receiver":"ops","alerts":[
                  {"status":"firing","labels":{"alertname":"RaceCheck","severity":"warning"},
                   "startsAt":"2026-12-27T08:00:00Z","endsAt":"0001-01-01T00:00:00Z"}]}""";
        List<Integer> statuses = new CopyOnWriteArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    assertThat(secrets.verifyToken(ep, tok)).isTrue();
                    var res = ingestion.ingest(new WebhookIngestionService.InboundRequest(
                            ep, "Bearer " + tok, null, null, "application/json", null, "10.0.0.1",
                            payload.getBytes(StandardCharsets.UTF_8)));
                    statuses.add(res.httpStatus());
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        }
        assertThat(statuses).hasSize(threads).allMatch(s -> s == 202);
        var instances = store.listAlertInstances("tenant-a", AlertStatus.FIRING, null, null, 10);
        assertThat(instances).hasSize(1);
        assertThat(instances.getFirst().instanceSeq()).isEqualTo(threads);
    }

    // ── D4 : Évaluation ENF parallèle sur Virtual Threads ──

    @Test
    void d4_facade_enf_evalue_en_parallele_et_preserve_ordre_entree() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/api/v1/query", ex -> {
            try {
                Thread.sleep(60);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String val = body.contains("svc-0") ? "0.10"
                    : body.contains("svc-1") ? "0.20"
                    : body.contains("svc-2") ? "0.30"
                    : body.contains("svc-3") ? "0.40"
                    : body.contains("svc-4") ? "0.50" : "0.60";
            byte[] resp = ("{\"status\":\"success\",\"data\":{\"resultType\":\"vector\","
                    + "\"result\":[{\"metric\":{},\"value\":[1766822400,\"" + val + "\"]}]}}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, resp.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(resp);
            }
        });
        server.start();
        try {
            Clock clock = Clock.fixed(T0, ZoneOffset.UTC);
            AmisProperties props = new AmisProperties(
                    true, 1_048_576, 500, 32, 65_536, 600,
                    Duration.ofMinutes(5), Duration.ofDays(7), 64, 256,
                    Duration.ofMinutes(5), true, List.of("127.0.0.1"), "");
            AmisStore store = new InMemoryAmisStore();
            AmisEndpointValidator validator = new AmisEndpointValidator(props);
            AmisMetrics metrics = new AmisMetrics(new SimpleMeterRegistry());
            SourceRegistryService registry = new SourceRegistryService(
                    store, validator, new AmisSecretStore(props, clock),
                    new AmisAuditService(store, clock), metrics, props, clock);
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            registry.create("tenant-a", "alice", sourceCmd("prom-par", SourceType.PROMETHEUS, baseUrl));

            AmisPrometheusClient promClient = new AmisPrometheusClient(validator, mapper, metrics, clock);
            AmisRequirementFacade facade = new AmisRequirementFacade(store, new PromqlGuard(), promClient, clock);

            List<AmisRequirementFacade.EvaluationRequest> batch = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                batch.add(new AmisRequirementFacade.EvaluationRequest(
                        "q-" + i, "prom-par", "PRODUCTION", "svc-" + i, "application",
                        "availability", "ratio", "avg", "5m", Map.of()));
            }
            long startMs = System.currentTimeMillis();
            List<AmisRequirementFacade.EvaluationResult> results = facade.evaluate("tenant-a", batch);
            long elapsedMs = System.currentTimeMillis() - startMs;

            assertThat(results).hasSize(6);
            for (int i = 0; i < 6; i++) {
                assertThat(results.get(i).requirementQueryId()).isEqualTo("q-" + i);
                assertThat(results.get(i).outcome()).isEqualTo(AmisRequirementFacade.Outcome.MEASURED);
                assertThat(results.get(i).value()).isCloseTo((i + 1) * 0.10, org.assertj.core.data.Offset.offset(0.001));
            }
            // En séquentiel : 6 * 60ms = 360ms ; en parallèle (Virtual Threads, Bulkhead 4) : <= 260ms
            assertThat(elapsedMs).isLessThan(340L);
        } finally {
            server.stop(0);
        }
    }

    // ── Lot 5.1 : Pont AMIS -> AlertIntake (gardes séquence, suppression & replay) ──

    @Test
    void lot5_1_pont_alert_intake_ouvre_resout_et_ignore_silenced_inhibited_replay_et_doublons(
            @TempDir Path tempDir) {
        Clock clock = Clock.fixed(T0, ZoneOffset.UTC);
        InvestigationEngine engine = new InvestigationEngine(
                new FileInvestigationRepository(mapper, tempDir),
                new HypothesisEngine(0.85),
                tenant -> InvestigationBudget.DEFAULT,
                Set.of(),
                clock);
        @SuppressWarnings("unchecked")
        ObjectProvider<InvestigationRunner> runnerProvider = Mockito.mock(ObjectProvider.class);
        AlertIntake intake = new AlertIntake(engine, runnerProvider, Runnable::run);
        @SuppressWarnings("unchecked")
        ObjectProvider<AlertIntake> intakeProvider = Mockito.mock(ObjectProvider.class);
        Mockito.when(intakeProvider.getIfAvailable()).thenReturn(intake);

        AmisStore store = new InMemoryAmisStore();
        AmisMetrics metrics = new AmisMetrics(new SimpleMeterRegistry());
        AmisAlertIntakeBridge bridge = new AmisAlertIntakeBridge(
                intakeProvider, store, mapper, null, false, Duration.ofMinutes(15), false);
        AmisOutboxService outbox = new AmisOutboxService(store, bridge, mapper, metrics, clock);

        // 1) SILENCED -> n'ouvre JAMAIS d'investigation (critère #11)
        AlertEvent silenced = sampleEvent("ev-sil", "k-sil", 1L, AlertEventType.ALERT_FIRING,
                SuppressionState.SILENCED, EventOrigin.ALERTMANAGER_PUSH);
        assertThat(bridge.handleEvent(silenced)).isEqualTo(AmisAlertIntakeBridge.BridgeOutcome.IGNORED_SUPPRESSED);
        assertThat(engine.list("tenant-a")).isEmpty();

        // 2) INHIBITED -> n'ouvre JAMAIS d'investigation (critère #11)
        AlertEvent inhibited = sampleEvent("ev-inh", "k-inh", 1L, AlertEventType.ALERT_FIRING,
                SuppressionState.INHIBITED, EventOrigin.ALERTMANAGER_PUSH);
        assertThat(bridge.handleEvent(inhibited)).isEqualTo(AmisAlertIntakeBridge.BridgeOutcome.IGNORED_SUPPRESSED);
        assertThat(engine.list("tenant-a")).isEmpty();

        // 3) REPLAY -> n'ouvre JAMAIS d'investigation par défaut (§13.2)
        AlertEvent replayed = sampleEvent("ev-rep", "k-rep", 1L, AlertEventType.ALERT_FIRING,
                SuppressionState.NONE, EventOrigin.REPLAY);
        assertThat(bridge.handleEvent(replayed)).isEqualTo(AmisAlertIntakeBridge.BridgeOutcome.IGNORED_REPLAY);
        assertThat(engine.list("tenant-a")).isEmpty();

        // 4) ALERT_FIRING nominal via Outbox -> ouvre une investigation dans Argos Supervisor
        AlertEvent firing = sampleEvent("ev-1", "k-prod", 1L, AlertEventType.ALERT_FIRING,
                SuppressionState.NONE, EventOrigin.ALERTMANAGER_PUSH);
        outbox.enqueueAlertEvent(firing);
        var drained = outbox.drainAllShards("w1", 20);
        assertThat(drained.published()).isEqualTo(1);
        List<Investigation> opened = engine.list("tenant-a");
        assertThat(opened).hasSize(1);
        assertThat(opened.getFirst().dedupKey()).contains("HighLatency");
        assertThat(opened.getFirst().state()).isEqualTo(com.kex.agent.investigation.InvestigationState.INGESTED);

        // 5) Doublon exact (même eventId) -> ignoré par ConsumerSequenceGuard
        assertThat(bridge.handleEvent(firing)).isEqualTo(AmisAlertIntakeBridge.BridgeOutcome.IGNORED_DUPLICATE);

        // 6) ALERT_RESOLVED (seq=2) via Outbox -> clôt/annule l'investigation ouverte (état terminal)
        AlertEvent resolved = sampleEvent("ev-2", "k-prod", 2L, AlertEventType.ALERT_RESOLVED,
                SuppressionState.NONE, EventOrigin.ALERTMANAGER_PUSH);
        outbox.enqueueAlertEvent(resolved);
        outbox.drainAllShards("w1", 20);
        Investigation afterResolve = engine.list("tenant-a").getFirst();
        assertThat(afterResolve.state().isTerminal()).isTrue();
        assertThat(afterResolve.state()).isEqualTo(com.kex.agent.investigation.InvestigationState.CANCELLED);
    }

    // ── Lot 5.2 : Adaptateur multi-Prometheus pour RequirementService ──

    @Test
    void lot5_2_adaptateur_prometheus_injecte_matchers_gere_nan_et_erreurs() throws Exception {
        AtomicReference<String> lastQuery = new AtomicReference<>();
        AtomicReference<String> mode = new AtomicReference<>("value");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/query", ex -> {
            String raw = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            for (String part : raw.split("&")) {
                if (part.startsWith("query=")) {
                    lastQuery.set(URLDecoder.decode(part.substring(6), StandardCharsets.UTF_8));
                }
            }
            if ("error".equals(mode.get())) {
                byte[] err = "{\"status\":\"error\"}".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(500, err.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(err); }
                return;
            }
            String val = "nan".equals(mode.get()) ? "NaN" : "0.995";
            byte[] resp = ("{\"status\":\"success\",\"data\":{\"resultType\":\"vector\","
                    + "\"result\":[{\"metric\":{},\"value\":[1766822400,\"" + val + "\"]}]}}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, resp.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(resp); }
        });
        server.start();
        try {
            Clock clock = Clock.fixed(T0, ZoneOffset.UTC);
            AmisProperties props = new AmisProperties(
                    true, 1_048_576, 500, 32, 65_536, 600,
                    Duration.ofMinutes(5), Duration.ofDays(7), 64, 256,
                    Duration.ofMinutes(5), true, List.of("127.0.0.1"), "");
            AmisStore store = new InMemoryAmisStore();
            AmisEndpointValidator validator = new AmisEndpointValidator(props);
            AmisMetrics metrics = new AmisMetrics(new SimpleMeterRegistry());
            SourceRegistryService registry = new SourceRegistryService(
                    store, validator, new AmisSecretStore(props, clock),
                    new AmisAuditService(store, clock), metrics, props, clock);
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            registry.create("tenant-a", "alice", new SourceRegistryService.CreateSourceCommand(
                    "prom-enf", "Prom ENF", SourceType.PROMETHEUS, baseUrl, null, "PRODUCTION", "PARIS",
                    true, RawStoragePolicy.SCRUBBED_BEFORE_STORE, null, null, null, null,
                    Map.of(), List.of(), Map.of(), null, null, null,
                    Duration.ofHours(4), Duration.ofHours(12), null, null, null, null, null, null,
                    List.of("tenant=\"tenant-a\""), null));

            AmisPrometheusClient promClient = new AmisPrometheusClient(validator, mapper, metrics, clock);
            PrometheusClient adapter = new AmisPrometheusClientAdapter(
                    store, new PromqlGuard(), promClient, mapper, "tenant-a", "prom-enf", null,
                    Duration.ofSeconds(5));

            // 1) Valeur finie + injection du matcher tenant="tenant-a"
            OptionalDouble measured = adapter.query("avg(up{application=\"orders\"})");
            assertThat(measured).isPresent();
            assertThat(measured.getAsDouble()).isCloseTo(0.995, org.assertj.core.data.Offset.offset(0.0001));
            assertThat(lastQuery.get()).contains("tenant=\"tenant-a\"");

            // 2) NaN -> OptionalDouble.empty() (JAMAIS 0 !)
            mode.set("nan");
            assertThat(adapter.query("avg(up{application=\"orders\"})")).isEmpty();

            // 3) Requête dangereuse -> PromqlGuard rejette -> PrometheusClient.Unavailable
            assertThatThrownBy(() -> adapter.query("{__name__=~\".+\"}"))
                    .isInstanceOf(PrometheusClient.Unavailable.class);

            // 4) Panne HTTP 500 -> PrometheusClient.Unavailable
            mode.set("error");
            assertThatThrownBy(() -> adapter.query("avg(up{application=\"orders\"})"))
                    .isInstanceOf(PrometheusClient.Unavailable.class);
        } finally {
            server.stop(0);
        }
    }

    // ── Lot 5.3 : Proposition de mapping en DRAFT avec anonymisation stricte ──

    @Test
    void lot5_3_proposer_anonymise_les_secrets_cree_un_draft_et_parse_le_format_inconnu() throws Exception {
        Clock clock = Clock.fixed(T0, ZoneOffset.UTC);
        AmisStore store = new InMemoryAmisStore();
        AmisProperties props = AmisProperties.DEFAULTS;
        AmisEndpointValidator validator = new AmisEndpointValidator(props,
                host -> new InetAddress[] { InetAddress.getByName("93.184.216.34") });
        AmisSecretStore secrets = new AmisSecretStore(props, clock);
        AmisAuditService audit = new AmisAuditService(store, clock);
        AmisMetrics metrics = new AmisMetrics(new SimpleMeterRegistry());
        SourceRegistryService registry = new SourceRegistryService(
                store, validator, secrets, audit, metrics, props, clock);
        DeclarativeParserService declService = new DeclarativeParserService(store, audit, metrics, clock);
        ToolOutputScrubber scrubber = new ToolOutputScrubber();
        AlertLifecycleService lifecycle = new AlertLifecycleService(
                store, new ParserRegistry(List.of(new AlertmanagerV4Parser(), new GenericAlertParser())),
                new CanonicalNormalizer(props, scrubber), registry, audit, metrics, clock, declService, null);
        WebhookIngestionService ingestion = new WebhookIngestionService(
                store, secrets, registry, lifecycle, audit, metrics, scrubber, props, mapper, clock);
        AmisUnknownFormatProposer proposer = new AmisUnknownFormatProposer(
                store, secrets, declService, audit, scrubber, mapper);

        var src = registry.create("tenant-a", "alice", sourceCmd("vendor-x", SourceType.ALERTMANAGER, null));
        String unknownJson = """
                {
                  "webhook_secret": "super-secret-value-99999",
                  "owner": "ops.lead@example.org",
                  "events": [
                    {
                      "rule": "KafkaConsumerLagHigh",
                      "state": "open",
                      "level": "critical",
                      "started_at": "2026-12-27T08:00:00Z",
                      "message": "Lag > 50k on orders-group",
                      "service": "orders-api",
                      "env": "prod"
                    }
                  ]
                }""";
        var receipt = ingestion.ingest(new WebhookIngestionService.InboundRequest(
                src.source().webhookEndpointId(), "Bearer " + src.issuedWebhookSecret(),
                null, null, "application/json", null, "10.0.0.1", unknownJson.getBytes(StandardCharsets.UTF_8)));
        assertThat(receipt.httpStatus()).isEqualTo(202);

        String hash = store.listUnknownFormatGroups("tenant-a").getFirst().structureHash();
        AmisUnknownFormatProposer.ProposedMappingResult proposal = proposer.proposeDraft(
                "tenant-a", "parser-admin-1", hash, null);

        // Strictement en DRAFT (jamais ACTIVE !)
        assertThat(proposal.draft().status()).isEqualTo(ParserLifecycleState.DRAFT);
        assertThat(proposal.draft().itemsPointer()).isEqualTo("/events");
        assertThat(proposal.draft().structureHashFilter()).isEqualTo(hash);
        assertThat(proposal.sampleExtractedCount()).isEqualTo(1);
        // Échantillon anonymisé : frontière anti-injection + aucun secret ni email en clair
        assertThat(proposal.anonymizedSample())
                .startsWith("<tool_result trust=\"untrusted\">")
                .endsWith("</tool_result>")
                .doesNotContain("super-secret-value-99999")
                .doesNotContain("ops.lead@example.org")
                .contains("[MASQUÉ:");
        // Le brouillon compile et extrait effectivement l'alerte
        AlertPayloadParser compiled = DeclarativeParserDsl.compile(proposal.draft());
        var parsed = compiled.parse(mapper.readTree(unknownJson), new AlertPayloadParser.ParseContext(null, 50));
        assertThat(parsed.extracted()).hasSize(1);
        assertThat(parsed.extracted().getFirst().name()).isEqualTo("KafkaConsumerLagHigh");
        assertThat(parsed.extracted().getFirst().statusRaw()).isEqualTo("firing");
        // Audit chaîné intact et contient PARSER_MAPPING_PROPOSED
        assertThat(audit.verifyIntegrity("tenant-a").valid()).isTrue();
        assertThat(audit.list("tenant-a", 20))
                .anyMatch(e -> "PARSER_MAPPING_PROPOSED".equals(e.action()));
    }

    private static SourceRegistryService.CreateSourceCommand sourceCmd(String key, SourceType type, String baseUrl) {
        return new SourceRegistryService.CreateSourceCommand(
                key, key, type, baseUrl, null, "PRODUCTION", "PARIS",
                true, RawStoragePolicy.SCRUBBED_BEFORE_STORE, null, null, null, null,
                Map.of(), List.of(), Map.of(), null, null, null,
                Duration.ofHours(4), Duration.ofHours(12), null, null, null, null, null, null, List.of(), null);
    }

    private static AlertEvent sampleEvent(String eventId, String canonicalKey, long seq,
                                          AlertEventType type, SuppressionState suppression, EventOrigin origin) {
        return new AlertEvent(
                eventId,
                "3.0",
                type,
                "tenant-a",
                T0,
                T0,
                seq,
                new SourceRef("src-1", "am-prod", SourceType.ALERTMANAGER, "PRODUCTION", "PARIS", "ops", null),
                new AlertPayload(canonicalKey, "cyc-1", "fp-1", "gk-1", "HighLatency",
                        type == AlertEventType.ALERT_RESOLVED ? AlertStatus.RESOLVED : AlertStatus.FIRING,
                        suppression, "critical", Severity.CRITICAL, "default", T0,
                        type == AlertEventType.ALERT_RESOLVED ? T0.plusSeconds(30) : null, null),
                new ResourceRef("checkout", "eu-west", "prod", "pod-1", null, null,
                        AmisModels.MappingConfidence.EXACT),
                new AmisModels.AlertDescription("p99 > 2s", "Latency spike"),
                Map.of("service", "checkout"),
                Map.of("summary", "p99 > 2s"),
                new Provenance("raw-1", "sha", 0, 0, List.of(), "alertmanager-v4", "1.0.0", "3.0",
                        origin, ReconciliationState.PUSH_ONLY),
                List.of(),
                Map.of());
    }
}
