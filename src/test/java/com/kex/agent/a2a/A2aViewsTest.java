// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentAnswer;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStream;
import com.kex.agent.supervision.SupervisionService;
import com.kex.agent.ui.A2ui;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Phase 3 de {@code docs/A2UI-ROADMAP.md} : les vues A2UI partent vers un pair A2A qui les demande. */
class A2aViewsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Principal TENANT = () -> "team-a";

    /** Une vue telle que le composeur la produit : un pied avec l'heure du relevé et un bouton. */
    private static final AgentEvent.Surface VIEW = new AgentEvent.Surface("kex_consumer_lag", "kex_s1", List.of(
            A2ui.createSurface("kex_s1", List.of(
                    A2ui.basic("root", "Column", "children", List.of("title", "footer")),
                    A2ui.kex("title", "Title", "text", "Retard des consommateurs"),
                    A2ui.kex("observed", "Freshness", "at", A2ui.path("/observedAt")),
                    A2ui.basic("action_refresh", "Button", "child", "action_refresh_label",
                            "action", Map.of("event", Map.of("name", "refresh", "context", Map.of()))),
                    A2ui.basic("action_refresh_label", "Text", "text", "Rafraîchir"),
                    A2ui.basic("footer", "Row", "children", List.of("observed", "action_refresh"))),
                    Map.of("observedAt", "2026-12-08T10:15:30Z"))));

    private static final String CAPABILITIES = """
            "metadata":{"a2uiRendererCapabilities":{"1.0":{"supportedCatalogIds":[
              "https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json",
              "https://github.com/devdownin/Kex-anHarness/a2ui/catalogs/kex/v1/catalog.json"]}}}""";

    private final AgentService agentService = mock(AgentService.class);
    private A2aServerService service;

    private A2aServerController controller(boolean viewsEnabled) {
        var serverProps = new A2aServerProperties(true, "Argos Supervisor", "Instance Argos Supervisor", "https://kex.example.com", 8192, 50,
                Set.of("kex_consumer_lag"));
        var clientProps = new A2aClientProperties("kex-b", Duration.ofSeconds(10), 65536, 2, true, List.of(),
                ".kex/unused.enc", "");
        service = new A2aServerService(serverProps, clientProps, agentService, mock(SupervisionService.class),
                A2aServerTaskStore.inMemory(10), Clock.fixed(Instant.parse("2026-12-08T10:00:00Z"), ZoneOffset.UTC));
        service.views(viewsEnabled);
        return new A2aServerController(service, serverProps);
    }

    private static String send(String method, boolean withCapabilities) {
        return """
                {"jsonrpc":"2.0","id":"r1","method":"%s","params":{"message":{"messageId":"m1","role":"ROLE_USER",
                 "parts":[{"text":"Retard de billing.events ?"}]%s}}}""".formatted(method,
                withCapabilities ? "," + CAPABILITIES : "");
    }

    private JsonNode sendMessage(A2aServerController controller, boolean withCapabilities) {
        when(agentService.askReadOnly(anyString(), anyString(), anyString(), any())).thenReturn(new AgentAnswer("c1",
                "40 000 messages attendent.", List.of(), null, "stop", List.of(), null, null, List.of(VIEW)));
        return JSON.valueToTree(controller.call(send("SendMessage", withCapabilities), null, null, null, TENANT));
    }

    @Test
    void un_client_qui_annonce_les_catalogues_recoit_la_vue_en_data_part_sans_ses_boutons() {
        JsonNode artifacts = sendMessage(controller(true), true).at("/result/task/artifacts");

        assertThat(artifacts).hasSize(2);
        assertThat(artifacts.get(0).at("/parts/0/text").asText()).isEqualTo("40 000 messages attendent.");
        JsonNode part = artifacts.get(1).at("/parts/0");
        assertThat(artifacts.get(1).get("name").asText()).isEqualTo("view:kex_consumer_lag");
        assertThat(part.at("/metadata/mimeType").asText()).isEqualTo("application/a2ui+json");
        assertThat(part.get("data").isArray()).as("une liste de messages, comme l'exige l'extension").isTrue();
        JsonNode components = part.at("/data/0/createSurface/components");
        assertThat(components.findValuesAsText("component")).contains("Title", "Freshness").doesNotContain("Button");
        assertThat(components.findValuesAsText("id")).doesNotContain("action_refresh", "action_refresh_label");
        assertThat(components.toString()).doesNotContain("action_refresh");
        assertThat(part.at("/data/0/version").asText()).isEqualTo("1.0");
    }

    @Test
    void sans_capacites_annoncees_ou_vues_eteintes_le_client_recoit_le_texte_seul() {
        assertThat(sendMessage(controller(true), false).at("/result/task/artifacts")).hasSize(1);
        assertThat(sendMessage(controller(false), true).at("/result/task/artifacts")).hasSize(1);
    }

    @Test
    void la_tache_relue_garde_sa_vue() {
        A2aServerController controller = controller(true);
        String taskId = sendMessage(controller, true).at("/result/task/id").asText();

        JsonNode task = JSON.valueToTree(controller.call("""
                {"jsonrpc":"2.0","id":"r2","method":"GetTask","params":{"id":"%s"}}""".formatted(taskId),
                null, null, null, TENANT));
        assertThat(task.at("/result/artifacts/1/parts/0/metadata/mimeType").asText()).isEqualTo(A2ui.MEDIA_TYPE);
    }

    @Test
    void la_carte_declare_l_extension_seulement_quand_les_vues_sont_actives() {
        var extensions = controller(true).agentCard().getBody().capabilities().extensions();
        assertThat(extensions).singleElement().satisfies(extension -> {
            assertThat(extension.uri()).isEqualTo("https://a2ui.org/a2a-extension/a2ui/v1.0");
            assertThat(extension.required()).isFalse();
            assertThat(extension.params()).containsEntry("supportedCatalogIds", A2ui.CATALOGS)
                    .containsEntry("acceptsInlineCatalogs", false);
        });
        assertThat(controller(false).agentCard().getBody().capabilities().extensions()).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void en_flux_la_vue_part_des_que_l_outil_a_repondu_et_le_texte_cree_son_artefact_ensuite() {
        A2aServerController controller = controller(true);
        when(agentService.streamReadOnly(anyString(), anyString(), anyString(), any())).thenReturn(new AgentStream("c1",
                Flux.just(new AgentEvent.ToolStart("kex_consumer_lag"), VIEW, new AgentEvent.Token("40 000 "),
                        new AgentEvent.Token("messages."))));

        var reply = (A2aServerController.RpcReply.Stream) controller.dispatch(send("SendStreamingMessage", true),
                null, null, null, null, TENANT);
        List<JsonNode> events = reply.events().map(event -> (JsonNode) JSON.valueToTree(event)).collectList().block();

        assertThat(events).hasSize(5);
        assertThat(events.get(1).at("/result/artifactUpdate/artifact/parts/0/metadata/mimeType").asText())
                .isEqualTo(A2ui.MEDIA_TYPE);
        assertThat(events.get(1).at("/result/artifactUpdate/lastChunk").asBoolean()).isTrue();
        // Le premier fragment de texte crée l'artefact de réponse : il n'existait pas encore.
        assertThat(events.get(2).at("/result/artifactUpdate/append").asBoolean()).isFalse();
        assertThat(events.get(3).at("/result/artifactUpdate/append").asBoolean()).isTrue();
        assertThat(events.get(4).at("/result/statusUpdate/status/state").asText()).isEqualTo("TASK_STATE_COMPLETED");

        // Sans capacités annoncées, le même flux ne porte que du texte.
        var plain = (A2aServerController.RpcReply.Stream) controller.dispatch(send("SendStreamingMessage", false),
                null, null, null, null, TENANT);
        assertThat(plain.events().collectList().block()).hasSize(4)
                .noneSatisfy(event -> assertThat(JSON.valueToTree(event).toString()).contains(A2ui.MEDIA_TYPE));
    }

    // ── Négociation, tour par tour ──

    @Test
    void la_negociation_suit_l_extension_a2ui_1_0() throws Exception {
        String both = "[\"" + A2ui.BASIC_CATALOG + "\",\"" + A2ui.KEX_CATALOG + "\"]";
        assertThat(A2uiNegotiation.accepts(JSON.readTree(
                "{\"metadata\":{\"a2uiRendererCapabilities\":{\"1.0\":{\"supportedCatalogIds\":" + both + "}}}}"))).isTrue();
        // Dans les métadonnées d'une partie, comme le lisent les SDK de l'extension.
        assertThat(A2uiNegotiation.accepts(JSON.readTree(
                "{\"parts\":[{\"text\":\"x\",\"metadata\":{\"a2uiRendererCapabilities\":{\"1.0\":{\"supportedCatalogIds\":"
                        + both + "}}}}]}"))).isTrue();
        // Le seul catalogue de base : une vue de Kex y perdrait la moitié de ses composants.
        assertThat(A2uiNegotiation.accepts(JSON.readTree(
                "{\"metadata\":{\"a2uiRendererCapabilities\":{\"1.0\":{\"supportedCatalogIds\":[\"" + A2ui.BASIC_CATALOG
                        + "\"]}}}}"))).isFalse();
        // Une autre version est ignorée ; rien d'annoncé, rien d'envoyé.
        assertThat(A2uiNegotiation.accepts(JSON.readTree(
                "{\"metadata\":{\"a2uiRendererCapabilities\":{\"0.9\":{\"supportedCatalogIds\":" + both + "}}}}"))).isFalse();
        assertThat(A2uiNegotiation.accepts(JSON.readTree("{\"parts\":[{\"text\":\"x\"}]}"))).isFalse();
        assertThat(A2uiNegotiation.accepts(null)).isFalse();
        assertThat(A2uiNegotiation.accepts(JSON.readTree("[]"))).isFalse();
    }
}
