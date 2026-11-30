// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.workspace;

import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.kex.agent.config.ActorIdentity;
import com.kex.agent.supervision.SupervisionService;
import com.kex.agent.tools.ToolInvocationPolicy;
import com.kex.agent.workspace.MissionModels.MissionRecord;
import com.kex.agent.workspace.MissionModels.MissionStage;
import com.kex.agent.workspace.MissionModels.MissionTemplate;
import com.kex.agent.workspace.MissionModels.TeamMissionSummary;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Orchestre le cycle des missions guidées d'équipe : cadrage sans exécution automatique, attachement
 * d'une demande réelle {@link WorkspaceRequest}, réévaluation déterministe des preuves et
 * validation humaine tracée à l'audit.
 */
@Service
public class MissionService {

    private final MissionStore store;
    private final WorkspaceStore workspaceStore;
    private final ToolInvocationPolicy policy;
    private final SupervisionService supervision;
    private final Clock clock;

    @Autowired
    public MissionService(MissionStore store, WorkspaceStore workspaceStore, ToolInvocationPolicy policy,
                          SupervisionService supervision, Clock clock) {
        this.store = Objects.requireNonNull(store);
        this.workspaceStore = Objects.requireNonNull(workspaceStore);
        this.policy = Objects.requireNonNull(policy);
        this.supervision = supervision;
        this.clock = Objects.requireNonNull(clock);
    }

    public List<MissionTemplate> catalog() {
        return MissionCatalog.all();
    }

    public TeamMissionSummary summary(Principal actor) {
        String tenant = requireTenant(actor);
        List<MissionRecord> refreshed = store.list(tenant).stream()
                .map(this::refreshEvaluation)
                .toList();
        int verified = (int) refreshed.stream().filter(m -> m.stage() == MissionStage.VERIFIED).count();
        int active = refreshed.size() - verified;
        return new TeamMissionSummary(tenant, verified, active, MissionEvaluator.badges(refreshed), refreshed);
    }

    public MissionRecord start(Principal actor, String templateId, String subject) {
        String tenant = requireTenant(actor);
        MissionTemplate template = MissionCatalog.find(templateId)
                .orElseThrow(() -> new IllegalArgumentException("Modèle de mission inconnu : " + templateId));
        if (subject == null || subject.isBlank() || subject.strip().length() > 300) {
            throw new IllegalArgumentException("Le sujet de la mission est requis (300 caractères maximum)");
        }
        Instant now = clock.instant();
        MissionRecord record = new MissionRecord(
                UUID.randomUUID().toString(),
                tenant,
                actor.getName(),
                template.id(),
                template.title(),
                subject.strip(),
                null,
                null,
                MissionStage.FRAMED,
                MissionEvaluator.initialEvaluation(),
                false,
                false,
                null,
                now,
                now,
                null);
        store.save(record);
        return record;
    }

    public MissionRecord attachRequest(Principal actor, String missionId, String requestId) {
        String tenant = requireTenant(actor);
        MissionRecord current = store.find(tenant, missionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Mission introuvable"));
        String requestOwner = WorkspaceService.owner(actor);
        WorkspaceRequest request = workspaceStore.find(requestOwner, requestId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Demande associée introuvable"));
        if (current.stage() == MissionStage.VERIFIED) {
            return current;
        }
        var assessment = MissionEvaluator.evaluate(request, false, policy::isReadOnly);
        MissionRecord updated = new MissionRecord(
                current.id(),
                current.tenant(),
                current.actor(),
                current.templateId(),
                current.templateTitle(),
                current.subject(),
                request.id(),
                requestOwner,
                assessment.suggestedStage(),
                assessment.evaluation(),
                assessment.hadToolFailure(),
                assessment.readOnlyObserved(),
                current.verificationNote(),
                current.createdAt(),
                clock.instant(),
                current.verifiedAt());
        store.save(updated);
        return updated;
    }

    public MissionRecord verify(Principal actor, String missionId, String note) {
        String tenant = requireTenant(actor);
        MissionRecord current = store.find(tenant, missionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Mission introuvable"));
        if (current.stage() == MissionStage.VERIFIED) {
            return current;
        }
        WorkspaceRequest request = loadLinkedRequest(current);
        var assessment = MissionEvaluator.evaluate(request, true, policy::isReadOnly);
        if (!assessment.evaluation().eligible()) {
            String missing = assessment.evaluation().criteria().stream()
                    .filter(c -> !c.satisfied() && !"HUMAN_VERIFIED".equals(c.code()))
                    .map(MissionModels.MissionCriterion::label)
                    .reduce((a, b) -> a + " ; " + b)
                    .orElse("Critères de preuves incomplets");
            throw new IllegalStateException("Validation impossible : " + missing);
        }
        Instant now = clock.instant();
        String cleanNote = (note == null || note.isBlank()) ? null : note.strip();
        MissionRecord verified = new MissionRecord(
                current.id(),
                current.tenant(),
                current.actor(),
                current.templateId(),
                current.templateTitle(),
                current.subject(),
                current.requestId(),
                current.requestOwner(),
                MissionStage.VERIFIED,
                assessment.evaluation(),
                assessment.hadToolFailure(),
                assessment.readOnlyObserved(),
                cleanNote,
                current.createdAt(),
                now,
                now);
        store.save(verified);
        if (supervision != null) {
            supervision.auditAction(actor.getName(), "Mission vérifiée",
                    verified.templateId() + " (" + verified.id() + ") — " + verified.subject());
        }
        return verified;
    }

    private MissionRecord refreshEvaluation(MissionRecord current) {
        if (current.stage() == MissionStage.VERIFIED || current.requestId() == null) {
            return current;
        }
        WorkspaceRequest request = loadLinkedRequest(current);
        if (request == null) {
            return current;
        }
        var assessment = MissionEvaluator.evaluate(request, false, policy::isReadOnly);
        if (assessment.suggestedStage() == current.stage()
                && assessment.evaluation().equals(current.evaluation())
                && assessment.hadToolFailure() == current.hadToolFailure()
                && assessment.readOnlyObserved() == current.readOnlyObserved()) {
            return current;
        }
        MissionRecord refreshed = new MissionRecord(
                current.id(),
                current.tenant(),
                current.actor(),
                current.templateId(),
                current.templateTitle(),
                current.subject(),
                current.requestId(),
                current.requestOwner(),
                assessment.suggestedStage(),
                assessment.evaluation(),
                assessment.hadToolFailure(),
                assessment.readOnlyObserved(),
                current.verificationNote(),
                current.createdAt(),
                clock.instant(),
                current.verifiedAt());
        store.save(refreshed);
        return refreshed;
    }

    private WorkspaceRequest loadLinkedRequest(MissionRecord record) {
        if (record.requestId() == null || record.requestOwner() == null) {
            return null;
        }
        return workspaceStore.find(record.requestOwner(), record.requestId()).orElse(null);
    }

    private static String requireTenant(Principal actor) {
        if (actor == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        return ActorIdentity.tenantOf(actor);
    }
}
