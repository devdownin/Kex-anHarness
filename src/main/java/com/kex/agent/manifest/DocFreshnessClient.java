// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

/**
 * Client HTTP en lecture seule vers {@code GET /api/sources/argos-freshness} d'Argos RAG.
 *
 * <p>Aucune redirection n'est suivie ({@code Redirect.NEVER}) afin de ne jamais diffuser
 * {@code X-API-Key} hors de l'origine configurée. Toute erreur renvoie {@link Optional#empty()} pour
 * que l'appelant qualifie l'état en {@link DocFreshnessReading.Status#UNKNOWN}.
 */
class DocFreshnessClient {

    private static final Logger log = LoggerFactory.getLogger(DocFreshnessClient.class);
    private static final TypeReference<List<IndexedComponent>> LIST_TYPE = new TypeReference<>() { };

    record IndexedComponent(String componentId, String collection, String latestCommitSha,
                            List<String> docTypes, int documentCount) {
    }

    private final HttpClient http;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final String apiKey;
    private final String collection;
    private final Duration timeout;

    DocFreshnessClient(DocFreshnessProperties properties, ObjectMapper objectMapper) {
        this(HttpClient.newBuilder()
                        .connectTimeout(properties.timeout())
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build(),
                objectMapper, properties.ragUrl(), properties.apiKey(), properties.collection(), properties.timeout());
    }

    DocFreshnessClient(HttpClient http, ObjectMapper objectMapper, String baseUrl, String apiKey,
                       String collection, Duration timeout) {
        this.http = http;
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        this.apiKey = apiKey == null ? "" : apiKey;
        this.collection = collection == null ? "" : collection;
        this.timeout = timeout;
    }

    Optional<Map<String, IndexedComponent>> fetch() {
        if (!StringUtils.hasText(baseUrl)) {
            return Optional.empty();
        }
        String query = StringUtils.hasText(collection)
                ? "?collection=" + URLEncoder.encode(collection, StandardCharsets.UTF_8)
                : "";
        URI uri;
        try {
            uri = URI.create(baseUrl + "/api/sources/argos-freshness" + query);
        } catch (IllegalArgumentException e) {
            log.warn("URL Argos RAG invalide pour le contrôle de fraîcheur : {}", e.getMessage());
            return Optional.empty();
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Accept", "application/json")
                .GET();
        if (StringUtils.hasText(apiKey)) {
            request.header("X-API-Key", apiKey);
        }
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("Argos RAG /api/sources/argos-freshness a répondu HTTP {}", response.statusCode());
                return Optional.empty();
            }
            List<IndexedComponent> items = objectMapper.readValue(response.body(), LIST_TYPE);
            Map<String, IndexedComponent> byComponent = new LinkedHashMap<>();
            for (IndexedComponent item : items) {
                if (item != null && StringUtils.hasText(item.componentId())) {
                    byComponent.put(item.componentId(), item);
                }
            }
            return Optional.of(Map.copyOf(byComponent));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Contrôle de fraîcheur documentaire interrompu");
            return Optional.empty();
        } catch (IOException | RuntimeException e) {
            log.warn("Impossible de lire la fraîcheur documentaire dans Argos RAG : {}", e.getMessage());
            return Optional.empty();
        }
    }
}
