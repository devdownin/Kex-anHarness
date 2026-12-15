// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Lecture du dépôt des manifestes ({@code /manifests/<component_id>/<commit>.json}, service
 * {@code manifests} de la pile Argos). Lecture seule : Kex ne publie rien. La liste est celle de
 * l'index JSON de nginx ({@code autoindex_format json}) : {@code name}, {@code type}, {@code mtime}.
 *
 * <p>Seuls des chemins relatifs sont lus, résolus contre l'adresse configurée : un événement qui
 * citerait une autre adresse ne ferait pas lire à Kex un hôte que l'exploitant n'a pas choisi.
 */
public class ManifestRepositoryClient {

    /** Une entrée de l'index d'un dossier du dépôt. */
    public record Entry(String name, boolean directory, Instant modifiedAt) {
    }

    private final RestClient client;
    private final ObjectMapper objectMapper;

    public ManifestRepositoryClient(String baseUrl, Duration timeout, ObjectMapper objectMapper) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(timeout).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(timeout);
        this.client = RestClient.builder()
                .baseUrl(baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl)
                .requestFactory(factory)
                .build();
        this.objectMapper = objectMapper;
    }

    /** L'index d'un dossier ({@code /manifests/} ou {@code /manifests/<id>/}). */
    public List<Entry> list(String directory) {
        String body = fetch(directory.endsWith("/") ? directory : directory + "/");
        List<Entry> entries = new ArrayList<>();
        try {
            JsonNode index = objectMapper.readTree(body);
            if (index == null || !index.isArray()) {
                throw new IllegalStateException("Index du dépôt illisible pour " + directory);
            }
            for (JsonNode node : index) {
                entries.add(new Entry(node.path("name").asText(), "directory".equals(node.path("type").asText()),
                        mtime(node.path("mtime").asText(null))));
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Index du dépôt illisible pour " + directory, e);
        }
        return entries;
    }

    /** Le contenu d'un chemin relatif du dépôt, qui doit commencer par {@code /manifests/}. */
    public String fetch(String path) {
        if (path == null || !path.startsWith("/manifests/") || path.contains("..")) {
            throw new IllegalArgumentException("Chemin hors du dépôt des manifestes : " + path);
        }
        return client.get().uri(path).retrieve().body(String.class);
    }

    private static Instant mtime(String value) {
        if (value == null) {
            return null;
        }
        try {
            return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
