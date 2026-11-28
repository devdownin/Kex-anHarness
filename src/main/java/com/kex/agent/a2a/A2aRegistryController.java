// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.kex.agent.supervision.SupervisionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** API d'administration et de consultation du registre d'agents A2A v1.0.1. */
@RestController
@RequestMapping("/api/agent/a2a/agents")
public class A2aRegistryController {

    private final A2aAgentRegistry registry;
    private final SupervisionService supervision;

    public A2aRegistryController(A2aAgentRegistry registry, SupervisionService supervision) {
        this.registry = registry;
        this.supervision = supervision;
    }

    @GetMapping
    public List<A2aAgentRecord.A2aAgentView> list() {
        return registry.list();
    }

    @GetMapping("/{id}")
    public A2aAgentRecord.A2aAgentView get(@PathVariable String id) {
        return registry.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public A2aAgentRecord.A2aAgentView register(@Valid @RequestBody RegisterAgentRequest request, Principal principal) {
        var view = registry.register(request.id(), request.name(), request.description(),
                request.endpoint(), request.origin(), request.bearerToken());
        supervision.auditAction(actor(principal),
                "Enregistrement de l'agent A2A : " + view.id(), "En attente d'approbation");
        return view;
    }

    @PostMapping("/{id}/refresh")
    public A2aAgentRecord.A2aAgentView refresh(@PathVariable String id, Principal principal) {
        var view = registry.refreshCard(id);
        supervision.auditAction(actor(principal),
                "Actualisation de l'Agent Card A2A : " + id, "Protocole " + view.protocolVersion());
        return view;
    }

    @PostMapping("/{id}/approve")
    public A2aAgentRecord.A2aAgentView approve(@PathVariable String id,
                                               @RequestBody(required = false) ApproveAgentRequest request,
                                               Principal principal) {
        A2aAgentRecord.TrustLevel trust = request == null ? null : request.trustLevel();
        Set<String> skills = request == null ? Set.of() : request.allowedSkills();
        var view = registry.approve(id, trust, skills);
        supervision.auditAction(actor(principal),
                "Approbation de l'agent A2A : " + id, "Confiance " + view.trustLevel());
        return view;
    }

    @PostMapping("/{id}/revoke")
    public A2aAgentRecord.A2aAgentView revoke(@PathVariable String id, Principal principal) {
        var view = registry.revoke(id);
        supervision.auditAction(actor(principal),
                "Révocation de l'agent A2A : " + id, "Désactivé");
        return view;
    }

    @PostMapping("/discover")
    public DiscoveryReport discover(@Valid @RequestBody DiscoverAgentsRequest request, Principal principal) {
        List<A2aAgentRegistry.DiscoveryCandidate> candidates = registry.discover(request.endpoints());
        long registered = candidates.stream()
                .filter(c -> c.status() == A2aAgentRegistry.DiscoveryStatus.REGISTERED)
                .count();
        supervision.auditAction(actor(principal),
                "Découverte gouvernée d'agents A2A",
                registered + " candidat(s) enregistré(s) sur " + candidates.size() + " (UNTRUSTED)");
        return new DiscoveryReport(candidates);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id, Principal principal) {
        registry.delete(id);
        supervision.auditAction(actor(principal),
                "Suppression de l'agent A2A : " + id, "Retiré du registre");
    }

    private static String actor(Principal principal) {
        return principal == null ? "Anonyme" : principal.getName();
    }

    @ExceptionHandler(UnknownA2aAgentException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    Map<String, String> notFound(UnknownA2aAgentException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler({ A2aSecurityException.class, IllegalArgumentException.class })
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, String> badRequest(RuntimeException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler(A2aDelegationLoopException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String, String> conflict(A2aDelegationLoopException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler({ A2aProtocolException.class, A2aUnavailableException.class })
    @ResponseStatus(HttpStatus.BAD_GATEWAY)
    Map<String, String> badGateway(RuntimeException ex) {
        return Map.of("error", ex.getMessage());
    }

    public record RegisterAgentRequest(
            @NotBlank String id,
            String name,
            String description,
            @NotBlank String endpoint,
            A2aAgentRecord.Origin origin,
            String bearerToken) {
    }

    public record ApproveAgentRequest(
            A2aAgentRecord.TrustLevel trustLevel,
            Set<String> allowedSkills) {
    }

    public record DiscoverAgentsRequest(
            @jakarta.validation.constraints.NotEmpty List<String> endpoints) {
    }

    public record DiscoveryReport(List<A2aAgentRegistry.DiscoveryCandidate> candidates) {
    }
}
