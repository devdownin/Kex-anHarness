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
import jakarta.validation.constraints.NotEmpty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** API REST d'orchestration multi-agents (MCP + A2A) — Phase P1, Lot E. */
@RestController
@RequestMapping("/api/agent/a2a/missions")
public class A2aMissionController {

    private final A2aMissionOrchestrator orchestrator;

    public A2aMissionController(A2aMissionOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    @PostMapping
    public A2aMissionResult execute(@Valid @RequestBody ExecuteMissionRequest request, Principal principal) {
        List<A2aMissionPlan.Step> steps = request.steps().stream()
                .map(s -> new A2aMissionPlan.Step(
                        s.id(),
                        s.kind(),
                        s.target(),
                        s.operation(),
                        s.arguments(),
                        s.prompt(),
                        s.required() == null || s.required(),
                        s.timeoutSeconds() != null && s.timeoutSeconds() > 0
                                ? Duration.ofSeconds(s.timeoutSeconds()) : null))
                .toList();
        var plan = new A2aMissionPlan(request.objective(), request.mode(), steps);
        String actor = principal == null ? "Anonyme" : principal.getName();
        return orchestrator.execute(ActorIdentity.tenantOf(principal), actor, plan);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, String> badRequest(IllegalArgumentException ex) {
        return Map.of("error", ex.getMessage());
    }

    public record ExecuteMissionRequest(
            @NotBlank String objective,
            A2aMissionPlan.Mode mode,
            @NotEmpty List<@Valid StepInput> steps) {
    }

    public record StepInput(
            @NotBlank String id,
            A2aMissionPlan.StepKind kind,
            @NotBlank String target,
            String operation,
            Map<String, Object> arguments,
            String prompt,
            Boolean required,
            Long timeoutSeconds) {
    }
}
