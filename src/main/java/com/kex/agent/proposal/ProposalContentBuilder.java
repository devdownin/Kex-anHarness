// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import com.fasterxml.jackson.databind.JsonNode;
import com.kex.agent.architecture.ArchitectureSnapshot;
import com.kex.agent.architecture.Incompatibility;
import com.kex.agent.proposal.ProposalContent.MetricProposal;
import com.kex.agent.proposal.ProposalContent.ProcessProposal;
import com.kex.agent.proposal.ProposalContent.Step;

/**
 * Traduit un manifeste en contenu de proposition. Recopie, ne devine pas : une clé métier sur
 * laquelle les liens d'un processus ne s'accordent pas reste {@code null}, plutôt que d'en choisir une.
 */
final class ProposalContentBuilder {

    private ProposalContentBuilder() {
    }

    static ProposalContent build(String componentId, JsonNode manifest, ArchitectureSnapshot snapshot) {
        Map<String, List<JsonNode>> links = new TreeMap<>();
        for (JsonNode link : manifest.path("flow_links")) {
            String process = text(link, "process_id");
            if (process != null) {
                links.computeIfAbsent(process, p -> new ArrayList<>()).add(link);
            }
        }
        List<ProcessProposal> processes = new ArrayList<>();
        links.forEach((process, processLinks) -> {
            List<Step> steps = new ArrayList<>();
            Set<String> topics = new TreeSet<>();
            Set<String> keys = new TreeSet<>();
            for (JsonNode link : processLinks) {
                JsonNode order = link.get("step_order");
                steps.add(new Step(text(link, "step_name"), order != null && order.canConvertToInt() ? order.intValue() : null,
                        text(link, "input_topic"), text(link, "output_topic")));
                addIfPresent(topics, text(link, "input_topic"));
                addIfPresent(topics, text(link, "output_topic"));
                addIfPresent(keys, text(link, "business_key_path"));
            }
            steps.sort((a, b) -> a.order() == null || b.order() == null
                    ? (a.order() == null ? (b.order() == null ? 0 : 1) : -1) : Integer.compare(a.order(), b.order()));
            Set<String> groups = new TreeSet<>();
            for (JsonNode consumed : manifest.path("kafka").path("consumes")) {
                if (topics.contains(text(consumed, "logical_topic"))) {
                    addIfPresent(groups, text(consumed, "consumer_group"));
                }
            }
            processes.add(new ProcessProposal(process, List.copyOf(steps), List.copyOf(topics), List.copyOf(groups),
                    keys.size() == 1 ? keys.iterator().next() : null));
        });

        List<MetricProposal> metrics = new ArrayList<>();
        List<String> unsupervised = new ArrayList<>();
        for (JsonNode nfr : manifest.path("nfrs")) {
            String id = text(nfr, "id");
            String source = text(nfr, "data_source");
            if (source == null) {
                addIfPresent(unsupervised, id);
                continue;
            }
            JsonNode threshold = nfr.path("threshold");
            List<String> appliesTo = new ArrayList<>();
            nfr.path("applies_to").forEach(env -> addIfPresent(appliesTo, env.isTextual() ? env.textValue() : null));
            metrics.add(new MetricProposal(id, text(nfr, "metric"), text(nfr, "unit"), text(nfr, "aggregation"),
                    text(nfr, "window"), text(threshold, "comparator"),
                    threshold.path("value").isNumber() ? threshold.path("value").doubleValue() : null,
                    text(nfr, "criticality"), source, List.copyOf(appliesTo)));
        }

        List<Incompatibility> touching = snapshot == null ? List.of() : snapshot.incompatibilities().stream()
                .filter(i -> i.components().contains(componentId)).toList();
        return new ProposalContent(List.copyOf(processes), List.copyOf(metrics), List.copyOf(unsupervised), touching);
    }

    private static void addIfPresent(java.util.Collection<String> target, String value) {
        if (value != null) {
            target.add(value);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isTextual() && !value.textValue().isBlank() ? value.textValue() : null;
    }
}
