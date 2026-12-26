// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Domaine Manifest Management d'ARGOS : réception, validation, versionnement. Un manifeste reçu
 * reste {@link ManifestStatus#PENDING} : rien n'en découle tant que la réconciliation (A2.2) et la
 * validation humaine (A2.3) n'existent pas, et c'est voulu — ce que déclare un dépôt n'atteint
 * jamais la supervision sans un humain.
 *
 * <p>Trois chemins y mènent (API, événement, rattrapage) et se recouvrent volontairement : un même
 * manifeste reçu deux fois n'est gardé qu'une, un second contrat pour le même commit est refusé.
 */
public class ManifestService {

    private static final Logger log = LoggerFactory.getLogger(ManifestService.class);

    /** Les mêmes contraintes que le chemin du dépôt des manifestes ({@code stack/manifests} d'Argos). */
    static final Pattern COMPONENT_ID = Pattern.compile("[a-z0-9][a-z0-9._-]*");
    static final Pattern COMMIT = Pattern.compile("[A-Za-z0-9:._-]+");
    private static final Pattern CONTENT_HASH = Pattern.compile("sha256:[0-9a-f]{64}");
    private static final Pattern SCHEMA_VERSION = Pattern.compile("(\\d+)\\.(\\d+)\\.(\\d+)");
    static final int SUPPORTED_MAJOR = 1;

    private final ManifestStore store;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    private final ApplicationEventPublisher events;

    public ManifestService(ManifestStore store, ObjectMapper objectMapper, Clock clock) {
        this(store, objectMapper, clock, event -> { });
    }

    public ManifestService(ManifestStore store, ObjectMapper objectMapper, Clock clock,
                           ApplicationEventPublisher events) {
        this.store = store;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.events = events;
    }

    /** Ce qu'a donné une réception : neuf, ou déjà connu à l'identique. */
    public record Receipt(boolean imported, ReceivedManifest manifest) {
    }

    /**
     * @param publishedAt l'heure dite par l'événement ou le dépôt ; {@code null} = maintenant
     * @throws ManifestRejectedException document invalide ou empreinte fausse
     * @throws ManifestConflictException un autre contrat est déjà connu pour ce commit
     */
    public synchronized Receipt receive(String document, ManifestOrigin origin, String location, String signature,
                                        Instant publishedAt) {
        JsonNode manifest = parse(document);
        List<String> reasons = new ArrayList<>();
        String schemaVersion = text(manifest, "schema_version");
        var version = schemaVersion == null ? null : SCHEMA_VERSION.matcher(schemaVersion);
        if (version == null || !version.matches()) {
            reasons.add("schema_version absente ou hors du format MAJEUR.MINEUR.CORRECTIF");
        } else if (Integer.parseInt(version.group(1)) != SUPPORTED_MAJOR) {
            reasons.add("schema_version " + schemaVersion + " : seule la version majeure " + SUPPORTED_MAJOR
                    + " est lue par cette instance d'Argos Supervisor");
        }
        String componentId = text(manifest.path("component"), "component_id");
        if (componentId == null || !COMPONENT_ID.matcher(componentId).matches()) {
            reasons.add("component.component_id absent ou invalide (minuscules, chiffres, . _ -)");
        }
        String system = text(manifest.path("component"), "system");
        if (system == null || system.isBlank()) {
            reasons.add("component.system absent");
        }
        String commit = text(manifest.path("source"), "commit");
        if (commit == null || !COMMIT.matcher(commit).matches()) {
            reasons.add("source.commit absent ou invalide");
        }
        String declaredHash = text(manifest, "content_hash");
        if (declaredHash == null || !CONTENT_HASH.matcher(declaredHash).matches()) {
            reasons.add("content_hash absente ou hors du format sha256:<64 hexadécimaux>");
        }
        if (reasons.isEmpty() && location != null
                && !location.equals("/manifests/" + componentId + "/" + commit + ".json")) {
            reasons.add("le chemin " + location + " n'est pas celui de ce manifeste (/manifests/" + componentId + "/"
                    + commit + ".json)");
        }
        if (reasons.isEmpty()) {
            String computed = ManifestHash.contentHash(manifest);
            if (!computed.equals(declaredHash)) {
                reasons.add("content_hash " + declaredHash + " ne décrit pas ce document (recalculée : " + computed
                        + ") : modifié après l'export, ou produit par une autre règle de projection");
            }
        }
        if (!reasons.isEmpty()) {
            throw new ManifestRejectedException(reasons);
        }

        Optional<ReceivedManifest> known = store.find(componentId, commit);
        if (known.isPresent()) {
            return sameOrConflict(known.get(), declaredHash);
        }
        Instant now = clock.instant();
        ReceivedManifest received = new ReceivedManifest(componentId, system, commit, declaredHash, schemaVersion,
                ManifestStatus.PENDING, origin, location, signature, publishedAt == null ? now : publishedAt, now,
                document);
        if (!store.insert(received)) {
            // Une autre réplique l'a inséré entre la lecture et l'écriture.
            return sameOrConflict(store.find(componentId, commit).orElseThrow(), declaredHash);
        }
        settleStatuses(componentId);
        log.info("Manifeste ARGOS reçu ({}) : {}@{} {}", origin, componentId, commit, declaredHash);
        ReceivedManifest settled = store.find(componentId, commit).orElse(received);
        events.publishEvent(new ManifestReceivedEvent(settled));
        return new Receipt(true, settled);
    }

    public boolean knows(String componentId, String commit) {
        return store.find(componentId, commit).isPresent();
    }

    public List<ReceivedManifest> current() {
        return store.current();
    }

    public List<ReceivedManifest> history(String componentId) {
        return store.history(componentId);
    }

    /**
     * Le plus récemment publié est le seul {@code PENDING} de son composant, les autres
     * {@code SUPERSEDED}. Recalculé sur tout l'historique plutôt qu'en comparant au seul nouveau : le
     * rattrapage peut livrer un manifeste ancien après un plus récent.
     */
    private void settleStatuses(String componentId) {
        List<ReceivedManifest> history = store.history(componentId);
        for (int i = 0; i < history.size(); i++) {
            ReceivedManifest manifest = history.get(i);
            ManifestStatus expected = i == 0 ? ManifestStatus.PENDING : ManifestStatus.SUPERSEDED;
            if (manifest.status() != expected) {
                store.updateStatus(componentId, manifest.commit(), expected);
            }
        }
    }

    private static Receipt sameOrConflict(ReceivedManifest known, String receivedHash) {
        if (known.contentHash().equals(receivedHash)) {
            return new Receipt(false, known);
        }
        throw new ManifestConflictException(known.componentId(), known.commit(), known.contentHash(), receivedHash);
    }

    private JsonNode parse(String document) {
        try {
            JsonNode node = document == null ? null : objectMapper.readTree(document);
            if (node == null || !node.isObject()) {
                throw new ManifestRejectedException(List.of("le document n'est pas un objet JSON"));
            }
            return node;
        } catch (JsonProcessingException e) {
            throw new ManifestRejectedException(List.of("JSON illisible : " + e.getOriginalMessage()));
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.textValue() : null;
    }
}
