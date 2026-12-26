// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.kex.agent.tools.ToolOutputScrubber;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.util.StringUtils;

/**
 * La garde d'écriture tient ici, pas dans le prompt : le modèle choisit d'appeler l'outil, ce
 * service décide combien en rester (capacité, longueur, rétention) et masque secrets et données
 * personnelles avant toute persistance. La compter sur la seule bonne volonté du prompt système
 * laisserait la panne la plus citée sur ce sujet — pas de garde, tout devient permanent — dépendre
 * d'un modèle qui change.
 *
 * <p>Ne dépend volontairement pas de {@code SupervisionService} : ce bean nourrit le
 * {@code ChatClient} via {@link MemoryTools}, et {@code SupervisionService} dépend en retour
 * d'{@code AgentService}, donc du même {@code ChatClient} — une dépendance ici fermerait le cycle.
 * L'audit d'une suppression est donc écrit par {@link MemoryController}, hors de ce graphe.
 */
public class MemoryService {

    private final MemoryRepository repository;
    private final MemoryProperties properties;
    private final Clock clock;
    private final ToolOutputScrubber scrubber;
    private final MeterRegistry meters;

    MemoryService(MemoryRepository repository, MemoryProperties properties, Clock clock) {
        this(repository, properties, clock, null, null);
    }

    MemoryService(MemoryRepository repository, MemoryProperties properties, Clock clock, ToolOutputScrubber scrubber) {
        this(repository, properties, clock, scrubber, null);
    }

    MemoryService(MemoryRepository repository, MemoryProperties properties, Clock clock,
                  ToolOutputScrubber scrubber, MeterRegistry meters) {
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
        // Comme EpisodicMemory : un souvenir persiste au-delà d'un tour, le masquage s'applique
        // toujours à l'écriture même si le masquage des sorties d'outils est coupé.
        this.scrubber = scrubber == null ? new ToolOutputScrubber() : scrubber;
        this.meters = meters;
    }

    /**
     * @param replaces identifiant du souvenir devenu faux, {@code null} pour un fait nouveau. Sans
     *                 ce remplacement explicite, une correction s'ajouterait à côté du fait qu'elle
     *                 contredit et les deux seraient relus ensemble.
     */
    String remember(String content, String replaces, String conversationId) {
        return remember("kex-internal", content, replaces, conversationId);
    }

    String remember(String owner, String content, String replaces, String conversationId) {
        MemoryIdentity.require(owner);
        String trimmed = content == null ? "" : content.strip();
        if (trimmed.isEmpty()) {
            return "Rien à retenir : contenu vide.";
        }
        // Masquer avant de tronquer : une coupure au milieu d'un secret laisserait un fragment non reconnu.
        String scrubbed = scrubber.scrub(trimmed).text();
        String bounded = scrubbed.length() > properties.maxContentLength()
                ? scrubbed.substring(0, properties.maxContentLength())
                : scrubbed;
        Instant now = clock.instant();
        Instant since = now.minus(properties.retention());
        List<MemoryEntry> activeForOwner = repository.active(since).stream()
                .filter(entry -> owner.equals(entry.owner()))
                .toList();
        List<OperationalBeliefExtractor.Conflict> conflicts = !StringUtils.hasText(replaces)
                ? OperationalBeliefExtractor.detectConflicts(bounded, activeForOwner)
                : List.of();
        if (!conflicts.isEmpty() && meters != null) {
            Counter.builder("kex.memory.bitemporal.conflicts")
                    .description("Conflits de croyances opérationnelles détectés lors de l'écriture mémoire")
                    .register(meters)
                    .increment(conflicts.size());
        }

        String id = UUID.randomUUID().toString();
        repository.add(new MemoryEntry(id, bounded, conversationId, now, null, owner, null));

        if (!StringUtils.hasText(replaces)) {
            if (conflicts.isEmpty()) {
                return "Retenu.";
            }
            OperationalBeliefExtractor.Conflict first = conflicts.getFirst();
            return "Retenu. Conflit potentiel détecté avec le souvenir existant " + first.existingId()
                    + " (" + first.normalizedKey() + " : « " + first.previousValue() + " » -> « " + first.newValue()
                    + " ») : rappelle remember_fact avec replaces=" + first.existingId()
                    + " s'il s'agit d'une mise à jour.";
        }
        return activeForOwner.stream().anyMatch(entry -> entry.id().equals(replaces.strip()))
                && repository.supersede(replaces.strip(), id, now)
                ? "Retenu, et le souvenir remplacé est marqué périmé."
                : "Retenu, mais aucun souvenir valable ne porte cet identifiant : rien n'a été marqué périmé.";
    }

