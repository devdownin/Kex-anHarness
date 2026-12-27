// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Réglages de l'export de retour d'expérience opérationnel vers Argos RAG
 * ({@code argos-rag-doc/v1}, {@code docType=POSTMORTEM} / {@code RUNBOOK}).
 *
 * <p>Éteint par défaut comme toute étape d'automatisation Argos : tant que
 * {@code kex.agent.rag-feedback.enabled} vaut {@code false}, aucun fichier n'est écrit ni aucun
 * point d'entrée d'export n'est exposé.</p>
 *
 * @param enabled            active l'export automatique (clôture {@code CLOSED}, approbation/retrait
 *                           d'une compétence) et la réconciliation manuelle {@code ADMIN}
 * @param exportDir          répertoire cible (monté en lecture seule côté Argos RAG)
 * @param includePostmortems exporte les incidents {@code CLOSED} au type {@code POSTMORTEM}
 * @param includeRunbooks    exporte les compétences {@code APPROVED} au type {@code RUNBOOK}
 * @param pruneStale         supprime lors d'une réconciliation les fichiers obsolètes (runbooks
 *                           retirés ou incidents purgés)
 */
@ConfigurationProperties("kex.agent.rag-feedback")
public record RagFeedbackProperties(@DefaultValue("false") boolean enabled,
                                    @DefaultValue(".kex/rag-feedback") String exportDir,
                                    @DefaultValue("true") boolean includePostmortems,
                                    @DefaultValue("true") boolean includeRunbooks,
                                    @DefaultValue("true") boolean pruneStale) {

    public RagFeedbackProperties {
        exportDir = exportDir == null || exportDir.isBlank() ? ".kex/rag-feedback" : exportDir.strip();
    }
}
