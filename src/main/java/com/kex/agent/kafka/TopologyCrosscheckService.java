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
 *   <li>inventer un nom — seuls les noms que MyArchitec a lus en clair sont retenus : les littéraux de
 *       {@code topics = …}, le {@code topic} d'un envoi ({@code kafka_producer}), d'une lecture
 *       ({@code kafka_consumer}) ou d'une propriété de
 *       configuration ({@code kafka_topic_config}). Une expression qu'il n'a pas pu relier à une valeur
 *       unique reste une référence non résolue ;</li>
 *   <li>compter le défaut d'une classe de configuration qu'un fichier redéfinit — la valeur du fichier
 *       est celle que l'application emploie.</li>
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
            result.put("error", "Argos Architect n'a pas pu lire le dépôt : " + ex.getMessage());
            return result;
        }
        if (surfaces == null || surfaces.has("error") || !surfaces.path("surfaces").isObject()) {
            result.put("error", "Argos Architect n'a pas rendu les surfaces du code"
                    + (surfaces != null && surfaces.has("error") ? " : " + surfaces.get("error").path("message").asText("") : ""));
            return result;
        }
        // Les files de rebut comprises : le code en nomme, et Explorer les écarte par défaut.
        KafkaTopics cluster = kafka.topics(true);
        Map<String, Object> compared = compare(surfaces, cluster);
        compared.put("flows", flows(arguments, cluster));
        return compared;
    }

    /** L'outil de MyArchitec qui verse le croisement à un audit (constats candidats, fiche de revue). */
    static final String IMPORT_TOOL = "import_kafka_crosscheck";

    /**
     * Verse le croisement à l'audit de {@code outputDir} : MyArchitec en fait des constats candidats
     * ({@code human_review: pending}) et exporte la fiche de revue. Le croisement passe tel que ce service
     * l'a calculé — le modèle ne fournit que le dossier, il ne recopie pas le résultat, ce qui l'aurait laissé
     * en retrancher ou en inventer. Un échec est dit, jamais levé : le croisement reste rendu.
     */
    public Map<String, Object> importIntoAudit(Map<String, Object> crosscheck, String sourcePath, String outputDir) {
        if (crosscheck.containsKey("error")) {
            return Map.of("imported", false, "reason", "croisement non abouti : rien à verser à l'audit");
        }
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("crosscheck", crosscheck);
        arguments.put("output_dir", outputDir);
        if (StringUtils.hasText(sourcePath)) arguments.put("source_path", sourcePath);
        arguments.put("export_sheet", true);
        JsonNode report;
        try {
            report = body(tools.call(properties.connection(), IMPORT_TOOL, arguments));
        }
        catch (RuntimeException ex) {
            return Map.of("imported", false, "reason", "Argos Architect n'a pas importé le croisement : " + ex.getMessage());
        }
        if (report == null || report.has("error") || !report.path("findings").isArray()) {
            return Map.of("imported", false, "reason", "Argos Architect n'a pas importé le croisement"
                    + (report != null && report.has("error") ? " : " + report.get("error").path("message").asText("") : ""));
        }
        Map<String, Object> imported = new LinkedHashMap<>();
        imported.put("imported", true);
        imported.put("findings", JSON.convertValue(report.get("findings"), List.class));
        imported.put("skipped", report.path("skipped").size());
        imported.put("reviewSheet", report.at("/review_sheet/review_sheet_path").asText(null));
        imported.put("note", "Constats candidats, à confirmer par un humain dans la fiche de revue.");
        return imported;
    }

    /** Le croisement par service ; son échec est dit à côté du croisement par topic, qu'il ne retire pas. */
    private Map<String, Object> flows(Map<String, Object> arguments, KafkaTopics cluster) {
        if (!StringUtils.hasText(properties.flowTool())) {
            return Map.of("read", false, "reason", "croisement par service désactivé (flow-tool vide)");
        }
        JsonNode flow;
        try {
            flow = body(tools.call(properties.connection(), properties.flowTool(), arguments));
        }
        catch (RuntimeException ex) {
            return Map.of("read", false, "reason", "Argos Architect n'a pas rendu les flux par service : " + ex.getMessage());
        }
        if (flow == null || flow.has("error") || !flow.path("edges").isArray()) {
            return Map.of("read", false, "reason", "Argos Architect n'a pas rendu les flux par service"
                    + (flow != null && flow.has("error") ? " : " + flow.get("error").path("message").asText("") : ""));
        }
        return FlowClusterCrosscheck.compare(flow, cluster, kafka::lag, Math.max(0, properties.maxLagTopics()));
    }

    /** Le croisement lui-même, sans appel : ce que les tests exercent. */
    public static Map<String, Object> compare(JsonNode surfaces, KafkaTopics cluster) {
        Map<String, List<Map<String, Object>>> declared = new LinkedHashMap<>();
        List<Map<String, Object>> unresolved = new ArrayList<>();
        JsonNode events = surfaces.path("surfaces").path("messaging_and_events");
        Set<String> fileProperties = new TreeSet<>();
        Set<String> filesWithCalls = new TreeSet<>();
        for (JsonNode item : events) {
            JsonNode details = item.path("details");
            String itemKind = item.path("kind").asText("");
            if (itemKind.equals("kafka_producer") || itemKind.equals("kafka_consumer")) {
                filesWithCalls.add(item.path("path").asText(""));
            }
            if (item.path("kind").asText("").equals("kafka_topic_config")
                    && !details.path("source").asText("").equals("java_default")) {
                fileProperties.add(relaxed(details.path("property").asText("")));
            }
        }
        for (JsonNode item : events) {
            String kind = item.path("kind").asText("");
            JsonNode details = item.path("details");
            if (kind.equals("kafka_listener")) {
                listener(details.path("annotation").asText(""), site(item, "écouteur"), declared, unresolved);
            }
            else if (kind.equals("kafka_producer")) {
                named(details, site(item, "producteur"), declared, unresolved,
                        "envoi vers « " + details.path("topic_expression").asText("") + " », non résolu");
            }
            else if (kind.equals("kafka_consumer")) {
                if (details.hasNonNull("topic_pattern")) {
                    unresolved.add(with(site(item, "consommateur"), "reason",
                            "motif de topics « " + details.get("topic_pattern").asText() + " », non résolu"));
                    continue;
                }
                named(details, site(item, "consommateur"), declared, unresolved,
                        "lecture de « " + details.path("topic_expression").asText("") + " », non résolue");
            }
            else if (kind.equals("kafka_topic_config")) {
                String property = details.path("property").asText("");
                if (details.path("source").asText("").equals("java_default") && fileProperties.contains(relaxed(property))) {
                    continue;
                }
                Map<String, Object> site = site(item, "configuration");
                site.put("property", property);
                if (details.path("default_only").asBoolean(false)) {
                    site.put("note", "défaut de " + details.path("placeholder").asText("") + ", l'environnement peut le remplacer");
                }
                named(details, site, declared, unresolved,
                        "propriété " + property + " = « " + details.path("topic_expression").asText("") + " », non résolue");
            }
            else if (kind.equals("kafka_consumer_group") || kind.equals("kafka_group_config")) {
                // Un groupe de consommateurs ne nomme aucun topic : le croisement par service s'en sert.
                continue;
            }
            else if (kind.startsWith("kafka")) {
                // Un client dont les envois et lectures du même fichier sont relevés n'ajoute rien : chacun
                // d'eux porte déjà son nom ou dit pourquoi il n'en a pas.
                if (kind.equals("kafka_client") && filesWithCalls.contains(item.path("path").asText(""))) continue;
                unresolved.add(with(site(item, "client"), "reason", "client Kafka sans nom de topic lisible"));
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
            unresolved.add(with(site, "reason", "annotation coupée par Argos Architect : la liste des topics peut manquer"));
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

    /** Un nom lu en clair par MyArchitec est déclaré ; sinon la référence est citée, candidats compris. */
    private static void named(JsonNode details, Map<String, Object> site,
                              Map<String, List<Map<String, Object>>> declared, List<Map<String, Object>> unresolved,
                              String reason) {
        String topic = details.path("topic").asText("").strip();
        if (!topic.isEmpty()) {
            if (details.hasNonNull("resolved_via")) site.put("resolvedVia", details.get("resolved_via").asText());
            declared.computeIfAbsent(topic, key -> new ArrayList<>()).add(site);
            return;
        }
        List<String> candidates = new ArrayList<>();
        details.path("candidates").forEach(candidate -> candidates.add(candidate.asText()));
        unresolved.add(with(site, "reason", candidates.isEmpty() ? reason
                : reason + " (plusieurs valeurs possibles : " + String.join(", ", candidates) + ")"));
    }

    /** La forme relâchée de Spring : {@code audit-history-topic} = {@code auditHistoryTopic}. */
    private static String relaxed(String property) {
        return property.replace("-", "").replace("_", "").toLowerCase(java.util.Locale.ROOT);
    }

    private static Map<String, Object> site(JsonNode item, String role) {
        Map<String, Object> site = new LinkedHashMap<>();
        site.put("path", item.path("path").asText(""));
        site.put("line", item.path("start_line").asInt(0));
        site.put("symbol", item.path("symbol").asText(""));
        site.put("role", role);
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
