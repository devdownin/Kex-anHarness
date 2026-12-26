// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.kex.agent.agent.TaskToolPolicy;
import com.kex.agent.agent.ToolCallRecorder;
import com.kex.agent.memory.MemoryIdentity;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * Outils locaux de mémoire (ADR-03 : outils du harnais, pas d'un serveur MCP), sous les noms du
 * catalogue SRE ({@code memory.search_similar_incidents}, {@code memory.get_validated_runbook}) aux
 * séparateurs près, que les fournisseurs refusent. Lecture seule, dans le locataire de l'appelant —
 * l'identité vient du contexte, jamais d'un argument du modèle.
 *
 * <p>Leur réponse a la forme de l'enveloppe du §5.5 et se déclare documentaire : elle oriente, elle
 * ne prouve pas, et {@code documentary-tools} l'exclut de tout score.
 */
public class InvestigationMemoryTools {

    public static final String SEARCH = "memory_search_similar_incidents";
    public static final String RUNBOOK = "memory_get_validated_runbook";
    public static final String TOPOLOGY = "memory_get_topology";

    private final EpisodicMemory episodic;
    private final ProceduralMemory procedural;
    private final SemanticMemory semantic;
    private final Clock clock;

    public InvestigationMemoryTools(EpisodicMemory episodic, ProceduralMemory procedural, SemanticMemory semantic,
                                    Clock clock) {
        this.episodic = episodic;
        this.procedural = procedural;
        this.semantic = semantic;
        this.clock = clock;
    }

    @Tool(name = SEARCH, description = "Retrouve les incidents déjà résolus et vérifiés de ce périmètre qui "
            + "ressemblent à l'alerte en cours : même alerte, mêmes labels, mêmes symptômes. Un incident passé "
            + "oriente la collecte ; il ne prouve rien sur l'incident en cours.")
    public Map<String, Object> searchSimilarIncidents(
            @ToolParam(required = false, description = "Nom de l'alerte, par exemple KafkaConsumerLagHigh") String alertName,
            @ToolParam(required = false, description = "Service concerné") String service,
            @ToolParam(required = false, description = "Topic Kafka concerné") String topic,
            @ToolParam(required = false, description = "Groupe de consommateurs concerné") String consumerGroup,
            @ToolParam(required = false, description = "Symptômes en quelques mots") String query,
            ToolContext toolContext) {
        TaskToolPolicy.check(SEARCH, toolContext);
        return ToolCallRecorder.timed(toolContext, SEARCH, () -> {
            Map<String, String> scope = new LinkedHashMap<>();
            if (service != null && !service.isBlank()) scope.put("service", service.strip());
            if (topic != null && !topic.isBlank()) scope.put("topic", topic.strip());
            if (consumerGroup != null && !consumerGroup.isBlank()) scope.put("consumer_group", consumerGroup.strip());
            String tenant = MemoryIdentity.from(toolContext);
            TopologyGraph graph = semantic == null ? TopologyGraph.EMPTY : semantic.graph();
            var matches = (graph.isEmpty() && !episodic.hasEmbeddings())
                    ? episodic.search(tenant, alertName, scope, query, 5)
                    : episodic.searchHybrid(tenant, alertName, scope, query, graph, 5);
            List<Map<String, Object>> data = matches.stream().map(match -> {
                Map<String, Object> row = new LinkedHashMap<>();
                IncidentRecord incident = match.incident();
                row.put("incident_id", incident.incidentId());
                row.put("closed_at", incident.closedAt().toString());
                row.put("similarity", match.similarity());
                row.put("why", match.reasons());
                row.put("alert_name", incident.alertName());
                row.put("symptoms", incident.symptoms());
                row.put("root_cause", incident.rootCause());
                row.put("evidence_tools", incident.evidenceTools());
                row.put("runbook_id", incident.runbookId());
                return row;
            }).toList();
            return envelope(data.isEmpty() ? "NOT_FOUND" : "SUCCESS", Map.of("incidents", data));
        });
    }

    @Tool(name = RUNBOOK, description = "Lit un runbook validé par un humain, par son identifiant (par exemple "
            + "celui d'un incident passé) ou par quelques mots. Un document non validé n'est jamais rendu.")
    public Map<String, Object> getValidatedRunbook(
            @ToolParam(required = false, description = "Identifiant du runbook, par exemple RB-DB-LOCK-01") String runbookId,
            @ToolParam(required = false, description = "Mots-clés, si l'identifiant n'est pas connu") String query,
            ToolContext toolContext) {
        TaskToolPolicy.check(RUNBOOK, toolContext);
        return ToolCallRecorder.timed(toolContext, RUNBOOK, () -> procedural.find(MemoryIdentity.from(toolContext), runbookId, query)
                .map(runbook -> {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("runbook_id", runbook.runbookId());
                    data.put("title", runbook.title());
                    data.put("validated_by", runbook.reviewedBy());
                    data.put("validated_at", runbook.reviewedAt() == null ? null : runbook.reviewedAt().toString());
                    data.put("content", runbook.markdown());
                    return envelope("SUCCESS", data);
                }).orElseGet(() -> envelope("NOT_FOUND", Map.of("runbook_id", runbookId == null ? "" : runbookId))));
    }

    @Tool(name = TOPOLOGY, description = "Topologie d'un topic ou d'un service : partitions, producteurs, "
            + "groupes de consommateurs et leur verdict de lag, services consommateurs et leurs dépendances aval. "
            + "Chaque élément dit s'il est déclaré, observé sur le broker, ou les deux ; ce qui n'a pas pu être "
            + "observé est nommé, jamais compté comme zéro.")
    public Map<String, Object> getTopology(
            @ToolParam(required = false, description = "Cluster Kafka, à titre indicatif") String cluster,
            @ToolParam(required = false, description = "Topic dont on veut les producteurs et consommateurs") String topic,
            @ToolParam(required = false, description = "Service dont on veut les dépendances directes") String service,
            ToolContext toolContext) {
        TaskToolPolicy.check(TOPOLOGY, toolContext);
        return ToolCallRecorder.timed(toolContext, TOPOLOGY, () -> {
            Map<String, Object> data = new LinkedHashMap<>();
            if (cluster != null && !cluster.isBlank()) data.put("cluster", cluster.strip());
            if (topic != null && !topic.isBlank()) data.putAll(semantic.topic(topic.strip()));
            if (service != null && !service.isBlank()) {
                Map<String, Object> view = semantic.service(service.strip());
                data.put("service_view", view == null ? Map.of("service", service.strip(), "origin", "non déclaré") : view);
            }
            if (topic == null && service == null) return envelope("NOT_FOUND", data, "kex-semantic-memory", false);
            return envelope("SUCCESS", data, "kex-semantic-memory", false);
        });
    }

    private Map<String, Object> envelope(String status, Map<String, Object> data) {
        return envelope(status, data, "kex-memory", true);
    }

    /**
     * La topologie n'est pas documentaire : elle vient de sources déterministes (déclaration de
     * l'exploitant, broker). Un souvenir ou un runbook, si.
     */
    private Map<String, Object> envelope(String status, Map<String, Object> data, String source, boolean documentary) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", status);
        result.put("provenance", Map.of("source", source, "executed_at", clock.instant().toString(),
                "risk_level", "N0", "documentary", documentary));
        result.put("coverage", Map.of("stop_reason", "EXHAUSTED"));
        if (documentary) result.put("note", "Mémoire : oriente la collecte, ne prouve pas l'incident en cours.");
        result.put("data", data);
        return result;
    }
}
