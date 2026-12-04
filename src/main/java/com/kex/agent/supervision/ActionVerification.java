// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import org.springframework.util.StringUtils;

/** Bounded, deterministic verification; it never invokes or replays the mutating tool. */
final class ActionVerification {

    private static final ObjectMapper JSON = new ObjectMapper();

    private ActionVerification() {
    }

    private static final Duration SETTLE_INTERVAL = Duration.ofSeconds(1);

    static Decision verify(Decision decision, ActionBinding action, String actor, Instant actionStarted,
                           Clock clock, McpToolCatalog tools, String receipt, Object actionStructured) {
        return verify(decision, action, actor, actionStarted, clock, tools, receipt, actionStructured, pause -> { });
    }

    /**
     * Relit tant que la postcondition est contredite et que la fenêtre {@code settle} court ; le
     * dernier relevé fait foi. {@code pause} est l'attente entre deux relectures, injectée pour que
     * les tests avancent l'horloge plutôt que d'attendre.
     */
    static Decision verify(Decision decision, ActionBinding action, String actor, Instant actionStarted,
                           Clock clock, McpToolCatalog tools, String receipt, Object actionStructured,
                           Consumer<Duration> pause) {
        Duration settle = action.verification() == null ? Duration.ZERO : action.verification().settle();
        Instant deadline = clock.instant().plus(settle);
        Decision outcome = attempt(decision, action, actor, actionStarted, clock, tools, receipt, actionStructured);
        int reads = 1;
        // Interrompu, on s'en tient au dernier relevé : l'action a déjà eu lieu, rien ne doit la rendre rejouable.
        while (outcome.status() == DecisionStatus.VERIFICATION_FAILED && clock.instant().isBefore(deadline)
                && !Thread.currentThread().isInterrupted()) {
            Duration remaining = Duration.between(clock.instant(), deadline);
            pause.accept(remaining.compareTo(SETTLE_INTERVAL) < 0 ? remaining : SETTLE_INTERVAL);
            outcome = attempt(decision, action, actor, actionStarted, clock, tools, receipt, actionStructured);
            reads++;
        }
        return reads == 1 ? outcome
                : outcome.resolvedAs(outcome.status(), outcome.result() + " (" + reads + " relectures)",
                        outcome.resolvedBy(), outcome.resolvedAt());
    }

    private static Decision attempt(Decision decision, ActionBinding action, String actor, Instant actionStarted,
                                    Clock clock, McpToolCatalog tools, String receipt, Object actionStructured) {
        JsonNode actionEvidence = actionStructured == null ? MissingNode.getInstance()
                : JSON.valueToTree(actionStructured);
        VerificationBinding verifier = action.verification();
        if (verifier == null) {
            return outcome(decision, DecisionStatus.EXECUTED_UNVERIFIED, actor, clock, receipt,
                    "Objectif non vérifié : aucun vérificateur indépendant configuré");
        }
        try {
            if (!StringUtils.hasText(verifier.connection()) || !StringUtils.hasText(verifier.tool())
                    || (verifier.connection().equals(action.connection()) && verifier.tool().equals(action.tool()))
                    || !tools.isReadOnly(verifier.connection(), verifier.tool())
                    || !tools.isToolAllowed(verifier.connection(), verifier.tool())) {
                return unknown(decision, actor, clock, receipt,
                        "Vérificateur distinct en lecture seule non autorisé");
            }
            JsonPointer resultPointer = pointer(verifier.resultPointer());
            JsonPointer timestampPointer = pointer(verifier.observedAtPointer());
            JsonNode expected = StringUtils.hasText(verifier.expectedFromActionPointer())
                    ? actionEvidence.at(pointer(verifier.expectedFromActionPointer()))
                    : JSON.valueToTree(verifier.expectedValue());
            if (expected == null || expected.isNull() || !expected.isValueNode()
                    || verifier.maxAge().isNegative() || verifier.maxAge().isZero()) {
                return unknown(decision, actor, clock, receipt, "Contrat de postcondition invalide");
            }
            Map<String, Object> arguments = new HashMap<>(verifier.arguments());
            for (Map.Entry<String, String> source : verifier.argumentsFromAction().entrySet()) {
                JsonNode produced = actionEvidence.at(pointer(source.getValue()));
                if (!produced.isValueNode() || produced.isNull()) {
                    return unknown(decision, actor, clock, receipt,
                            "L'action n'a pas rendu la valeur à vérifier (" + source.getValue() + ")");
                }
                arguments.put(source.getKey(), produced.isNumber() ? produced.numberValue() : produced.asText());
            }
            if (verifier.actionStartedArgument() != null) {
                arguments.put(verifier.actionStartedArgument(), actionStarted.toString());
            }
            arguments.put("processId", decision.processId());
            arguments.put("decisionId", decision.id());
            McpToolResult result = tools.call(verifier.connection(), verifier.tool(), arguments);
            if (result == null || result.error() || result.structuredContent() == null) {
                return unknown(decision, actor, clock, receipt,
                        "Vérificateur indisponible ou preuve structurée absente");
            }
            JsonNode evidence = JSON.valueToTree(result.structuredContent());
            if (!evidence.isObject()) {
                return unknown(decision, actor, clock, receipt, "Preuve structurée invalide");
            }
            if (StringUtils.hasText(verifier.measuredPointer())) {
                JsonNode measured = evidence.at(pointer(verifier.measuredPointer()));
                if (!measured.isBoolean() || !measured.booleanValue()) {
                    return unknown(decision, actor, clock, receipt, "Postcondition non mesurée");
                }
            }
            // An explicitly incomplete diagnostic cannot establish success even if a field matches.
            // KafkaExplorer ne sérialise pas `complete` (méthode de son record Coverage) : seul
            // `EXHAUSTED` l'établit, et un drapeau présent doit valoir `true`.
            JsonNode coverage = evidence.path("coverage");
            if (!coverage.isMissingNode() && (!coverage.isObject()
                    || (coverage.has("complete") && !coverage.path("complete").booleanValue())
                    || !"EXHAUSTED".equals(coverage.path("stopReason").asText())
                    || (!coverage.path("topicsNotReached").isMissingNode()
                        && (!coverage.path("topicsNotReached").isArray()
                            || !coverage.path("topicsNotReached").isEmpty()))
                    || (!coverage.path("notReached").isMissingNode()
                        && (!coverage.path("notReached").isArray()
                            || !coverage.path("notReached").isEmpty())))) {
                return unknown(decision, actor, clock, receipt, "Couverture de la preuve incomplète");
            }
            JsonNode observedAt = evidence.at(timestampPointer);
            if (!observedAt.isTextual()) {
                return unknown(decision, actor, clock, receipt, "Date de mesure absente");
            }
            Instant measuredAt = Instant.parse(observedAt.textValue());
            Instant now = clock.instant();
            if (measuredAt.isBefore(actionStarted) || measuredAt.isBefore(now.minus(verifier.maxAge()))
                    || measuredAt.isAfter(now)) {
                return unknown(decision, actor, clock, receipt, "Preuve périmée ou date incohérente");
            }
            JsonNode actual = evidence.at(resultPointer);
            if (actual.isMissingNode() || actual.isNull() || !actual.isValueNode()) {
                return unknown(decision, actor, clock, receipt, "Valeur de postcondition absente");
            }
            boolean confirmed = actual.isNumber() && expected.isNumber()
                    ? actual.decimalValue().compareTo(expected.decimalValue()) == 0 : actual.equals(expected);
            String proof = "Vérification %s via %s/%s : %s = %s (attendu %s), mesuré à %s"
                    .formatted(confirmed ? "confirmée" : "échouée", verifier.connection(), verifier.tool(),
                            verifier.resultPointer(), bounded(actual.toString()), bounded(expected.toString()), measuredAt);
            return outcome(decision, confirmed ? DecisionStatus.VERIFIED : DecisionStatus.VERIFICATION_FAILED,
                    actor, clock, receipt, proof);
        }
        catch (RuntimeException ex) {
            // The action has already been accepted: verification errors must never mark it retryable.
            return unknown(decision, actor, clock, receipt,
                    "Vérification indéterminée : " + ex.getClass().getSimpleName());
        }
    }

