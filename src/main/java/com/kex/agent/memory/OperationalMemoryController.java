// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.security.Principal;
import java.time.Clock;
import java.util.List;

import com.kex.agent.config.ActorIdentity;
import com.kex.agent.investigation.EpisodicMemory;
import com.kex.agent.investigation.IncidentRecord;
import com.kex.agent.skills.SkillsService;
import com.kex.agent.supervision.SupervisionService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * La mémoire opérationnelle d'un locataire en une lecture, chaque élément avec sa provenance et son
 * historique de validation ({@link OperationalMemory}). Lecture seule : approuver, rejeter ou effacer
 * restent les gestes de leurs écrans, avec leurs droits.
 *
 * <p>Même condition que {@link MemoryController} : sans mémoire, ni compétence ni souvenir n'existe.
 * La mémoire épisodique, elle, n'existe qu'avec les investigations, d'où le fournisseur facultatif.
 */
@RestController
@RequestMapping("/api/agent/operational-memory")
@ConditionalOnProperty(prefix = "kex.agent.memory", name = "enabled", havingValue = "true", matchIfMissing = true)
class OperationalMemoryController {

    private final SkillsService skills;
    private final MemoryService memory;
    private final ObjectProvider<EpisodicMemory> episodic;
    private final SupervisionService supervision;
    private final Clock clock;

    OperationalMemoryController(SkillsService skills, MemoryService memory, ObjectProvider<EpisodicMemory> episodic,
                                SupervisionService supervision, Clock clock) {
        this.skills = skills;
        this.memory = memory;
        this.episodic = episodic;
        this.supervision = supervision;
        this.clock = clock;
    }

    @GetMapping
    OperationalMemory.View view(Principal principal) {
        String tenant = ActorIdentity.tenantOf(principal);
        EpisodicMemory incidents = episodic.getIfAvailable();
        List<IncidentRecord> records = incidents == null ? null : incidents.list(tenant);
        return OperationalMemory.build(clock.instant(), skills.list(tenant), records,
                "kex.agent.investigation.enabled vaut false : aucun incident n'est retenu.",
                memory.list(tenant), supervision.audit());
    }
}
