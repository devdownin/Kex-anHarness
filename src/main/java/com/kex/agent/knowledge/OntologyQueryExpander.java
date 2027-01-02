// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.knowledge;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Table légère d'expansion de requêtes polyglotte construite à l'indexation des documents
 * {@code argos_doc_type: "ONTOLOGY"} ({@code domain-ontology.md}).
 *
 * <p>Lorsqu'une requête RAG nomme une implémentation d'un seul langage (ex. {@code TrajetEntity} en
 * Java), l'expansion ajoute au plus {@link #MAX_EXPANSION_TERMS} alias sœurs validés ou inférés
 * ({@code ParcoursDto}, {@code parcours}) pour remonter les chunks .NET/Python sans dilution.
 */
final class OntologyQueryExpander {

    static final int MAX_EXPANSION_TERMS = 5;

    private static final Pattern HEADING = Pattern.compile("^#{2,3}\\s+(?:Concept\\s*:\\s*)?`?([\\p{L}0-9_.-]{2,80})`?.*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CODE_TOKEN = Pattern.compile("`([\\p{L}0-9_.-]{2,80})`");
    private static final Pattern QUERY_TOKEN = Pattern.compile("[\\p{L}0-9_.-]{2,80}");

    private static final Set<String> STOP_TOKENS = Set.of(
            "java", "python", "dotnet", "csharp", "c#", "typescript", "javascript", "kotlin",
            "inferred", "validated", "conflict", "proposed", "contested", "sl-concept-drift",
            "ontology", "domain-ontology.md", "topic", "table", "kafka", "http", "rest", "grpc");

    private record Entry(String owner, List<Set<String>> groups) { }

    private final Map<String, Entry> byDocId = new ConcurrentHashMap<>();

    /** Indexe les groupes d'alias polyglottes trouvés dans un document {@code ONTOLOGY}. */
    void index(String owner, String docId, String text) {
        if (owner == null || docId == null || text == null || text.isBlank()) {
            return;
        }
        List<Set<String>> groups = extractConceptGroups(text);
        if (!groups.isEmpty()) {
            byDocId.put(docId, new Entry(owner, groups));
        }
    }

    /** Retire de l'index les documents supprimés du magasin vectoriel. */
    void remove(Collection<String> docIds) {
        if (docIds == null) {
            return;
        }
        docIds.forEach(byDocId::remove);
    }

    /**
     * Enrichit {@code query} avec au plus {@link #MAX_EXPANSION_TERMS} alias issus des documents
     * {@code ONTOLOGY} du même locataire ({@code owner}). Sans correspondance, retourne {@code query}
     * inchangée.
     */
    String expand(String owner, String query) {
        if (owner == null || query == null || query.isBlank() || byDocId.isEmpty()) {
            return query;
        }
        Map<String, Set<String>> lookup = lookupFor(owner);
        if (lookup.isEmpty()) {
            return query;
        }
        Set<String> existingLower = new LinkedHashSet<>();
        List<String> queryTokens = new ArrayList<>();
        Matcher matcher = QUERY_TOKEN.matcher(query);
        while (matcher.find()) {
            String token = matcher.group();
            queryTokens.add(token);
            existingLower.add(token.toLowerCase(Locale.ROOT));
        }
        List<String> added = new ArrayList<>();
        for (String token : queryTokens) {
            Set<String> siblings = lookup.get(token.toLowerCase(Locale.ROOT));
            if (siblings == null) {
                continue;
            }
            for (String alias : siblings) {
                String lower = alias.toLowerCase(Locale.ROOT);
                if (!existingLower.contains(lower)) {
                    existingLower.add(lower);
                    added.add(alias);
                    if (added.size() >= MAX_EXPANSION_TERMS) {
                        return query + " " + String.join(" ", added);
                    }
                }
            }
        }
        return added.isEmpty() ? query : query + " " + String.join(" ", added);
    }

    private Map<String, Set<String>> lookupFor(String owner) {
        Map<String, Set<String>> map = new LinkedHashMap<>();
        for (Entry entry : byDocId.values()) {
            if (!owner.equals(entry.owner())) {
                continue;
            }
            for (Set<String> group : entry.groups()) {
                for (String term : group) {
                    map.computeIfAbsent(term.toLowerCase(Locale.ROOT), ignored -> new LinkedHashSet<>()).addAll(group);
                }
            }
        }
        return map;
    }

    /**
     * Extrait les groupes d'alias par section ({@code ##} / {@code ###}) ou par ligne de relation
     * ({@code A ↔ B}, {@code A <-> B}) dans un markdown {@code domain-ontology.md}.
     */
    static List<Set<String>> extractConceptGroups(String text) {
        List<Set<String>> groups = new ArrayList<>();
        Set<String> current = new LinkedHashSet<>();
        for (String rawLine : text.split("\\R")) {
            String line = rawLine.strip();
            if (line.isEmpty()) {
                continue;
            }
            Matcher heading = HEADING.matcher(line);
            if (heading.matches()) {
                flushGroup(groups, current);
                current = new LinkedHashSet<>();
                addCandidate(current, heading.group(1));
                continue;
            }
            if (line.contains("↔") || line.contains("<->")) {
                Set<String> relation = new LinkedHashSet<>();
                for (String part : line.split("↔|<->")) {
                    extractCodeOrWord(relation, part);
                }
                flushGroup(groups, relation);
                continue;
            }
            Matcher code = CODE_TOKEN.matcher(line);
            while (code.find()) {
                String token = code.group(1);
                if (!token.startsWith("topic:") && !token.startsWith("table:") && !token.startsWith("AMB-")) {
                    addCandidate(current, token);
                }
            }
        }
        flushGroup(groups, current);
        return groups;
    }

    private static void extractCodeOrWord(Set<String> target, String segment) {
        Matcher code = CODE_TOKEN.matcher(segment);
        boolean found = false;
        while (code.find()) {
            addCandidate(target, code.group(1));
            found = true;
        }
        if (!found) {
            Matcher word = QUERY_TOKEN.matcher(segment);
            while (word.find()) {
                addCandidate(target, word.group());
            }
        }
    }

    private static void addCandidate(Set<String> target, String raw) {
        if (raw == null) {
            return;
        }
        String candidate = raw.strip();
        if (candidate.length() < 2 || STOP_TOKENS.contains(candidate.toLowerCase(Locale.ROOT))) {
            return;
        }
        target.add(candidate);
    }

    private static void flushGroup(List<Set<String>> groups, Set<String> group) {
        if (group.size() >= 2) {
            groups.add(Set.copyOf(group));
        }
    }
}
