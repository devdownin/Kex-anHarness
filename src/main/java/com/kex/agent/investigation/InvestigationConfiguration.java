// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentAnswer;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentUsage;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.skills.SkillsService;
import com.kex.agent.supervision.RiskLevel;
import com.kex.agent.tools.ToolOutputScrubber;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Le moteur n'existe que si on l'allume. Checkpoints en fichiers sur une instance unique, en base
 * (migration {@code V16}) sous le profil {@code shared-memory}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.agent.investigation", name = "enabled", havingValue = "true")
class InvestigationConfiguration {

    @Bean
    @Profile("!shared-memory")
    InvestigationRepository investigationRepository(ObjectMapper mapper, InvestigationProperties properties) {
        return new FileInvestigationRepository(mapper, Path.of(properties.storePath()));
    }

    @Bean
    @Profile("shared-memory")
    InvestigationRepository sharedInvestigationRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        return new JdbcInvestigationRepository(jdbc, mapper);
    }

    @Bean
    @Profile("!shared-memory")
    IncidentStore incidentStore(ObjectMapper mapper, InvestigationProperties properties) {
        return new FileIncidentStore(mapper, Path.of(properties.memory().storePath()));
    }

    @Bean
    @Profile("shared-memory")
    IncidentStore sharedIncidentStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        return new JdbcIncidentStore(jdbc, mapper);
    }

    /** Masqué même quand le masquage des sorties d'outils est éteint : voir {@link EpisodicMemory}. */
    @Bean
    EpisodicMemory episodicMemory(IncidentStore store, ObjectProvider<ToolOutputScrubber> scrubber,
                                  ObjectProvider<EmbeddingModel> embeddings,
                                  ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters,
                                  InvestigationProperties properties) {
        return new EpisodicMemory(store, scrubber.getIfAvailable(), properties.memory().retention(),
                Clock.systemUTC(), embeddings.getIfAvailable(), meters.getIfAvailable());
    }

    /** Sans revue des compétences ({@code kex.agent.memory.enabled=false}), aucun runbook n'est validé. */
    @Bean
    ProceduralMemory proceduralMemory(ObjectProvider<SkillsService> skills) {
        return new ProceduralMemory(owner -> {
            SkillsService service = skills.getIfAvailable();
            return service == null ? java.util.List.of() : service.approved(owner);
        });
    }

    /**
     * Topologie déclarée, observée à travers le catalogue MCP quand il existe : sans serveur
     * Kafka SQL Explorer connecté, la vue dit qu'elle n'a rien observé plutôt que de se taire.
     */
    @Bean
    SemanticMemory semanticMemory(InvestigationProperties properties, ObjectProvider<McpToolCatalog> catalog) {
        var topology = properties.topology();
        McpToolCatalog tools = catalog.getIfAvailable();
        TopologyObserver observer = !topology.observe() ? TopologyObserver.DISABLED
                : tools == null ? topic -> TopologyObserver.Observed.none("aucun catalogue MCP : rien n'est observé")
                : new McpTopologyObserver(tools, topology.connection());
        return new SemanticMemory(topology.graph(), observer);
    }

    @Bean
    InvestigationMemoryTools investigationMemoryTools(EpisodicMemory episodic, ProceduralMemory procedural,
                                                      SemanticMemory semantic) {
        return new InvestigationMemoryTools(episodic, procedural, semantic, Clock.systemUTC());
    }

    @Bean
    HypothesisEngine hypothesisEngine(InvestigationProperties properties) {
        return new HypothesisEngine(properties.confidenceThreshold());
    }

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(InvestigationConfiguration.class);

    @Bean
    InvestigationEngine investigationEngine(InvestigationRepository repository, HypothesisEngine hypotheses,
                                            InvestigationProperties properties, EpisodicMemory episodic,
                                            SemanticMemory semantic,
                                            ObjectProvider<RagFeedbackExporter> ragFeedback) {
        InvestigationEngine engine = new InvestigationEngine(repository, hypotheses, properties::budgetFor,
                Set.copyOf(properties.documentaryTools()), Clock.systemUTC());
        // Une investigation close, et seulement close, entre en mémoire épisodique (ADR-04).
        engine.onClosed((investigation, runbookId, resolution, actor) -> {
            IncidentRecord saved = episodic.capture(investigation, runbookId, resolution, actor);
            RagFeedbackExporter exporter = ragFeedback == null ? null : ragFeedback.getIfAvailable();
            if (saved != null && exporter != null) {
                try {
                    exporter.exportIncident(saved);
                } catch (RuntimeException ex) {
                    log.warn("Export post-mortem Argos RAG ignoré pour {} : {}", saved.incidentId(), ex.getMessage());
                }
            }
        });
        var topology = properties.topology();
        if (topology.correlation()) {
            engine.correlator(new AlertCorrelator(semantic.graph(), topology.correlationWindow(),
                    Set.copyOf(topology.correlationKeys())));
        }
        return engine;
    }

    @Bean
    RunbookCatalog runbookCatalog(InvestigationProperties properties,
                                  ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters) {
        RunbookCatalog catalog = RunbookCatalog.mergedWithDefaults(properties.runbooks());
        io.micrometer.core.instrument.MeterRegistry registry = meters == null ? null : meters.getIfAvailable();
        if (registry != null) {
            io.micrometer.core.instrument.Gauge.builder("kex.investigation.runbooks.stale", catalog,
                            c -> c.staleCount(java.time.LocalDate.now(Clock.systemUTC())))
                    .description("Nombre de runbooks d'investigation dépassant leur date de revue")
                    .register(registry);
        }
        return catalog;
    }

    @Bean
    InvestigationRunner investigationRunner(InvestigationEngine engine, ObjectProvider<AgentService> agent, SreToolMapping mapping,
                                            InvestigationProperties properties,
                                            ObjectProvider<com.kex.agent.manifest.DocFreshnessService> docFreshness,
                                            RunbookCatalog runbookCatalog) {
        Map<String, RiskLevel> risks = properties.risks();
        // Le niveau est lu sur le nom canonique ; les noms exposés de la liste blanche y sont rapprochés.
        ToolNaming naming = new ToolNaming(risks.keySet(), mapping);
        Map<String, RiskLevel> canonical = new LinkedHashMap<>();
        risks.forEach((tool, risk) -> canonical.put(naming.canonical(tool), risk));
        InvestigationRunner.Model model = (owner, conversation, prompt, tools) -> {
            // Résolu à l'appel : le moteur et son API vivent sans modèle, seule la boucle en a besoin.
            AgentAnswer answer = agent.getObject().askReadOnly(owner, conversation, prompt, tools);
            return new InvestigationRunner.Answer(answer.content(), answer.tools(), tokens(answer.usage()));
        };
        java.util.function.Function<String, String> freshnessHint = component -> {
            com.kex.agent.manifest.DocFreshnessService svc = docFreshness == null ? null : docFreshness.getIfAvailable();
            return svc == null ? "" : svc.investigationHint(component);
        };
        return new InvestigationRunner(engine, model, naming, Set.copyOf(properties.readOnlyTools()), canonical,
                properties.maxRounds(), Clock.systemUTC(), freshnessHint,
                Set.copyOf(properties.documentaryTools()), properties.adaptiveToolGuidance(),
                properties.verifyHighRiskActions(), runbookCatalog);
    }

    @Bean
    AlertIntake alertIntake(InvestigationEngine engine, ObjectProvider<InvestigationRunner> runner) {
        return new AlertIntake(engine, runner);
    }

    static long tokens(AgentUsage usage) {
        if (usage == null) return 0;
        return (usage.inputTokens() == null ? 0L : usage.inputTokens()) + (usage.outputTokens() == null ? 0L : usage.outputTokens());
    }

    @Bean
    SreToolMapping sreToolMapping(InvestigationProperties properties) {
        return properties.mapping();
    }
}
