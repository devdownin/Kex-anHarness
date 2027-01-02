// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ActionGuardrailsTest {

    private static final Instant T0 = Instant.parse("2027-01-02T14:00:00Z");

    @Test
    void preconditions_verifient_replicas_lt_partitions_et_refusent_si_non_mesure() {
        McpToolCatalog tools = mock(McpToolCatalog.class);
        when(tools.isReadOnly("kafka-explorer", "kex_topic_info")).thenReturn(true);
        when(tools.isToolAllowed("kafka-explorer", "kex_topic_info")).thenReturn(true);

        PreconditionBinding pre = new PreconditionBinding("kafka-explorer", "kex_topic_info", Map.of(),
                "/replicas", PreconditionBinding.Operator.LT, null, "/partitionCount", "/measured",
                "replicas < partitions");
        ActionBinding binding = new ActionBinding("k8s", "scale_deployment", Map.of(), null, List.of(),
                RiskLevel.N1, null, List.of(pre), null, Duration.ZERO, 0);
        Decision decision = new Decision("d1", "c1", "a1", "orders", "Orders", Capability.RESTART_CONSUMER,
                "scale +1", "lag", "scale +1", List.of(), "faible", 0.9, DecisionStatus.PENDING_APPROVAL,
                null, "v1", "corr-1", null, T0, null, T0.plusSeconds(300));

        // 2 < 6 et measured=true : passe.
        when(tools.call(eq("kafka-explorer"), eq("kex_topic_info"), any())).thenReturn(
                new McpToolResult("kafka-explorer", "kex_topic_info", false, List.of(),
                        Map.of("replicas", 2, "partitionCount", 6, "measured", true)));
        assertThat(ActionPreconditions.checkAll(decision, binding, tools)).isEmpty();

        // 6 < 6 : bloqué avant effet de bord.
        when(tools.call(eq("kafka-explorer"), eq("kex_topic_info"), any())).thenReturn(
                new McpToolResult("kafka-explorer", "kex_topic_info", false, List.of(),
                        Map.of("replicas", 6, "partitionCount", 6, "measured", true)));
        assertThat(ActionPreconditions.checkAll(decision, binding, tools)).isPresent()
                .get().asString().contains("Précondition non satisfaite");

        // measured=false : bloqué (fail-closed).
        when(tools.call(eq("kafka-explorer"), eq("kex_topic_info"), any())).thenReturn(
                new McpToolResult("kafka-explorer", "kex_topic_info", false, List.of(),
                        Map.of("replicas", 2, "partitionCount", 6, "measured", false)));
        assertThat(ActionPreconditions.checkAll(decision, binding, tools)).isPresent()
                .get().asString().contains("non mesurée");
    }

    @Test
    void cadence_impose_une_action_a_la_fois_cooldown_et_plafond_horaire() {
        ActionCadenceGuard guard = new ActionCadenceGuard();

        assertThat(guard.tryAcquire("orders", Capability.RESTART_CONSUMER, Duration.ofMinutes(5), 2, T0)).isEmpty();
        // Concurrence sur le même processus refusée.
        assertThat(guard.tryAcquire("orders", Capability.RESTART_CONSUMER, Duration.ofMinutes(5), 2, T0.plusSeconds(1)))
                .isPresent().get().asString().contains("déjà en cours");
        guard.release("orders");

        // Cooldown 5 min actif après 60 s.
        assertThat(guard.tryAcquire("orders", Capability.RESTART_CONSUMER, Duration.ofMinutes(5), 2, T0.plusSeconds(60)))
                .isPresent().get().asString().contains("refroidissement");

        // Après 6 min : 2e exécution autorisée.
        assertThat(guard.tryAcquire("orders", Capability.RESTART_CONSUMER, Duration.ofMinutes(5), 2, T0.plusSeconds(360))).isEmpty();
        guard.release("orders");

        // 3e exécution dans la même heure : plafond horaire atteint.
        assertThat(guard.tryAcquire("orders", Capability.RESTART_CONSUMER, Duration.ofMinutes(5), 2, T0.plusSeconds(900)))
                .isPresent().get().asString().contains("Plafond horaire");

        // Après 1 h : fenêtre glissante libérée.
        assertThat(guard.tryAcquire("orders", Capability.RESTART_CONSUMER, Duration.ofMinutes(5), 2, T0.plusSeconds(3700))).isEmpty();
        guard.release("orders");
    }
}
