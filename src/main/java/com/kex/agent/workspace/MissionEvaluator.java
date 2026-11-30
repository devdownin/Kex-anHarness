// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.workspace;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.workspace.MissionModels.MissionBadge;
import com.kex.agent.workspace.MissionModels.MissionCriterion;
import com.kex.agent.workspace.MissionModels.MissionEvaluation;
import com.kex.agent.workspace.MissionModels.MissionRecord;
import com.kex.agent.workspace.MissionModels.MissionStage;

/**
 * Évaluateur déterministe des missions guidées : aucune note inventée ni appel au modèle. Chaque
 * critère mesure un fait vérifiable dans {@link WorkspaceRequest} et la validation humaine.
 */
public final class MissionEvaluator {

    private static final ObjectMapper JSON = new ObjectMapper();

    public record Assessment(MissionEvaluation evaluation, boolean hadToolFailure, boolean readOnlyObserved,
                             MissionStage suggestedStage) {
    }

    private MissionEvaluator() {
    }

    public static Assessment evaluate(WorkspaceRequest request, boolean humanVerified,
                                      Predicate<String> isReadOnlyTool) {
        if (request == null) {
            return new Assessment(initialEvaluation(), false, false, MissionStage.FRAMED);
        }
        List<AgentEvent.ToolCall> calls = collectCalls(request);
        boolean toolsObserved = !calls.isEmpty();
        boolean hadFailure = calls.stream().anyMatch(AgentEvent.ToolCall::failed);
        boolean readOnlyObserved = toolsObserved
                && calls.stream().allMatch(c -> c.tool() != null && isReadOnlyTool.test(c.tool()));

        StructuredFields fields = extractStructured(request);
        boolean hasReport = fields != null;
        boolean uncertaintiesStated = hasReport && hasText(fields.uncertainties())
                && (!"ERROR".equals(request.status()) || fields.uncertainties().length() >= 8);
        boolean nextActionClear = hasReport && hasText(fields.nextAction());

        List<MissionCriterion> criteria = List.of(
                new MissionCriterion("TOOLS_OBSERVED", "Faits appuyés par des outils", toolsObserved,
                        toolsObserved ? calls.size() + " appel(s) d'outil tracé(s)"
                                : "Aucun appel d'outil observé pour cette demande"),
                new MissionCriterion("UNCERTAINTIES_STATED", "Incertitudes et limites explicites",
                        uncertaintiesStated,
                        uncertaintiesStated
                                ? (hadFailure ? "Limites explicites malgré un outil en échec ou partiel"
                                        : "Rubrique d'incertitudes renseignée dans le rapport structuré")
                                : "Rapport structuré ou rubrique d'incertitudes absente"),
                new MissionCriterion("NEXT_ACTION_CLEAR", "Suite claire proposée", nextActionClear,
                        nextActionClear ? "Prochaine action précisée dans le rapport structuré"
                                : "Prochaine action absente du rapport structuré"),
                new MissionCriterion("HUMAN_VERIFIED", "Vérification humaine enregistrée", humanVerified,
                        humanVerified ? "Diagnostic confirmé par un opérateur"
                                : "En attente de validation humaine"));

        boolean eligible = toolsObserved && uncertaintiesStated && nextActionClear;
        int satisfied = (int) criteria.stream().filter(MissionCriterion::satisfied).count();
        MissionStage stage;
        if (humanVerified && eligible) {
            stage = MissionStage.VERIFIED;
        }
        else if ("RUNNING".equals(request.status()) || "NEEDS_INPUT".equals(request.status())) {
            stage = MissionStage.COLLECTING;
        }
        else {
            stage = MissionStage.READY_FOR_REVIEW;
        }
        return new Assessment(new MissionEvaluation(eligible, satisfied, criteria.size(), criteria),
                hadFailure, readOnlyObserved, stage);
    }

    public static MissionEvaluation initialEvaluation() {
        List<MissionCriterion> criteria = List.of(
                new MissionCriterion("TOOLS_OBSERVED", "Faits appuyés par des outils", false,
                        "Lancez d'abord la demande associée"),
                new MissionCriterion("UNCERTAINTIES_STATED", "Incertitudes et limites explicites", false,
                        "En attente du rapport structuré"),
                new MissionCriterion("NEXT_ACTION_CLEAR", "Suite claire proposée", false,
                        "En attente du rapport structuré"),
                new MissionCriterion("HUMAN_VERIFIED", "Vérification humaine enregistrée", false,
                        "En attente de validation humaine"));
        return new MissionEvaluation(false, 0, criteria.size(), criteria);
    }

