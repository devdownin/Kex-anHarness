// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

/**
 * Registre et point d'accès gouverné aux agents A2A distants.
 *
 * <p>La découverte ou l'enregistrement ne vaut jamais approbation : un agent ne peut recevoir de
 * délégation qu'après approbation explicite ({@link #approve(String, A2aAgentRecord.TrustLevel, Set)}).
 */
public final class A2aAgentRegistry {

    private final A2aAgentRepository repository;
    private final A2aClient client;
    private final A2aEndpointValidator validator;
    private final CircuitBreakerRegistry circuitBreakers;
    private final ObjectMapper json;
    private final Clock clock;

    public A2aAgentRegistry(A2aAgentRepository repository,
                            A2aClient client,
                            A2aEndpointValidator validator,
                            CircuitBreakerRegistry circuitBreakers,
                            ObjectMapper json,
                            Clock clock) {
        this.repository = repository;
        this.client = client;
        this.validator = validator;
        this.circuitBreakers = circuitBreakers;
        this.json = json;
        this.clock = clock;
    }

    public List<A2aAgentRecord.A2aAgentView> list() {
        return repository.findAll().stream()
                .map(record -> record.toView(breakerState(record.id())))
                .toList();
    }

    public A2aAgentRecord.A2aAgentView get(String id) {
        A2aAgentRecord record = requireRecord(id);
        return record.toView(breakerState(record.id()));
    }

    /**
     * Enregistre un agent A2A. Tout nouvel agent démarre non approuvé et désactivé afin que la
     * découverte ou l'enregistrement n'autorise jamais une délégation implicite.
     */
    public A2aAgentRecord.A2aAgentView register(String id, String name, String description, String endpoint,
                                                A2aAgentRecord.Origin origin, String bearerToken) {
        URI safe = validator.validate(endpoint);
        Instant now = clock.instant();
        A2aAgentRecord found = repository.findById(id).orElse(null);
        // Une approbation porte sur une destination : changer l'endpoint la retire, et la carte lue
        // à l'ancienne adresse (dont l'URL JSON-RPC servirait encore aux appels) part avec elle.
        A2aAgentRecord existing = found != null && found.endpoint().equals(safe.toString()) ? found : null;
        A2aAgentRecord record = new A2aAgentRecord(
                id,
                name,
                description,
                safe.toString(),
                origin == null ? A2aAgentRecord.Origin.CONFIGURED : origin,
                existing != null ? existing.trustLevel() : A2aAgentRecord.TrustLevel.UNTRUSTED,
                existing != null && existing.approved(),
                existing != null && existing.enabled(),
                existing != null ? existing.allowedSkills() : Set.of(),
                (bearerToken == null || bearerToken.isBlank()) && found != null ? found.bearerToken() : bearerToken,
                existing != null ? existing.protocolVersion() : "",
                existing != null ? existing.agentCard() : null,
                existing != null ? existing.cardFetchedAt() : null,
                existing != null ? existing.cardFingerprint() : null,
                now);
        repository.save(record);
        return record.toView(breakerState(record.id()));
    }

    /** Récupère et valide l'Agent Card à la demande (jamais au démarrage). */
    public A2aAgentRecord.A2aAgentView refreshCard(String id) {
        A2aAgentRecord current = requireRecord(id);
        A2aAgentCard card = client.fetchAgentCard(URI.create(current.endpoint()), current.bearerToken());
        Instant now = clock.instant();
        // Les appels partent vers l'URL JSON-RPC de la carte, jeton compris : une carte dont cette
        // URL a changé depuis l'approbation, ou une première carte arrivée après elle, désigne une
        // destination que personne n'a approuvée. L'agent repasse en attente d'approbation.
        boolean destinationChanged = current.agentCard() == null
                || !rpcUrl(current.agentCard()).equals(rpcUrl(card));
        boolean keepApproval = current.approved() && !destinationChanged;
        A2aAgentRecord updated = new A2aAgentRecord(
                current.id(),
                current.name().equals(current.id()) && card.name() != null ? card.name() : current.name(),
                current.description().isBlank() && card.description() != null ? card.description() : current.description(),
                current.endpoint(),
                current.origin(),
                keepApproval || !current.approved() ? current.trustLevel() : A2aAgentRecord.TrustLevel.UNTRUSTED,
                keepApproval,
                keepApproval && current.enabled(),
                current.allowedSkills(),
                current.bearerToken(),
                card.protocolVersion(),
                card,
                now,
                fingerprint(card),
                now);
        repository.save(updated);
        return updated.toView(breakerState(updated.id()));
    }

