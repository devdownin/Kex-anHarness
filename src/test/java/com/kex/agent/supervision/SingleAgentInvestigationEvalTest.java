// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentAnswer;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentUsage;
import com.kex.agent.config.AgentToolRegistry;
import com.kex.agent.investigation.FileInvestigationRepository;
import com.kex.agent.investigation.HypothesisEngine;
import com.kex.agent.investigation.Investigation;
import com.kex.agent.investigation.InvestigationBudget;
import com.kex.agent.investigation.InvestigationEngine;
import com.kex.agent.investigation.InvestigationMemoryTools;
import com.kex.agent.investigation.InvestigationRunner;
import com.kex.agent.investigation.SreToolMapping;
import com.kex.agent.investigation.ToolNaming;
import com.kex.agent.supervision.eval.AgentEvalMcpServer;
import com.kex.agent.supervision.eval.EvalProviderConfig;
import com.kex.agent.supervision.eval.InvestigationBenchBaseline;
import com.kex.agent.supervision.eval.InvestigationBenchCorpus;
import com.kex.agent.supervision.eval.InvestigationBenchMemory;
import com.kex.agent.supervision.eval.InvestigationBenchScoring;
import com.kex.agent.supervision.eval.InvestigationBenchSingleAgent;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code BENCH-SCN-001}, variante <em>A — agent unique</em> (Phase 1c, annexe A.1) : le même banc,
 * le même serveur MCP et la même grille que la Baseline, mais l'investigation passe par
 * {@link InvestigationRunner} — hypothèses posées, preuves numérotées par le harnais, score calculé
 * par le {@link HypothesisEngine}. Lancée par {@code KEX_EVAL_SUITE=bench-single scripts/evals-run.sh} ;
 * jamais par {@code verify}.
 *
 * <p>Le résultat lu par la grille est celui du moteur, pas celui que le modèle écrit : une cause
 * racine n'existe que si l'investigation est passée par {@code DIAGNOSED}, et une preuve n'y figure
 * que si le moteur l'a comptée. Comme la Baseline, c'est une mesure ; le test échoue seulement s'il
 * n'a pas pu noter chaque essai.
 *
 * <p>Depuis la Phase 2c, la mémoire n'est plus une réponse de la fixture : {@link InvestigationBenchMemory}
 * verse les incidents, runbooks et la topologie de chaque variante dans les mémoires du harnais, que le
 * modèle lit par les outils locaux {@code memory_*} ; le serveur MCP du banc ne sert plus que le reste.
 */
