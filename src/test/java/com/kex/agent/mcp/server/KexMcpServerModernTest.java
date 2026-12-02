// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp.server;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.kafka.KafkaViewService;
import com.kex.agent.supervision.SupervisionService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.info.BuildProperties;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * La révision 2026-07-28 de MCP (sans état, {@code _meta} par requête, en-têtes contrôlés), lue dans
 * {@code schema/2026-07-28/schema.ts} et {@code docs/specification/2026-07-28} du dépôt de la
 * spécification ; et la cohabitation avec l'ancienne, que les clients d'aujourd'hui parlent encore.
 */
class KexMcpServerModernTest {

    private static final String PATH = "/api/agent/mcp-server";
    private static final String MODERN = "2026-07-28";
    private MockMvc mvc;
    private McpClientSessionRegistry sessions;

    @BeforeEach
    void setUp() {
        var beans = new StaticListableBeanFactory(Map.of("supervision", mock(SupervisionService.class),
                "kafka", mock(KafkaViewService.class)));
        sessions = new McpClientSessionRegistry(java.time.Clock.systemUTC(), java.time.Duration.ofMinutes(30),
                java.time.Duration.ofMinutes(5));
        mvc = MockMvcBuilders.standaloneSetup(new KexMcpServerController(new ObjectMapper(),
                beans.getBeanProvider(SupervisionService.class), beans.getBeanProvider(KafkaViewService.class),
                new KexMcpServerProperties(true, Set.of("https://console.example"), 120, false,
                        java.time.Duration.ofMinutes(30), java.time.Duration.ofMinutes(5)),
                beans.getBeanProvider(BuildProperties.class), beans.getBeanProvider(McpServerAuditPublisher.class),
                beans.getBeanProvider(McpServerRateLimiter.class), new SimpleMeterRegistry(), sessions)).build();
    }

    private static String meta(String version) {
        return "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"" + version + "\","
                + "\"io.modelcontextprotocol/clientCapabilities\":{},"
                + "\"io.modelcontextprotocol/clientInfo\":{\"name\":\"probe\",\"version\":\"1\"}}";
    }

    private static MockHttpServletRequestBuilder modern(String method, String params, String name) {
        return modern(method, params, name, method, MODERN);
    }

    /** Une requête moderne dont les en-têtes peuvent contredire le corps. */
    private static MockHttpServletRequestBuilder modern(String method, String params, String name, String methodHeader,
                                                        String versionHeader) {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":{"
                + (params.isEmpty() ? "" : params + ",") + meta(MODERN) + "}}";
        var request = post(PATH).contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .header("MCP-Protocol-Version", versionHeader).header("Mcp-Method", methodHeader).content(body)
                .principal(new UsernamePasswordAuthenticationToken("operator", "n/a",
                        AuthorityUtils.createAuthorityList("ROLE_OPERATOR")));
        return name == null ? request : request.header("Mcp-Name", name);
    }

