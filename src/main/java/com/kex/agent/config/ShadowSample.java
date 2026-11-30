// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.time.Instant;

/**
 * Comparaison asynchrone en mode shadow (Mode A) : rejouée sans ré-exécution d'outils MCP et sous
 * budget isolé {@code kex-shadow}, sans impact sur la latence ni les droits du tour primaire.
 */
public record ShadowSample(
        Instant observedAt,
        String task,
        String primaryEndpoint,
        String shadowEndpoint,
        long primaryLatencyMillis,
        long shadowLatencyMillis,
        int primaryCharacters,
        Integer shadowCharacters,
        String shadowError) {
}
