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
        A2aAgentRecord existing = repository.findById(id).orElse(null);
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
                (bearerToken == null || bearerToken.isBlank()) && existing != null ? existing.bearerToken() : bearerToken,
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
        A2aAgentRecord updated = new A2aAgentRecord(
                current.id(),
                current.name().equals(current.id()) && card.name() != null ? card.name() : current.name(),
                current.description().isBlank() && card.description() != null ? card.description() : current.description(),
                current.endpoint(),
                current.origin(),
                current.trustLevel(),
                current.approved(),
                current.enabled(),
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

    private static String slugForDiscovered(String name, URI uri) {
        String source = (name != null && !name.isBlank()) ? name : uri.getHost();
        String slug = source.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9._-]+", "-")
                .replaceAll("^-+|-+$", "");
        if (slug.isEmpty()) slug = "agent";
        String id = "discovered-" + slug;
        return id.length() > 64 ? id.substring(0, 64) : id;
    }

    public enum DiscoveryStatus { REGISTERED, REJECTED }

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
