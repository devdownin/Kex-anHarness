// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.requirement;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.TreeMap;
import java.util.function.UnaryOperator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.manifest.ManifestStore;
import com.kex.agent.manifest.ReceivedManifest;
import com.kex.agent.proposal.ProposalService;
import com.kex.agent.proposal.SupervisionProposal;
import com.kex.agent.requirement.RequirementReading.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Confronte à Prometheus les ENF {@code data_source: prometheus} de chaque composant. Seul un contrat
 * qu'un humain a approuvé est lu ({@link #inForce()}). Le verdict est calculé ici, sans modèle ;
 * {@code alerts} le suit d'un contrôle à l'autre, ou le rend tel quel quand l'alerte est éteinte.
 */
public class RequirementService {

    private static final Logger log = LoggerFactory.getLogger(RequirementService.class);

    private final ProposalService proposals;
    private final ManifestStore manifests;
    private final PrometheusClient prometheus;
    private final PrometheusProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final UnaryOperator<List<RequirementReading>> alerts;
    private volatile List<RequirementReading> readings = List.of();

    public RequirementService(ProposalService proposals, ManifestStore manifests, PrometheusClient prometheus,
                              PrometheusProperties properties, ObjectMapper objectMapper, Clock clock,
                              UnaryOperator<List<RequirementReading>> alerts) {
        if (properties.environment() == null || properties.environment().isBlank()) {
            throw new IllegalStateException("kex.agent.argos.prometheus.environment est obligatoire : il choisit les ENF"
                    + " applicables, et ne se devine pas");
        }
        this.proposals = proposals;
        this.manifests = manifests;
        this.prometheus = prometheus;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.alerts = alerts;
    }

    /** Les verdicts du dernier contrôle, par composant puis par exigence. */
    public List<RequirementReading> readings() {
        return readings;
    }

    public synchronized List<RequirementReading> check() {
        Map<String, RequirementReading> previous = new HashMap<>();
        readings.forEach(r -> previous.put(key(r.componentId(), r.nfrId()), r));
        List<RequirementReading> next = new ArrayList<>();
        for (SupervisionProposal proposal : inForce()) {
            try {
                for (JsonNode nfr : manifest(proposal).path("nfrs")) {
                    if (text(nfr, "id") != null && RequirementQuery.SOURCE.equals(text(nfr, "data_source")) && applies(nfr)) {
                        next.add(read(proposal, nfr, previous.get(key(proposal.componentId(), text(nfr, "id")))));
                    }
                }
            } catch (IllegalStateException e) {
                log.warn("ARGOS : exigences de {} non contrôlées : {}", proposal.componentId(), e.getMessage());
            }
        }
        next.sort(Comparator.comparing(RequirementReading::componentId).thenComparing(RequirementReading::nfrId));
        readings = List.copyOf(alerts.apply(next));
        return readings;
    }

    /**
     * Le dernier contrat approuvé de chaque composant. Un contrat approuvé puis remplacé par un manifeste
     * encore à valider ({@code SUPERSEDED}) reste celui qu'on contrôle : sinon chaque merge éteindrait
     * la supervision du composant jusqu'à la prochaine validation.
     */
    List<SupervisionProposal> inForce() {
        Map<String, SupervisionProposal> latest = new TreeMap<>();
        for (SupervisionProposal proposal : proposals.list(null)) {
            if (proposal.approvedBy() != null) {
                latest.merge(proposal.componentId(), proposal,
                        (a, b) -> b.proposedAt().isAfter(a.proposedAt()) ? b : a);
            }
        }
        return List.copyOf(latest.values());
    }

