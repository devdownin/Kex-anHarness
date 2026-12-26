// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.skills;

import java.security.Principal;
import java.util.List;

import com.kex.agent.config.ActorIdentity;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.SkillScope;
import com.kex.agent.supervision.SupervisionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/agent/skills")
@ConditionalOnProperty(prefix = "kex.agent.memory", name = "enabled", havingValue = "true", matchIfMissing = true)
class SkillsController {
    private final SkillsService skills;
    private final SkillCurator curator;
    private final SkillProbeService probes;
    private final SupervisionService supervision;

    SkillsController(SkillsService skills, SkillCurator curator, SkillProbeService probes,
            SupervisionService supervision) {
        this.skills = skills;
        this.curator = curator;
        this.probes = probes;
        this.supervision = supervision;
    }

    @GetMapping
    List<LearningEntry> list(Principal principal) {
        return skills.list(tenant(principal));
    }

    /**
     * Lecture seule pour les utilisateurs de chat : aucune proposition en attente
     * ni revue transverse.
     */
    @GetMapping("/available")
    List<LearningEntry> available(Principal principal) {
        return skills.ranked(tenant(principal));
    }

    /**
     * Ce qu'un administrateur a le droit de trancher, tous locataires confondus,
     * sans en connaître
     * les identifiants à l'avance. {@code review}/{@code reject} restent
     * volontairement transverses
     * — la boucle de refus attribue une compétence à l'opérateur qui a refusé,
     * jamais à
     * l'administrateur qui approuve, et exiger que les deux partagent un locataire
     * rendrait la
     * revue inapprouvable par défaut, exactement le blocage que la résolution par
     * identifiant a
     * déjà corrigé une fois. Sans cette liste, la seule façon de trouver ce qu'on
     * peut trancher
     * était de lire un identifiant dans l'audit, entrée par entrée.
     */
    @GetMapping("/review-queue")
    List<LearningEntry> reviewQueue() {
        return skills.pendingReviews();
    }

    /**
     * Ce que la bibliothèque fait au prompt : ce qui agit, ce qui dort, ce qui se
     * répète.
     */
    @GetMapping("/curation")
    SkillCuration curation(Principal principal) {
        return curator.curate(tenant(principal));
    }

    /** Le curateur signale, un humain nommé retire — jamais l'inverse. */
    @PostMapping("/{id}/retire")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void retire(@PathVariable String id, @Valid @RequestBody Retirement retirement, Principal principal) {
        String actor = actor(principal);
        skills.retire(id, actor, retirement.reason());
        supervision.auditAction(actor, "Compétence retirée", id + " : " + retirement.reason());
    }

    /** Imported or authored procedures always go through the same pending state. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    LearningEntry propose(@Valid @RequestBody Proposal proposal, Principal principal) {
        LearningEntry entry = skills.propose(tenant(principal), proposal.title(), proposal.markdown(),
                proposal.evidence(), proposal.conversationId(), null, proposal.scope(), proposal.triggers());
        supervision.auditAction(actor(principal), "Compétence proposée", entry.id());
        return entry;
    }

    /**
     * Même niveau d'accès que trancher : le rejeu dépense du budget de modèle et
     * appelle des
     * outils réels au nom du locataire propriétaire, pas de celui qui le demande.
     */
    /**
     * Même niveau d'accès que le rejeu qu'elle prépare : elle lit une compétence en
     * attente de
     * n'importe quel propriétaire, comme la file de revue.
     */
    @GetMapping("/{id}/probe-suggestion")
    ProbeSuggestion probeSuggestion(@PathVariable String id) {
        return ProbeSuggestion.of(skills.pending(id));
    }

    /**
     * Ce qu'un humain a déjà écarté sous ce titre ou ce texte : à lire avant de
     * trancher à nouveau.
     */
    @GetMapping("/{id}/precedents")
    List<LearningEntry> precedents(@PathVariable String id) {
        return skills.precedents(id);
    }

    /**
     * Diagnostic consultatif pré-approbation combinant le dernier rejeu, son éventuel contrat
     * déterministe et la porte anti-régression à 5 invariants. Ne tranche jamais à la place de
     * l'administrateur.
     */
    @GetMapping("/{id}/promotion-check")
    SkillPromotionDiagnostics.PromotionCheck promotionCheck(@PathVariable String id) {
        return SkillPromotionDiagnostics.evaluate(skills.pending(id), skills.precedents(id));
    }

