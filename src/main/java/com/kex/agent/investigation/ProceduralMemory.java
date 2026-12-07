// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.kex.agent.memory.LearningEntry;

/**
 * Mémoire procédurale (§5.4, ADR-04) : les runbooks qu'un humain a validés, c'est-à-dire les
 * compétences {@code APPROVED} de la revue existante ({@code SkillsService}). Rien n'y est écrit
 * d'ici : une compétence en attente, rejetée ou retirée n'est pas un runbook, et un document trouvé
 * dans un corpus non plus tant qu'il n'a pas été promu.
 *
 * <p>L'identifiant d'un runbook est celui qui ouvre son titre ({@code RB-DB-LOCK-01 — Verrou…}), sinon
 * l'identifiant de la compétence.
 */
public final class ProceduralMemory {

    /** Un runbook validé, avec qui l'a validé et quand. */
    public record Runbook(String runbookId, String title, String markdown, String reviewedBy, Instant reviewedAt,
                          String skillId) {}

    private static final Pattern RUNBOOK_ID = Pattern.compile("^\\s*([A-Z][A-Z0-9]*(?:-[A-Z0-9]+)+)\\b");

    private final Function<String, List<LearningEntry>> approved;

    /** @param approved compétences approuvées d'un propriétaire, en pratique {@code SkillsService::approved} */
    public ProceduralMemory(Function<String, List<LearningEntry>> approved) {
        this.approved = approved;
    }

    /** Le runbook désigné, sinon celui dont le titre et le texte partagent le plus de mots avec {@code query}. */
    public Optional<Runbook> find(String tenant, String runbookId, String query) {
        List<Runbook> runbooks = approved.apply(tenant).stream().filter(entry -> "APPROVED".equals(entry.status()))
                .map(ProceduralMemory::runbook).toList();
        if (runbookId != null && !runbookId.isBlank()) {
            String wanted = runbookId.strip();
            return runbooks.stream().filter(r -> r.runbookId().equalsIgnoreCase(wanted) || r.skillId().equals(wanted))
                    .findFirst();
        }
        Set<String> words = EpisodicMemory.words(query);
        if (words.isEmpty()) return Optional.empty();
        return runbooks.stream().map(r -> new Object() {
            final Runbook runbook = r;
            final long common = words.stream().filter(EpisodicMemory.words(r.title() + " " + r.markdown())::contains).count();
        }).filter(candidate -> candidate.common > 0).max(Comparator.comparingLong(candidate -> candidate.common))
                .map(candidate -> candidate.runbook);
    }

    public static Runbook runbook(LearningEntry entry) {
        Matcher matcher = RUNBOOK_ID.matcher(entry.title() == null ? "" : entry.title());
        String id = matcher.find() ? matcher.group(1).toUpperCase(Locale.ROOT) : entry.id();
        return new Runbook(id, entry.title(), entry.markdown(), entry.reviewedBy(), entry.reviewedAt(), entry.id());
    }
}
