// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.kex.agent.amis.AmisModels.AlertStatus;
import com.kex.agent.amis.AmisModels.QuarantineStatus;
import com.kex.agent.amis.AmisModels.RawStoragePolicy;
import com.kex.agent.amis.AmisModels.SourceType;
import com.kex.agent.testsupport.FlywayTestSchema;
import com.kex.agent.tools.ToolOutputScrubber;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Vérifie la migration réelle {@code V23__amis_core.sql} sur H2 (via {@link FlywayTestSchema})
 * ainsi que {@link JdbcAmisStore} sur toutes les tables AMIS et l'isolation stricte inter-tenants.
 */
class JdbcAmisStoreTest {

    @Test
    void migration_v23_et_depot_jdbc_isolent_les_locataires_et_verifient_audit() throws Exception {
        EmbeddedDatabase db = new EmbeddedDatabaseBuilder()
                .setType(EmbeddedDatabaseType.H2)
                .generateUniqueName(true)
                .build();
        try {
            FlywayTestSchema.migrate(db);
            JdbcTemplate jdbc = new JdbcTemplate(db);
            ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
            Clock clock = Clock.fixed(Instant.parse("2026-12-27T06:00:00Z"), ZoneOffset.UTC);

            AmisStore store = new JdbcAmisStore(jdbc, mapper);
            AmisProperties props = AmisProperties.DEFAULTS;
            AmisEndpointValidator validator = new AmisEndpointValidator(props,
                    host -> new InetAddress[] { InetAddress.getByName("93.184.216.34") });
            AmisSecretStore secrets = new AmisSecretStore(props, clock);
            AmisAuditService audit = new AmisAuditService(store, clock);
            AmisMetrics metrics = new AmisMetrics(new SimpleMeterRegistry());
            SourceRegistryService registry = new SourceRegistryService(
                    store, validator, secrets, audit, metrics, props, clock);
            ParserRegistry parsers = new ParserRegistry(List.of(new AlertmanagerV4Parser(), new GenericAlertParser()));
            CanonicalNormalizer normalizer = new CanonicalNormalizer(props, new ToolOutputScrubber());
            AlertLifecycleService lifecycle = new AlertLifecycleService(
                    store, parsers, normalizer, registry, audit, metrics, clock);
            WebhookIngestionService ingestion = new WebhookIngestionService(
                    store, secrets, registry, lifecycle, audit, metrics,
                    new ToolOutputScrubber(), props, mapper, clock);

            var srcA = registry.create("tenant-a", "alice", new SourceRegistryService.CreateSourceCommand(
                    "am-a", "Alertmanager A", SourceType.ALERTMANAGER, null, null, "PRODUCTION", "PARIS",
                    true, RawStoragePolicy.SCRUBBED_BEFORE_STORE, null, null, null, null,
                    Map.of(), List.of(), Map.of(), null, null, null,
                    Duration.ofHours(4), Duration.ofHours(12), null, null, null, null, null, null, List.of(), null));
            var srcB = registry.create("tenant-b", "bob", new SourceRegistryService.CreateSourceCommand(
                    "am-a", "Alertmanager B", SourceType.ALERTMANAGER, null, null, "PRODUCTION", "LYON",
                    true, RawStoragePolicy.SCRUBBED_BEFORE_STORE, null, null, null, null,
                    Map.of(), List.of(), Map.of(), null, null, null,
                    Duration.ofHours(4), Duration.ofHours(12), null, null, null, null, null, null, List.of(), null));

            // Même sourceKey autorisée dans deux locataires distincts
            assertThat(store.listSources("tenant-a")).hasSize(1);
            assertThat(store.listSources("tenant-b")).hasSize(1);
            assertThat(store.findSourceById("tenant-b", srcA.source().id())).isEmpty();

            // Ingestion valide sur tenant-a + payload inconnu sur tenant-a + rejet JSON invalide
            String valid = """
                    {"version":"4","status":"firing","receiver":"ops","alerts":[
                      {"status":"firing","labels":{"alertname":"BrokerDown","severity":"critical"},
                       "startsAt":"2026-12-27T06:00:00Z","endsAt":"0001-01-01T00:00:00Z"}]}""";
            var ok = ingestion.ingest(new WebhookIngestionService.InboundRequest(
                    srcA.source().webhookEndpointId(), "Bearer " + srcA.issuedWebhookSecret(),
                    null, null, "application/json", null, "10.0.0.1", valid.getBytes(StandardCharsets.UTF_8)));
            assertThat(ok.httpStatus()).isEqualTo(202);

            var unk = ingestion.ingest(new WebhookIngestionService.InboundRequest(
                    srcA.source().webhookEndpointId(), "Bearer " + srcA.issuedWebhookSecret(),
                    null, null, "application/json", null, "10.0.0.1",
                    "{\"hello\":\"world\"}".getBytes(StandardCharsets.UTF_8)));
            assertThat(unk.httpStatus()).isEqualTo(202);

            var bad = ingestion.ingest(new WebhookIngestionService.InboundRequest(
                    srcA.source().webhookEndpointId(), "Bearer " + srcA.issuedWebhookSecret(),
                    null, null, "application/json", null, "10.0.0.1",
                    "{not-json".getBytes(StandardCharsets.UTF_8)));
            assertThat(bad.httpStatus()).isEqualTo(400);

            var notifsA = store.listNotifications("tenant-a", null, 10);
            assertThat(notifsA).hasSize(2);
            assertThat(store.listRejections("tenant-a", 10)).hasSize(1);
            assertThat(store.listAlertInstances("tenant-a", AlertStatus.FIRING, null, null, 10)).hasSize(1);
            assertThat(store.listEvents("tenant-a", null, 10)).hasSize(1);
            assertThat(store.listQuarantine("tenant-a", QuarantineStatus.OPEN, null, 10)).hasSize(1);
            var unknownGroups = store.listUnknownFormatGroups("tenant-a");
            assertThat(unknownGroups).hasSize(1);

            // Option 1 (D2) : agrégats SQL COUNT/GROUP BY et lecture groupée des détections (sans N+1)
            assertThat(store.countSourcesByHealth("tenant-a").get(AmisModels.HealthState.UP)).isEqualTo(1L);
            assertThat(store.countSourcesByHealth("tenant-b").get(AmisModels.HealthState.UNKNOWN)).isEqualTo(1L);
            assertThat(store.countQuarantine("tenant-a", QuarantineStatus.OPEN)).isEqualTo(1L);
            assertThat(store.countQuarantine("tenant-b", QuarantineStatus.OPEN)).isZero();
            assertThat(store.countRejections("tenant-a")).isEqualTo(1L);
            assertThat(store.countRejections("tenant-b")).isZero();
            var batchDet = store.findDetections("tenant-a",
                    notifsA.stream().map(AmisModels.RawNotification::id).toList());
            assertThat(batchDet).hasSize(2);
            assertThat(store.findDetections("tenant-b",
                    notifsA.stream().map(AmisModels.RawNotification::id).toList())).isEmpty();
            assertThat(store.listNotificationsByStructureHash("tenant-a",
                    unknownGroups.getFirst().structureHash(), 5)).hasSize(1);

            // Isolation stricte : tenant-b ne voit aucune donnée de tenant-a
            assertThat(store.listNotifications("tenant-b", null, 10)).isEmpty();
            assertThat(store.listAlertInstances("tenant-b", null, null, null, 10)).isEmpty();
            assertThat(store.listQuarantine("tenant-b", null, null, 10)).isEmpty();
            assertThat(store.listUnknownFormatGroups("tenant-b")).isEmpty();

            // Lot 4 — V24 : parseur déclaratif, shadow, outbox shardée à baux et job de replay sur H2
            var dsl = new AmisModels.DeclarativeParserDefinition(
                    "dsl-1", "tenant-a", "custom-jdbc", "1.0.0", AmisModels.ParserLifecycleState.DRAFT, 50,
                    null, null, List.of("/name"), null,
                    new AmisModels.FieldMapping("/name", List.of(), null),
                    null, null, null, null, null, null, Map.of(), Map.of(),
                    "alice", null, clock.instant(), clock.instant());
            store.saveDeclarativeParser(dsl);
            assertThat(store.findDeclarativeParser("tenant-a", "dsl-1")).isPresent();
            assertThat(store.findDeclarativeParser("tenant-b", "dsl-1")).isEmpty();

            store.saveShadowResult(new AmisModels.ParserShadowResult(
                    "sh-1", "tenant-a", "custom-jdbc", "1.0.0", "n-1", true, 1, 1, null, clock.instant()));
            assertThat(store.listShadowResults("tenant-a", "custom-jdbc", 10)).hasSize(1);

            store.saveOutbox(new AmisModels.OutboxRecord(
                    "ob-1", "tenant-a", 3, "tenant-a:k", AmisOutboxService.TOPIC_NORMALIZED, "ev-1",
                    "{}", AmisModels.OutboxStatus.PENDING, null, null, 0, clock.instant(), null,
                    clock.instant(), null));
            assertThat(store.countOutboxPending("tenant-a")).isEqualTo(1);
            var leased = store.leaseOutboxBatch(3, "w1", clock.instant(), clock.instant().plusSeconds(60), 10);
            assertThat(leased).hasSize(1);
            assertThat(store.leaseOutboxBatch(3, "w2", clock.instant(), clock.instant().plusSeconds(60), 10)).isEmpty();
            // Reprise après expiration du bail
            var recovered = store.leaseOutboxBatch(3, "w2", clock.instant().plusSeconds(65),
                    clock.instant().plusSeconds(125), 10);
            assertThat(recovered).hasSize(1);
            store.markOutboxPublished("ob-1", clock.instant().plusSeconds(66));
            assertThat(store.countOutboxPending("tenant-a")).isZero();

            store.saveReplayJob(new AmisModels.ReplayJob(
                    "rj-1", "tenant-a", AmisModels.ReplayJobStatus.RUNNING, AmisModels.ReplayMode.APPLY,
                    null, null, List.of(), null, null, "custom-jdbc", "1.0.0", "test", 100,
                    0, 0, 0, 0, "op", clock.instant(), clock.instant(), null, null));
            assertThat(store.hasActiveApplyReplay("tenant-a")).isTrue();
            assertThat(store.hasActiveApplyReplay("tenant-b")).isFalse();

            // Intégrité de la chaîne d'audit JDBC
            assertThat(audit.verifyIntegrity("tenant-a").valid()).isTrue();
            jdbc.update("UPDATE amis_audit_entry SET reason = 'tampered' WHERE tenant_id = 'tenant-a' AND seq = 1");
            assertThat(audit.verifyIntegrity("tenant-a").valid()).isFalse();
            assertThat(srcB.source().tenantId()).isEqualTo("tenant-b");
        } finally {
            db.shutdown();
        }
    }
}
