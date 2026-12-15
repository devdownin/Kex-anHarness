// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architecture;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.architecture.ArchitectureSnapshot.Consumer;
import com.kex.agent.architecture.ArchitectureSnapshot.ManifestRef;
import com.kex.agent.architecture.ArchitectureSnapshot.Producer;
import com.kex.agent.architecture.ArchitectureSnapshot.TopicNode;
import com.kex.agent.architecture.Incompatibility.Kind;
import com.kex.agent.architecture.Incompatibility.Severity;
import com.kex.agent.manifest.ReceivedManifest;

/**
 * Assemble le graphe attendu et en relève les incompatibilités. Pur : il ne lit que les manifestes
 * qu'on lui passe, et le même ensemble rend le même résultat dans le même ordre — un instantané se
 * compare à un autre ligne à ligne.
 *
 * <p>Les topics sont les topics <em>logiques</em> des manifestes : la correspondance avec les noms
 * physiques par environnement ({@code environments}) relève de la conformité, pas de l'architecture.
 */
final class ArchitectureAssembler {

    private final ObjectMapper objectMapper;

    ArchitectureAssembler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    ArchitectureSnapshot assemble(List<ReceivedManifest> manifests, Instant takenAt) {
        List<ReceivedManifest> sorted = manifests.stream()
                .sorted(Comparator.comparing(ReceivedManifest::componentId)).toList();
        Map<String, List<Producer>> producers = new TreeMap<>();
        Map<String, List<Consumer>> consumers = new TreeMap<>();
        Map<String, Map<Integer, Set<String>>> steps = new TreeMap<>();
        Map<String, Set<String>> stepOwners = new TreeMap<>();
        for (ReceivedManifest manifest : sorted) {
            JsonNode document = read(manifest);
            String component = manifest.componentId();
            for (JsonNode produced : document.path("kafka").path("produces")) {
                String topic = text(produced, "logical_topic");
                if (topic != null) {
                    producers.computeIfAbsent(topic, t -> new ArrayList<>())
                            .add(new Producer(component, text(produced, "event_type")));
                }
            }
            for (JsonNode consumed : document.path("kafka").path("consumes")) {
                String topic = text(consumed, "logical_topic");
                if (topic != null) {
                    consumers.computeIfAbsent(topic, t -> new ArrayList<>()).add(new Consumer(component,
                            text(consumed, "consumer_group"), text(consumed, "event_type")));
                }
            }
            for (JsonNode link : document.path("flow_links")) {
                String process = text(link, "process_id");
                String step = text(link, "step_name");
                JsonNode order = link.get("step_order");
                if (process != null && step != null && order != null && order.canConvertToInt()) {
                    steps.computeIfAbsent(process, p -> new TreeMap<>())
                            .computeIfAbsent(order.intValue(), o -> new TreeSet<>()).add(step);
                    stepOwners.computeIfAbsent(process + "#" + order.intValue() + "#" + step, k -> new TreeSet<>())
                            .add(component);
                }
            }
        }

        Set<String> topicNames = new TreeSet<>(producers.keySet());
        topicNames.addAll(consumers.keySet());
        List<TopicNode> topics = new ArrayList<>();
        List<Incompatibility> found = new ArrayList<>();
        for (String topic : topicNames) {
            List<Producer> p = producers.getOrDefault(topic, List.of());
            List<Consumer> c = consumers.getOrDefault(topic, List.of());
            topics.add(new TopicNode(topic, List.copyOf(p), List.copyOf(c)));
            found.addAll(topicIncompatibilities(topic, p, c));
        }
        steps.forEach((process, byOrder) -> byOrder.forEach((order, names) -> {
            if (names.size() > 1) {
                Set<String> owners = new TreeSet<>();
                names.forEach(n -> owners.addAll(stepOwners.getOrDefault(process + "#" + order + "#" + n, Set.of())));
                found.add(new Incompatibility(Kind.FLOW_STEP_CONFLICT, Severity.WARNING, process + "#" + order,
                        List.copyOf(owners), "Le processus " + process + " a " + names.size() + " étapes au rang " + order
                        + " (" + String.join(", ", names) + ")"));
            }
        }));
        found.sort(Comparator.comparing(Incompatibility::severity).thenComparing(Incompatibility::kind)
                .thenComparing(Incompatibility::subject));

        List<ManifestRef> refs = sorted.stream()
                .map(m -> new ManifestRef(m.componentId(), m.commit(), m.contentHash())).toList();
        return new ArchitectureSnapshot(snapshotId(refs), takenAt, refs, topics, List.copyOf(found));
    }