    /**
     * Relevé de référence avant l'action ({@link VerificationBinding#readBeforeAction()}). Son résultat
     * n'est pas lu : il ne prouve rien, il laisse au serveur de mesure un point de départ récent. Une
     * panne ici n'empêche pas l'action — la vérification d'après dira alors « non mesuré », ce qui est
     * exact. Seuls un vérificateur distinct, en lecture seule et autorisé sont appelés, comme après.
     *
     * @return le motif pour lequel aucun relevé n'a été pris, vide s'il l'a été
     */
    static Optional<String> readBeforeAction(Decision decision, ActionBinding action, Instant at,
                                             McpToolCatalog tools) {
        VerificationBinding verifier = action.verification();
        if (verifier == null || !verifier.readBeforeAction()) {
            return Optional.empty();
        }
        if (!StringUtils.hasText(verifier.connection()) || !StringUtils.hasText(verifier.tool())
                || (verifier.connection().equals(action.connection()) && verifier.tool().equals(action.tool()))
                || !tools.isReadOnly(verifier.connection(), verifier.tool())
                || !tools.isToolAllowed(verifier.connection(), verifier.tool())) {
            return Optional.of("Relevé de référence omis : vérificateur distinct en lecture seule non autorisé");
        }
        Map<String, Object> arguments = new HashMap<>(verifier.arguments());
        if (verifier.actionStartedArgument() != null) {
            arguments.put(verifier.actionStartedArgument(), at.toString());
        }
        arguments.put("processId", decision.processId());
        arguments.put("decisionId", decision.id());
        try {
            McpToolResult result = tools.call(verifier.connection(), verifier.tool(), arguments);
            return result == null || result.error()
                    ? Optional.of("Relevé de référence en échec") : Optional.empty();
        }
        catch (RuntimeException ex) {
            return Optional.of("Relevé de référence en échec : " + ex.getClass().getSimpleName());
        }
    }

    private static JsonPointer pointer(String value) {
        if (!StringUtils.hasText(value) || !value.startsWith("/")) {
            throw new IllegalArgumentException("Un pointeur JSON explicite est requis");
        }
        return JsonPointer.compile(value);
    }

    private static String bounded(String value) {
        return value.length() > 256 ? value.substring(0, 256) + "…" : value;
    }

    private static Decision unknown(Decision decision, String actor, Clock clock, String receipt, String reason) {
        return outcome(decision, DecisionStatus.VERIFICATION_UNKNOWN, actor, clock, receipt, reason);
    }

    private static Decision outcome(Decision decision, DecisionStatus status, String actor, Clock clock,
                                    String receipt, String proof) {
        return decision.resolvedAs(status, receipt + "\n" + proof, actor, clock.instant());
    }
}
