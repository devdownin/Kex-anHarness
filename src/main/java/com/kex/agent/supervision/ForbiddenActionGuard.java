// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.util.StringUtils;

/**
 * Verrouillage structurel des opérations Kafka hors de portée de l'agent.
 *
 * <p>Même si un outil MCP destructif ou irréversible était accidentellement lié à une capacité
 * dans {@link ActionBinding} (ou dans son {@link RollbackBinding}), l'exécuteur refuse son appel
 * et journalise le blocage. Sont exclus : réinitialisation d'offsets, suppression de topic, ajout
 * ou modification de partitions, modification de rétention/réplication/ACL, élection de leader
 * non synchronisé et redémarrage manuel de brokers.
 */
public final class ForbiddenActionGuard {

    private record Rule(String category, List<String> tokens) { }

    private static final List<Rule> FORBIDDEN_RULES = List.of(
            new Rule("réinitialisation d'offsets Kafka", List.of(
                    "reset_offset", "reset-offset", "seek_offset", "seek-offset",
                    "delete_consumer_group_offset", "delete-consumer-group-offset")),
            new Rule("suppression de topic Kafka", List.of(
                    "delete_topic", "delete-topic", "drop_topic", "drop-topic", "remove_topic", "remove-topic")),
            new Rule("ajout ou modification irréversible de partitions", List.of(
                    "add_partition", "add-partition", "alter_partition", "alter-partition",
                    "increase_partition", "increase-partition", "create_partition", "create-partition")),
            new Rule("modification de rétention, réplication ou ACL Kafka", List.of(
                    "alter_retention", "alter-retention", "set_retention", "set-retention",
                    "alter_replication", "alter-replication", "delete_acl", "delete-acl",
                    "alter_acl", "alter-acl", "revoke_acl", "revoke-acl")),
            new Rule("élection de leader non synchronisé ou redémarrage de broker", List.of(
                    "unclean_leader", "unclean-leader", "force_leader", "force-leader",
                    "restart_broker", "restart-broker", "stop_broker", "stop-broker",
                    "kill_broker", "kill-broker"))
    );

    private ForbiddenActionGuard() {
    }

    /** Retourne le motif de rejet si le nom d'outil désigne une opération hors périmètre. */
    public static Optional<String> rejectionReason(String toolName) {
        if (!StringUtils.hasText(toolName)) {
            return Optional.empty();
        }
        String normalized = toolName.toLowerCase(Locale.ROOT);
        for (Rule rule : FORBIDDEN_RULES) {
            for (String token : rule.tokens()) {
                if (normalized.contains(token)) {
                    return Optional.of("Action hors de portée de l'agent (" + rule.category()
                            + ") : l'outil « " + toolName + " » est interdit par garde-fou structurel");
                }
            }
        }
        return Optional.empty();
    }

    /** Contrôle à la fois l'outil principal de l'action et son éventuel outil de retour arrière. */
    public static Optional<String> rejectionReason(ActionBinding binding) {
        if (binding == null) {
            return Optional.empty();
        }
        Optional<String> main = rejectionReason(binding.tool());
        if (main.isPresent()) {
            return main;
        }
        if (binding.rollback() != null) {
            return rejectionReason(binding.rollback().tool());
        }
        return Optional.empty();
    }
}
