// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.requirement;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;

import com.kex.agent.investigation.AlertIntake;
import com.kex.agent.requirement.RequirementReading.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Ouvre une investigation et prévient quand une exigence n'est plus tenue, puis quand elle l'est de
 * nouveau. Seule une mesure fait changer d'avis : un Prometheus illisible ou une absence de mesure
 * n'alerte pas et ne lève pas une alerte en cours.
 *
 * <p>L'état est en mémoire. C'est le moteur d'investigation qui dédoublonne : après un redémarrage, ou sur
 * une seconde réplique, l'investigation existe déjà et personne n'est prévenu une seconde fois.
 */
class RequirementAlerts {

    private static final Logger log = LoggerFactory.getLogger(RequirementAlerts.class);
    static final String SOURCE = "argos";

    private final AlertIntake intake;
    /** Objet et corps ; vide en cas de succès, le motif d'échec sinon. */
    private final BiFunction<String, String, Optional<String>> notifier;
    private final RequirementAlertProperties properties;
    private final String environment;
    private final Map<String, Tracked> tracked = new HashMap<>();

    RequirementAlerts(AlertIntake intake, BiFunction<String, String, Optional<String>> notifier,
                      RequirementAlertProperties properties, String environment) {
        this.intake = intake;
        this.notifier = notifier;
        this.properties = properties;
        this.environment = environment;
        if (properties.autoRun() && !intake.canRun()) {
            log.warn("kex.agent.argos.prometheus.alert.auto-run est actif mais aucune boucle d'investigation n'est configurée");
        }
    }

    private static final class Tracked {
        private Status last;
        private int streak;
        private String investigation;
        /** Cette instance a ouvert l'alerte : c'est à elle de prévenir, au début comme à la fin. */
        private boolean opener;
        private boolean notified;
        private boolean failureLogged;
    }

    /** @return les mêmes verdicts, avec l'investigation de ceux qui en ont une */
    synchronized List<RequirementReading> follow(List<RequirementReading> readings) {
        return readings.stream().map(reading -> {
            Tracked state = tracked.computeIfAbsent(reading.componentId() + "/" + reading.nfrId(), key -> new Tracked());
            try {
                follow(reading, state);
            } catch (RuntimeException e) {
                // Le moteur injoignable n'arrête pas le contrôle ; l'alerte sera retentée au suivant.
                log.warn("ARGOS : alerte de {} sur {} non traitée : {}", reading.nfrId(), reading.componentId(), e.getMessage());
            }
            return state.investigation == null ? reading : reading.withInvestigation(state.investigation);
        }).toList();
    }

    private void follow(RequirementReading reading, Tracked state) {
        state.streak = reading.status() == state.last ? state.streak + 1 : 1;
        state.last = reading.status();
        boolean settled = state.streak >= properties.after();
        if (reading.status() == Status.BREACHED && settled && state.investigation == null) {
            open(reading, state);
        }
        if (reading.status() == Status.CONFORM && settled && state.investigation != null) {
            close(reading, state);
        } else if (reading.status() == Status.BREACHED && state.opener && !state.notified) {
            state.notified = send(state, "Exigence non tenue : " + title(reading), body(reading, state));
        }
    }

    private void open(RequirementReading reading, Tracked state) {
        AlertIntake.Received received = intake.receive(properties.tenant(), SOURCE, alertName(reading), scope(reading),
                alert(reading), properties.autoRun(), properties.autoRunCooldown());
        state.investigation = received.id();
        state.opener = !received.ingestion().duplicate();
        log.info("ARGOS : exigence {} de {} suivie par {}{}", reading.nfrId(), reading.componentId(), received.id(),
                received.notStarted() == null ? ", boucle lancée" : " (" + received.notStarted() + ")");
    }

    private void close(RequirementReading reading, Tracked state) {
        intake.resolved(properties.tenant(), SOURCE, alertName(reading), scope(reading), "Exigence de nouveau tenue avant le triage");
        // Une fin sans début connu ne dirait rien au destinataire.
        if (state.notified) {
            send(state, "Exigence de nouveau tenue : " + title(reading), measure(reading) + "\nInvestigation : " + state.investigation);
        }
        state.investigation = null;
        state.opener = false;
        state.notified = false;
        state.failureLogged = false;
    }

    private boolean send(Tracked state, String subject, String body) {
        Optional<String> failure = notifier.apply(subject, body);
        if (failure.isPresent() && !state.failureLogged) {
            state.failureLogged = true;
            log.warn("ARGOS : notification « {} » non envoyée : {}", subject, failure.get());
        }
        return failure.isEmpty();
    }

    /** Le component_id est un {@code service} : deux exigences rompues d'un même composant se corrèlent. */
    private Map<String, String> scope(RequirementReading reading) {
        return Map.of("service", reading.componentId(), "nfr", reading.nfrId(), "env", environment);
    }

    private static String alertName(RequirementReading reading) {
        return "Exigence " + reading.nfrId() + " non tenue";
    }

    private Map<String, Object> alert(RequirementReading reading) {
        Map<String, Object> alert = new LinkedHashMap<>();
        alert.put("status", "firing");
        alert.put("annotations", Map.of("summary", title(reading), "description", measure(reading)));
        alert.put("starts_at", reading.since().toString());
        alert.put("contract_commit", reading.commit());
        alert.put("metric", reading.metric());
        if (reading.criticality() != null) alert.put("criticality", reading.criticality());
        alert.put("prometheus_query", reading.query());
        return alert;
    }

    private String title(RequirementReading reading) {
        return reading.componentId() + " / " + reading.nfrId() + " (" + environment + ")";
    }

    private static String measure(RequirementReading reading) {
        return reading.metric() + " " + reading.aggregation() + " sur " + reading.window() + " : " + reading.value() + " "
                + reading.unit() + ", attendu " + reading.comparator() + " " + reading.threshold() + " " + reading.unit();
    }

    private String body(RequirementReading reading, Tracked state) {
        return measure(reading) + "\nCriticité : " + (reading.criticality() == null ? "non dite" : reading.criticality())
                + "\nDepuis : " + reading.since() + "\nInvestigation : " + state.investigation;
    }
}
