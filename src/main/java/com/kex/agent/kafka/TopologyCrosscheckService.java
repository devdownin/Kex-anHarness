// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Topologie déclarée contre topologie observée : les topics que le code nomme, tels que MyArchitec les
 * relève ({@code extract_spec_surfaces}), et ceux que Kafka SQL Explorer liste dans le cluster.
 *
 * <p>Ce que le croisement s'interdit, chaque point tenu par un test :
 * <ul>
 *   <li>dire « absent » d'un topic non retrouvé dans un relevé partiel — une liste du cluster tronquée
 *       ou illisible ne prouve pas une absence ;</li>
 *   <li>dire « inutilisé » d'un topic du cluster que le code ne nomme pas en clair — un client Kafka
 *       sans nom lisible, un {@code ${…}} ou un motif peuvent le viser. Chaque référence non résolue est
 *       comptée et citée, et la colonne s'appelle « non retrouvés dans le code lu » ;</li>
 *   <li>inventer un nom — seuls les littéraux entre guillemets de {@code topics = …} sont lus.</li>
 * </ul>
 */
@Service
public class TopologyCrosscheckService {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** {@code topics = "a"} ou {@code topics = {"a", "b"}} ; {@code topics = CONSTANTE} n'est pas lu. */
    private static final Pattern TOPICS = Pattern.compile("\\btopics\\s*=\\s*(\\{[^}]*}?|\"[^\"]*\"|[^,)]+)");
    private static final Pattern QUOTED = Pattern.compile("\"([^\"]*)\"");

    /** MyArchitec coupe le texte de l'annotation à cette longueur : au-delà, la liste peut manquer. */
    static final int ANNOTATION_CUT = 120;

    private final McpToolCatalog tools;
    private final KafkaViewService kafka;
    private final TopologyCrosscheckProperties properties;

    public TopologyCrosscheckService(McpToolCatalog tools, KafkaViewService kafka, TopologyCrosscheckProperties properties) {
        this.tools = tools;
        this.kafka = kafka;
        this.properties = properties;
    }

    public boolean enabled() {
        return properties.enabled();
    }

