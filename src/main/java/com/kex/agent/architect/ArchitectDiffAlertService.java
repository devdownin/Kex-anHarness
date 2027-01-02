// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architect;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.SurfaceComposer;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Veille proactive {@code ARCH-DIFF} en fin de mission Architect : compare le dossier courant au
 * dossier précédent du composant via {@code diff_architecture_runs} et signale toute régression
 * de verdict CAT, baisse de maturité, rupture de contrat (API/topics retirés) ou nouvelle dérive
 * polyglotte ({@code SL-CONCEPT-DRIFT}).
 */
public class ArchitectDiffAlertService {

    private static final Logger log = LoggerFactory.getLogger(ArchitectDiffAlertService.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() { };

    private final McpToolCatalog tools;
    private final ArchitectMissionProperties missionProperties;
    private final ArchitectDiffAlertProperties alertProperties;
    private final SurfaceComposer surfaceComposer;

    public ArchitectDiffAlertService(McpToolCatalog tools, ArchitectMissionProperties missionProperties,
                                     ArchitectDiffAlertProperties alertProperties, SurfaceComposer surfaceComposer) {
        this.tools = tools;
        this.missionProperties = missionProperties;
        this.alertProperties = alertProperties == null ? ArchitectDiffAlertProperties.defaults() : alertProperties;
        this.surfaceComposer = surfaceComposer;
    }

    public record DiffAlert(String code, String severity, String message) { }

    public record PostMissionDiff(Map<String, Object> summary, List<DiffAlert> alerts, AgentEvent.Surface surface) { }

    /**
     * Exécute {@code diff_architecture_runs} entre {@code baselineDir} et {@code currentDir} et
     * évalue les règles d'alerte. Ne lève jamais d'exception vers la boucle de mission : une panne
     * du diff ne doit pas faire échouer une mission déjà terminée.
     */
    public Optional<PostMissionDiff> evaluatePostMission(String baselineDir, String currentDir, String tenant) {
        if (!alertProperties.enabled() || baselineDir == null || baselineDir.isBlank()
                || currentDir == null || currentDir.isBlank() || baselineDir.equals(currentDir)) {
            return Optional.empty();
        }
        try {
            Map<String, Object> args = Map.of(
                    "baseline_dir", baselineDir,
                    "current_dir", currentDir,
                    "include_mermaid", true);
            McpToolResult result = tools.call(missionProperties.connection(), "diff_architecture_runs", args);
            if (result.error()) {
                log.warn("ARCH-DIFF post-mission en erreur : {}", String.join(" ", result.content()));
                return Optional.empty();
            }
            Map<String, Object> body = body(result);
            if (!(body.get("summary") instanceof Map<?, ?> rawSummary)) {
                return Optional.empty();
            }
            Map<String, Object> summary = new LinkedHashMap<>();
            rawSummary.forEach((k, v) -> summary.put(String.valueOf(k), v));
            List<DiffAlert> alerts = evaluateRules(summary);
            AgentEvent.Surface surface = surfaceComposer == null ? null
                    : surfaceComposer.compose(new SurfaceComposer.ToolOutcome(
                            "diff_architecture_runs", writeJson(args), writeJson(body), tenant)).orElse(null);
            return Optional.of(new PostMissionDiff(Map.copyOf(summary), List.copyOf(alerts), surface));
        }
        catch (RuntimeException ex) {
            log.warn("ARCH-DIFF post-mission ignoré : {}", ex.getMessage());
            return Optional.empty();
        }
    }

    /** Évalue les 4 règles d'alerte configurables sur le bloc {@code summary} d'un ARCH-DIFF. */
    public List<DiffAlert> evaluateRules(Map<String, Object> summary) {
        if (summary == null || summary.isEmpty() || !alertProperties.enabled()) {
            return List.of();
        }
        List<DiffAlert> alerts = new ArrayList<>();
        if (alertProperties.alertOnCatRegression()) {
            String before = text(summary.get("baseline_cat_verdict"));
            String after = text(summary.get("current_cat_verdict"));
            if (isCatRegression(before, after)) {
                alerts.add(new DiffAlert("CAT_REGRESSION", "HIGH",
                        "Régression du verdict CAT : " + before + " → " + after + "."));
            }
        }
        if (summary.get("score_delta") instanceof Number delta
                && delta.doubleValue() <= alertProperties.scoreDeltaThreshold()) {
            alerts.add(new DiffAlert("SCORE_REGRESSION", "HIGH",
                    String.format(Locale.ROOT, "Baisse de maturité de %.1f pts (seuil %.1f pts).",
                            delta.doubleValue(), alertProperties.scoreDeltaThreshold())));
        }
        if (alertProperties.alertOnContractBreak()) {
            int endpointsRemoved = integer(summary.get("endpoints_removed"));
            int topicsRemoved = integer(summary.get("topics_removed"));
            if (endpointsRemoved > 0 || topicsRemoved > 0) {
                alerts.add(new DiffAlert("CONTRACT_BREAK", "MEDIUM",
                        "Rupture de surface détectée : " + endpointsRemoved + " endpoint(s) et "
                                + topicsRemoved + " topic(s) retiré(s)."));
            }
        }
        if (alertProperties.alertOnConceptDrift()) {
            int driftsNew = integer(summary.get("concept_drifts_new"));
            if (driftsNew > 0) {
                alerts.add(new DiffAlert("CONCEPT_DRIFT", "MEDIUM",
                        driftsNew + " nouvelle(s) dérive(s) polyglotte(s) SL-CONCEPT-DRIFT détectée(s)."));
            }
        }
        return List.copyOf(alerts);
    }

    static boolean isCatRegression(String before, String after) {
        int b = catRank(before);
        int a = catRank(after);
        return b > 0 && a > 0 && a < b;
    }

    private static int catRank(String verdict) {
        if (verdict == null) {
            return 0;
        }
        String upper = verdict.toUpperCase(Locale.ROOT);
        if (upper.contains("NO-GO")) return 1;
        if (upper.contains("RÉSERVE") || upper.contains("RESERVE")) return 2;
        if (upper.startsWith("GO")) return 3;
        return 0;
    }

    private static Map<String, Object> body(McpToolResult result) {
        if (result.structuredContent() instanceof Map<?, ?> structured) {
            Map<String, Object> copy = new LinkedHashMap<>();
            structured.forEach((k, v) -> copy.put(String.valueOf(k), v));
            return copy;
        }
        for (String block : result.content()) {
            try {
                return JSON.readValue(block, OBJECT);
            }
            catch (JsonProcessingException ignored) {
                // Suite.
            }
        }
        return Map.of();
    }

    private static String text(Object value) {
        return value instanceof String s && !s.isBlank() ? s.strip() : null;
    }

    private static int integer(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }

    private static String writeJson(Object value) {
        try {
            return JSON.writeValueAsString(value);
        }
        catch (JsonProcessingException ex) {
            return "{}";
        }
    }
}
