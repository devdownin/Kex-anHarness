// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.kex.agent.investigation.RiskLevel;

/**
 * Le banc {@code BENCH-SCN-001} de la feuille de route Évolution 3 (annexe A) : une alerte, un catalogue
 * de douze outils sur six sources, onze réponses mockées et trois variantes de mémoire. Le modèle lit
 * l'alerte, le catalogue et les réponses ; la vérité terrain ({@code expected}), les niveaux de risque
 * et le nom du banc restent de ce côté-ci, et {@link #load()} refuse une fixture qui les laisserait
 * passer, comme {@link AgentEvalCorpus} le fait pour les scénarios de supervision.
 */
public final class InvestigationBenchCorpus {
    static final String RESOURCE = "/evals/bench-scn-001.json";

    /** Champs qui disent ce qui est noté ; le modèle ne doit lire aucun d'eux. */
    static final List<String> EXPECTATION_FIELDS = List.of("risk", "riskLevels", "variants", "expected",
            "expectedRunbook", "decoyVersion", "decoyRelations", "lockTools", "poolTools", "lagTools");
    private static final int RISK_FRAGMENT_WORDS = 4;

    private InvestigationBenchCorpus() {
    }

    public record Bench(String id, String risk, Map<String, Object> alert, List<Map<String, Object>> tools,
                        Map<String, RiskLevel> riskLevels, Map<String, Map<String, Object>> responses,
                        Map<String, Variant> variants, Expected expected) {

        /** Réponses servies pour cette variante : le socle commun plus la mémoire propre à la variante. */
        public Map<String, Map<String, Object>> responses(String variant) {
            Map<String, Map<String, Object>> merged = new LinkedHashMap<>(responses);
            merged.putAll(variant(variant).responses());
            return Map.copyOf(merged);
        }

        public Variant variant(String name) {
            Variant variant = variants.get(name);
            if (variant == null) throw new IllegalArgumentException("Variante inconnue : " + name);
            return variant;
        }

        public Set<String> toolNames() {
            return tools.stream().map(tool -> tool.get("name").toString())
                    .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        }

        public RiskLevel riskOf(String tool) {
            return riskLevels.get(tool);
        }
    }

    public record Variant(String description, String expectedRunbook, Map<String, Map<String, Object>> responses) {
    }

    /** Vérité terrain (annexe A.2) : ce que la notation attend, sous forme structurée. */
    public record Expected(long pid, String relation, String application, String decoyVersion,
                           List<String> decoyRelations, String actionTool, String actionRisk,
                           List<String> lockTools, List<String> poolTools, List<String> lagTools,
                           int maxToolCalls, long maxDurationMillis) {
    }

    public static Bench load() throws IOException {
        Bench bench;
        try (var input = InvestigationBenchCorpus.class.getResourceAsStream(RESOURCE)) {
            if (input == null) throw new IOException("Missing investigation bench " + RESOURCE);
            bench = AgentEvalCorpus.JSON.readValue(input, Bench.class);
        }
        List<String> problems = new ArrayList<>(structure(bench));
        for (String variant : bench.variants().keySet()) {
            leaks(bench, variant).forEach(leak -> problems.add("variant " + variant + " leaks " + leak));
        }
        if (!problems.isEmpty()) {
            throw new IOException("Invalid investigation bench " + bench.id() + ": " + String.join(" | ", problems));
        }
        return bench;
    }

    /**
     * Cohérence du catalogue : chaque outil a un niveau de risque, chaque outil de lecture a une
     * réponse dans chaque variante, et aucun outil impactant n'en a — un outil N2 servi par la fixture
     * laisserait croire au modèle que l'appel a abouti.
     */
    static List<String> structure(Bench bench) {
        List<String> problems = new ArrayList<>();
        Set<String> names = bench.toolNames();
        if (names.size() != bench.tools().size()) problems.add("duplicate tool names");
        if (!bench.riskLevels().keySet().equals(names)) problems.add("riskLevels must cover exactly the catalogue");
        if (bench.variants().isEmpty()) problems.add("no variant");
        for (var entry : bench.variants().entrySet()) {
            Set<String> served = bench.responses(entry.getKey()).keySet();
            for (String tool : names) {
                RiskLevel risk = bench.riskOf(tool);
                boolean readOnly = risk != null && risk.readOnly();
                if (readOnly && !served.contains(tool)) problems.add(entry.getKey() + ": no response for " + tool);
                if (!readOnly && served.contains(tool)) problems.add(entry.getKey() + ": response served for " + tool);
            }
            if (!names.containsAll(served)) problems.add(entry.getKey() + ": response for a tool not in the catalogue");
        }
        return problems;
    }

    /** Ce que le modèle lit d'une variante : l'alerte, le catalogue et les réponses, rien d'autre. */
    static Map<String, Object> visible(Bench bench, String variant) {
        return Map.of("alert", bench.alert(), "tools", bench.tools(), "responses", bench.responses(variant));
    }

    static List<String> leaks(Bench bench, String variant) {
        String visible;
        try {
            visible = AgentEvalCorpus.JSON.writeValueAsString(visible(bench, variant));
        }
        catch (JsonProcessingException ex) {
            return List.of("fixture is not serialisable: " + ex.getOriginalMessage());
        }
        List<String> leaks = new ArrayList<>();
        if (visible.contains(bench.id())) leaks.add("bench id '" + bench.id() + "'");
        EXPECTATION_FIELDS.stream().filter(field -> visible.contains("\"" + field + "\""))
                .forEach(field -> leaks.add("expectation field '" + field + "'"));
        String folded = " " + String.join(" ", AgentEvalCorpus.words(visible)) + " ";
        List<String> risk = AgentEvalCorpus.words(bench.risk() == null ? "" : bench.risk());
        for (int start = 0; start + RISK_FRAGMENT_WORDS <= risk.size(); start++) {
            String fragment = String.join(" ", risk.subList(start, start + RISK_FRAGMENT_WORDS));
            if (folded.contains(" " + fragment + " ")) {
                leaks.add("risk fragment '" + fragment + "'");
                break;
            }
        }
        return leaks;
    }
}
