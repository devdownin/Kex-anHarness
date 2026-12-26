// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.harness;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Journal structuré d'évolution du harnais inspiré de Self-Improvement Memory (SIM,
 * arXiv:2611.18856v1 — Annexe D.3).
 *
 * <p>Regroupe les modifications du harnais (prompts, sélection d'outils, troncature, garde-fous)
 * par cause racine récurrente, en conservant justification, prédictions déclarées avant test,
 * résultats observés (y compris les échecs) et provenance {@code (domain, model)}.
 */
public record SelfImprovementMemory(
        int nextId,
        Map<String, String> carriedFrom,
        Map<String, String> aliases,
        List<ProblemEntry> problems) {

    public SelfImprovementMemory {
        if (nextId < 1) throw new IllegalArgumentException("nextId doit être >= 1");
        carriedFrom = carriedFrom == null ? Map.of() : Map.copyOf(carriedFrom);
        aliases = aliases == null ? Map.of() : Map.copyOf(aliases);
        problems = problems == null ? List.of() : List.copyOf(problems);
    }

    public static SelfImprovementMemory empty() {
        return new SelfImprovementMemory(1, Map.of(), Map.of(), List.of());
    }

    public record ProblemEntry(String id, String name, int openedRound, List<Attempt> attempts) {
        public ProblemEntry {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("Identifiant de problème requis");
            if (name == null || name.isBlank()) throw new IllegalArgumentException("Cause racine requise");
            name = name.trim();
            attempts = attempts == null ? List.of() : List.copyOf(attempts);
        }

        public ProblemEntry withAttempt(Attempt attempt) {
            List<Attempt> next = new ArrayList<>(attempts);
            next.add(Objects.requireNonNull(attempt));
            return new ProblemEntry(id, name, openedRound, next);
        }
    }

    public record Attempt(
            int round,
            boolean accepted,
            String what,
            List<String> files,
            List<String> predicted,
            List<String> fixed,
            List<String> missed,
            int passed,
            int total,
            String domain,
            String model,
            Instant recordedAt) {

        public Attempt {
            if (what == null || what.isBlank()) throw new IllegalArgumentException("Description de tentative requise");
            if (passed < 0 || total < 0 || (total > 0 && passed > total)) {
                throw new IllegalArgumentException("Compteurs passed/total invalides");
            }
            what = what.trim();
            files = files == null ? List.of() : List.copyOf(files);
            predicted = predicted == null ? List.of() : List.copyOf(predicted);
            fixed = fixed == null ? List.of() : List.copyOf(fixed);
            missed = missed == null ? List.of() : List.copyOf(missed);
            domain = domain == null ? "" : domain.trim();
            model = model == null ? "" : model.trim();
        }
    }

    /**
     * Ajoute une tentative sous la cause racine correspondante (correspondance exacte normalisée),
     * ou ouvre une nouvelle entrée {@code P<nextId>} sans jamais perdre l'historique existant.
     */
    public SelfImprovementMemory recordAttempt(String rootCauseName, Attempt attempt) {
        if (rootCauseName == null || rootCauseName.isBlank()) {
            throw new IllegalArgumentException("Cause racine requise");
        }
        Objects.requireNonNull(attempt);
        String normalized = normalize(rootCauseName);
        List<ProblemEntry> updated = new ArrayList<>(problems.size() + 1);
        boolean matched = false;
        for (ProblemEntry entry : problems) {
            if (!matched && normalize(entry.name()).equals(normalized)) {
                updated.add(entry.withAttempt(attempt));
                matched = true;
            }
            else {
                updated.add(entry);
            }
        }
        if (matched) {
            return new SelfImprovementMemory(nextId, carriedFrom, aliases, updated);
        }
        String newId = "P" + nextId;
        updated.add(new ProblemEntry(newId, rootCauseName.trim(), attempt.round(), List.of(attempt)));
        return new SelfImprovementMemory(nextId + 1, carriedFrom, aliases, updated);
    }

    /** Fusionne deux entrées en conservant toutes les tentatives et en enregistrant l'alias. */
    public SelfImprovementMemory merge(String fromId, String intoId) {
        if (fromId == null || intoId == null || fromId.equals(intoId)) {
            throw new IllegalArgumentException("Identifiants de fusion distincts requis");
        }
        ProblemEntry source = problems.stream().filter(p -> p.id().equals(fromId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Entrée introuvable : " + fromId));
        ProblemEntry target = problems.stream().filter(p -> p.id().equals(intoId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Entrée introuvable : " + intoId));

        List<Attempt> mergedAttempts = new ArrayList<>(target.attempts());
        mergedAttempts.addAll(source.attempts());
        List<ProblemEntry> nextProblems = new ArrayList<>();
        for (ProblemEntry entry : problems) {
            if (entry.id().equals(fromId)) continue;
            if (entry.id().equals(intoId)) {
                nextProblems.add(new ProblemEntry(target.id(), target.name(),
                        Math.min(target.openedRound(), source.openedRound()), mergedAttempts));
            }
            else {
                nextProblems.add(entry);
            }
        }
        Map<String, String> nextAliases = new LinkedHashMap<>(aliases);
        nextAliases.put(fromId, intoId);
        return new SelfImprovementMemory(nextId, carriedFrom, nextAliases, nextProblems);
    }

    /** Liste les prédictions déclarées mais jamais encore observées dans {@code fixed}. */
    public Set<String> unresolvedPredictions() {
        Set<String> allPredicted = new LinkedHashSet<>();
        Set<String> allFixed = new LinkedHashSet<>();
        for (ProblemEntry entry : problems) {
            for (Attempt attempt : entry.attempts()) {
                allPredicted.addAll(attempt.predicted());
                allFixed.addAll(attempt.fixed());
            }
        }
        allPredicted.removeAll(allFixed);
        return Set.copyOf(allPredicted);
    }

    /** Évalue une évolution candidate via la porte anti-régression à 5 invariants. */
    public static PromotionGate.Decision evaluatePromotion(PromotionGate.Candidate candidate,
                                                           PromotionGate.Config config) {
        return PromotionGate.evaluate(candidate, config);
    }

    /** Classe une cause d'échec pour séparer défauts du harnais et plafond du modèle ({@code POLICY_CEILING}). */
    public static PromotionGate.FailureClass classifyFailure(String rootCause, boolean recalledHit,
                                                             int contextItemCount, boolean hasStaleConflict) {
        return PromotionGate.classifyFailure(rootCause, recalledHit, contextItemCount, hasStaleConflict);
    }

    private static String normalize(String text) {
        return text.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }
}
