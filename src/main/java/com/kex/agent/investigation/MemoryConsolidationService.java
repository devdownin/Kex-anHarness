// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.kex.agent.mcp.McpServerInfo;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolInfo;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.MemoryIdentity;
import com.kex.agent.memory.MemoryService;
import com.kex.agent.memory.MemoryView;
import com.kex.agent.memory.OperationalBeliefExtractor;
import com.kex.agent.memory.SkillScope;
import com.kex.agent.skills.SkillsService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Service de consolidation gouvernée inspiré de {@code locira sleep} / {@code dream_proposals} :
 * analyse à la demande (jamais de {@code @Scheduled} nu, jamais d'auto-mutation sur une compétence
 * {@code APPROVED}) et produit des propositions structurées soumises à un {@code ADMIN} humain :
 * <ol>
 *   <li>quasi-doublons de compétences approuvées par similarité Jaccard sur le contenu ;</li>
 *   <li>ancres d'outils MCP obsolètes citées dans des compétences approuvées ;</li>
 *   <li>grappes d'incidents {@code CLOSED} récurrents ({@code >= 3} sur {@code >= 2} investigations)
 *       sans runbook associé, matérialisables en brouillon déterministe {@code PENDING} ;</li>
 *   <li>conflits actifs non résolus dans les faits mémoire ({@link OperationalBeliefExtractor}).</li>
 * </ol>
 */
@Service
@ConditionalOnProperty(prefix = "kex.agent.memory", name = "enabled", havingValue = "true", matchIfMissing = true)
public final class MemoryConsolidationService {

    static final double QUASI_DUPLICATE_THRESHOLD = 0.70;
    static final int MIN_CLUSTER_INCIDENTS = 3;
    static final int MIN_CLUSTER_INVESTIGATIONS = 2;

    /** Outils MCP explicitement cités dans les procédures (ex. {@code kex_consumer_lag}, {@code kafka_list_topics}). */
    private static final Pattern TOOL_ANCHOR = Pattern.compile("\\b((?:kex|kafka)_[a-z0-9_]{3,60})\\b");

    private static final Set<String> STOP_WORDS = Set.of(
            "les", "des", "une", "pour", "avec", "dans", "sur", "par", "est", "sont", "plus",
            "sans", "avant", "apres", "tous", "cette", "comme", "the", "and", "for", "with", "from", "that");

    public record QuasiDuplicate(String firstId, String firstTitle, int firstReads,
                                 String secondId, String secondTitle, int secondReads,
                                 double similarity) {}

    public record StaleAnchor(String skillId, String skillTitle, List<String> missingTools) {
        public StaleAnchor {
            missingTools = List.copyOf(missingTools);
        }
    }

    public record IncidentCluster(String alertName, int incidentCount, int distinctInvestigations,
                                  List<String> incidentIds, List<String> commonTools, List<String> sampleRootCauses) {
        public IncidentCluster {
            incidentIds = List.copyOf(incidentIds);
            commonTools = List.copyOf(commonTools);
            sampleRootCauses = List.copyOf(sampleRootCauses);
        }
    }

    public record ConsolidationReport(
            Instant generatedAt,
            String owner,
            List<QuasiDuplicate> quasiDuplicates,
            List<StaleAnchor> staleAnchors,
            List<IncidentCluster> recurringIncidentClusters,
            List<OperationalBeliefExtractor.Conflict> factConflicts) {
        public ConsolidationReport {
            quasiDuplicates = List.copyOf(quasiDuplicates);
            staleAnchors = List.copyOf(staleAnchors);
            recurringIncidentClusters = List.copyOf(recurringIncidentClusters);
            factConflicts = List.copyOf(factConflicts);
        }

        public int totalProposals() {
            return quasiDuplicates.size() + staleAnchors.size()
                    + recurringIncidentClusters.size() + factConflicts.size();
        }
    }

    private final SkillsService skills;
    private final MemoryService memory;
    private final EpisodicMemory episodic;
    private final McpToolCatalog catalog;
    private final Clock clock;
    private final MeterRegistry meters;

    @Autowired
    public MemoryConsolidationService(SkillsService skills,
                                      ObjectProvider<MemoryService> memory,
                                      ObjectProvider<EpisodicMemory> episodic,
                                      ObjectProvider<McpToolCatalog> catalog,
                                      Clock clock,
                                      ObjectProvider<MeterRegistry> meters) {
        this(skills,
                memory == null ? null : memory.getIfAvailable(),
                episodic == null ? null : episodic.getIfAvailable(),
                catalog == null ? null : catalog.getIfAvailable(),
                clock,
                meters == null ? null : meters.getIfAvailable());
    }

    public MemoryConsolidationService(SkillsService skills, MemoryService memory, EpisodicMemory episodic,
                                      McpToolCatalog catalog, Clock clock) {
        this(skills, memory, episodic, catalog, clock, null);
    }

