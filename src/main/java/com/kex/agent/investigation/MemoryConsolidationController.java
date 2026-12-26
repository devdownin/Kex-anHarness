// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.security.Principal;

import com.kex.agent.config.ActorIdentity;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.skills.SkillAlreadyJudgedException;
import com.kex.agent.supervision.SupervisionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Contrôleur d'administration ({@code ADMIN}) de la consolidation gouvernée : lecture seule pour
 * l'analyse, et création explicite d'une proposition {@code PENDING} (jamais auto-approuvée) pour
 * une grappe d'incidents récurrents.
 */
@RestController
@RequestMapping("/api/agent/skills/consolidation")
@ConditionalOnProperty(prefix = "kex.agent.memory", name = "enabled", havingValue = "true", matchIfMissing = true)
class MemoryConsolidationController {

    private final MemoryConsolidationService consolidation;
    private final SupervisionService supervision;

    MemoryConsolidationController(MemoryConsolidationService consolidation, SupervisionService supervision) {
        this.consolidation = consolidation;
        this.supervision = supervision;
    }

    @GetMapping
    MemoryConsolidationService.ConsolidationReport report(Principal principal) {
        return consolidation.analyze(tenant(principal));
    }

    @PostMapping("/draft-runbook")
    @ResponseStatus(HttpStatus.CREATED)
    LearningEntry draftRunbook(@Valid @RequestBody DraftRequest request, Principal principal) {
        String tenant = tenant(principal);
        String actor = principal == null ? "Anonyme" : principal.getName();
        LearningEntry proposed = consolidation.materializeRunbookDraft(tenant, request.alertName());
        supervision.auditAction(actor, "Brouillon de runbook consolidé", proposed.id() + " : " + request.alertName());
        return proposed;
    }

    private static String tenant(Principal principal) {
        String resolved = ActorIdentity.tenantOf(principal);
        return resolved == null || resolved.isBlank() ? "kex-internal" : resolved;
    }

    record DraftRequest(@NotBlank @Size(max = 200) String alertName) {}

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail notFound(IllegalStateException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(SkillAlreadyJudgedException.class)
    ProblemDetail conflict(SkillAlreadyJudgedException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }
}
