// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TopologyControllerTest {

    private final TopologyGraph graph = new TopologyGraph(Map.of(
            "order-processor", new TopologyGraph.Service("team-orders", List.of("orders.validated"),
                    List.of("orders.received"), List.of("order-processor-group"), List.of("pg-orders")),
            "billing", new TopologyGraph.Service(null, List.of(), List.of("orders.validated"),
                    List.of("billing-group"), List.of())));

    private final TopologyController controller = new TopologyController(
            new SemanticMemory(graph, TopologyObserver.DISABLED));

    @Test
    void la_vue_d_ensemble_ne_dit_que_le_declare_sans_appeler_le_broker() {
        Map<String, Object> overview = controller.overview();

        assertThat(overview.get("origin")).isEqualTo("declared");
        assertThat(overview.get("topics")).isEqualTo(List.of("orders.received", "orders.validated"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> services = (List<Map<String, Object>>) overview.get("services");
        assertThat(services).extracting(service -> service.get("service")).containsExactly("billing", "order-processor");
        assertThat(services.get(1).get("depends_on")).isEqualTo(List.of("pg-orders"));
    }

    @Test
    void un_topic_rend_producteurs_consommateurs_et_ce_qui_n_a_pas_ete_observe() {
        Map<String, Object> topic = controller.topic("orders.validated");

        assertThat(topic.get("producers")).isEqualTo(List.of(Map.of("service", "order-processor", "origin", "declared")));
        assertThat((List<?>) topic.get("not_observed")).anySatisfy(
                reason -> assertThat(reason.toString()).contains("observation désactivée"));
    }

    @Test
    void un_service_inconnu_est_un_404_pas_une_fiche_vide() {
        assertThat(controller.service("inconnu").getStatusCode().value()).isEqualTo(404);
        assertThat(controller.service("billing").getBody()).containsEntry("origin", "declared");
    }

    @Test
    void une_topologie_vide_se_lit_vide() {
        TopologyController empty = new TopologyController(new SemanticMemory(TopologyGraph.EMPTY, null));
        assertThat(empty.overview()).containsEntry("services", List.of()).containsEntry("topics", List.of());
    }
}
