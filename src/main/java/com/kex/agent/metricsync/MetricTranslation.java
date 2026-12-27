// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import com.fasterxml.jackson.databind.JsonNode;
import com.kex.agent.kafka.MetricReconciliationContract.Command;
import com.kex.agent.supervision.MonitoredProcess;
import com.kex.agent.supervision.ProcessObservation;

/**
 * Traduit les ENF d'un manifeste en commandes de réconciliation d'Explorer, et ses liens de flux en
 * processus supervisés pour Argos Supervisor, pour un environnement donné. Pure et déterministe :
 * le même manifeste donne les mêmes commandes et processus, ce qui permet de rejouer une
 * application interrompue et de vérifier après coup ce qui aurait dû être appliqué.
 *
 * <p>Un vocabulaire fermé, vers des modèles d'Explorer seulement (jamais de SQL) : une ENF que rien
 * ici ne sait traduire est <em>écartée avec sa raison</em>, jamais approchée par une autre mesure.
 * Un topic ou un groupe se lit dans le contrat Kafka du manifeste ; s'il y en a plusieurs candidats,
 * l'ENF est écartée plutôt que d'en choisir un.
 */
final class MetricTranslation {

    static final String EXPLORER_SOURCE = "kafka_explorer";

    /** Un processus issu des {@code flow_links} du manifeste, avec ses topics physiques résolus pour l'environnement. */
    record PlannedProcess(String processId, String name, String description, List<String> topics,
                          List<String> consumerGroups, String businessKey, String componentId) {

        MonitoredProcess toMonitoredProcess() {
            return new MonitoredProcess(processId, name, description, null, null, List.of(), null,
                    new ProcessObservation(topics, consumerGroups, businessKey, null, null, componentId));
        }
    }

    /** Les commandes à envoyer à Explorer, les processus pour Supervisor, et ce qui est écarté. */
    record Plan(String componentId, String environment, List<Command> commands, List<Skipped> skipped,
                List<PlannedProcess> processes) {

        Plan(String componentId, String environment, List<Command> commands, List<Skipped> skipped) {
            this(componentId, environment, commands, skipped, List.of());
        }
    }

    record Skipped(String nfrId, String reason) {
    }

    private MetricTranslation() {
    }

    static String externalKey(String componentId, String nfrId, String environment) {
        return componentId + "/" + nfrId + "/" + environment;
    }

    /** Le préfixe et le suffixe des clés d'un composant dans un environnement. */
    static boolean ownsKey(String key, String componentId, String environment) {
        return key != null && key.startsWith(componentId + "/") && key.endsWith("/" + environment)
                && key.length() > componentId.length() + environment.length() + 2;
    }

    static Plan translate(String componentId, JsonNode manifest, String environment) {
        List<Command> commands = new ArrayList<>();
        List<Skipped> skipped = new ArrayList<>();
        for (JsonNode nfr : manifest.path("nfrs")) {
            String id = text(nfr, "id");
            if (id == null) {
                continue;
            }
            String source = text(nfr, "data_source");
            if (source == null) {
                skipped.add(new Skipped(id, "NON_SUPERVISED : aucune source de données déclarée"));
                continue;
            }
            if (!EXPLORER_SOURCE.equals(source)) {
                skipped.add(new Skipped(id, "mesurée par " + source + ", pas par Explorer"));
                continue;
            }
            Translated translated = template(componentId, nfr, manifest, environment);
            if (translated.refusal() != null) {
                skipped.add(new Skipped(id, translated.refusal()));
                continue;
            }
            Map<String, Object> metric = new LinkedHashMap<>();
            metric.put("name", metricName(componentId, id));
            metric.put("type", "GAUGE");
            metric.put("description", "ARGOS " + componentId + " " + id + " (" + text(nfr, "metric") + ")");
            metric.put("templateType", translated.templateType());
            metric.put("templateParams", translated.params());
            Double critical = criticalThreshold(nfr);
            if (critical != null) {
                metric.put("criticalThreshold", critical);
            }
            commands.add(new Command(externalKey(componentId, id, environment),
                    appliesTo(nfr, environment) ? "ACTIVE" : "NOT_APPLICABLE", Map.copyOf(metric)));
        }
        return new Plan(componentId, environment, List.copyOf(commands), List.copyOf(skipped),
                translateProcesses(componentId, manifest, environment));
    }

