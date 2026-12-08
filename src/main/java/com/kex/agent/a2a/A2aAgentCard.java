// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Agent Card A2A v1.0 ({@code /.well-known/agent-card.json}), champs de {@code AgentCard} du
 * {@code a2a.proto} normatif en camelCase.
 *
 * <p>Lue avec indulgence (champs inconnus ignorés, champs v1.0 absents tolérés : les pairs Kex
 * antérieurs n'en publiaient qu'une partie), publiée complète.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record A2aAgentCard(
        String name,
        String description,
        String version,
        List<InterfaceEndpoint> supportedInterfaces,
        Capabilities capabilities,
        List<Skill> skills,
        List<String> defaultInputModes,
        List<String> defaultOutputModes,
        Map<String, Object> securitySchemes,
        List<Map<String, Object>> securityRequirements) {

    @JsonCreator
    public A2aAgentCard {
        supportedInterfaces = supportedInterfaces == null ? List.of() : List.copyOf(supportedInterfaces);
        capabilities = capabilities == null ? new Capabilities(false, false) : capabilities;
        skills = skills == null ? List.of() : List.copyOf(skills);
        defaultInputModes = defaultInputModes == null ? List.of() : List.copyOf(defaultInputModes);
        defaultOutputModes = defaultOutputModes == null ? List.of() : List.copyOf(defaultOutputModes);
        securitySchemes = securitySchemes == null ? Map.of() : Map.copyOf(securitySchemes);
        securityRequirements = securityRequirements == null ? List.of() : List.copyOf(securityRequirements);
    }

    /** Forme antérieure, sans modes ni schémas de sécurité ; le booléen devient {@code capabilities.extendedAgentCard}. */
    public A2aAgentCard(String name, String description, String version, List<InterfaceEndpoint> supportedInterfaces,
                        Capabilities capabilities, List<Skill> skills, boolean extendedAgentCard) {
        this(name, description, version, supportedInterfaces,
                capabilities == null ? null : new Capabilities(capabilities.streaming(), capabilities.pushNotifications(),
                        extendedAgentCard),
                skills, List.of(), List.of(), Map.of(), List.of());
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

    /** Le {@code tenant} de l'interface JSON-RPC retenue, ou {@code null}. */
    public String jsonRpcTenant() {
        return supportedInterfaces.stream()
                .filter(iface -> iface != null && "JSONRPC".equalsIgnoreCase(iface.protocolBinding())
                        && iface.protocolVersion() != null && iface.protocolVersion().startsWith("1.")
                        && iface.url() != null && !iface.url().isBlank())
                .findFirst()
                .map(InterfaceEndpoint::tenant)
                .filter(tenant -> !tenant.isBlank())
                .orElse(null);
    }

    public String protocolVersion() {
        return supportedInterfaces.stream()
                .filter(iface -> iface != null && "JSONRPC".equalsIgnoreCase(iface.protocolBinding())
                        && iface.protocolVersion() != null && iface.protocolVersion().startsWith("1."))
                .map(InterfaceEndpoint::protocolVersion)
                .findFirst()
                .orElse("unknown");
    }

    /**
     * Interface déclarée. {@code tenant}, s'il est présent, doit être recopié tel quel dans chaque
     * requête adressée à cette interface (spécification §8.3.2).
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record InterfaceEndpoint(String url, String protocolBinding, String protocolVersion, String tenant) {
        @JsonCreator
        public InterfaceEndpoint {
        }

        public InterfaceEndpoint(String url, String protocolBinding, String protocolVersion) {
            this(url, protocolBinding, protocolVersion, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Capabilities(boolean streaming, boolean pushNotifications, boolean extendedAgentCard,
                               List<Extension> extensions) {
        @JsonCreator
        public Capabilities {
            extensions = extensions == null ? List.of() : List.copyOf(extensions);
        }

        public Capabilities(boolean streaming, boolean pushNotifications, boolean extendedAgentCard) {
            this(streaming, pushNotifications, extendedAgentCard, List.of());
        }

        public Capabilities(boolean streaming, boolean pushNotifications) {
            this(streaming, pushNotifications, false);
        }
    }

    /** Une extension A2A déclarée ({@code AgentExtension}) : son URI, et ce qu'elle annonce. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Extension(String uri, String description, boolean required, Map<String, Object> params) {
        @JsonCreator
        public Extension {
            params = params == null ? Map.of() : Map.copyOf(params);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Skill(String id, String name, String description, List<String> tags, List<String> examples) {
        @JsonCreator
        public Skill {
            tags = tags == null ? List.of() : List.copyOf(tags);
            examples = examples == null ? List.of() : List.copyOf(examples);
        }

        public Skill(String id, String name, String description) {
            this(id, name, description, List.of(), List.of());
        }
    }
}
