// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.McpServer;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.modern.server.feature.ToolsFeature;
import io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport;
import jakarta.servlet.Filter;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.springframework.ai.mcp.modern.InMemorySyncToolRepository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Un serveur MCP 2026-07-28 seul — pas de {@code initialize}, pas de session — construit avec le SDK
 * officiel et servi par un Tomcat embarqué, derrière un jeton Bearer. Il ne sait pas parler 2025 :
 * un client Kex qui n'aurait pas réellement basculé échouerait contre lui, ce qui est le but.
 */
final class ModernFakeMcpServer implements AutoCloseable {

    static final String TOKEN = "modern-token";

    final AtomicInteger calls = new AtomicInteger();
    final java.util.List<String> traceparents = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final InMemorySyncToolRepository repository;
    private final Tomcat tomcat = new Tomcat();
    private final int port;

    ModernFakeMcpServer() throws Exception {
        var json = new JacksonMcpJsonMapper(JsonMapper.builder().build());
        var echo = McpSyncTool.of(McpSchema.Tool.builder("kex_list_topics", Map.of("type", "object"))
                        .description("Liste les topics")
                        .annotations(McpSchema.ToolAnnotations.builder().readOnlyHint(true).destructiveHint(false).build())
                        .build(),
                (context, request) -> {
                    calls.incrementAndGet();
                    return McpSyncResponse.result(McpSchema.CallToolResult.builder()
                            .addContent(new McpSchema.TextContent(null, "orders, payments", null))
                            .structuredContent(Map.of("topics", List.of("orders", "payments")))
                            .build());
                });
        var reset = McpSyncTool.of(McpSchema.Tool.builder("kex_reset_offsets", Map.of("type", "object"))
                        .annotations(McpSchema.ToolAnnotations.builder().readOnlyHint(false).destructiveHint(true).build())
                        .build(),
                (context, request) -> McpSyncResponse.result(McpSchema.CallToolResult.builder().addContent(new McpSchema.TextContent(null, "ok", null)).build()));
        repository = InMemorySyncToolRepository.builder().tools(List.of(echo, reset)).build();
        McpServer server = McpServer.builder()
                .serverInfo(McpSchema.Implementation.builder("modern-fake", "1.0").build())
                .supportedVersions(List.of("2026-07-28"))
                .jsonMapper(json)
                .feature(ToolsFeature.ofSync(repository))
                // L'extension Skills déclarée, comme le fait l'Explorer : seule sa déclaration importe ici.
                .feature(new io.modelcontextprotocol.modern.server.McpFeature() {
                    @Override
                    public java.util.Set<String> methods() {
                        return java.util.Set.of("skills/list");
                    }

                    @Override
                    public void capabilities(McpSchema.ServerCapabilities.Builder capabilities) {
                        capabilities.extension("io.modelcontextprotocol/skills", Map.of());
                    }

                    @Override
                    public reactor.core.publisher.Mono<? extends io.modelcontextprotocol.modern.server.McpAsyncResponse<? extends McpSchema.Result>> handle(
                            io.modelcontextprotocol.modern.server.McpRequestContext context, Object params) {
                        return reactor.core.publisher.Mono.error(new IllegalStateException("non utilisé"));
                    }
                })
                .build();
        HttpServletMcpTransport transport = HttpServletMcpTransport.builder(server).jsonMapper(json).endpoint("/mcp").build();

        File base = Files.createTempDirectory("modern-mcp").toFile();
        tomcat.setBaseDir(base.getAbsolutePath());
        tomcat.setPort(0);
        tomcat.getConnector();
        Context context = tomcat.addContext("", base.getAbsolutePath());
        Tomcat.addServlet(context, "mcp", transport).setAsyncSupported(true);
        context.addServletMappingDecoded("/mcp", "mcp");
        var filter = new org.apache.tomcat.util.descriptor.web.FilterDef();
        filter.setFilterName("bearer");
        filter.setFilter((Filter) (request, response, chain) -> {
            var http = (jakarta.servlet.http.HttpServletRequest) request;
            String traceparent = http.getHeader("traceparent");
            if (traceparent != null) traceparents.add(traceparent);
            if (!("Bearer " + TOKEN).equals(http.getHeader("Authorization"))) {
                ((jakarta.servlet.http.HttpServletResponse) response).sendError(401);
                return;
            }
            chain.doFilter(request, response);
        });
        filter.setAsyncSupported("true");
        context.addFilterDef(filter);
        var map = new org.apache.tomcat.util.descriptor.web.FilterMap();
        map.setFilterName("bearer");
        map.addURLPattern("/*");
        context.addFilterMap(map);
        tomcat.start();
        port = tomcat.getConnector().getLocalPort();
    }

    int port() {
        return port;
    }

    /** Un outil publié après le démarrage, sans notification : ce que fait une mise à jour du serveur. */
    void addTool(String name) {
        repository.add(McpSyncTool.of(McpSchema.Tool.builder(name, Map.of("type", "object"))
                        .annotations(McpSchema.ToolAnnotations.builder().readOnlyHint(true).destructiveHint(false).build())
                        .build(),
                (context, request) -> McpSyncResponse.result(McpSchema.CallToolResult.builder()
                        .addContent(new McpSchema.TextContent(null, "ok", null)).build())));
    }

    /** Un outil long, qui annonce une étape avant de répondre. */
    void addProgressTool(String name, String step) {
        repository.add(McpSyncTool.of(McpSchema.Tool.builder(name, Map.of("type", "object"))
                        .annotations(McpSchema.ToolAnnotations.builder().readOnlyHint(true).destructiveHint(false).build())
                        .build(),
                (context, request) -> McpSyncResponse.streaming(notifier -> {
                    notifier.progress(3, 12d, step);
                    java.util.concurrent.locks.LockSupport.parkNanos(200_000_000);
                    return McpSchema.CallToolResult.builder().addContent(new McpSchema.TextContent(null, "ok", null)).build();
                })));
    }

    @Override
    public void close() {
        try {
            tomcat.stop();
            tomcat.destroy();
        }
        catch (Exception ignored) {
            // Fin de test.
        }
    }
}
