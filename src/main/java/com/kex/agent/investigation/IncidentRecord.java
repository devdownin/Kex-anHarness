// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Un incident résolu, tel que la mémoire épisodique le garde (§5.4) : écrit une seule fois, quand
 * l'investigation atteint {@code CLOSED} — ce qui n'arrive qu'après une vérification ou une
 * confirmation humaine —, et déjà masqué. Il oriente une investigation future ; il ne prouve rien.
 *
 * @param scope labels de périmètre de l'alerte d'origine (service, topic, groupe…)
 * @param evidenceTools outils dont une preuve comptée a soutenu le diagnostic
 * @param runbookId runbook que l'opérateur a désigné en confirmant, s'il en a désigné un
 * @param validatedBy opérateur qui a confirmé le diagnostic ; {@code null} pour un incident retenu
 *                    avant que la mémoire ne le garde — jamais deviné à partir du motif
 */
public record IncidentRecord(@JsonProperty("incident_id") String incidentId,
                             String tenant,
                             @JsonProperty("investigation_id") String investigationId,
                             @JsonProperty("closed_at") Instant closedAt,
                             @JsonProperty("alert_name") String alertName,
                             Map<String, String> scope,
                             String symptoms,
                             @JsonProperty("root_cause") String rootCause,
                             @JsonProperty("evidence_tools") List<String> evidenceTools,
                             @JsonProperty("runbook_id") String runbookId,
                             String resolution,
                             @JsonProperty("validated_by") String validatedBy) {

    public IncidentRecord {
        if (incidentId == null || tenant == null || investigationId == null || closedAt == null) {
            throw new IllegalArgumentException("Un incident porte un identifiant, un locataire, son investigation et sa date");
        }
        scope = scope == null ? Map.of() : Map.copyOf(scope);
        evidenceTools = evidenceTools == null ? List.of() : List.copyOf(evidenceTools);
    }

    /** Forme d'avant la provenance : l'opérateur qui a validé n'était pas retenu. */
    public IncidentRecord(String incidentId, String tenant, String investigationId, Instant closedAt, String alertName,
                          Map<String, String> scope, String symptoms, String rootCause, List<String> evidenceTools,
                          String runbookId, String resolution) {
        this(incidentId, tenant, investigationId, closedAt, alertName, scope, symptoms, rootCause, evidenceTools,
                runbookId, resolution, null);
    }
}
