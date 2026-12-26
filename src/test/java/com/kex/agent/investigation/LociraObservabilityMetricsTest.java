// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.harness.SessionDeltaTracker;
import com.kex.agent.memory.FileLearningRepository;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.SkillScope;
import com.kex.agent.skills.SkillsService;
import com.kex.agent.tools.ToolOutputScrubber;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Vérifie l'émission des compteurs Micrometer à faible cardinalité pour la déduplication delta,
 * le rappel hybride 5 canaux et la consolidation gouvernée.
 */
class LociraObservabilityMetricsTest {

    private static final Instant NOW = Instant.parse("2026-10-20T12:00:00Z");
    private static final Clock FIXED = Clock.fixed(NOW, ZoneOffset.UTC);

    @TempDir
    Path tempDir;

    @Test
    void la_deduplication_delta_enregistre_blocs_caracteres_economises_et_reinitialisations() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        SessionDeltaTracker tracker = new SessionDeltaTracker(true, 16, registry);

        SessionDeltaTracker.Turn t1 = tracker.beginTurn("ops:c1");
        String body = "Charte d'exploitation complète pour le cluster production.";
        assertThat(t1.checkOrRecord("charter", body, new LinkedHashMap<>())).isEmpty();

        SessionDeltaTracker.Turn t2 = tracker.beginTurn("ops:c1");
        assertThat(t2.checkOrRecord("charter", body, new LinkedHashMap<>())).hasValue(1);

        tracker.clear("ops:c1");

        assertThat(registry.get("kex.harness.delta.blocks").tag("outcome", "delivered").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("kex.harness.delta.blocks").tag("outcome", "omitted").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("kex.harness.delta.chars.saved").counter().count()).isEqualTo(body.length());
        assertThat(registry.get("kex.harness.delta.clears").counter().count()).isEqualTo(1.0);
    }

    @Test
    void le_rappel_hybride_et_la_consolidation_enregistrent_leurs_compteurs_micrometer() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        FileIncidentStore store = new FileIncidentStore(new ObjectMapper().findAndRegisterModules(),
                tempDir.resolve("incidents.json"));
        for (int i = 1; i <= 3; i++) {
            store.save(new IncidentRecord("INC-" + i, "ops", "INV-" + i, NOW.minus(Duration.ofDays(i)),
                    "KafkaConsumerLagHigh", Map.of("service", "orders"),
                    "lag élevé sur orders", "verrou table orders", List.of("kex_consumer_lag"), null, "ok", "sre"));
        }

        EmbeddingModel failing = new EmbeddingModel() {
            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                throw new IllegalStateException("offline");
            }

            @Override
            public float[] embed(Document document) {
                throw new IllegalStateException("offline");
            }
        };
        EpisodicMemory episodic = new EpisodicMemory(store, new ToolOutputScrubber(), Duration.ofDays(30), FIXED,
                failing, registry);

        var matches = episodic.searchHybrid("ops", "KafkaConsumerLagHigh", Map.of("service", "orders"),
                "lag orders", TopologyGraph.EMPTY, 5);
        assertThat(matches).isNotEmpty();
        assertThat(registry.get("kex.recall.intent").tag("intent", "incident_diagnosis").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("kex.recall.channel.hits").tag("channel", "lexical").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("kex.recall.vector.fallback").counter().count()).isEqualTo(1.0);

        FileLearningRepository learningRepo = new FileLearningRepository(new ObjectMapper().findAndRegisterModules(),
                tempDir.resolve("learning.json"), 50);
        SkillsService skills = new SkillsService(learningRepo, FIXED);
        String dupText = "Toujours inspecter le lag partition par partition puis vérifier les verrous actifs PostgreSQL.";
        LearningEntry s1 = skills.propose("ops", "Lag A", dupText, "ev", null, null, SkillScope.DOMAIN, List.of("lag"));
        skills.review(s1.id(), true, "admin", "ok");
        LearningEntry s2 = skills.propose("ops", "Lag B", dupText, "ev", null, null, SkillScope.DOMAIN, List.of("lag"));
        skills.review(s2.id(), true, "admin", "ok");

        MemoryConsolidationService consolidation = new MemoryConsolidationService(
                skills, null, episodic, null, FIXED, registry);
        var report = consolidation.analyze("ops");
        assertThat(report.quasiDuplicates()).hasSize(1);
        assertThat(report.recurringIncidentClusters()).hasSize(1);

        var draft = consolidation.materializeRunbookDraft("ops", "KafkaConsumerLagHigh");
        assertThat(draft.status()).isEqualTo("PENDING");

        assertThat(registry.get("kex.memory.consolidation.runs").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("kex.memory.consolidation.proposals").tag("kind", "quasi_duplicate").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("kex.memory.consolidation.proposals").tag("kind", "incident_cluster").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("kex.memory.consolidation.drafts").counter().count()).isEqualTo(1.0);
    }
}
