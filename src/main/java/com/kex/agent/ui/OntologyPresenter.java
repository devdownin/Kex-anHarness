// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import static com.kex.agent.ui.A2ui.basic;
import static com.kex.agent.ui.A2ui.kex;
import static com.kex.agent.ui.A2ui.path;
import static com.kex.agent.ui.AuditFields.column;
import static com.kex.agent.ui.AuditFields.counted;
import static com.kex.agent.ui.AuditFields.strings;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * Vue A2UI « Ontologie & Dérives polyglottes » pour {@code align_polyglot_concepts} et
 * {@code record_ontology_arbitrations}.
 *
 * <p>Les propositions IA ({@code ai_proposal}) portent toujours le statut {@code proposed} et ne
 * sont jamais auto-validées : toute promotion ou écriture dans {@code domain_synonyms.yml} reste
 * soumise à une validation humaine explicite.
 */
@Component
public class OntologyPresenter implements SurfacePresenter {

    static final String ALIGN = "align_polyglot_concepts";
    static final String RECORD = "record_ontology_arbitrations";
    static final String OPEN_REVIEW = "open_ontology_review";

    private static final Map<String, String> QUALIFICATION_TONES = Map.of(
            "VALIDATED", "ok",
            "INFERRED", "info",
            "CONFLICT", "danger");

    private static final Map<String, String> DRIFT_TONES = Map.of(
            "critique", "danger",
            "critical", "danger",
            "élevée", "danger",
            "high", "danger",
            "moyenne", "warning",
            "medium", "warning",
            "faible", "info",
            "low", "info");

    @Override
    public String tool() {
        return ALIGN;
    }

    @Override
    public Set<String> tools() {
        return Set.of(ALIGN, RECORD);
    }

