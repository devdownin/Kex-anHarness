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
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

class ForbiddenActionGuardTest {

    @Test
    void bloqueLesOperationsKafkaHorsPortee() {
        assertThat(ForbiddenActionGuard.rejectionReason("kafka_reset_offsets")).isPresent();
        assertThat(ForbiddenActionGuard.rejectionReason("admin-delete-topic")).isPresent();
        assertThat(ForbiddenActionGuard.rejectionReason("kafka_add_partitions")).isPresent();
        assertThat(ForbiddenActionGuard.rejectionReason("kafka_alter_retention")).isPresent();
        assertThat(ForbiddenActionGuard.rejectionReason("kafka_unclean_leader_election")).isPresent();
        assertThat(ForbiddenActionGuard.rejectionReason("strimzi_restart_broker")).isPresent();
    }

    @Test
    void autoriseLesActionsKafkaPalier1Et2() {
        assertThat(ForbiddenActionGuard.rejectionReason("k8s_restart_consumer")).isEmpty();
        assertThat(ForbiddenActionGuard.rejectionReason("k8s_scale_consumers")).isEmpty();
        assertThat(ForbiddenActionGuard.rejectionReason("connect_restart_connector")).isEmpty();
        assertThat(ForbiddenActionGuard.rejectionReason("k8s_rollback_deployment")).isEmpty();
        assertThat(ForbiddenActionGuard.rejectionReason((String) null)).isEmpty();
        assertThat(ForbiddenActionGuard.rejectionReason("   ")).isEmpty();
    }

    @Test
    void bloqueAussiUnRollbackPointantVersUnOutilInterdit() {
        RollbackBinding forbiddenRollback = new RollbackBinding("ops", "kafka_delete_topic", Map.of(), Map.of(), true);
        ActionBinding binding = new ActionBinding("ops", "k8s_scale_consumers", Map.of(), null, List.of(),
                RiskLevel.N1, null, List.of(), forbiddenRollback, Duration.ZERO, 0);

        assertThat(ForbiddenActionGuard.rejectionReason(binding)).isPresent();
        assertThat(ForbiddenActionGuard.rejectionReason((ActionBinding) null)).isEmpty();
    }

    @Test
    void rebalanceClusterResteToujoursSousValidationHumaine() {
        SupervisionPolicy policy = new SupervisionPolicy("v1", ExecutionMode.AUTOMATIC,
                Map.of(Capability.REBALANCE_CLUSTER, Autonomy.AUTOMATIC,
                        Capability.SCALE_CONSUMERS, Autonomy.AUTOMATIC),
                0.85, Map.of(), new Thresholds(1000, 5.0, Duration.ofSeconds(30), 10, Duration.ofMinutes(5)));

        assertThat(policy.effectiveAutonomy(Capability.REBALANCE_CLUSTER)).isEqualTo(Autonomy.SUPERVISED);
        assertThat(policy.effectiveAutonomy(Capability.SCALE_CONSUMERS)).isEqualTo(Autonomy.AUTOMATIC);
    }

    @Test
    void preconditionScaleConsumersVerifieReplicasInferieurAuxPartitions() {
        McpToolCatalog catalog = Mockito.mock(McpToolCatalog.class);
        Mockito.when(catalog.isReadOnly("ops", "consumer_group_state")).thenReturn(true);
        Mockito.when(catalog.isToolAllowed("ops", "consumer_group_state")).thenReturn(true);
        Mockito.when(catalog.call(eq("ops"), eq("consumer_group_state"), any()))
                .thenReturn(new McpToolResult("ops", "consumer_group_state", false,
                        List.of("{\"replicas\": 4, \"partitions\": 4}"),
                        Map.of("replicas", 4, "partitions", 4)));

        PreconditionBinding replicasUnderPartitions = new PreconditionBinding(
                "ops", "consumer_group_state", Map.of(), "/replicas",
                PreconditionBinding.Operator.LT, null, "/partitions", null,
                "Le nombre de consommateurs atteint déjà le nombre de partitions");
        ActionBinding binding = new ActionBinding("ops", "k8s_scale_consumers", Map.of(), null, List.of(),
                RiskLevel.N1, null, List.of(replicasUnderPartitions), null, Duration.ZERO, 0);
        Instant t0 = Instant.parse("2027-01-02T12:00:00Z");
        Decision decision = new Decision("dec-scale", "c1", "a1", "proc-1", "Orders", Capability.SCALE_CONSUMERS,
                "Ajouter un consommateur", "Lag en hausse", "scale +1", List.of(), "faible", 0.92,
                DecisionStatus.PENDING_APPROVAL, null, "v1", "corr-1", null, t0, null, t0.plusSeconds(300));

        assertThat(ActionPreconditions.checkAll(decision, binding, catalog))
                .isPresent()
                .get().asString().contains("nombre de partitions");
    }
}
