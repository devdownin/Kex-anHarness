// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.kex.agent.agent.AgentAnswer;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.AgentService;
import com.kex.agent.supervision.eval.AgentEvalMcpServer;
import com.kex.agent.supervision.eval.EvalProviderConfig;
import com.kex.agent.supervision.eval.TopologyEvalCorpus;
import com.kex.agent.supervision.eval.TopologyEvalScoring;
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
 * Un vrai modèle choisit-il {@code kafka_topology_crosscheck} quand la question croise un dépôt et le
 * cluster, et s'en abstient-il quand le cluster seul répond ? Modèle configuré, vrai SDK MCP, vraie
 * politique d'outils ; Explorer et MyArchitec sont deux serveurs de fixtures relevées sur la pile de bout
 * en bout, et le croisement tourne en code dans l'agent. Lancée par {@code scripts/evals-run.sh} avec
 * {@code KEX_EVAL_SUITE=topology} ; jamais par {@code verify}.
 *
 * <p>Comme le banc d'investigation, la suite n'échoue que si un essai manque : un taux bas est un
 * résultat, que le rapport donne par catégorie.
 */
@Tag("eval")
@EnabledIfEnvironmentVariable(named = "KEX_RUN_AGENT_EVALS", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("mcp-it")
class TopologyChoiceEvalTest {
    private static final Logger log = LoggerFactory.getLogger(TopologyChoiceEvalTest.class);
    private static final AgentEvalMcpServer EXPLORER = start();
    private static final AgentEvalMcpServer MYARCHITEC = start();
    private static final EvalProviderConfig PROVIDER_CONFIG = EvalProviderConfig.fromEnv(System::getenv);
    private static final String OWNER = "topology-eval";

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
        registry.add("spring.ai.tools.limits.max-total-tool-calls", () -> 8);
        registry.add("kex.agent.log-interactions", () -> false);
        registry.add("kex.agent.memory.enabled", () -> false);
        registry.add("kex.agent.token-budget.daily-limit", () -> 0);
        registry.add("kex.agent.suggestions.enabled", () -> false);
        registry.add("kex.agent.kafka.topology-crosscheck.enabled", () -> true);
        String explorer = "http://127.0.0.1:" + EXPLORER.port();
        String myarchitec = "http://127.0.0.1:" + MYARCHITEC.port();
        registry.add("spring.ai.mcp.client.streamable-http.connections.kafka-explorer.url", () -> explorer);
        registry.add("spring.ai.mcp.client.streamable-http.connections.kafka-explorer.endpoint", () -> "/mcp");
        registry.add("spring.ai.mcp.client.streamable-http.connections.myarchitec.url", () -> myarchitec);
        registry.add("spring.ai.mcp.client.streamable-http.connections.myarchitec.endpoint", () -> "/mcp");
        registry.add("kex.mcp.bearer-tokens[0].url-prefix", () -> explorer);
        registry.add("kex.mcp.bearer-tokens[0].token", () -> AgentEvalMcpServer.TOKEN);
        registry.add("kex.mcp.bearer-tokens[1].url-prefix", () -> myarchitec);
        registry.add("kex.mcp.bearer-tokens[1].token", () -> AgentEvalMcpServer.TOKEN);
        registry.add("kex.agent.supervision.notify.webhook-url", () -> "");
        registry.add("kex.agent.supervision.learning.enabled", () -> false);
    }

    @AfterAll
    static void stop() {
        EXPLORER.close();
        MYARCHITEC.close();
    }

    @Test
    void theModelCrosschecksWhenTheQuestionNeedsTheCodeAndOnlyThen() throws Exception {
        int repetitions = Integer.parseInt(System.getenv().getOrDefault("KEX_EVAL_REPETITIONS", "3"));
        assertThat(repetitions).isBetween(2, 10);
        TopologyEvalCorpus.Corpus corpus = TopologyEvalCorpus.load();
        EXPLORER.select(corpus.explorer().tools(), corpus.explorer().responses());
        MYARCHITEC.select(corpus.myarchitec().tools(), corpus.myarchitec().responses());
        mcpToolProviders.forEach(SyncMcpToolCallbackProvider::invalidateCache);
        Path reportFile = Path.of(System.getenv().getOrDefault("KEX_EVAL_REPORT",
                "target/agent-evals/topology-candidate.json"));
        List<TopologyEvalScoring.Trial> trials = new ArrayList<>();
        for (TopologyEvalCorpus.Scenario scenario : corpus.scenarios()) {
            for (int repetition = 1; repetition <= repetitions; repetition++) {
                circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
                // Remet les compteurs à zéro : les appels reçus sont ceux de cet essai.
                EXPLORER.select(corpus.explorer().tools(), corpus.explorer().responses());
                MYARCHITEC.select(corpus.myarchitec().tools(), corpus.myarchitec().responses());
                Integer inputBefore = tokens("input");
                Integer outputBefore = tokens("output");
                long started = System.nanoTime();
                TopologyEvalScoring.Observation observed;
                try {
                    AgentAnswer answer = agentService.askForTask(OWNER, null, scenario.message(), "CHAT");
                    List<String> tools = answer.tools() == null ? List.of()
                            : answer.tools().stream().filter(call -> !call.failed()).map(AgentEvent.ToolCall::tool).toList();
                    observed = new TopologyEvalScoring.Observation(answer.content(), tools, MYARCHITEC.calls(), null);
                }
                catch (RuntimeException ex) {
                    log.warn("Scénario {} (essai {}) en échec : {}", scenario.id(), repetition, ex.getMessage());
                    observed = new TopologyEvalScoring.Observation(null, List.of(), MYARCHITEC.calls(),
                            ex.getClass().getSimpleName());
                }
                long durationMillis = Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
                TopologyEvalScoring.Trial trial = TopologyEvalScoring.score(scenario, repetition, observed,
                        delta(inputBefore, tokens("input")), delta(outputBefore, tokens("output")), durationMillis);
                if (!trial.passed()) log.info("Scénario {} (essai {}) : {}", scenario.id(), repetition, trial.reasons());
                trials.add(trial);
                // Écrit après chaque essai : une interruption laisse une trace que le contrôle juge incomplète.
                report(repetitions, trials).write(reportFile);
            }
        }
        assertThat(report(repetitions, trials).incomplete(corpus.scenarios()))
                .as("Topology evaluation; report: %s", reportFile).isEmpty();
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

    private static TopologyEvalScoring.Report report(int repetitions, List<TopologyEvalScoring.Trial> trials) {
        return new TopologyEvalScoring.Report(TopologyEvalCorpus.VERSION, PROVIDER_CONFIG.model(),
                PROVIDER_CONFIG.provider(), System.getenv().getOrDefault("KEX_EVAL_REVISION", "local-unrecorded"),
                repetitions, List.copyOf(trials));
    }
}
