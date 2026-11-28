// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * Entrée complète d'un agent dans le registre A2A (interne, incluant le jeton éventuel).
 *
 * <p>Ne jamais sérialiser directement dans une réponse HTTP : utiliser {@link #toView(String)}.
 */
public record A2aAgentRecord(
        String id,
        String name,
        String description,
        String endpoint,
        Origin origin,
        TrustLevel trustLevel,
        boolean approved,
        boolean enabled,
        Set<String> allowedSkills,
        String bearerToken,
        String protocolVersion,
        A2aAgentCard agentCard,
        Instant cardFetchedAt,
        String cardFingerprint,
        Instant updatedAt) {

    public enum Origin { LOCAL, CONFIGURED, DISCOVERED }

    public enum TrustLevel { INTERNAL, APPROVED_EXTERNAL, LIMITED_EXTERNAL, UNTRUSTED }

    public A2aAgentRecord {
        if (id == null || !id.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")) {
            throw new IllegalArgumentException("Identifiant d'agent A2A invalide : " + id);
        }
        name = (name == null || name.isBlank()) ? id : name.trim();
        description = description == null ? "" : description.trim();
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException("Endpoint d'agent A2A requis");
        }
        origin = origin == null ? Origin.CONFIGURED : origin;
        trustLevel = trustLevel == null ? TrustLevel.UNTRUSTED : trustLevel;
        // La découverte automatique ne vaut jamais approbation ni confiance implicite.
        if (origin == Origin.DISCOVERED && trustLevel == TrustLevel.UNTRUSTED && approved) {
            throw new IllegalArgumentException("Un agent découvert non approuvé ne peut pas être marqué approuvé");
        }
        allowedSkills = allowedSkills == null ? Set.of() : Set.copyOf(allowedSkills);
        bearerToken = bearerToken == null ? "" : bearerToken;
        protocolVersion = protocolVersion == null ? "" : protocolVersion;
        updatedAt = updatedAt == null ? Instant.now() : updatedAt;
    }

    public A2aAgentView toView(String circuitBreakerState) {
        List<A2aAgentCard.Skill> skills = agentCard == null ? List.of() : agentCard.skills();
        return new A2aAgentView(id, name, description, endpoint, origin, trustLevel, approved, enabled,
                allowedSkills, !bearerToken.isBlank(), protocolVersion, skills, cardFetchedAt,
                cardFingerprint, circuitBreakerState, updatedAt);
    }

    public record A2aAgentView(
            String id,
            String name,
            String description,
            String endpoint,
            Origin origin,
            TrustLevel trustLevel,
            boolean approved,
            boolean enabled,
            Set<String> allowedSkills,
            boolean hasBearerToken,
            String protocolVersion,
            List<A2aAgentCard.Skill> skills,
            Instant cardFetchedAt,
            String cardFingerprint,
            String circuitBreakerState,
            Instant updatedAt) {
    }
}
