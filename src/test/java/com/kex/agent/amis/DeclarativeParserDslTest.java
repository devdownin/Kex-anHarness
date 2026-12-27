// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.amis.AmisModels.DeclarativeParserDefinition;
import com.kex.agent.amis.AmisModels.DslTransformStep;
import com.kex.agent.amis.AmisModels.FieldMapping;
import com.kex.agent.amis.AmisModels.ParseResult;
import com.kex.agent.amis.AmisModels.ParseStatus;
import com.kex.agent.amis.AmisModels.ParserLifecycleState;
import com.kex.agent.amis.AmisModels.SourceType;
import com.kex.agent.tools.ToolOutputScrubber;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests du DSL déclaratif sûr (§8.3) : JSON Pointer RFC 6901, liste blanche des transformations,
 * immunité ReDoS via RE2/J, cycle de vie {@code DRAFT -> TESTED -> SHADOW -> ACTIVE -> DEPRECATED
 * -> RETIRED}, principe des quatre yeux et observation {@code SHADOW} sans émission d'événement.
 */
class DeclarativeParserDslTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-27T09:00:00Z"), ZoneOffset.UTC);

    @Test
    void compile_et_execute_toutes_les_transformations_liste_blanche_et_immunite_redos_re2j() throws Exception {
        DeclarativeParserDefinition def = new DeclarativeParserDefinition(
                "p-1", "tenant-a", "custom-pager", "1.0.0", ParserLifecycleState.ACTIVE, 50,
                null, null, List.of("/items"), "/items",
                new FieldMapping("/title", List.of(
                        new DslTransformStep("trim", null, null, null, null, null),
                        new DslTransformStep("regex_extract", null, null, "\\[([A-Z0-9_]+)\\]", 1, null)),
                        null),
                new FieldMapping("/state", List.of(
                        new DslTransformStep("lowercase", null, null, null, null, null),
                        new DslTransformStep("map_lookup", Map.of("open", "firing", "ack", "firing", "done", "resolved"),
                                "unknown", null, null, null)),
                        null),
                new FieldMapping("/missing_sev", List.of(
                        new DslTransformStep("coalesce", null, "unknown", null, null, List.of("/prio")),
                        new DslTransformStep("uppercase", null, null, null, null, null),
                        new DslTransformStep("map_lookup", Map.of("P1", "critical", "P2", "high"), "unknown", null, null, null)),
                        null),
                new FieldMapping("/ts_ms", List.of(
                        new DslTransformStep("epoch_ms_parse", null, null, null, null, null)), null),
                new FieldMapping("/end_iso", List.of(
                        new DslTransformStep("iso8601_parse", null, null, null, null, null)), null),
                new FieldMapping("/msg", List.of(new DslTransformStep("trim", null, null, null, null, null)), null),
                null,
                Map.of("service", "/svc"),
                Map.of("runbook", "/url"),
                "alice", "bob", clock.instant(), clock.instant());

        AlertPayloadParser compiled = DeclarativeParserDsl.compile(def);
        JsonNode payload = mapper.readTree("""
                {"items":[{
                  "title": "  [KAFKA_LAG_HIGH] partition 3  ",
                  "state": "OPEN",
                  "prio": "p1",
                  "ts_ms": 1735286400000,
                  "end_iso": "2026-12-27T09:05:00Z",
                  "msg": "  Lag > 5000  ",
                  "svc": "orders",
                  "url": "https://runbook.local/lag"
                }]}""");

        assertThat(compiled.supports(payload, null).supported()).isTrue();
        ParseResult res = compiled.parse(payload, new AlertPayloadParser.ParseContext(null, 500));
        assertThat(res.status()).isEqualTo(ParseStatus.SUCCESS);
        assertThat(res.extracted()).hasSize(1);
        var a = res.extracted().getFirst();
        assertThat(a.name()).isEqualTo("KAFKA_LAG_HIGH");
        assertThat(a.statusRaw()).isEqualTo("firing");
        assertThat(a.severityRaw()).isEqualTo("critical");
        assertThat(a.startsAtRaw()).isEqualTo("2024-12-27T08:00:00Z");
        assertThat(a.endsAtRaw()).isEqualTo("2026-12-27T09:05:00Z");
        assertThat(a.labels()).containsEntry("service", "orders");

        // Test ReDoS (§20.1) : motif pathologique (a+)+b sur 500 'a' + 'c' en temps linéaire RE2/J (< 200 ms)
        DeclarativeParserDefinition redosDef = new DeclarativeParserDefinition(
                "p-redos", "tenant-a", "redos-safe", "1.0.0", ParserLifecycleState.DRAFT, 50,
                null, null, List.of("/text"), null,
                new FieldMapping("/text", List.of(
                        new DslTransformStep("regex_extract", null, "fallback", "(a+)+b", 0, null)), null),
                null, null, null, null, null, null, Map.of(), Map.of(),
                "alice", null, clock.instant(), clock.instant());
        AlertPayloadParser redosParser = DeclarativeParserDsl.compile(redosDef);
        JsonNode evil = mapper.readTree("{\"text\":\"" + "a".repeat(500) + "c\"}");
        long t0 = System.nanoTime();
        ParseResult redosRes = redosParser.parse(evil, new AlertPayloadParser.ParseContext(null, 500));
        long elapsedMs = Duration.ofNanos(System.nanoTime() - t0).toMillis();
        assertThat(elapsedMs).isLessThan(200L);
        assertThat(redosRes.extracted().getFirst().name()).isEqualTo("fallback");
    }

    @Test
    void rejette_toute_transformation_hors_liste_blanche_fail_closed() {
        for (String forbidden : List.of("spel", "groovy", "javascript", "eval", "shell")) {
            DeclarativeParserDefinition bad = new DeclarativeParserDefinition(
                    "p-bad", "tenant-a", "bad", "1.0.0", ParserLifecycleState.DRAFT, 50,
                    null, null, List.of("/name"), null,
                    new FieldMapping("/name", List.of(
                            new DslTransformStep(forbidden, null, null, null, null, null)), null),
                    null, null, null, null, null, null, Map.of(), Map.of(),
                    "alice", null, clock.instant(), clock.instant());
            assertThatThrownBy(() -> DeclarativeParserDsl.compile(bad))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("hors liste blanche");
        }
    }

    @Test
    void gouvernance_quatre_yeux_et_observation_shadow_sans_emission_d_alerte() throws Exception {
        InMemoryAmisStore store = new InMemoryAmisStore();
        AmisAuditService audit = new AmisAuditService(store, clock);
        AmisMetrics metrics = new AmisMetrics(new SimpleMeterRegistry());
        DeclarativeParserService dslService = new DeclarativeParserService(store, audit, metrics, clock);

        var cmd = new DeclarativeParserService.CreateDeclarativeParserCommand(
                "vendor-x", "1.0.0", 50, null, null, List.of("/vendor", "/code"), null,
                new FieldMapping("/code", List.of(), null),
                new FieldMapping("/kind", List.of(new DslTransformStep("map_lookup",
                        Map.of("PROBLEM", "firing"), "unknown", null, null, null)), null),
                new FieldMapping("/lvl", List.of(), null),
                null, null, null, null, Map.of(), Map.of());

        DeclarativeParserDefinition draft = dslService.createDraft("tenant-a", "alice", cmd);
        assertThat(draft.status()).isEqualTo(ParserLifecycleState.DRAFT);

        // Saut direct DRAFT -> ACTIVE interdit
        assertThatThrownBy(() -> dslService.transition("tenant-a", "bob", draft.id(),
                ParserLifecycleState.ACTIVE, "skip", List.of()))
                .isInstanceOf(IllegalStateException.class);

        JsonNode sample = mapper.readTree("{\"vendor\":\"X\",\"code\":\"DiskFull\",\"kind\":\"PROBLEM\",\"lvl\":\"critical\"}");
        dslService.transition("tenant-a", "alice", draft.id(), ParserLifecycleState.TESTED, null, List.of(sample));
        dslService.transition("tenant-a", "alice", draft.id(), ParserLifecycleState.SHADOW, "observe", null);

        // En SHADOW : le payload réel est observé dans parser_shadow_result mais mis en quarantaine
        // (aucun AlertEvent n'est émis par le parseur SHADOW !).
        AmisProperties props = AmisProperties.DEFAULTS;
        AmisSecretStore secrets = new AmisSecretStore(props, clock);
        SourceRegistryService sources = new SourceRegistryService(store, new AmisEndpointValidator(props),
                secrets, audit, metrics, props, clock);
        var src = sources.create("tenant-a", "admin", new SourceRegistryService.CreateSourceCommand(
                "wh-x", "Vendor X", SourceType.ALERTMANAGER, null, null, "PRODUCTION", null,
                true, null, null, null, null, null, Map.of(), List.of(), Map.of(), null, null, null,
                null, null, null, null, null, null, null, null, List.of(), null));
        ParserRegistry registry = new ParserRegistry(List.of(new AlertmanagerV4Parser(), new GenericAlertParser()));
        AlertLifecycleService lifecycle = new AlertLifecycleService(store, registry,
                new CanonicalNormalizer(props, new ToolOutputScrubber()), sources, audit, metrics,
                clock, dslService, null);
        WebhookIngestionService ingestion = new WebhookIngestionService(store, secrets, sources, lifecycle,
                audit, metrics, new ToolOutputScrubber(), props, mapper, clock);

        byte[] body = "{\"vendor\":\"X\",\"code\":\"DiskFull\",\"kind\":\"PROBLEM\",\"lvl\":\"critical\"}"
                .getBytes(StandardCharsets.UTF_8);
        var outcome = ingestion.ingest(new WebhookIngestionService.InboundRequest(
                src.source().webhookEndpointId(), "Bearer " + src.issuedWebhookSecret(), null, null,
                "application/json", null, "10.0.0.1", body));
        assertThat(outcome.httpStatus()).isEqualTo(202);
        assertThat(store.listEvents("tenant-a", null, 10)).isEmpty(); // SHADOW n'émet JAMAIS d'AlertEvent
        assertThat(dslService.shadowReport("tenant-a", "vendor-x", 10).totalObserved()).isEqualTo(1);

        // Principe des quatre yeux : l'auteur 'alice' ne peut pas promouvoir en ACTIVE !
        assertThatThrownBy(() -> dslService.transition("tenant-a", "alice", draft.id(),
                ParserLifecycleState.ACTIVE, "self-promote", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("quatre yeux");

        // Un second PARSER_ADMIN 'bob' promeut en ACTIVE -> le trafic suivant produit une alerte !
        DeclarativeParserDefinition active = dslService.transition("tenant-a", "bob", draft.id(),
                ParserLifecycleState.ACTIVE, "validated after shadow", null);
        assertThat(active.status()).isEqualTo(ParserLifecycleState.ACTIVE);
        assertThat(active.promotedBy()).isEqualTo("bob");

        ingestion.ingest(new WebhookIngestionService.InboundRequest(
                src.source().webhookEndpointId(), "Bearer " + src.issuedWebhookSecret(), null, null,
                "application/json", null, "10.0.0.1", body));
        assertThat(store.listAlertInstances("tenant-a", null, null, null, 10)).hasSize(1);
        assertThat(store.listAlertInstances("tenant-a", null, null, null, 10).getFirst().alertName())
                .isEqualTo("DiskFull");
    }
}
