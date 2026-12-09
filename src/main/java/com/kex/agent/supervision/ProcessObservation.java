// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * Où observer un processus, en champs typés plutôt qu'en phrase libre. Le {@code hint} d'origine
 * reste lu : c'est une note pour le modèle, mais un composant qui doit savoir quels topics ou quels
 * groupes relever (la réconciliation, la conformité) ne peut pas reposer sur une phrase.
 *
 * @param topics         topics à relever, dans l'ordre du flux s'il est connu
 * @param consumerGroups groupes de consommateurs du processus
 * @param businessKey    chemin de la clé métier dans la valeur (ex. {@code $.orderId}), {@code null} si
 *                       aucune n'est déclarée : l'agent compte alors des clés Kafka, il ne devine pas
 * @param dlqTopic       file de rejets du processus, {@code null} s'il n'en a pas
 * @param dlqSourceTopic topic dont la file de rejets reçoit les échecs ; sans lui, la part DLQ/source
 *                       n'est pas mesurable sans deviner l'appariement
 * @param componentId    identité du composant au sens du catalogue ({@code catalog-info.yaml}),
 *                       toujours déclarée, jamais déduite d'un nom
 */
public record ProcessObservation(List<String> topics, List<String> consumerGroups, String businessKey,
                                 String dlqTopic, String dlqSourceTopic, String componentId) {

    private static final Pattern TOPICS = Pattern.compile("\\btopics?\\s*\\[([^\\]]*)\\]", Pattern.CASE_INSENSITIVE);
    private static final Pattern GROUPS_LIST = Pattern.compile("\\bconsumer\\s+groups?\\s*\\[([^\\]]*)\\]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern GROUP = Pattern.compile("\\bconsumer\\s+groups?\\s+([^\\s,;\\[\\]]+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BUSINESS_KEY = Pattern.compile("\\bbusiness\\s+key\\s+([^\\s,;]+)",
            Pattern.CASE_INSENSITIVE);

    public ProcessObservation {
        topics = distinct(topics);
        consumerGroups = distinct(consumerGroups);
        businessKey = blankToNull(businessKey);
        dlqTopic = blankToNull(dlqTopic);
        dlqSourceTopic = blankToNull(dlqSourceTopic);
        componentId = blankToNull(componentId);
        if (dlqSourceTopic != null && dlqTopic == null) {
            throw new IllegalArgumentException("dlqSourceTopic sans dlqTopic : la source d'une file de rejets "
                    + "absente ne désigne rien");
        }
    }

    /** Rien de déclaré : équivalent à une absence, pour qu'un objet vide ne passe pas pour une déclaration. */
    @JsonIgnore
    public boolean isEmpty() {
        return topics.isEmpty() && consumerGroups.isEmpty() && businessKey == null && dlqTopic == null
                && componentId == null;
    }

    /**
     * Lecture d'un {@code hint} écrit selon la forme documentée dans {@code application.yml}
     * ({@code topics [a, b], consumer group g, business key $.id}). Ce qui ne suit pas cette forme
     * n'est pas interprété : la phrase reste transmise telle quelle au modèle, et un champ deviné
     * serait pire qu'un champ absent. La file de rejets et l'identité du composant ne sont jamais
     * tirées d'un hint — la première n'a pas de forme documentée, la seconde ne se déduit pas.
     *
     * @return {@code null} si le hint ne contient aucun des trois motifs
     */
    public static ProcessObservation fromHint(String hint) {
        if (hint == null || hint.isBlank()) {
            return null;
        }
        List<String> topics = new ArrayList<>();
        Matcher topicMatcher = TOPICS.matcher(hint);
        while (topicMatcher.find()) {
            topics.addAll(split(topicMatcher.group(1)));
        }
        List<String> groups = new ArrayList<>();
        Matcher groupList = GROUPS_LIST.matcher(hint);
        while (groupList.find()) {
            groups.addAll(split(groupList.group(1)));
        }
        Matcher group = GROUP.matcher(hint);
        while (group.find()) {
            groups.add(group.group(1));
        }
        Matcher key = BUSINESS_KEY.matcher(hint);
        String businessKey = key.find() ? key.group(1) : null;
        ProcessObservation parsed = new ProcessObservation(topics, groups, businessKey, null, null, null);
        return parsed.isEmpty() ? null : parsed;
    }

    /** Résumé pour le prompt de cycle, dans le vocabulaire des outils plutôt qu'en prose. */
    String summary() {
        List<String> parts = new ArrayList<>();
        if (!topics.isEmpty()) {
            parts.add("topics " + topics);
        }
        if (!consumerGroups.isEmpty()) {
            parts.add("consumer groups " + consumerGroups);
        }
        if (businessKey != null) {
            parts.add("business key " + businessKey);
        }
        if (dlqTopic != null) {
            parts.add("DLQ " + dlqTopic + (dlqSourceTopic == null ? "" : " (source " + dlqSourceTopic + ")"));
        }
        if (componentId != null) {
            parts.add("composant " + componentId);
        }
        return String.join(", ", parts);
    }

    private static List<String> split(String list) {
        List<String> values = new ArrayList<>();
        for (String value : list.split(",")) {
            values.add(value.trim());
        }
        return values;
    }

    private static List<String> distinct(List<String> values) {
        if (values == null) {
            return List.of();
        }
        LinkedHashSet<String> kept = new LinkedHashSet<>();
        for (String value : values) {
            String trimmed = blankToNull(value);
            if (trimmed != null) {
                kept.add(trimmed);
            }
        }
        return List.copyOf(kept);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
