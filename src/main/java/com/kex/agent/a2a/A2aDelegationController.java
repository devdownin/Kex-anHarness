// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.security.Principal;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.kex.agent.config.ActorIdentity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** API REST du cycle de vie des délégations A2A, isolée par locataire. */
@RestController
@RequestMapping("/api/agent/a2a/delegations")
public class A2aDelegationController {

    private final A2aTaskLifecycleService lifecycle;

    public A2aDelegationController(A2aTaskLifecycleService lifecycle) {
        this.lifecycle = lifecycle;
    }

    @GetMapping
    public List<A2aDelegationRecord> list(Principal principal) {
        return lifecycle.list(ActorIdentity.tenantOf(principal));
    }

    @GetMapping("/{id}")
    public A2aDelegationRecord get(@PathVariable String id, Principal principal) {
        return lifecycle.get(ActorIdentity.tenantOf(principal), id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public A2aDelegationRecord submit(@Valid @RequestBody SubmitDelegationRequest request, Principal principal) {
        Duration ttl = request.ttlSeconds() != null && request.ttlSeconds() > 0
                ? Duration.ofSeconds(request.ttlSeconds()) : null;
        var command = new A2aTaskLifecycleService.SubmitCommand(
                request.agentId(), request.message(), request.contextId(), request.idempotencyKey(),
                Boolean.TRUE.equals(request.async()), ttl,
                request.workspaceRequestId(), request.durableTaskId(), null);
        return lifecycle.submit(ActorIdentity.tenantOf(principal), actor(principal), command);
    }

    @PostMapping("/{id}/poll")
    public A2aDelegationRecord poll(@PathVariable String id, Principal principal) {
        return lifecycle.poll(ActorIdentity.tenantOf(principal), id);
    }

    @PostMapping("/{id}/input")
    public A2aDelegationRecord replyInput(@PathVariable String id,
                                          @Valid @RequestBody ReplyInputRequest request,
                                          Principal principal) {
        return lifecycle.replyInput(ActorIdentity.tenantOf(principal), actor(principal), id, request.message());
    }

    @PostMapping("/{id}/cancel")
    public A2aDelegationRecord cancel(@PathVariable String id, Principal principal) {
        return lifecycle.cancel(ActorIdentity.tenantOf(principal), actor(principal), id);
    }

    @ExceptionHandler({ UnknownA2aDelegationException.class, UnknownA2aAgentException.class })
    @ResponseStatus(HttpStatus.NOT_FOUND)
    Map<String, String> notFound(RuntimeException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler({ A2aDelegationConflictException.class, A2aDelegationLoopException.class })
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String, String> conflict(RuntimeException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler({ A2aSecurityException.class, IllegalArgumentException.class })
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, String> badRequest(RuntimeException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler({ A2aProtocolException.class, A2aUnavailableException.class })
    @ResponseStatus(HttpStatus.BAD_GATEWAY)
    Map<String, String> badGateway(RuntimeException ex) {
        return Map.of("error", ex.getMessage());
    }

    private static String actor(Principal principal) {
        return principal == null ? "Anonyme" : principal.getName();
    }

    public record SubmitDelegationRequest(
            @NotBlank String agentId,
            @NotBlank String message,
            String contextId,
            String idempotencyKey,
            Boolean async,
            Long ttlSeconds,
            String workspaceRequestId,
            String durableTaskId) {
    }

    public record ReplyInputRequest(@NotBlank String message) {
    }
}
