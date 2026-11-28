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
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

/** API REST d'orchestration multi-agents (MCP + A2A) — Phase P1, Lots E & F. */
@RestController
@RequestMapping("/api/agent/a2a/missions")
public class A2aMissionController {

    private final A2aMissionOrchestrator orchestrator;

    public A2aMissionController(A2aMissionOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    @PostMapping
    public A2aMissionResult execute(@Valid @RequestBody ExecuteMissionRequest request, Principal principal) {
        var plan = toPlan(request);
        String actor = principal == null ? "Anonyme" : principal.getName();
        return orchestrator.execute(ActorIdentity.tenantOf(principal), actor, plan);
    }

    @PostMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<Object>> stream(@Valid @RequestBody ExecuteMissionRequest request, Principal principal) {
        var plan = toPlan(request);
        String tenant = ActorIdentity.tenantOf(principal);
        String actor = principal == null ? "Anonyme" : principal.getName();
        Sinks.Many<ServerSentEvent<Object>> sink = Sinks.many().unicast().onBackpressureBuffer();
        Object emitLock = new Object();
        Thread.ofVirtual().name("kex-a2a-mission-stream").start(() -> {
            try {
                A2aMissionResult result = orchestrator.execute(tenant, actor, plan, event -> {
                    synchronized (emitLock) {
                        sink.tryEmitNext(ServerSentEvent.<Object>builder()
                                .event(event.type())
                                .data(event)
                                .build());
                    }
                });
                synchronized (emitLock) {
                    sink.tryEmitNext(ServerSentEvent.<Object>builder()
                            .event("mission-done")
                            .data(result)
                            .build());
                    sink.tryEmitComplete();
                }
            }
            catch (RuntimeException ex) {
                synchronized (emitLock) {
                    sink.tryEmitNext(ServerSentEvent.<Object>builder()
                            .event("error")
                            .data(Map.of("error", ex.getMessage() == null ? "Erreur d'orchestration A2A" : ex.getMessage()))
                            .build());
                    sink.tryEmitComplete();
                }
            }
        });
        return sink.asFlux();
    }

    private static A2aMissionPlan toPlan(ExecuteMissionRequest request) {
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
        return new A2aMissionPlan(request.objective(), request.mode(), steps);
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