    /** Approuve explicitement un agent et fixe son niveau de confiance ainsi que ses compétences autorisées. */
    public A2aAgentRecord.A2aAgentView approve(String id, A2aAgentRecord.TrustLevel trustLevel, Set<String> allowedSkills) {
        A2aAgentRecord current = requireRecord(id);
        A2aAgentRecord.TrustLevel effectiveTrust = trustLevel == null || trustLevel == A2aAgentRecord.TrustLevel.UNTRUSTED
                ? A2aAgentRecord.TrustLevel.LIMITED_EXTERNAL
                : trustLevel;
        Instant now = clock.instant();
        A2aAgentRecord updated = new A2aAgentRecord(
                current.id(), current.name(), current.description(), current.endpoint(),
                current.origin(), effectiveTrust, true, true,
                allowedSkills == null ? Set.of() : allowedSkills,
                current.bearerToken(), current.protocolVersion(), current.agentCard(),
                current.cardFetchedAt(), current.cardFingerprint(), now);
        repository.save(updated);
        return updated.toView(breakerState(updated.id()));
    }

    /** Révoque immédiatement l'approbation et désactive l'agent. */
    public A2aAgentRecord.A2aAgentView revoke(String id) {
        A2aAgentRecord current = requireRecord(id);
        Instant now = clock.instant();
        A2aAgentRecord updated = new A2aAgentRecord(
                current.id(), current.name(), current.description(), current.endpoint(),
                current.origin(), A2aAgentRecord.TrustLevel.UNTRUSTED, false, false,
                Set.of(), current.bearerToken(), current.protocolVersion(), current.agentCard(),
                current.cardFetchedAt(), current.cardFingerprint(), now);
        repository.save(updated);
        return updated.toView(breakerState(updated.id()));
    }

    public void delete(String id) {
        if (!repository.deleteById(id)) {
            throw new UnknownA2aAgentException(id);
        }
    }

    public A2aTask sendMessage(String id, String message, String contextId, A2aDelegationContext delegation) {
        return client.sendMessage(requireRecord(id), message, contextId, delegation);
    }

    public A2aTask sendMessage(String id, String message, String contextId, A2aDelegationContext delegation,
                               java.time.Duration timeout) {
        return client.sendMessage(requireRecord(id), message, contextId, delegation, timeout);
    }

    public A2aTask getTask(String id, String taskId) {
        return client.getTask(requireRecord(id), taskId);
    }

    public A2aTask cancelTask(String id, String taskId) {
        return client.cancelTask(requireRecord(id), taskId);
    }