    List<MemoryFact> recall() { return recall("kex-internal"); }

    List<MemoryFact> recall(String owner) {
        MemoryIdentity.require(owner);
        recordRead("current");
        Instant since = clock.instant().minus(properties.retention());
        return toFacts(repository.active(since), owner);
    }

    List<MemoryFact> recallAt(String owner, String rawAsOf) {
        if (!StringUtils.hasText(rawAsOf)) {
            return recall(owner);
        }
        return recallAt(owner, OperationalBeliefExtractor.parseAsOf(rawAsOf, clock));
    }

    List<MemoryFact> recallAt(String owner, Instant asOf) {
        MemoryIdentity.require(owner);
        if (asOf == null) {
            return recall(owner);
        }
        if (asOf.isAfter(clock.instant())) {
            throw new IllegalArgumentException("Date asOf dans le futur");
        }
        recordRead("as_of");
        Instant since = asOf.minus(properties.retention());
        return toFacts(repository.activeAt(since, asOf), owner);
    }

    private void recordRead(String mode) {
        if (meters != null) {
            Counter.builder("kex.memory.bitemporal.reads")
                    .description("Lectures mémoire de faits (état courant ou vue historique asOf)")
                    .tag("mode", mode)
                    .register(meters)
                    .increment();
        }
    }

    /** Pour le Control Center : plus de champs que {@link #recall()}, rien pour le modèle. */
    List<MemoryView> list() { return list("kex-internal"); }

    public List<MemoryView> list(String owner) {
        MemoryIdentity.require(owner);
        Instant since = clock.instant().minus(properties.retention());
        return toViews(repository.active(since), owner);
    }

    public List<MemoryView> listAt(String owner, String rawAsOf) {
        MemoryIdentity.require(owner);
        if (!StringUtils.hasText(rawAsOf)) {
            return list(owner);
        }
        Instant asOf = OperationalBeliefExtractor.parseAsOf(rawAsOf, clock);
        if (asOf.isAfter(clock.instant())) {
            throw new IllegalArgumentException("Date asOf dans le futur");
        }
        Instant since = asOf.minus(properties.retention());
        return toViews(repository.activeAt(since, asOf), owner);
    }

    private List<MemoryFact> toFacts(List<MemoryEntry> entries, String owner) {
        return entries.stream()
                .filter(entry -> owner.equals(entry.owner()))
                .map(entry -> new MemoryFact(entry.id(), entry.content(), entry.conversationId(), entry.createdAt(),
                        entry.createdAt().plus(properties.retention()), "ASSERTED"))
                .toList();
    }

    private static List<MemoryView> toViews(List<MemoryEntry> entries, String owner) {
        return entries.stream()
                .filter(entry -> owner.equals(entry.owner()))
                .map(entry -> new MemoryView(entry.id(), entry.content(), entry.conversationId(), entry.createdAt()))
                .toList();
    }

    /**
     * Suppression par un opérateur, jamais par le modèle : aucun outil ne l'expose. L'appelant
     * ({@link MemoryController}) écrit l'audit à partir de l'entrée rendue ici.
     */
    MemoryEntry forget(String id) { return forget("kex-internal", id); }

    MemoryEntry forget(String owner, String id) {
        MemoryIdentity.require(owner);
        if (list(owner).stream().noneMatch(entry -> entry.id().equals(id))) {
            throw new UnknownMemoryException(id);
        }
        return repository.forget(id).orElseThrow(() -> new UnknownMemoryException(id));
    }
}