    static List<PlannedProcess> translateProcesses(String componentId, JsonNode manifest, String environment) {
        Map<String, List<JsonNode>> linksByProcess = new TreeMap<>();
        for (JsonNode link : manifest.path("flow_links")) {
            String processId = text(link, "process_id");
            if (processId != null) {
                linksByProcess.computeIfAbsent(processId, p -> new ArrayList<>()).add(link);
            }
        }
        List<PlannedProcess> processes = new ArrayList<>();
        linksByProcess.forEach((processId, processLinks) -> {
            List<JsonNode> ordered = new ArrayList<>(processLinks);
            ordered.sort((a, b) -> {
                JsonNode oa = a.get("step_order");
                JsonNode ob = b.get("step_order");
                boolean ha = oa != null && oa.canConvertToInt();
                boolean hb = ob != null && ob.canConvertToInt();
                if (!ha && !hb) return 0;
                if (!ha) return 1;
                if (!hb) return -1;
                return Integer.compare(oa.intValue(), ob.intValue());
            });
            Set<String> logicalTopics = new LinkedHashSet<>();
            Set<String> physicalTopics = new LinkedHashSet<>();
            Set<String> keys = new TreeSet<>();
            List<String> stepNames = new ArrayList<>();
            for (JsonNode link : ordered) {
                String stepName = text(link, "step_name");
                if (stepName != null) {
                    stepNames.add(stepName);
                }
                String in = text(link, "input_topic");
                if (in != null) {
                    logicalTopics.add(in);
                    physicalTopics.add(physicalTopic(manifest, in, environment));
                }
                String out = text(link, "output_topic");
                if (out != null) {
                    logicalTopics.add(out);
                    physicalTopics.add(physicalTopic(manifest, out, environment));
                }
                String key = text(link, "business_key_path");
                if (key != null) {
                    keys.add(key);
                }
            }
            Set<String> groups = new TreeSet<>();
            for (JsonNode consumed : manifest.path("kafka").path("consumes")) {
                if (logicalTopics.contains(text(consumed, "logical_topic"))) {
                    String group = text(consumed, "consumer_group");
                    if (group != null) {
                        groups.add(group);
                    }
                }
            }
            String description = "ARGOS " + componentId + " (" + environment + ")"
                    + (stepNames.isEmpty() ? "" : " : " + String.join(" -> ", stepNames));
            processes.add(new PlannedProcess(processId, processId, description, List.copyOf(physicalTopics),
                    List.copyOf(groups), keys.size() == 1 ? keys.iterator().next() : null, componentId));
        });
        return List.copyOf(processes);
    }

    private record Translated(String templateType, Map<String, Object> params, String refusal) {

        static Translated refused(String reason) {
            return new Translated(null, null, reason);
        }
    }

    private static Translated template(String componentId, JsonNode nfr, JsonNode manifest, String environment) {
        String metric = text(nfr, "metric") == null ? "" : text(nfr, "metric").toLowerCase(Locale.ROOT);
        String unitRefusal = millisecondUnitRefusal(nfr);
        return switch (metric) {
            case "consumer_time_lag", "consumer_lag_time" -> {
                if (unitRefusal != null) {
                    yield Translated.refused(unitRefusal);
                }
                String aggregation = text(nfr, "aggregation") == null ? "" : text(nfr, "aggregation").toUpperCase(Locale.ROOT);
                if (!Set.of("MAX", "AVG").contains(aggregation)) {
                    yield Translated.refused("l'agrégation " + text(nfr, "aggregation")
                            + " n'existe pas pour CONSUMER_TIME_LAG (max ou avg)");
                }
                Set<List<String>> pairs = new LinkedHashSet<>();
                Set<String> processTopics = processTopics(nfr, manifest);
                for (JsonNode consumed : manifest.path("kafka").path("consumes")) {
                    String topic = text(consumed, "logical_topic");
                    String group = text(consumed, "consumer_group");
                    if (topic != null && group != null && (processTopics == null || processTopics.contains(topic))) {
                        pairs.add(List.of(topic, group));
                    }
                }
                if (pairs.size() != 1) {
                    yield Translated.refused(pairs.size() + " couple(s) topic/groupe consommé(s) candidat(s) : "
                            + "le retard se mesure sur un seul, que le manifeste ne désigne pas");
                }
                List<String> pair = pairs.iterator().next();
                yield new Translated("CONSUMER_TIME_LAG", Map.of("topic", physicalTopic(manifest, pair.get(0), environment),
                        "group", pair.get(1), "aggregation", aggregation), null);
            }
            case "latest_record_age" -> {
                if (unitRefusal != null) {
                    yield Translated.refused(unitRefusal);
                }
                Set<String> topics = new LinkedHashSet<>();
                Set<String> processTopics = processTopics(nfr, manifest);
                for (JsonNode produced : manifest.path("kafka").path("produces")) {
                    String topic = text(produced, "logical_topic");
                    if (topic != null && (processTopics == null || processTopics.contains(topic))) {
                        topics.add(topic);
                    }
                }
                if (topics.size() != 1) {
                    yield Translated.refused(topics.size() + " topic(s) produit(s) candidat(s) : l'âge du dernier "
                            + "message se mesure sur un seul, que le manifeste ne désigne pas");
                }
                yield new Translated("KAFKA_CLUSTER_COUNT", Map.of("measurement", "LATEST_RECORD_AGE",
                        "topic", physicalTopic(manifest, topics.iterator().next(), environment)), null);
            }
            default -> Translated.refused("la métrique " + text(nfr, "metric")
                    + " n'a pas de modèle Explorer connu (consumer_time_lag, latest_record_age)");
        };
    }