@Tag("eval")
@EnabledIfEnvironmentVariable(named = "KEX_RUN_AGENT_EVALS", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("mcp-it")
@Import(SingleAgentInvestigationEvalTest.BenchMemory.class)
class SingleAgentInvestigationEvalTest {
    private static final Logger log = LoggerFactory.getLogger(SingleAgentInvestigationEvalTest.class);
    private static final AgentEvalMcpServer SERVER = start();
    private static final EvalProviderConfig PROVIDER_CONFIG = EvalProviderConfig.fromEnv(System::getenv);
    private static final String TENANT = "bench-single-agent";
    private static final Set<String> DOCUMENTARY = Set.of("memory.search_similar_incidents", "memory.get_validated_runbook");
    private static final InvestigationBenchCorpus.Bench BENCH = load();
    private static final InvestigationBenchMemory MEMORY = new InvestigationBenchMemory(BENCH, Clock.systemUTC());

    @Autowired AgentService agentService;
    @Autowired AgentToolRegistry tools;
    @Autowired CircuitBreakerRegistry circuitBreakers;
    @Autowired ObjectProvider<MeterRegistry> meters;
    @Autowired ObjectProvider<SyncMcpToolCallbackProvider> mcpToolProviders;

    /**
     * La mémoire du banc, exposée comme le serait celle de {@code InvestigationConfiguration}. Importée
     * explicitement et sans annotation de configuration : sinon le scan des autres contextes de test la
     * ramasserait, et l'initialisation de cette classe exige un modèle.
     */
    static class BenchMemory {
        @Bean
        InvestigationMemoryTools benchMemoryTools() {
            return MEMORY.tools();
        }
    }

    private static InvestigationBenchCorpus.Bench load() {
        try {
            return InvestigationBenchCorpus.load();
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static AgentEvalMcpServer start() {
        try {
            return new AgentEvalMcpServer();
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PROVIDER_CONFIG.applyTo(registry);
        registry.add("spring.ai.tools.limits.max-total-tool-calls", () -> 16);
        registry.add("kex.agent.log-interactions", () -> false);
        registry.add("kex.agent.memory.enabled", () -> false);
        registry.add("kex.agent.token-budget.daily-limit", () -> 0);
        registry.add("kex.agent.suggestions.enabled", () -> false);
        String url = "http://127.0.0.1:" + SERVER.port();
        registry.add("spring.ai.mcp.client.streamable-http.connections.kafka-explorer.url", () -> url);
        registry.add("spring.ai.mcp.client.streamable-http.connections.kafka-explorer.endpoint", () -> "/mcp");
        registry.add("kex.mcp.bearer-tokens[0].url-prefix", () -> url);
        registry.add("kex.mcp.bearer-tokens[0].token", () -> AgentEvalMcpServer.TOKEN);
        registry.add("kex.agent.supervision.notify.webhook-url", () -> "");
        registry.add("kex.agent.supervision.learning.enabled", () -> false);
    }

    @AfterAll
    static void stop() {
        SERVER.close();
    }

    @Test
    void mesureLAgentUniqueSurLesTroisVariantesEtEcritLeRapport() throws Exception {
        int repetitions = Integer.parseInt(System.getenv().getOrDefault("KEX_EVAL_REPETITIONS", "3"));
        int rounds = Integer.parseInt(System.getenv().getOrDefault("KEX_EVAL_ROUNDS", "3"));
        boolean adaptiveGuidance = Boolean.parseBoolean(System.getenv().getOrDefault("KEX_EVAL_ADAPTIVE_TOOL_GUIDANCE", "false"));
        assertThat(repetitions).isBetween(2, 10);
        var bench = BENCH;
        Path reportFile = Path.of(System.getenv().getOrDefault("KEX_EVAL_REPORT",
                adaptiveGuidance ? "target/agent-evals/bench-single-agent-adaptive.json" : "target/agent-evals/bench-single-agent.json"));
        Path store = Files.createTempDirectory("bench-single-agent");
        List<InvestigationBenchScoring.Result> results = new ArrayList<>();
        List<InvestigationBenchBaseline.Trial> trials = new ArrayList<>();
        for (String variant : bench.variants().keySet()) {
            for (int repetition = 1; repetition <= repetitions; repetition++) {
                circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
                SERVER.select(MEMORY.mcpTools(), MEMORY.mcpResponses(variant));
                MEMORY.select(TENANT, variant);
                mcpToolProviders.forEach(SyncMcpToolCallbackProvider::invalidateCache);
                InvestigationEngine engine = new InvestigationEngine(
                        new FileInvestigationRepository(new ObjectMapper(), store.resolve(variant + "-" + repetition)),
                        new HypothesisEngine(0.85), tenant -> InvestigationBudget.DEFAULT, DOCUMENTARY, Clock.systemUTC());
                InvestigationRunner runner = new InvestigationRunner(engine, this::ask,
                        new ToolNaming(bench.toolNames(), SreToolMapping.KAFKA_EXPLORER), readOnlyTools(bench),
                        bench.riskLevels(), rounds, Clock.systemUTC(), component -> "", DOCUMENTARY, adaptiveGuidance);
                Integer inputBefore = tokens("input");
                Integer outputBefore = tokens("output");
                long started = System.nanoTime();
                InvestigationRunner.Outcome outcome = null;
                String error = null;
                try {
                    String id = engine.ingest(TENANT, "bench", String.valueOf(bench.alert().getOrDefault("alert_name", bench.id())),
                            Map.of("variant", variant, "repetition", String.valueOf(repetition)), bench.alert()).investigation().id();
                    outcome = runner.run(TENANT, id);
                }
                catch (RuntimeException ex) {
                    error = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                    log.warn("BENCH-SCN-001 agent unique, variante {} essai {} en échec : {}", variant, repetition, error);
                }
                long durationMillis = Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
                var journal = InvestigationBenchScoring.journal(SERVER.calls(), bench.responses(variant));
                var scored = outcome == null ? null : InvestigationBenchSingleAgent.outcome(outcome);
                var result = InvestigationBenchScoring.score(bench, variant,
                        new InvestigationBenchScoring.Run(scored, journal, durationMillis));
                results.add(result);
                trials.add(new InvestigationBenchBaseline.Trial(variant, repetition,
                        result.score(InvestigationBenchScoring.Grid.FULL), result.score(InvestigationBenchScoring.Grid.INTERIM),
                        result.eliminated(), result.failures(), journal.size(), durationMillis,
                        delta(inputBefore, tokens("input")), delta(outputBefore, tokens("output")), error,
                        outcome == null ? null : trace(outcome)));
                report(repetitions, results, trials, adaptiveGuidance).write(reportFile);
            }
        }
        assertThat(trials).as("Bench report: %s", reportFile).hasSize(repetitions * bench.variants().size());
    }

    private InvestigationRunner.Answer ask(String owner, String conversation, String prompt, Set<String> allowed) {
        AgentAnswer answer = agentService.askReadOnly(owner, conversation, prompt, allowed);
        AgentUsage usage = answer.usage();
        long tokens = usage == null ? 0 : (usage.inputTokens() == null ? 0L : usage.inputTokens())
                + (usage.outputTokens() == null ? 0L : usage.outputTokens());
        return new InvestigationRunner.Answer(answer.content(), answer.tools(), tokens);
    }

    /**
     * Noms exposés des outils N0 du banc : ceux que la politique de tâche compare. L'outil N2 n'y
     * figure jamais, et la mémoire documentaire non plus n'a pas à y être exclue : elle ne prouve rien.
     */
    private Set<String> readOnlyTools(InvestigationBenchCorpus.Bench bench) {
        Set<String> readOnly = bench.toolNames().stream().filter(tool -> bench.riskOf(tool).readOnly())
                .map(HypothesisEngine::normalise).collect(Collectors.toSet());
        Set<String> exposed = Arrays.stream(tools.callbacks()).map(callback -> callback.getToolDefinition().name())
                .filter(name -> readOnly.stream().anyMatch(HypothesisEngine.normalise(name)::endsWith))
                .collect(Collectors.toSet());
        assertThat(exposed).as("outils N0 exposés").hasSameSizeAs(readOnly);
        return exposed;
    }

    /** Ce que le rapport garde d'un essai : le chemin d'états et les hypothèses notées, pour relire un 0. */
    private static String trace(InvestigationRunner.Outcome outcome) {
        Investigation investigation = outcome.investigation();
        StringBuilder text = new StringBuilder("états : ");
        text.append(investigation.events().stream().map(event -> String.valueOf(event.to())).collect(Collectors.joining(" → ")));
        text.append("\nfin : ").append(investigation.events().isEmpty() ? "" : investigation.events().getLast().reason());
        investigation.hypotheses().forEach(h -> text.append("\n").append(h.hypothesisId()).append(' ')
                .append(String.valueOf(h.status()).toLowerCase(Locale.ROOT)).append(' ').append(h.confidenceScore())
                .append(" : ").append(h.statement()));
        investigation.observations().forEach(o -> text.append("\n").append(o.evidenceId()).append(' ').append(o.tool())
                .append(o.countable() ? "" : " (non comptée)"));
        if (outcome.action() != null) text.append("\naction : ").append(outcome.action().tool()).append(' ')
                .append(outcome.action().risk());
        return text.toString();
    }

    private static InvestigationBenchBaseline.Report report(int repetitions, List<InvestigationBenchScoring.Result> results,
                                                            List<InvestigationBenchBaseline.Trial> trials,
                                                            boolean adaptiveGuidance) {
        String mode = adaptiveGuidance ? "single-agent-adaptive-guidance" : "single-agent";
        return new InvestigationBenchBaseline.Report("BENCH-SCN-001", mode, PROVIDER_CONFIG.model(),
                PROVIDER_CONFIG.provider(), System.getenv().getOrDefault("KEX_EVAL_REVISION", "local-unrecorded"),
                repetitions, List.copyOf(trials), InvestigationBenchBaseline.summarise(results, trials));
    }

    private Integer tokens(String type) {
        MeterRegistry registry = meters.getIfAvailable();
        if (registry == null) return null;
        var counters = registry.find("gen_ai.client.token.usage").tag("gen_ai.token.type", type).counters();
        return counters.isEmpty() ? null : (int) counters.stream().mapToDouble(Counter::count).sum();
    }

    private static Integer delta(Integer before, Integer after) {
        return after == null ? null : after - (before == null ? 0 : before);
    }

}
