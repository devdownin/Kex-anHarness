// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.security.Principal;
import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.kex.agent.config.ActorIdentity;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Le registre d'une investigation, pour la fiche : le seuil de confiance, ce qui retient chaque
 * hypothèse sous ce seuil, le sort de chaque preuve citée (comptée ou écartée, et pourquoi) et les
 * incidents passés qui lui ressemblent. Tout est recalculé ici par le harnais à partir de ce qu'il a
 * enregistré : la console n'a rien à déduire, et le modèle n'a rien à y affirmer.
 *
 * <p>Lecture seule. Les incidents passés orientent ; ils ne prouvent rien et ne pèsent pas dans le
 * score.
 */
@RestController
@RequestMapping("/api/agent/investigations")
@ConditionalOnProperty(prefix = "kex.agent.investigation", name = "enabled", havingValue = "true")
class InvestigationLedgerController {

    private static final int MEMORY_LIMIT = 5;

    private final InvestigationEngine engine;
    private final HypothesisEngine hypotheses;
    private final EpisodicMemory memory;

    InvestigationLedgerController(InvestigationEngine engine, HypothesisEngine hypotheses, EpisodicMemory memory) {
        this.engine = engine;
        this.hypotheses = hypotheses;
        this.memory = memory;
    }

    /** @param blockers ce qui retient l'hypothèse sous le seuil ; vide quand elle le franchit */
    record HypothesisLedger(@JsonProperty("hypothesis_id") String hypothesisId, List<String> blockers,
                            List<HypothesisEngine.EvidenceVerdict> evidence) {}

    /** Un incident passé proche, et ce qui le rapproche : une heuristique lisible, pas une preuve. */
    record LinkedIncident(@JsonProperty("incident_id") String incidentId,
                          @JsonProperty("investigation_id") String investigationId,
                          @JsonProperty("alert_name") String alertName, @JsonProperty("closed_at") Instant closedAt,
                          @JsonProperty("root_cause") String rootCause, double similarity, List<String> reasons) {}

    record Ledger(@JsonProperty("confidence_threshold") double confidenceThreshold,
                  List<HypothesisLedger> hypotheses, List<LinkedIncident> memory) {}

    @GetMapping("/{id}/ledger")
    ResponseEntity<Ledger> ledger(Principal principal, @PathVariable String id) {
        String tenant = ActorIdentity.tenantOf(principal);
        return ResponseEntity.of(engine.resume(tenant, id).map(investigation -> new Ledger(hypotheses.threshold(),
                hypotheses.assess(investigation.hypotheses(), investigation.observations()).stream()
                        .map(assessment -> new HypothesisLedger(assessment.hypothesis().hypothesisId(), assessment.blockers(),
                                HypothesisEngine.verdicts(assessment.hypothesis(), investigation.observations())))
                        .toList(),
                linked(tenant, investigation))));
    }

    /** Sans l'incident né de cette investigation elle-même : il ne peut pas en être un précédent. */
    private List<LinkedIncident> linked(String tenant, Investigation investigation) {
        Object name = investigation.alert().get("alert_name");
        String own = EpisodicMemory.incidentId(investigation.id());
        return memory.search(tenant, name == null ? null : name.toString(), EpisodicMemory.scope(investigation.alert()),
                        null, MEMORY_LIMIT + 1).stream()
                .filter(match -> !match.incident().incidentId().equals(own))
                .limit(MEMORY_LIMIT)
                .map(match -> new LinkedIncident(match.incident().incidentId(), match.incident().investigationId(),
                        match.incident().alertName(), match.incident().closedAt(), match.incident().rootCause(),
                        match.similarity(), match.reasons()))
                .toList();
    }
}
