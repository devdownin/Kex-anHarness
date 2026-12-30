// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.web;

import java.security.Principal;
import java.util.List;
import java.util.Map;

import com.anthropic.errors.AnthropicException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentAnswer;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStream;
import com.kex.agent.agent.AgentStructuredAnswer;
import com.kex.agent.agent.AgentTimeoutException;
import com.kex.agent.agent.BudgetExceededException;
import com.kex.agent.agent.InvalidJsonSchemaException;
import com.kex.agent.agent.ModelErrorMessages;
import com.kex.agent.agent.StructuredOutputException;
import com.kex.agent.config.ActorIdentity;
import com.kex.agent.mcp.DeclaredMcpServerException;
import com.kex.agent.mcp.McpConfigurationBundle;
import com.kex.agent.mcp.McpConnectionTestResult;
import com.kex.agent.mcp.McpPromptRendering;
import com.kex.agent.mcp.McpResourceContent;
import com.kex.agent.mcp.McpResourceInfo;
import com.kex.agent.mcp.McpRuntimeServerView;
import com.kex.agent.mcp.McpSecretRotation;
import com.kex.agent.mcp.McpServerDiagnostics;
import com.kex.agent.mcp.McpServerInfo;
import com.kex.agent.mcp.McpServerRegistration;
import com.kex.agent.mcp.McpServerUnavailableException;
import com.kex.agent.mcp.McpStorageException;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolForbiddenException;
import com.kex.agent.mcp.McpToolMetric;
import com.kex.agent.mcp.McpToolResult;
import com.kex.agent.mcp.UnknownMcpServerException;
import com.kex.agent.mcp.UnsupportedMcpCapabilityException;
import com.kex.agent.supervision.SupervisionService;
import com.openai.errors.OpenAIException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.modelcontextprotocol.spec.McpError;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

@RestController
@RequestMapping("/api/agent")
class AgentController {