    @PostMapping("/{id}/probe")
    LearningEntry probe(@PathVariable String id, @Valid @RequestBody ProbeRequest request, Principal principal) {
        String actor = actor(principal);
        int repetitions = request.repetitions() == null ? 1 : request.repetitions();
        boolean hasContract = request.contract() != null && !request.contract().isBlank();
        boolean hasRoute = request.routeId() != null && !request.routeId().isBlank();
        boolean hasSimMetadata = (request.rootCause() != null && !request.rootCause().isBlank())
                || (request.predictedEffects() != null && !request.predictedEffects().isEmpty());
        LearningEntry entry;
        if (hasContract) {
            entry = probes.probe(id, request.request(), repetitions, actor, request.rootCause(),
                    request.predictedEffects(), request.routeId(), request.contract());
        }
        else if (hasRoute) {
            entry = probes.probe(id, request.request(), repetitions, actor, request.rootCause(),
                    request.predictedEffects(), request.routeId());
        }
        else if (hasSimMetadata) {
            entry = probes.probe(id, request.request(), repetitions, actor, request.rootCause(),
                    request.predictedEffects());
        }
        else {
            entry = probes.probe(id, request.request(), repetitions, actor);
        }
        supervision.auditAction(actor, "Compétence rejouée", id);
        return entry;
    }

    /**
     * Même niveau que le rejeu seul : il dépense du budget de modèle et appelle des
     * outils réels.
     */
    @PostMapping("/probe-together")
    List<LearningEntry> probeTogether(@Valid @RequestBody TogetherRequest request, Principal principal) {
        String actor = actor(principal);
        List<LearningEntry> entries = probes.probeTogether(request.ids(), request.request(),
                request.repetitions() == null ? 1 : request.repetitions(), actor);
        supervision.auditAction(actor, "Compétences rejouées ensemble", String.join(", ", request.ids()));
        return entries;
    }

    @PostMapping("/{id}/approve")
    LearningEntry approve(@PathVariable String id, @Valid @RequestBody Review review, Principal principal) {
        return decide(id, true, review, principal);
    }

    @PostMapping("/{id}/reject")
    LearningEntry reject(@PathVariable String id, @Valid @RequestBody Review review, Principal principal) {
        return decide(id, false, review, principal);
    }

    private LearningEntry decide(String id, boolean approve, Review review, Principal principal) {
        String actor = actor(principal);
        LearningEntry entry = skills.review(id, approve, actor, review.reason());
        supervision.auditAction(actor, approve ? "Compétence approuvée" : "Compétence rejetée",
                id + " : " + review.reason());
        return entry;
    }

    private static String actor(Principal principal) {
        if (principal == null)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return principal.getName();
    }

    /**
     * Une compétence approuvée enrichit le contexte de tout le locataire : c'est
     * lui qui la
     * possède, pas l'administrateur qui a tranché — l'audit garde qui.
     */
    private static String tenant(Principal principal) {
        actor(principal);
        return ActorIdentity.tenantOf(principal);
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail conflict(IllegalStateException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalid(IllegalArgumentException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    record Proposal(@NotBlank @Size(max = 200) String title,
            @NotBlank @Size(max = 12000) String markdown,
            @NotBlank @Size(max = 4000) String evidence,
            @Size(max = 255) String conversationId,
            SkillScope scope,
            @Size(max = 10) List<@Size(max = 60) String> triggers) {
    }

    record ProbeRequest(@NotBlank @Size(max = 4000) String request,
            @Min(1) @Max(SkillProbeService.MAX_REPETITIONS) Integer repetitions,
            @Size(max = 300) String rootCause,
            @Size(max = 10) List<@Size(max = 200) String> predictedEffects,
            @Size(max = 80) String routeId,
            @Size(max = 500) String contract) {
        ProbeRequest(String request, Integer repetitions) {
            this(request, repetitions, null, null, null, null);
        }

        ProbeRequest(String request, Integer repetitions, String rootCause, List<String> predictedEffects) {
            this(request, repetitions, rootCause, predictedEffects, null, null);
        }

        ProbeRequest(String request, Integer repetitions, String rootCause, List<String> predictedEffects,
                String routeId) {
            this(request, repetitions, rootCause, predictedEffects, routeId, null);
        }
    }

    record TogetherRequest(@NotNull @Size(min = 2, max = SkillProbeService.MAX_TOGETHER) List<@NotBlank String> ids,
            @NotBlank @Size(max = 4000) String request,
            @Min(1) @Max(SkillProbeService.MAX_REPETITIONS) Integer repetitions) {
    }

    record Review(@Size(max = 2000) String reason) {
    }

    /**
     * Motif obligatoire, contrairement à une revue : un retrait sans raison est
     * irrelisable.
     */
    record Retirement(@NotBlank @Size(max = 2000) String reason) {
    }
}
