// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.requirement;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.OptionalDouble;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Une requête instantanée à Prometheus ({@code POST /api/v1/query}), réduite à ce que la conformité
 * demande : un nombre, ou rien. « Rien » n'est jamais zéro — une série absente, un {@code NaN} (aucun
 * trafic) ou un infini rendent un résultat vide ; une panne lève {@link Unavailable}.
 */
public class PrometheusClient {

    /** Prometheus n'a pas répondu, ou a répondu par une erreur : cela ne dit rien du composant. */
    public static class Unavailable extends RuntimeException {

        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final HttpClient http;
    private final String baseUrl;
    private final String token;
    private final Duration timeout;
    private final ObjectMapper objectMapper;

    public PrometheusClient(String baseUrl, String token, Duration timeout, ObjectMapper objectMapper) {
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.token = token;
        this.timeout = timeout;
        this.objectMapper = objectMapper;
    }

    public OptionalDouble query(String promql) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/query")).timeout(timeout)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("query=" + URLEncoder.encode(promql, StandardCharsets.UTF_8)));
        if (token != null && !token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response;
        try {
            response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new Unavailable("Prometheus injoignable (" + baseUrl + ") : " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable("Appel à Prometheus interrompu", e);
        }
        if (response.statusCode() != 200) {
            throw new Unavailable("Prometheus a répondu " + response.statusCode(), null);
        }
        try {
            return value(objectMapper.readTree(response.body()));
        } catch (IOException e) {
            throw new Unavailable("Réponse de Prometheus illisible", e);
        }
    }

    private static OptionalDouble value(JsonNode body) {
        JsonNode result = body == null ? null : body.path("data").path("result");
        if (result == null || !"success".equals(body.path("status").asText()) || !result.isArray()) {
            throw new Unavailable("Prometheus n'a pas rendu de vecteur", null);
        }
        if (result.isEmpty()) {
            return OptionalDouble.empty();
        }
        if (result.size() > 1) {
            // Les requêtes agrègent toutes en une série : plusieurs voudraient dire en choisir une.
            throw new Unavailable("Prometheus a rendu " + result.size() + " séries au lieu d'une", null);
        }
        String text = result.get(0).path("value").path(1).asText();
        try {
            // « +Inf » et « -Inf », la graphie de Prometheus, ne sont pas celles de Java : illisibles
            // ici, ils sont traités comme NaN, l'absence de mesure.
            double value = Double.parseDouble(text);
            return Double.isFinite(value) ? OptionalDouble.of(value) : OptionalDouble.empty();
        } catch (NumberFormatException e) {
            if (text.endsWith("Inf")) {
                return OptionalDouble.empty();
            }
            throw new Unavailable("Valeur de Prometheus illisible : " + text, e);
        }
    }
}
