// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architect;

import java.security.Principal;
import java.util.List;
import java.util.NoSuchElementException;

import com.kex.agent.config.ActorIdentity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Lancer, suivre et arrêter une mission d'architecture. Rôle {@code OPERATOR} ou {@code ADMIN}, par la règle
 * générale de {@code /api/agent/**} : lancer vaut accord pour envoyer le code au modèle et écrire le dossier.
 */
@RestController
@RequestMapping("/api/agent/architect/missions")
@ConditionalOnProperty(prefix = "kex.agent.architect-mission", name = "enabled", havingValue = "true")
class ArchitectMissionController {

    private final ArchitectMissionService missions;

    ArchitectMissionController(ArchitectMissionService missions) {
        this.missions = missions;
    }

    record Start(@NotBlank @Size(max = 500) String source, @NotBlank @Size(max = 500) String outputDir,
                 @Size(max = 200) String ref, @Pattern(regexp = "quick|standard|full") String depth,
                 @Positive @DecimalMax("500") Double budgetUsd) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    ArchitectMission start(@Valid @RequestBody Start request, Principal actor) {
        return missions.start(tenant(actor), actor == null ? "Anonyme" : actor.getName(), new ArchitectMission.Request(
                request.source().strip(), request.outputDir().strip(), request.ref(), request.depth(), request.budgetUsd()));
    }

    @GetMapping
    List<ArchitectMission> list(Principal actor) {
        return missions.list(tenant(actor));
    }

    @GetMapping("/{id}")
    ArchitectMission get(@PathVariable String id, Principal actor) {
        return missions.get(tenant(actor), id);
    }

    @PostMapping("/{id}/stop")
    ArchitectMission stop(@PathVariable String id, Principal actor) {
        return missions.stop(tenant(actor), id);
    }

    private static String tenant(Principal actor) {
        String tenant = ActorIdentity.tenantOf(actor);
        return tenant == null ? "Anonyme" : tenant;
    }

    @ExceptionHandler(NoSuchElementException.class)
    ProblemDetail unknown(NoSuchElementException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail conflict(IllegalStateException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalid(IllegalArgumentException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }
}
