// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Validation des propositions ARGOS (décision D2, version de départ).
 *
 * @param owners    pour chaque propriétaire déclaré dans les catalog-info ({@code team-orders}), les
 *                  principaux Kex qui le représentent. Déclaré par l'exploitant, jamais déduit d'un
 *                  nom : sans entrée, seul un ADMIN valide les propositions de ce propriétaire
 * @param storePath dossier des propositions hors {@code shared-memory}
 */
@ConfigurationProperties("kex.agent.argos.proposals")
public record ProposalProperties(
        @DefaultValue Map<String, List<String>> owners,
        @DefaultValue("${user.home}/.kex-agent-ai/argos-proposals") String storePath) {

    public ProposalProperties {
        owners = Map.copyOf(owners);
        storePath = storePath.replace("${user.home}", System.getProperty("user.home"));
    }

    boolean represents(String principal, String owner) {
        return owner != null && owners.getOrDefault(owner, List.of()).contains(principal);
    }
}
