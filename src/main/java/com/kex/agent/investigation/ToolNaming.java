// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Noms d'outils tels que le modèle les voit, rapprochés des noms du catalogue. Spring AI retire les
 * caractères qu'un fournisseur refuse ({@code db.get_active_locks} devient {@code dbget_active_locks}) :
 * on compare donc les noms sans séparateur. La famille d'un outil — ce que le §5.3 appelle sa
 * source, « deux serveurs ou deux familles de signaux » — se lit sur son nom canonique.
 */
public final class ToolNaming {

    /** Famille des outils qu'aucune règle ne classe : ils comptent ensemble pour une seule source. */
    public static final String UNCLASSIFIED = "non-classé";

    private final Map<String, String> canonical = new LinkedHashMap<>();
    private final SreToolMapping mapping;

    public ToolNaming(Collection<String> known, SreToolMapping mapping) {
        this.mapping = mapping;
        known.forEach(name -> canonical.putIfAbsent(HypothesisEngine.normalise(name), name));
    }

    /** Nom du catalogue qui correspond à ce nom exposé, ou le nom tel quel s'il n'en a pas. */
    public String canonical(String exposed) {
        return exposed == null ? null : canonical.getOrDefault(HypothesisEngine.normalise(exposed), exposed);
    }

    /**
     * Famille de signal : le préfixe d'un nom normalisé ({@code db} pour {@code db.get_active_locks}),
     * sinon celui du rôle SRE que l'outil sert ({@code kex_consumer_lag} → {@code kafka}), sinon
     * {@link #UNCLASSIFIED}. Un outil inconnu ne devient pas une source indépendante de plus : deux
     * outils non classés ne suffisent pas à franchir le seuil.
     */
    public String family(String exposed) {
        String name = canonical(exposed);
        if (name == null) return UNCLASSIFIED;
        if (name.contains(".")) return name.substring(0, name.indexOf('.'));
        return mapping.roleOf(name).filter(role -> role.contains(".")).map(role -> role.substring(0, role.indexOf('.')))
                .orElse(UNCLASSIFIED);
    }
}