    /** Les topics des liens de flux du processus visé, ou {@code null} pour une ENF de composant. */
    private static Set<String> processTopics(JsonNode nfr, JsonNode manifest) {
        String process = text(nfr, "process_id");
        if (!"process".equals(text(nfr, "scope")) || process == null) {
            return null;
        }
        Set<String> topics = new LinkedHashSet<>();
        for (JsonNode link : manifest.path("flow_links")) {
            if (process.equals(text(link, "process_id"))) {
                String in = text(link, "input_topic");
                String out = text(link, "output_topic");
                if (in != null) {
                    topics.add(in);
                }
                if (out != null) {
                    topics.add(out);
                }
            }
        }
        return topics;
    }

    /** Explorer mesure ces deux modèles en millisecondes ; un seuil dans une autre unité serait faux. */
    private static String millisecondUnitRefusal(JsonNode nfr) {
        String unit = text(nfr, "unit");
        return unit != null && Set.of("ms", "s").contains(unit) ? null
                : "unité " + unit + " : Explorer mesure ce modèle en millisecondes (ms ou s attendues)";
    }

    /**
     * Le seuil, porté sur la carte d'Explorer. Seulement quand le dépassement est vers le haut :
     * un seuil critique seul se lit « au-dessus est mauvais » dans Explorer, et un {@code gt} y
     * deviendrait l'inverse de ce que déclare le manifeste. La conformité (A3.3) juge, pas la carte.
     */
    private static Double criticalThreshold(JsonNode nfr) {
        JsonNode threshold = nfr.path("threshold");
        String comparator = text(threshold, "comparator");
        if (!threshold.path("value").isNumber() || !("lt".equals(comparator) || "lte".equals(comparator))) {
            return null;
        }
        double value = threshold.path("value").doubleValue();
        return "s".equals(text(nfr, "unit")) ? value * 1000 : value;
    }

    private static boolean appliesTo(JsonNode nfr, String environment) {
        JsonNode applies = nfr.path("applies_to");
        if (!applies.isArray() || applies.isEmpty()) {
            return true;
        }
        for (JsonNode env : applies) {
            if (environment.equals(env.asText())) {
                return true;
            }
        }
        return false;
    }

    /** D'abord le topic explicite de l'environnement, sinon son préfixe, sinon le nom logique. */
    static String physicalTopic(JsonNode manifest, String logical, String environment) {
        JsonNode env = manifest.path("environments").path(environment);
        String explicit = text(env.path("topics"), logical);
        if (explicit != null) {
            return explicit;
        }
        String prefix = text(env, "topic_prefix");
        return prefix == null ? logical : prefix + logical;
    }

    static String metricName(String componentId, String nfrId) {
        return ("argos_" + componentId + "_" + nfrId).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isTextual() && !value.textValue().isBlank() ? value.textValue() : null;
    }
}
