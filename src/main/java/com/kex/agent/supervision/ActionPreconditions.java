// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import org.springframework.util.StringUtils;

/**
 * Évalue les {@link PreconditionBinding} déclarées sur un {@link ActionBinding} avant tout effet de
 * bord. Une précondition illisible, non mesurée, ou portée par un outil non lecture seule bloque
 * l'exécution (fail-closed).
 */
final class ActionPreconditions {

    private static final ObjectMapper JSON = new ObjectMapper();

    private ActionPreconditions() { }

    static Optional<String> checkAll(Decision decision, ActionBinding binding, McpToolCatalog tools) {
        if (binding == null || binding.preconditions().isEmpty()) {
            return Optional.empty();
        }
        for (PreconditionBinding pre : binding.preconditions()) {
            Optional<String> failure = check(decision, pre, tools);
            if (failure.isPresent()) {
                return failure;
            }
        }
        return Optional.empty();
    }

    private static Optional<String> check(Decision decision, PreconditionBinding pre, McpToolCatalog tools) {
        String label = StringUtils.hasText(pre.description()) ? pre.description() : pre.tool() + " " + pre.resultPointer();
        if (!StringUtils.hasText(pre.connection()) || !StringUtils.hasText(pre.tool())
                || !tools.isReadOnly(pre.connection(), pre.tool())
                || !tools.isToolAllowed(pre.connection(), pre.tool())) {
            return Optional.of("Précondition refusée (" + label + ") : outil lecture seule non autorisé");
        }
        Map<String, Object> args = new HashMap<>(pre.arguments());
        args.putIfAbsent("processId", decision.processId());
        McpToolResult result = tools.call(pre.connection(), pre.tool(), args);
        if (result == null || result.error() || result.structuredContent() == null) {
            return Optional.of("Précondition non vérifiable (" + label + ") : preuve structurée absente");
        }
        JsonNode root = JSON.valueToTree(result.structuredContent());
        if (!root.isObject()) {
            return Optional.of("Précondition non vérifiable (" + label + ") : réponse non structurée");
        }
        if (StringUtils.hasText(pre.measuredPointer())) {
            JsonNode measured = root.at(JsonPointer.compile(pre.measuredPointer()));
            if (!measured.isBoolean() || !measured.booleanValue()) {
                return Optional.of("Précondition non mesurée (" + label + ")");
            }
        }
        JsonNode actual = root.at(JsonPointer.compile(pre.resultPointer()));
        JsonNode expected = StringUtils.hasText(pre.comparePointer())
                ? root.at(JsonPointer.compile(pre.comparePointer()))
                : JSON.valueToTree(pre.expectedValue());
        if (actual.isMissingNode() || !actual.isValueNode() || expected == null || expected.isMissingNode() || !expected.isValueNode()) {
            return Optional.of("Précondition incomplète (" + label + ") : valeur absente");
        }
        if (!matches(actual, expected, pre.operator())) {
            return Optional.of("Précondition non satisfaite (" + label + ") : observé "
                    + actual.asText() + ", attendu " + pre.operator() + " " + expected.asText());
        }
        return Optional.empty();
    }

    private static boolean matches(JsonNode actual, JsonNode expected, PreconditionBinding.Operator op) {
        if (op == PreconditionBinding.Operator.EQ) {
            if (actual.isNumber() && expected.isNumber()) {
                return actual.decimalValue().compareTo(expected.decimalValue()) == 0;
            }
            return actual.asText().equals(expected.asText());
        }
        if (!actual.isNumber() || !expected.isNumber()) {
            return false;
        }
        BigDecimal a = actual.decimalValue();
        BigDecimal b = expected.decimalValue();
        int cmp = a.compareTo(b);
        return switch (op) {
            case LT -> cmp < 0;
            case LTE -> cmp <= 0;
            case GT -> cmp > 0;
            case GTE -> cmp >= 0;
            default -> false;
        };
    }
}
