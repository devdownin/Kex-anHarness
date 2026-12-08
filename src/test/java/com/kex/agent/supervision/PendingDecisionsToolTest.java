// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

class PendingDecisionsToolTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant AT = Instant.parse("2026-12-08T10:00:00Z");

    private static Decision decision(String id, List<Observation> observations, Simulation simulation) {
        return new Decision(id, "cycle-1", "anomaly-1", "order-integration", "Order Integration",
                Capability.RESTART_CONSUMER, "Résorber le retard", "contexte", "Redémarrer billing-consumer",
                observations, "Interruption brève", 0.72, DecisionStatus.PENDING_APPROVAL, null, "v3", "corr-1",
                null, AT, null, AT.plusSeconds(3600), Map.of("groupId", "billing-consumer"), simulation);
    }

    @Test
    void rend_les_decisions_en_attente_avec_leur_outil_cite_et_ne_fait_que_lire() throws Exception {
        SupervisionService supervision = mock(SupervisionService.class);
        given(supervision.pending()).willReturn(List.of(decision("dec-1",
                List.of(new Observation("Retard", "40 000", "kex_consumer_lag"), new Observation("Cause", "rééquilibrage")),
                new Simulation(AT, Map.of(), Map.of(), Map.of("partitions", 6)))));

        JsonNode result = JSON.readTree(new PendingDecisionsTool(supervision).call("{}"));

        JsonNode first = result.get("data").get("decisions").get(0);
        assertThat(result.get("data").get("pending").asInt()).isEqualTo(1);
        assertThat(result.get("truncated").asBoolean()).isFalse();
        assertThat(first.get("id").asText()).isEqualTo("dec-1");
        assertThat(first.get("capability").asText()).isEqualTo("RESTART_CONSUMER");
        assertThat(first.get("observations").get(0).get("tool").asText()).isEqualTo("kex_consumer_lag");
        assertThat(first.get("observations").get(1).get("tool").isNull()).isTrue();
        assertThat(first.get("actionArguments").get("groupId").asText()).isEqualTo("billing-consumer");
        assertThat(first.get("simulation").get("partitions").asInt()).isEqualTo(6);
        assertThat(first.get("expiresAt").asLong()).isEqualTo(AT.plusSeconds(3600).toEpochMilli());
        assertThat(first.has("context")).as("le texte libre du modèle ne repart pas").isFalse();
        assertThat(first.get("plannedCall").isNull()).as("aucun outil lié : la carte le dira").isTrue();
        // Lecture seule : rien d'autre que pending() et le calcul de l'appel n'est appelé.
        verify(supervision).pending();
        verify(supervision).plannedCall(org.mockito.ArgumentMatchers.any());
        verifyNoMoreInteractions(supervision);
    }

    @Test
    void au_dela_du_plafond_le_compte_reste_exact_et_le_resultat_se_dit_tronque() throws Exception {
        SupervisionService supervision = mock(SupervisionService.class);
        List<Decision> many = new ArrayList<>();
        for (int i = 0; i < PendingDecisionsTool.MAX_DECISIONS + 3; i++) many.add(decision("dec-" + i, List.of(), null));
        given(supervision.pending()).willReturn(many);

        JsonNode result = JSON.readTree(new PendingDecisionsTool(supervision).call("{}"));

        assertThat(result.get("data").get("pending").asInt()).isEqualTo(PendingDecisionsTool.MAX_DECISIONS + 3);
        assertThat(result.get("data").get("decisions")).hasSize(PendingDecisionsTool.MAX_DECISIONS);
        assertThat(result.get("truncated").asBoolean()).isTrue();
        assertThat(result.get("data").get("decisions").get(0).get("simulation").isNull()).isTrue();
    }

    @Test
    void la_definition_annonce_la_lecture_seule_sans_parametre() {
        var definition = new PendingDecisionsTool(mock(SupervisionService.class)).getToolDefinition();
        assertThat(definition.name()).isEqualTo("pending_decisions");
        assertThat(definition.description()).contains("Lecture seule");
        assertThat(definition.inputSchema()).doesNotContain("required");
    }
}
