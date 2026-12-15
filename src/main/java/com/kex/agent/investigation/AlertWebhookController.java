// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.security.Principal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.kex.agent.config.ActorIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dépôt d'alertes au format webhook d'Alertmanager (version 4), au-dessus du moteur qui déduplique
 * et corrèle déjà (lot 3a). Chaque alerte du lot est traitée seule : une alerte illisible est
 * écartée avec sa raison, elle ne fait pas refuser ses voisines.
 *
 * <p>L'authentification est celle du reste de l'API, et pas une signature HMAC propre : Alertmanager
 * ne sait pas signer un corps, il sait présenter un bearer — une clé nommée de rôle {@code ALERTS}, ou
 * un jeton OIDC obtenu par {@code client_credentials}. Le rôle {@code ALERTS} n'ouvre que cette route.
 *
 * <p>La réponse est 200 dès que le lot est lisible, même si une alerte a été écartée : Alertmanager
 * rejoue tout lot refusé, et rejouer indéfiniment une alerte sans nom ne la rendrait pas lisible.
 */
@RestController
@RequestMapping("/api/agent/investigations/alerts")
@ConditionalOnProperty(prefix = "kex.agent.investigation", name = {"enabled", "ingestion.enabled"}, havingValue = "true")
class AlertWebhookController {

    private static final Logger log = LoggerFactory.getLogger(AlertWebhookController.class);
    private static final String ALERT_NAME = "alertname";

    private final InvestigationEngine engine;
    private final ObjectProvider<InvestigationRunner> runner;
    private final AlertIngestionProperties properties;
    private final Executor executor;

    @Autowired
    AlertWebhookController(InvestigationEngine engine, ObjectProvider<InvestigationRunner> runner,
                           AlertIngestionProperties properties) {
        this(engine, runner, properties, Executors.newVirtualThreadPerTaskExecutor());
    }

    AlertWebhookController(InvestigationEngine engine, ObjectProvider<InvestigationRunner> runner,
                           AlertIngestionProperties properties, Executor executor) {
        this.engine = engine;
        this.runner = runner;
        this.properties = properties;
        this.executor = executor;
        if (properties.autoRun() && runner.getIfAvailable() == null) {
            log.warn("kex.agent.investigation.ingestion.auto-run est actif mais aucune boucle d'investigation "
                    + "n'est configurée : les investigations reçues attendront un opérateur");
        }
    }

    /** Le corps qu'Alertmanager envoie ; les champs non lus ({@code groupKey}, …) sont ignorés. */
    record Payload(String version, String status, String receiver, String externalURL, Integer truncatedAlerts,
                   List<Alert> alerts) {}

    record Alert(String status, Map<String, String> labels, Map<String, String> annotations, String startsAt,
                 String endsAt, String generatorURL, String fingerprint) {}

    enum Outcome {
        /** Investigation nouvelle. */
        OPENED,
        /** Même clé qu'une investigation ouverte : Alertmanager renvoie une alerte active à chaque {@code repeat_interval}. */
        DUPLICATE,
        /** Rattachée comme signal à une investigation voisine. */
        CORRELATED,
        /** Alerte résolue avant le triage : l'investigation reçue est annulée. */
        CANCELLED,
        /** Alerte résolue alors que l'investigation avance : elle est laissée à l'opérateur. */
        KEPT,
        /** Rien à faire : alerte résolue sans investigation ouverte. */
        IGNORED,
        /** Alerte illisible, écartée avec sa raison. */
        REJECTED
    }

    record Result(String fingerprint, @JsonProperty("alert_name") String alertName, Outcome outcome,
                  String investigation, @JsonProperty("run_started") boolean runStarted, String reason) {}

    record Receipt(int received, @JsonProperty("truncated_by_sender") int truncatedBySender, List<Result> results) {}

