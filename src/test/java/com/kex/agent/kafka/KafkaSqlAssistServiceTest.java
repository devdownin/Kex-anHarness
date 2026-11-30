// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStructuredAnswer;
import com.kex.agent.config.RoutingDecision;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KafkaSqlAssistServiceTest {

    @Test
    void sans_outil_de_validation_configure_ne_pretend_jamais_que_la_requete_est_valide() {
        AgentService agent = mock(AgentService.class);
        McpToolCatalog catalog = mock(McpToolCatalog.class);
        var service = new KafkaSqlAssistService(agent, catalog,
                new KafkaProperties("kafka-explorer", "kex_list_topics", "kex_consumer_lag", 200, ""));

        var routing = new RoutingDecision("SQL", "SQL", "sql-ep", "OPENAI", "qwen-sql", false, List.of(), "ok");
        when(agent.askStructuredReadOnlyForTask(eq("tenant-a"), eq("c-1"), any(), anyMap(), eq("SQL"), eq(Set.of())))
                .thenReturn(new AgentStructuredAnswer("c-1",
                        Map.of("sql", "SELECT * FROM orders LIMIT 10",
                                "explanation", "Lit 10 commandes",
                                "uncertainties", List.of("Schéma exact non vérifié")),
                        List.of(), null, "end_turn", List.of(), routing));

        KafkaSqlAssistResponse response = service.assist("tenant-a",
                new KafkaSqlAssistRequest("c-1", "Liste 10 commandes", "table orders(id STRING)", null));

        assertThat(response.dialect()).isEqualTo("FLINK_SQL");
        assertThat(response.sql()).isEqualTo("SELECT * FROM orders LIMIT 10");
        assertThat(response.validated()).isFalse();
        assertThat(response.validationStatus()).isEqualTo("UNAVAILABLE");
        assertThat(response.attempts()).isEqualTo(1);
        assertThat(response.uncertainties()).containsExactly("Schéma exact non vérifié");
        assertThat(response.routing()).isEqualTo(routing);
        verify(catalog, never()).call(any(), any(), any());
    }

    @Test
    void valide_en_un_appel_quand_le_validateur_mcp_confirme_true() {
        AgentService agent = mock(AgentService.class);
        McpToolCatalog catalog = mock(McpToolCatalog.class);
        var service = new KafkaSqlAssistService(agent, catalog,
                new KafkaProperties("kafka-explorer", "kex_list_topics", "kex_consumer_lag", 200, "kex_validate_sql"));

        var routing = new RoutingDecision("SQL", "SQL", "sql-ep", "OPENAI", "qwen-sql", false, List.of(), "ok");
        when(agent.askStructuredReadOnlyForTask(eq("tenant-a"), any(), any(), anyMap(), eq("SQL"), eq(Set.of())))
                .thenReturn(new AgentStructuredAnswer("c-sql",
                        Map.of("sql", "SELECT id FROM orders", "explanation", "Projection id", "uncertainties", List.of()),
                        List.of(), null, "end_turn", List.of(), routing));
        when(catalog.call("kafka-explorer", "kex_validate_sql", Map.of("sql", "SELECT id FROM orders", "dialect", "FLINK_SQL")))
                .thenReturn(new McpToolResult("kafka-explorer", "kex_validate_sql", false, List.of(),
                        Map.of("valid", true, "message", "Plan Flink valide")));

        KafkaSqlAssistResponse response = service.assist("tenant-a",
                new KafkaSqlAssistRequest(null, "Montre les ids", null, "flink_sql"));

        assertThat(response.validated()).isTrue();
        assertThat(response.validationStatus()).isEqualTo("VALID");
        assertThat(response.validationOutput()).isEqualTo("Plan Flink valide");
        assertThat(response.attempts()).isEqualTo(1);
        assertThat(response.nextAction()).contains("exécuter manuellement");
    }

    @Test
    void corrige_avec_l_erreur_de_validation_dans_la_boucle_bornee() {
        AgentService agent = mock(AgentService.class);
        McpToolCatalog catalog = mock(McpToolCatalog.class);
        var service = new KafkaSqlAssistService(agent, catalog,
                new KafkaProperties("kafka-explorer", "kex_list_topics", "kex_consumer_lag", 200, "kex_validate_sql"));

        when(agent.askStructuredReadOnlyForTask(eq("tenant-a"), any(), any(), anyMap(), eq("SQL"), eq(Set.of())))
                .thenReturn(new AgentStructuredAnswer("c-2",
                        Map.of("sql", "SELECT bad_col FROM orders", "explanation", "v1", "uncertainties", List.of()),
                        List.of(), null, "end_turn"))
                .thenReturn(new AgentStructuredAnswer("c-2",
                        Map.of("sql", "SELECT order_id FROM orders", "explanation", "v2", "uncertainties", List.of()),
                        List.of(), null, "end_turn"));

        when(catalog.call("kafka-explorer", "kex_validate_sql", Map.of("sql", "SELECT bad_col FROM orders", "dialect", "SQL")))
                .thenReturn(new McpToolResult("kafka-explorer", "kex_validate_sql", false, List.of(),
                        Map.of("valid", false, "error", "Colonne bad_col inconnue")));
        when(catalog.call("kafka-explorer", "kex_validate_sql", Map.of("sql", "SELECT order_id FROM orders", "dialect", "SQL")))
                .thenReturn(new McpToolResult("kafka-explorer", "kex_validate_sql", false,
                        List.of("{\"valid\":true,\"detail\":\"OK\"}"), null));

        KafkaSqlAssistResponse response = service.assist("tenant-a",
                new KafkaSqlAssistRequest("c-2", "Id de commande", "orders(order_id STRING)", "SQL"));

        assertThat(response.validated()).isTrue();
        assertThat(response.validationStatus()).isEqualTo("VALID");
        assertThat(response.attempts()).isEqualTo(2);
        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(agent, times(2)).askStructuredReadOnlyForTask(
                eq("tenant-a"), eq("c-2"), promptCaptor.capture(), anyMap(), eq("SQL"), eq(Set.of()));
        assertThat(promptCaptor.getAllValues().get(1)).contains("Colonne bad_col inconnue").contains("SELECT bad_col FROM orders");
    }

    @Test
    void s_arrete_apres_deux_corrections_quand_le_validateur_refuse_encore() {
        AgentService agent = mock(AgentService.class);
        McpToolCatalog catalog = mock(McpToolCatalog.class);
        var service = new KafkaSqlAssistService(agent, catalog,
                new KafkaProperties("kafka-explorer", "kex_list_topics", "kex_consumer_lag", 200, "kex_validate_sql"));

        when(agent.askStructuredReadOnlyForTask(eq("tenant-a"), any(), any(), anyMap(), eq("SQL"), eq(Set.of())))
                .thenReturn(new AgentStructuredAnswer("c-3",
                        Map.of("sql", "SELECT broken", "explanation", "ko", "uncertainties", List.of()),
                        List.of(), null, "end_turn"));
        when(catalog.call(eq("kafka-explorer"), eq("kex_validate_sql"), anyMap()))
                .thenReturn(new McpToolResult("kafka-explorer", "kex_validate_sql", true,
                        List.of("Erreur syntaxe ligne 1"), null));

        KafkaSqlAssistResponse response = service.assist("tenant-a",
                new KafkaSqlAssistRequest("c-3", "Requête", null, null));

        assertThat(response.validated()).isFalse();
        assertThat(response.validationStatus()).isEqualTo("INVALID");
        assertThat(response.attempts()).isEqualTo(3);
        assertThat(response.validationOutput()).contains("Erreur syntaxe ligne 1");
    }

    @Test
    void classe_un_validateur_en_panne_ou_muet_en_unavailable() {
        AgentService agent = mock(AgentService.class);
        McpToolCatalog catalog = mock(McpToolCatalog.class);
        var service = new KafkaSqlAssistService(agent, catalog,
                new KafkaProperties("kafka-explorer", "kex_list_topics", "kex_consumer_lag", 200, "kex_validate_sql"));

        when(agent.askStructuredReadOnlyForTask(eq("tenant-a"), any(), any(), anyMap(), eq("SQL"), eq(Set.of())))
                .thenReturn(new AgentStructuredAnswer("c-4",
                        Map.of("sql", "SELECT 1", "explanation", "test", "uncertainties", List.of()),
                        List.of(), null, "end_turn"));
        when(catalog.call(eq("kafka-explorer"), eq("kex_validate_sql"), anyMap()))
                .thenThrow(new IllegalStateException("serveur down"))
                .thenReturn(new McpToolResult("kafka-explorer", "kex_validate_sql", false,
                        List.of("texte libre sans booléen"), null));

        KafkaSqlAssistResponse err = service.assist("tenant-a",
                new KafkaSqlAssistRequest("c-4", "Test 1", null, null));
        KafkaSqlAssistResponse ambiguous = service.assist("tenant-a",
                new KafkaSqlAssistRequest("c-4", "Test 2", null, null));

        assertThat(err.validated()).isFalse();
        assertThat(err.validationStatus()).isEqualTo("UNAVAILABLE");
        assertThat(ambiguous.validated()).isFalse();
        assertThat(ambiguous.validationStatus()).isEqualTo("UNAVAILABLE");
    }
}
