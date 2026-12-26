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

    /** Un runbook retrouvé par recherche hybride, avec son score et ses raisons. */
    public record RunbookMatch(Runbook runbook, double score, List<String> reasons) {}

    /** Le runbook désigné, sinon celui dont le titre et le texte partagent le plus de mots avec {@code query}. */
    public Optional<Runbook> find(String tenant, String runbookId, String query) {
        return search(tenant, runbookId, query, 1).stream().map(RunbookMatch::runbook).findFirst();
    }

    /**
     * Classe jusqu'à {@code limit} runbooks approuvés en combinant identifiant exact, déclencheurs
     * déclarés ({@link LearningEntry#triggers()}) et recouvrement lexical (titre + corps) via
     * {@link HybridRecallFusion}.
     */
    public List<RunbookMatch> search(String tenant, String runbookId, String query, int limit) {
        List<LearningEntry> entries = approved.apply(tenant).stream()
                .filter(entry -> "APPROVED".equals(entry.status()))
                .toList();
        if (entries.isEmpty()) return List.of();
        if (runbookId != null && !runbookId.isBlank()) {
            String wanted = runbookId.strip();
            return entries.stream()
                    .map(ProceduralMemory::runbook)
                    .filter(r -> r.runbookId().equalsIgnoreCase(wanted) || r.skillId().equals(wanted))
                    .findFirst()
                    .map(r -> List.of(new RunbookMatch(r, 1.0, List.of("identifiant exact"))))
                    .orElse(List.of());
        }
        Set<String> words = EpisodicMemory.words(query);
        String lowerQuery = query == null ? "" : query.toLowerCase(Locale.ROOT);
        if (words.isEmpty() && lowerQuery.isBlank()) return List.of();

        java.util.Map<String, Runbook> byId = new java.util.LinkedHashMap<>();
        List<HybridRecallFusion.Candidate> lexicalHits = new java.util.ArrayList<>();
        List<HybridRecallFusion.Candidate> triggerHits = new java.util.ArrayList<>();

        for (LearningEntry entry : entries) {
            Runbook rb = runbook(entry);
            byId.put(rb.skillId(), rb);

            long titleMatches = words.stream().filter(EpisodicMemory.words(rb.title())::contains).count();
            long bodyMatches = words.stream().filter(EpisodicMemory.words(rb.markdown())::contains).count();
            double lexScore = titleMatches * 2.0 + bodyMatches;
            if (lexScore > 0.0) {
                lexicalHits.add(new HybridRecallFusion.Candidate(rb.skillId(), lexScore,
                        (titleMatches + bodyMatches) + " mot(s) en commun"));
            }

            long matchedTriggers = entry.triggers().stream()
                    .filter(t -> t != null && !t.isBlank() && lowerQuery.contains(t.toLowerCase(Locale.ROOT)))
                    .count();
            if (matchedTriggers > 0) {
                triggerHits.add(new HybridRecallFusion.Candidate(rb.skillId(), matchedTriggers,
                        matchedTriggers + " déclencheur(s) apparié(s)"));
            }
        }

        lexicalHits.sort(Comparator.comparingDouble(HybridRecallFusion.Candidate::rawScore).reversed());
        triggerHits.sort(Comparator.comparingDouble(HybridRecallFusion.Candidate::rawScore).reversed());

        java.util.Map<QueryIntentRouter.Channel, List<HybridRecallFusion.Candidate>> channels =
                new java.util.EnumMap<>(QueryIntentRouter.Channel.class);
        channels.put(QueryIntentRouter.Channel.LEXICAL, lexicalHits);
        channels.put(QueryIntentRouter.Channel.PROCEDURAL, triggerHits);

        List<HybridRecallFusion.FusedItem> fused = HybridRecallFusion.fuse(channels,
                QueryIntentRouter.route(query), List.of());
        if (fused.isEmpty()) return List.of();
        double max = fused.getFirst().score();
        return fused.stream()
                .limit(Math.max(1, Math.min(limit, 10)))
                .map(item -> new RunbookMatch(byId.get(item.id()),
                        max <= 0.0 ? 0.0 : Math.round((item.score() / max) * 100.0) / 100.0,
                        item.reasons()))
                .toList();
    }

    static Runbook runbook(LearningEntry entry) {
        Matcher matcher = RUNBOOK_ID.matcher(entry.title() == null ? "" : entry.title());
        String id = matcher.find() ? matcher.group(1).toUpperCase(Locale.ROOT) : entry.id();
        return new Runbook(id, entry.title(), entry.markdown(), entry.reviewedBy(), entry.reviewedAt(), entry.id());
    }
}
