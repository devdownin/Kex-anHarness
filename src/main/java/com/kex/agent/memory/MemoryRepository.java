// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Persistance des souvenirs écrits par le modèle. {@link InMemoryMemoryRepository} est le défaut,
 * mono-instance ; le profil {@code shared-memory} bascule sur {@link JdbcMemoryRepository}, comme
 * l'audit de supervision.
 */
interface MemoryRepository {

    /** Ajoute l'entrée, puis évince la plus ancienne au-delà de la capacité configurée. */
    void add(MemoryEntry entry);

    /**
     * Marque un souvenir comme remplacé par un autre.
     *
     * @return {@code false} si aucun souvenir valable ne porte cet identifiant — l'appelant le dit
     *         plutôt que de laisser croire qu'une contradiction a été levée
     */
    boolean supersede(String id, String bySupersedingId);

    /** Variante bi-temporelle : enregistre aussi l'instant auquel le souvenir est devenu périmé. */
    default boolean supersede(String id, String bySupersedingId, Instant supersededAt) {
        return supersede(id, bySupersedingId);
    }

    /** Du plus récent au plus ancien : ni périmés par l'âge ({@code since}), ni remplacés. */
    List<MemoryEntry> active(Instant since);

    /**
     * Souvenirs qui faisaient foi à l'instant {@code asOf} : créés dans {@code [since, asOf]} et
     * soit non remplacés, soit remplacés strictement après {@code asOf}.
     */
    List<MemoryEntry> activeAt(Instant since, Instant asOf);

    /**
     * Supprime un souvenir sur décision d'un opérateur — une suppression réelle, pas un marquage :
     * contrairement à une correction du modèle, il n'y a ici aucun souvenir de remplacement à
     * distinguer de l'ancien.
     *
     * @return l'entrée supprimée, vide si aucun souvenir ne portait cet identifiant
     */
    Optional<MemoryEntry> forget(String id);
}
