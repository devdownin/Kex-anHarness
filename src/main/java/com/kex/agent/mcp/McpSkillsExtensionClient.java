// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.ai.mcp.client.common.autoconfigure.properties.McpStreamableHttpClientProperties;
import org.springframework.util.StringUtils;

/**
 * {@code skills/list} de l'extension Skills (SEP-2640), sur une connexion MCP 2026-07-28.
 *
 * <p>Le client 2026 du SDK ne connaît que les méthodes du protocole de base et n'offre pas d'envoi
 * générique : la requête part donc ici, en JSON-RPC, avec ce que le protocole exige de toute requête
 * (en-têtes {@code MCP-Protocol-Version} et {@code Mcp-Method}, {@code _meta} de version et de
 * capacités) et le même en-tête d'authentification que la connexion — calculé par la même règle
 * d'origine et de chemin, jamais posé vers un autre serveur. Les fichiers eux-mêmes se lisent par
 * {@code resources/read}, avec le client du SDK, comme l'extension le prévoit.
 */
public final class McpSkillsExtensionClient {

    public static final String EXTENSION = "io.modelcontextprotocol/skills";
    private static final int MAX_PAGES = 20;

    /** Où joindre une connexion ajoutée à chaud, et avec quels en-têtes : elle n'est dans aucune propriété. */
    public record Target(URI endpoint, Map<String, String> headers) {
    }

    private final McpStreamableHttpClientProperties connections;
    private final Function<URI, Optional<Map.Entry<String, String>>> authorization;
    private final Function<String, Optional<Target>> dynamic;
    private final ObjectMapper json;
    private final HttpClient http;
    private final Duration timeout;

    public McpSkillsExtensionClient(McpStreamableHttpClientProperties connections,
                                    Function<URI, Optional<Map.Entry<String, String>>> authorization,
                                    ObjectMapper json, HttpClient http, Duration timeout) {
        this(connections, authorization, name -> Optional.empty(), json, http, timeout);
    }

    public McpSkillsExtensionClient(McpStreamableHttpClientProperties connections,
                                    Function<URI, Optional<Map.Entry<String, String>>> authorization,
                                    Function<String, Optional<Target>> dynamic,
                                    ObjectMapper json, HttpClient http, Duration timeout) {
        this.dynamic = dynamic;
        this.connections = connections;
        this.authorization = authorization;
        this.json = json;
        this.http = http;
        this.timeout = timeout;
    }

    /** Toutes les entrées publiées, pages comprises ; chaque entrée garde la forme de l'extension. */
    public ArrayNode list(String connection) {
        Optional<Target> added = dynamic.apply(connection);
        URI endpoint = added.map(Target::endpoint).orElseGet(() -> endpoint(connection));
        Map<String, String> extra = added.map(Target::headers).orElse(Map.of());
        ArrayNode skills = json.createArrayNode();
        String cursor = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            JsonNode result = call(endpoint, extra, cursor);
            result.path("skills").forEach(skills::add);
            cursor = result.path("nextCursor").asText(null);
            if (!StringUtils.hasText(cursor)) return skills;
        }
        throw new IllegalStateException("skills/list sur « " + connection + " » dépasse " + MAX_PAGES + " pages");
    }

    private URI endpoint(String connection) {
        var parameters = connections.getConnections().get(connection);
        if (parameters == null || !StringUtils.hasText(parameters.url())) {
            throw new IllegalStateException("« " + connection + " » n'est pas une connexion streamable-HTTP déclarée");
        }
        String path = StringUtils.hasText(parameters.endpoint()) ? parameters.endpoint() : "/mcp";
        return URI.create(parameters.url().replaceAll("/+$", "") + path);
    }

    private JsonNode call(URI endpoint, Map<String, String> extra, String cursor) {
        ObjectNode params = json.createObjectNode();
        if (cursor != null) params.put("cursor", cursor);
        params.putObject("_meta").put("io.modelcontextprotocol/protocolVersion", ModernCatalogClient.VERSION)
                .putObject("io.modelcontextprotocol/clientCapabilities");
        ObjectNode body = json.createObjectNode().put("jsonrpc", "2.0").put("id", 1).put("method", "skills/list");
        body.set("params", params);
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint).timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .header("MCP-Protocol-Version", ModernCatalogClient.VERSION)
                .header("Mcp-Method", "skills/list");
        if (extra.isEmpty()) {
            authorization.apply(endpoint).ifPresent(header -> request.header(header.getKey(), header.getValue()));
        }
        else {
            extra.forEach(request::header);
        }
        try {
            HttpResponse<String> response = http.send(request.POST(HttpRequest.BodyPublishers.ofString(
                    json.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
            JsonNode answer = json.readTree(lastMessage(response.body()));
            if (answer.has("error")) {
                throw new IllegalStateException("skills/list refusé (" + answer.path("error").path("code").asInt() + ") : "
                        + answer.path("error").path("message").asText());
            }
            if (response.statusCode() / 100 != 2 || !answer.has("result")) {
                throw new IllegalStateException("skills/list : HTTP " + response.statusCode());
            }
            return answer.path("result");
        }
        catch (java.io.IOException ex) {
            throw new IllegalStateException("skills/list illisible : " + ex.getMessage(), ex);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("skills/list interrompu", ex);
        }
    }

    /** Une réponse JSON, ou un flux SSE dont le dernier événement porte la réponse JSON-RPC. */
    static String lastMessage(String body) {
        if (body == null) return "";
        return body.lines().filter(line -> line.startsWith("data:")).map(line -> line.substring(5).trim())
                .reduce((first, last) -> last).orElse(body.trim());
    }
}
