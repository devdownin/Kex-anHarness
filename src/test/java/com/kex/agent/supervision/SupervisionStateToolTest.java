// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

class SupervisionStateToolTest {

    private static final Instant AT = Instant.parse("2026-12-29T10:00:00Z");

    private static Alert alert(int index) {
        return new Alert("billing::" + index, "billing", "Facturation", "Retard " + index, ProcessState.ERROR, 14,
                AT.minusSeconds(2520), AT, List.of(new Observation("Retard", "5 400", "kex_consumer_lag")),
                "texte libre du modèle", "rééquilibrage bloqué", 0.8, "redémarrer", null, "dec-1", List.of("dec-1"), null,
                new AlertHandling("e-1", "alice", null,
                        new AlertNote(AT, "alice", AlertNote.Kind.TAKEN, null, "je relance le groupe"), 1));
    }

    private static ProcessSnapshot process(String id, ProcessState state) {
        return new ProcessSnapshot(id, id, state, AT, 1200L, null, "note", Coverage.notReported());
    }

    private static Overview overview(Instant lastCycle, String failure, List<ProcessSnapshot> processes, List<Alert> alerts) {
        AgentStatus agent = new AgentStatus(null, null, false, false, lastCycle, null, null, "v1", 0.85, null, List.of());
        CycleReport cycle = lastCycle == null ? null
                : new CycleReport("c1", AT, AT, processes.size(), alerts.size(), 0, 0, List.of(), failure);
        return new Overview(agent, processes.size(), 1, 0, 0, 0, alerts.size(), 1, processes, alerts, List.of(), cycle,
                List.of(new MaintenanceWindow("stocks", "Stocks", AT.plusSeconds(60), "livraison", "ops")),
                List.of(), List.of());
    }

    private static JsonNode read(SupervisionService supervision) throws Exception {
        return new ObjectMapper().readTree(new SupervisionStateTool(supervision).call("{}"));
    }

    @Test
    void rend_les_alertes_datees_et_sourcees_puis_les_processus_degrades_par_gravite() throws Exception {
        SupervisionService supervision = mock(SupervisionService.class);
        given(supervision.overview()).willReturn(overview(AT, null, List.of(process("import", ProcessState.OK),
                process("fidelite", ProcessState.UNKNOWN), process("billing", ProcessState.ERROR)), List.of(alert(1))));

        JsonNode data = read(supervision).get("data");

        JsonNode first = data.get("alerts").get(0);
        assertThat(first.get("firstSeenAt").asText()).isEqualTo("2026-12-29T09:18:00Z");
        assertThat(first.get("observations").get(0).get("tool").asText()).isEqualTo("kex_consumer_lag");
        assertThat(first.get("hypothesis").asText()).isEqualTo("rééquilibrage bloqué");
        assertThat(first.get("owner").asText()).isEqualTo("alice");
        assertThat(first.get("lastNote").asText()).isEqualTo("je relance le groupe");
        assertThat(first.has("analysis")).as("le texte libre du modèle ne repart pas").isFalse();
        assertThat(data.get("processesNotOk").findValuesAsText("processId")).containsExactly("billing", "fidelite");
        assertThat(data.get("processesNotOk").get(0).get("delayMillis").isNull()).as("non mesuré, pas zéro").isTrue();
        assertThat(data.get("maintenance").get(0).get("processId").asText()).isEqualTo("stocks");
        verify(supervision).overview();
        verify(supervision).unconfirmedAlerts();
        verifyNoMoreInteractions(supervision);
    }

    @Test
    void sans_cycle_ou_apres_un_echec_le_releve_le_dit() throws Exception {
        SupervisionService supervision = mock(SupervisionService.class);
        given(supervision.overview()).willReturn(overview(null, null, List.of(), List.of()),
                overview(AT, "modèle injoignable", List.of(), List.of()));

        assertThat(read(supervision).get("data").get("lastCycleAt").isNull()).isTrue();
        assertThat(read(supervision).get("data").get("lastCycleFailure").asText()).isEqualTo("modèle injoignable");
        assertThat(new SupervisionStateTool(supervision).getToolDefinition().description())
                .contains("ne prouve rien", "Lecture seule");
    }

    @Test
    void une_alerte_non_confirmee_se_dit_a_part_des_actives() throws Exception {
        SupervisionService supervision = mock(SupervisionService.class);
        given(supervision.overview()).willReturn(overview(AT, null, List.of(), List.of()));
        given(supervision.unconfirmedAlerts()).willReturn(List.of(new AlertEpisode("e-1", "billing::Retard", "billing",
                "Facturation", "Retard", ProcessState.ERROR, AT, AT, 3, AlertStatus.UNCONFIRMED, AT,
                "Relevé incomplet au dernier cycle", List.of(), "alice", List.of())));

        JsonNode data = read(supervision).get("data");

        assertThat(data.get("alertCount").asInt()).isZero();
        assertThat(data.get("alertsNotConfirmed").get(0).get("reason").asText()).contains("incomplet");
        assertThat(data.get("alertsNotConfirmed").get(0).get("owner").asText()).isEqualTo("alice");
    }

    @Test
    void au_dela_du_plafond_le_compte_reste_exact() throws Exception {
        SupervisionService supervision = mock(SupervisionService.class);
        int total = SupervisionStateTool.MAX_ROWS + 3;
        given(supervision.overview()).willReturn(overview(AT, null, List.of(),
                IntStream.range(0, total).mapToObj(SupervisionStateToolTest::alert).toList()));

        JsonNode result = read(supervision);

        assertThat(result.get("data").get("alertCount").asInt()).isEqualTo(total);
        assertThat(result.get("data").get("alerts")).hasSize(SupervisionStateTool.MAX_ROWS);
        assertThat(result.get("truncated").asBoolean()).isTrue();
    }
}