    /** Le croisement, en structure sérialisable ; un échec de lecture est dit, jamais levé. */
    public Map<String, Object> crosscheck(String sourcePath, String ref) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (!StringUtils.hasText(sourcePath)) {
            result.put("error", "source_path est requis : le dépôt dont on lit les topics déclarés");
            return result;
        }
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("source_path", sourcePath);
        if (StringUtils.hasText(ref)) arguments.put("ref", ref);
        JsonNode surfaces;
        try {
            surfaces = body(tools.call(properties.connection(), properties.tool(), arguments));
        }
        catch (RuntimeException ex) {
            result.put("error", "MyArchitec n'a pas pu lire le dépôt : " + ex.getMessage());
            return result;
        }
        if (surfaces == null || surfaces.has("error") || !surfaces.path("surfaces").isObject()) {
            result.put("error", "MyArchitec n'a pas rendu les surfaces du code"
                    + (surfaces != null && surfaces.has("error") ? " : " + surfaces.get("error").path("message").asText("") : ""));
            return result;
        }
        return compare(surfaces, kafka.topics());
    }

    /** Le croisement lui-même, sans appel : ce que les tests exercent. */
    public static Map<String, Object> compare(JsonNode surfaces, KafkaTopics cluster) {
        Map<String, List<Map<String, Object>>> declared = new LinkedHashMap<>();
        List<Map<String, Object>> unresolved = new ArrayList<>();
        for (JsonNode item : surfaces.path("surfaces").path("messaging_and_events")) {
            String kind = item.path("kind").asText("");
            Map<String, Object> site = site(item);
            if (kind.equals("kafka_listener")) {
                listener(item.path("details").path("annotation").asText(""), site, declared, unresolved);
            }
            else if (kind.startsWith("kafka")) {
                unresolved.add(with(site, "reason", "client Kafka sans nom de topic lisible"));
            }
        }
        boolean codeTruncated = surfaces.path("truncated").path("messaging_and_events").asBoolean(false);

        Map<String, Object> result = new LinkedHashMap<>();
        JsonNode source = surfaces.path("source");
        result.put("source", Map.of("location", source.path("location").asText(""),
                "commit", source.path("commit").asText("")));
        result.put("declared", declared.entrySet().stream()
                .map(entry -> Map.<String, Object>of("topic", entry.getKey(), "sites", entry.getValue())).toList());
        result.put("unresolved", unresolved);
        result.put("codeTruncated", codeTruncated);

        Map<String, Object> observed = new LinkedHashMap<>();
        boolean clusterRead = cluster.unavailable() == null;
        boolean clusterComplete = clusterRead && !cluster.truncated()
                && (cluster.coverage() == null || cluster.coverage().complete());
        observed.put("read", clusterRead);
        observed.put("complete", clusterComplete);
        observed.put("topics", cluster.topics().size());
        observed.put("unavailable", cluster.unavailable());
        result.put("cluster", observed);

        Set<String> inCluster = new TreeSet<>();
        cluster.topics().forEach(topic -> inCluster.add(topic.name()));
        List<String> present = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        declared.keySet().forEach(topic -> (inCluster.contains(topic) ? present : missing).add(topic));
        List<String> unreferenced = inCluster.stream()
                .filter(topic -> !declared.containsKey(topic) && !topic.startsWith("__")).toList();
        result.put("declaredPresent", present);
        result.put("declaredNotFound", clusterRead ? missing : List.of());
        result.put("presentNotFoundInCode", unreferenced);
        result.put("conclusive", Map.of(
                "absence", clusterComplete,
                "unreferenced", unresolved.isEmpty() && !codeTruncated));
        return result;
    }

    private static void listener(String annotation, Map<String, Object> site,
                                 Map<String, List<Map<String, Object>>> declared, List<Map<String, Object>> unresolved) {
        if (annotation.length() >= ANNOTATION_CUT) {
            unresolved.add(with(site, "reason", "annotation coupée par MyArchitec : la liste des topics peut manquer"));
        }
        if (annotation.contains("topicPattern")) {
            unresolved.add(with(site, "reason", "motif de topics (topicPattern), non résolu"));
        }
        if (annotation.contains("topicPartitions")) {
            unresolved.add(with(site, "reason", "topicPartitions, non lu"));
        }
        Matcher topics = TOPICS.matcher(annotation);
        if (!topics.find()) {
            if (!annotation.contains("topicPattern") && !annotation.contains("topicPartitions")) {
                unresolved.add(with(site, "reason", "écouteur sans topics lisibles"));
            }
            return;
        }
        Matcher quoted = QUOTED.matcher(topics.group(1));
        boolean any = false;
        while (quoted.find()) {
            any = true;
            String name = quoted.group(1).strip();
            if (name.contains("${") || name.contains("#{")) {
                unresolved.add(with(site, "reason", "nom paramétré « " + name + " », non résolu"));
            }
            else if (!name.isEmpty()) {
                declared.computeIfAbsent(name, key -> new ArrayList<>()).add(site);
            }
        }
        if (!any) {
            unresolved.add(with(site, "reason", "topics donnés par une constante (" + topics.group(1).strip() + "), non résolue"));
        }
    }

    private static Map<String, Object> site(JsonNode item) {
        Map<String, Object> site = new LinkedHashMap<>();
        site.put("path", item.path("path").asText(""));
        site.put("line", item.path("start_line").asInt(0));
        site.put("symbol", item.path("symbol").asText(""));
        return site;
    }

    private static Map<String, Object> with(Map<String, Object> site, String key, String value) {
        Map<String, Object> copy = new LinkedHashMap<>(site);
        copy.put(key, value);
        return copy;
    }

    private static JsonNode body(McpToolResult result) {
        try {
            if (result.structuredContent() != null) return JSON.valueToTree(result.structuredContent());
            return JSON.readTree(String.join("\n", result.content()));
        }
        catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return null;
        }
    }
}
