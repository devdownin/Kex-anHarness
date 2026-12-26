// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * L'appel exact qu'une décision approuvée enverra : la connexion, l'outil, et chaque argument avec
 * son origine. C'est ce que l'humain approuve — pas le libellé du modèle, ni seulement ce que le
 * modèle a proposé : une liaison ajoute ses arguments fixes, et ils l'emportent.
 *
 * <p>Calculé par la même fonction que l'exécution ({@link #of}) : la carte d'approbation ne peut pas
 * décrire un autre appel que celui qui part.
 *
 * @param governedOnly vrai quand l'outil n'est appelable que par une action approuvée
 * @param risk         le niveau N0–N3 déclaré par l'exploitant, {@code null} s'il ne l'a pas déclaré
 * @param highlights   ce qu'un outil connu engage, dit en clair (cible, commit, compilation…)
 */
public record PlannedCall(String connection, String tool, boolean governedOnly, String risk,
                          List<Argument> arguments, List<Highlight> highlights) {

    /** Origines, de la plus faible à la plus forte : une origine plus forte écrase la précédente. */
    public static final String MODEL = "proposé par le modèle";
    public static final String BINDING = "fixé par la liaison";
    public static final String SIMULATION = "rendu par la simulation";
    public static final String DECISION = "identité de la décision";

    public record Argument(String name, Object value, String origin) { }

    /** Une ligne lisible ; {@code warning} quand elle mérite l'attention de qui approuve. */
    public record Highlight(String label, String value, boolean warning) { }

    /** Les arguments tels qu'ils partent vers l'outil. */
    public Map<String, Object> effectiveArguments() {
        Map<String, Object> effective = new LinkedHashMap<>();
        arguments.forEach(argument -> effective.put(argument.name(), argument.value()));
        return effective;
    }

    static PlannedCall of(Decision decision, ActionBinding binding, boolean governedOnly) {
        Map<String, Argument> merged = new LinkedHashMap<>();
        put(merged, decision.actionArguments(), MODEL);
        put(merged, binding.arguments(), BINDING);
        if (decision.simulation() != null) put(merged, decision.simulation().carried(), SIMULATION);
        Map<String, Object> identity = new LinkedHashMap<>();
        if (binding.simulation() != null && binding.simulation().decisionIdArgument() != null
                && !binding.simulation().decisionIdArgument().isBlank()) {
            identity.put(binding.simulation().decisionIdArgument(), decision.id());
        }
        identity.put("processId", decision.processId());
        identity.put("decisionId", decision.id());
        put(merged, identity, DECISION);
        List<Argument> arguments = List.copyOf(merged.values());
        Map<String, Object> effective = new LinkedHashMap<>();
        arguments.forEach(argument -> effective.put(argument.name(), argument.value()));
        return new PlannedCall(binding.connection(), binding.tool(), governedOnly,
                binding.risk() == null ? null : binding.risk().name(), arguments,
                IsolatedExecution.highlights(binding.tool(), effective));
    }

    private static void put(Map<String, Argument> merged, Map<String, Object> source, String origin) {
        if (source == null) return;
        // Retirer puis remettre : l'ordre suit l'origine qui l'emporte, comme la lecture du tableau.
        source.forEach((name, value) -> {
            merged.remove(name);
            merged.put(name, new Argument(name, value, origin));
        });
    }

    /**
     * Ce qu'engagent les outils MyArchitec qui exécutent du code (profil {@code full}) : la cible, le
     * commit, ce qui tourne. Un commit absent n'est pas « HEAD » : l'analyse portera sur l'état du
     * dépôt au moment de l'exécution, qui n'est pas forcément celui qu'on a relu.
     */
    static final class IsolatedExecution {

        private IsolatedExecution() {
        }

        static List<Highlight> highlights(String tool, Map<String, Object> arguments) {
            List<Highlight> lines = new ArrayList<>();
            switch (tool == null ? "" : tool) {
                case "run_static_analysis" -> {
                    target(lines, arguments);
                    lines.add(new Highlight("Analyseurs exécutés", arguments.containsKey("tools")
                            ? text(arguments.get("tools")) : "défaut d'Argos Architect : gitleaks, semgrep, trivy", false));
                    lines.add(new Highlight("Délai", arguments.containsKey("timeout_sec")
                            ? text(arguments.get("timeout_sec")) + " s" : "défaut d'Argos Architect : 180 s", false));
                    isolation(lines);
                }
                case "run_architecture_rules" -> {
                    target(lines, arguments);
                    lines.add(new Highlight("Pile", arguments.containsKey("stack") ? text(arguments.get("stack"))
                            : "auto", false));
                    boolean build = Boolean.TRUE.equals(arguments.get("allow_build"))
                            || "true".equalsIgnoreCase(String.valueOf(arguments.get("allow_build")));
                    lines.add(new Highlight("Compilation du dépôt", build
                            ? "oui : le build du dépôt cible s'exécute (ArchUnit / NetArchTest)"
                            : "non : règles statiques seules", build));
                    isolation(lines);
                }
                case "apply_human_review" -> {
                    lines.add(new Highlight("Fiche de revue lue", required(arguments, "review_sheet_path"),
                            !arguments.containsKey("review_sheet_path")));
                    lines.add(new Highlight("Résultats d'audit réécrits", required(arguments, "audit_results_path"),
                            !arguments.containsKey("audit_results_path")));
                    lines.add(new Highlight("Rapport régénéré",
                            Boolean.TRUE.equals(arguments.get("regenerate_report")) ? "oui" : "non", false));
                }
                default -> {
                    // Outil inconnu : le tableau des arguments dit tout, sans paraphrase inventée.
                }
            }
            return List.copyOf(lines);
        }

        private static void target(List<Highlight> lines, Map<String, Object> arguments) {
            lines.add(new Highlight("Dépôt analysé", required(arguments, "source_path"),
                    !arguments.containsKey("source_path")));
            Object ref = arguments.get("ref");
            lines.add(ref == null || String.valueOf(ref).isBlank()
                    ? new Highlight("Commit", "non figé : l'état du dépôt au moment de l'exécution", true)
                    : new Highlight("Commit", text(ref), false));
            lines.add(new Highlight("Sorties écrites dans", required(arguments, "output_dir"),
                    !arguments.containsKey("output_dir")));
        }

        private static void isolation(List<Highlight> lines) {
            lines.add(new Highlight("Espace de travail",
                    "isolé, selon la description de l'outil — Argos Supervisor ne le vérifie pas", false));
        }

        private static String required(Map<String, Object> arguments, String name) {
            return arguments.containsKey(name) ? text(arguments.get(name)) : "absent : l'outil le refusera";
        }

        private static String text(Object value) {
            if (value instanceof List<?> list) return String.join(", ", list.stream().map(String::valueOf).toList());
            return String.valueOf(value);
        }
    }
}
