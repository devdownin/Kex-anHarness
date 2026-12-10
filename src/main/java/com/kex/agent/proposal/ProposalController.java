// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * API de validation. Sous la règle commune de {@code /api/agent/**} (OPERATOR ou ADMIN) pour
 * l'atteindre ; le droit de trancher une proposition donnée est vérifié par {@link ProposalService}
 * (ADMIN, ou représentant déclaré du propriétaire). L'acteur est le principal authentifié.
 */
@RestController
@RequestMapping("/api/agent/supervision/proposals")
@ConditionalOnProperty(prefix = "kex.agent.argos.manifests", name = "enabled", havingValue = "true")
class ProposalController {

    private final ProposalService proposals;

    ProposalController(ProposalService proposals) {
        this.proposals = proposals;
    }

    /** Le motif d'une décision : facultatif pour approuver, obligatoire pour refuser. */
    record Verdict(String reason) {
    }

    @GetMapping
    List<SupervisionProposal> list(@RequestParam(required = false) ProposalState state) {
        return proposals.list(state);
    }

    @GetMapping("/{id}")
    ResponseEntity<SupervisionProposal> find(@PathVariable String id) {
        return ResponseEntity.of(proposals.find(id));
    }

    @PostMapping("/{id}/approve")
    SupervisionProposal approve(@PathVariable String id, @RequestBody(required = false) Verdict verdict,
                                Authentication actor) {
        return proposals.approve(id, actor.getName(), administrator(actor), verdict == null ? null : verdict.reason());
    }

    @PostMapping("/{id}/reject")
    SupervisionProposal reject(@PathVariable String id, @RequestBody(required = false) Verdict verdict,
                               Authentication actor) {
        return proposals.reject(id, actor.getName(), administrator(actor), verdict == null ? null : verdict.reason());
    }

    private static boolean administrator(Authentication actor) {
        return actor.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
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

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> invalid(IllegalArgumentException e) {
        return problem(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String detail) {
        return ResponseEntity.status(status).body(ProblemDetail.forStatusAndDetail(status, detail));
    }
}