    /**
     * Découverte gouvernée (Phase P2) : sonde une liste bornée d'endpoints candidats, valide chaque
     * URL contre le SSRF et enregistre les pairs valides strictement en {@link A2aAgentRecord.Origin#DISCOVERED}
     * / {@link A2aAgentRecord.TrustLevel#UNTRUSTED} (jamais auto-approuvés).
     */
    public List<DiscoveryCandidate> discover(List<String> endpoints) {
        if (endpoints == null || endpoints.isEmpty()) {
            throw new IllegalArgumentException("Au moins un endpoint candidat est requis");
        }
        if (endpoints.size() > 10) {
            throw new IllegalArgumentException("La découverte gouvernée est bornée à 10 endpoints par appel");
        }
        List<DiscoveryCandidate> results = new java.util.ArrayList<>(endpoints.size());
        for (String raw : endpoints) {
            String trimmed = raw == null ? "" : raw.trim();
            if (trimmed.isEmpty()) {
                results.add(new DiscoveryCandidate("", null, DiscoveryStatus.REJECTED, "Endpoint vide", ""));
                continue;
            }
            try {
                URI uri = validator.validate(trimmed);
                A2aAgentCard card = client.fetchAgentCard(uri, null);
                String candidateId = slugForDiscovered(card.name(), uri);
                // Le nom vient de la carte, que le pair écrit : sans l'empreinte de l'endpoint dans
                // l'identifiant, et sans ce refus d'écraser, une carte nommée comme un agent déjà
                // enregistré remplaçait son endpoint sous un identifiant que l'ADMIN reconnaît.
                if (repository.findById(candidateId).isPresent()) {
                    results.add(new DiscoveryCandidate(trimmed, candidateId, DiscoveryStatus.ALREADY_KNOWN,
                            "Déjà au registre : utiliser « Actualiser la carte »", card.protocolVersion()));
                    continue;
                }
                Instant now = clock.instant();
                A2aAgentRecord discovered = new A2aAgentRecord(
                        candidateId,
                        card.name(),
                        card.description(),
                        uri.toString(),
                        A2aAgentRecord.Origin.DISCOVERED,
                        A2aAgentRecord.TrustLevel.UNTRUSTED,
                        false,
                        false,
                        Set.of(),
                        "",
                        card.protocolVersion(),
                        card,
                        now,
                        fingerprint(card),
                        now);
                repository.save(discovered);
                results.add(new DiscoveryCandidate(trimmed, candidateId, DiscoveryStatus.REGISTERED,
                        "Enregistré en attente d'approbation ADMIN (UNTRUSTED)", card.protocolVersion()));
            }
            catch (RuntimeException ex) {
                results.add(new DiscoveryCandidate(trimmed, null, DiscoveryStatus.REJECTED,
                        ex.getMessage() == null ? "Candidat A2A refusé" : ex.getMessage(), ""));
            }
        }
        return List.copyOf(results);
    }

    static String slugForDiscovered(String name, URI uri) {
        String source = (name != null && !name.isBlank()) ? name : uri.getHost();
        String slug = source.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9._-]+", "-")
                .replaceAll("^-+|-+$", "");
        if (slug.isEmpty()) slug = "agent";
        // 11 ("discovered-") + 44 + 1 + 8 = 64, la longueur maximale d'un identifiant.
        if (slug.length() > 44) slug = slug.substring(0, 44).replaceAll("-+$", "");
        String endpointHash;
        try {
            endpointHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(uri.toString().getBytes(StandardCharsets.UTF_8))).substring(0, 8);
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponible", ex);
        }
        return "discovered-" + slug + "-" + endpointHash;
    }

    private static String rpcUrl(A2aAgentCard card) {
        try {
            return card.jsonRpcEndpoint().toString();
        }
        catch (RuntimeException ex) {
            return "";
        }
    }

    public enum DiscoveryStatus { REGISTERED, ALREADY_KNOWN, REJECTED }

    public record DiscoveryCandidate(
            String endpoint,
            String agentId,
            DiscoveryStatus status,
            String reason,
            String protocolVersion) {
    }

    private A2aAgentRecord requireRecord(String id) {
        return repository.findById(id).orElseThrow(() -> new UnknownA2aAgentException(id));
    }

    private String breakerState(String id) {
        return circuitBreakers.find("a2a-agent-" + id)
                .map(cb -> cb.getState().name())
                .orElse("CLOSED");
    }

    private String fingerprint(A2aAgentCard card) {
        try {
            byte[] bytes = json.writeValueAsBytes(card);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        }
        catch (JsonProcessingException | NoSuchAlgorithmException ex) {
            return HexFormat.of().formatHex(card.name().getBytes(StandardCharsets.UTF_8));
        }
    }
}