    public MemoryConsolidationService(SkillsService skills, MemoryService memory, EpisodicMemory episodic,
                                      McpToolCatalog catalog, Clock clock, MeterRegistry meters) {
        this.skills = skills;
        this.memory = memory;
        this.episodic = episodic;
        this.catalog = catalog;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.meters = meters;
    }

    /** Produit un rapport de consolidation en lecture seule : aucune mutation automatique. */
    public ConsolidationReport analyze(String owner) {
        MemoryIdentity.require(owner);
        List<LearningEntry> approved = skills.ranked(owner);
        List<QuasiDuplicate> quasiDuplicates = detectQuasiDuplicates(approved);
        List<StaleAnchor> staleAnchors = detectStaleAnchors(approved, discoveredTools());
        List<IncidentCluster> clusters = detectIncidentClusters(owner);
        List<OperationalBeliefExtractor.Conflict> conflicts = detectFactConflicts(owner);
        if (meters != null) {
            Counter.builder("kex.memory.consolidation.runs")
                    .description("Exécutions à la demande de l'analyse de consolidation mémoire")
                    .register(meters)
                    .increment();
            recordProposals("quasi_duplicate", quasiDuplicates.size());
            recordProposals("stale_anchor", staleAnchors.size());
            recordProposals("incident_cluster", clusters.size());
            recordProposals("fact_conflict", conflicts.size());
        }
        return new ConsolidationReport(clock.instant(), owner, quasiDuplicates, staleAnchors, clusters, conflicts);
    }

    private void recordProposals(String kind, int count) {
        if (count <= 0) return;
        Counter.builder("kex.memory.consolidation.proposals")
                .description("Signaux de consolidation mémoire détectés par catégorie")
                .tag("kind", kind)
                .register(meters)
                .increment(count);
    }

