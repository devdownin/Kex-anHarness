// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Dépôt d'une alerte dans le moteur, et lancement de sa boucle. Commun au webhook Alertmanager et aux
 * alertes que Kex lève lui-même : un seul endroit décide quand dépenser des jetons sans opérateur.
 */
public final class AlertIntake {

    private static final Logger log = LoggerFactory.getLogger(AlertIntake.class);

    private final InvestigationEngine engine;
    private final ObjectProvider<InvestigationRunner> runner;
    private final Executor executor;

    public AlertIntake(InvestigationEngine engine, ObjectProvider<InvestigationRunner> runner) {
        this(engine, runner, Executors.newVirtualThreadPerTaskExecutor());
    }

    public AlertIntake(InvestigationEngine engine, ObjectProvider<InvestigationRunner> runner, Executor executor) {
        this.engine = engine;
        this.runner = runner;
        this.executor = executor;
    }

    /** @param notStarted pourquoi la boucle n'est pas partie ; {@code null} si elle est partie */
    public record Received(InvestigationEngine.Ingestion ingestion, String notStarted) {
        public String id() {
            return ingestion.investigation().id();
        }
    }

    public boolean canRun() {
        return runner.getIfAvailable() != null;
    }

    /** Un doublon ou un signal corrélé ne lance rien : l'investigation qui le porte a déjà eu sa chance. */
    public Received receive(String tenant, String source, String alertName, Map<String, String> scope,
                            Map<String, Object> alert, boolean autoRun, Duration cooldown) {
        var ingestion = engine.ingest(tenant, source, alertName, scope, alert);
        if (ingestion.attached()) {
            return new Received(ingestion, "rattachée à une investigation déjà ouverte");
        }
        String notStarted = notStarted(tenant, ingestion.investigation(), autoRun, cooldown);
        if (notStarted == null) start(tenant, ingestion.investigation().id());
        return new Received(ingestion, notStarted);
    }

    public Optional<Investigation> resolved(String tenant, String source, String alertName, Map<String, String> scope,
                                            String reason) {
        return engine.resolved(tenant, source, alertName, scope, reason);
    }

    private String notStarted(String tenant, Investigation opened, boolean autoRun, Duration cooldown) {
        if (!autoRun) return "lancement automatique éteint";
        if (!canRun()) return "aucune boucle d'investigation configurée";
        var since = opened.createdAt().minus(cooldown);
        return engine.list(tenant).stream()
                .filter(other -> !other.id().equals(opened.id()) && other.dedupKey().equals(opened.dedupKey())
                        && other.createdAt().isAfter(since))
                .findFirst()
                .map(other -> "la même alerte a ouvert " + other.id() + " (" + other.state()
                        + ") il y a moins de " + cooldown + " : lancement laissé à un opérateur")
                .orElse(null);
    }

    private void start(String tenant, String id) {
        InvestigationRunner loop = runner.getIfAvailable();
        executor.execute(() -> {
            try {
                loop.run(tenant, id);
            }
            catch (RuntimeException ex) {
                log.warn("Investigation {} interrompue : {}", id, ex.getMessage());
            }
        });
    }
}
