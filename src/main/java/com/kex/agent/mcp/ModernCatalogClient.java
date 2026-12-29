// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.util.Map;
import java.util.function.Supplier;

import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.ai.mcp.modern.McpSchemaConverter;
import org.springframework.ai.mcp.modern.client.SyncModernMcpConnection;

/**
 * Une connexion MCP 2026-07-28 vue par le catalogue comme un client 2025.
 *
 * <p>Le protocole n'a plus de poignée de main ni de session : « initialiser » revient à appeler
 * {@code server/discover}, qui rend les capacités et les versions servies, et le résultat
 * d'initialisation que le catalogue affiche est reconstruit à partir de lui, avec la version
 * réellement parlée ({@value #VERSION}). Les résultats passent la frontière par
 * {@link McpSchemaConverter} ; une erreur JSON-RPC redevient une {@link McpError} au même code, que
 * le reste de Kex sait déjà lire.
 *
 * <p>Le client est celui de Spring AI pour cette connexion ({@code applicationClient()}), donc la
 * même configuration (URL, délais, jeton par {@code McpHttpRequestCustomizer}) que le chemin du
 * modèle : il n'y a pas deux manières de joindre un même serveur.
 */
public final class ModernCatalogClient implements McpCatalogClient {

    public static final String VERSION = "2026-07-28";
    static final String SERVER_INFO = "io.modelcontextprotocol/serverInfo";

    private final String name;
    private final java.util.function.Supplier<io.modelcontextprotocol.modern.client.McpSyncClient> client;
    private volatile McpSchema.InitializeResult discovered;
    private volatile java.util.Set<String> extensions = java.util.Set.of();

    /** Une connexion déclarée dans les propriétés Spring AI : le client est le sien, par requête ou partagé. */
    public ModernCatalogClient(SyncModernMcpConnection connection) {
        this(connection.info().name(), connection::applicationClient);
    }

    private ModernCatalogClient(String name, java.util.function.Supplier<io.modelcontextprotocol.modern.client.McpSyncClient> client) {
        this.name = name;
        this.client = client;
    }

    /** Un serveur ajouté à chaud : Kex construit lui-même le client, sans connexion Spring AI à emprunter. */
    public static ModernCatalogClient direct(String connection, io.modelcontextprotocol.modern.client.McpSyncClient client) {
        return new ModernCatalogClient(connection, () -> client);
    }

    public String connection() {
        return name;
    }

    private io.modelcontextprotocol.modern.client.McpSyncClient client() {
        return client.get();
    }

    @Override
    public boolean isInitialized() {
        return discovered != null;
    }

    @Override
    public McpSchema.InitializeResult initialize() {
        var result = translated(() -> client().discover());
        // Les extensions n'ont pas d'équivalent dans les capacités 2025 : gardées à part.
        extensions = result.capabilities() == null || result.capabilities().extensions() == null ? java.util.Set.of()
                : java.util.Set.copyOf(result.capabilities().extensions().keySet());
        McpSchema.ServerCapabilities capabilities = result.capabilities() == null ? null
                : McpSchemaConverter.convert(result.capabilities(), McpSchema.ServerCapabilities.class);
        discovered = new McpSchema.InitializeResult(VERSION, capabilities, serverInfo(result.meta()),
                result.instructions());
        return discovered;
    }

    /** Ce que le serveur dit de lui dans {@code _meta} ; sinon la clé de connexion, jamais un nom inventé. */
    static McpSchema.Implementation serverInfo(Map<String, Object> meta) {
        if (meta != null && meta.get(SERVER_INFO) instanceof Map<?, ?> info && info.get("name") instanceof String name) {
            Object version = info.get("version");
            return new McpSchema.Implementation(name, version == null ? "" : version.toString());
        }
        return null;
    }

    /** Vrai si {@code server/discover} a déclaré cette extension (par exemple {@code io.modelcontextprotocol/skills}). */
    public boolean declaresExtension(String extension) {
        if (discovered == null) initialize();
        return extensions.contains(extension);
    }

