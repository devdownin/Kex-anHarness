// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.workspace;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.supervision.SupervisionService;
import com.kex.agent.tools.ToolControlProperties;
import com.kex.agent.tools.ToolInvocationPolicy;
import com.kex.agent.workspace.MissionModels.MissionStage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class MissionServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-30T11:00:00Z");

    @TempDir
    java.nio.file.Path tempDir;

    @Test
    void cycle_complet_de_mission_verifie_les_preuves_refuse_incomplet_et_audite_la_validation() {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var missionStore = new MissionStore(mapper, tempDir.resolve("missions"));
        var workspaceStore = new WorkspaceStore(mapper, tempDir.resolve("requests"));
        var policy = new ToolInvocationPolicy(
                new ToolControlProperties(false, 12, 12000, 32000,
                        Map.of("kex_list_topics", new ToolControlProperties.Rule(false, true, Map.of(), Map.of())),
                        List.of()),
                mapper);
        var supervision = mock(SupervisionService.class);
        var service = new MissionService(missionStore, workspaceStore, policy, supervision,
                Clock.fixed(NOW, ZoneOffset.UTC));

        var alice = new UsernamePasswordAuthenticationToken("alice", "pw",
                List.of(new SimpleGrantedAuthority("ROLE_CHAT"), new SimpleGrantedAuthority("TENANT_equipe-a")));

        assertThat(service.catalog()).hasSize(3);
        var mission = service.start(alice, "understand-topic", "orders.events");
        assertThat(mission.stage()).isEqualTo(MissionStage.FRAMED);

        // Sans demande attachée et sans preuve, la validation est refusée.
        assertThatThrownBy(() -> service.verify(alice, mission.id(), "trop tôt"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Validation impossible");

        // Attache d'une demande réelle contenant appel d'outil + rapport structuré complet.
        String reqId = UUID.randomUUID().toString();
        String jsonReport = "{\"kind\":\"result\",\"observations\":\"3 partitions\",\"uncertainties\":\"Lag consumer B absent\",\"nextAction\":\"Vérifier consumer B\"}";
        var call = new AgentEvent.ToolCall("kex_list_topics", 25, false);
        var turn = new WorkspaceRequest.Turn("agent", jsonReport, true, List.of(), null, List.of(call),
                NOW, new WorkspaceResultContract.Report(jsonReport, List.of(), List.of()));
        workspaceStore.create(WorkspaceService.owner(alice),
                new WorkspaceRequest(reqId, 1, "orders.events", "c-1", "COMPLETE", NOW, List.of(turn), List.of(call), null, null));

        var attached = service.attachRequest(alice, mission.id(), reqId);
        assertThat(attached.stage()).isEqualTo(MissionStage.READY_FOR_REVIEW);
        assertThat(attached.evaluation().eligible()).isTrue();
        assertThat(attached.readOnlyObserved()).isTrue();

        var verified = service.verify(alice, mission.id(), "Constat relu par alice");
        assertThat(verified.stage()).isEqualTo(MissionStage.VERIFIED);
        assertThat(verified.verificationNote()).isEqualTo("Constat relu par alice");
        verify(supervision).auditAction("alice", "Mission vérifiée",
                "understand-topic (" + mission.id() + ") — orders.events");

        var summary = service.summary(alice);
        assertThat(summary.verifiedCount()).isEqualTo(1);
        assertThat(summary.badges().stream().filter(MissionModels.MissionBadge::earned)
                .map(MissionModels.MissionBadge::id))
                .containsExactlyInAnyOrder("DOCUMENTED_DIAGNOSIS", "MINIMAL_READ_ACCESS");
    }
}
