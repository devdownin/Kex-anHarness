// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.web;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.SurfaceComposer;
import com.kex.agent.mcp.McpToolResult;
import com.kex.agent.supervision.SupervisionService;
import com.kex.agent.ui.A2uiActions;
import com.kex.agent.ui.SurfaceAction;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@WebMvcTest(A2uiActionController.class)
@AutoConfigureMockMvc(addFilters = false)
@TestPropertySource(properties = "kex.ui.a2ui.enabled=true")
class A2uiActionControllerTest {

    private static final String ACTION = """
            {"version":"1.0","action":{"name":"refresh","surfaceId":"kex_s1","sourceComponentId":"action_refresh",
             "timestamp":"2026-12-08T10:00:00Z","context":{"tool":"kex_reset_offsets","topic":"autre"}}}""";

    private static final A2uiActions.Pending PENDING = new A2uiActions.Pending("explorer",
            new SurfaceAction(SurfaceAction.REFRESH, "Rafraîchir", "kex_consumer_lag", Map.of("topic", "billing.events")));

    @Autowired
    MockMvcTester mvc;

    @MockitoBean
    A2uiActions actions;

    @MockitoBean
    SurfaceComposer composer;

    @MockitoBean
    SupervisionService supervision;

    @Test
    void le_bouton_relance_l_appel_retenu_et_rend_une_vue_neuve() {
        given(actions.resolve("kex_s1", "Anonyme", "refresh")).willReturn(PENDING);
        given(actions.invoke(PENDING)).willReturn(new McpToolResult("explorer", "kex_consumer_lag", false,
                List.of("ignoré"), Map.of("data", Map.of("groups", List.of()))));
        given(composer.compose(any(SurfaceComposer.ToolOutcome.class))).willReturn(Optional.of(
                new AgentEvent.Surface("kex_consumer_lag", "kex_s2", List.of(Map.of("version", "1.0")))));

        assertThat(mvc.post().uri("/api/agent/ui/actions").contentType(MediaType.APPLICATION_JSON).content(ACTION))
                .hasStatusOk().bodyJson().extractingPath("$.surfaceId").isEqualTo("kex_s2");

        // Le contexte envoyé par la page ne change rien : outil et arguments sont ceux retenus à la composition.
        verify(composer).compose(new SurfaceComposer.ToolOutcome("kex_consumer_lag", "{\"topic\":\"billing.events\"}",
                "{\"data\":{\"groups\":[]}}", "Anonyme"));
        verify(supervision).auditAction(eq("Anonyme"), anyString(), eq("Exécuté"));
    }

    @Test
    void une_vue_expiree_dit_quoi_faire() {
        given(actions.resolve(anyString(), anyString(), anyString()))
                .willThrow(new ResponseStatusException(HttpStatus.GONE, "Vue expirée ou action non proposée : reposez la question."));

        assertThat(mvc.post().uri("/api/agent/ui/actions").contentType(MediaType.APPLICATION_JSON).content(ACTION))
                .hasStatus(HttpStatus.GONE).bodyJson().extractingPath("$.detail").asString().contains("reposez la question");
        verify(supervision, never()).auditAction(anyString(), anyString(), anyString());
    }

    @Test
    void une_erreur_de_l_outil_est_auditee_et_rendue_sans_vue() {
        given(actions.resolve("kex_s1", "Anonyme", "refresh")).willReturn(PENDING);
        given(actions.invoke(PENDING)).willReturn(new McpToolResult("explorer", "kex_consumer_lag", true,
                List.of("topic inconnu"), null));

        assertThat(mvc.post().uri("/api/agent/ui/actions").contentType(MediaType.APPLICATION_JSON).content(ACTION))
                .hasStatus(HttpStatus.BAD_GATEWAY).bodyJson().extractingPath("$.detail").asString().contains("topic inconnu");
        verify(supervision).auditAction("Anonyme", "Action de vue A2UI « refresh » : kex_consumer_lag sur explorer",
                "Erreur : topic inconnu");
        verify(composer, never()).compose(any(SurfaceComposer.ToolOutcome.class));
    }

    @Test
    void un_refus_au_clic_est_audite() {
        given(actions.resolve("kex_s1", "Anonyme", "refresh")).willReturn(PENDING);
        given(actions.invoke(PENDING)).willThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "plus en lecture seule"));

        assertThat(mvc.post().uri("/api/agent/ui/actions").contentType(MediaType.APPLICATION_JSON).content(ACTION))
                .hasStatus(HttpStatus.FORBIDDEN);
        verify(supervision).auditAction(eq("Anonyme"), anyString(), org.mockito.ArgumentMatchers.startsWith("Échec"));
    }

    @Test
    void un_resultat_texte_sans_vue_possible_est_une_502_expliquee() {
        given(actions.resolve("kex_s1", "Anonyme", "refresh")).willReturn(PENDING);
        given(actions.invoke(PENDING)).willReturn(new McpToolResult("explorer", "kex_consumer_lag", false,
                List.of("ligne 1", "ligne 2"), null));
        given(composer.compose(any(SurfaceComposer.ToolOutcome.class))).willReturn(Optional.empty());

        assertThat(mvc.post().uri("/api/agent/ui/actions").contentType(MediaType.APPLICATION_JSON).content(ACTION))
                .hasStatus(HttpStatus.BAD_GATEWAY).bodyJson().extractingPath("$.detail").asString().contains("forme");
        verify(composer).compose(new SurfaceComposer.ToolOutcome("kex_consumer_lag", "{\"topic\":\"billing.events\"}",
                "ligne 1\nligne 2", "Anonyme"));
    }

    @Test
    void un_message_d_une_autre_version_ou_incomplet_est_refuse() {
        assertThat(mvc.post().uri("/api/agent/ui/actions").contentType(MediaType.APPLICATION_JSON)
                .content(ACTION.replace("\"1.0\"", "\"0.9\""))).hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.detail").asString().contains("0.9");
        assertThat(mvc.post().uri("/api/agent/ui/actions").contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":\"1.0\",\"action\":{\"name\":\"refresh\"}}")).hasStatus4xxClientError();
        verify(actions, never()).resolve(any(), any(), any());
    }
}
