// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.kex.agent.supervision.RiskLevel;
import com.kex.agent.supervision.StopReason;

/**
 * Enveloppe normalisée d'un résultat d'outil (§5.5). Elle ne perd ni la couverture ni le fait qu'une
 * mesure a échoué : un résultat vide dont le relevé s'est arrêté avant la fin dit « non trouvé dans ce
 * qui a été lu », jamais « absent ». Le vocabulaire d'arrêt est celui de {@link StopReason}, repris
 * du contrat {@code Coverage} de Kafka SQL Explorer.
 *
 * @param data contenu rendu par l'outil, déjà masqué (le masquage précède la troncature et l'empreinte)
 */
public record ToolEnvelope(Status status, Provenance provenance, Coverage coverage, Object data,
                           @JsonProperty("truncation_applied") boolean truncationApplied) {

    public enum Status { SUCCESS, ERROR, REFUSED }

    /** Qui a masqué le contenu. Les deux à la fois est normal : le harnais ne délègue pas sa garantie. */
    public enum ScrubbedBy { SERVER, HARNESS }

    public record Provenance(String source,
                             @JsonProperty("executed_at") Instant executedAt,
                             @JsonProperty("latency_ms") Long latencyMs,
                             @JsonProperty("risk_level") RiskLevel riskLevel,
                             boolean scrubbed,
                             @JsonProperty("scrubbed_by") List<ScrubbedBy> scrubbedBy) {
        public Provenance {
            if (source == null || source.isBlank() || executedAt == null || riskLevel == null) {
                throw new IllegalArgumentException("Une provenance dit d'où, quand et à quel niveau de risque");
            }
            scrubbedBy = scrubbedBy == null ? List.of() : List.copyOf(scrubbedBy);
            if (scrubbed != !scrubbedBy.isEmpty()) {
                throw new IllegalArgumentException("scrubbed et scrubbed_by doivent dire la même chose");
            }
        }
    }

    /** Couverture d'un relevé ; {@code NOT_REPORTED} quand le serveur n'en dit rien. */
    public record Coverage(@JsonProperty("stop_reason") StopReason stopReason) {
        public static final Coverage NOT_REPORTED = new Coverage(StopReason.NOT_REPORTED);

        public Coverage {
            stopReason = stopReason == null ? StopReason.NOT_REPORTED : stopReason;
        }

        /** Seul un relevé épuisé autorise à conclure à une absence. */
        public boolean complete() {
            return stopReason == StopReason.EXHAUSTED;
        }
    }

    public ToolEnvelope {
        if (status == null || provenance == null) {
            throw new IllegalArgumentException("Une enveloppe porte un statut et une provenance");
        }
        coverage = coverage == null ? Coverage.NOT_REPORTED : coverage;
    }

    /** Vrai quand un résultat vide peut se lire comme une absence : appel réussi et relevé épuisé. */
    public boolean absenceIsConclusive() {
        return status == Status.SUCCESS && coverage.complete();
    }
}
