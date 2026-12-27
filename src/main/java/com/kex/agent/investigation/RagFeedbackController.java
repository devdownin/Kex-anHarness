// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.security.Principal;
import java.util.List;

import com.kex.agent.config.ActorIdentity;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.skills.SkillsService;
import com.kex.agent.supervision.SupervisionService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Contrôleur d'administration ({@code ADMIN}) de l'export de retour d'expérience opérationnel vers
 * Argos RAG : consultation de l'état et réconciliation manuelle (rattrapage initial des incidents
 * {@code CLOSED} et runbooks {@code APPROVED}, plus purge des fichiers obsolètes).
 */
@RestController
@RequestMapping("/api/agent/rag-feedback")
@ConditionalOnProperty(prefix = "kex.agent.rag-feedback", name = "enabled", havingValue = "true")
class RagFeedbackController {

    private final RagFeedbackExporter exporter;
    private final ObjectProvider<IncidentStore> incidents;
    private final ObjectProvider<SkillsService> skills;
    private final ObjectProvider<SupervisionService> supervision;

    RagFeedbackController(RagFeedbackExporter exporter,
                          ObjectProvider<IncidentStore> incidents,
                          ObjectProvider<SkillsService> skills,
                          ObjectProvider<SupervisionService> supervision) {
        this.exporter = exporter;
        this.incidents = incidents;
        this.skills = skills;
        this.supervision = supervision;
    }

    @GetMapping("/status")
    RagFeedbackExporter.Status status() {
        return exporter.status();
    }

    @PostMapping("/export")
    RagFeedbackExporter.ReconcileReport export(Principal principal) {
        String tenant = tenant(principal);
        String actor = principal == null ? "Anonyme" : principal.getName();
        IncidentStore store = incidents.getIfAvailable();
        SkillsService skillsService = skills.getIfAvailable();
        List<IncidentRecord> closedIncidents = store == null ? List.of() : store.list(tenant);
        List<LearningEntry> approvedSkills = skillsService == null ? List.of() : skillsService.approved(tenant);
        RagFeedbackExporter.ReconcileReport report = exporter.reconcile(closedIncidents, approvedSkills);
        SupervisionService sup = supervision.getIfAvailable();
        if (sup != null) {
            sup.auditAction(actor, "Export retour d'expérience Argos RAG",
                    report.postmortemsExported() + " post-mortem(s), "
                            + report.runbooksExported() + " runbook(s), "
                            + report.prunedFiles() + " obsolète(s) purgé(s)");
        }
        return report;
    }

    private static String tenant(Principal principal) {
        String resolved = ActorIdentity.tenantOf(principal);
        return resolved == null || resolved.isBlank() ? "kex-internal" : resolved;
    }
}
