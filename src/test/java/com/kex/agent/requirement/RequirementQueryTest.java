// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.requirement;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Map;
import java.util.TreeSet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RequirementQueryTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    static PrometheusProperties properties(Map<String, String> labels, Map<String, Map<String, String>> components) {
        return new PrometheusProperties(true, "http://p", "", "prod", "job", labels, components, Duration.ofSeconds(2),
                Duration.ofMinutes(1));
    }

    private static ObjectNode nfr(String metric, String unit, String aggregation) {
        return MAPPER.createObjectNode().put("id", "N").put("metric", metric).put("unit", unit)
                .put("aggregation", aggregation).put("window", "5m");
    }

    private static RequirementQuery of(JsonNode nfr) {
        return RequirementQuery.of("order-service", nfr, properties(Map.of(), Map.of()));
    }

    /** Le même fichier vérifie, côté MyArchitect, les exigences candidates : les deux dépôts restent d'accord. */
    @Test
    void le_vocabulaire_est_celui_du_contrat_et_chaque_entree_a_sa_requete() throws IOException {
        JsonNode contract;
        try (InputStream in = getClass().getResourceAsStream("/argos/prometheus-vocabulary.json")) {
            contract = MAPPER.readTree(in);
        }
        assertThat(new TreeSet<>(RequirementQuery.VOCABULARY.keySet()))
                .containsExactlyElementsOf(contract.properties().stream().map(Map.Entry::getKey).toList());
        contract.properties().forEach(entry -> entry.getValue().path("units").forEach(unit ->
                entry.getValue().path("aggregations").forEach(aggregation -> {
                    RequirementQuery query = of(nfr(entry.getKey(), unit.asText(), aggregation.asText()));
                    assertThat(query.refusal()).as(entry.getKey()).isNull();
                    assertThat(query.promql()).contains("job=\"order-service\"").contains("5m");
                    assertThat(query.scale()).isEqualTo(switch (unit.asText()) {
                        case "%" -> 100d;
                        case "ms" -> 1000d;
                        default -> 1d;
                    });
                })));
    }

    @Test
    void ce_qui_est_hors_vocabulaire_est_refuse_avec_sa_raison() {
        assertThat(of(nfr("latency", "s", "p95")).refusal()).contains("latency").contains("http_latency");
        assertThat(of(nfr("http_latency", "min", "p95")).refusal()).contains("ms ou s");
        assertThat(of(nfr("http_latency", "s", "max")).refusal()).contains("agrégation max");
        assertThat(of(nfr("http_latency", "s", "p95").put("window", "5m]) or up[1m")).refusal()).contains("fenêtre");
        assertThat(of(nfr("http_latency", "s", "p95").put("scope", "process")).refusal()).contains("processus métier");
        assertThat(of(MAPPER.createObjectNode()).refusal()).isNotNull();
    }

    @Test
    void les_labels_designent_le_composant_et_sont_echappes() {
        assertThat(RequirementQuery.selector("a\"} or up{x=\"", properties(Map.of("env", "prod"), Map.of())))
                .isEqualTo("env=\"prod\",job=\"a\\\"} or up{x=\\\"\"");
        assertThat(RequirementQuery.selector("orders", properties(Map.of("env", "prod"),
                Map.of("orders", Map.of("job", "spring", "application", "orders-api")))))
                .isEqualTo("application=\"orders-api\",env=\"prod\",job=\"spring\"");
    }

    @Test
    void un_label_invalide_ou_absent_arrete_le_demarrage() {
        assertThatThrownBy(() -> properties(Map.of("env=\"x\",a", "b"), Map.of())).hasMessageContaining("nom de label");
        assertThatThrownBy(() -> properties(Map.of(), Map.of("orders", Map.of()))).hasMessageContaining("components.orders");
    }

    @Test
    void les_sondes_ne_comptent_pas_comme_des_requetes() {
        assertThat(of(nfr("http_error_rate", "ratio", "ratio")).promql()).contains("uri!~\"/(actuator|q|health|metrics)(/.*)?\"");
    }
}