    private RequirementReading read(SupervisionProposal proposal, JsonNode nfr, RequirementReading previous) {
        RequirementQuery query = RequirementQuery.of(proposal.componentId(), nfr, properties);
        Verdict verdict = verdict(query, nfr);
        Instant now = clock.instant();
        boolean same = previous != null && previous.status() == verdict.status();
        JsonNode threshold = nfr.path("threshold");
        RequirementReading reading = new RequirementReading(proposal.componentId(), proposal.commit(), text(nfr, "id"),
                text(nfr, "metric"), text(nfr, "aggregation"), text(nfr, "window"), text(nfr, "unit"),
                text(threshold, "comparator"), threshold.path("value").isNumber() ? threshold.path("value").doubleValue() : null,
                text(nfr, "criticality"), verdict.status(), verdict.value(), verdict.reason(), query.promql(),
                same ? previous.since() : now, now, null);
        if (!same && verdict.status() == Status.BREACHED) {
            log.warn("ARGOS : exigence {} de {} non tenue : {} {} (seuil {} {})", reading.nfrId(), reading.componentId(),
                    reading.value(), reading.unit(), reading.comparator(), reading.threshold());
        }
        return reading;
    }

    private record Verdict(Status status, Double value, String reason) {
    }

    private Verdict verdict(RequirementQuery query, JsonNode nfr) {
        if (query.refusal() != null) {
            return new Verdict(Status.UNSUPPORTED, null, query.refusal());
        }
        JsonNode threshold = nfr.path("threshold");
        String comparator = text(threshold, "comparator");
        if (!threshold.path("value").isNumber() || comparator == null || !List.of("lt", "lte", "gt", "gte").contains(comparator)) {
            return new Verdict(Status.UNSUPPORTED, null, "seuil illisible");
        }
        JsonNode coverage = nfr.path("min_coverage");
        if (coverage.path("min_keys").isNumber()) {
            return new Verdict(Status.UNSUPPORTED, null, "min_coverage.min_keys ne se vérifie pas dans Prometheus");
        }
        boolean floor = coverage.path("min_messages").isNumber();
        if (floor && query.samples() == null) {
            return new Verdict(Status.UNSUPPORTED, null, "min_coverage.min_messages est sans objet pour " + text(nfr, "metric"));
        }
        try {
            OptionalDouble measured = prometheus.query(query.promql());
            if (measured.isEmpty()) {
                return new Verdict(Status.INCONCLUSIVE, null, "aucune mesure : " + query.hint());
            }
            double value = measured.getAsDouble() * query.scale();
            if (floor) {
                double samples = prometheus.query(query.samples()).orElse(0);
                double minimum = coverage.path("min_messages").doubleValue();
                if (samples < minimum) {
                    return new Verdict(Status.INCONCLUSIVE, value, "environ " + Math.round(samples)
                            + " événement(s) sur la fenêtre, sous le plancher de " + Math.round(minimum));
                }
            }
            double limit = threshold.path("value").doubleValue();
            boolean held = switch (comparator) {
                case "lt" -> value < limit;
                case "lte" -> value <= limit;
                case "gt" -> value > limit;
                default -> value >= limit;
            };
            return new Verdict(held ? Status.CONFORM : Status.BREACHED, value, null);
        } catch (PrometheusClient.Unavailable e) {
            return new Verdict(Status.UNKNOWN, null, e.getMessage());
        }
    }

    private JsonNode manifest(SupervisionProposal proposal) {
        Optional<ReceivedManifest> manifest = manifests.find(proposal.componentId(), proposal.commit());
        try {
            return objectMapper.readTree(manifest.orElseThrow(() -> new IllegalStateException("manifeste "
                    + proposal.commit() + " introuvable")).document());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("manifeste " + proposal.commit() + " illisible", e);
        }
    }

    private boolean applies(JsonNode nfr) {
        JsonNode environments = nfr.path("applies_to");
        if (!environments.isArray() || environments.isEmpty()) {
            return true;
        }
        for (JsonNode environment : environments) {
            if (properties.environment().equals(environment.asText())) {
                return true;
            }
        }
        return false;
    }

    private static String key(String componentId, String nfrId) {
        return componentId + "/" + nfrId;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() && !value.textValue().isBlank() ? value.textValue() : null;
    }
}
