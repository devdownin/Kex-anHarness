// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extraction déterministe (sans appel LLM) de triplets opérationnels {@code (sujet, prédicat, valeur)}
 * inspirée du modèle bi-temporel de Locira ({@code belief.rs}).
 *
 * <p>Permet de détecter à l'écriture dans {@link MemoryService} une contradiction potentielle avec un
 * souvenir actif du même locataire lorsque le modèle oublie de fournir {@code replaces}, sans jamais
 * écraser silencieusement un fait ni déléguer la cohérence à un appel modèle.
 *
 * <p>Tous les quantificateurs regex sont bornés pour rester strictement linéaires (anti-ReDoS).
 */
public final class OperationalBeliefExtractor {

    public record Triple(String subject, String predicate, String value, String normalizedKey) {}

    public record Conflict(String existingId, String normalizedKey, String previousValue, String newValue) {}

    private static final int MAX_TRIPLES = 8;

    private static final Pattern KEY_VALUE = Pattern.compile(
            "^([\\p{L}\\p{N}_.\\- /]{2,48})\\s*[:=]\\s*([^\\r\\n;]{1,120})$");

    private static final Pattern SWITCH = Pattern.compile(
            "(?iu)\\b(?:passer|basculer|migrer|changer|modifier|mettre|set|switch|update|change|migrate)"
                    + "\\s+([\\p{L}\\p{N}_.\\-]{2,40}(?:\\s+[\\p{L}\\p{N}_.\\-]{1,25}){0,3})"
                    + "\\s+(?:vers|sur|à|a|en|to)\\s+([^.;,\\r\\n]{1,90})");

    private static final Pattern PREDICATE = Pattern.compile(
            "(?iu)\\b([\\p{L}\\p{N}_.\\-]{2,40}(?:\\s+[\\p{L}\\p{N}_.\\-]{1,25}){0,3})"
                    + "\\s+(utilise|utilisent|uses|use|tourne\\s+sur|runs\\s+on|pointe\\s+vers|targets"
                    + "|stocke|stores|vaut|equals|est\\s+r[eé]gl[eé]e?\\s+sur|is\\s+set\\s+to"
                    + "|doit\\s+[eê]tre|must\\s+be|s['’]appelle|a\\s+pour\\s+r[eé]tention"
                    + "|a\\s+une\\s+r[eé]tention\\s+de|est)\\s+([^.;,\\r\\n]{1,90})");

    private static final Pattern RELATIVE_DAYS = Pattern.compile("^-(\\d{1,4})d$");
    private static final Pattern RELATIVE_HOURS = Pattern.compile("^-(\\d{1,5})h$");

    private static final Set<String> PROSE_STOPLIST = Set.of(
            "note", "notes", "resume", "summary", "tldr", "exemple", "example", "warning",
            "attention", "alerte", "todo", "fix", "bug", "issue", "contexte", "context",
            "resultat", "result", "verdict", "conclusion", "source", "sources", "reference",
            "url", "http", "https", "demande", "reponse", "pourquoi", "comment", "input", "output");

    private static final Set<String> PROSE_PREFIXES = Set.of(
            "step", "etape", "phase", "cycle", "part", "module", "item", "turn", "tour", "line");

    private OperationalBeliefExtractor() {}

    /** Extrait jusqu'à 8 triplets canoniques d'un fait opérationnel. */
    public static List<Triple> extract(String content) {
        if (content == null || content.isBlank()) return List.of();
        List<Triple> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();

        for (String line : content.split("\\R")) {
            String trimmed = line.strip();
            if (trimmed.isEmpty()) continue;

            Matcher kv = KEY_VALUE.matcher(trimmed);
            if (kv.matches() && !isProseHeading(kv.group(1))) {
                addTriple(out, seen, kv.group(1), "value", kv.group(2));
            }

            Matcher sw = SWITCH.matcher(trimmed);
            while (sw.find()) {
                addTriple(out, seen, sw.group(1), "value", sw.group(2));
            }

            Matcher pr = PREDICATE.matcher(trimmed);
            while (pr.find()) {
                addTriple(out, seen, pr.group(1), canonicalPredicate(pr.group(2)), pr.group(3));
            }
            if (out.size() >= MAX_TRIPLES) break;
        }
        return out.size() > MAX_TRIPLES ? List.copyOf(out.subList(0, MAX_TRIPLES)) : List.copyOf(out);
    }

    /** Retourne les conflits entre un nouveau contenu et des souvenirs actifs déjà présents. */
    public static List<Conflict> detectConflicts(String newContent, List<MemoryEntry> activeEntries) {
        List<Triple> incoming = extract(newContent);
        if (incoming.isEmpty() || activeEntries == null || activeEntries.isEmpty()) return List.of();
        List<Conflict> conflicts = new ArrayList<>();
        Set<String> seenKeys = new LinkedHashSet<>();
        for (MemoryEntry existing : activeEntries) {
            List<Triple> prior = extract(existing.content());
            for (Triple next : incoming) {
                for (Triple old : prior) {
                    if (next.normalizedKey().equals(old.normalizedKey())
                            && valuesConflict(old.value(), next.value())
                            && seenKeys.add(existing.id() + "|" + next.normalizedKey())) {
                        conflicts.add(new Conflict(existing.id(), next.normalizedKey(), old.value(), next.value()));
                    }
                }
            }
        }
        return List.copyOf(conflicts);
    }

