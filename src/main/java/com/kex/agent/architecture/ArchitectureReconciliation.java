// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architecture;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.manifest.ManifestReceivedEvent;
import com.kex.agent.manifest.ManifestService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;

/**
 * Domaine Architecture Reconciliation d'ARGOS (A2.2) : à chaque manifeste neuf, le graphe attendu
 * est réassemblé depuis les manifestes en vigueur ({@code PENDING}) et gardé en instantané identifié.
 * Il signale ce que les déclarations ont d'incompatible entre elles ; il ne lit pas le cluster —
 * l'observé est l'affaire de la conformité (A3.3) — et il ne change rien à la supervision.
 */
public class ArchitectureReconciliation {

    private static final Logger log = LoggerFactory.getLogger(ArchitectureReconciliation.class);

    private final ManifestService manifests;
    private final ArchitectureSnapshotStore store;
    private final ArchitectureAssembler assembler;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    public ArchitectureReconciliation(ManifestService manifests, ArchitectureSnapshotStore store,
                                      ObjectMapper objectMapper, Clock clock) {
        this(manifests, store, objectMapper, clock, event -> { });
    }

    public ArchitectureReconciliation(ManifestService manifests, ArchitectureSnapshotStore store,
                                      ObjectMapper objectMapper, Clock clock, ApplicationEventPublisher events) {
        this.manifests = manifests;
        this.store = store;
        this.assembler = new ArchitectureAssembler(objectMapper);
        this.clock = clock;
        this.events = events;
    }

    /**
     * Assemble et garde l'instantané des manifestes en vigueur ; le même ensemble redonne le même
     * identifiant. Vide sans manifeste : un graphe vide affirmerait qu'il n'y a rien à superviser.
     */
    public synchronized Optional<ArchitectureSnapshot> snapshot() {
        var current = manifests.current();
        if (current.isEmpty()) {
            return Optional.empty();
        }
        ArchitectureSnapshot snapshot = assembler.assemble(current, clock.instant());
        store.save(snapshot);
        log.info("Instantané d'architecture {} : {} manifeste(s), {} topic(s), {} écart(s) dont {} avertissement(s)",
                snapshot.id(), snapshot.manifests().size(), snapshot.topics().size(),
                snapshot.incompatibilities().size(), snapshot.warnings());
        return Optional.of(snapshot);
    }

    /**
     * Un manifeste neuf change l'ensemble en vigueur. Une panne ici ne doit pas faire échouer la
     * réception, qui a déjà eu lieu : elle est journalisée, et le prochain manifeste ou un
     * {@code POST …/snapshots} réassemble.
     */
    @EventListener
    public void onManifestReceived(ManifestReceivedEvent event) {
        try {
            snapshot().ifPresent(taken -> events.publishEvent(new ArchitectureSnapshotTaken(taken, event.manifest())));
        } catch (RuntimeException e) {
            log.warn("Instantané d'architecture non assemblé après {}@{} : {}", event.manifest().componentId(),
                    event.manifest().commit(), e.getMessage());
        }
    }

    public Optional<ArchitectureSnapshot> latest() {
        return store.recent(1).stream().findFirst();
    }

    public Optional<ArchitectureSnapshot> find(String id) {
        return store.find(id);
    }

    public List<ArchitectureSnapshot> recent(int limit) {
        return store.recent(limit);
    }
}