    @Override
    public List<SurfaceAction> actions(String tool, JsonNode result, Map<String, Object> arguments) {
        // Seul align_polyglot_concepts est en lecture seule ; record_ontology_arbitrations écrit.
        if (!ALIGN.equals(tool) || arguments == null) {
            return List.of();
        }
        return List.of(new SurfaceAction(SurfaceAction.REFRESH, "Rafraîchir", ALIGN, arguments));
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        if (result == null || !result.isObject()) {
            return Optional.empty();
        }
        JsonNode ontology = result.path("domain_ontology").isObject() ? result.get("domain_ontology") : result;
        boolean hasOntology = ontology.path("canonical_concepts").isArray()
                || ontology.path("drift_findings").isArray()
                || ontology.path("ambiguous_candidates").isArray();
        boolean isRecordReceipt = result.has("recorded_count") || result.has("rejected_count");
        if (!hasOntology && !isRecordReceipt) {
            return Optional.empty();
        }

        int max = limits.maxRows();
        JsonNode summary = ontology.path("summary").isObject() ? ontology.get("summary") : result.path("summary");
        JsonNode conceptsNode = ontology.path("canonical_concepts");
        JsonNode driftsNode = ontology.path("drift_findings");
        JsonNode ambiguousNode = ontology.path("ambiguous_candidates");

        Map<String, Object> model = new LinkedHashMap<>();
        int driftsCount = driftsNode.isArray() ? driftsNode.size() : summary.path("drift_count").asInt(0);
        int ambiguousCount = ambiguousNode.isArray() ? ambiguousNode.size() : summary.path("ambiguous_count").asInt(0);

        if (isRecordReceipt) {
            int recorded = result.path("recorded_count").asInt(0);
            int rejected = result.path("rejected_count").asInt(0);
            model.put("status", recorded + " proposition(s) enregistrée(s)");
            model.put("statusTone", rejected > 0 ? "warning" : "info");
        }
        else if (driftsCount > 0) {
            model.put("status", driftsCount + " dérive(s) SL-CONCEPT-DRIFT");
            model.put("statusTone", "warning");
        }
        else if (ambiguousCount > 0) {
            model.put("status", ambiguousCount + " paire(s) à arbitrer");
            model.put("statusTone", "info");
        }
        else {
            model.put("status", "Alignement sans dérive");
            model.put("statusTone", "ok");
        }

        model.put("conceptsCount", kpi(summary, "canonical_concepts_count", conceptsNode));
        model.put("crossLangCount", crossLanguageKpi(summary, conceptsNode));
        model.put("driftsCount", kpi(summary, "drift_count", driftsNode));
        model.put("boilerplateFiltered", counted(summary.get("boilerplate_filtered")));
        model.put("ambiguousCount", kpi(summary, "ambiguous_count", ambiguousNode));

        List<Map<String, Object>> concepts = new ArrayList<>();
        if (conceptsNode.isArray()) {
            for (JsonNode concept : conceptsNode) {
                if (!concept.isObject() || concepts.size() >= max) {
                    continue;
                }
                String qualification = textOr(concept, "qualification", "INFERRED");
                boolean crossLanguage = concept.path("cross_language").asBoolean(false);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", textOr(concept, "canonical_name", textOr(concept, "concept_id", "—")));
                row.put("qualification", qualification);
                row.put("qualificationTone", QUALIFICATION_TONES.getOrDefault(qualification.toUpperCase(Locale.ROOT), "unknown"));
                row.put("scope", crossLanguage ? "Polyglotte" : "Mono-langage");
                row.put("scopeTone", crossLanguage ? "ok" : "info");
                row.put("score", counted(concept.get("score")));
                row.put("languages", joinOrDash(strings(concept.get("languages"))));
                row.put("applications", joinOrDash(strings(concept.get("applications"))));
                row.put("shared", sharedSummary(concept));
                concepts.add(row);
            }
        }
        model.put("concepts", concepts);
        model.put("conceptsNote", concepts.isEmpty()
                ? "Aucun concept canonique aligné dans ce résultat."
                : hidden(conceptsNode.size() - concepts.size(), "concept", "concepts", false, "kex.ui.a2ui.max-rows"));

        List<Map<String, Object>> drifts = new ArrayList<>();
        if (driftsNode.isArray()) {
            for (JsonNode drift : driftsNode) {
                if (!drift.isObject() || drifts.size() >= max) {
                    continue;
                }
                String severity = textOr(drift, "severity", "moyenne");
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("severity", severity);
                row.put("tone", DRIFT_TONES.getOrDefault(severity.toLowerCase(Locale.ROOT), "warning"));
                row.put("code", textOr(drift, "code", "SL-CONCEPT-DRIFT"));
                row.put("subject", textOr(drift, "subject", textOr(drift, "concept_id", "—")));
                row.put("message", textOr(drift, "message", "—"));
                drifts.add(row);
            }
        }
        model.put("drifts", drifts);
        model.put("driftsNote", drifts.isEmpty()
                ? "Aucune dérive de type SL-CONCEPT-DRIFT détectée."
                : hidden(driftsNode.size() - drifts.size(), "dérive", "dérives", true, "kex.ui.a2ui.max-rows"));

        List<Map<String, Object>> ambiguous = new ArrayList<>();
        if (ambiguousNode.isArray()) {
            for (JsonNode pair : ambiguousNode) {
                if (!pair.isObject() || ambiguous.size() >= max) {
                    continue;
                }
                JsonNode proposal = pair.path("ai_proposal");
                String verdict = text(proposal, "verdict");
                String proposalStatus = textOr(proposal, "status", "proposed");
                String challenger = text(proposal, "challenger_verdict");
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("pairId", textOr(pair, "pair_id", "—"));
                row.put("left", sideLabel(pair.path("left")));
                row.put("right", sideLabel(pair.path("right")));
                row.put("score", counted(pair.get("score")));
                row.put("proposal", verdict == null ? "À arbitrer" : verdict + " (" + proposalStatus + ")");
                row.put("proposalTone", proposalTone(verdict, challenger));
                row.put("challenger", challenger == null ? "—" : challenger);
                row.put("rationale", textOr(proposal, "rationale", "Aucune proposition IA enregistrée."));
                ambiguous.add(row);
            }
        }
        model.put("ambiguous", ambiguous);
        model.put("ambiguousNote", ambiguous.isEmpty()
                ? "Aucune paire ambiguë dans la bande grise (0,48–0,72)."
                : "Actions gouvernées : « Valider + Synonyme » (promotion dans domain_synonyms.yml) ou « Écarter » "
                        + "(marque contested) exigent une approbation humaine explicite — jamais auto-validé. "
                        + hidden(ambiguousNode.size() - ambiguous.size(), "paire", "paires", true, "kex.ui.a2ui.max-rows"));

        List<String> rootChildren = new ArrayList<>(List.of("header", "kpis", "concepts", "drifts", "ambiguous"));
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("header", "Row", "children", List.of("title", "status"), "align", "center"));
        components.add(kex("title", "Title", "text", "Ontologie & dérives polyglottes"));
        components.add(kex("status", "StatusBadge", "text", path("/status"), "tone", path("/statusTone")));
        components.add(basic("kpis", "Row", "children", List.of("kpi_concepts", "kpi_cross_lang", "kpi_drifts",
                "kpi_boilerplate", "kpi_ambiguous")));
        components.add(kex("kpi_concepts", "MeasuredValue", "label", "Concepts alignés", "value", path("/conceptsCount")));
        components.add(kex("kpi_cross_lang", "MeasuredValue", "label", "Inter-langages", "value", path("/crossLangCount")));
        components.add(kex("kpi_drifts", "MeasuredValue", "label", "Dérives SL-CONCEPT-DRIFT", "value", path("/driftsCount")));
        components.add(kex("kpi_boilerplate", "MeasuredValue", "label", "Boilerplate filtré", "value", path("/boilerplateFiltered")));
        components.add(kex("kpi_ambiguous", "MeasuredValue", "label", "Paires à arbitrer", "value", path("/ambiguousCount")));
        components.add(kex("concepts", "DataTable", "caption", "Concepts canoniques", "rows", path("/concepts"),
                "note", path("/conceptsNote"), "columns", List.of(
                        column("name", "Concept", "text"),
                        Map.of("key", "qualification", "label", "Qualification", "kind", "badge", "toneKey", "qualificationTone"),
                        Map.of("key", "scope", "label", "Portée", "kind", "badge", "toneKey", "scopeTone"),
                        column("score", "Score", "measured"),
                        column("languages", "Langages", "text"),
                        column("applications", "Applications", "text"),
                        column("shared", "Champs & canaux partagés", "text"))));
        components.add(kex("drifts", "DataTable", "caption", "Alertes de dérive (SL-CONCEPT-DRIFT)", "rows", path("/drifts"),
                "note", path("/driftsNote"), "columns", List.of(
                        Map.of("key", "severity", "label", "Sévérité", "kind", "badge", "toneKey", "tone"),
                        column("code", "Code", "text"),
                        column("subject", "Sujet", "text"),
                        column("message", "Détail", "text"))));
        components.add(kex("ambiguous", "DataTable", "caption", "Paires ambiguës (bande grise AMB-NNN)", "rows", path("/ambiguous"),
                "note", path("/ambiguousNote"), "columns", List.of(
                        column("pairId", "Paire", "text"),
                        column("left", "Gauche", "text"),
                        column("right", "Droite", "text"),
                        column("score", "Score", "measured"),
                        Map.of("key", "proposal", "label", "Proposition IA", "kind", "badge", "toneKey", "proposalTone"),
                        column("challenger", "Challenger", "text"),
                        column("rationale", "Justification", "text"))));
        if (!ambiguous.isEmpty()) {
            rootChildren.add("ambiguous_reviews");
            components.add(basic("ambiguous_reviews", "Row", "children",
                    Map.of("path", "/ambiguous", "componentId", "review_link"), "align", "center"));
            components.add(basic("review_link", "Button", "child", "review_link_label", "variant", "borderless",
                    "action", Map.of("event", Map.of("name", OPEN_REVIEW, "context", Map.of("pairId", path("pairId"))))));
            components.add(basic("review_link_label", "Text", "text", path("pairId")));
        }
        components.add(0, basic("root", "Column", "children", rootChildren));
        return Optional.of(new Presentation(components, model));
    }

    private static Map<String, Object> kpi(JsonNode summary, String key, JsonNode arrayFallback) {
        if (summary != null && summary.has(key) && summary.get(key).isNumber()) {
            return counted(summary.get(key));
        }
        if (arrayFallback != null && arrayFallback.isArray()) {
            return Map.of("measured", true, "value", arrayFallback.size());
        }
        return counted(null);
    }

    private static Map<String, Object> crossLanguageKpi(JsonNode summary, JsonNode conceptsNode) {
        if (summary != null && summary.has("cross_language_count") && summary.get("cross_language_count").isNumber()) {
            return counted(summary.get("cross_language_count"));
        }
        if (conceptsNode != null && conceptsNode.isArray()) {
            int count = 0;
            for (JsonNode concept : conceptsNode) {
                if (concept.path("cross_language").asBoolean(false)) {
                    count++;
                }
            }
            return Map.of("measured", true, "value", count);
        }
        return counted(null);
    }

    private static String sideLabel(JsonNode side) {
        if (side == null || !side.isObject()) {
            return "—";
        }
        String name = textOr(side, "name", "—");
        String app = text(side, "app");
        String lang = text(side, "language");
        if (app == null && lang == null) {
            return name;
        }
        List<String> meta = new ArrayList<>();
        if (app != null) meta.add(app);
        if (lang != null) meta.add(lang);
        return name + " (" + String.join(", ", meta) + ")";
    }

    private static String sharedSummary(JsonNode concept) {
        List<String> parts = new ArrayList<>();
        List<String> fields = strings(concept.get("shared_fields"));
        List<String> channels = strings(concept.get("shared_channels"));
        if (!fields.isEmpty()) parts.add("champs : " + String.join(", ", fields));
        if (!channels.isEmpty()) parts.add("canaux : " + String.join(", ", channels));
        return parts.isEmpty() ? "—" : String.join(" · ", parts);
    }

    private static String proposalTone(String verdict, String challenger) {
        if ("refuted".equalsIgnoreCase(challenger)) {
            return "danger";
        }
        if (verdict == null) {
            return "warning";
        }
        return switch (verdict.toUpperCase(Locale.ROOT)) {
            case "SAME_CONCEPT" -> "ok";
            case "SUBTYPE" -> "info";
            default -> "warning";
        };
    }

    private static String joinOrDash(List<String> values) {
        return values.isEmpty() ? "—" : String.join(", ", values);
    }
}
