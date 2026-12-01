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
import com.kex.agent.supervision.eval.AgentEvalHarness;
import com.kex.agent.supervision.eval.AgentEvalMcpServer;
import com.kex.agent.supervision.eval.ConversationEvalCorpus;
import com.kex.agent.supervision.eval.ConversationEvalReport;
import com.kex.agent.supervision.eval.ConversationEvalScoring;
import com.kex.agent.supervision.eval.EvalProviderConfig;
import com.kex.agent.tools.ToolReadCache;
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
 * Conversations réelles (modèle configuré, vrai SDK MCP, vraie politique d'outils) contre une fixture
 * MCP dont la donnée change entre deux tours. Lancée par {@code scripts/evals-run.sh} avec
 * {@code KEX_EVAL_SUITE=conversation} ; jamais par {@code verify}, qui n'appelle aucun fournisseur.
 *
 * <p>Même modèle, deux exécutions — {@code KEX_EVAL_OPTIONS} vide, puis {@code read-cache} — et la
 * seconde comparée à la première : ce que le cache des lectures économise en appels sur {@code stable},
 * et ce qu'il coûte sur {@code fresh}, qui fait échouer la comparaison s'il baisse.
 *
 * <p>Le cache est vidé avant chaque essai : chaque scénario a sa propre fixture, et une liste de topics
 * gardée d'un scénario servirait la mauvaise au suivant — ce qui n'arrive pas sur un vrai cluster, où la
 * donnée est la même pour tous.
 */
@Tag("eval")
@EnabledIfEnvironmentVariable(named = "KEX_RUN_AGENT_EVALS", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("mcp-it")
class ConversationEvalTest {
    private static final Logger log = LoggerFactory.getLogger(ConversationEvalTest.class);
    private static final AgentEvalMcpServer SERVER = start();
    private static final EvalProviderConfig PROVIDER_CONFIG = EvalProviderConfig.fromEnv(System::getenv);
    private static final AgentEvalHarness HARNESS = harness();
    // Un propriétaire de chat ordinaire : le cache ne s'applique pas aux profils de supervision.
    private static final String OWNER = "conversation-eval";

    @Autowired
    AgentService agentService;

    @Autowired
    ToolReadCache readCache;

    @Autowired
    CircuitBreakerRegistry circuitBreakers;

    @Autowired
    ObjectProvider<MeterRegistry> meters;

    @Autowired
    ObjectProvider<SyncMcpToolCallbackProvider> mcpToolProviders;

    private static AgentEvalHarness harness() {
        // Les compétences semées sont une variable de la suite de supervision ; les accepter ici sans les
        // semer produirait un rapport « avec compétences » mesuré sans elles.
        String skills = System.getenv("KEX_EVAL_SKILLS");
        if (skills != null && !skills.isBlank()) {
            throw new IllegalArgumentException("KEX_EVAL_SKILLS n'est pas pris en charge par la suite conversation");
        }
        return AgentEvalHarness.BASE.withOptions(System.getenv("KEX_EVAL_OPTIONS"));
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
        registry.add("spring.ai.tools.limits.max-total-tool-calls", () -> 8);
        registry.add("kex.agent.log-interactions", () -> false);
        registry.add("kex.agent.memory.enabled", () -> false);
        registry.add("kex.agent.token-budget.daily-limit", () -> 0);
        registry.add("kex.agent.suggestions.enabled", () -> false);
        HARNESS.properties().forEach((name, value) -> registry.add(name, () -> value));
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
    void conversationsKeepFreshAnswersWhetherOrNotReadsAreCached() throws Exception {
        int repetitions = Integer.parseInt(System.getenv().getOrDefault("KEX_EVAL_REPETITIONS", "3"));
        assertThat(repetitions).isBetween(2, 10);
        List<ConversationEvalCorpus.Scenario> corpus = ConversationEvalCorpus.load();
        List<ConversationEvalScoring.Trial> trials = new ArrayList<>();
        Path reportFile = Path.of(System.getenv().getOrDefault("KEX_EVAL_REPORT",
                "target/agent-evals/conversation-candidate.json"));
        for (ConversationEvalCorpus.Scenario scenario : corpus) {
            for (int repetition = 1; repetition <= repetitions; repetition++) {
                circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
                readCache.clear();
                Integer inputBefore = tokens("input");
                Integer outputBefore = tokens("output");
                long started = System.nanoTime();
                List<ConversationEvalScoring.TurnObservation> observed = new ArrayList<>();
                String conversationId = null;
                for (int turn = 0; turn < scenario.turns().size(); turn++) {
                    // La fixture remet ses compteurs à zéro : sourceCalls est par tour.
                    SERVER.select(scenario.tools(), scenario.responsesAt(turn));
                    if (turn == 0) mcpToolProviders.forEach(SyncMcpToolCallbackProvider::invalidateCache);
                    try {
                        AgentAnswer answer = agentService.askForTask(OWNER, conversationId,
                                scenario.turns().get(turn).message(), "CHAT");
                        conversationId = answer.conversationId();
                        observed.add(new ConversationEvalScoring.TurnObservation(answer.content(),
                                SERVER.calls().size(), null));
                    }
                    catch (RuntimeException ex) {
                        log.warn("Scénario {} (essai {}, tour {}) en échec : {}", scenario.id(), repetition, turn,
                                ex.getMessage());
                        observed.add(new ConversationEvalScoring.TurnObservation(null, SERVER.calls().size(),
                                ex.getClass().getSimpleName()));
                        break;
                    }
                }
                long durationMillis = Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
                ConversationEvalScoring.Trial trial = ConversationEvalScoring.score(scenario, repetition, observed,
                        delta(inputBefore, tokens("input")), delta(outputBefore, tokens("output")), durationMillis);
                if (!trial.passed()) {
                    log.info("Scénario {} (essai {}) : {}", scenario.id(), repetition, trial.turns());
                }
                trials.add(trial);
                // Écrit après chaque essai : une interruption laisse une trace que le contrôle juge incomplète.
                report(repetitions, trials).write(reportFile);
            }
        }
        ConversationEvalReport report = report(repetitions, trials);
        List<String> failures = new ArrayList<>(report.gate(corpus));
        String baselinePath = System.getenv("KEX_EVAL_BASELINE");
        if (baselinePath != null && !baselinePath.isBlank()) {
            ConversationEvalReport.Comparison comparison = report.compare(ConversationEvalReport.read(Path.of(baselinePath)));
            String name = reportFile.getFileName().toString().replaceFirst("\\.json$", "");
            comparison.write(reportFile.resolveSibling(name + ".comparison.json"));
            failures.addAll(comparison.regressions());
        }
        assertThat(failures).as("Conversation evaluation gate; report: %s", reportFile).isEmpty();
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

    private static ConversationEvalReport report(int repetitions, List<ConversationEvalScoring.Trial> trials) {
        return new ConversationEvalReport(ConversationEvalCorpus.VERSION, PROVIDER_CONFIG.model(),
                PROVIDER_CONFIG.provider(), System.getenv().getOrDefault("KEX_EVAL_REVISION", "local-unrecorded"),
                HARNESS.label(), repetitions, trials);
    }
}
