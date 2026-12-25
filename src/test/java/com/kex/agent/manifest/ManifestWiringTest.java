// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import com.kex.agent.architecture.ArchitectureReconciliation;
import com.kex.agent.investigation.AlertIntake;
import com.kex.agent.metricsync.MetricSyncService;
import com.kex.agent.proposal.ProposalService;
import com.kex.agent.requirement.RequirementService;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/** Éteint par défaut ; allumé, le domaine monte sans base, avec ou sans dépôt. */
class ManifestWiringTest {

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
    @ActiveProfiles("test")
    class ParDefaut {

        @Autowired
        ApplicationContext context;

        @Test
        void rien_n_est_monte() {
            assertThat(context.getBeansOfType(ManifestService.class)).isEmpty();
            assertThat(context.getBeansOfType(ArchitectureReconciliation.class)).isEmpty();
            assertThat(context.getBeansOfType(ProposalService.class)).isEmpty();
            assertThat(context.getBeansOfType(ManifestController.class)).isEmpty();
            assertThat(context.getBeansOfType(MetricSyncService.class)).isEmpty();
            assertThat(context.getBeansOfType(RequirementService.class)).isEmpty();
        }
    }

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
            properties = {"kex.agent.argos.manifests.enabled=true",
                    "kex.agent.argos.manifests.repository-url=http://127.0.0.1:9/",
                    "kex.agent.argos.manifests.catch-up-on-startup=false"})
    @ActiveProfiles("test")
    class AvecDepot {

        @Autowired
        ApplicationContext context;

        @Test
        void le_service_le_rattrapage_et_le_point_d_entree_sont_montes_sans_consommateur() {
            assertThat(context.getBean(ManifestStore.class)).isInstanceOf(InMemoryManifestStore.class);
            assertThat(context.getBeansOfType(ManifestCatchUp.class)).hasSize(1);
            assertThat(context.getBeansOfType(ManifestController.class)).hasSize(1);
            assertThat(context.getBeansOfType(ManifestEventListener.class)).isEmpty();
            assertThat(context.getBeansOfType(ArchitectureReconciliation.class)).hasSize(1);
            assertThat(context.getBeansOfType(ProposalService.class)).hasSize(1);
            assertThat(context.getBean(MeterRegistry.class).find("kex.argos.proposals").gauges())
                    .as("les indicateurs ARGOS sont sur le registre de l'actuator").hasSize(8);
        }
    }

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
            properties = "kex.agent.argos.manifests.enabled=true")
    @ActiveProfiles("test")
    class SansDepot {

        @Autowired
        ApplicationContext context;

        @Test
        void seul_le_post_recoit() {
            assertThat(context.getBeansOfType(ManifestService.class)).hasSize(1);
            assertThat(context.getBeansOfType(ManifestCatchUp.class)).isEmpty();
            assertThat(context.getBeansOfType(MetricSyncService.class)).as("la réconciliation a sa propre propriété")
                    .isEmpty();
        }
    }

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
            properties = {"kex.agent.argos.manifests.enabled=true", "kex.agent.argos.sync.enabled=true",
                    "kex.agent.argos.sync.environment=prod", "kex.agent.argos.sync.interval=1h"})
    @ActiveProfiles("test")
    class AvecReconciliation {

        @Autowired
        ApplicationContext context;

        @Test
        void la_reconciliation_et_son_cycle_sont_montes() {
            assertThat(context.getBeansOfType(MetricSyncService.class)).hasSize(1);
            assertThat(context.containsBean("metricSyncScheduler")).isTrue();
        }
    }

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
            properties = {"kex.agent.argos.manifests.enabled=true", "kex.agent.argos.prometheus.enabled=true",
                    "kex.agent.argos.prometheus.environment=prod", "kex.agent.argos.prometheus.interval=1h"})
    @ActiveProfiles("test")
    class AvecPrometheus {

        @Autowired
        ApplicationContext context;

        @Test
        void le_controle_des_exigences_est_monte_sans_la_reconciliation() {
            assertThat(context.getBeansOfType(RequirementService.class)).hasSize(1);
            assertThat(context.containsBean("requirementScheduler")).isTrue();
            assertThat(context.containsBean("requirementController")).isTrue();
            assertThat(context.containsBean("requirementAlerts")).as("l'alerte a sa propre propriété").isFalse();
            assertThat(context.getBeansOfType(MetricSyncService.class)).isEmpty();
        }
    }

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
            properties = {"kex.agent.argos.manifests.enabled=true", "kex.agent.argos.prometheus.enabled=true",
                    "kex.agent.argos.prometheus.environment=prod", "kex.agent.argos.prometheus.interval=1h",
                    "kex.agent.argos.prometheus.alert.enabled=true", "kex.agent.investigation.enabled=true"})
    @ActiveProfiles("test")
    class AvecAlerte {

        @Autowired
        ApplicationContext context;

        @Test
        void l_alerte_est_montee_sur_le_moteur_d_investigation() {
            assertThat(context.containsBean("requirementAlerts")).isTrue();
            assertThat(context.getBeansOfType(AlertIntake.class)).hasSize(1);
        }
    }
}
