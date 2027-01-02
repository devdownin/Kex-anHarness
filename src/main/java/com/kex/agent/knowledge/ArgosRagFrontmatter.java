// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.knowledge;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extrait les métadonnées YAML du frontmatter {@code argos-rag-doc/v1} produit par
 * {@code export_rag_corpus} (Argos Architect), sans dépendance externe.
 *
 * <p>Seules les clés préfixées {@code argos_} sont retenues : {@code owner}, {@code readRole} et
 * {@code ingestedBy} restent toujours maîtrisés par {@link KnowledgeService}.
 */
public final class ArgosRagFrontmatter {

    public static final String DOC_TYPE_KEY = "argos_doc_type";
    public static final String ONTOLOGY = "ONTOLOGY";
    public static final String ARCH_DIFF = "ARCH_DIFF";
    public static final String SYSTEM_LANDSCAPE = "SYSTEM_LANDSCAPE";
    public static final String APPLICATION_DOSSIER = "APPLICATION_DOSSIER";

    /** Les 4 types documentaires transverses ajoutés par ONTO-1..4 et ARCH-DIFF. */
    public static final Set<String> TRANSVERSE_DOC_TYPES = Set.of(
            ONTOLOGY, ARCH_DIFF, SYSTEM_LANDSCAPE, APPLICATION_DOSSIER);

    private static final Pattern LINE = Pattern.compile("^\\s*(argos_[a-z0-9_]+)\\s*:\\s*(.+?)\\s*$");

    private ArgosRagFrontmatter() { }

    public record Parsed(Map<String, String> metadata, String body) { }

    /**
     * Analyse un éventuel bloc frontmatter {@code --- ... ---} en tête du document. Si aucun
     * frontmatter Argos valide n'est présent, retourne une table vide et le texte intact.
     */
    public static Parsed parse(String text) {
        if (text == null || (!text.startsWith("---\n") && !text.startsWith("---\r\n"))) {
            return new Parsed(Map.of(), text == null ? "" : text);
        }
        int firstNewline = text.indexOf('\n');
        int pos = firstNewline + 1;
        Map<String, String> extracted = new LinkedHashMap<>();
        while (pos < text.length()) {
            int end = text.indexOf('\n', pos);
            String rawLine = end < 0 ? text.substring(pos) : text.substring(pos, end);
            String line = rawLine.endsWith("\r") ? rawLine.substring(0, rawLine.length() - 1) : rawLine;
            if ("---".equals(line.strip())) {
                if (extracted.isEmpty()) {
                    return new Parsed(Map.of(), text);
                }
                String body = end < 0 ? "" : text.substring(end + 1).stripLeading();
                return new Parsed(Map.copyOf(extracted), body.isEmpty() ? text : body);
            }
            Matcher matcher = LINE.matcher(line);
            if (matcher.matches()) {
                String key = matcher.group(1).toLowerCase(Locale.ROOT);
                String value = unquote(matcher.group(2));
                if (!value.isEmpty()) {
                    extracted.put(key, DOC_TYPE_KEY.equals(key) ? value.toUpperCase(Locale.ROOT) : value);
                }
            }
            if (end < 0) {
                break;
            }
            pos = end + 1;
        }
        return new Parsed(Map.of(), text);
    }

    private static String unquote(String raw) {
        String s = raw.strip();
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\""))
                || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length() - 1).strip();
        }
        return s;
    }
}
