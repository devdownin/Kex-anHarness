// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.kex.agent.tools.ToolOutputScrubber;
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

    MemoryService(MemoryRepository repository, MemoryProperties properties, Clock clock) {
        this(repository, properties, clock, null);
    }

    MemoryService(MemoryRepository repository, MemoryProperties properties, Clock clock, ToolOutputScrubber scrubber) {
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
        // Comme EpisodicMemory : un souvenir persiste au-delà d'un tour, le masquage s'applique
        // toujours à l'écriture même si le masquage des sorties d'outils est coupé.
        this.scrubber = scrubber == null ? new ToolOutputScrubber() : scrubber;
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
        String id = UUID.randomUUID().toString();
        repository.add(new MemoryEntry(id, bounded, conversationId, clock.instant(), null, owner));

        if (!StringUtils.hasText(replaces)) {
            return "Retenu.";
        }
        return repository.active(clock.instant().minus(properties.retention())).stream()
                .anyMatch(entry -> owner.equals(entry.owner()) && entry.id().equals(replaces.strip()))
                && repository.supersede(replaces.strip(), id)
                ? "Retenu, et le souvenir remplacé est marqué périmé."
                : "Retenu, mais aucun souvenir valable ne porte cet identifiant : rien n'a été marqué périmé.";
    }

    List<MemoryFact> recall() { return recall("kex-internal"); }

    List<MemoryFact> recall(String owner) {
        MemoryIdentity.require(owner);
        Instant since = clock.instant().minus(properties.retention());
        return repository.active(since).stream()
                .filter(entry -> owner.equals(entry.owner()))
                .map(entry -> new MemoryFact(entry.id(), entry.content(), entry.conversationId(), entry.createdAt(),
                        entry.createdAt().plus(properties.retention()), "ASSERTED"))
                .toList();
    }

    /** Pour le Control Center : plus de champs que {@link #recall()}, rien pour le modèle. */
    List<MemoryView> list() { return list("kex-internal"); }

    public List<MemoryView> list(String owner) {
        MemoryIdentity.require(owner);
        Instant since = clock.instant().minus(properties.retention());
        return repository.active(since).stream()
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
