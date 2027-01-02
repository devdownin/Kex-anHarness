// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architect;

import java.security.Principal;

import com.kex.agent.config.ActorIdentity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Déclenche l'arbitrage IA de la bande grise d'ontologie ({@code AMB-NNN}, Lecteur + Challenger).
 * Protégé par rôle {@code OPERATOR} / {@code ADMIN} sous {@code /api/agent/**}. Les propositions
 * enregistrées restent au statut {@code proposed} et attendent une validation humaine.
 */
@RestController
@RequestMapping("/api/agent/architect/ontology-arbitrations")
@ConditionalOnProperty(prefix = "kex.agent.architect-mission", name = "enabled", havingValue = "true")
class OntologyArbitrationController {

    private final OntologyArbitrationService service;

    OntologyArbitrationController(OntologyArbitrationService service) {
        this.service = service;
    }

    record ArbitrationRequest(
            @NotBlank @Size(max = 500) String landscapePath,
            @NotBlank @Size(max = 500) String reposRoot,
            @Min(1) @Max(50) Integer maxPairs,
            @Positive @DecimalMax("50") Double budgetUsd,
            @Size(max = 120) String model,
            @Size(max = 120) String challengerModel) { }

    record HumanDecisionBody(
            @NotBlank @Size(max = 500) String landscapePath,
            @NotBlank @Pattern(regexp = "^AMB-[0-9]{1,6}$") String pairId,
            @NotBlank @Pattern(regexp = "VALIDATE_SYNONYM|CONTEST") String action,
            @Size(max = 120) String canonicalName,
            @Size(max = 500) String reason) { }

    @PostMapping
    OntologyArbitrationService.Result arbitrate(@Valid @RequestBody ArbitrationRequest request, Principal actor) {
        String tenant = ActorIdentity.tenantOf(actor);
        String owner = tenant == null ? "Anonyme" : tenant;
        String who = actor == null ? "Anonyme" : actor.getName();
        return service.arbitrate(owner, who, new OntologyArbitrationService.Request(
                request.landscapePath().strip(), request.reposRoot().strip(),
                request.maxPairs(), request.budgetUsd(), request.model(), request.challengerModel()));
    }

    /** Validation humaine explicite (Valider + Synonyme ou Écarter) d'une paire ambiguë AMB-NNN. */
    @PostMapping("/decisions")
    OntologyArbitrationService.HumanDecisionResult decide(@Valid @RequestBody HumanDecisionBody request, Principal actor) {
        String tenant = ActorIdentity.tenantOf(actor);
        String owner = tenant == null ? "Anonyme" : tenant;
        String who = actor == null ? "Anonyme" : actor.getName();
        return service.applyHumanDecision(owner, who, new OntologyArbitrationService.HumanDecisionRequest(
                request.landscapePath().strip(), request.pairId().strip(), request.action().strip(),
                request.canonicalName(), request.reason()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalid(IllegalArgumentException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail unavailable(IllegalStateException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, ex.getMessage());
    }
}
