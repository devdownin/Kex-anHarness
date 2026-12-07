// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.kex.agent.investigation.OperationalMemory.Validation;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.LearningEvidence;
import com.kex.agent.memory.MemoryView;
import com.kex.agent.supervision.AuditEntry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OperationalMemoryTest {

    static final Instant T0 = Instant.parse("2026-12-01T08:00:00Z");
    static final Instant T1 = T0.plusSeconds(3600);
    static final Instant T2 = T1.plusSeconds(3600);

    static LearningEntry skill(String id, String title, String status, String reviewedBy, Instant reviewedAt, String reason,
                               String conversation, LearningEvidence verification) {
        return new LearningEntry(id, "t", "SKILL", title, "# " + title + "\n\nétapes", "preuve", conversation, T0, status,
                reviewedBy, reviewedAt, reason, verification);
    }

    static AuditEntry audit(Instant at, String actor, String action, String result) {
        return new AuditEntry("a-" + at + action, at, actor, action, null, null, null, "policy-v1", result, "c", null);
    }

    @Test
    void une_competence_approuvee_dit_qui_la_proposee_et_qui_la_validee_depuis_laudit() {
        var entry = skill("sk-1", "RB-LAG-01 — Rattraper un lag", "APPROVED", "alice", T2, "rejeu concluant", null, null);
        var item = OperationalMemory.skill(entry, List.of(
                audit(T0, "bob", "Compétence proposée", "sk-1"),
                audit(T2, "alice", "Compétence approuvée", "sk-1 : rejeu concluant"),
                audit(T1, "carol", "Compétence approuvée", "sk-10 : autre compétence"),
                audit(T1, "eve", "Politique modifiée", "sk-1")));

        assertThat(item.validation()).isEqualTo(Validation.VALIDATED);
        assertThat(item.proposedBy()).isEqualTo("bob");
        assertThat(item.validatedBy()).isEqualTo("alice");
        assertThat(item.validatedAt()).isEqualTo(T2);
        assertThat(item.refs()).containsEntry("runbook_id", "RB-LAG-01");
        // sk-10 ne concerne pas sk-1, et une action étrangère aux compétences n'entre pas.
        assertThat(item.history()).extracting(OperationalMemory.Step::action)
                .containsExactly("Compétence proposée", "Compétence approuvée");
        assertThat(item.history().getLast().reason()).isEqualTo("rejeu concluant");
        assertThat(item.history()).extracting(OperationalMemory.Step::source).containsOnly("audit");
    }

    @Test
    void sans_audit_la_fiche_suffit_et_un_auteur_absent_reste_absent() {
        var pending = OperationalMemory.skill(skill("sk-2", "Redémarrer", "PENDING", null, null, null, null, null), List.of());
        assertThat(pending.validation()).isEqualTo(Validation.PENDING);
        assertThat(pending.proposedBy()).isNull();
        assertThat(pending.validatedBy()).isNull();
        assertThat(pending.refs()).isEmpty();
        assertThat(pending.history()).singleElement().satisfies(step -> {
            assertThat(step.source()).isEqualTo("enregistrement");
            assertThat(step.reason()).isEqualTo("auteur non enregistré");
        });

        var fromConversation = OperationalMemory.skill(skill("sk-3", "x", "REJECTED", "alice", T1, "destructif", "conv-9", null),
                List.of());
        assertThat(fromConversation.validation()).isEqualTo(Validation.REJECTED);
        assertThat(fromConversation.validatedBy()).isNull();
        assertThat(fromConversation.refs()).containsEntry("conversation_id", "conv-9");
        assertThat(fromConversation.history()).extracting(OperationalMemory.Step::action, OperationalMemory.Step::reason)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("Compétence proposée", "tirée de la conversation conv-9"),
                        org.assertj.core.groups.Tuple.tuple("Compétence rejetée", "destructif"));

        var verified = new LearningEvidence("SUCCESS", "task-1", T0, null, List.of(), "v1", Map.of(), List.of(), List.of());
        var fromTask = OperationalMemory.skill(skill("sk-4", "y", "APPROVED", "alice", T1, "ok", "task-1", verified), List.of());
        assertThat(fromTask.proposedBy()).isEqualTo("agent");
        assertThat(fromTask.validatedBy()).isEqualTo("alice");
        assertThat(fromTask.history().getFirst().reason()).isEqualTo("tirée d'une tâche vérifiée");
    }

    @Test
    void une_competence_retiree_ne_fait_pas_passer_le_retrait_pour_lapprobation() {
        var retired = skill("sk-5", "z", "RETIRED", "dave", T2, "obsolète", null, null);
        var withoutAudit = OperationalMemory.skill(retired, List.of());
        assertThat(withoutAudit.validation()).isEqualTo(Validation.RETIRED);
        assertThat(withoutAudit.validatedBy()).isNull();
        assertThat(withoutAudit.history().getLast().action()).isEqualTo("Compétence retirée");

        var withAudit = OperationalMemory.skill(retired, List.of(audit(T1, "alice", "Compétence approuvée", "sk-5 : ok"),
                audit(T2, "dave", "Compétence retirée", "sk-5 : obsolète")));
        assertThat(withAudit.validatedBy()).isEqualTo("alice");
        // La revue de la fiche est déjà dans l'audit : elle n'est pas comptée deux fois.
        assertThat(withAudit.history()).extracting(OperationalMemory.Step::action)
                .containsExactly("Compétence proposée", "Compétence approuvée", "Compétence retirée");
    }

    @Test
    void les_compartiments_separent_valide_propose_et_indisponible() {
        var incident = new IncidentRecord("INC-1", "t", "INV-1", T1, "Lag", Map.of("topic", "orders"), "lag", "rebalance",
                List.of("kex_consumer_lag"), "RB-LAG-01", "Confirmée par alice : ok", "alice");
        var legacy = new IncidentRecord("INC-0", "t", "INV-0", T0, "Lag", Map.of(), "lag", "verrou", List.of(), null, "ok");
        var fact = new MemoryView("f-1", "billing redémarre le lundi", "conv-1", T0);

        var view = OperationalMemory.build(T2, List.of(), List.of(incident, legacy), null, List.of(fact),
                List.of(audit(T0, "x", "y", "z")));

        assertThat(view.auditWindow()).isEqualTo(1);
        assertThat(view.compartments()).extracting(OperationalMemory.Compartment::name)
                .containsExactly("runbooks", "incidents", "facts");
        var incidents = view.compartments().get(1).items();
        assertThat(incidents).extracting(OperationalMemory.Item::validation).containsOnly(Validation.VALIDATED);
        assertThat(incidents.get(0).validatedBy()).isEqualTo("alice");
        assertThat(incidents.get(0).refs()).containsEntry("runbook_id", "RB-LAG-01").containsEntry("investigation_id", "INV-1");
        // Un incident antérieur reste validé par construction, mais son validateur n'est pas inventé.
        assertThat(incidents.get(1).validatedBy()).isNull();
        assertThat(incidents.get(1).refs()).doesNotContainKey("runbook_id");
        var facts = view.compartments().get(2).items();
        assertThat(facts).singleElement().satisfies(item -> {
            assertThat(item.validation()).isEqualTo(Validation.AGENT_WRITTEN);
            assertThat(item.validatedBy()).isNull();
            assertThat(item.refs()).containsEntry("conversation_id", "conv-1");
        });

        var off = OperationalMemory.build(T2, null, null, "investigations éteintes", null, null);
        assertThat(off.compartments().get(1).available()).isFalse();
        assertThat(off.compartments().get(1).reason()).isEqualTo("investigations éteintes");
        assertThat(off.compartments().get(0).items()).isEmpty();
        assertThat(off.auditWindow()).isZero();
        assertThat(OperationalMemory.fact(new MemoryView("f-2", "x".repeat(300), null, T0)).title()).hasSize(241);
    }
}
