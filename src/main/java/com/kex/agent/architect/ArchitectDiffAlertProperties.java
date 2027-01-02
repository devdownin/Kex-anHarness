// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architect;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Seuils de veille proactive {@code ARCH-DIFF} exécutée en fin de mission Architect lorsqu'un
 * dossier d'analyse précédent est connu pour le même composant.
 */
@ConfigurationProperties("kex.agent.architect-diff.alerts")
public record ArchitectDiffAlertProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("-5.0") double scoreDeltaThreshold,
        @DefaultValue("true") boolean alertOnCatRegression,
        @DefaultValue("true") boolean alertOnContractBreak,
        @DefaultValue("true") boolean alertOnConceptDrift) {

    public static ArchitectDiffAlertProperties defaults() {
        return new ArchitectDiffAlertProperties(true, -5.0, true, true, true);
    }
}
