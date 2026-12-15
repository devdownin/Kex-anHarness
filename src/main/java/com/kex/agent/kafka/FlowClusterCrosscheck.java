// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Les flux du code, service par service, contre le cluster réel : le graphe {@code kafka_flow_graph} de
 * MyArchitec d'un côté, la liste des topics et les groupes de chaque topic que Kafka SQL Explorer relève
 * de l'autre. Le groupe de consommateurs est le seul lien entre une classe et ce que le cluster montre.
 *
 * <p>Trois constats, et ce que chacun s'interdit :
 * <ul>
 *   <li>un consommateur du code dont aucun groupe n'est vu sur son topic — « non vu » seulement si le
 *       relevé des groupes du topic est complet ; partiel, c'est « non retrouvé dans un relevé partiel » ;
 *       un groupe que le code ne nomme pas rend la comparaison impossible, pas négative ;</li>
 *   <li>un groupe qui lit un topic du code sans qu'aucun service ne le déclare — « non déclaré dans le
 *       code lu », jamais « orphelin » tant qu'un identifiant de groupe du code reste illisible ;</li>
 *   <li>un topic produit dans le code et vide dans le cluster — seulement sur un nombre d'enregistrements
 *       mesuré ; une taille non mesurée n'est jamais zéro.</li>
 * </ul>
 * Les groupes ne sont relevés que sur un nombre borné de topics ; les autres sont dits « non relevés ».
 *
 * <p>Chaque ligne porte le composant du service, tel que MyArchitec l'a lu dans {@code catalog-info.yaml}
 * ({@code services[].identity}) : c'est par ce {@code component_id} que le reste d'ARGOS rapproche un
 * service du manifeste et des déploiements. Une identité non déclarée reste {@code null} avec son statut
 * ({@code absent}, {@code ambiguous}, {@code invalid}) : le nom du répertoire n'en tient jamais lieu.
 */
public final class FlowClusterCrosscheck {

    static final String ACTIVE = "STABLE";

    private FlowClusterCrosscheck() {
    }

    public static Map<String, Object> compare(JsonNode flow, KafkaTopics cluster,
                                              Function<String, KafkaTopicLag> lagReader, int maxLagTopics) {
        Map<String, KafkaTopic> inCluster = new LinkedHashMap<>();
        cluster.topics().forEach(topic -> inCluster.put(topic.name(), topic));
        boolean clusterRead = cluster.unavailable() == null;
        boolean clusterComplete = clusterRead && !cluster.truncated()
                && (cluster.coverage() == null || cluster.coverage().complete());

        Set<String> declaredGroups = new TreeSet<>();
        flow.path("services").forEach(service -> service.path("consumer_groups")
                .forEach(group -> declaredGroups.add(group.path("group").asText())));
        int unnamedGroups = 0;
        for (JsonNode miss : flow.path("unresolved")) {
            if ("groupe".equals(miss.path("role").asText())) unnamedGroups++;
        }
        boolean codeComplete = flow.path("coverage").path("complete").asBoolean(false);

        // Les topics dont on relève les groupes : ceux que le code consomme d'abord, puis ceux qu'il produit.
        Set<String> wanted = new LinkedHashSet<>();
        for (String kind : List.of("consumes", "produces")) {
            flow.path("edges").forEach(edge -> {
                String topic = edge.path("topic").asText();
                if (kind.equals(edge.path("kind").asText()) && inCluster.containsKey(topic)) wanted.add(topic);
            });
        }
        Map<String, KafkaTopicLag> lags = new LinkedHashMap<>();
        List<String> notRead = new ArrayList<>();
        for (String topic : wanted) {
            if (lags.size() >= maxLagTopics) notRead.add(topic);
            else lags.put(topic, lagReader.apply(topic));
        }

        Map<String, JsonNode> identities = new LinkedHashMap<>();
        flow.path("services").forEach(service -> identities.put(service.path("name").asText(),
                service.path("identity")));

        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode edge : flow.path("edges")) {
            String kind = edge.path("kind").asText();
            Map<String, Object> row = null;
            if (kind.equals("consumes")) row = consumes(edge, inCluster, clusterRead, clusterComplete, lags);
            else if (kind.equals("produces")) row = produces(edge, inCluster, clusterRead, clusterComplete);
            if (row != null) {
                JsonNode identity = identities.get(edge.path("service").asText());
                row.put("componentId", componentId(identity));
                row.put("identity", identityStatus(identity));
                rows.add(row);
            }
        }

