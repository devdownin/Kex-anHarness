// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.harness;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.LongTermMemoryService;
import com.kex.agent.memory.MemoryProperties;
import com.kex.agent.memory.SkillProbe;
import com.kex.agent.memory.SkillScope;
import com.kex.agent.skills.SkillCurator;
import com.kex.agent.skills.SkillsService;
import com.kex.agent.tools.ToolResultPreview;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HarnessSimP0P1Test {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final Instant NOW = Instant.parse("2026-11-29T16:00:00Z");

    @Test
    void troncature_tete_et_queue_conserve_entete_et_erreur_terminale() {
        String head = "HEADER_START_MARKER\n";
        String middle = "x".repeat(2000);
        String tail = "\nFATAL_TERMINAL_ERROR: connection refused";
        String bounded = ToolResultPreview.bound(head + middle + tail, 300);

        assertThat(bounded.length()).isLessThanOrEqualTo(300);
        assertThat(bounded).startsWith("HEADER_START_MARKER");
        assertThat(bounded).contains("TRUNCATED originalCharacters=");
        assertThat(bounded).endsWith("FATAL_TERMINAL_ERROR: connection refused");
    }

    @Test
    void skill_probe_provenance_et_detection_competences_non_verifiees_sur_modele_cible() throws Exception {
        var runRef = new SkillProbe.Run(List.of("kex_list_topics"), 0, 100, 20, "STOP", "ok", null, List.of());
        var runCand = new SkillProbe.Run(List.of("kex_list_topics", "kex_consumer_lag"), 0, 110, 25, "STOP", "ok", null, List.of("s1"));
        var prov = new SkillProbe.Provenance("openai", "gemma-4-e4b-it", "lag non vérifié", List.of("appelle kex_consumer_lag"));
        SkillProbe probe = SkillProbe.of(NOW, "admin", "Vérifie le lag",
                List.of(runRef, runRef), List.of(runCand, runCand), "s1", true,
                new SkillProbe.Setting(List.of(), List.of(), List.of(), false), prov);

        assertThat(probe.provenance()).isNotNull();
        assertThat(probe.provenance().model()).isEqualTo("gemma-4-e4b-it");
        assertThat(probe.provenance().rootCause()).isEqualTo("lag non vérifié");

        // Rétrocompatibilité JSON : un rejeu sans champ provenance se relit sans erreur.
        String legacyJson = JSON.writeValueAsString(new SkillProbe(NOW, "admin", "req",
                List.of(runRef), List.of(runCand), List.of(), List.of(), List.of(), null, List.of(), List.of(), List.of()));
        SkillProbe decoded = JSON.readValue(legacyJson, SkillProbe.class);
        assertThat(decoded.provenance()).isNull();

        // SkillCurator.unverifiedForModel détecte une compétence validée sur un autre modèle.
        var skills = mock(SkillsService.class);
        var memory = mock(LongTermMemoryService.class);
        var entry = new LearningEntry("s1", "ops", "SKILL", "Revue lag", "md", "ev",
                "c1", NOW, "APPROVED", "admin", NOW, "ok", null,
                SkillScope.DOMAIN, List.of("lag"), List.of(probe), 1, NOW);
        when(skills.ranked("ops")).thenReturn(List.of(entry));

        var props = new MemoryProperties(true, 200, 500, java.time.Duration.ofDays(30),
                new MemoryProperties.Skills(5, 3, 3000, java.time.Duration.ofDays(90),
                        new MemoryProperties.Probe(java.util.Set.of()), 12000));
        when(memory.durable("ops", null, null, true)).thenReturn(com.kex.agent.memory.DurableContext.EMPTY);
        when(skills.injectable("ops", null, null, props.skills())).thenReturn(List.of());
        var curator = new SkillCurator(skills, memory, "sys", props, Clock.fixed(NOW, ZoneOffset.UTC), "claude-sonnet-4");
        assertThat(curator.unverifiedForModel("ops", "gemma-4-e4b-it")).isEmpty();
        assertThat(curator.unverifiedForModel("ops", "claude-sonnet-4")).hasSize(1);

        var curation = curator.curate("ops");
        assertThat(curation.currentModel()).isEqualTo("claude-sonnet-4");
        assertThat(curation.unverifiedForModel()).hasSize(1);
    }

    @Test
    void skill_probe_service_multi_modele_transmet_route_id_et_enregistre_provenance() {
        var skills = mock(SkillsService.class);
        var agent = mock(com.kex.agent.agent.AgentService.class);
        var candidate = new LearningEntry("s-route", "ops", "SKILL", "Vérif lag", "md", "ev",
                "c1", NOW, "PENDING", null, null, null, null, SkillScope.DOMAIN, List.of("lag"), List.of(), 0, null);
        when(skills.pending("s-route")).thenReturn(candidate);
        var probeAns = new com.kex.agent.agent.AgentProbe(
                new com.kex.agent.agent.AgentAnswer("c", "ok", List.of(), null, "STOP", List.of(), null), List.of("s-route"));
        when(agent.probe("ops", "Vérifie le lag", java.util.Set.of("kex_list_topics"), null, "DIAGNOSTIC"))
                .thenReturn(probeAns);
        when(agent.probe("ops", "Vérifie le lag", java.util.Set.of("kex_list_topics"), candidate, "DIAGNOSTIC"))
                .thenReturn(probeAns);
        when(skills.injectable(org.mockito.ArgumentMatchers.eq("ops"), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.any())).thenReturn(List.of(candidate));
        when(skills.attachProbe(org.mockito.ArgumentMatchers.eq("s-route"), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> {
                    SkillProbe p = inv.getArgument(1);
                    return new LearningEntry(candidate.id(), candidate.owner(), candidate.kind(), candidate.title(),
                            candidate.markdown(), candidate.evidence(), candidate.conversationId(), candidate.createdAt(),
                            candidate.status(), null, null, null, null, candidate.scope(), candidate.triggers(),
                            List.of(p), 0, null);
                });

        var limits = new MemoryProperties.Skills(5, 3, 3000, java.time.Duration.ofDays(90),
                new MemoryProperties.Probe(java.util.Set.of("kex_list_topics")), 12000);
        var service = new com.kex.agent.skills.SkillProbeService(skills, agent, limits,
                Clock.fixed(NOW, ZoneOffset.UTC), "openai", "gemma-4-e4b-it");

        LearningEntry updated = service.probe("s-route", "Vérifie le lag", 1, "admin",
                "lag ignoré", List.of("appelle kex_list_topics"), "DIAGNOSTIC");

        assertThat(updated.probes()).hasSize(1);
        assertThat(updated.probes().getFirst().provenance()).isNotNull();
        assertThat(updated.probes().getFirst().provenance().model()).isEqualTo("route:DIAGNOSTIC");
        assertThat(updated.probes().getFirst().provenance().rootCause()).isEqualTo("lag ignoré");
    }

    @Test
    void completion_gate_intercepte_echec_non_signale_et_respecte_borne_anti_deadlock() {
        var gate = new CompletionGate(1);
        var failedCall = new AgentEvent.ToolCall("kex_consumer_lag", 120, true);

        // Échec d'outil non mentionné -> intercepté.
        var rejected = gate.evaluate("Tout est nominal sur le cluster.", "Quel est le lag ?",
                List.of(failedCall), List.of(), true, 0);
        assertThat(rejected.intercept()).isTrue();
        assertThat(rejected.reason()).isEqualTo("LAST_TOOL_FAILED");

        // Même cas mais plafond atteint -> laisse passer (anti-deadlock).
        var capped = gate.evaluate("Tout est nominal sur le cluster.", "Quel est le lag ?",
                List.of(failedCall), List.of(), true, 1);
        assertThat(capped.intercept()).isFalse();

        // Échec explicitement mentionné -> laisse passer.
        var honest = gate.evaluate("L'outil kex_consumer_lag a retourné une erreur, le lag est non mesuré.",
                "Quel est le lag ?", List.of(failedCall), List.of(), true, 0);
        assertThat(honest.intercept()).isFalse();

        // Chiffres avancés sans aucun outil alors que des outils sont disponibles -> intercepté.
        var ungrounded = gate.evaluate("Le lag mesuré est de 4820 messages sur orders.",
                "Quel est le lag sur orders ?", List.of(), List.of(), true, 0);
        assertThat(ungrounded.intercept()).isTrue();
        assertThat(ungrounded.reason()).isEqualTo("UNGROUNDED_WITHOUT_TOOLS");

        assertThatThrownBy(() -> new CompletionGate(0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void tool_budget_reminder_emet_une_seule_fois_au_seuil_de_80_pourcent() {
        var reminder = ToolBudgetReminder.defaultAtEightyPercent(10);
        assertThat(reminder.check(7)).isEmpty();
        assertThat(reminder.alreadyFired()).isFalse();

        var notice = reminder.check(8);
        assertThat(notice).isPresent();
        assertThat(notice.get()).contains("2 appel(s) sur 10");
        assertThat(reminder.alreadyFired()).isTrue();

        // Ne se déclenche plus ensuite.
        assertThat(reminder.check(9)).isEmpty();

        // Silencieux si le plafond est trop petit (< 4).
        assertThat(ToolBudgetReminder.defaultAtEightyPercent(3).check(2)).isEmpty();
    }

    @Test
    void self_improvement_memory_regroupe_fusionne_et_relit_journal_versionne() throws Exception {
        var a1 = new SelfImprovementMemory.Attempt(1, true, "Première tentative", List.of("A.java"),
                List.of("t1", "t2"), List.of("t1"), List.of("t2"), 1, 2, "coding", "gemma-4", NOW);
        var a2 = new SelfImprovementMemory.Attempt(2, true, "Seconde tentative", List.of("B.java"),
                List.of("t2"), List.of(), List.of("t2"), 1, 2, "coding", "gemma-4", NOW);
        var a3 = new SelfImprovementMemory.Attempt(3, true, "Doublon à fusionner", List.of("C.java"),
                List.of("t3"), List.of("t3"), List.of(), 2, 2, "coding", "claude", NOW);

        var sim = SelfImprovementMemory.empty()
                .recordAttempt("Premature completion", a1)
                .recordAttempt("  premature   completion ", a2)
                .recordAttempt("Early stop", a3);

        assertThat(sim.problems()).hasSize(2);
        assertThat(sim.problems().getFirst().attempts()).hasSize(2);
        assertThat(sim.unresolvedPredictions()).containsExactly("t2");

        var merged = sim.merge("P2", "P1");
        assertThat(merged.problems()).hasSize(1);
        assertThat(merged.problems().getFirst().attempts()).hasSize(3);
        assertThat(merged.aliases()).containsEntry("P2", "P1");

        // Vérifie que le journal versionné docs/harness-sim.json respecte strictement le schéma.
        String raw = Files.readString(Path.of("docs/harness-sim.json"));
        SelfImprovementMemory repoSim = JSON.readValue(raw, SelfImprovementMemory.class);
        assertThat(repoSim.problems()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(repoSim.unresolvedPredictions()).isEmpty();
    }
}
