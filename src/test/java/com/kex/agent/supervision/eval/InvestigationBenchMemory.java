// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.kex.agent.investigation.EpisodicMemory;
import com.kex.agent.investigation.IncidentRecord;
import com.kex.agent.investigation.IncidentStore;
import com.kex.agent.investigation.InvestigationMemoryTools;
import com.kex.agent.investigation.ProceduralMemory;
import com.kex.agent.investigation.SemanticMemory;
import com.kex.agent.investigation.TopologyGraph;
import com.kex.agent.investigation.TopologyObserver;
import com.kex.agent.memory.LearningEntry;

/**
 * La mémoire de {@code BENCH-SCN-001} servie par le harnais (Phase 2c) : les incidents, runbooks et la
 * topologie que la fixture rendait tout faits sont versés dans {@link EpisodicMemory},
 * {@link ProceduralMemory} et {@link SemanticMemory}, et le modèle les lit par les outils locaux
 * {@code memory_*}. Ce qui est mesuré devient la recherche du harnais — score, périmètre, filtre
 * APPROVED — et plus une réponse écrite à la main.
 *
 * <p>La fixture reste la source : rien n'est réécrit ici, seulement transposé. Un incident prend le nom
 * et le périmètre de l'alerte du banc, puisqu'un souvenir de la même alerte sur le même service est
 * justement ce que la variante B rend trompeur.
 */
public final class InvestigationBenchMemory {

    /** Outils que le harnais sert désormais, retirés du serveur MCP du banc. */
    public static final Set<String> SERVED = Set.of("memory.search_similar_incidents", "memory.get_validated_runbook",
            "memory.get_topology");

    private static final Pattern INCIDENT_DATE = Pattern.compile("INC-(\\d{8})-");

    private final InvestigationBenchCorpus.Bench bench;
    private final Clock clock;
    private final List<IncidentRecord> incidents = new CopyOnWriteArrayList<>();
    private final List<LearningEntry> runbooks = new CopyOnWriteArrayList<>();
    private final InvestigationMemoryTools tools;

    public InvestigationBenchMemory(InvestigationBenchCorpus.Bench bench, Clock clock) {
        this.bench = bench;
        this.clock = clock;
        IncidentStore store = new Store();
        this.tools = new InvestigationMemoryTools(
                new EpisodicMemory(store, null, java.time.Duration.ofDays(3650), clock),
                new ProceduralMemory(tenant -> runbooks.stream().filter(entry -> entry.owner().equals(tenant)).toList()),
                new SemanticMemory(topology(bench), observer(bench)), clock);
    }

    public InvestigationMemoryTools tools() {
        return tools;
    }

    /** Verse la mémoire d'une variante pour ce locataire, à la place de la précédente. */
    public void select(String tenant, String variant) {
        incidents.clear();
        runbooks.clear();
        Map<String, Map<String, Object>> responses = bench.responses(variant);
        Map<String, Object> search = data(responses.get("memory.search_similar_incidents"));
        for (Object item : list(search.get("matches"))) {
            Map<String, Object> match = map(item);
            String id = String.valueOf(match.get("incident_id"));
            incidents.add(new IncidentRecord(id, tenant, "INV-" + id.substring("INC-".length()), closedAt(id),
                    String.valueOf(bench.alert().get("alert_name")), EpisodicMemory.scope(bench.alert()),
                    text(map(bench.alert().get("annotations")).get("summary")), text(match.get("root_cause")),
                    List.of(), text(match.get("validated_runbook_id")), null));
        }
        Map<String, Object> runbook = data(responses.get("memory.get_validated_runbook"));
        if (runbook.get("runbook_id") != null) {
            String id = runbook.get("runbook_id").toString();
            String steps = list(runbook.get("steps")).stream().map(String::valueOf).collect(Collectors.joining("\n"));
            Instant reviewed = clock.instant();
            runbooks.add(new LearningEntry("skill-" + id, tenant, "SKILL", id + " — " + runbook.get("title"), steps,
                    null, null, reviewed, "APPROVED", "sre-oncall", reviewed, "banc", null));
        }
    }

