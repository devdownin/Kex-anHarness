// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Contrats de sortie déterministes et vérifiables par machine pour compléter un rejeu contrastif
 * {@link SkillProbe} (inspirés de Locira {@code evaluate_verification_check}).
 *
 * <p>Aucune note inventée par un LLM (conformément à {@code docs/PIEGES.md}) : seules des clauses
 * objectivement vérifiables ({@code contains:}, {@code not_contains:}, {@code regex:},
 * {@code json_keys:}) sont évaluées automatiquement ; le reste reste annoté {@code manual:} pour
 * le réviseur humain.
 */
public final class ProbeContract {

    private static final ObjectMapper JSON = new ObjectMapper();

    public record Result(boolean passed, String detail) {}

    public record RunSummary(
            String contract,
            int referencesPassed,
            int candidatesPassed,
            int referenceTotal,
            int candidateTotal,
            boolean stableImprovement,
            boolean stableRegression) {}

    private ProbeContract() {}

    /**
     * Normalise un contrat saisi : préserve les préfixes DSL reconnus, convertit un marqueur court
     * ({@code <= 4} mots et {@code <= 48} caractères) en {@code contains:<marqueur>}, et annote une
     * phrase de prose en {@code manual:<texte>} pour ne pas échouer comme sous-chaîne littérale.
     */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) return null;
        List<String> normalized = new ArrayList<>();
        for (String part : raw.split(";")) {
            String clause = part.strip();
            if (clause.isEmpty()) continue;
            if (clause.startsWith("contains:") || clause.startsWith("not_contains:")
                    || clause.startsWith("regex:") || clause.startsWith("json_keys:")
                    || clause.startsWith("manual:")) {
                normalized.add(clause);
            }
            else if (clause.split("\\s+").length <= 4 && clause.length() <= 48) {
                normalized.add("contains:" + clause);
            }
            else {
                normalized.add("manual:" + clause);
            }
        }
        return normalized.isEmpty() ? null : String.join("; ", normalized);
    }

    /** Évalue un contrat séparé par « ; » sur une sortie textuelle. */
    public static Result evaluate(String contract, String output) {
        if (contract == null || contract.isBlank()) {
            return new Result(true, "aucun contrat défini");
        }
        String safeOutput = output == null ? "" : output;
        String lower = safeOutput.toLowerCase(Locale.ROOT);
        List<String> clauses = new ArrayList<>();

        for (String part : contract.split(";")) {
            String clause = part.strip();
            if (clause.isEmpty()) continue;

            if (clause.startsWith("manual:")) {
                clauses.add("manual(" + clause.substring("manual:".length()).strip() + ")");
            }
            else if (clause.startsWith("contains:")) {
                String expected = clause.substring("contains:".length()).strip();
                if (!lower.contains(expected.toLowerCase(Locale.ROOT))) {
                    return new Result(false, "sous-chaîne requise absente : « " + expected + " »");
                }
                clauses.add("contains(" + expected + ") ok");
            }
            else if (clause.startsWith("not_contains:")) {
                String forbidden = clause.substring("not_contains:".length()).strip();
                if (lower.contains(forbidden.toLowerCase(Locale.ROOT))) {
                    return new Result(false, "sous-chaîne interdite présente : « " + forbidden + " »");
                }
                clauses.add("not_contains(" + forbidden + ") ok");
            }
            else if (clause.startsWith("regex:")) {
                String expr = clause.substring("regex:".length()).strip();
                try {
                    if (!Pattern.compile(expr).matcher(safeOutput).find()) {
                        return new Result(false, "expression régulière non satisfaite : " + expr);
                    }
                    clauses.add("regex ok");
                }
                catch (PatternSyntaxException ex) {
                    return new Result(false, "expression régulière invalide : " + expr);
                }
            }
            else if (clause.startsWith("json_keys:")) {
                String keysSpec = clause.substring("json_keys:".length()).strip();
                try {
                    JsonNode node = JSON.readTree(safeOutput.strip());
                    if (node == null || !node.isObject()) {
                        return new Result(false, "la sortie n'est pas un objet JSON");
                    }
                    for (String rawKey : keysSpec.split(",")) {
                        String key = rawKey.strip();
                        if (!key.isEmpty() && !node.has(key)) {
                            return new Result(false, "clé JSON requise absente : « " + key + " »");
                        }
                    }
                    clauses.add("json_keys ok");
                }
                catch (Exception ex) {
                    return new Result(false, "la sortie n'est pas un objet JSON valide");
                }
            }
            else if (!lower.contains(clause.toLowerCase(Locale.ROOT))) {
                return new Result(false, "clause non satisfaite : « " + clause + " »");
            }
            else {
                clauses.add("substring ok");
            }
        }
        return new Result(true, String.join("; ", clauses));
    }

    /** Applique un contrat déterministe sur les deux côtés d'un rejeu contrastif {@link SkillProbe}. */
    public static RunSummary evaluateProbe(String contract, SkillProbe probe) {
        String normalized = normalize(contract);
        List<SkillProbe.Run> refs = probe == null ? List.of() : probe.references();
        List<SkillProbe.Run> cands = probe == null ? List.of() : probe.candidates();
        int refsPassed = (int) refs.stream()
                .filter(run -> run.error() == null && evaluate(normalized, run.answer()).passed())
                .count();
        int candsPassed = (int) cands.stream()
                .filter(run -> run.error() == null && evaluate(normalized, run.answer()).passed())
                .count();
        boolean enough = !refs.isEmpty() && !cands.isEmpty();
        boolean improvement = enough && candsPassed == cands.size() && refsPassed < refs.size();
        boolean regression = enough && refsPassed == refs.size() && candsPassed < cands.size();
        return new RunSummary(normalized, refsPassed, candsPassed, refs.size(), cands.size(),
                improvement, regression);
    }
}
