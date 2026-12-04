// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SreToolMappingTest {

    @Test
    void laTableKafkaExplorerRelieLesRolesAuxOutilsReels() {
        var mapping = SreToolMapping.KAFKA_EXPLORER;
        assertThat(mapping.toolsFor("kafka.get_consumer_lag")).containsExactly("kex_consumer_lag", "kex_consumer_lag_trend");
        assertThat(mapping.toolsFor("kafka.inspect_consumer_group")).containsExactly("kex_diagnose_consumer");
        assertThat(mapping.roleOf("kex_diagnose_consumer")).contains("kafka.inspect_consumer_group");
        // Le même outil sert deux rôles : le premier dans l'ordre alphabétique est rendu, toujours le même.
        assertThat(mapping.roleOf("kex_consumer_lag")).contains("kafka.get_consumer_lag");
        assertThat(mapping.roleOf("kex_flow_health")).isEmpty();
    }

    @Test
    void lesOutilsDImpactMetierServentChacunUnRoleEtLeRejeuAucun() {
        var mapping = SreToolMapping.KAFKA_EXPLORER;
        assertThat(mapping.toolsFor("kafka.estimate_catch_up")).containsExactly("kex_catch_up_estimate");
        assertThat(mapping.toolsFor("kafka.count_pending_business_keys")).containsExactly("kex_pending_business_keys");
        assertThat(mapping.toolsFor("kafka.verify_consumer_progress")).containsExactly("kex_consumer_progress");
        assertThat(mapping.toolsFor("kafka.get_cluster_health")).containsExactly("kex_cluster_health");
        assertThat(mapping.toolsFor("kafka.list_recent_changes")).containsExactly("kex_recent_changes");
        // Un rôle sert la collecte : l'écriture ne passe que par une action approuvée.
        assertThat(mapping.roleOf("kex_dlq_replay")).isEmpty();
    }

    @Test
    void unRoleSansOutilReelEstDeclareVideEtNonPromis() {
        Map<String, List<String>> table = new HashMap<>();
        table.put("kafka.reset_consumer_offset", null);
        var mapping = new SreToolMapping(table);
        assertThat(mapping.covers("kafka.reset_consumer_offset")).isFalse();
        assertThat(mapping.toolsFor("kafka.reset_consumer_offset")).isEmpty();
        assertThat(mapping.toolsFor("inconnu")).isEmpty();
        assertThat(new SreToolMapping(null).covers("kafka.get_consumer_lag")).isFalse();
    }

    @Test
    void unRoleSansNomEstRefuse() {
        assertThatThrownBy(() -> new SreToolMapping(Map.of(" ", List.of("x")))).hasMessageContaining("rôle");
    }
}
