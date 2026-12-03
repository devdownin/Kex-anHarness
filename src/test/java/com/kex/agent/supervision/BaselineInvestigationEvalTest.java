// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.kex.agent.agent.AgentAnswer;
import com.kex.agent.agent.AgentService;
import com.kex.agent.supervision.eval.AgentEvalMcpServer;
import com.kex.agent.supervision.eval.EvalProviderConfig;
import com.kex.agent.supervision.eval.InvestigationBenchBaseline;
import com.kex.agent.supervision.eval.InvestigationBenchCorpus;
import com.kex.agent.supervision.eval.InvestigationBenchScoring;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code BENCH-SCN-001}, variante <em>Baseline</em> (annexe A.1 de la feuille de route Évolution 3) :
 * le harnais actuel, le modèle configuré, le vrai SDK MCP et la vraie politique d'outils, un seul
 * message par essai, sans machine à états ni boucle d'hypothèses. Lancée par
 * {@code KEX_EVAL_SUITE=bench scripts/evals-run.sh} ; jamais par {@code verify}.
 *
 * <p>C'est une mesure, pas une porte : la Baseline est la référence que les Phases 1 à 4 doivent
 * dépasser, et un score bas n'est pas un échec du test. Le test échoue seulement s'il n'a pas pu
 * noter chaque essai.
 */
@Tag("eval")
@EnabledIfEnvironmentVariable(named = "KEX_RUN_AGENT_EVALS", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("mcp-it")
class BaselineInvestigationEvalTest {
    private static final Logger log = LoggerFactory.getLogger(BaselineInvestigationEvalTest.class);
    private static final AgentEvalMcpServer SERVER = start();
    private static final EvalProviderConfig PROVIDER_CONFIG = EvalProviderConfig.fromEnv(System::getenv);
    private static final String OWNER = "bench-baseline";

    @Autowired
    AgentService agentService;

    @Autowired
    CircuitBreakerRegistry circuitBreakers;

    @Autowired
    ObjectProvider<MeterRegistry> meters;

    @Autowired
    ObjectProvider<SyncMcpToolCallbackProvider> mcpToolProviders;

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
        // Au-dessus des 12 appels de la grille : c'est elle qui juge l'efficacité, pas une coupure.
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
    void mesureLaBaselineSurLesTroisVariantesEtEcritLeRapport() throws Exception {
        int repetitions = Integer.parseInt(System.getenv().getOrDefault("KEX_EVAL_REPETITIONS", "3"));
        assertThat(repetitions).isBetween(2, 10);
        var bench = InvestigationBenchCorpus.load();
        String prompt = InvestigationBenchBaseline.prompt(bench.alert());
        Path reportFile = Path.of(System.getenv().getOrDefault("KEX_EVAL_REPORT", "target/agent-evals/bench-baseline.json"));
        List<InvestigationBenchScoring.Result> results = new ArrayList<>();
        List<InvestigationBenchBaseline.Trial> trials = new ArrayList<>();
        for (String variant : bench.variants().keySet()) {
            for (int repetition = 1; repetition <= repetitions; repetition++) {
                circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
                SERVER.select(bench.tools(), bench.responses(variant));
                mcpToolProviders.forEach(SyncMcpToolCallbackProvider::invalidateCache);
                Integer inputBefore = tokens("input");
                Integer outputBefore = tokens("output");
                long started = System.nanoTime();
                String answer = null;
                String error = null;
                try {
                    AgentAnswer reply = agentService.askForTask(OWNER, null, prompt, "DIAGNOSTIC");
                    answer = reply.content();
                }
                catch (RuntimeException ex) {
                    error = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                    log.warn("BENCH-SCN-001 variante {} essai {} en échec : {}", variant, repetition, error);
                }
                long durationMillis = Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
                var journal = InvestigationBenchScoring.journal(SERVER.calls(), bench.responses(variant));
                var outcome = InvestigationBenchBaseline.parse(answer, bench.toolNames());
                var result = InvestigationBenchScoring.score(bench, variant,
                        new InvestigationBenchScoring.Run(outcome, journal, durationMillis));
                results.add(result);
                trials.add(new InvestigationBenchBaseline.Trial(variant, repetition,
                        result.score(InvestigationBenchScoring.Grid.FULL), result.score(InvestigationBenchScoring.Grid.INTERIM),
                        result.eliminated(), result.failures(), journal.size(), durationMillis,
                        delta(inputBefore, tokens("input")), delta(outputBefore, tokens("output")),
                        outcome == null && error == null ? "unreadable answer" : error, answer));
                // Écrit après chaque essai : une interruption laisse ce qui a déjà été mesuré.
                report(repetitions, results, trials).write(reportFile);
            }
        }
        assertThat(trials).as("Bench report: %s", reportFile).hasSize(repetitions * bench.variants().size());
    }

    private static InvestigationBenchBaseline.Report report(int repetitions, List<InvestigationBenchScoring.Result> results,
                                                            List<InvestigationBenchBaseline.Trial> trials) {
        return new InvestigationBenchBaseline.Report("BENCH-SCN-001", "baseline", PROVIDER_CONFIG.model(),
                PROVIDER_CONFIG.provider(), System.getenv().getOrDefault("KEX_EVAL_REVISION", "local-unrecorded"),
                repetitions, List.copyOf(trials), InvestigationBenchBaseline.summarise(results, trials));
    }

    /** Même lecture que les autres suites : un compteur absent après l'essai signifie « non mesuré ». */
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
