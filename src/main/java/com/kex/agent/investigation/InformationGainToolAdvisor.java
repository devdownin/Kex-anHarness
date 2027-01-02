// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Classement déterministe des outils de lecture non encore appelés par gain d'information attendu
 * par unité de coût relatif, conditionné par les blocages courants du {@link HypothesisEngine}
 * (besoin d'une 2e source probante indépendante, réfutation d'une hypothèse rivale, contrôles
 * {@code [bloquant]} en attente) et les familles de signaux déjà observées.
 *
 * <p>Ce conseil s'injecte uniquement dans le prompt du tour de collecte : il ne retire aucun outil
 * autorisé et ne réordonne jamais les définitions d'outils afin de préserver intact le préfixe de
 * cache du fournisseur LLM.
 */
public final class InformationGainToolAdvisor {

    static final int DEFAULT_MAX_RECOMMENDATIONS = 4;

    private static final double BASE_PROBATIVE = 1.0;
    private static final double BASE_DOCUMENTARY = 0.45;
    private static final double BONUS_SECOND_SOURCE = 0.80;
    private static final double BONUS_RIVAL_REFUTATION = 0.40;
    private static final double BONUS_BLOCKING_CHECK = 0.45;
    private static final double BONUS_CONTEXT_MATCH = 0.25;

    private static final Set<String> HEAVY_HINTS = Set.of(
            "log", "logs", "trace", "traces", "sql", "query", "search", "document", "runbook", "similar");
    private static final Set<String> MEDIUM_HINTS = Set.of(
            "topology", "deploy", "deployment", "change", "changes", "activity", "dlq");

    private InformationGainToolAdvisor() { }

    public record Recommendation(String canonicalTool, String family, double score, String reason) { }

    /**
     * Classe les outils de lecture autorisés non encore appelés par gain d'information attendu / coût.
     */
    public static List<Recommendation> recommend(Investigation investigation, Set<String> allowedTools,
                                                 ToolNaming naming, Set<String> documentaryTools,
                                                 int maxRecommendations) {
        if (investigation == null || allowedTools == null || allowedTools.isEmpty() || maxRecommendations < 1) {
            return List.of();
        }
        Set<String> docSet = documentaryTools == null ? Set.of() : documentaryTools;
        Set<String> calledTools = new LinkedHashSet<>();
        Set<String> observedProbativeFamilies = new LinkedHashSet<>();
        for (ToolObservation obs : investigation.observations()) {
            String canonical = naming.canonical(obs.tool());
            calledTools.add(canonical);
            if (obs.countable() && !isDocumentary(canonical, obs.tool(), docSet)
                    && !ToolNaming.UNCLASSIFIED.equals(obs.source())) {
                observedProbativeFamilies.add(obs.source());
            }
        }

        List<Hypothesis> active = investigation.hypotheses().stream()
                .filter(h -> h.status() != HypothesisStatus.REFUTED).toList();
        boolean anyRefuted = investigation.hypotheses().stream()
                .anyMatch(h -> h.status() == HypothesisStatus.REFUTED);
        boolean needsSecondSource = observedProbativeFamilies.size() < 2;
        boolean needsRefutation = !anyRefuted && active.size() >= 2;

        Set<String> blockingTokens = new LinkedHashSet<>();
        Set<String> contextTokens = new LinkedHashSet<>(tokenizeMap(investigation.alert()));
        for (Hypothesis h : active) {
            contextTokens.addAll(tokenize(h.statement()));
            for (String check : h.missingChecks()) {
                Set<String> tokens = tokenize(check);
                contextTokens.addAll(tokens);
                if (HypothesisEngine.blocking(check)) {
                    blockingTokens.addAll(tokens);
                }
            }
        }

        List<Recommendation> candidates = new ArrayList<>();
        for (String exposed : allowedTools) {
            String canonical = naming.canonical(exposed);
            if (canonical == null || calledTools.contains(canonical)) {
                continue;
            }
            String family = naming.family(exposed);
            boolean documentary = isDocumentary(canonical, exposed, docSet);
            boolean newProbativeFamily = !documentary && !ToolNaming.UNCLASSIFIED.equals(family)
                    && !observedProbativeFamilies.contains(family);

            double gain = documentary ? BASE_DOCUMENTARY : BASE_PROBATIVE;
            List<String> reasons = new ArrayList<>();
            if (needsSecondSource && newProbativeFamily) {
                gain += BONUS_SECOND_SOURCE;
                reasons.add("nouvelle famille probante (" + family + ")");
            }
            if (needsRefutation && newProbativeFamily) {
                gain += BONUS_RIVAL_REFUTATION;
                reasons.add("peut départager/réfuter une rivale");
            }
            Set<String> toolTokens = tokenize(canonical + " " + family);
            if (overlaps(toolTokens, blockingTokens)) {
                gain += BONUS_BLOCKING_CHECK;
                reasons.add("cible un contrôle [bloquant]");
            }
            else if (overlaps(toolTokens, contextTokens)) {
                gain += BONUS_CONTEXT_MATCH;
                reasons.add("en lien avec les hypothèses actives");
            }
            if (reasons.isEmpty()) {
                reasons.add(documentary ? "contexte documentaire (non probant)" : "famille " + family);
            }

            double cost = estimatedCost(canonical, documentary);
            double score = Math.round((gain / cost) * 1000.0) / 1000.0;
            candidates.add(new Recommendation(canonical, family, score, String.join(", ", reasons)));
        }

        return candidates.stream()
                .sorted(Comparator.comparingDouble(Recommendation::score).reversed()
                        .thenComparing(Recommendation::canonicalTool))
                .limit(maxRecommendations)
                .toList();
    }