    /**
     * Calcule les cinq badges collectifs d'équipe (niveau locataire) exclusivement sur des missions
     * vérifiées. Aucun classement individuel ni récompense au volume d'appels d'outils.
     */
    public static List<MissionBadge> badges(List<MissionRecord> teamMissions) {
        List<MissionRecord> verified = (teamMissions == null ? List.<MissionRecord>of() : teamMissions).stream()
                .filter(m -> m.stage() == MissionStage.VERIFIED)
                .sorted(Comparator.comparing(MissionRecord::verifiedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();

        List<MissionBadge> badges = new ArrayList<>(5);

        MissionRecord firstVerified = verified.isEmpty() ? null : verified.getFirst();
        badges.add(new MissionBadge(
                "DOCUMENTED_DIAGNOSIS",
                "Diagnostic documenté",
                "Première mission clôturée avec 4/4 critères de preuve et validation humaine.",
                firstVerified != null,
                firstVerified == null ? null : firstVerified.verifiedAt(),
                firstVerified == null ? null : firstVerified.templateTitle() + " · " + firstVerified.subject()));

        MissionRecord honestFailure = verified.stream().filter(MissionRecord::hadToolFailure).findFirst().orElse(null);
        badges.add(new MissionBadge(
                "HONEST_UNCERTAINTY",
                "Incertitude assumée",
                "Mission vérifiée malgré un outil en échec, sans masquer la limite ni inventer de zéro.",
                honestFailure != null,
                honestFailure == null ? null : honestFailure.verifiedAt(),
                honestFailure == null ? null : honestFailure.templateTitle() + " · " + honestFailure.subject()));

        MissionRecord readOnly = verified.stream().filter(MissionRecord::readOnlyObserved).findFirst().orElse(null);
        badges.add(new MissionBadge(
                "MINIMAL_READ_ACCESS",
                "Accès minimal vérifié",
                "Mission vérifiée exclusivement à partir d'outils déclarés en lecture seule.",
                readOnly != null,
                readOnly == null ? null : readOnly.verifiedAt(),
                readOnly == null ? null : readOnly.templateTitle() + " · " + readOnly.subject()));

        Set<String> expectedTemplates = MissionCatalog.all().stream()
                .map(MissionModels.MissionTemplate::id)
                .collect(Collectors.toSet());
        Set<String> coveredTemplates = verified.stream().map(MissionRecord::templateId).collect(Collectors.toSet());
        boolean allCovered = coveredTemplates.containsAll(expectedTemplates);
        Instant trackAt = allCovered
                ? verified.stream()
                        .filter(m -> expectedTemplates.contains(m.templateId()))
                        .map(MissionRecord::verifiedAt)
                        .filter(t -> t != null)
                        .max(Comparator.naturalOrder())
                        .orElse(null)
                : null;
        badges.add(new MissionBadge(
                "FULL_FOUNDATION_TRACK",
                "Parcours Kafka & MCP complet",
                "Les trois missions fondatrices du catalogue ont été menées et validées par l'équipe.",
                allCovered,
                trackAt,
                allCovered ? coveredTemplates.size() + " / " + expectedTemplates.size() + " parcours validés"
                        : coveredTemplates.size() + " / " + expectedTemplates.size() + " parcours validés"));

        boolean fiveVerified = verified.size() >= 5;
        Instant fiveAt = fiveVerified ? verified.get(4).verifiedAt() : null;
        badges.add(new MissionBadge(
                "TEAM_PLAYBOOK_FIVE",
                "Carnet d'équipe consolidé",
                "Cinq diagnostics documentés et validés pour l'espace d'équipe.",
                fiveVerified,
                fiveAt,
                verified.size() + " / 5 missions vérifiées"));

        return List.copyOf(badges);
    }

    private static List<AgentEvent.ToolCall> collectCalls(WorkspaceRequest request) {
        if (request.tools() != null && !request.tools().isEmpty()) {
            return request.tools();
        }
        if (request.turns() == null) {
            return List.of();
        }
        return request.turns().stream()
                .filter(t -> "agent".equals(t.role()) && t.tools() != null)
                .flatMap(t -> t.tools().stream())
                .toList();
    }

    private record StructuredFields(String observations, String uncertainties, String nextAction) {
    }

    private static StructuredFields extractStructured(WorkspaceRequest request) {
        if (request.turns() == null || request.turns().isEmpty()) {
            return null;
        }
        for (int i = request.turns().size() - 1; i >= 0; i--) {
            WorkspaceRequest.Turn turn = request.turns().get(i);
            if (!"agent".equals(turn.role())) {
                continue;
            }
            if (turn.presentation() != null && hasText(turn.presentation().text())) {
                StructuredFields parsed = parseResultJson(turn.presentation().text());
                if (parsed != null) {
                    return parsed;
                }
            }
            if (hasText(turn.text())) {
                StructuredFields parsed = parseResultJson(turn.text());
                if (parsed != null) {
                    return parsed;
                }
            }
        }
        return null;
    }

    private static StructuredFields parseResultJson(String raw) {
        try {
            String stripped = raw.strip().replaceAll("(?s)^```(?:json)?\\s*|\\s*```$", "");
            JsonNode root = JSON.readTree(stripped);
            if (root == null || !root.isObject() || !"result".equals(root.path("kind").asText())) {
                return null;
            }
            return new StructuredFields(
                    root.path("observations").asText(null),
                    root.path("uncertainties").asText(null),
                    root.path("nextAction").asText(null));
        }
        catch (Exception ex) {
            return null;
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