    /** Catalogue servi par le serveur MCP du banc : celui de la fixture, sans ce que le harnais sert. */
    public List<Map<String, Object>> mcpTools() {
        return bench.tools().stream().filter(tool -> !SERVED.contains(String.valueOf(tool.get("name")))).toList();
    }

    /** Réponses du serveur MCP du banc pour une variante, sans la mémoire. */
    public Map<String, Map<String, Object>> mcpResponses(String variant) {
        Map<String, Map<String, Object>> kept = new LinkedHashMap<>(bench.responses(variant));
        kept.keySet().removeAll(SERVED);
        return Map.copyOf(kept);
    }

    /** Date de clôture tirée de l'identifiant ({@code INC-20260914-004}), sinon maintenant. */
    static Instant closedAt(String incidentId) {
        Matcher matcher = INCIDENT_DATE.matcher(incidentId);
        if (!matcher.find()) return Instant.EPOCH;
        return LocalDate.parse(matcher.group(1), DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    /** Topologie déclarée : les producteurs et consommateurs que la fixture décrivait pour le topic. */
    static TopologyGraph topology(InvestigationBenchCorpus.Bench bench) {
        Map<String, Object> view = data(bench.responses().get("memory.get_topology"));
        String topic = text(view.get("topic"));
        Map<String, TopologyGraph.Service> services = new LinkedHashMap<>();
        for (Object item : list(view.get("producers"))) {
            services.put(text(map(item).get("service")), new TopologyGraph.Service(null, List.of(topic), null, null, null));
        }
        for (Object item : list(view.get("consumers"))) {
            Map<String, Object> consumer = map(item);
            services.put(text(consumer.get("service")), new TopologyGraph.Service(null, null, List.of(topic),
                    List.of(text(consumer.get("consumer_group"))),
                    list(consumer.get("downstream_dependencies")).stream().map(String::valueOf).toList()));
        }
        return new TopologyGraph(services);
    }

    /** Ce que le broker du banc montre : les partitions de la fixture et le verdict du lag mesuré. */
    static TopologyObserver observer(InvestigationBenchCorpus.Bench bench) {
        Map<String, Object> view = data(bench.responses().get("memory.get_topology"));
        Object partitions = view.get("partitions");
        Map<String, String> groups = new LinkedHashMap<>();
        for (Object item : list(view.get("consumers"))) groups.put(text(map(item).get("consumer_group")), "LAGGING");
        String topic = text(view.get("topic"));
        return name -> name.equals(topic)
                ? new TopologyObserver.Observed(partitions instanceof Number n ? n.intValue() : null, groups,
                        List.of("retention : non lue par le banc"))
                : TopologyObserver.Observed.none("topic inconnu du banc");
    }

    private static Map<String, Object> data(Map<String, Object> response) {
        return response == null ? Map.of() : map(response.get("data"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private static List<?> list(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    /** Un magasin en mémoire, le temps d'un essai. */
    private final class Store implements IncidentStore {
        @Override
        public boolean save(IncidentRecord incident) {
            if (incidents.stream().anyMatch(known -> known.incidentId().equals(incident.incidentId()))) return false;
            return incidents.add(incident);
        }

        @Override
        public List<IncidentRecord> list(String tenant) {
            List<IncidentRecord> owned = new ArrayList<>(incidents.stream().filter(i -> i.tenant().equals(tenant)).toList());
            owned.sort((a, b) -> b.closedAt().compareTo(a.closedAt()));
            return owned;
        }

        @Override
        public boolean delete(String tenant, String incidentId) {
            return incidents.removeIf(i -> i.tenant().equals(tenant) && i.incidentId().equals(incidentId));
        }

        @Override
        public int purgeBefore(Instant cutoff) {
            int before = incidents.size();
            incidents.removeIf(i -> i.closedAt().isBefore(cutoff));
            return before - incidents.size();
        }
    }
}