    /**
     * Matérialise une grappe d'incidents récurrents en proposition {@code PENDING} déterministe
     * (sans appel LLM) soumise à la revue humaine ordinaire de {@link SkillsService}.
     */
    public LearningEntry materializeRunbookDraft(String owner, String alertName) {
        MemoryIdentity.require(owner);
        if (alertName == null || alertName.isBlank()) {
            throw new IllegalArgumentException("Nom d'alerte requis");
        }
        String target = normalize(alertName);
        IncidentCluster cluster = detectIncidentClusters(owner).stream()
                .filter(c -> normalize(c.alertName()).equals(target))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "Aucune grappe d'incidents récurrents sans runbook pour l'alerte : " + alertName.strip()));

        String title = "Runbook proposé — " + cluster.alertName();
        StringBuilder md = new StringBuilder("# ").append(title).append("\n\n")
                .append("## Quand l'utiliser\n")
                .append("Lors d'une alerte récurrente `").append(cluster.alertName())
                .append("` (").append(cluster.incidentCount()).append(" incidents résolus sur ")
                .append(cluster.distinctInvestigations()).append(" investigations distinctes).\n\n")
                .append("## Outils de preuve observés\n");
        if (cluster.commonTools().isEmpty()) {
            md.append("- Aucun outil de preuve commun enregistré.\n");
        }
        else {
            cluster.commonTools().forEach(tool -> md.append("- `").append(tool).append("`\n"));
        }
        md.append("\n## Causes racines observées\n");
        cluster.sampleRootCauses().forEach(cause -> md.append("- ").append(cause).append('\n'));
        md.append("\n## Incidents sources\n")
                .append(String.join(", ", cluster.incidentIds())).append('\n');

        String evidence = "Consolidation déterministe : " + cluster.incidentCount() + " incidents confirmés ("
                + String.join(", ", cluster.incidentIds()) + ")";
        List<String> triggers = List.of(cluster.alertName());
        LearningEntry proposed = skills.propose(owner, title, md.toString(), evidence, cluster.incidentIds().getFirst(),
                null, SkillScope.DOMAIN, triggers);
        if (meters != null) {
            Counter.builder("kex.memory.consolidation.drafts")
                    .description("Brouillons de runbooks PENDING créés depuis la consolidation mémoire")
                    .register(meters)
                    .increment();
        }
        return proposed;
    }

    static List<QuasiDuplicate> detectQuasiDuplicates(List<LearningEntry> approved) {
        if (approved == null || approved.size() < 2) return List.of();
        List<Set<String>> tokenSets = approved.stream()
                .map(entry -> tokens(entry.title() + " " + entry.markdown()))
                .toList();
        List<QuasiDuplicate> out = new ArrayList<>();
        for (int i = 0; i < approved.size(); i++) {
            for (int j = i + 1; j < approved.size(); j++) {
                LearningEntry a = approved.get(i);
                LearningEntry b = approved.get(j);
                // Les titres identiques sont déjà couverts par SkillCurator.duplicates.
                if (normalize(a.title()).equals(normalize(b.title()))) continue;
                double sim = jaccard(tokenSets.get(i), tokenSets.get(j));
                if (sim >= QUASI_DUPLICATE_THRESHOLD) {
                    out.add(new QuasiDuplicate(a.id(), a.title(), a.reads(),
                            b.id(), b.title(), b.reads(), Math.round(sim * 100.0) / 100.0));
                }
            }
        }
        out.sort(Comparator.comparingDouble(QuasiDuplicate::similarity).reversed());
        return List.copyOf(out);
    }

    static List<StaleAnchor> detectStaleAnchors(List<LearningEntry> approved, Set<String> knownTools) {
        if (approved == null || approved.isEmpty() || knownTools == null || knownTools.isEmpty()) {
            return List.of();
        }
        Set<String> normalizedKnown = knownTools.stream()
                .filter(t -> t != null && !t.isBlank())
                .map(t -> t.strip().toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        List<StaleAnchor> out = new ArrayList<>();
        for (LearningEntry entry : approved) {
            Set<String> referenced = extractToolAnchors(entry.markdown());
            List<String> missing = referenced.stream()
                    .filter(tool -> !normalizedKnown.contains(tool))
                    .sorted()
                    .toList();
            if (!missing.isEmpty()) {
                out.add(new StaleAnchor(entry.id(), entry.title(), missing));
            }
        }
        return List.copyOf(out);
    }

    private List<IncidentCluster> detectIncidentClusters(String owner) {
        if (episodic == null) return List.of();
        Map<String, List<IncidentRecord>> byAlert = new LinkedHashMap<>();
        for (IncidentRecord incident : episodic.list(owner)) {
            if (incident.runbookId() != null && !incident.runbookId().isBlank()) continue;
            if (incident.alertName() == null || incident.alertName().isBlank()) continue;
            byAlert.computeIfAbsent(normalize(incident.alertName()), ignored -> new ArrayList<>()).add(incident);
        }
        List<IncidentCluster> clusters = new ArrayList<>();
        for (List<IncidentRecord> group : byAlert.values()) {
            int distinctInvs = (int) group.stream().map(IncidentRecord::investigationId).distinct().count();
            if (group.size() >= MIN_CLUSTER_INCIDENTS && distinctInvs >= MIN_CLUSTER_INVESTIGATIONS) {
                Map<String, Long> toolCounts = group.stream()
                        .flatMap(inc -> inc.evidenceTools().stream())
                        .collect(Collectors.groupingBy(t -> t, LinkedHashMap::new, Collectors.counting()));
                List<String> commonTools = toolCounts.entrySet().stream()
                        .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry::getKey))
                        .limit(8)
                        .map(Map.Entry::getKey)
                        .toList();
                List<String> causes = group.stream()
                        .map(IncidentRecord::rootCause)
                        .filter(c -> c != null && !c.isBlank())
                        .distinct()
                        .limit(5)
                        .toList();
                List<String> ids = group.stream().map(IncidentRecord::incidentId).toList();
                clusters.add(new IncidentCluster(group.getFirst().alertName(), group.size(), distinctInvs,
                        ids, commonTools, causes));
            }
        }
        clusters.sort(Comparator.comparingInt(IncidentCluster::incidentCount).reversed());
        return List.copyOf(clusters);
    }

    private List<OperationalBeliefExtractor.Conflict> detectFactConflicts(String owner) {
        if (memory == null) return List.of();
        List<MemoryView> views = memory.list(owner);
        return OperationalBeliefExtractor.detectViewConflicts(views);
    }

    private Set<String> discoveredTools() {
        if (catalog == null) return Set.of();
        Set<String> names = new LinkedHashSet<>();
        for (McpServerInfo server : catalog.servers()) {
            if (server.tools() == null) continue;
            for (McpToolInfo tool : server.tools()) {
                if (tool.name() != null && !tool.name().isBlank()) {
                    names.add(tool.name());
                }
            }
        }
        return names;
    }

    static Set<String> extractToolAnchors(String markdown) {
        if (markdown == null || markdown.isBlank()) return Set.of();
        Set<String> found = new LinkedHashSet<>();
        Matcher matcher = TOOL_ANCHOR.matcher(markdown.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            found.add(matcher.group(1));
        }
        return found;
    }

    static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0.0;
        long intersection = a.stream().filter(b::contains).count();
        long union = a.size() + b.size() - intersection;
        return union == 0 ? 0.0 : (double) intersection / union;
    }

    private static Set<String> tokens(String text) {
        if (text == null || text.isBlank()) return Set.of();
        String norm = normalize(text);
        return Arrays.stream(norm.split("[^a-z0-9_]+"))
                .filter(tok -> tok.length() >= 3 && !STOP_WORDS.contains(tok))
                .collect(Collectors.toSet());
    }

    private static String normalize(String text) {
        String decomposed = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return decomposed.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }
}