    private static List<Incompatibility> topicIncompatibilities(String topic, List<Producer> producers,
                                                                List<Consumer> consumers) {
        List<Incompatibility> found = new ArrayList<>();
        Set<String> producing = producers.stream().map(Producer::componentId).collect(Collectors.toCollection(TreeSet::new));
        Set<String> consuming = consumers.stream().map(Consumer::componentId).collect(Collectors.toCollection(TreeSet::new));
        if (producers.isEmpty()) {
            found.add(new Incompatibility(Kind.CONSUMER_WITHOUT_PRODUCER, Severity.WARNING, topic, List.copyOf(consuming),
                    "Consommé par " + String.join(", ", consuming) + " ; aucun composant déclaré ne le produit"));
        } else {
            Set<String> produced = producers.stream().map(Producer::eventType).filter(Objects::nonNull)
                    .collect(Collectors.toSet());
            for (Consumer consumer : consumers) {
                if (consumer.eventType() != null && !produced.isEmpty() && !produced.contains(consumer.eventType())) {
                    Set<String> touched = new TreeSet<>(producing);
                    touched.add(consumer.componentId());
                    found.add(new Incompatibility(Kind.EVENT_TYPE_NOT_PRODUCED, Severity.WARNING, topic,
                            List.copyOf(touched), consumer.componentId() + " attend " + consumer.eventType()
                            + " ; les producteurs déclarés publient " + String.join(", ", new TreeSet<>(produced))));
                }
            }
        }
        if (consumers.isEmpty()) {
            found.add(new Incompatibility(Kind.PRODUCER_WITHOUT_CONSUMER, Severity.INFO, topic, List.copyOf(producing),
                    "Produit par " + String.join(", ", producing) + " ; aucun composant déclaré ne le consomme"));
        }
        Map<String, Set<String>> byGroup = new TreeMap<>();
        for (Consumer consumer : consumers) {
            if (consumer.consumerGroup() != null) {
                byGroup.computeIfAbsent(consumer.consumerGroup(), g -> new TreeSet<>()).add(consumer.componentId());
            }
        }
        byGroup.forEach((group, components) -> {
            if (components.size() > 1) {
                found.add(new Incompatibility(Kind.SHARED_CONSUMER_GROUP, Severity.WARNING, topic,
                        List.copyOf(components), "Le groupe " + group + " est déclaré par " + String.join(", ", components)
                        + " : ils se partageraient les messages du topic"));
            }
        });
        return found;
    }

    static String snapshotId(List<ManifestRef> refs) {
        Set<String> lines = new LinkedHashSet<>();
        refs.stream().sorted(Comparator.comparing(ManifestRef::componentId).thenComparing(ManifestRef::commit))
                .forEach(r -> lines.add(r.componentId() + "\t" + r.commit() + "\t" + r.contentHash()));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
            return "sha256:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 absent de la JVM", e);
        }
    }

    private JsonNode read(ReceivedManifest manifest) {
        try {
            return objectMapper.readTree(manifest.document());
        } catch (JsonProcessingException e) {
            // Le document a été validé à la réception : illisible ici, c'est une base altérée.
            throw new IllegalStateException("Manifeste stocké illisible : " + manifest.componentId() + "@"
                    + manifest.commit(), e);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() && !value.textValue().isBlank() ? value.textValue() : null;
    }
}
