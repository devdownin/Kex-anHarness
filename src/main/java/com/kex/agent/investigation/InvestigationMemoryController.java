// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.security.Principal;
import java.util.List;

import com.kex.agent.config.ActorIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Mémoire épisodique d'un locataire, lue et effacée par un opérateur (§6.2, droit à l'effacement).
 * Il n'y a pas d'écriture ici : un incident n'entre en mémoire que par la clôture d'une investigation.
 */
@RestController
@RequestMapping("/api/agent/investigations/memory/incidents")
@ConditionalOnProperty(prefix = "kex.agent.investigation", name = "enabled", havingValue = "true")
class InvestigationMemoryController {

    private static final Logger log = LoggerFactory.getLogger(InvestigationMemoryController.class);

    private final EpisodicMemory memory;

    InvestigationMemoryController(EpisodicMemory memory) {
        this.memory = memory;
    }

    @GetMapping
    List<IncidentRecord> list(Principal principal) {
        return memory.list(ActorIdentity.tenantOf(principal));
    }

    /** Effacement immédiat, motivé et journalisé avec l'acteur ; le contenu effacé ne l'est pas. */
    @DeleteMapping("/{incidentId}")
    ResponseEntity<Void> forget(Principal principal, @PathVariable String incidentId,
                                @RequestBody InvestigationController.Reason reason) {
        if (reason == null || reason.reason() == null || reason.reason().isBlank()) {
            throw new IllegalArgumentException("Un motif est requis");
        }
        if (!memory.forget(ActorIdentity.tenantOf(principal), incidentId)) {
            return ResponseEntity.notFound().build();
        }
        log.info("Incident {} effacé de la mémoire épisodique par {} : {}", incidentId,
                principal == null ? "inconnu" : principal.getName(), reason.reason().strip());
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalid(IllegalArgumentException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, String.valueOf(ex.getMessage()));
    }
}
