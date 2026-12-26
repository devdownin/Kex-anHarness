// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

class TopologyCrosscheckToolTest {

    @Test
    void le_modele_ne_fournit_que_le_depot_le_croisement_vient_du_service() {
        TopologyCrosscheckService service = mock(TopologyCrosscheckService.class);
        given(service.crosscheck("/target", "main")).willReturn(Map.of("declared", java.util.List.of()));
        given(service.crosscheck(null, null)).willReturn(Map.of("error", "source_path est requis"));
        TopologyCrosscheckTool tool = new TopologyCrosscheckTool(service);

        assertThat(tool.getToolDefinition().name()).isEqualTo("kafka_topology_crosscheck");
        assertThat(tool.getToolDefinition().inputSchema()).contains("\"required\":[\"source_path\"]");
        assertThat(tool.call("{\"source_path\":\"/target\",\"ref\":\"main\"}")).isEqualTo("{\"declared\":[]}");
        assertThat(tool.call("pas du json")).contains("source_path est requis");
        assertThat(tool.call(null)).contains("source_path est requis");
    }

    @Test
    void avec_un_dossier_d_audit_le_resultat_porte_l_import_sinon_rien_n_est_ecrit() {
        TopologyCrosscheckService service = mock(TopologyCrosscheckService.class);
        Map<String, Object> crosscheck = Map.of("declared", java.util.List.of());
        given(service.crosscheck("/target", null)).willReturn(crosscheck);
        given(service.importIntoAudit(crosscheck, "/target", "/audit")).willReturn(Map.of("imported", true));
        TopologyCrosscheckTool tool = new TopologyCrosscheckTool(service);

        assertThat(tool.getToolDefinition().inputSchema()).contains("\"audit_output_dir\"");
        assertThat(tool.call("{\"source_path\":\"/target\",\"audit_output_dir\":\"/audit\"}"))
                .isEqualTo("{\"declared\":[],\"audit\":{\"imported\":true}}");
        assertThat(tool.call("{\"source_path\":\"/target\",\"audit_output_dir\":\" \"}")).isEqualTo("{\"declared\":[]}");
        org.mockito.Mockito.verify(service, org.mockito.Mockito.times(1))
                .importIntoAudit(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any());
    }
}
