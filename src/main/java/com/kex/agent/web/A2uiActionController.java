// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.web;

import java.security.Principal;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.SurfaceComposer;
import com.kex.agent.config.ActorIdentity;
import com.kex.agent.mcp.McpToolResult;
import com.kex.agent.supervision.SupervisionService;
import com.kex.agent.ui.A2ui;
import com.kex.agent.ui.A2uiActions;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Reçoit le message {@code action} A2UI 1.0 qu'un bouton de vue envoie, et rend la vue neuve.
 *
 * <p>Le corps est celui de la spécification ; seuls {@code action.name} et {@code action.surfaceId}
 * comptent. Le {@code context} que le client joint est ignoré : l'appel relancé est celui que le
 * serveur a retenu en composant la vue (voir {@link A2uiActions}), pas ce que la page propose.
 */
@RestController
@RequestMapping("/api/agent/ui")
@ConditionalOnProperty(prefix = "kex.ui.a2ui", name = "enabled", havingValue = "true")
class A2uiActionController {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final A2uiActions actions;
    private final SurfaceComposer composer;
    private final SupervisionService supervision;

    A2uiActionController(A2uiActions actions, SurfaceComposer composer, SupervisionService supervision) {
        this.actions = actions;
        this.composer = composer;
        this.supervision = supervision;
    }

    record ActionMessage(@NotBlank String version, @Valid @NotNull Action action) { }

    record Action(@NotBlank @Size(max = 64) String name,
                  @NotBlank @Size(max = 64) String surfaceId,
                  @Size(max = 128) String sourceComponentId,
                  @Size(max = 64) String timestamp,
                  Map<String, Object> context) { }

    @PostMapping("/actions")
    AgentEvent.Surface act(@Valid @RequestBody ActionMessage message, Principal principal) {
        if (!A2ui.VERSION.equals(message.version())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Version A2UI non prise en charge : " + message.version() + " (attendue : " + A2ui.VERSION + ")");
        }
        String tenant = ActorIdentity.tenantOf(principal);
        String owner = tenant == null ? "Anonyme" : tenant;
        A2uiActions.Pending pending = actions.resolve(message.action().surfaceId(), owner, message.action().name());
        String audited = "Action de vue A2UI « " + pending.action().name() + " » : " + pending.action().tool()
                + " sur " + pending.connection();
        String actor = principal == null ? "Anonyme" : principal.getName();
        McpToolResult result;
        try {
            result = actions.invoke(pending);
        }
        catch (RuntimeException ex) {
            supervision.auditAction(actor, audited, "Échec : " + ex.getMessage());
            throw ex;
        }
        if (result.error()) {
            supervision.auditAction(actor, audited, "Erreur : " + String.join(" ", result.content()));
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "L'outil a répondu par une erreur : " + String.join(" ", result.content()));
        }
        supervision.auditAction(actor, audited, "Exécuté");
        return composer.compose(new SurfaceComposer.ToolOutcome(pending.action().tool(),
                        arguments(pending.action().arguments()), body(result), owner))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "L'outil a répondu, mais pas dans une forme que la vue sait montrer."));
    }

    /**
     * Le motif part chez l'appelant : « vue expirée » ou « plus en lecture seule » est ce que la
     * console affiche sous le bouton, et un statut seul ne dirait pas quoi faire.
     */
    @org.springframework.web.bind.annotation.ExceptionHandler(ResponseStatusException.class)
    org.springframework.http.ProblemDetail refused(ResponseStatusException ex) {
        return org.springframework.http.ProblemDetail.forStatusAndDetail(ex.getStatusCode(), ex.getReason());
    }

    /** Le contenu structuré d'abord, comme le lisent les observateurs MCP ; le texte sinon. */
    private static String body(McpToolResult result) {
        if (result.structuredContent() != null) {
            try {
                return JSON.writeValueAsString(result.structuredContent());
            }
            catch (JsonProcessingException ex) {
                throw new IllegalStateException("Résultat MCP non sérialisable", ex);
            }
        }
        return String.join("\n", result.content());
    }

    private static String arguments(Map<String, Object> arguments) {
        try {
            return JSON.writeValueAsString(arguments);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Arguments non sérialisables", ex);
        }
    }
}
