// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStructuredAnswer;
import com.kex.agent.config.RoutingDecision;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Assistant Flink SQL gouverné (Lot B d'ADR-P4) : route les générations vers le profil {@code SQL}
 * sans exposer aucun outil au modèle pendant la rédaction, puis exécute côté serveur une boucle
 * bornée de validation en lecture seule (au plus deux corrections) via l'outil MCP configuré.
 */
@Service
public class KafkaSqlAssistService {

    static final int MAX_ATTEMPTS = 3;
    static final String STATUS_VALID = "VALID";
    static final String STATUS_INVALID = "INVALID";
    static final String STATUS_UNAVAILABLE = "UNAVAILABLE";

    private static final Logger log = LoggerFactory.getLogger(KafkaSqlAssistService.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, Object> SQL_ASSIST_SCHEMA = buildSchema();

    private final AgentService agent;
    private final McpToolCatalog toolCatalog;
    private final KafkaProperties properties;

    public KafkaSqlAssistService(AgentService agent, McpToolCatalog toolCatalog, KafkaProperties properties) {
        this.agent = agent;
        this.toolCatalog = toolCatalog;
        this.properties = properties;
    }

    public KafkaSqlAssistResponse assist(String owner, KafkaSqlAssistRequest request) {
        String dialect = request.effectiveDialect();
        String conversationId = request.conversationId();
        String sql = "";
        String explanation = "";
        List<String> uncertainties = List.of();
        RoutingDecision routing = null;
        ValidationVerdict verdict = new ValidationVerdict(false, STATUS_UNAVAILABLE,
                "Aucun outil MCP de validation SQL configuré (kex.agent.kafka.sql-validate-tool)");
        int attempts = 0;

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            attempts = attempt;
            String prompt = attempt == 1
                    ? initialPrompt(dialect, request.question(), request.catalogContext())
                    : correctionPrompt(dialect, request.question(), request.catalogContext(), sql, verdict.output());
            // Zéro outil exposé au modèle : le LLM rédige le SQL structuré et ses incertitudes sans
            // jamais pouvoir déclencher de DDL/DML ni contourner la gouvernance.
            AgentStructuredAnswer answer = agent.askStructuredReadOnlyForTask(
                    owner, conversationId, prompt, SQL_ASSIST_SCHEMA, "SQL", Set.of());
            conversationId = answer.conversationId();
            routing = answer.routing();
            Map<String, Object> body = answer.content() == null ? Map.of() : answer.content();
            sql = text(body.get("sql"));
            explanation = text(body.get("explanation"));
            uncertainties = stringList(body.get("uncertainties"));

            verdict = validate(sql, dialect);
            if (!STATUS_INVALID.equals(verdict.status())) {
                break;
            }
        }

        String nextAction = verdict.validated()
                ? "Relire la requête validée puis l'exécuter manuellement dans Kafka SQL Explorer."
                : "Valider la syntaxe et les schémas manuellement avant toute exécution dans Kafka SQL Explorer.";
        return new KafkaSqlAssistResponse(
                conversationId, dialect, sql, explanation, verdict.validated(),
                verdict.status(), verdict.output(), attempts, uncertainties, nextAction, routing);
    }

    private ValidationVerdict validate(String sql, String dialect) {
        if (!StringUtils.hasText(properties.connection()) || !StringUtils.hasText(properties.sqlValidateTool())) {
            return new ValidationVerdict(false, STATUS_UNAVAILABLE,
                    "Aucun outil MCP de validation SQL configuré (kex.agent.kafka.sql-validate-tool)");
        }
        if (!StringUtils.hasText(sql)) {
            return new ValidationVerdict(false, STATUS_INVALID, "Aucune requête SQL produite par le modèle");
        }
        McpToolResult result;
        try {
            result = toolCatalog.call(properties.connection(), properties.sqlValidateTool(),
                    Map.of("sql", sql, "dialect", dialect));
        }
        catch (RuntimeException ex) {
            log.warn("Validation SQL via {} sur {} indisponible : {}",
                    properties.sqlValidateTool(), properties.connection(), ex.getMessage());
            return new ValidationVerdict(false, STATUS_UNAVAILABLE,
                    "Outil de validation SQL indisponible : " + ex.getMessage());
        }
        Map<String, Object> payload = payload(result);
        if (result.error()) {
            String reason = extractMessage(payload, String.join(" ", result.content()));
            return new ValidationVerdict(false, STATUS_INVALID, reason);
        }
        if (payload == null) {
            return new ValidationVerdict(false, STATUS_UNAVAILABLE,
                    "Réponse du validateur SQL illisible (validateur absent ou format inattendu)");
        }
        Map<String, Object> data = dataMap(payload);
        Object validRaw = data.get("valid");
        if (!(validRaw instanceof Boolean valid)) {
            return new ValidationVerdict(false, STATUS_UNAVAILABLE,
                    "Le validateur SQL n'a pas fourni de verdict booléen explicite");
        }
        if (valid) {
            String msg = extractMessage(data, "Requête validée en lecture seule.");
            return new ValidationVerdict(true, STATUS_VALID, msg);
        }
        String errorMessage = extractMessage(data, "Requête SQL invalide selon le validateur.");
        return new ValidationVerdict(false, STATUS_INVALID, errorMessage);
    }

    private record ValidationVerdict(boolean validated, String status, String output) {
    }

    private static String initialPrompt(String dialect, String question, String catalogContext) {
        StringBuilder sb = new StringBuilder();
        sb.append("Génère une requête ").append(dialect)
                .append(" en lecture seule (sans DDL ni DML destructif) pour répondre au besoin suivant.\n")
                .append("Si des informations de catalogue manquent (nom de table, colonne, watermark, fuseau), ")
                .append("liste-les explicitement dans `uncertainties` au lieu d'inventer.\n\n")
                .append("Demande : ").append(question);
        if (StringUtils.hasText(catalogContext)) {
            sb.append("\n\nContexte catalogue disponible :\n").append(catalogContext);
        }
        return sb.toString();
    }

    private static String correctionPrompt(String dialect, String question, String catalogContext,
                                           String previousSql, String validationError) {
        StringBuilder sb = new StringBuilder();
        sb.append("La requête ").append(dialect)
                .append(" précédente a échoué à la validation. Corrige-la en restant strictement en lecture seule.\n\n")
                .append("Demande initiale : ").append(question).append("\n");
        if (StringUtils.hasText(catalogContext)) {
            sb.append("Contexte catalogue :\n").append(catalogContext).append("\n");
        }
        sb.append("SQL précédent :\n").append(previousSql).append("\n\n")
                .append("Erreur du validateur :\n").append(validationError);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> dataMap(Map<String, Object> payload) {
        if (payload.get("data") instanceof Map<?, ?> nested) {
            return (Map<String, Object>) nested;
        }
        return payload;
    }

    private static Map<String, Object> payload(McpToolResult result) {
        if (result == null) {
            return null;
        }
        if (result.structuredContent() instanceof Map<?, ?> structured) {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) structured;
            return map;
        }
        for (String block : result.content()) {
            try {
                if (JSON.readTree(block).isObject()) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> map = JSON.readValue(block, Map.class);
                    return map;
                }
            }
            catch (JsonProcessingException ex) {
                // Un bloc texte non JSON est ignoré au profit d'un éventuel bloc structuré suivant.
            }
        }
        return null;
    }

    private static String extractMessage(Map<String, Object> payload, String fallback) {
        if (payload != null) {
            for (String key : List.of("error", "message", "summary", "detail")) {
                String candidate = text(payload.get(key));
                if (!candidate.isEmpty()) {
                    return candidate;
                }
            }
        }
        return StringUtils.hasText(fallback) ? fallback.strip() : "";
    }

    private static String text(Object value) {
        return value instanceof String s && !s.isBlank() ? s.strip() : "";
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            String s = text(item);
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return List.copyOf(out);
    }

    private static Map<String, Object> buildSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("sql", Map.of("type", "string", "description", "Requête SQL complète en lecture seule"));
        properties.put("explanation", Map.of("type", "string", "description", "Explication concise de la logique SQL"));
        properties.put("uncertainties", Map.of(
                "type", "array",
                "items", Map.of("type", "string"),
                "description", "Hypothèses ou éléments de schéma non vérifiés"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("additionalProperties", false);
        schema.put("properties", properties);
        schema.put("required", List.of("sql", "explanation", "uncertainties"));
        return schema;
    }
}
