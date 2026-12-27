// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.amis.AmisModels.AlertInstance;
import com.kex.agent.amis.AmisModels.AlertStatus;
import com.kex.agent.amis.AmisModels.HealthState;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.ReconciliationState;
import com.kex.agent.amis.AmisModels.SourceType;
import com.kex.agent.amis.AmisModels.SuppressionState;
import com.kex.agent.supervision.CycleLock;
import com.kex.agent.supervision.LocalCycleLock;
import com.kex.agent.tools.ToolOutputScrubber;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests d'intégration Lot 3 sur vrai serveur HTTP embarqué ({@link HttpServer}) :
 * connecteur {@link AmisPrometheusClient} (Redirect.NEVER, POST form, NaN/±Inf, troncature,
 * retries & disjoncteur), {@link AlertmanagerApiClient}, matrice de réconciliation §5.5
 * {@link PushPullReconciler} (avec {@link CycleLock}) et façade ENF {@link AmisRequirementFacade}.
 */
class AmisPrometheusAndReconciliationTest {

    private static final class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant start) {
            this.current = start;
        }

        void advance(Duration d) {
            current = current.plus(d);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }

    private HttpServer server;
    private String baseUrl;
    private MutableClock clock;
    private InMemoryAmisStore store;
    private SimpleMeterRegistry meters;
    private AmisMetrics metrics;
    private AmisEndpointValidator validator;
    private SourceRegistryService sourceRegistry;
    private AlertLifecycleService lifecycle;
    private WebhookIngestionService ingestion;
    private CanonicalNormalizer normalizer;
    private PromqlGuard promqlGuard;
    private AmisPrometheusClient promClient;
    private AlertmanagerApiClient amClient;
    private ObjectMapper mapper;

    private final AtomicReference<Integer> readyStatus = new AtomicReference<>(200);
    private final AtomicReference<String> queryBody = new AtomicReference<>("");
    private final AtomicReference<Integer> queryStatus = new AtomicReference<>(200);
    private final AtomicReference<String> lastQueryForm = new AtomicReference<>("");
    private final AtomicInteger queryCallCount = new AtomicInteger();
    private final AtomicReference<String> alertsBody = new AtomicReference<>("{\"status\":\"success\",\"data\":{\"alerts\":[]}}");
    private final AtomicReference<Integer> alertsStatus = new AtomicReference<>(200);
    private final AtomicReference<String> amAlertsBody = new AtomicReference<>("[]");
    private final AtomicReference<Integer> amAlertsStatus = new AtomicReference<>(200);

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/-/ready", ex -> {
            int st = readyStatus.get();
            if (st == 302) {
                ex.getResponseHeaders().add("Location", "http://169.254.169.254/latest/meta-data/");
                send(ex, 302, "");
            } else {
                send(ex, st, "Prometheus Server is Ready.");
            }
        });
        server.createContext("/api/v1/status/runtimeinfo", ex ->
                send(ex, 200, "{\"status\":\"success\",\"data\":{\"version\":\"2.55.0\"}}"));
        server.createContext("/api/v1/query", ex -> {
            queryCallCount.incrementAndGet();
            lastQueryForm.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            send(ex, queryStatus.get(), queryBody.get());
        });
        server.createContext("/api/v1/query_range", ex -> {
            lastQueryForm.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            send(ex, queryStatus.get(), queryBody.get());
        });
        server.createContext("/api/v1/alerts", ex -> send(ex, alertsStatus.get(), alertsBody.get()));
        server.createContext("/api/v2/alerts", ex -> send(ex, amAlertsStatus.get(), amAlertsBody.get()));
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        clock = new MutableClock(Instant.parse("2026-12-27T08:00:00Z"));
        mapper = new ObjectMapper();
        store = new InMemoryAmisStore();
        meters = new SimpleMeterRegistry();
        metrics = new AmisMetrics(meters);
        AmisProperties props = new AmisProperties(
                true, 1_048_576, 500, 32, 65_536, 600,
                Duration.ofMinutes(5), Duration.ofDays(7), 64, 256,
                Duration.ofMinutes(5), true, List.of(), "");
        validator = new AmisEndpointValidator(props);
        AmisSecretStore secrets = new AmisSecretStore(props, clock);
        AmisAuditService audit = new AmisAuditService(store, clock);
        sourceRegistry = new SourceRegistryService(store, validator, secrets, audit, metrics, props, clock);
        ParserRegistry parserRegistry = new ParserRegistry(List.of(new AlertmanagerV4Parser(), new GenericAlertParser()));
        normalizer = new CanonicalNormalizer(props, new ToolOutputScrubber());
        lifecycle = new AlertLifecycleService(store, parserRegistry, normalizer, sourceRegistry, audit, metrics, clock);
        ingestion = new WebhookIngestionService(store, secrets, sourceRegistry, lifecycle, audit, metrics,
                new ToolOutputScrubber(), props, mapper, clock);
        promqlGuard = new PromqlGuard();
        promClient = new AmisPrometheusClient(validator, mapper, metrics, clock);
        amClient = new AlertmanagerApiClient(validator, mapper);
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.stop(0);
    }

    @Test
    void test_connection_valide_et_refuse_redirection_302_anti_ssrf() {
        MonitoringSource prom = createProm("prom-main", Map.of(), List.of());

        AmisPrometheusClient.ConnectionTestResult ok = promClient.testConnection(prom);
        assertThat(ok.reachable()).isTrue();
        assertThat(ok.version()).isEqualTo("2.55.0");

        // Redirection 302 vers métadonnées cloud : Redirect.NEVER -> jamais suivie, retourne non joignable
        readyStatus.set(302);
        AmisPrometheusClient.ConnectionTestResult redir = promClient.testConnection(prom);
        assertThat(redir.reachable()).isFalse();
        assertThat(redir.errorCategory()).isEqualTo("HTTP_302");
    }

    @Test
    void query_instant_gere_nan_inf_troncature_et_erreurs_permanentes_sans_retry() {
        MonitoringSource prom = createProm("prom-q", Map.of(), List.of("tenant=\"acme\""));
        queryBody.set("""
                {"status":"success","warnings":["sample-warning"],"data":{"resultType":"vector","result":[
                  {"metric":{"instance":"a"},"value":[1735286400,"0.995"]},
                  {"metric":{"instance":"b"},"value":[1735286400,"NaN"]},
                  {"metric":{"instance":"c"},"value":[1735286400,"+Inf"]}
                ]}}""");

        PromqlGuard.ValidatedQuery v = promqlGuard.validateInstant(
                "up{job=\"orders\"}", prom.enforcedLabelMatchers(), Duration.ofSeconds(5), 2);
        AmisPrometheusClient.InstantQueryResult res = promClient.queryInstant(prom, v);

        assertThat(res.truncated()).isTrue();
        assertThat(res.series()).hasSize(2);
        assertThat(res.series().get(0).value()).hasValue(0.995);
        assertThat(res.series().get(1).value()).isEmpty(); // NaN -> absent, jamais 0
        assertThat(res.warnings()).containsExactly("sample-warning");
        assertThat(URLDecoder.decode(lastQueryForm.get(), StandardCharsets.UTF_8))
                .contains("up{job=\"orders\",tenant=\"acme\"}");

        // HTTP 400 permanent : ne doit pas être réessayé (1 seul appel)
        queryCallCount.set(0);
        queryStatus.set(400);
        assertThatThrownBy(() -> promClient.queryInstant(prom, v))
                .isInstanceOf(AmisPrometheusClient.UnavailableException.class);
        assertThat(queryCallCount.get()).isEqualTo(1);
    }

    @Test
    void reconciliation_confirme_push_pull_ignore_pending_et_qualifie_suppression_am_v2() {
        MonitoringSource prom = createProm("prom-eu", Map.of("cluster", "eu-west"), List.of());
        SourceRegistryService.CreatedSource amCreated = createAm("am-eu", prom.id(), baseUrl);

        // 1. Push Alertmanager avec external_label cluster=eu-west (ajouté par Prometheus)
        String pushPayload = """
                {"version":"4","status":"firing","receiver":"ops","alerts":[
                  {"status":"firing","labels":{"alertname":"KafkaLag","service":"orders","cluster":"eu-west","severity":"critical"},
                   "startsAt":"2026-12-27T07:55:00Z","endsAt":"0001-01-01T00:00:00Z"}]}""";
        ingestPush(amCreated, pushPayload);

        // 2. Pull Prometheus : KafkaLag firing (sans external_label cluster!), PendingNoise pending,
        //    SilencedAlert firing uniquement côté Pull (silencée dans Alertmanager v2)
        alertsBody.set("""
                {"status":"success","data":{"alerts":[
                  {"state":"firing","labels":{"alertname":"KafkaLag","service":"orders","severity":"critical"},
                   "annotations":{"summary":"Lag haut"},"activeAt":"2026-12-27T07:55:00Z","value":"4200"},
                  {"state":"pending","labels":{"alertname":"PendingNoise","service":"orders","severity":"warning"},
                   "activeAt":"2026-12-27T07:59:00Z","value":"1"},
                  {"state":"firing","labels":{"alertname":"SilencedAlert","service":"billing","severity":"high"},
                   "annotations":{"summary":"Silencée"},"activeAt":"2026-12-27T07:50:00Z","value":"1"}
                ]}}""");
        amAlertsBody.set("""
                [
                  {"labels":{"alertname":"SilencedAlert","service":"billing","cluster":"eu-west","severity":"high"},
                   "fingerprint":"fp-sil","status":{"state":"suppressed","silencedBy":["sil-123"],"inhibitedBy":[]}}
                ]""");

        PushPullReconciler reconciler = new PushPullReconciler(store, promClient, amClient, normalizer,
                lifecycle, sourceRegistry, metrics, new LocalCycleLock(), clock, Duration.ofMinutes(3));
        PushPullReconciler.ReconciliationSummary summary = reconciler.reconcile(prom);

        assertThat(summary.sourceAvailable()).isTrue();
        assertThat(summary.pullPendingIgnored()).isEqualTo(1);
        assertThat(summary.confirmedPushPull()).isEqualTo(1);
        assertThat(summary.pullOnlyCreated()).isEqualTo(1);

        List<AlertInstance> instances = store.listAlertInstances("tenant-a", null, null, null, 20);
        assertThat(instances).hasSize(2); // PendingNoise jamais promue !

        AlertInstance kafkaLag = instances.stream().filter(a -> "KafkaLag".equals(a.alertName())).findFirst().orElseThrow();
        assertThat(kafkaLag.status()).isEqualTo(AlertStatus.FIRING);
        assertThat(kafkaLag.reconciliation()).isEqualTo(ReconciliationState.CONFIRMED_PUSH_PULL);

        AlertInstance silenced = instances.stream().filter(a -> "SilencedAlert".equals(a.alertName())).findFirst().orElseThrow();
        assertThat(silenced.status()).isEqualTo(AlertStatus.FIRING);
        assertThat(silenced.reconciliation()).isEqualTo(ReconciliationState.PULL_ONLY);
        assertThat(silenced.suppression()).isEqualTo(SuppressionState.SILENCED);
    }

    @Test
    void reconciliation_grace_window_mismatch_resolved_conflit_prom_down_et_verrou_occupe() {
        MonitoringSource prom = createProm("prom-edge", Map.of(), List.of());
        SourceRegistryService.CreatedSource amCreated = createAm("am-edge", prom.id(), baseUrl);

        // Push FIRING GhostAlert
        String push = """
                {"version":"4","status":"firing","receiver":"ops","alerts":[
                  {"status":"firing","labels":{"alertname":"GhostAlert","service":"pay","severity":"critical"},
                   "startsAt":"2026-12-27T07:55:00Z","endsAt":"0001-01-01T00:00:00Z"}]}""";
        ingestPush(amCreated, push);

        // Prometheus UP mais Pull vide -> pendant la fenêtre de grâce (1 min < 3 min), reste FIRING
        alertsBody.set("{\"status\":\"success\",\"data\":{\"alerts\":[]}}");
        PushPullReconciler reconciler = new PushPullReconciler(store, promClient, amClient, normalizer,
                lifecycle, sourceRegistry, metrics, new LocalCycleLock(), clock, Duration.ofMinutes(3));
        clock.advance(Duration.ofMinutes(1));
        reconciler.reconcile(prom);
        AlertInstance ghost = store.listAlertInstances("tenant-a", null, null, null, 10).getFirst();
        assertThat(ghost.status()).isEqualTo(AlertStatus.FIRING);

        // Prometheus DOWN (503) après 10 min : NE DOIT JAMAIS résoudre ni basculer l'alerte active !
        clock.advance(Duration.ofMinutes(10));
        alertsStatus.set(503);
        PushPullReconciler.ReconciliationSummary downSum = reconciler.reconcile(prom);
        assertThat(downSum.sourceAvailable()).isFalse();
        assertThat(sourceRegistry.health("tenant-a", prom.id()).orElseThrow().state()).isEqualTo(HealthState.DEGRADED);
        assertThat(store.findAlertInstanceById("tenant-a", ghost.id()).orElseThrow().status())
                .isEqualTo(AlertStatus.FIRING);

        // Prometheus revient UP avec Pull vide (au-delà de graceWindow) -> UNKNOWN (MISMATCH), jamais RESOLVED !
        alertsStatus.set(200);
        PushPullReconciler.ReconciliationSummary mismatchSum = reconciler.reconcile(prom);
        assertThat(mismatchSum.mismatchesDetected()).isEqualTo(1);
        AlertInstance afterGrace = store.findAlertInstanceById("tenant-a", ghost.id()).orElseThrow();
        assertThat(afterGrace.status()).isEqualTo(AlertStatus.UNKNOWN);
        assertThat(afterGrace.reconciliation()).isEqualTo(ReconciliationState.MISMATCH);

        // Cas Push RESOLVED + Pull firing sans activeAt postérieur -> conflit UNKNOWN (MISMATCH)
        String resolvedPush = """
                {"version":"4","status":"resolved","receiver":"ops","alerts":[
                  {"status":"resolved","labels":{"alertname":"ConflictAlert","service":"pay","severity":"high"},
                   "startsAt":"2026-12-27T07:50:00Z","endsAt":"2026-12-27T08:05:00Z"}]}""";
        ingestPush(amCreated, resolvedPush);
        amAlertsStatus.set(500); // Alertmanager API indispo -> repli sûr SuppressionState.UNKNOWN
        alertsBody.set("""
                {"status":"success","data":{"alerts":[
                  {"state":"firing","labels":{"alertname":"ConflictAlert","service":"pay","severity":"high"},
                   "activeAt":"2026-12-27T07:50:00Z","value":"1"}
                ]}}""");
        PushPullReconciler.ReconciliationSummary conflictSum = reconciler.reconcile(prom);
        assertThat(conflictSum.mismatchesDetected()).isEqualTo(1);
        AlertInstance conflict = store.listAlertInstances("tenant-a", null, null, null, 20).stream()
                .filter(a -> "ConflictAlert".equals(a.alertName())).findFirst().orElseThrow();
        assertThat(conflict.status()).isEqualTo(AlertStatus.UNKNOWN);
        assertThat(conflict.suppression()).isEqualTo(SuppressionState.UNKNOWN);

        // Cas CycleLock déjà pris par une autre réplique -> ignoré sans appel HTTP
        CycleLock busyLock = new CycleLock() {
            @Override
            public boolean acquire() {
                return false;
            }

            @Override
            public void release() {}
        };
        PushPullReconciler locked = new PushPullReconciler(store, promClient, amClient, normalizer,
                lifecycle, sourceRegistry, metrics, busyLock, clock, Duration.ofMinutes(3));
        assertThat(locked.reconcile(prom).skippedDueToLock()).isTrue();
    }

    @Test
    void facade_enf_vocabulaire_ferme_injecte_matchers_et_distingue_measured_nodata_rejected() {
        createProm("prom-enf", Map.of(), List.of("tenant=\"acme\""));
        AmisRequirementFacade facade = new AmisRequirementFacade(store, promqlGuard, promClient, clock);

        // 1. MEASURED avec conversion ratio -> %
        queryBody.set("""
                {"status":"success","data":{"resultType":"vector","result":[
                  {"metric":{},"value":[1735286400,"0.998"]}
                ]}}""");
        List<AmisRequirementFacade.EvaluationResult> res = facade.evaluate("tenant-a", List.of(
                new AmisRequirementFacade.EvaluationRequest(
                        "enf-avail", "prom-enf", null, "checkout", null,
                        "availability", "%", "avg", "5m", Map.of()),
                new AmisRequirementFacade.EvaluationRequest(
                        "enf-heap", "prom-enf", null, "checkout", null,
                        "heap_usage", "%", "max", "5m", Map.of()),
                new AmisRequirementFacade.EvaluationRequest(
                        "enf-bad-metric", "prom-enf", null, "checkout", null,
                        "raw_promql_injection", "%", "avg", "5m", Map.of())));

        assertThat(res.get(0).outcome()).isEqualTo(AmisRequirementFacade.Outcome.MEASURED);
        assertThat(res.get(0).value()).isEqualTo(99.8);
        assertThat(res.get(1).outcome()).isEqualTo(AmisRequirementFacade.Outcome.MEASURED);
        assertThat(URLDecoder.decode(lastQueryForm.get(), StandardCharsets.UTF_8))
                .contains("tenant=\"acme\"");
        assertThat(res.get(2).outcome()).isEqualTo(AmisRequirementFacade.Outcome.REJECTED_BY_GUARD);

        // 2. NO_DATA sur NaN (jamais 0 !)
        queryBody.set("""
                {"status":"success","data":{"resultType":"vector","result":[
                  {"metric":{},"value":[1735286400,"NaN"]}
                ]}}""");
        AmisRequirementFacade.EvaluationResult nanRes = facade.evaluateOne("tenant-a",
                new AmisRequirementFacade.EvaluationRequest(
                        "enf-err", "prom-enf", null, "checkout", null,
                        "http_error_rate", "ratio", "ratio", "5m", Map.of()));
        assertThat(nanRes.outcome()).isEqualTo(AmisRequirementFacade.Outcome.NO_DATA);
        assertThat(nanRes.value()).isNull();
    }

    private MonitoringSource createProm(String key, Map<String, String> externalLabels, List<String> enforced) {
        return sourceRegistry.create("tenant-a", "admin", new SourceRegistryService.CreateSourceCommand(
                key, "Prom " + key, SourceType.PROMETHEUS, baseUrl, null,
                "PRODUCTION", "eu", true, null, null, null, null,
                null, externalLabels, List.of(), Map.of(), null, null, null,
                null, null, null, null, null, null, null, null, enforced, null)).source();
    }

    private SourceRegistryService.CreatedSource createAm(String key, String linkedPromId, String amBaseUrl) {
        return sourceRegistry.create("tenant-a", "admin", new SourceRegistryService.CreateSourceCommand(
                key, "AM " + key, SourceType.ALERTMANAGER, amBaseUrl, linkedPromId,
                "PRODUCTION", "eu", true, null, null, null, null,
                "scope-" + key, Map.of(), List.of(), Map.of(), null, null, null,
                null, null, null, null, null, null, null, null, List.of(), null));
    }

    private void ingestPush(SourceRegistryService.CreatedSource am, String json) {
        WebhookIngestionService.IngestionOutcome out = ingestion.ingest(new WebhookIngestionService.InboundRequest(
                am.source().webhookEndpointId(), "Bearer " + am.issuedWebhookSecret(),
                null, null, "application/json", null, "10.0.0.1", json.getBytes(StandardCharsets.UTF_8)));
        assertThat(out.httpStatus()).isEqualTo(202);
    }

    private static void send(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