        List<Map<String, Object>> undeclared = new ArrayList<>();
        lags.forEach((topic, lag) -> {
            if (lag.unavailable() != null) return;
            for (KafkaGroupLag group : lag.groups()) {
                if (group.groupId() == null || declaredGroups.contains(group.groupId())) continue;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("topic", topic);
                row.put("group", group.groupId());
                row.put("state", group.state() == null ? "non rendu" : group.state());
                row.put("active", isActive(group));
                undeclared.add(row);
            }
        });

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("read", true);
        result.put("rows", rows);
        result.put("undeclaredGroups", undeclared);
        result.put("declaredGroups", List.copyOf(declaredGroups));
        result.put("lagTopicsRead", lags.size());
        result.put("lagTopicsNotRead", notRead);
        result.put("unnamedGroups", unnamedGroups);
        Map<String, Map<String, Object>> components = components(identities);
        List<Map<String, Object>> unidentified = unidentified(identities);
        result.put("components", List.copyOf(components.values()));
        result.put("unidentifiedServices", unidentified);
        result.put("conclusive", Map.of(
                // Un rapprochement par composant n'est complet que si chaque service a déclaré le sien.
                "identified", unidentified.isEmpty(),
                // Un groupe vu sur un topic n'est « non déclaré » que si le code a livré tous ses groupes.
                "undeclared", unnamedGroups == 0 && codeComplete,
                "groupsRead", notRead.isEmpty()));
        return result;
    }

    private static Map<String, Object> consumes(JsonNode edge, Map<String, KafkaTopic> inCluster, boolean clusterRead,
                                                boolean clusterComplete, Map<String, KafkaTopicLag> lags) {
        String topic = edge.path("topic").asText();
        List<String> groups = new ArrayList<>();
        edge.path("groups").forEach(group -> groups.add(group.asText()));
        Map<String, Object> row = row(edge, "consomme");
        row.put("groups", groups);
        if (!inCluster.containsKey(topic)) return missingTopic(row, clusterRead, clusterComplete);
        KafkaTopicLag lag = lags.get(topic);
        if (lag == null) return verdict(row, "GROUPS_NOT_READ", "groupes du topic non relevés (plafond atteint)");
        if (lag.unavailable() != null) {
            return verdict(row, "GROUPS_NOT_READ", "groupes du topic non relevés : " + lag.unavailable());
        }
        List<String> observed = lag.groups().stream().map(KafkaGroupLag::groupId).toList();
        row.put("observed", observed);
        if (groups.isEmpty()) {
            return verdict(row, "GROUP_UNKNOWN", "groupe non lu dans le code : comparaison impossible"
                    + (observed.isEmpty() ? "" : " (groupes vus : " + String.join(", ", observed) + ")"));
        }
        for (KafkaGroupLag group : lag.groups()) {
            if (!groups.contains(group.groupId())) continue;
            if (isActive(group)) return verdict(row, "GROUP_ACTIVE", "groupe " + group.groupId() + " actif");
            return verdict(row, "GROUP_IDLE", "groupe " + group.groupId() + " connu du cluster, sans membre actif ("
                    + (group.state() == null ? "état non rendu" : group.state()) + ")");
        }
        boolean complete = !lag.truncated() && (lag.coverage() == null || lag.coverage().complete())
                && lag.groupsExamined() >= lag.groupsInCluster();
        if (complete) {
            return verdict(row, "GROUP_NOT_SEEN", "aucun groupe déclaré ne lit ce topic dans le cluster");
        }
        return verdict(row, "GROUP_NOT_FOUND_PARTIAL", "groupe déclaré non retrouvé dans un relevé partiel ("
                + lag.groupsExamined() + " groupe(s) examiné(s) sur " + lag.groupsInCluster() + ")");
    }

    private static Map<String, Object> produces(JsonNode edge, Map<String, KafkaTopic> inCluster,
                                                boolean clusterRead, boolean clusterComplete) {
        Map<String, Object> row = row(edge, "produit");
        KafkaTopic topic = inCluster.get(edge.path("topic").asText());
        if (topic == null) return missingTopic(row, clusterRead, clusterComplete);
        MeasuredValue records = topic.records();
        if (!records.measured()) return verdict(row, "SIZE_UNMEASURED", "taille non mesurée : " + records.reason());
        if (records.value() instanceof Number count && count.longValue() == 0) {
            return verdict(row, "EMPTY", "produit dans le code, vide dans le cluster (rétention comprise)");
        }
        return verdict(row, "HAS_DATA", records.value() + " enregistrement(s) dans le cluster");
    }

    private static Map<String, Object> missingTopic(Map<String, Object> row, boolean clusterRead, boolean clusterComplete) {
        if (!clusterRead) return verdict(row, "CLUSTER_NOT_READ", "cluster non lu");
        return clusterComplete ? verdict(row, "TOPIC_NOT_SEEN", "topic non vu dans le cluster (relevé complet)")
                : verdict(row, "TOPIC_NOT_FOUND_PARTIAL", "topic non retrouvé dans un relevé partiel du cluster");
    }

    /** Le composant déclaré, {@code null} sinon : jamais le nom du service à sa place. */
    static String componentId(JsonNode identity) {
        if (identity == null || !"declared".equals(identity.path("status").asText())) return null;
        String id = identity.path("component_id").asText("");
        return id.isBlank() ? null : id;
    }

    /** {@code not_read} quand MyArchitec ne rend pas d'identité : une version antérieure au catalogue. */
    private static String identityStatus(JsonNode identity) {
        if (identity == null || identity.isMissingNode() || identity.isNull()) return "not_read";
        return identity.path("status").asText("not_read");
    }

    /** Les services regroupés par composant déclaré : deux modules d'un même composant n'en font qu'un. */
    private static Map<String, Map<String, Object>> components(Map<String, JsonNode> identities) {
        Map<String, Map<String, Object>> components = new java.util.TreeMap<>();
        identities.forEach((service, identity) -> {
            String id = componentId(identity);
            if (id == null) return;
            Map<String, Object> component = components.computeIfAbsent(id, key -> {
                Map<String, Object> created = new LinkedHashMap<>();
                created.put("componentId", key);
                created.put("system", text(identity, "system"));
                created.put("owner", text(identity, "owner"));
                List<String> previous = new ArrayList<>();
                identity.path("previous_ids").forEach(value -> previous.add(value.asText()));
                created.put("previousIds", previous);
                created.put("services", new ArrayList<String>());
                return created;
            });
            @SuppressWarnings("unchecked")
            List<String> services = (List<String>) component.get("services");
            services.add(service);
        });
        return components;
    }

    private static List<Map<String, Object>> unidentified(Map<String, JsonNode> identities) {
        List<Map<String, Object>> unidentified = new ArrayList<>();
        identities.forEach((service, identity) -> {
            if (componentId(identity) != null) return;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("service", service);
            row.put("identity", identityStatus(identity));
            String note = text(identity, "note");
            if (note != null) row.put("note", note);
            unidentified.add(row);
        });
        return unidentified;
    }

    private static String text(JsonNode node, String field) {
        if (node == null) return null;
        JsonNode value = node.path(field);
        return value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
    }

    private static boolean isActive(KafkaGroupLag group) {
        return group.state() != null && ACTIVE.equals(group.state().toUpperCase(Locale.ROOT));
    }

    private static Map<String, Object> row(JsonNode edge, String role) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("service", edge.path("service").asText());
        row.put("role", role);
        row.put("topic", edge.path("topic").asText());
        return row;
    }

    private static Map<String, Object> verdict(Map<String, Object> row, String code, String sentence) {
        row.put("verdict", code);
        row.put("finding", sentence);
        return row;
    }
}
