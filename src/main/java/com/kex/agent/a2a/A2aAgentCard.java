// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.net.URI;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Représentation d'une Agent Card A2A v1.0.1 ({@code /.well-known/agent-card.json}).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record A2aAgentCard(
        String name,
        String description,
        String version,
        List<InterfaceEndpoint> supportedInterfaces,
        Capabilities capabilities,
        List<Skill> skills,
        boolean supportsAuthenticatedExtendedCard) {

    public A2aAgentCard {
        supportedInterfaces = supportedInterfaces == null ? List.of() : List.copyOf(supportedInterfaces);
        capabilities = capabilities == null ? new Capabilities(false, false) : capabilities;
        skills = skills == null ? List.of() : List.copyOf(skills);
    }

    /** Valide la conformité minimale de la carte avant enregistrement ou appel. */
    public A2aAgentCard validated() {
        if (name == null || name.isBlank()) {
            throw new A2aProtocolException("Agent Card invalide : le champ 'name' est requis");
        }
        if (version == null || version.isBlank()) {
            throw new A2aProtocolException("Agent Card invalide : le champ 'version' est requis");
        }
        if (supportedInterfaces.isEmpty()) {
            throw new A2aProtocolException("Agent Card invalide : aucune interface supportée déclarée");
        }
        for (Skill skill : skills) {
            if (skill == null || skill.id() == null || skill.id().isBlank()
                    || skill.name() == null || skill.name().isBlank()) {
                throw new A2aProtocolException("Agent Card invalide : une compétence n'a pas d'id ou de nom");
            }
        }
        jsonRpcEndpoint();
        return this;
    }

    /** Sélectionne le point d'entrée JSON-RPC compatible avec A2A v1.x. */
    public URI jsonRpcEndpoint() {
        Optional<InterfaceEndpoint> match = supportedInterfaces.stream()
                .filter(iface -> iface != null
                        && "JSONRPC".equalsIgnoreCase(iface.protocolBinding())
                        && iface.protocolVersion() != null
                        && iface.protocolVersion().startsWith("1.")
                        && iface.url() != null && !iface.url().isBlank())
                .findFirst();
        if (match.isEmpty()) {
            throw new A2aProtocolException(
                    "Agent Card incompatible : aucune interface JSONRPC en version A2A 1.x");
        }
        try {
            return URI.create(match.get().url().trim());
        }
        catch (IllegalArgumentException ex) {
            throw new A2aProtocolException("URL d'interface JSON-RPC invalide dans l'Agent Card", ex);
        }
    }

    public String protocolVersion() {
        return supportedInterfaces.stream()
                .filter(iface -> iface != null && "JSONRPC".equalsIgnoreCase(iface.protocolBinding())
                        && iface.protocolVersion() != null && iface.protocolVersion().startsWith("1."))
                .map(InterfaceEndpoint::protocolVersion)
                .findFirst()
                .orElse("unknown");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record InterfaceEndpoint(String url, String protocolBinding, String protocolVersion) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Capabilities(boolean streaming, boolean pushNotifications) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Skill(String id, String name, String description) {
    }
}
