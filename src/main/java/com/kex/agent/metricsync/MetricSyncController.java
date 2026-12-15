// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.util.List;

import com.kex.agent.proposal.ProposalConflictException;
import com.kex.agent.proposal.ProposalForbiddenException;
import com.kex.agent.proposal.ProposalNotFoundException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sous {@code /api/agent/**} (OPERATOR ou ADMIN). Appliquer à la main est permis à tout autre
 * principal que l'approbateur ; le cycle fait la même chose sous son propre nom.
 */
@RestController
@RequestMapping("/api/agent/supervision")
@ConditionalOnProperty(prefix = "kex.agent.argos", name = {"manifests.enabled", "sync.enabled"}, havingValue = "true")
class MetricSyncController {

    private final MetricSyncService sync;

    MetricSyncController(MetricSyncService sync) {
        this.sync = sync;
    }

    /** Les commandes qu'Explorer recevrait, et les ENF écartées avec leur raison. */
    @GetMapping("/proposals/{id}/plan")
    MetricTranslation.Plan plan(@PathVariable String id) {
        return sync.plan(id);
    }

    @PostMapping("/proposals/{id}/apply")
    MetricSyncService.Application apply(@PathVariable String id, Authentication actor) {
        return sync.apply(id, actor.getName());
    }

    /** Le dernier contrôle de dérive, par composant. */
    @GetMapping("/sync/drift")
    List<MetricSyncService.DriftReport> drift() {
        return sync.drift();
    }

    @ExceptionHandler(ProposalNotFoundException.class)
    ResponseEntity<ProblemDetail> notFound(ProposalNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(ProposalForbiddenException.class)
    ResponseEntity<ProblemDetail> forbidden(ProposalForbiddenException e) {
        return problem(HttpStatus.FORBIDDEN, e.getMessage());
    }

    @ExceptionHandler(ProposalConflictException.class)
    ResponseEntity<ProblemDetail> conflict(ProposalConflictException e) {
        return problem(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<ProblemDetail> unprocessable(IllegalStateException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String detail) {
        return ResponseEntity.status(status).body(ProblemDetail.forStatusAndDetail(status, detail));
    }
}