    @Override
    public McpSchema.InitializeResult getCurrentInitializationResult() {
        return discovered;
    }

    @Override
    public McpSchema.Implementation getServerInfo() {
        McpSchema.InitializeResult current = discovered;
        return current == null ? null : current.serverInfo();
    }

    @Override
    public McpSchema.Implementation getClientInfo() {
        // Même forme que les clients 2025 de Spring AI (« nom - connexion ») : c'est ainsi que le
        // catalogue retrouve la connexion d'un client.
        return new McpSchema.Implementation("spring-ai-mcp-client - " + connection(), VERSION);
    }

    @Override
    public McpSchema.ServerCapabilities getServerCapabilities() {
        McpSchema.InitializeResult current = discovered;
        return current == null ? null : current.capabilities();
    }

    @Override
    public McpSchema.ListToolsResult listTools() {
        return listTools(null);
    }

    @Override
    public McpSchema.ListToolsResult listTools(String cursor) {
        return convert(translated(() -> client().tools().cursor(cursor).list()), McpSchema.ListToolsResult.class);
    }

    @Override
    public McpSchema.CallToolResult callTool(McpSchema.CallToolRequest request) {
        Object token = request.meta() == null ? null : request.meta().get(ToolProgress.META_KEY);
        return convert(translated(() -> {
            var call = client().tool(request.name()).arguments(request.arguments() == null ? Map.of() : request.arguments());
            // Ce client tire lui-même le jeton envoyé au serveur ; le nôtre ne sert qu'à retrouver l'échange.
            return (token == null ? call : call.progress(update -> ToolProgress.publish(token, update.progress(),
                    update.total(), update.message()))).call();
        }), McpSchema.CallToolResult.class);
    }

    @Override
    public McpSchema.ListResourcesResult listResources() {
        return listResources(null);
    }

    @Override
    public McpSchema.ListResourcesResult listResources(String cursor) {
        return convert(translated(() -> client().resources().cursor(cursor).list()), McpSchema.ListResourcesResult.class);
    }

    @Override
    public McpSchema.ListResourceTemplatesResult listResourceTemplates(String cursor) {
        return convert(translated(() -> client().resourceTemplates().cursor(cursor).list()),
                McpSchema.ListResourceTemplatesResult.class);
    }

    @Override
    public McpSchema.ListPromptsResult listPrompts() {
        return listPrompts(null);
    }

    @Override
    public McpSchema.ListPromptsResult listPrompts(String cursor) {
        return convert(translated(() -> client().prompts().cursor(cursor).list()), McpSchema.ListPromptsResult.class);
    }

    @Override
    public McpSchema.GetPromptResult getPrompt(McpSchema.GetPromptRequest request) {
        Map<String, String> arguments = new java.util.LinkedHashMap<>();
        if (request.arguments() != null) request.arguments().forEach((key, value) -> arguments.put(key, String.valueOf(value)));
        return convert(translated(() -> client().prompt(request.name()).arguments(arguments).get()),
                McpSchema.GetPromptResult.class);
    }

    @Override
    public McpSchema.ReadResourceResult readResource(McpSchema.ReadResourceRequest request) {
        return convert(translated(() -> client().resource(request.uri()).read()), McpSchema.ReadResourceResult.class);
    }

    @Override
    public void close() {
        // La connexion appartient à Spring AI, qui la ferme avec le contexte.
    }

    private static <T> T convert(Object modern, Class<T> legacy) {
        return modern == null ? null : McpSchemaConverter.convert(modern, legacy);
    }

    static <T> T translated(Supplier<T> call) {
        try {
            return call.get();
        }
        catch (McpException ex) {
            var error = ex.error();
            throw new McpError(new McpSchema.JSONRPCResponse.JSONRPCError(
                    error == null ? McpSchema.ErrorCodes.INTERNAL_ERROR : error.code(),
                    error == null ? ex.getMessage() : error.message(), error == null ? null : error.data()));
        }
    }
}
