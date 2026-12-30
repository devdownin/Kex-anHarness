// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.web;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.anthropic.errors.AnthropicException;
import com.kex.agent.agent.AgentAnswer;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStream;
import com.kex.agent.agent.AgentStructuredAnswer;
import com.kex.agent.agent.AgentTimeoutException;
import com.kex.agent.agent.StructuredOutputException;
import com.kex.agent.config.RoutingDecision;
import com.kex.agent.mcp.McpConfigurationBundle;
import com.kex.agent.mcp.McpConnectionTestResult;
import com.kex.agent.mcp.McpResourceContent;
import com.kex.agent.mcp.McpResourceInfo;
import com.kex.agent.mcp.McpRuntimeServerView;
import com.kex.agent.mcp.McpServerInfo;
import com.kex.agent.mcp.McpServerRegistration;
import com.kex.agent.mcp.McpServerUnavailableException;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolInfo;
import com.kex.agent.mcp.McpToolMetric;
import com.kex.agent.mcp.McpToolResult;
import com.kex.agent.mcp.UnknownMcpServerException;
import com.kex.agent.mcp.UnsupportedMcpCapabilityException;
import com.kex.agent.supervision.SupervisionService;
import com.openai.errors.OpenAIException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@WebMvcTest(AgentController.class)
// Sécurité désactivée ici : elle a son propre test (ApiSecurityTest), ces cas visent le contrôleur.
@AutoConfigureMockMvc(addFilters = false)
class AgentControllerTest {

    @Autowired
    MockMvcTester mvc;

    @MockitoBean
    AgentService agentService;

    @MockitoBean
    McpToolCatalog toolCatalog;

    @MockitoBean
    SupervisionService supervision;

    @Test
    void repond_avec_le_contenu_de_l_agent() {
        given(agentService.ask("Anonyme", "conv-1", "bonjour"))
                .willReturn(new AgentAnswer("conv-1", "salut", List.of(), null, "end_turn"));

        var response = mvc.post().uri("/api/agent/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"conv-1","message":"bonjour"}""");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.conversationId").isEqualTo("conv-1");
        assertThat(response).bodyJson().extractingPath("$.content").isEqualTo("salut");
    }

    @Test
    void rejette_un_message_vide() {
        assertThat(mvc.post().uri("/api/agent/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"conv-1","message":"  "}"""))
                .hasStatus(400);
    }

    @Test
    void purge_une_conversation() {
        assertThat(mvc.delete().uri("/api/agent/conversations/conv-1")).hasStatus(204);

        verify(agentService).clear("Anonyme", "conv-1");
    }

    @Test
    void liste_les_serveurs_mcp() {
        given(toolCatalog.servers()).willReturn(List.of(
                new McpServerInfo("kafka-explorer", "kafka-explorer-mcp", "0.1.0", "2025-06-18", true, "CLOSED",
                        List.of(new McpToolInfo("kex_list_topics", "Liste les topics", Map.of("type", "object"))))));

        var response = mvc.get().uri("/api/agent/mcp/servers");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$[0].connection").isEqualTo("kafka-explorer");
        assertThat(response).bodyJson().extractingPath("$[0].serverName").isEqualTo("kafka-explorer-mcp");
        assertThat(response).bodyJson().extractingPath("$[0].tools[0].name").isEqualTo("kex_list_topics");
    }

    @Test
    void presente_les_services_d_une_connexion_mcp() {
        given(toolCatalog.inspect("runbook")).willReturn(new McpServerInfo(
                "runbook", "runbook-mcp", "1.0", "2025-06-18", true, null,
                List.of(new McpToolInfo("search", "Rechercher une procédure", Map.of("type", "object")))));

        var response = mvc.get().uri("/api/agent/mcp/servers/runbook/preview");
        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.serverName").isEqualTo("runbook-mcp");
        assertThat(response).bodyJson().extractingPath("$.tools[0].description")
                .isEqualTo("Rechercher une procédure");
        verify(toolCatalog, never()).setEnabled("runbook", true);
    }