    @PostMapping
    ResponseEntity<Receipt> receive(Principal principal, @RequestBody Payload payload) {
        if (payload == null || payload.alerts() == null) {
            throw new IllegalArgumentException("Corps illisible : le champ alerts est attendu (webhook Alertmanager)");
        }
        if (payload.version() != null && !"4".equals(payload.version())) {
            throw new IllegalArgumentException("Version de webhook non prise en charge : " + payload.version()
                    + " (seule la version 4 d'Alertmanager est lue)");
        }
        if (payload.alerts().size() > properties.maxAlerts()) {
            return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).body(new Receipt(payload.alerts().size(), 0,
                    List.of(new Result(null, null, Outcome.REJECTED, null, false,
                            payload.alerts().size() + " alertes pour un plafond de " + properties.maxAlerts()
                                    + " (kex.agent.investigation.ingestion.max-alerts) : réduire max_alerts "
                                    + "du récepteur Alertmanager ou relever ce plafond"))));
        }
        int truncated = payload.truncatedAlerts() == null ? 0 : payload.truncatedAlerts();
        if (truncated > 0) {
            // Ces alertes ne sont jamais arrivées : les taire laisserait croire que le lot était complet.
            log.warn("Alertmanager a tronqué {} alerte(s) de ce lot (max_alerts du récepteur)", truncated);
        }
        String tenant = ActorIdentity.tenantOf(principal);
        List<Result> results = new ArrayList<>();
        for (Alert alert : payload.alerts()) {
            results.add(receive(tenant, payload, alert));
        }
        return ResponseEntity.ok(new Receipt(payload.alerts().size(), truncated, results));
    }

    private Result receive(String tenant, Payload payload, Alert alert) {
        if (alert == null) return new Result(null, null, Outcome.REJECTED, null, false, "Alerte vide");
        Map<String, String> labels = alert.labels() == null ? Map.of() : alert.labels();
        String alertName = labels.get(ALERT_NAME);
        if (alertName == null || alertName.isBlank()) {
            return new Result(alert.fingerprint(), null, Outcome.REJECTED, null, false, "Label alertname absent");
        }
        Map<String, String> scope = scope(labels);
        if ("resolved".equals(alert.status())) {
            return resolved(tenant, alert, alertName, scope);
        }
        if (!"firing".equals(alert.status())) {
            return new Result(alert.fingerprint(), alertName, Outcome.REJECTED, null, false,
                    "Statut inconnu : " + alert.status());
        }
        var ingestion = engine.ingest(tenant, properties.source(), alertName, scope, received(payload, alert));
        String id = ingestion.investigation().id();
        if (ingestion.duplicate()) return new Result(alert.fingerprint(), alertName, Outcome.DUPLICATE, id, false, null);
        if (ingestion.correlated() != null) {
            return new Result(alert.fingerprint(), alertName, Outcome.CORRELATED, id, false, ingestion.correlated());
        }
        String notStarted = notStarted(tenant, ingestion.investigation());
        if (notStarted == null) start(tenant, id);
        return new Result(alert.fingerprint(), alertName, Outcome.OPENED, id, notStarted == null,
                properties.autoRun() ? notStarted : null);
    }

    private Result resolved(String tenant, Alert alert, String alertName, Map<String, String> scope) {
        var open = engine.resolved(tenant, properties.source(), alertName, scope,
                "Alerte résolue par " + properties.source() + " avant le triage");
        if (open.isEmpty()) return new Result(alert.fingerprint(), alertName, Outcome.IGNORED, null, false, null);
        Investigation investigation = open.get();
        return investigation.state() == InvestigationState.CANCELLED
                ? new Result(alert.fingerprint(), alertName, Outcome.CANCELLED, investigation.id(), false, null)
                : new Result(alert.fingerprint(), alertName, Outcome.KEPT, investigation.id(), false,
                        "Investigation à l'état " + investigation.state() + " : la close un opérateur");
    }

    /** Les labels moins le nom d'alerte et ceux qu'on ignore : c'est ce périmètre qui déduplique. */
    private Map<String, String> scope(Map<String, String> labels) {
        Map<String, String> scope = new TreeMap<>(labels);
        scope.remove(ALERT_NAME);
        properties.ignoredLabels().forEach(scope::remove);
        scope.values().removeIf(value -> value == null);
        return scope;
    }

    /** Ce que le checkpoint garde de l'alerte : de quoi remonter à la source sans relire Alertmanager. */
    private static Map<String, Object> received(Payload payload, Alert alert) {
        Map<String, Object> received = new LinkedHashMap<>();
        putIfPresent(received, "status", alert.status());
        putIfPresent(received, "labels", alert.labels());
        putIfPresent(received, "annotations", alert.annotations());
        putIfPresent(received, "starts_at", alert.startsAt());
        putIfPresent(received, "generator_url", alert.generatorURL());
        putIfPresent(received, "fingerprint", alert.fingerprint());
        putIfPresent(received, "receiver", payload.receiver());
        putIfPresent(received, "external_url", payload.externalURL());
        return received;
    }

    private static void putIfPresent(Map<String, Object> map, String key, Object value) {
        if (value != null) map.put(key, value);
    }

    /** @return {@code null} si la boucle peut partir, sinon pourquoi elle ne part pas */
    private String notStarted(String tenant, Investigation opened) {
        if (!properties.autoRun()) return "lancement automatique éteint";
        if (runner.getIfAvailable() == null) return "aucune boucle d'investigation configurée";
        var since = opened.createdAt().minus(properties.autoRunCooldown());
        return engine.list(tenant).stream()
                .filter(other -> !other.id().equals(opened.id()) && other.dedupKey().equals(opened.dedupKey())
                        && other.createdAt().isAfter(since))
                .findFirst()
                .map(other -> "la même alerte a ouvert " + other.id() + " (" + other.state()
                        + ") il y a moins de " + properties.autoRunCooldown() + " : lancement laissé à un opérateur")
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

    @org.springframework.web.bind.annotation.ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalid(IllegalArgumentException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, String.valueOf(ex.getMessage()));
    }
}
