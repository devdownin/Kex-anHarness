// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.skills;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.LongTermMemoryService;
import com.kex.agent.memory.MemoryProperties;
import com.kex.agent.memory.SkillScope;

/**
 * Regarde ce que la bibliothèque de compétences fait réellement au prompt. Chaque échange réussi en
 * propose une nouvelle, et rien ne les retirait jamais : la bibliothèque ne faisait que grandir
 * pendant que seules les premières agissaient, sans qu'un écran le dise.
 *
 * <p>Il n'agit pas de lui-même, et ce n'est pas une prudence de façade : retirer une compétence
 * change le comportement de toutes les conversations suivantes du même propriétaire, exactement ce
 * qu'une approbation humaine nommée existe pour trancher. Il n'est pas non plus branché sur une
 * minuterie — en multi-instance, chaque réplique rendrait le même verdict et notifierait en double,
 * le piège déjà documenté pour le cycle de supervision.
 *
 * <p>Aucune note inventée. Ce rapport ne dit que ce qui est mesurable — laquelle agit, laquelle
 * dort, laquelle en double une autre, laquelle n'a pas été revue depuis longtemps, et combien de fois
 * une compétence de domaine a été ouverte par {@code read_skill}. Une lecture n'est pas un succès :
 * c'est un plancher d'usage, pas une note de qualité.
 */
public final class SkillCurator {
    private final SkillsService skills;
    private final LongTermMemoryService memory;
    private final String systemPrompt;
    private final MemoryProperties properties;
    private final Clock clock;
    private final String currentModel;

    /**
     * @param memory       pour mesurer le contexte durable avec le code qui le construit, et non une
     *                     estimation qui divergerait de ce que le modèle reçoit vraiment
     * @param systemPrompt le prompt système configuré, présent dans chaque échange
     */
    public SkillCurator(SkillsService skills, LongTermMemoryService memory, String systemPrompt,
                        MemoryProperties properties, Clock clock) {
        this(skills, memory, systemPrompt, properties, clock, null);
    }

    public SkillCurator(SkillsService skills, LongTermMemoryService memory, String systemPrompt,
                        MemoryProperties properties, Clock clock, String currentModel) {
        this.skills = skills;
        this.memory = memory;
        this.systemPrompt = systemPrompt == null ? "" : systemPrompt;
        this.properties = properties;
        this.clock = clock;
        this.currentModel = (currentModel == null || currentModel.isBlank()) ? null : currentModel.trim();
    }

    public SkillCuration curate(String owner) {
        List<LearningEntry> ranked = skills.ranked(owner);
        MemoryProperties.Skills limits = properties.skills();
        // Sans demande, `injectable` rend exactement ce qui agit partout ; les compétences à
        // déclencheurs ne sont ni injectées d'office ni en sommeil, elles attendent leur sujet.
        List<LearningEntry> always = skills.injectable(owner, null, null, limits);
        List<LearningEntry> conditional = ranked.stream()
                .filter(entry -> entry.effectiveScope() == SkillScope.DOMAIN && !entry.triggers().isEmpty())
                .toList();
        List<LearningEntry> dormant = ranked.stream()
                .filter(entry -> !always.contains(entry) && !conditional.contains(entry)).toList();
        Instant cutoff = clock.instant().minus(limits.staleAfter());
        List<SkillCuration.Digest> stale = digests(ranked.stream()
                .filter(entry -> entry.reviewedAt().isBefore(cutoff)).toList());
        List<SkillCuration.Digest> injected = digests(always);
        int characters = injected.stream().mapToInt(SkillCuration.Digest::characters).sum();
        List<SkillCuration.Digest> unread = digests(ranked.stream()
                .filter(entry -> entry.effectiveScope() == SkillScope.DOMAIN && entry.reads() == 0).toList());
        // Sans demande ni candidate, et avec outils : ce qu'un échange ordinaire reçoit quoi qu'il dise.
        int durable = memory.durable(owner, null, null, true).text().length();
        List<SkillCuration.Digest> unverified = currentModel == null ? List.of() : unverifiedForModel(owner, currentModel);
        return new SkillCuration(ranked.size(), injected, digests(conditional), digests(dormant), unread, stale,
                duplicates(ranked), characters,
                SkillCuration.AlwaysOn.of(systemPrompt.length(), durable, limits.alwaysOnBudget()),
                currentModel, unverified);
    }

    /**
     * Signale les compétences approuvées qui n'ont jamais été rejouées sur {@code currentModel}
     * (arXiv:2611.18856v1 §4.3 : un réglage validé sur un modèle peut régresser sur un autre).
     */
    public List<SkillCuration.Digest> unverifiedForModel(String owner, String currentModel) {
        if (currentModel == null || currentModel.isBlank()) return List.of();
        String target = currentModel.trim();
        return digests(skills.ranked(owner).stream()
                .filter(entry -> entry.probes().stream()
                        .noneMatch(probe -> probe.provenance() != null
                                && target.equalsIgnoreCase(probe.provenance().model())))
                .toList());
    }

    /**
     * Deux compétences au même titre normalisé se lisent comme une seule à l'écran, et pèsent deux
     * fois dans le prompt. La comparaison reste sur le titre : rapprocher deux procédures sur leur
     * contenu demanderait un jugement, donc un appel au modèle, donc un verdict non reproductible.
     */
    private List<SkillCuration.Duplicate> duplicates(List<LearningEntry> ranked) {
        Map<String, List<LearningEntry>> byTitle = new LinkedHashMap<>();
        for (LearningEntry entry : ranked) {
            byTitle.computeIfAbsent(normalize(entry.title()), key -> new ArrayList<>()).add(entry);
        }
        return byTitle.values().stream()
                .filter(group -> group.size() > 1)
                .map(group -> new SkillCuration.Duplicate(group.getFirst().title(), digests(group)))
                .toList();
    }

    private List<SkillCuration.Digest> digests(List<LearningEntry> entries) {
        return entries.stream()
                .map(entry -> new SkillCuration.Digest(entry.id(), entry.title(), entry.reviewedAt(),
                        entry.reviewedBy(),
                        Math.min(entry.markdown().length(), properties.skills().charactersPerSkill()),
                        entry.effectiveScope(), entry.triggers(), entry.reads(), entry.lastReadAt()))
                .toList();
    }

    private static String normalize(String title) {
        return title.strip().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", " ");
    }
}
