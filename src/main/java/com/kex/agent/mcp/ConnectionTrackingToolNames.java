// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.ai.mcp.DefaultMcpToolNamePrefixGenerator;
import org.springframework.ai.mcp.McpConnectionInfo;
import org.springframework.ai.mcp.McpToolNamePrefixGenerator;

/**
 * Nomme les outils comme Spring AI le fait, et retient de quelle connexion chacun vient.
 *
 * <p>{@code SyncMcpToolCallback} n'expose pas la connexion dont il sort, et le chemin piloté par
 * le modèle ne pouvait donc protéger tous les serveurs que par un seul disjoncteur : un serveur
 * en panne coupait les outils des autres. Le générateur de noms, lui, reçoit la connexion — le
 * client MCP s'annonce {@code <nom du client> - <clé de connexion>} — au moment où il baptise
 * chaque outil. Il suffit de la noter au passage ; les noms, eux, ne changent pas d'une lettre, car
 * les règles d'outils, les listes autorisées des tâches et les compétences s'y réfèrent.
 */
public class ConnectionTrackingToolNames implements McpToolNamePrefixGenerator,
        org.springframework.ai.mcp.modern.client.McpModernToolNamePrefixGenerator {

    /** Séparateur posé par l'autoconfiguration entre le nom du client et la clé de connexion. */
    private static final String SEPARATOR = " - ";

    private final McpToolNamePrefixGenerator delegate;
    private final Map<String, String> connections = new ConcurrentHashMap<>();
    private com.kex.agent.tools.DeclaredToolHints hints;

    /** Où noter ce que chaque serveur déclare de ses outils : ce générateur voit tous les descripteurs. */
    public ConnectionTrackingToolNames withHints(com.kex.agent.tools.DeclaredToolHints hints) {
        this.hints = hints;
        return this;
    }

    public ConnectionTrackingToolNames() {
        this(new DefaultMcpToolNamePrefixGenerator());
    }

    ConnectionTrackingToolNames(McpToolNamePrefixGenerator delegate) {
        this.delegate = delegate;
    }

    @Override
    public String prefixedToolName(McpConnectionInfo connectionInfo, McpSchema.Tool tool) {
        // Ne passe que le nom au délégué : DefaultMcpToolNamePrefixGenerator indexe le record Tool entier et
        // renommerait alt_1_<outil> un outil dont la description ou le schéma change au rafraîchissement.
        McpSchema.Tool key = tool == null ? null : McpSchema.Tool.builder().name(tool.name()).build();
        String name = delegate.prefixedToolName(connectionInfo, key);
        connection(connectionInfo).ifPresent(connection -> connections.put(name, connection));
        if (hints != null && tool != null && tool.annotations() != null) {
            hints.record(name, tool.annotations().readOnlyHint(), tool.annotations().destructiveHint());
        }
        return name;
    }

    /**
     * Les outils d'une connexion 2026-07-28 reçoivent <em>le même nom</em> que sous 2025. Le
     * générateur moderne de Spring AI préfixe le nom de la connexion ({@code kafka_explorer_kex_list_topics}),
     * ce qui aurait rendu muettes les règles d'outils, les listes autorisées des tâches et les
     * compétences, toutes écrites avec le nom simple, au moment même où le protocole change. Le nom
     * est donc demandé au générateur 2025, avec un client qui s'annonce comme le ferait celui de
     * Spring AI pour cette connexion ; la connexion et les annotations sont retenues de même.
     */
    @Override
    public String prefixedToolName(org.springframework.ai.mcp.modern.client.McpModernConnectionInfo connectionInfo,
                                   io.modelcontextprotocol.modern.McpSchema.Tool tool) {
        McpSchema.Tool legacy = tool == null ? null : McpSchema.Tool.builder().name(tool.name())
                .annotations(tool.annotations() == null ? null : new McpSchema.ToolAnnotations(null,
                        tool.annotations().readOnlyHint(), tool.annotations().destructiveHint(), null, null, null))
                .build();
        String client = connectionInfo == null ? null : "spring-ai-mcp-client" + SEPARATOR + connectionInfo.name();
        return prefixedToolName(new McpConnectionInfo(null, new McpSchema.Implementation(client, "2026-07-28"), null),
                legacy);
    }

    /** La connexion d'un outil nommé ici, vide pour tout autre : le serveur reste alors inconnu. */
    public Optional<String> connectionOf(String toolName) {
        return Optional.ofNullable(connections.get(toolName));
    }

    // lastIndexOf : un nom de client qui contiendrait lui-même le séparateur ne doit pas rogner la
    // clé de connexion, qui n'en contient jamais (c'est une clé de configuration).
    static Optional<String> connection(McpConnectionInfo info) {
        String client = info == null || info.clientInfo() == null ? null : info.clientInfo().name();
        if (client == null) {
            return Optional.empty();
        }
        int at = client.lastIndexOf(SEPARATOR);
        return at < 0 || at + SEPARATOR.length() >= client.length()
                ? Optional.empty() : Optional.of(client.substring(at + SEPARATOR.length()));
    }
}
