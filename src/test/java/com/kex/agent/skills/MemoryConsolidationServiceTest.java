// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.skills;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.investigation.EpisodicMemory;
import com.kex.agent.investigation.FileIncidentStore;
import com.kex.agent.investigation.IncidentRecord;
import com.kex.agent.investigation.IncidentStore;
import com.kex.agent.mcp.McpServerInfo;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolInfo;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.MemoryService;
import com.kex.agent.memory.MemoryView;
import com.kex.agent.memory.SkillScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class MemoryConsolidationServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void detecte_quasi_doublons_ancres_obsoletes_grappes_d_incidents_et_conflits_sans_muter() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-15T10:00:00Z"), ZoneOffset.UTC);
        SkillsService skills = mock(SkillsService.class);
        MemoryService memory = mock(MemoryService.class);
        McpToolCatalog catalog = mock(McpToolCatalog.class);

        String bodyA = "Vérifier kex_consumer_lag sur le groupe consommateur puis inspecter les partitions lentes "
                + "et confirmer les offsets engagés avant toute escalade DBA.";
        String bodyB = "Vérifier kex_consumer_lag sur le groupe consommateur puis inspecter les partitions lentes "
                + "et confirmer les offsets engagés avant toute escalade.";
        String bodyStale = "Appeler kex_legacy_lag_checker puis kex_consumer_lag pour diagnostiquer.";

        LearningEntry s1 = new LearningEntry("sk-1", "alice", "SKILL", "Lag groupe paiement", bodyA,
                "ok", null, clock.instant(), "APPROVED", "admin", clock.instant(), "ok", null,
                SkillScope.DOMAIN, List.of("lag"), List.of(), 4, clock.instant());
        LearningEntry s2 = new LearningEntry("sk-2", "alice", "SKILL", "Diagnostic retard consommateur", bodyB,
                "ok", null, clock.instant(), "APPROVED", "admin", clock.instant(), "ok", null,
                SkillScope.DOMAIN, List.of("lag"), List.of(), 1, clock.instant());
        LearningEntry s3 = new LearningEntry("sk-3", "alice", "SKILL", "Ancienne procédure", bodyStale,
                "ok", null, clock.instant(), "APPROVED", "admin", clock.instant(), "ok", null,
                SkillScope.DOMAIN, List.of(), List.of(), 0, null);
        given(skills.ranked("alice")).willReturn(List.of(s1, s2, s3));

        McpServerInfo server = new McpServerInfo("kafka-explorer", "Argos", "1.0", "2025", true, "CLOSED",
                List.of(new McpToolInfo("kex_consumer_lag", "lag", Map.of())));
        given(catalog.servers()).willReturn(List.of(server));

        IncidentStore store = new FileIncidentStore(new ObjectMapper(), tempDir.resolve("inc"));
        store.save(new IncidentRecord("INC-1", "alice", "INV-1", clock.instant().minus(Duration.ofDays(5)),
                "KafkaConsumerLagHigh", Map.of("topic", "orders"), "lag", "Verrou table orders",
                List.of("kex_consumer_lag", "db.get_active_locks"), null, "batch arrêté", "bob"));
        store.save(new IncidentRecord("INC-2", "alice", "INV-2", clock.instant().minus(Duration.ofDays(3)),
                "KafkaConsumerLagHigh", Map.of("topic", "orders"), "lag", "Verrou table orders",
                List.of("kex_consumer_lag"), null, "batch arrêté", "bob"));
        store.save(new IncidentRecord("INC-3", "alice", "INV-3", clock.instant().minus(Duration.ofDays(1)),
                "KafkaConsumerLagHigh", Map.of("topic", "orders"), "lag", "Saturation pool DB",
                List.of("kex_consumer_lag"), null, "pool ajusté", "bob"));
        // Incident déjà doté d'un runbook : ignoré pour les grappes sans runbook.
        store.save(new IncidentRecord("INC-4", "alice", "INV-4", clock.instant().minus(Duration.ofDays(1)),
                "DiskFull", Map.of(), "disk", "logs", List.of(), "RB-DISK-01", "purgé", "bob"));
        EpisodicMemory episodic = new EpisodicMemory(store, null, Duration.ofDays(30), clock);

        given(memory.list("alice")).willReturn(List.of(
                new MemoryView("m-2", "retention_orders: 30 jours", "conv-2", clock.instant()),
                new MemoryView("m-1", "retention_orders: 7 jours", "conv-1", clock.instant().minus(Duration.ofDays(1)))));

        var service = new MemoryConsolidationService(skills, memory, episodic, catalog, clock);
        MemoryConsolidationService.ConsolidationReport report = service.analyze("alice");

        assertThat(report.totalProposals()).isEqualTo(4);
        assertThat(report.quasiDuplicates()).singleElement().satisfies(dup -> {
            assertThat(dup.firstId()).isEqualTo("sk-1");
            assertThat(dup.secondId()).isEqualTo("sk-2");
            assertThat(dup.similarity()).isGreaterThanOrEqualTo(0.70);
        });
        assertThat(report.staleAnchors()).singleElement().satisfies(stale -> {
            assertThat(stale.skillId()).isEqualTo("sk-3");
            assertThat(stale.missingTools()).containsExactly("kex_legacy_lag_checker");
        });
        assertThat(report.recurringIncidentClusters()).singleElement().satisfies(cluster -> {
            assertThat(cluster.alertName()).isEqualTo("KafkaConsumerLagHigh");
            assertThat(cluster.incidentCount()).isEqualTo(3);
            assertThat(cluster.distinctInvestigations()).isEqualTo(3);
            assertThat(cluster.commonTools()).startsWith("kex_consumer_lag");
        });
        assertThat(report.factConflicts()).singleElement().satisfies(conflict -> {
            assertThat(conflict.existingId()).isEqualTo("m-1");
            assertThat(conflict.normalizedKey()).isEqualTo("retention_orders::value");
        });

        // Matérialisation explicite d'un brouillon PENDING (jamais auto-approuvé).
        LearningEntry pending = new LearningEntry("sk-draft", "alice", "SKILL",
                "Runbook proposé — KafkaConsumerLagHigh", "md", "ev", "INC-1", clock.instant(),
                "PENDING", null, null, null);
        given(skills.propose(eq("alice"), eq("Runbook proposé — KafkaConsumerLagHigh"), any(), any(),
                any(), eq(null), eq(SkillScope.DOMAIN), eq(List.of("KafkaConsumerLagHigh")))).willReturn(pending);

        LearningEntry created = service.materializeRunbookDraft("alice", "KafkaConsumerLagHigh");
        assertThat(created.status()).isEqualTo("PENDING");
        verify(skills).propose(eq("alice"), eq("Runbook proposé — KafkaConsumerLagHigh"), any(), any(),
                any(), eq(null), eq(SkillScope.DOMAIN), eq(List.of("KafkaConsumerLagHigh")));

        assertThatThrownBy(() -> service.materializeRunbookDraft("alice", " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.materializeRunbookDraft("alice", "AlerteInconnue"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void reste_silencieux_quand_les_dependances_optionnelles_sont_absentes() {
        SkillsService skills = mock(SkillsService.class);
        given(skills.ranked("alice")).willReturn(List.of());
        var service = new MemoryConsolidationService(skills, (MemoryService) null, (EpisodicMemory) null,
                (McpToolCatalog) null, Clock.systemUTC());

        MemoryConsolidationService.ConsolidationReport report = service.analyze("alice");

        assertThat(report.totalProposals()).isZero();
        assertThat(MemoryConsolidationService.extractToolAnchors(null)).isEmpty();
        assertThat(MemoryConsolidationService.jaccard(java.util.Set.of(), java.util.Set.of("a"))).isZero();
    }
}
