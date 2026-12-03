// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.kex.agent.config.ActorIdentity;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * API des investigations (Phase 1b). Rôle {@code OPERATOR} ou {@code ADMIN}, par la règle générale
 * de {@code /api/agent/**}. Tout est lu et écrit dans le locataire de l'appelant : une investigation
 * d'un autre locataire répond 404, comme une investigation qui n'existe pas.
 *
 * <p>Un opérateur peut ouvrir une investigation, l'annuler avant le triage ou l'escalader ; il ne
 * peut ni poser d'hypothèse ni enregistrer de preuve : c'est le moteur qui les reçoit de la boucle
 * d'investigation, et une preuve saisie à la main n'aurait pas la provenance qui la fait compter.
 */
@RestController
@RequestMapping("/api/agent/investigations")
@ConditionalOnProperty(prefix = "kex.agent.investigation", name = "enabled", havingValue = "true")
class InvestigationController {

    private final InvestigationEngine engine;

    InvestigationController(InvestigationEngine engine) {
        this.engine = engine;
    }

    /** Ligne de liste : de quoi trier et choisir sans charger les preuves. */
    record Summary(String id, InvestigationState state, @JsonProperty("alert_name") Object alertName, Object source,
                   @JsonProperty("created_at") Instant createdAt, @JsonProperty("updated_at") Instant updatedAt,
                   @JsonProperty("tool_calls") int toolCalls, long tokens, InvestigationBudget budget,
                   int hypotheses, String diagnosis) {
        static Summary of(Investigation investigation) {
            return new Summary(investigation.id(), investigation.state(), investigation.alert().get("alert_name"),
                    investigation.alert().get("source"), investigation.createdAt(), investigation.updatedAt(),
                    investigation.toolCalls(), investigation.tokens(), investigation.budget(),
                    investigation.hypotheses().size(), investigation.diagnosis());
        }
    }

    record OpenRequest(String source, @JsonProperty("alert_name") String alertName, Map<String, String> scope,
                       Map<String, Object> alert) {}

    record Reason(String reason) {}

    @GetMapping
    List<Summary> list(Principal principal) {
        return engine.list(ActorIdentity.tenantOf(principal)).stream().map(Summary::of).toList();
    }

    @GetMapping("/{id}")
    ResponseEntity<Investigation> get(Principal principal, @PathVariable String id) {
        return ResponseEntity.of(engine.resume(ActorIdentity.tenantOf(principal), id));
    }

    @PostMapping
    ResponseEntity<InvestigationEngine.Ingestion> open(Principal principal, @RequestBody OpenRequest request) {
        var ingestion = engine.ingest(ActorIdentity.tenantOf(principal), request.source(), request.alertName(),
                request.scope(), request.alert());
        return ResponseEntity.status(ingestion.duplicate() ? HttpStatus.OK : HttpStatus.CREATED).body(ingestion);
    }

    @PostMapping("/{id}/cancel")
    Investigation cancel(Principal principal, @PathVariable String id, @RequestBody Reason reason) {
        return engine.cancel(ActorIdentity.tenantOf(principal), id, operatorReason(principal, "Annulée", reason));
    }

    @PostMapping("/{id}/escalate")
    Investigation escalate(Principal principal, @PathVariable String id, @RequestBody Reason reason) {
        return engine.escalate(ActorIdentity.tenantOf(principal), id, operatorReason(principal, "Escaladée", reason));
    }

    /** Le motif est exigé, et l'acteur inscrit dans l'événement : la piste dit qui, pas seulement quoi. */
    private static String operatorReason(Principal principal, String verb, Reason reason) {
        if (reason == null || reason.reason() == null || reason.reason().isBlank()) {
            throw new IllegalArgumentException("Un motif est requis");
        }
        String actor = principal == null ? "inconnu" : principal.getName();
        return verb + " par " + actor + " : " + reason.reason().strip();
    }

    /** ProblemDetail, que la console lit déjà ({@code detail}) : le message du moteur dit la règle enfreinte. */
    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalid(IllegalArgumentException ex) {
        HttpStatus status = ex.getMessage() != null && ex.getMessage().startsWith("Investigation introuvable")
                ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST;
        return ProblemDetail.forStatusAndDetail(status, String.valueOf(ex.getMessage()));
    }

    /** Transition hors de la table, budget épuisé ou checkpoint concurrent : l'état a changé, pas la requête. */
    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail conflict(IllegalStateException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, String.valueOf(ex.getMessage()));
    }
}