    /** Détecte les conflits actifs deux à deux parmi une liste de {@link MemoryView} d'un même locataire. */
    public static List<Conflict> detectViewConflicts(List<MemoryView> activeViews) {
        if (activeViews == null || activeViews.size() < 2) return List.of();
        List<List<Triple>> extracted = activeViews.stream().map(v -> extract(v.content())).toList();
        List<Conflict> conflicts = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < activeViews.size(); i++) {
            for (int j = i + 1; j < activeViews.size(); j++) {
                MemoryView newer = activeViews.get(i);
                MemoryView older = activeViews.get(j);
                for (Triple tNew : extracted.get(i)) {
                    for (Triple tOld : extracted.get(j)) {
                        if (tNew.normalizedKey().equals(tOld.normalizedKey())
                                && valuesConflict(tOld.value(), tNew.value())
                                && seen.add(older.id() + "|" + newer.id() + "|" + tNew.normalizedKey())) {
                            conflicts.add(new Conflict(older.id(), tNew.normalizedKey(), tOld.value(), tNew.value()));
                        }
                    }
                }
            }
        }
        return List.copyOf(conflicts);
    }

    /** Deux valeurs pour un même {@code (sujet, prédicat)} divergent réellement après normalisation. */
    public static boolean valuesConflict(String oldValue, String newValue) {
        String a = normToken(oldValue);
        String b = normToken(newValue);
        return !a.isEmpty() && !b.isEmpty() && !a.equals(b);
    }

    /**
     * Interprète une borne temporelle {@code asOf} : instant ISO-8601 ({@code 2026-09-15T10:00:00Z}),
     * date ({@code 2026-09-15}, fin de journée UTC), ou décalage relatif ({@code -7d}, {@code -24h}).
     */
    public static Instant parseAsOf(String raw, Clock clock) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Date asOf vide");
        }
        String trimmed = raw.strip();
        Matcher days = RELATIVE_DAYS.matcher(trimmed);
        if (days.matches()) {
            return clock.instant().minus(Duration.ofDays(Long.parseLong(days.group(1))));
        }
        Matcher hours = RELATIVE_HOURS.matcher(trimmed);
        if (hours.matches()) {
            return clock.instant().minus(Duration.ofHours(Long.parseLong(hours.group(1))));
        }
        try {
            return Instant.parse(trimmed);
        }
        catch (DateTimeParseException ignored) {
            // Poursuit sur le format date calendrier YYYY-MM-DD.
        }
        try {
            return LocalDate.parse(trimmed).atTime(23, 59, 59).toInstant(ZoneOffset.UTC);
        }
        catch (DateTimeParseException ex) {
            throw new IllegalArgumentException(
                    "Format asOf invalide (attendu : ISO-8601, YYYY-MM-DD, -Nd ou -Nh) : " + trimmed);
        }
    }

    private static void addTriple(List<Triple> out, Set<String> seen, String rawSubject,
                                  String predicate, String rawValue) {
        if (out.size() >= MAX_TRIPLES) return;
        String subject = cleanClause(rawSubject);
        String value = cleanClause(rawValue);
        String normSubj = normToken(subject);
        if (normSubj.length() < 2 || value.isEmpty() || "http".equals(normSubj) || "https".equals(normSubj)) {
            return;
        }
        String key = normSubj + "::" + predicate;
        if (seen.add(key)) {
            out.add(new Triple(subject, predicate, value, key));
        }
    }

    private static String canonicalPredicate(String raw) {
        String low = normToken(raw);
        return switch (low) {
            case "utilise", "utilisent", "use", "uses", "tourne_sur", "runs_on" -> "uses";
            case "stocke", "stores" -> "stores";
            case "pointe_vers", "targets" -> "targets";
            case "a_pour_retention", "a_une_retention_de" -> "retention";
            default -> "value";
        };
    }

    private static boolean isProseHeading(String rawKey) {
        String norm = normToken(rawKey);
        if (PROSE_STOPLIST.contains(norm)) return true;
        int sep = norm.indexOf('_');
        String first = sep < 0 ? norm : norm.substring(0, sep);
        return PROSE_PREFIXES.contains(first);
    }

    private static String cleanClause(String raw) {
        String s = raw == null ? "" : raw.strip();
        int start = 0;
        int end = s.length();
        while (start < end && isPunctuation(s.charAt(start))) start++;
        while (end > start && isPunctuation(s.charAt(end - 1))) end--;
        return s.substring(start, end).strip();
    }

    private static boolean isPunctuation(char c) {
        return c == '.' || c == ',' || c == ';' || c == '`' || c == '"' || c == '\'' || c == '«' || c == '»';
    }

    static String normToken(String raw) {
        if (raw == null) return "";
        String decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        String lower = decomposed.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(lower.length());
        boolean lastSep = true;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                out.append(c);
                lastSep = false;
            }
            else if (!lastSep) {
                out.append('_');
                lastSep = true;
            }
        }
        if (!out.isEmpty() && out.charAt(out.length() - 1) == '_') {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }
}