    private static final Logger log = LoggerFactory.getLogger(AgentController.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final AgentService agentService;
    private final McpToolCatalog toolCatalog;
    private final SupervisionService supervision;

    AgentController(AgentService agentService, McpToolCatalog toolCatalog, SupervisionService supervision) {
        this.agentService = agentService;
        this.toolCatalog = toolCatalog;
        this.supervision = supervision;
    }

    @PostMapping("/chat")
    AgentAnswer chat(@Valid @RequestBody ChatRequest request, Principal principal) {
        if (request.task() != null) {
            return agentService.askForTask(tenant(principal), request.conversationId(), request.message(), request.task());
        }
        return agentService.ask(tenant(principal), request.conversationId(), request.message());
    }

    @PostMapping("/chat/structured")
    AgentStructuredAnswer chatStructured(@Valid @RequestBody StructuredChatRequest request, Principal principal) {
        if (request.task() != null) {
            return agentService.askStructuredForTask(tenant(principal), request.conversationId(),
                    request.message(), request.schema(), request.task());
        }
        return agentService.askStructured(tenant(principal), request.conversationId(), request.message(), request.schema());
    }

    /**
     * Événements nommés plutôt qu'un flux de texte nu : {@code conversation} porte l'identifiant
     * (sans quoi un client qui n'en fournit pas ne peut ni enchaîner ni purger), {@code token} le
     * contenu, {@code tool} l'outil qui vient de s'exécuter — sans quoi le flux reste muet pendant
     * son exécution —, {@code evidence} le constat sur les chiffres de la réponse (seulement s'il en a
     * un, après le dernier jeton), {@code surface} la vue A2UI d'un résultat d'outil (seulement si
     * {@code kex.ui.a2ui.enabled}) et {@code error} un échec, une connexion coupée en silence étant
     * indiscernable d'une réponse complète.
     */
    @PostMapping(path = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    Flux<ServerSentEvent<String>> stream(@Valid @RequestBody ChatRequest request, Principal principal) {
        AgentStream stream = request.task() == null
                ? agentService.stream(tenant(principal), request.conversationId(), request.message())
                : agentService.streamForTask(tenant(principal), request.conversationId(), request.message(), request.task());
        return Flux.concat(
                        Flux.just(event("conversation", stream.conversationId())),
                        stream.events().map(AgentController::event),
                        // Une fermeture TCP seule ne prouve pas que la réponse est complète.
                        Flux.just(event("done", "response-complete")))
                .onErrorResume(ex -> Flux.just(event("error", streamErrorMessage(ex))));
    }

    private static ServerSentEvent<String> event(AgentEvent agentEvent) {
        return switch (agentEvent) {
            case AgentEvent.Sources sources -> event("sources", serialize(sources.sources(), "Sources non sérialisables"));
            case AgentEvent.Unavailable missing -> event("unavailable", serialize(missing.servers(), "Serveurs indisponibles non sérialisables"));
            case AgentEvent.Token token -> event("token", token.text());
            case AgentEvent.ToolStart start -> event("tool-start", serialize(start, "Début d'outil non sérialisable"));
            case AgentEvent.ToolProgress progress -> event("tool-progress", serialize(progress, "Avancement non sérialisable"));
            case AgentEvent.ToolCall call -> event("tool", serialize(call, "Outil non sérialisable"));
            case AgentEvent.Evidence evidence -> event("evidence", serialize(evidence.evidence(), "Constat non sérialisable"));
            case AgentEvent.Metadata metadata -> event("metadata", serialize(metadata, "Métadonnées non sérialisables"));
            case AgentEvent.Surface surface -> event("surface", serialize(surface, "Vue A2UI non sérialisable"));
        };
    }

    private static String serialize(Object value, String errorMessage) {
        try { return JSON.writeValueAsString(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException ex) { throw new IllegalStateException(errorMessage, ex); }
    }

    private static ServerSentEvent<String> event(String name, String data) {
        return ServerSentEvent.<String>builder().event(name).data(data).build();
    }

    /**
     * Le détail interne reste dans les journaux : il n'a pas à repartir chez l'appelant. Le
     * disjoncteur ouvert n'est pas un incident à journaliser mais un refus attendu, dit au client
     * dans les mêmes termes que sur le chemin bloquant — la même panne ne se raconte pas de deux
     * façons selon la route empruntée.
     */
    private static String streamErrorMessage(Throwable ex) {
        return ModelErrorMessages.streamError(ex, log, "Le flux s'est interrompu avant la fin de la réponse");
    }

    @DeleteMapping("/conversations/{conversationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void clear(@PathVariable String conversationId, Principal principal) {
        agentService.clear(tenant(principal), conversationId);
    }

    /** Aucun appel au modèle ici : la nouvelle conversation attend la question que la personne enverra. */
    record BranchRequest(@jakarta.validation.constraints.NotBlank
                         @jakarta.validation.constraints.Size(max = 32_000) String question,
                         @jakarta.validation.constraints.Min(1)
                         @jakarta.validation.constraints.Max(200) Integer occurrence) { }

    record BranchResponse(String conversationId) { }

    @PostMapping("/conversations/{conversationId}/branch")
    @ResponseStatus(HttpStatus.CREATED)
    BranchResponse branch(@PathVariable String conversationId, @Valid @RequestBody BranchRequest request,
                          Principal principal) {
        return new BranchResponse(agentService.branch(tenant(principal), conversationId, request.question(),
                request.occurrence() == null ? 1 : request.occurrence()));
    }

    @GetMapping("/mcp/servers")
    List<McpServerInfo> servers() {
        return toolCatalog.servers();
    }

    @PostMapping("/mcp/servers")
    @ResponseStatus(HttpStatus.CREATED)
    McpServerInfo registerServer(@Valid @RequestBody McpServerRegistration request, Principal principal) {
        McpServerInfo server = toolCatalog.register(request);
        supervision.auditAction(actor(principal), "Ajout du serveur MCP : " + request.connection(), "Connecté");
        return server;
    }

    @PostMapping("/mcp/servers/test")
    McpConnectionTestResult testServer(@Valid @RequestBody McpServerRegistration request) {
        return toolCatalog.test(request);
    }

    @GetMapping("/mcp/runtime-servers")
    List<McpRuntimeServerView> runtimeServers() {
        return toolCatalog.runtimeServers();
    }

    @PutMapping("/mcp/servers/{connection}")
    McpRuntimeServerView updateServer(@PathVariable String connection,
                                      @Valid @RequestBody McpServerRegistration request,
                                      Principal principal) {
        McpRuntimeServerView server = toolCatalog.update(connection, request);
        supervision.auditAction(actor(principal), "Modification du serveur MCP : " + connection, "Enregistré");
        return server;
    }

    @PostMapping("/mcp/servers/{connection}/enabled")
    McpRuntimeServerView enableServer(@PathVariable String connection, @RequestParam boolean enabled,
                                      Principal principal) {
        McpRuntimeServerView server = toolCatalog.setEnabled(connection, enabled);
        supervision.auditAction(actor(principal), (enabled ? "Activation" : "Désactivation")
                + " du serveur MCP : " + connection, "Enregistré");
        return server;
    }

    @PatchMapping("/mcp/servers/{connection}/secret")
    McpRuntimeServerView rotateServerSecret(@PathVariable String connection,
                                            @Valid @RequestBody McpSecretRotation request,
                                            Principal principal) {
        McpRuntimeServerView server = toolCatalog.rotateSecret(connection, request);
        supervision.auditAction(actor(principal), "Rotation des secrets MCP : " + connection, "Enregistré");
        return server;
    }

    @PostMapping("/mcp/servers/{connection}/refresh")
    McpServerDiagnostics refreshServer(@PathVariable String connection, Principal principal) {
        McpServerDiagnostics diagnostics = toolCatalog.refresh(connection);
        supervision.auditAction(actor(principal), "Rafraîchissement des outils MCP : " + connection, "Exécuté");
        return diagnostics;
    }

    @GetMapping("/mcp/servers/{connection}/diagnostics")
    McpServerDiagnostics serverDiagnostics(@PathVariable String connection) {
        return toolCatalog.diagnostics(connection);
    }

    @GetMapping("/mcp/servers/{connection}/preview")
    McpServerInfo previewServer(@PathVariable String connection,
                                @RequestParam(defaultValue = "false") boolean refresh) {
        return refresh ? toolCatalog.inspect(connection, true) : toolCatalog.inspect(connection);
    }

    @GetMapping("/mcp/configuration")
    McpConfigurationBundle exportMcpConfiguration() {
        return toolCatalog.exportConfiguration();
    }

    @PostMapping("/mcp/configuration")
    List<McpRuntimeServerView> importMcpConfiguration(@Valid @RequestBody McpConfigurationBundle request,
                                                      Principal principal) {
        List<McpRuntimeServerView> servers = toolCatalog.importConfiguration(request);
        supervision.auditAction(actor(principal), "Import de configurations MCP",
                request.servers().size() + " importée(s)");
        return servers;
    }

    @GetMapping("/mcp/storage")
    Map<String, Object> mcpStorage() {
        return toolCatalog.storageStatus();
    }

    @DeleteMapping("/mcp/servers/{connection}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void unregisterServer(@PathVariable String connection, Principal principal) {
        toolCatalog.unregister(connection);
        supervision.auditAction(actor(principal), "Retrait du serveur MCP : " + connection, "Retiré");
    }

    /** Coût et latence de l'appel direct par connexion et par outil — voir OBSERVABILITE.md. */
    @GetMapping("/mcp/metrics")
    List<McpToolMetric> mcpMetrics() {
        return toolCatalog.metrics();
    }

    /**
     * Invocation directe d'un outil MCP, sans passer par le modèle ni par une décision de
     * supervision : aucune capacité ni politique n'encadre cet appel, l'audit est donc la seule
     * trace de qui a appelé quoi (voir {@link SupervisionService#auditAction}, déjà utilisé pour un
     * acte humain hors cycle de supervision par {@code MemoryController}).
     */
    @PostMapping("/mcp/servers/{connection}/tools/{tool}")
    McpToolResult callTool(@PathVariable String connection,
                           @PathVariable String tool,
                           @RequestBody(required = false) McpToolCallRequest request,
                           Principal principal) {
        String actor = actor(principal);
        String action = "Appel MCP direct : " + tool + " sur " + connection;
        try {
            McpToolResult result = toolCatalog.call(connection, tool, request == null ? Map.of() : request.arguments());
            supervision.auditAction(actor, action,
                    result.error() ? "Erreur : " + String.join(" ", result.content()) : "Exécuté");
            return result;
        }
        catch (RuntimeException ex) {
            supervision.auditAction(actor, action, "Échec : " + ex.getMessage());
            throw ex;
        }
    }

    private static String actor(Principal principal) {
        return principal == null ? "Anonyme" : principal.getName();
    }

    /**
     * L'espace de données de l'appelant, pas son nom : ce que le modèle retient d'un échange
     * appartient à l'équipe, là où l'audit doit nommer la personne. Sans locataire déclaré les
     * deux coïncident — voir {@link ActorIdentity}.
     */
    private static String tenant(Principal principal) {
        String tenant = ActorIdentity.tenantOf(principal);
        return tenant == null ? "Anonyme" : tenant;
    }

    @GetMapping("/mcp/servers/{connection}/resources")
    List<McpResourceInfo> resources(@PathVariable String connection) {
        return toolCatalog.resources(connection);
    }

    @GetMapping("/mcp/servers/{connection}/resource")
    List<McpResourceContent> resource(@PathVariable String connection, @RequestParam String uri) {
        return toolCatalog.readResource(connection, uri);
    }

    /**
     * Rendre un prompt n'exécute rien : le texte revient à l'appelant, qui décide de l'envoyer.
     * C'est pourquoi le corps est une simple table d'arguments et la réponse un texte à relire.
     */
    @PostMapping("/mcp/servers/{connection}/prompts/{name}")
    McpPromptRendering prompt(@PathVariable String connection, @PathVariable String name,
                              @RequestBody(required = false) Map<String, String> arguments) {
        return toolCatalog.prompt(connection, name, arguments);
    }

    @ExceptionHandler(InvalidJsonSchemaException.class)
    ProblemDetail invalidSchema(InvalidJsonSchemaException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalidArgument(IllegalArgumentException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(com.kex.agent.agent.UnknownQuestionException.class)
    ProblemDetail unknownQuestion(com.kex.agent.agent.UnknownQuestionException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(McpToolForbiddenException.class)
    ProblemDetail forbiddenTool(McpToolForbiddenException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.getMessage());
    }

    @ExceptionHandler(McpStorageException.class)
    ProblemDetail mcpStorage(McpStorageException ex) {
        log.error("Échec du stockage chiffré MCP", ex);
        return ProblemDetail.forStatusAndDetail(HttpStatus.INSUFFICIENT_STORAGE, ex.getMessage());
    }

    /** Sans ce motif, la route bloquante répondait 429 sans dire quel plafond, là où le flux le disait. */
    @ExceptionHandler(BudgetExceededException.class)
    ProblemDetail budgetExceeded(BudgetExceededException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage());
    }

    /** Le modèle n'a pas tenu le contrat : panne amont, pas erreur d'appelant. */
    @ExceptionHandler(StructuredOutputException.class)
    ProblemDetail structuredOutput(StructuredOutputException ex) {
        log.warn("Sortie structurée non conforme", ex);
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, ex.getMessage());
    }

    /**
     * L'identifiant de conversation part avec l'échec : l'échange continue en arrière-plan et sa
     * réponse tardive atterrira là. Sans lui, un appelant qui n'en avait pas fourni — le premier
     * message de la console, par exemple — ne pourrait ni reprendre cette conversation ni la
     * purger, alors que son message y est déjà écrit.
     */
    @ExceptionHandler(AgentTimeoutException.class)
    ProblemDetail timeout(AgentTimeoutException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT, ex.getMessage());
        problem.setProperty("conversationId", ex.conversationId());
        return problem;
    }

    @ExceptionHandler(UnknownMcpServerException.class)
    ProblemDetail unknownServer(UnknownMcpServerException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(DeclaredMcpServerException.class)
    ProblemDetail declaredServer(DeclaredMcpServerException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(UnsupportedMcpCapabilityException.class)
    ProblemDetail unsupportedCapability(UnsupportedMcpCapabilityException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_IMPLEMENTED, ex.getMessage());
    }

    @ExceptionHandler(McpServerUnavailableException.class)
    ProblemDetail unavailable(McpServerUnavailableException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
    }

    @ExceptionHandler(McpError.class)
    ProblemDetail mcpError(McpError ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, ex.getMessage());
    }

    /**
     * Sans ce handler, une clé de fournisseur absente ou refusée remontait sans être attrapée —
     * et pour Anthropic, systématiquement en 401, le même code que notre propre bearer rejeté.
     * Un appelant dont le jeton kex.agent.api-key était pourtant valide se voyait répondre comme
     * si ce jeton-là avait été refusé, sans aucun moyen de distinguer les deux. Les deux SDK
     * partagent la même forme : une exception racine par fournisseur, une sous-classe par code
     * HTTP amont — capter la racine couvre l'authentification aussi bien que le rate limit ou une
     * panne du fournisseur, sans avoir à connaître chaque sous-classe.
     */
    @ExceptionHandler({AnthropicException.class, OpenAIException.class})
    ProblemDetail modelProviderFailure(RuntimeException ex) {
        log.warn("Le fournisseur du modèle a refusé ou n'a pas pu traiter l'appel", ex);
        // Le même motif que sur le flux : la panne ne se raconte pas de deux façons selon la route, et
        // `ex.getMessage()` est le corps brut du fournisseur — « 401: {…} », parfois avec l'identifiant
        // de requête ou du compte — que le détail renvoyé à l'appelant n'a pas à relayer.
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, modelProviderMessage(ex));
    }

    static String modelProviderMessage(Throwable ex) {
        return ModelErrorMessages.modelProviderMessage(ex);
    }

    @ExceptionHandler(CallNotPermittedException.class)
    ProblemDetail modelCircuitOpen(CallNotPermittedException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ModelErrorMessages.MODEL_CIRCUIT_OPEN);
    }
}
