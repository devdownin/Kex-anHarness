// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import com.kex.agent.config.AgentProperties;
import com.kex.agent.memory.DurableContext;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.LongTermMemoryService;
import com.kex.agent.tools.ToolSelectionService;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import reactor.core.publisher.Sinks;

@Service
public class AgentService {

    private static final String INTERNAL_OWNER = "kex-internal";

    /**
     * Clé dans le {@code ToolContext} portant l'identité de conversation, lue par les outils
     * locaux (mémoire) qui doivent savoir de quel échange provient un souvenir. Le préfixe
     * {@code kex.} est filtré avant l'envoi au serveur MCP, comme {@link ToolCallRecorder#CONTEXT_KEY}.
     */
    public static final String CONVERSATION_ID_CONTEXT_KEY = "kex.conversation-id";

    private static final Set<String> VALID_TASKS = java.util.Arrays.stream(com.kex.agent.config.LlmRoutingProperties.Task.values())
            .map(Enum::name)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());

    private final ChatClient chatClient;
    private final ChatMemory chatMemory;
    private final Duration timeout;
    private final String systemPrompt;
    private final CircuitBreaker modelCircuitBreaker;
    private final TokenBudgetService tokenBudget;
    private final LongTermMemoryService longTermMemory;
    private final ToolSelectionService toolSelection;
    private com.kex.agent.knowledge.KnowledgeService knowledge;
    private com.kex.agent.harness.HarnessTools harness;
    private com.kex.agent.harness.StoredToolResults storedResults;
    private com.kex.agent.harness.HarnessProperties harnessProperties;
    private int maxTotalToolCalls = 20;
    @Autowired
    void harness(com.kex.agent.harness.HarnessTools harness, com.kex.agent.harness.StoredToolResults storedResults) {
        this.harness = harness; this.storedResults = storedResults;
    }
    @Autowired
    void harnessProperties(
            org.springframework.beans.factory.ObjectProvider<com.kex.agent.harness.HarnessProperties> provider,
            @org.springframework.beans.factory.annotation.Value("${spring.ai.tools.limits.max-total-tool-calls:20}") int maxTotalToolCalls) {
        harnessProperties(provider.getIfAvailable(), maxTotalToolCalls);
    }
    void harnessProperties(com.kex.agent.harness.HarnessProperties properties, int maxTotalToolCalls) {
        this.harnessProperties = properties;
        this.maxTotalToolCalls = maxTotalToolCalls;
    }
    private org.springframework.beans.factory.ObjectProvider<com.kex.agent.supervision.SupervisionService> supervision;
    /**
     * Les décisions en attente, lisibles par l'agent pour qui peut déjà les lire dans la Control
     * Center. Fournisseur paresseux : la supervision dépend elle-même de ce service.
     */
    @Autowired(required = false)
    void supervision(org.springframework.beans.factory.ObjectProvider<com.kex.agent.supervision.SupervisionService> provider) {
        supervision = provider;
    }
    private com.kex.agent.kafka.TopologyCrosscheckService topology;
    /** Le croisement topologie déclarée / observée : offert seulement s'il est activé. */
    @Autowired
    void topology(org.springframework.beans.factory.ObjectProvider<com.kex.agent.kafka.TopologyCrosscheckService> provider) {
        topology = provider.getIfAvailable();
    }
    void topology(com.kex.agent.kafka.TopologyCrosscheckService service) {
        topology = service;
    }
    private SurfaceComposer surfaces;
    /** Vues A2UI des résultats d'outils : absentes tant que {@code kex.ui.a2ui.enabled} est faux. */
    @Autowired
    void surfaces(org.springframework.beans.factory.ObjectProvider<SurfaceComposer> provider) {
        surfaces = provider.getIfAvailable();
    }
    void surfaces(SurfaceComposer composer) {
        surfaces = composer;
    }
    private com.kex.agent.mcp.McpToolCatalog mcp;
    /** Le catalogue MCP sait quelle connexion manque, et pourquoi : la sélection n'en voit que l'absence. */
    @Autowired
    void mcp(org.springframework.beans.factory.ObjectProvider<com.kex.agent.mcp.McpToolCatalog> provider) {
        mcp = provider.getIfAvailable();
    }
    void mcp(com.kex.agent.mcp.McpToolCatalog catalog) {
        mcp = catalog;
    }
    @Autowired
    void knowledge(org.springframework.beans.factory.ObjectProvider<com.kex.agent.knowledge.KnowledgeService> provider) {
        knowledge = provider.getIfAvailable();
    }
    private com.kex.agent.harness.SessionDeltaTracker deltaTracker;
    /** Déduplication de session (--delta) du contexte durable et documentaire (opt-in). */
    @Autowired(required = false)
    void deltaTracker(org.springframework.beans.factory.ObjectProvider<com.kex.agent.harness.SessionDeltaTracker> provider) {
        deltaTracker = provider.getIfAvailable();
    }
    void deltaTracker(com.kex.agent.harness.SessionDeltaTracker tracker) {
        deltaTracker = tracker;
    }
    private com.kex.agent.config.LlmRoutingProperties routingProperties;
    /** Palier de capacité modèle par tâche pour adapter le gabarit de contexte durable. */
    @Autowired(required = false)
    void routingProperties(org.springframework.beans.factory.ObjectProvider<com.kex.agent.config.LlmRoutingProperties> provider) {
        routingProperties = provider.getIfAvailable();
    }
    void routingProperties(com.kex.agent.config.LlmRoutingProperties routing) {
        routingProperties = routing;
    }

    @Autowired
    AgentService(ChatClient chatClient, ChatMemory chatMemory, AgentProperties properties,
                CircuitBreakerRegistry circuitBreakerRegistry, TokenBudgetService tokenBudget,
                org.springframework.beans.factory.ObjectProvider<LongTermMemoryService> longTermMemory,
                ToolSelectionService toolSelection) {
        this(chatClient, chatMemory, properties, circuitBreakerRegistry, tokenBudget,
                longTermMemory.getIfAvailable(), toolSelection);
    }

    AgentService(ChatClient chatClient, ChatMemory chatMemory, AgentProperties properties,
                 CircuitBreakerRegistry circuitBreakerRegistry, TokenBudgetService tokenBudget,
                 org.springframework.beans.factory.ObjectProvider<LongTermMemoryService> longTermMemory) {
        this(chatClient, chatMemory, properties, circuitBreakerRegistry, tokenBudget,
                longTermMemory.getIfAvailable(), null);
    }

    /** Compatibility constructor for focused unit tests and minimal embedding applications. */
    AgentService(ChatClient chatClient, ChatMemory chatMemory, AgentProperties properties,
                 CircuitBreakerRegistry circuitBreakerRegistry, TokenBudgetService tokenBudget) {
        this(chatClient, chatMemory, properties, circuitBreakerRegistry, tokenBudget, (LongTermMemoryService) null, null);
    }

    private AgentService(ChatClient chatClient, ChatMemory chatMemory, AgentProperties properties,
                         CircuitBreakerRegistry circuitBreakerRegistry, TokenBudgetService tokenBudget,
                         LongTermMemoryService longTermMemory, ToolSelectionService toolSelection) {
        this.chatClient = chatClient;
        this.chatMemory = chatMemory;
        this.timeout = properties.requestTimeout();
        this.systemPrompt = properties.systemPrompt();
        this.modelCircuitBreaker = circuitBreakerRegistry.circuitBreaker("agent-model");
        this.tokenBudget = tokenBudget;
        this.longTermMemory = longTermMemory;
        this.toolSelection = toolSelection;
    }

    /**
     * Pas de réessai ici, contrairement aux appels MCP : un échange qui a déjà exécuté plusieurs
     * tours d'outils le rejouerait en entier, doublant les appels MCP faits jusque-là. Le
     * disjoncteur, lui, couvre les deux chemins — voir {@link #stream}.
     *
     * <p>La réponse complète est retenue plutôt que son seul texte : le motif d'arrêt et les
     * jetons consommés n'existent nulle part ailleurs à l'échelle d'un échange.
     */
    public AgentAnswer ask(String conversationId, String message) {
        return ask(INTERNAL_OWNER, conversationId, message);
    }

    public AgentAnswer ask(String owner, String conversationId, String message) {
        return askForTask(owner, conversationId, message, "CHAT");
    }

    public AgentAnswer askForTask(String owner, String conversationId, String message, String task) {
        return ask(conversation(owner, conversationId, task, null), message);
    }

    /** Only the server-configured allowlist can authorize tools for an unattended task. */
    public AgentAnswer askReadOnly(String owner, String conversationId, String message, Set<String> allowedTools) {
        return ask(conversation(owner, conversationId, "TRIAGE", Set.copyOf(allowedTools)), message);
    }

    /**
     * Une exécution de rejeu contrastif : même chemin que {@link #askReadOnly}, sous la même
     * allowlist de serveur, mais sans trace durable. Rien n'en entre en mémoire long-terme — un
     * rejeu n'est pas un échange avec quelqu'un, et son résumé {@code UNVERIFIED} se mêlerait à
     * ceux des vraies conversations — et sa fenêtre de conversation est purgée en sortie, puisque
     * personne d'autre n'en connaît l'identifiant.
     *
     * @param candidate la compétence en attente à injecter comme si elle était approuvée ;
     *                  {@code null} pour l'exécution de référence
     */
    public AgentProbe probe(String owner, String message, Set<String> allowedTools, LearningEntry candidate) {
        return probe(owner, message, allowedTools, candidate, null);
    }

    public AgentProbe probe(String owner, String message, Set<String> allowedTools, LearningEntry candidate,
                            String routeTask) {
        return probeTogether(owner, message, allowedTools,
                candidate == null ? java.util.List.of() : java.util.List.of(candidate), routeTask);
    }

    /**
     * @param candidates les compétences en attente injectées ensemble comme si elles étaient
     *                   approuvées ; vide pour l'exécution de référence
     */
    public AgentProbe probeTogether(String owner, String message, Set<String> allowedTools,
                                    java.util.List<LearningEntry> candidates) {
        return probeTogether(owner, message, allowedTools, candidates, null);
    }

    public AgentProbe probeTogether(String owner, String message, Set<String> allowedTools,
                                    java.util.List<LearningEntry> candidates, String routeTask) {
        String effectiveTask = StringUtils.hasText(routeTask) ? routeTask.strip() : "CHAT";
        Conversation probe = conversation(owner, null, effectiveTask, Set.copyOf(allowedTools)).probing(candidates);
        AgentAnswer answer = ask(probe, message);
        // Sur échec ou délai, `bounded` purge déjà — après la fin de la tâche orpheline pour un délai.
        forget(probe);
        return new AgentProbe(answer, java.util.List.copyOf(probe.skillsRead()));
    }

    private ToolCallRecorder newRecorder(Sinks.Many<AgentEvent> sink) {
        com.kex.agent.harness.ToolBudgetReminder reminder = null;
        if (harnessProperties != null && harnessProperties.budgetReminder() != null
                && harnessProperties.budgetReminder().enabled() && maxTotalToolCalls >= 4) {
            reminder = new com.kex.agent.harness.ToolBudgetReminder(
                    maxTotalToolCalls, harnessProperties.budgetReminder().triggerFraction());
        }
        return new ToolCallRecorder(sink, reminder, surfaces);
    }

    private AgentAnswer ask(Conversation conversation, String message) {
        ToolCallRecorder recorder = newRecorder(null);
        AgentExecution execution = new AgentExecution();
        ChatResponse response = bounded(conversation, execution, CircuitBreaker.decorateSupplier(modelCircuitBreaker,
                () -> request(conversation, message, recorder, execution).call().chatResponse()));
        AgentUsage usage = AgentUsage.from(response);
        String reason = finishReason(response);
        String content = text(response);
        if (harnessProperties != null && harnessProperties.completionGate() != null
                && harnessProperties.completionGate().enabled()) {
            var gate = new com.kex.agent.harness.CompletionGate(harnessProperties.completionGate().maxRejections());
            boolean toolsAvailable = conversation.allowedTools() == null || !conversation.allowedTools().isEmpty();
            int rejections = 0;
            while (true) {
                var decision = gate.evaluate(content, message, recorder.calls(), conversation.sources(),
                        toolsAvailable, rejections);
                if (!decision.intercept()) {
                    break;
                }
                rejections++;
                String guidance = decision.guidance();
                ChatResponse retry = bounded(conversation, execution, CircuitBreaker.decorateSupplier(
                        modelCircuitBreaker,
                        () -> request(conversation, guidance, recorder, execution).call().chatResponse()));
                usage = AgentUsage.from(retry);
                reason = finishReason(retry);
                content = text(retry);
            }
        }
        if (longTermMemory != null && conversation.remembered() && !isTruncated(reason)) {
            longTermMemory.recordSuccessfulTask(conversation.owner(), conversation.id(), message, content, recorder.calls());
        }
        return new AgentAnswer(conversation.id(), content, recorder.calls(), execution.modelUsage().complete(usage), reason,
                conversation.sources(), AnswerEvidence.check(content, message, recorder.calls(), conversation.sources()),
                execution.routingDecision().get(), recorder.surfaces(), execution.unavailable().get());
    }

    public AgentStructuredAnswer askStructured(String conversationId, String message,
                                               Map<String, Object> schema) {
        return askStructured(INTERNAL_OWNER, conversationId, message, schema);
    }

    public AgentStructuredAnswer askStructured(String owner, String conversationId, String message,
                                               Map<String, Object> schema) {
        return askStructuredForTask(owner, conversationId, message, schema, "DIAGNOSTIC");
    }

    public AgentStructuredAnswer askStructuredForTask(String owner, String conversationId, String message,
                                                      Map<String, Object> schema, String task) {
        String effectiveTask = (task == null || task.isBlank()) ? "DIAGNOSTIC" : task;
        return askStructured(conversation(owner, conversationId, effectiveTask, null), message, schema);
    }

    /** La liste vient du serveur ; vide, elle empêche tout appel pendant la planification. */
    public AgentStructuredAnswer askStructuredReadOnly(String owner, String conversationId, String message,
                                                       Map<String, Object> schema, Set<String> allowedTools) {
        return askStructuredReadOnlyForTask(owner, conversationId, message, schema, "DIAGNOSTIC", allowedTools);
    }

    /** Variante routée vers {@code task} sous liste blanche d'outils figée côté serveur. */
    public AgentStructuredAnswer askStructuredReadOnlyForTask(String owner, String conversationId, String message,
                                                              Map<String, Object> schema, String task,
                                                              Set<String> allowedTools) {
        String effectiveTask = (task == null || task.isBlank()) ? "DIAGNOSTIC" : task;
        return askStructured(conversation(owner, conversationId, effectiveTask, Set.copyOf(allowedTools)),
                message, schema);
    }

    /**
     * Une question isolée, sans outil ni suite : rien n'en reste dans la conversation ni dans la mémoire
     * long-terme. Un travail en série (une mission d'architecture) y verserait sinon des centaines
     * d'extraits de code, repris ensuite dans des conversations sans rapport.
     */
    public AgentStructuredAnswer askStructuredOnce(String owner, String message, Map<String, Object> schema, String task) {
        return askStructuredOnce(owner, message, schema, task, Set.of());
    }

    /** @param avoidedModels modèles à ne prendre qu'à défaut d'un autre : leur travail est ce qu'on fait relire */
    public AgentStructuredAnswer askStructuredOnce(String owner, String message, Map<String, Object> schema, String task,
                                                   Set<String> avoidedModels) {
        Conversation once = conversation(owner, null, task, Set.of()).probing(java.util.List.of()).avoiding(avoidedModels);
        try {
            return askStructured(once, message, schema);
        } finally {
            forget(once);
        }
    }

    private AgentStructuredAnswer askStructured(Conversation conversation, String message,
                                                Map<String, Object> schema) {
        if (CollectionUtils.isEmpty(schema)) {
            throw new InvalidJsonSchemaException("Un schéma JSON non vide est requis");
        }
        ToolCallRecorder recorder = new ToolCallRecorder();
        AgentExecution execution = new AgentExecution();
        boolean toolsAvailable = conversation.allowedTools() == null || !conversation.allowedTools().isEmpty();
        ResponseEntity<ChatResponse, Map<String, Object>> answer = bounded(conversation, execution,
                CircuitBreaker.decorateSupplier(modelCircuitBreaker,
                        () -> {
                            var converter = new JsonSchemaOutputConverter(schema, toolsAvailable, true);
                            ResponseEntity<ChatResponse, Map<String, Object>> rendered =
                                    request(conversation, message, recorder, execution).call().responseEntity(converter);
                            if (converter.failure() != null) {
                                throw converter.failure().measured(AgentUsage.from(rendered.response()),
                                        finishReason(rendered.response()), execution.routingDecision().get());
                            }
                            return rendered;
                        }));
        AgentUsage usage = AgentUsage.from(answer.response());
        if (longTermMemory != null && conversation.remembered()) {
            longTermMemory.recordSuccessfulTask(conversation.owner(), conversation.id(), message, text(answer.response()), recorder.calls());
        }
        return new AgentStructuredAnswer(conversation.id(), answer.entity(), recorder.calls(),
                usage, finishReason(answer.response()), conversation.sources(), execution.routingDecision().get());
    }

    /**
     * Les événements d'outil et les jetons sont fusionnés dans un seul flux : sans eux, le flux
     * reste muet pendant qu'un outil s'exécute, ce qu'un client ne distingue pas d'un blocage.
     *
     * <p>Le même disjoncteur que le chemin bloquant, par l'opérateur réactif : décorer un
     * {@code Supplier} ne couvre pas un flux. Sans lui, un disjoncteur ouvert rendait {@code 503}
     * sur {@code /chat} pendant que {@code /chat/stream} — ce que la console emprunte par défaut —
     * continuait d'envoyer des prompts, et de dépenser, vers un fournisseur déjà constaté en panne.
     */
    public AgentStream stream(String conversationId, String message) {
        return stream(INTERNAL_OWNER, conversationId, message);
    }

    public AgentStream stream(String owner, String conversationId, String message) {
        return streamForTask(owner, conversationId, message, "CHAT");
    }

    public AgentStream streamForTask(String owner, String conversationId, String message, String task) {
        return streamConversation(conversation(owner, conversationId, task, null), message);
    }
    public AgentStream streamReadOnly(String owner, String conversationId, String message, Set<String> allowedTools) {
        return streamConversation(conversation(owner, conversationId, "CHAT", Set.copyOf(allowedTools)), message);
    }
    private AgentStream streamConversation(Conversation conversation, String message) {
        String id = conversation.id();
        Sinks.Many<AgentEvent> tools = Sinks.many().unicast().onBackpressureBuffer();
        ToolCallRecorder recorder = newRecorder(tools);
        AgentExecution execution = new AgentExecution();

        // Un plafond de durée, pas de silence : `timeout(Duration)` ne borne que l'attente entre
        // deux jetons, si bien que vingt tours d'outils restant chacun sous le plafond tiendraient
        // la connexion des minutes durant — ce que kex.agent.request-timeout dit empêcher, et ce
        // que spring.mvc.async.request-timeout suppose déjà empêché. Le compte à rebours part de
        // la souscription et couvre tout l'échange, comme sur le chemin bloquant ; contrairement à
        // lui, il annule réellement l'amont.
        StringBuilder answer = new StringBuilder();
        var lastFinishReason = new java.util.concurrent.atomic.AtomicReference<String>();
        var usageTracker = new StreamUsageTracker();
        Flux<AgentEvent> tokens = request(conversation, message, recorder, execution)
                .stream()
                .chatResponse()
                .<AgentEvent>handle((response, sink) -> {
                    String reason = finishReason(response);
                    if (reason != null) {
                        lastFinishReason.set(reason);
                    }
                    AgentUsage usage = AgentUsage.from(response);
                    if (usage != null) {
                        usageTracker.accept(usage, reason);
                    }
                    String chunk = text(response);
                    if (chunk != null && !chunk.isEmpty()) {
                        answer.append(chunk);
                        sink.next(new AgentEvent.Token(chunk));
                    }
                })
                .takeUntilOther(Mono.delay(timeout)
                        .flatMap(tick -> Mono.error(new AgentTimeoutException(timeout, id, execution.toolRunning()))))
                // Après le plafond, pour que notre propre timeout compte comme un échec du
                // fournisseur, comme il le fait déjà sur le chemin bloquant. `transformDeferred` :
                // l'état du disjoncteur se lit à la souscription, pas à l'assemblage.
                .transformDeferred(CircuitBreakerOperator.of(modelCircuitBreaker))
                .doFinally(signal -> {
                    execution.cancel();
                    // Seul un flux qui va jusqu'à son terme normal et sans coupure au plafond de
                    // jetons compte comme un échange réussi : une erreur, un timeout, une coupure
                    // max_tokens ou une déconnexion client ne doivent pas nourrir la mémoire
                    // long-terme d'une réponse tronquée.
                    if (longTermMemory != null && signal == SignalType.ON_COMPLETE && !isTruncated(lastFinishReason.get())) {
                        longTermMemory.recordSuccessfulTask(conversation.owner(), conversation.id(), message,
                                answer.toString(), recorder.calls());
                    }
                    tools.tryEmitComplete();
                });

        // Le constat sur les chiffres et les métadonnées finales ne peuvent venir qu'après le dernier
        // jeton, et seulement d'un flux allé à son terme : une erreur ou un timeout saute cette étape.
        Flux<AgentEvent> tail = Flux.defer(() -> {
            java.util.List<AgentEvent> trailing = new java.util.ArrayList<>(2);
            AnswerEvidence.Evidence verdict = AnswerEvidence.check(answer.toString(), message, recorder.calls(),
                    conversation.sources());
            if (verdict.worthSaying()) {
                trailing.add(new AgentEvent.Evidence(verdict));
            }
            String reason = lastFinishReason.get();
            AgentUsage usage = execution.modelUsage().complete(usageTracker.snapshot());
            com.kex.agent.config.RoutingDecision routing = execution.routingDecision().get();
            if (reason != null || usage != null || routing != null) {
                trailing.add(new AgentEvent.Metadata(reason, usage, routing));
            }
            return Flux.fromIterable(trailing);
        });
        return new AgentStream(id, Flux.concat(Flux.defer(() -> execution.unavailable().get().isEmpty() ? Flux.empty()
                : Flux.just(new AgentEvent.Unavailable(execution.unavailable().get()))), Flux.defer(() -> conversation.sources().isEmpty() ? Flux.empty()
                : Flux.just(new AgentEvent.Sources(conversation.sources()))), Flux.merge(tools.asFlux(), tokens), tail));
    }

    public void clear(String conversationId) {
        clear(INTERNAL_OWNER, conversationId);
    }

    public void clear(String owner, String conversationId) {
        var access = com.kex.agent.knowledge.KnowledgeAccess.current(owner);
        String id = memoryId(owner, conversationId);
        String scope = knowledgeMemoryId(id, access);
        chatMemory.clear(scope);
        if (storedResults != null) storedResults.clear(owner, resultScope(id, access));
        if (deltaTracker != null) deltaTracker.clear(scope);
    }

    /**
     * Ouvre une conversation neuve qui se souvient de tout ce qui précède une question, et de rien
     * d'autre. Une copie et non une coupe : l'échange d'origine reste entier, et se tromper de question
     * ne perd rien. Les relevés d'outils ne suivent pas — l'agent relit la source au lieu de croire
     * qu'il a déjà vu ce que la nouvelle conversation ne contient plus.
     *
     * <p>La question se retrouve par son texte et non par son rang : un essai en échec laisse en mémoire
     * un message que la console n'affiche pas, et la compaction en retire qu'elle affiche encore.
     *
     * @param occurrence 1 pour la dernière question ainsi rédigée, 2 pour l'avant-dernière…
     * @return l'identifiant de la nouvelle conversation
     */
    public String branch(String owner, String conversationId, String question, int occurrence) {
        var access = com.kex.agent.knowledge.KnowledgeAccess.current(owner);
        java.util.List<org.springframework.ai.chat.messages.Message> messages =
                chatMemory.get(knowledgeMemoryId(memoryId(owner, conversationId), access));
        int found = 0;
        int cut = messages.size() - 1;
        for (; cut >= 0; cut--) {
            var message = messages.get(cut);
            if (message.getMessageType() == org.springframework.ai.chat.messages.MessageType.USER
                    && com.kex.agent.config.BoundedChatMemory.isSame(message.getText(), question)
                    && ++found == occurrence) {
                break;
            }
        }
        if (cut < 0) throw new UnknownQuestionException();
        String branched = UUID.randomUUID().toString();
        if (cut > 0) {
            chatMemory.add(knowledgeMemoryId(memoryId(owner, branched), access),
                    java.util.List.copyOf(messages.subList(0, cut)));
        }
        return branched;
    }

    private ChatClient.ChatClientRequestSpec request(Conversation conversation, String message,
                                                     ToolCallRecorder recorder, AgentExecution execution) {
        Map<String, Object> context = new HashMap<>();
        context.put(ToolCallRecorder.CONTEXT_KEY, recorder);
        context.put(CONVERSATION_ID_CONTEXT_KEY, conversation.id());
        context.put(AgentExecution.CONTEXT_KEY, execution);
        context.put("kex.owner", conversation.owner());
        String scope = knowledgeMemoryId(conversation.memoryId(), conversation.knowledgeAccess());
        context.put(com.kex.agent.harness.StoredToolResults.SCOPE, resultScope(conversation.memoryId(), conversation.knowledgeAccess()));
        context.put(com.kex.agent.harness.ContextSession.MEMORY, scope);
        context.put(com.kex.agent.harness.ContextSession.KEY, new com.kex.agent.harness.ContextSession());
        context.put(TokenBudgetService.CONTEXT_KEY, tokenBudget);
        context.put(TokenBudgetService.TASK_KEY, UUID.randomUUID().toString());
        context.put("kex.model-task", conversation.task());
        if (!conversation.avoidedModels().isEmpty()) {
            context.put(com.kex.agent.config.RoutingChatModel.AVOID_MODELS_CONTEXT_KEY, conversation.avoidedModels());
        }
        if (com.kex.agent.tools.ToolReadCache.asksForFreshData(message)) {
            // « Je viens de créer… », « et maintenant ? » : ce tour relit la source plutôt que de
            // recevoir ce que le cache tenait d'avant le changement.
            context.put(com.kex.agent.tools.ToolReadCache.REFRESH, true);
        }
        context.put(com.kex.agent.config.RoutingChatModel.DECISION_CONTEXT_KEY, execution.routingDecision());
        if (conversation.allowedTools() != null) {
            context.put(TaskToolPolicy.ALLOWED_TOOLS, conversation.allowedTools());
        }
        ChatClient.ChatClientRequestSpec request = chatClient.prompt().user(message);
        // Une allowlist vide interdit tout appel : un index à lire par outil y serait une procédure perdue.
        boolean readable = conversation.allowedTools() == null || !conversation.allowedTools().isEmpty();
        boolean useDelta = deltaTracker != null && deltaTracker.enabled() && conversation.remembered() && readable;
        com.kex.agent.harness.SessionDeltaTracker.Turn deltaTurn = useDelta ? deltaTracker.beginTurn(scope) : null;
        Map<String, String> omittedContext = new java.util.LinkedHashMap<>();
        java.util.function.BiFunction<String, String, java.util.OptionalInt> deltaLookup = deltaTurn == null ? null
                : (key, body) -> deltaTurn.checkOrRecord(key, body, omittedContext);

        com.kex.agent.config.LlmRoutingProperties.CapabilityTier activeTier = routingProperties == null
                || !routingProperties.enabled()
                ? com.kex.agent.config.LlmRoutingProperties.CapabilityTier.MID
                : routingProperties.primaryTier(com.kex.agent.config.LlmRoutingProperties.Task.parseOrDefault(conversation.task()));

        DurableContext durable = longTermMemory == null ? DurableContext.EMPTY
                : (deltaLookup == null && activeTier == com.kex.agent.config.LlmRoutingProperties.CapabilityTier.MID)
                        ? longTermMemory.durable(conversation.owner(), message, conversation.candidates(), readable)
                        : longTermMemory.durable(conversation.owner(), message, conversation.candidates(), readable,
                                deltaLookup, activeTier);
        java.util.List<com.kex.agent.knowledge.KnowledgeMatch> matches = knowledge == null ? java.util.List.of()
                : knowledge.search(message, null, conversation.knowledgeAccess());
        conversation.evidence().set(matches.stream().map(com.kex.agent.knowledge.KnowledgeSource::from).toList());
        String references = knowledge == null ? ""
                : deltaLookup == null ? knowledge.contextFrom(matches) : knowledge.contextFrom(matches, deltaLookup);

        String kafkaProcedure = readable ? KafkaOperationalPlaybooks.forRequest(message) : "";
        java.util.List<org.springframework.ai.tool.ToolCallback> tools = new java.util.ArrayList<>();
        if (toolSelection != null) {
            // Les suivis courts bénéficient des deux derniers échanges, sans donner de droits à l'historique.
            var history = chatMemory.get(scope);
            String previous = history.subList(Math.max(0, history.size() - 4), history.size()).stream().filter(m -> m.getText() != null)
                    .map(org.springframework.ai.chat.messages.Message::getText)
                    .reduce("", (a, b) -> a + "\n" + b);
            previous = previous.substring(Math.max(0, previous.length() - 4000));
            var selected = toolSelection.select(message, previous, conversation.allowedTools(),
                    KafkaOperationalPlaybooks.toolsNamedIn(kafkaProcedure));
            tools.addAll(selected);
            // Une seconde garde limite aussi les tours suivants et les appels issus d'une ancienne mémoire.
            context.put(TaskToolPolicy.ALLOWED_TOOLS, selected.stream()
                    .map(tool -> tool.getToolDefinition().name()).collect(java.util.stream.Collectors.toSet()));
        }
        if (!durable.skills().isEmpty()) {
            tools.add(new SkillReaderTool(durable.skills(), id -> read(conversation, id)));
        }
        if (!omittedContext.isEmpty()) {
            tools.add(new ContextDeltaReaderTool(omittedContext));
        }
        if (readable) {
            tools.addAll(supervisionTools(conversation));
        }
        if (topology != null && topology.enabled() && readable && conversation.allowedTools() == null) {
            tools.add(new com.kex.agent.kafka.TopologyCrosscheckTool(topology));
        }
        if (harness != null && readable) {
            tools = new java.util.ArrayList<>(harness.prepare(tools, conversation.allowedTools(), context));
        }
        if (toolSelection != null || !tools.isEmpty()) {
            request = request.toolCallbacks(tools.toArray(org.springframework.ai.tool.ToolCallback[]::new));
        }
        // Lues après la sélection : c'est elle qui a tenté les connexions fermées.
        java.util.List<AgentEvent.UnavailableServer> unavailable = mcp == null || !readable ? java.util.List.of()
                : mcp.outages().stream().map(outage -> new AgentEvent.UnavailableServer(outage.connection(),
                        outage.message())).toList();
        execution.unavailable().set(unavailable);
        String autoroutesProcedure = AutoroutesOperationalPlaybook.forTools(tools.stream()
                .map(tool -> tool.getToolDefinition().name()).toList());
        // Deux blocs système : ce qui ne dépend que de l'installation, puis ce qui dépend de la
        // demande. Le point de cache se pose sur le premier (multi-block-system-caching) : en un
        // seul bloc, un playbook ou une compétence déclenchés par le message changeaient le prompt
        // entier, et l'historique qui le suit ne se relisait plus jamais depuis le cache.
        String stable = autoroutesProcedure.isBlank() ? systemPrompt : systemPrompt + "\n\n" + autoroutesProcedure;
        String perRequest = java.util.stream.Stream.of(unavailableNotice(unavailable), kafkaProcedure, durable.text(), references)
                .filter(StringUtils::hasText).collect(java.util.stream.Collectors.joining("\n\n"));
        if (!autoroutesProcedure.isBlank() || !perRequest.isEmpty()) {
            // system(...) remplace le prompt du ChatClient ; la gouvernance reste en tête.
            request = request.system(stable);
            if (!perRequest.isEmpty()) {
                request = request.messages(new org.springframework.ai.chat.messages.SystemMessage(perRequest));
            }
        }
        return request.toolContext(context)
                .advisors(advisor -> advisor.param(ChatMemory.CONVERSATION_ID, knowledgeMemoryId(conversation.memoryId(), conversation.knowledgeAccess())));
    }

    /**
     * Sans cette note, le modèle voyait seulement des outils en moins : il répondait qu'il n'en avait pas
     * pour cela, ou de mémoire, à une question que le serveur en panne aurait tranchée.
     */
    static String unavailableNotice(java.util.List<AgentEvent.UnavailableServer> servers) {
        if (servers.isEmpty()) return "";
        return "Serveurs d'outils indisponibles pour cet échange :\n"
                + servers.stream().map(server -> "- " + server.connection() + " : " + server.reason())
                        .collect(java.util.stream.Collectors.joining("\n"))
                + "\nLeurs outils manquent à ta liste. Si la demande dépend de l'un d'eux, dis-le d'emblée avec la "
                + "cause : l'état est inconnu, pas normal, ni vide. Ne remplace pas la mesure par une supposition. "
                + "Si la demande n'en dépend pas, réponds sans en parler.";
    }

    /** Un rejeu n'a pas d'usage à mesurer : seule la lecture d'un vrai échange compte. */
    private void read(Conversation conversation, String id) {
        conversation.skillsRead().add(id);
        if (conversation.remembered()) longTermMemory.recordSkillRead(id);
    }

    /**
     * Le travail tourne sur un thread virtuel dédié : le plafond peut ainsi l'interrompre et
     * invalider la garde transmise aux outils, qui refusent tout nouvel effet après expiration.
     */
    private <T> T bounded(Conversation conversation, AgentExecution execution, Supplier<T> call) {
        FutureTask<T> result = new FutureTask<>(() -> {
            execution.ensureActive();
            return call.get();
        });
        Thread worker = Thread.ofVirtual().name("kex-agent-chat-", 0).start(result);
        try {
            return result.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }
        catch (TimeoutException ex) {
            execution.cancel();
            result.cancel(true);
            if (conversation.generated()) {
                Thread.startVirtualThread(() -> {
                    try {
                        worker.join();
                    }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    finally {
                        forget(conversation);
                    }
                });
            }
            throw new AgentTimeoutException(timeout, conversation.id(), execution.toolRunning());
        }
        catch (ExecutionException ex) {
            discardIfUnreachable(conversation);
            throw ex.getCause() instanceof RuntimeException cause ? cause : new IllegalStateException(ex.getCause());
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            discardIfUnreachable(conversation);
            throw new IllegalStateException(ex);
        }
    }

    /**
     * L'advisor de mémoire écrit le message de l'utilisateur <em>avant</em> l'appel au modèle : un
     * échange en échec en laisse donc la trace. Quand l'identifiant a été généré ici, personne ne
     * le connaît une fois l'exception remontée — l'entrée resterait en mémoire sans que rien ne
     * puisse la relire ni la purger, et elle survivrait au processus sous le profil
     * {@code shared-memory}. Une conversation que l'appelant a nommée, elle, lui reste accessible :
     * à lui de décider ce qu'elle devient.
     */
    private void discardIfUnreachable(Conversation conversation) {
        if (conversation.generated()) {
            forget(conversation);
        }
    }

    private void forget(Conversation conversation) {
        String scope = knowledgeMemoryId(conversation.memoryId(), conversation.knowledgeAccess());
        chatMemory.clear(scope);
        if (storedResults != null) storedResults.clear(conversation.owner(), resultScope(conversation.memoryId(), conversation.knowledgeAccess()));
        if (deltaTracker != null) deltaTracker.clear(scope);
    }

    /**
     * @param generated  l'appelant n'a pas fourni d'identifiant : celui-ci a été tiré ici
     * @param candidates compétences en attente injectées pour un rejeu, vide sinon
     * @param remembered l'échange nourrit la mémoire long-terme ; faux pour un rejeu
     * @param skillsRead compétences lues par {@code read_skill} pendant l'échange — la boucle d'outils
     *                   du flux tourne sur des threads Reactor, d'où un ensemble concurrent
     */
    private record Conversation(String id, String memoryId, boolean generated, String owner,
                                String task, Set<String> allowedTools, com.kex.agent.knowledge.KnowledgeAccess knowledgeAccess,
                                java.util.concurrent.atomic.AtomicReference<java.util.List<com.kex.agent.knowledge.KnowledgeSource>> evidence,
                                java.util.List<LearningEntry> candidates, boolean remembered, Set<String> skillsRead,
                                Set<String> avoidedModels) {
        java.util.List<com.kex.agent.knowledge.KnowledgeSource> sources() { return evidence.get(); }

        Conversation probing(java.util.List<LearningEntry> skills) {
            return new Conversation(id, memoryId, generated, owner, task, allowedTools, knowledgeAccess, evidence,
                    java.util.List.copyOf(skills), false, skillsRead, avoidedModels);
        }

        Conversation avoiding(Set<String> models) {
            return new Conversation(id, memoryId, generated, owner, task, allowedTools, knowledgeAccess, evidence,
                    candidates, remembered, skillsRead, Set.copyOf(models));
        }
    }

    /**
     * {@code supervision_state} et {@code pending_decisions}, pour une conversation libre d'un appelant
     * qui lit déjà la supervision
     * ({@code OPERATOR}, {@code ADMIN}). Les rôles sont ceux capturés à la frontière authentifiée ;
     * sans authentification (cycle interne, flux détaché), ils ne sont pas offerts. Une tâche à
     * allowlist ne les reçoit pas : sa liste d'outils est celle que le serveur a configurée.
     */
    private java.util.List<org.springframework.ai.tool.ToolCallback> supervisionTools(Conversation conversation) {
        if (supervision == null || conversation.allowedTools() != null) return java.util.List.of();
        Set<String> roles = conversation.knowledgeAccess().roles();
        if (!roles.contains("OPERATOR") && !roles.contains("ADMIN")) return java.util.List.of();
        com.kex.agent.supervision.SupervisionService service = supervision.getIfAvailable();
        return service == null ? java.util.List.of() : java.util.List.of(
                new com.kex.agent.supervision.SupervisionStateTool(service),
                new com.kex.agent.supervision.PendingDecisionsTool(service));
    }

    private static Conversation conversation(String owner, String conversationId) {
        return conversation(owner, conversationId, "CHAT", null);
    }

    private static Conversation conversation(String owner, String conversationId, String task, Set<String> allowedTools) {
        String route = StringUtils.hasText(task) ? task.toUpperCase(java.util.Locale.ROOT) : "CHAT";
        if (!VALID_TASKS.contains(route)) {
            throw new IllegalArgumentException("Type de tâche inconnu : " + task);
        }
        boolean generated = !StringUtils.hasText(conversationId);
        String id = generated ? UUID.randomUUID().toString() : conversationId;
        return new Conversation(id, memoryId(owner, id), generated, owner, route, allowedTools, com.kex.agent.knowledge.KnowledgeAccess.current(owner), new java.util.concurrent.atomic.AtomicReference<>(java.util.List.of()), java.util.List.of(), true,
                java.util.concurrent.ConcurrentHashMap.newKeySet(), Set.of());
    }

    private static String memoryId(String owner, String conversationId) {
        if (!StringUtils.hasText(owner) || !StringUtils.hasText(conversationId)) {
            throw new IllegalArgumentException("Un propriétaire et un identifiant de conversation sont requis");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((owner + "\u0000" + conversationId).getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponible", ex);
        }
    }

    private String knowledgeMemoryId(String id, com.kex.agent.knowledge.KnowledgeAccess access) {
        return knowledge == null ? id : memoryId(id, "knowledge:" + access.roles().stream().sorted().collect(java.util.stream.Collectors.joining(",")));
    }

    private static String resultScope(String id, com.kex.agent.knowledge.KnowledgeAccess access) {
        // Même sans base documentaire, une révocation de rôle ferme les anciennes références.
        return memoryId(id, "tool-results:" + access.roles().stream().sorted().collect(java.util.stream.Collectors.joining(",")));
    }

    private static String text(ChatResponse response) {
        return Optional.ofNullable(response)
                .map(ChatResponse::getResult)
                .map(Generation::getOutput)
                .map(AssistantMessage::getText)
                .orElse(null);
    }

    private static String finishReason(ChatResponse response) {
        return Optional.ofNullable(response)
                .map(ChatResponse::getResult)
                .map(Generation::getMetadata)
                .map(ChatGenerationMetadata::getFinishReason)
                .filter(StringUtils::hasText)
                .orElse(null);
    }

    /** Vrai quand le fournisseur signale une coupure au plafond de jetons de sortie. */
    public static boolean isTruncated(String finishReason) {
        if (finishReason == null) return false;
        String normalized = finishReason.strip().toLowerCase(java.util.Locale.ROOT);
        return "max_tokens".equals(normalized) || "length".equals(normalized);
    }

    /**
     * Agrège les compteurs de jetons reçus en flux. Sur un même tour fournisseur, les fragments
     * portent un cumul croissant (ne jamais les additionner entre eux) ; après un tour d'outils
     * ({@code tool_calls}/{@code tool_use}), le tour suivant repart d'un nouveau compteur qu'on
     * cumule au précédent.
     */
    private static final class StreamUsageTracker {
        private long committedInput;
        private long committedOutput;
        private boolean hasCommittedInput;
        private boolean hasCommittedOutput;
        private AgentUsage current;

        synchronized void accept(AgentUsage usage, String finishReason) {
            if (current == null || usage.total() >= current.total()) {
                current = merge(current, usage);
            }
            else {
                commitCurrent();
                current = usage;
            }
            if (finishReason != null && ("tool_calls".equalsIgnoreCase(finishReason)
                    || "tool_use".equalsIgnoreCase(finishReason))) {
                commitCurrent();
            }
        }

        synchronized AgentUsage snapshot() {
            long input = committedInput + (current != null && current.inputTokens() != null ? current.inputTokens() : 0);
            long output = committedOutput + (current != null && current.outputTokens() != null ? current.outputTokens() : 0);
            boolean hasInput = hasCommittedInput || (current != null && current.inputTokens() != null);
            boolean hasOutput = hasCommittedOutput || (current != null && current.outputTokens() != null);
            if (!hasInput && !hasOutput) {
                return null;
            }
            return new AgentUsage(hasInput ? (int) Math.min(Integer.MAX_VALUE, input) : null,
                    hasOutput ? (int) Math.min(Integer.MAX_VALUE, output) : null);
        }

        private void commitCurrent() {
            if (current == null) return;
            if (current.inputTokens() != null) {
                committedInput += current.inputTokens();
                hasCommittedInput = true;
            }
            if (current.outputTokens() != null) {
                committedOutput += current.outputTokens();
                hasCommittedOutput = true;
            }
            current = null;
        }

        private static AgentUsage merge(AgentUsage previous, AgentUsage next) {
            if (previous == null) return next;
            Integer in = next.inputTokens() != null ? next.inputTokens() : previous.inputTokens();
            Integer out = next.outputTokens() != null ? next.outputTokens() : previous.outputTokens();
            return new AgentUsage(in, out);
        }
    }
}
