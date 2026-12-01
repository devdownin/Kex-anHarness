// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.execution.ToolExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

class DynamicMcpToolCallbackProviderTest {

    private static ToolCallback callback(McpToolResult result) {
        McpToolCatalog catalog = mock(McpToolCatalog.class);
        McpServerInfo server = mock(McpServerInfo.class);
        given(server.connection()).willReturn("runtime");
        given(server.tools()).willReturn(List.of(new McpToolInfo("lookup", "Cherche", Map.of("type", "object"))));
        given(catalog.dynamicServers()).willReturn(List.of(server));
        given(catalog.isToolAllowed("runtime", "lookup")).willReturn(true);
        given(catalog.call(eq("runtime"), eq("lookup"), anyMap(), any())).willReturn(result);
        return new DynamicMcpToolCallbackProvider(catalog, new ObjectMapper()).getToolCallbacks()[0];
    }

    @Test
    void rend_le_texte_d_un_appel_reussi() {
        assertThat(callback(new McpToolResult("runtime", "lookup", false, List.of("trouvé"), null)).call("{}"))
                .isEqualTo("trouvé");
    }

    @Test
    void une_erreur_d_outil_est_une_exception_comme_pour_une_connexion_declaree() {
        // Rendue comme un résultat, elle passait pour une réponse : le cache des lectures l'aurait
        // gardée et servie à d'autres appelants comme si l'outil avait répondu.
        assertThatThrownBy(() -> callback(new McpToolResult("runtime", "lookup", true, List.of("topic inconnu"), null))
                .call("{}"))
                .isInstanceOf(ToolExecutionException.class)
                .hasMessageContaining("topic inconnu");
    }
}
