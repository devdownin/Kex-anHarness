// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BusinessContextTest {

    @Test
    void une_echeance_illisible_est_refusee_au_demarrage_plutot_qu_ignoree() {
        assertThatThrownBy(() -> new BusinessContext(null, "10h", null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("HH:mm");
        assertThatThrownBy(() -> new BusinessContext(null, "10:00", "Paris", null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Fuseau");
        assertThatThrownBy(() -> new BusinessContext(null, null, null, "x".repeat(BusinessContext.IMPACT_MAX + 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void un_champ_vide_vaut_non_declare() {
        BusinessContext context = new BusinessContext(null, " ", "", "  ");

        assertThat(context.deadline()).isNull();
        assertThat(context.zone()).isNull();
        assertThat(context.impact()).isNull();
    }

    @Test
    void se_lie_depuis_les_proprietes_du_processus() {
        Map<String, String> source = Map.of(
                "kex.agent.supervision.processes[0].id", "orders",
                "kex.agent.supervision.processes[0].name", "Commandes",
                "kex.agent.supervision.processes[0].business.criticality", "critical",
                "kex.agent.supervision.processes[0].business.deadline", "10:00",
                "kex.agent.supervision.processes[0].business.zone", "Europe/Paris",
                "kex.agent.supervision.processes[0].business.impact", "Commandes non expédiées");

        List<MonitoredProcess> processes = new Binder(new MapConfigurationPropertySource(source))
                .bind("kex.agent.supervision.processes", Bindable.listOf(MonitoredProcess.class)).get();

        assertThat(processes.getFirst().business())
                .isEqualTo(new BusinessContext(Criticality.CRITICAL, "10:00", "Europe/Paris", "Commandes non expédiées"));
    }
}
