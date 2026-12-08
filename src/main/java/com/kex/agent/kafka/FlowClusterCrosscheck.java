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

        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode edge : flow.path("edges")) {
            String kind = edge.path("kind").asText();
            if (kind.equals("consumes")) rows.add(consumes(edge, inCluster, clusterRead, clusterComplete, lags));
            else if (kind.equals("produces")) rows.add(produces(edge, inCluster, clusterRead, clusterComplete));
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
        result.put("conclusive", Map.of(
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