    /**
     * Formate un conseil concis pour {@link InvestigationRunner#collectionPrompt} sans jamais
     * restreindre la liste d'outils autorisés ni modifier l'ordre des définitions d'outils.
     */
    public static String promptHint(Investigation investigation, Set<String> allowedTools,
                                    ToolNaming naming, Set<String> documentaryTools) {
        List<Recommendation> ranked = recommend(investigation, allowedTools, naming, documentaryTools,
                DEFAULT_MAX_RECOMMENDATIONS);
        if (ranked.isEmpty()) {
            return "";
        }
        Set<String> docSet = documentaryTools == null ? Set.of() : documentaryTools;
        Set<String> observed = investigation.observations().stream()
                .filter(o -> o.countable() && !isDocumentary(naming.canonical(o.tool()), o.tool(), docSet)
                        && !ToolNaming.UNCLASSIFIED.equals(o.source()))
                .map(ToolObservation::source)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        StringBuilder sb = new StringBuilder("\n\nPriorités de collecte (gain d'information / coût) :");
        if (observed.size() < 2) {
            sb.append("\n- Familles probantes déjà observées : ")
                    .append(observed.isEmpty() ? "aucune" : String.join(", ", observed))
                    .append(" (2 familles distinctes requises pour confirmer une hypothèse).");
        }
        for (Recommendation rec : ranked) {
            sb.append("\n- `").append(rec.canonicalTool()).append("` [").append(rec.family()).append("] : ")
                    .append(rec.reason()).append('.');
        }
        return sb.toString();
    }

    private static boolean isDocumentary(String canonical, String exposed, Set<String> documentaryTools) {
        return documentaryTools.contains(canonical) || documentaryTools.contains(exposed);
    }

    private static double estimatedCost(String canonical, boolean documentary) {
        if (documentary) {
            return 1.5;
        }
        Set<String> tokens = tokenize(canonical);
        if (overlaps(tokens, HEAVY_HINTS)) {
            return 1.5;
        }
        if (overlaps(tokens, MEDIUM_HINTS)) {
            return 1.2;
        }
        return 1.0;
    }

    private static boolean overlaps(Set<String> left, Set<String> right) {
        for (String token : left) {
            if (right.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> tokenizeMap(Map<String, Object> map) {
        if (map == null || map.isEmpty()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        map.forEach((k, v) -> {
            out.addAll(tokenize(k));
            if (v instanceof String s) {
                out.addAll(tokenize(s));
            }
            else if (v instanceof Map<?, ?> nested) {
                nested.forEach((nk, nv) -> {
                    out.addAll(tokenize(String.valueOf(nk)));
                    if (nv instanceof String ns) {
                        out.addAll(tokenize(ns));
                    }
                });
            }
        });
        return out;
    }

    private static Set<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return Set.of();
        }
        String normalized = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
        return Arrays.stream(normalized.split("[^\\p{L}\\p{N}]+"))
                .filter(w -> w.length() >= 2)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