    @Test
    void server_discover_dit_les_versions_les_capacites_et_l_identite() throws Exception {
        mvc.perform(modern("server/discover", "", null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.resultType").value("complete"))
                .andExpect(jsonPath("$.result.supportedVersions[0]").value(MODERN))
                .andExpect(jsonPath("$.result.supportedVersions").value(org.hamcrest.Matchers.hasItem("2025-11-25")))
                .andExpect(jsonPath("$.result.capabilities.tools").isMap())
                .andExpect(jsonPath("$.result._meta['io.modelcontextprotocol/serverInfo'].name").value("Kex-anHarness"))
                .andExpect(jsonPath("$.result.ttlMs").value(3_600_000))
                .andExpect(jsonPath("$.result.cacheScope").value("private"));
    }

    @Test
    void une_requete_moderne_est_servie_sans_session_et_porte_les_champs_de_la_revision() throws Exception {
        mvc.perform(modern("tools/list", "", null))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Mcp-Session-Id"))
                .andExpect(jsonPath("$.result.tools.length()").value(7))
                .andExpect(jsonPath("$.result.resultType").value("complete"))
                .andExpect(jsonPath("$.result.ttlMs").value(3_600_000));
        mvc.perform(modern("tools/call", "\"name\":\"harness_status\",\"arguments\":{}", "harness_status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.resultType").value("complete"))
                .andExpect(jsonPath("$.result.ttlMs").doesNotExist());
        mvc.perform(modern("resources/read", "\"uri\":\"kex://supervision/alerts\"", "kex://supervision/alerts"))
                .andExpect(jsonPath("$.result.ttlMs").value(0))
                .andExpect(jsonPath("$.result.cacheScope").value("private"));
        assertThat(sessions.snapshot()).isEmpty();
    }

    @Test
    void un_en_tete_qui_contredit_le_corps_est_refuse_en_400_header_mismatch() throws Exception {
        // Mcp-Method d'une autre méthode : une passerelle qui route sur l'en-tête verrait autre chose.
        mvc.perform(modern("tools/list", "", null, "prompts/list", MODERN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value(-32020));
        // Mcp-Name d'un autre outil.
        mvc.perform(modern("tools/call", "\"name\":\"harness_status\",\"arguments\":{}", "harness_alerts"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value(-32020));
        // Mcp-Name absent là où il est requis.
        mvc.perform(modern("prompts/get", "\"name\":\"harness_supervision_triage\"", null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value(-32020));
        // Version de l'en-tête différente de celle de _meta.
        mvc.perform(modern("tools/list", "", null, "tools/list", "2025-11-25"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value(-32020));
    }

    @Test
    void mcp_name_en_base64_est_decode_avant_la_comparaison() throws Exception {
        String encoded = "=?base64?" + Base64.getEncoder().encodeToString(
                "harness_status".getBytes(StandardCharsets.UTF_8)) + "?=";
        mvc.perform(modern("tools/call", "\"name\":\"harness_status\",\"arguments\":{}", encoded))
                .andExpect(status().isOk());
        assertThat(KexMcpServerController.decodeHeader("=?base64?not base64?=")).isNull();
    }

    @Test
    void une_version_inconnue_repond_unsupported_avec_les_versions_servies() throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{" + meta("2099-01-01") + "}}";
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                        .header("MCP-Protocol-Version", "2099-01-01").header("Mcp-Method", "tools/list").content(body)
                        .principal(new UsernamePasswordAuthenticationToken("operator", "n/a",
                                AuthorityUtils.createAuthorityList("ROLE_OPERATOR"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value(-32022))
                .andExpect(jsonPath("$.error.data.requested").value("2099-01-01"))
                .andExpect(jsonPath("$.error.data.supported[0]").value(MODERN));
    }

    @Test
    void un_meta_incomplet_est_malforme_et_ping_n_existe_plus() throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{\"_meta\":"
                + "{\"io.modelcontextprotocol/protocolVersion\":\"" + MODERN + "\"}}}";
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                        .header("MCP-Protocol-Version", MODERN).header("Mcp-Method", "tools/list").content(body)
                        .principal(new UsernamePasswordAuthenticationToken("operator", "n/a",
                                AuthorityUtils.createAuthorityList("ROLE_OPERATOR"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value(-32602));
        mvc.perform(modern("ping", "", null))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value(-32601));
    }

    @Test
    void ressource_introuvable_vaut_32602_en_moderne_et_32002_en_ancien() throws Exception {
        mvc.perform(modern("resources/read", "\"uri\":\"kex://nope\"", "kex://nope"))
                .andExpect(jsonPath("$.error.code").value(-32602));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                        .header("MCP-Protocol-Version", "2025-11-25")
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"resources/read\",\"params\":{\"uri\":\"kex://nope\"}}")
                        .principal(new UsernamePasswordAuthenticationToken("operator", "n/a",
                                AuthorityUtils.createAuthorityList("ROLE_OPERATOR"))))
                .andExpect(jsonPath("$.error.code").value(-32002));
    }

    @Test
    void un_client_ancien_negocie_la_2025_11_25_et_garde_sa_session() throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                                + "\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},"
                                + "\"clientInfo\":{\"name\":\"legacy\",\"version\":\"1\"}}}")
                        .principal(new UsernamePasswordAuthenticationToken("operator", "n/a",
                                AuthorityUtils.createAuthorityList("ROLE_OPERATOR"))))
                .andExpect(status().isOk())
                .andExpect(header().exists("Mcp-Session-Id"))
                .andExpect(jsonPath("$.result.protocolVersion").value("2025-11-25"))
                .andExpect(jsonPath("$.result.resultType").doesNotExist());
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                        .header("MCP-Protocol-Version", "2025-11-25")
                        .content("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}")
                        .principal(new UsernamePasswordAuthenticationToken("operator", "n/a",
                                AuthorityUtils.createAuthorityList("ROLE_OPERATOR"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.tools.length()").value(7));
    }
}