    @Test
    void actualise_explicitement_le_catalogue_mcp() {
        given(toolCatalog.inspect("runbook", true)).willReturn(new McpServerInfo(
                "runbook", "runbook-mcp", "1.0", "2025-06-18", true, null, List.of()));
        assertThat(mvc.get().uri("/api/agent/mcp/servers/runbook/preview?refresh=true")).hasStatusOk();
        verify(toolCatalog).inspect("runbook", true);
        verify(toolCatalog, never()).setEnabled("runbook", true);
    }

    @Test
    void ajoute_un_serveur_mcp_dynamique() {
        McpServerRegistration registration = new McpServerRegistration(
                "runbook", "https://mcp.example.net", "/mcp", "secret");
        given(toolCatalog.register(registration)).willReturn(
                new McpServerInfo("runbook", "runbook-mcp", "1.0", "2025-06-18", true, "CLOSED", List.of()));

        var response = mvc.post().uri("/api/agent/mcp/servers")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"connection":"runbook","url":"https://mcp.example.net",
                         "endpoint":"/mcp","bearerToken":"secret"} """)
                .exchange();

        assertThat(response).hasStatus(201);
        assertThat(response).bodyJson().extractingPath("$.connection").isEqualTo("runbook");
        verify(toolCatalog).register(registration);
    }

    @Test
    void retire_un_serveur_mcp_dynamique() {
        assertThat(mvc.delete().uri("/api/agent/mcp/servers/runbook")).hasStatus(204);
        verify(toolCatalog).unregister("runbook");
    }

    @Test
    void teste_une_connexion_avant_de_l_enregistrer() {
        McpServerRegistration registration = new McpServerRegistration(
                "runbook", "https://mcp.example.net", "/mcp", "secret");
        given(toolCatalog.test(registration)).willReturn(new McpConnectionTestResult(
                true, "runbook-mcp", "1.0", "2025-06-18", 18, List.of("restart"), "1 outil"));

        var response = mvc.post().uri("/api/agent/mcp/servers/test")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"connection":"runbook","url":"https://mcp.example.net",
                         "endpoint":"/mcp","bearerToken":"secret"} """);

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.success").isEqualTo(true);
        assertThat(response).bodyJson().extractingPath("$.tools[0]").isEqualTo("restart");
    }

    @Test
    void active_une_connexion_runtime() {
        McpRuntimeServerView view = new McpRuntimeServerView("runbook", "HTTP",
                "https://mcp.example.net", "/mcp", null, List.of(), Set.of(), Set.of(), true,
                Set.of(), Map.of(), true, null, "LEGACY");
        given(toolCatalog.setEnabled("runbook", true)).willReturn(view);

        var response = mvc.post().uri("/api/agent/mcp/servers/runbook/enabled?enabled=true").exchange();

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.enabled").isEqualTo(true);
        verify(supervision).auditAction("Anonyme", "Activation du serveur MCP : runbook", "Enregistré");
    }

    @Test
    void exporte_les_configurations_sans_les_secrets() {
        given(toolCatalog.exportConfiguration()).willReturn(new McpConfigurationBundle(1, List.of(
                new McpServerRegistration("runbook", "https://mcp.example.net", "/mcp", null))));

        var response = mvc.get().uri("/api/agent/mcp/configuration");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.version").isEqualTo(1);
        assertThat(response).bodyJson().extractingPath("$.servers[0].bearerToken").isNull();
    }

    @Test
    void liste_les_metriques_par_outil() {
        given(toolCatalog.metrics()).willReturn(List.of(
                new McpToolMetric("kafka-explorer", "kex_list_topics", 3, 12.5)));

        var response = mvc.get().uri("/api/agent/mcp/metrics");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$[0].tool").isEqualTo("kex_list_topics");
        assertThat(response).bodyJson().extractingPath("$[0].callCount").isEqualTo(3);
    }

    @Test
    void appelle_un_outil_mcp_directement() {
        given(toolCatalog.call("kafka-explorer", "kex_list_topics", Map.of("prefix", "demo.")))
                .willReturn(new McpToolResult("kafka-explorer", "kex_list_topics", false, List.of("demo.orders"), null));

        var response = mvc.post().uri("/api/agent/mcp/servers/kafka-explorer/tools/kex_list_topics")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"arguments":{"prefix":"demo."}}""");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.error").isEqualTo(false);
        assertThat(response).bodyJson().extractingPath("$.content[0]").isEqualTo("demo.orders");
    }

    /**
     * Cette route agit sans décision ni politique de supervision à vérifier : l'audit est la seule
     * trace de qui a appelé quoi, au même titre que la suppression d'un souvenir (MemoryController).
     */
    @Test
    void trace_l_invocation_directe_dans_l_audit() {
        given(toolCatalog.call("kafka-explorer", "kex_list_topics", Map.of("prefix", "demo.")))
                .willReturn(new McpToolResult("kafka-explorer", "kex_list_topics", false, List.of("demo.orders"), null));

        mvc.post().uri("/api/agent/mcp/servers/kafka-explorer/tools/kex_list_topics")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"arguments":{"prefix":"demo."}}""")
                .exchange();

        verify(supervision).auditAction("Anonyme", "Appel MCP direct : kex_list_topics sur kafka-explorer",
                "Exécuté");
    }

    @Test
    void trace_l_echec_d_une_invocation_directe_dans_l_audit() {
        willThrow(new McpServerUnavailableException("kafka-explorer", new IllegalStateException("refused")))
                .given(toolCatalog).call("kafka-explorer", "kex_list_topics", Map.of());

        mvc.post().uri("/api/agent/mcp/servers/kafka-explorer/tools/kex_list_topics").exchange();

        verify(supervision).auditAction(eq("Anonyme"), eq("Appel MCP direct : kex_list_topics sur kafka-explorer"),
                contains("refused"));
    }

    @Test
    void accepte_un_appel_sans_arguments() {
        given(toolCatalog.call("kafka-explorer", "kex_list_topics", Map.of()))
                .willReturn(new McpToolResult("kafka-explorer", "kex_list_topics", false, List.of("demo.orders"), null));

        assertThat(mvc.post().uri("/api/agent/mcp/servers/kafka-explorer/tools/kex_list_topics")).hasStatusOk();
    }

    @Test
    void retourne_404_sur_serveur_mcp_inconnu() {
        willThrow(new UnknownMcpServerException("absent"))
                .given(toolCatalog).call("absent", "kex_list_topics", Map.of());

        assertThat(mvc.post().uri("/api/agent/mcp/servers/absent/tools/kex_list_topics")).hasStatus(404);
    }

    @Test
    void liste_les_ressources_d_un_serveur() {
        given(toolCatalog.resources("kafka-explorer")).willReturn(List.of(
                new McpResourceInfo("kafka://cluster/topics", "topics", null, "application/json", null)));

        var response = mvc.get().uri("/api/agent/mcp/servers/kafka-explorer/resources");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$[0].uri").isEqualTo("kafka://cluster/topics");
    }

    @Test
    void lit_une_ressource() {
        given(toolCatalog.readResource("kafka-explorer", "kafka://cluster/topics")).willReturn(List.of(
                new McpResourceContent("kafka://cluster/topics", "application/json", "[]", null)));

        var response = mvc.get().uri("/api/agent/mcp/servers/kafka-explorer/resource?uri={uri}",
                "kafka://cluster/topics");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$[0].text").isEqualTo("[]");
    }

    @Test
    void retourne_501_si_le_serveur_n_expose_pas_de_ressources() {
        willThrow(new UnsupportedMcpCapabilityException("filesystem", "resources"))
                .given(toolCatalog).readResource("filesystem", "file:///a");

        assertThat(mvc.get().uri("/api/agent/mcp/servers/filesystem/resource?uri={uri}", "file:///a"))
                .hasStatus(501);
    }

    @Test
    void retourne_503_si_le_serveur_mcp_est_injoignable() {
        willThrow(new McpServerUnavailableException("kafka-explorer", new IllegalStateException("refused")))
                .given(toolCatalog).call("kafka-explorer", "kex_list_topics", Map.of());

        assertThat(mvc.post().uri("/api/agent/mcp/servers/kafka-explorer/tools/kex_list_topics")).hasStatus(503);
    }

    @Test
    void retourne_409_si_la_connexion_a_modifier_vient_de_la_configuration() {
        willThrow(new com.kex.agent.mcp.DeclaredMcpServerException("kafka-explorer"))
                .given(toolCatalog).unregister("kafka-explorer");

        assertThat(mvc.delete().uri("/api/agent/mcp/servers/kafka-explorer")).hasStatus(409);
    }

    @Test
    void retourne_503_si_le_rafraichissement_mcp_echoue() {
        willThrow(new McpServerUnavailableException("kafka-explorer", new IllegalStateException("refused")))
                .given(toolCatalog).refresh("kafka-explorer");

        assertThat(mvc.post().uri("/api/agent/mcp/servers/kafka-explorer/refresh")).hasStatus(503);
    }

    @Test
    void le_flux_annonce_la_conversation_puis_les_tokens() throws Exception {
        given(agentService.stream("Anonyme", null, "bonjour")).willReturn(new AgentStream("conv-9",
                Flux.just(new AgentEvent.Token("sa"), new AgentEvent.ToolCall("echo", 12, false),
                        new AgentEvent.Token("lut"), new AgentEvent.Token(" ensuite"))));

        var response = mvc.post().uri("/api/agent/chat/stream")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"message":"bonjour"}""")
                .exchange();

        assertThat(response).hasStatusOk();
        String body = response.getResponse().getContentAsString();
        // Lu comme un client conforme le lit : `data:x` et `data: x` sont le même événement, et
        // comparer le texte brut faisait échouer ce test sur un changement de mise en forme de Spring.
        List<String> events = sseEvents(body);
        assertThat(events).containsSubsequence("conversation=conv-9", "token=sa", "token=lut", "token= ensuite",
                "done=response-complete");
        // Sans cet événement, le flux reste muet pendant l'exécution de l'outil.
        assertThat(events).anySatisfy(event -> assertThat(event).startsWith("tool=")
                .contains("\"tool\":\"echo\"").contains("\"durationMillis\":12"));
    }

    @Test
    void le_flux_annonce_les_serveurs_mcp_absents_avant_la_reponse() throws Exception {
        given(agentService.stream("Anonyme", null, "Topics ?")).willReturn(new AgentStream("conv-11", Flux.just(
                new AgentEvent.Unavailable(List.of(new AgentEvent.UnavailableServer("kafka-explorer", "jeton refuse"))),
                new AgentEvent.Token("Etat inconnu."))));

        var response = mvc.post().uri("/api/agent/chat/stream").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"message":"Topics ?"}""").exchange();

        assertThat(sseEvents(response.getResponse().getContentAsString())).containsSubsequence(
                "conversation=conv-11",
                "unavailable=[{\"connection\":\"kafka-explorer\",\"reason\":\"jeton refuse\"}]",
                "token=Etat inconnu.");
    }

    @Test
    void le_flux_signale_apres_le_dernier_jeton_des_chiffres_qu_aucun_outil_ne_fonde() throws Exception {
        var verdict = com.kex.agent.agent.AnswerEvidence.check("Le retard est de 120 000 messages.", "Retard ?", List.of());
        given(agentService.stream("Anonyme", null, "Retard ?")).willReturn(new AgentStream("conv-10",
                Flux.just(new AgentEvent.Token("Le retard est de 120 000 messages."), new AgentEvent.Evidence(verdict))));

        var response = mvc.post().uri("/api/agent/chat/stream")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"message":"Retard ?"}""")
                .exchange();

        // Un flux SSE est de l'UTF-8 ; le mock décode en ISO-8859-1 sans en-tête de charset, et les
        // accents du constat se liraient « citÃ©s ».
        List<String> events = sseEvents(response.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        // Après le jeton, avant la fin : le constat ne peut venir que d'une réponse entière lue.
        assertThat(events).containsSubsequence("conversation=conv-10",
                "token=Le retard est de 120 000 messages.");
        assertThat(events).anySatisfy(event -> assertThat(event).startsWith("evidence=")
                .contains("\"status\":\"UNSUPPORTED\"").contains("\"unsupported\":[\"120 000\"]")
                .contains("aucun outil n'ait été appelé"));
        assertThat(events.indexOf("done=response-complete"))
                .isGreaterThan(events.indexOf(events.stream().filter(e -> e.startsWith("evidence=")).findFirst().orElseThrow()));
    }

    @Test
    void le_flux_emet_les_metadonnees_de_fin_avant_done() throws Exception {
        given(agentService.stream("Anonyme", null, "analyse")).willReturn(new AgentStream("conv-11",
                Flux.just(new AgentEvent.ToolStart("kex_consumer_lag"),
                        new AgentEvent.ToolCall("kex_consumer_lag", 18, false),
                        new AgentEvent.Token("début"),
                        new AgentEvent.Metadata("max_tokens", new com.kex.agent.agent.AgentUsage(450, 4096)))));

        var response = mvc.post().uri("/api/agent/chat/stream")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"message":"analyse"}""")
                .exchange();

        List<String> events = sseEvents(response.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        int toolStartIdx = events.indexOf(events.stream().filter(e -> e.startsWith("tool-start=")).findFirst().orElseThrow());
        int toolEndIdx = events.indexOf(events.stream().filter(e -> e.startsWith("tool=")).findFirst().orElseThrow());
        assertThat(events.get(toolStartIdx)).contains("\"tool\":\"kex_consumer_lag\"");
        assertThat(toolStartIdx).isLessThan(toolEndIdx);
        assertThat(events).anySatisfy(event -> assertThat(event).startsWith("metadata=")
                .contains("\"finishReason\":\"max_tokens\"").contains("\"inputTokens\":450").contains("\"outputTokens\":4096"));
        assertThat(events.indexOf("done=response-complete"))
                .isGreaterThan(events.indexOf(events.stream().filter(e -> e.startsWith("metadata=")).findFirst().orElseThrow()));
    }

    @Test
    void le_flux_relaie_la_vue_a2ui_juste_apres_l_outil_qu_elle_met_en_forme() throws Exception {
        var surface = new AgentEvent.Surface("kex_consumer_lag", "kex_s1", List.of(java.util.Map.of("version", "1.0",
                "createSurface", java.util.Map.of("surfaceId", "kex_s1"))));
        given(agentService.stream("Anonyme", null, "lag")).willReturn(new AgentStream("conv-12",
                Flux.just(new AgentEvent.ToolCall("kex_consumer_lag", 18, false), surface,
                        new AgentEvent.Token("Le groupe est bloqué."))));

        var response = mvc.post().uri("/api/agent/chat/stream")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"message":"lag"}""")
                .exchange();

        List<String> events = sseEvents(response.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        String relayed = events.stream().filter(e -> e.startsWith("surface=")).findFirst().orElseThrow();
        assertThat(relayed).contains("\"tool\":\"kex_consumer_lag\"").contains("\"surfaceId\":\"kex_s1\"")
                .contains("\"version\":\"1.0\"");
        // La vue suit l'outil et précède la fin : le texte, lui, reste entier à côté.
        assertThat(events.indexOf(relayed)).isGreaterThan(events.indexOf(events.stream()
                .filter(e -> e.startsWith("tool=")).findFirst().orElseThrow()));
        assertThat(events).containsSubsequence("token=Le groupe est bloqué.", "done=response-complete");
    }

    /** Découpe un corps SSE comme la norme : une seule espace retirée après {@code data:}. */
    private static List<String> sseEvents(String body) {
        List<String> events = new java.util.ArrayList<>();
        for (String block : body.replace("\r\n", "\n").split("\n\n")) {
            String name = "message";
            List<String> data = new java.util.ArrayList<>();
            for (String line : block.split("\n")) {
                if (line.startsWith("event:")) name = line.substring(6).strip();
                else if (line.startsWith("data:")) {
                    String value = line.substring(5);
                    data.add(value.startsWith(" ") ? value.substring(1) : value);
                }
            }
            if (!data.isEmpty()) events.add(name + "=" + String.join("\n", data));
        }
        return events;
    }

    @Test
    void le_flux_emet_un_evenement_error_au_lieu_de_se_taire() throws Exception {
        given(agentService.stream("Anonyme", "conv-1", "bonjour")).willReturn(new AgentStream("conv-1",
                Flux.error(new AgentTimeoutException(Duration.ofSeconds(120), "conv-1"))));

        var response = mvc.post().uri("/api/agent/chat/stream")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"conv-1","message":"bonjour"}""")
                .exchange();

        assertThat(response).hasStatusOk();
        assertThat(response.getResponse().getContentAsString())
                .contains("event:error").contains("120s").doesNotContain("event:done");
    }

    /**
     * L'échange continue en arrière-plan et sa réponse tardive atterrira dans cette conversation :
     * sans l'identifiant dans le corps, un appelant qui n'en avait pas fourni — le premier message
     * de la console — ne pourrait ni la reprendre ni la purger, alors que son message y est écrit.
     */
    /** La même panne ne se raconte pas de deux façons selon la route empruntée. */
    @Test
    void le_flux_dit_le_disjoncteur_ouvert_comme_le_chemin_bloquant() throws Exception {
        given(agentService.stream("Anonyme", "conv-1", "bonjour")).willReturn(new AgentStream("conv-1",
                Flux.error(CallNotPermittedException.createCallNotPermittedException(
                        CircuitBreaker.ofDefaults("agent-model")))));

        var response = mvc.post().uri("/api/agent/chat/stream")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"conv-1","message":"bonjour"}""")
                .exchange();

        assertThat(response).hasStatusOk();
        assertThat(response.getResponse().getContentAsString())
                .contains("event:error").contains("nouvel essai dans quelques instants");
    }

    /** Une clé refusée ne se raconte pas comme une coupure réseau sur le chemin que prend la console. */
    @Test
    void le_flux_dit_que_le_fournisseur_a_refuse_la_cle() throws Exception {
        given(agentService.stream("Anonyme", "conv-1", "bonjour")).willReturn(new AgentStream("conv-1",
                Flux.error(com.anthropic.errors.UnauthorizedException.builder()
                        .headers(com.anthropic.core.http.Headers.builder().build())
                        .body(com.anthropic.core.JsonValue.from(java.util.Map.of("error", "invalid x-api-key")))
                        .build())));

        var response = mvc.post().uri("/api/agent/chat/stream")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"conv-1","message":"bonjour"}""")
                .exchange();

        assertThat(response).hasStatusOk();
        assertThat(response.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                .contains("event:error").contains("refusé la clé (HTTP 401)")
                .doesNotContain("interrompu").doesNotContain("invalid x-api-key");
    }

    @Test
    void le_flux_distingue_une_limite_de_debit_d_une_panne_sans_code() {
        assertThat(AgentController.modelProviderMessage(new AnthropicException("connexion refusée")))
                .contains("injoignable");
        assertThat(AgentController.modelProviderMessage(com.openai.errors.RateLimitException.builder()
                .headers(com.openai.core.http.Headers.builder().build())
                .build())).contains("HTTP 429");
    }

    @Test
    void le_motif_dit_quoi_regler_selon_le_code_ou_la_cause() {
        // Sans code HTTP : le plafond d'un appel (OkHttp lève InterruptedIOException « timeout ») et une
        // adresse fausse ne se règlent pas au même endroit, et aucun n'est « une réponse illisible ».
        assertThat(AgentController.modelProviderMessage(new OpenAIException("timeout",
                new java.net.SocketTimeoutException("timeout")))).contains("KEX_AGENT_MODEL_TIMEOUT");
        assertThat(AgentController.modelProviderMessage(new OpenAIException("x",
                new java.io.InterruptedIOException("timeout")))).contains("KEX_AGENT_MODEL_TIMEOUT");
        assertThat(AgentController.modelProviderMessage(new OpenAIException("x",
                new java.net.ConnectException("Connection refused")))).contains("injoignable").contains("adresse de base");
        assertThat(AgentController.modelProviderMessage(new OpenAIException("x",
                new RuntimeException(new java.net.UnknownHostException("llama-cpp"))))).contains("adresse de base");
        // Les codes qu'un serveur local ou un compte sans crédit renvoient vraiment.
        assertThat(AgentController.modelProviderMessage(openai(400))).contains("HTTP 400").contains("fenêtre de contexte");
        assertThat(AgentController.modelProviderMessage(openai(402))).contains("crédits");
        assertThat(AgentController.modelProviderMessage(openai(404))).contains("nom du modèle");
        assertThat(AgentController.modelProviderMessage(openai(503))).contains("indisponible").contains("HTTP 503");
        assertThat(AgentController.modelProviderMessage(openai(418))).contains("HTTP 418");
    }

    private static com.openai.errors.OpenAIServiceException openai(int status) {
        return switch (status) {
            case 400 -> com.openai.errors.BadRequestException.builder().headers(com.openai.core.http.Headers.builder().build()).build();
            case 404 -> com.openai.errors.NotFoundException.builder().headers(com.openai.core.http.Headers.builder().build()).build();
            case 503 -> com.openai.errors.InternalServerException.builder().statusCode(503)
                    .headers(com.openai.core.http.Headers.builder().build()).build();
            default -> com.openai.errors.UnexpectedStatusCodeException.builder().statusCode(status)
                    .headers(com.openai.core.http.Headers.builder().build()).build();
        };
    }

    @Test
    void retourne_504_avec_l_identifiant_de_conversation_quand_l_appel_depasse_le_plafond() {
        willThrow(new AgentTimeoutException(Duration.ofSeconds(120), "conv-9"))
                .given(agentService).ask("Anonyme", "conv-1", "bonjour");

        var response = mvc.post().uri("/api/agent/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"conv-1","message":"bonjour"}""");

        assertThat(response).hasStatus(504);
        assertThat(response).bodyJson().extractingPath("$.conversationId").isEqualTo("conv-9");
    }

    @Test
    void rend_une_sortie_structuree() {
        given(agentService.askStructured("Anonyme", "conv-1", "combien de topics ?", Map.of("type", "object")))
                .willReturn(new AgentStructuredAnswer("conv-1", Map.of("total", 8), List.of(), null, "end_turn"));

        var response = mvc.post().uri("/api/agent/chat/structured")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"conv-1","message":"combien de topics ?",
                         "schema":{"type":"object"}}""");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.content.total").isEqualTo(8);
    }

    @Test
    void rejette_une_sortie_structuree_sans_schema() {
        assertThat(mvc.post().uri("/api/agent/chat/structured")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"message":"bonjour","schema":{}}"""))
                .hasStatus(400);
    }

    @Test
    void retourne_502_quand_le_modele_ne_respecte_pas_le_schema() {
        willThrow(new StructuredOutputException(new IllegalStateException("pas du json")))
                .given(agentService).askStructured("Anonyme", null, "bonjour", Map.of("type", "object"));

        assertThat(mvc.post().uri("/api/agent/chat/structured")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"message":"bonjour","schema":{"type":"object"}}"""))
                .hasStatus(502);
    }

    /**
     * Sans ce handler, une clé Anthropic absente ou refusée remontait non attrapée et se
     * traduisait en 401 — le même code que notre propre bearer rejeté. Un appelant au jeton
     * kex.agent.api-key parfaitement valide se voyait répondre comme si ce jeton-là était en
     * cause, sans aucun moyen de distinguer les deux.
     */
    @Test
    void retourne_502_et_non_401_quand_le_fournisseur_anthropic_refuse_la_cle() {
        willThrow(com.anthropic.errors.UnauthorizedException.builder()
                .headers(com.anthropic.core.http.Headers.builder().build())
                .body(com.anthropic.core.JsonValue.from("{\"error\":\"invalid x-api-key\",\"request_id\":\"req_011\"}"))
                .build())
                .given(agentService).ask("Anonyme", "conv-1", "bonjour");

        // Le motif, pas le corps brut du fournisseur : même phrase que sur le flux, et ni l'identifiant de
        // requête ni le JSON ne repartent chez l'appelant.
        assertThat(mvc.post().uri("/api/agent/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"conv-1","message":"bonjour"}"""))
                .hasStatus(502).bodyJson().extractingPath("$.detail")
                .asString().contains("refusé la clé (HTTP 401)").doesNotContain("req_011").doesNotContain("x-api-key");
    }

    /** Même défaut, même correctif, côté OpenRouter — l'autre fournisseur que l'agent sait appeler. */
    @Test
    void retourne_502_et_non_401_quand_la_passerelle_openai_refuse_la_cle() {
        willThrow(new OpenAIException("invalid api key"))
                .given(agentService).askStructured("Anonyme", "conv-1", "bonjour", Map.of("type", "object"));

        assertThat(mvc.post().uri("/api/agent/chat/structured")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"conv-1","message":"bonjour","schema":{"type":"object"}}"""))
                .hasStatus(502);
    }

    /**
     * Le disjoncteur a ouvert : échouer tout de suite en 503 plutôt que de laisser l'appelant
     * attendre le plafond de temps pour redécouvrir une panne déjà constatée.
     */
    @Test
    void retourne_503_quand_le_disjoncteur_du_modele_est_ouvert() {
        willThrow(CallNotPermittedException.createCallNotPermittedException(CircuitBreaker.ofDefaults("agent-model")))
                .given(agentService).ask("Anonyme", "conv-1", "bonjour");

        assertThat(mvc.post().uri("/api/agent/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"conv-1","message":"bonjour"}"""))
                .hasStatus(503);
    }

    @Test
    void expose_les_outils_utilises_par_une_reponse() {
        given(agentService.ask("Anonyme", "conv-1", "bonjour")).willReturn(new AgentAnswer("conv-1", "salut",
                List.of(new AgentEvent.ToolCall("kex_list_topics", 42, false)), null, "end_turn"));

        var response = mvc.post().uri("/api/agent/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"conv-1","message":"bonjour"}""");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.tools[0].tool").isEqualTo("kex_list_topics");
    }

    @Test
    void accepte_les_nouveaux_profils_de_tache_sur_chat_et_flux() {
        given(agentService.askForTask("Anonyme", "conv-r", "analyse", "REASONING"))
                .willReturn(new AgentAnswer("conv-r", "ok", List.of(), null, "end_turn"));
        given(agentService.streamForTask("Anonyme", "conv-s", "résume", "SUMMARIZATION"))
                .willReturn(new AgentStream("conv-s", Flux.just(new AgentEvent.Token("fait"))));

        assertThat(mvc.post().uri("/api/agent/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"conv-r","message":"analyse","task":"REASONING"}"""))
                .hasStatusOk();
        assertThat(mvc.post().uri("/api/agent/chat/stream")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"conv-s","message":"résume","task":"SUMMARIZATION"}"""))
                .hasStatusOk();
    }

    @Test
    void route_la_sortie_structuree_avec_tache_et_expose_la_decision_de_routage() {
        var decision = new RoutingDecision("SQL", "SQL", "sql-fast", "OPENAI", "qwen-sql", false, List.of(), "route nominale");
        given(agentService.askStructuredForTask("Anonyme", "conv-sql", "select lag", Map.of("type", "object"), "SQL"))
                .willReturn(new AgentStructuredAnswer("conv-sql", Map.of("sql", "SELECT 1"),
                        List.of(), null, "end_turn", List.of(), decision));

        var response = mvc.post().uri("/api/agent/chat/structured")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"conv-sql","message":"select lag",
                         "schema":{"type":"object"},"task":"SQL"}""");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.routing.endpoint").isEqualTo("sql-fast");
        assertThat(response).bodyJson().extractingPath("$.routing.resolvedTask").isEqualTo("SQL");
    }

    @Test
    void reprend_une_conversation_a_une_question_et_dit_quand_elle_n_est_plus_en_memoire() {
        given(agentService.branch("Anonyme", "conv-1", "Quel retard ?", 2)).willReturn("conv-2");
        assertThat(mvc.post().uri("/api/agent/conversations/conv-1/branch").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"question":"Quel retard ?","occurrence":2}"""))
                .hasStatus(201).bodyJson().extractingPath("$.conversationId").isEqualTo("conv-2");

        given(agentService.branch("Anonyme", "conv-1", "Oubliée ?", 1))
                .willThrow(new com.kex.agent.agent.UnknownQuestionException());
        assertThat(mvc.post().uri("/api/agent/conversations/conv-1/branch").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"question":"Oubliée ?"}"""))
                .hasStatus(409).bodyJson().extractingPath("$.detail").asString().contains("en mémoire");
    }
}
