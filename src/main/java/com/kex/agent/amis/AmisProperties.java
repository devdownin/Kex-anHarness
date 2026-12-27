// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Propriétés du module AMIS — ARGOS Monitoring Integration Service ({@code docs/ARGOS-SUPERVISION-AMIS.md}
 * v3.0). Désactivé par défaut afin de n'ajouter aucune route ni aucun stockage tant qu'il n'est pas
 * explicitement allumé.
 */
@ConfigurationProperties("kex.agent.amis")
public record AmisProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("1048576") int maxPayloadBytes,
        @DefaultValue("500") int maxAlertsPerPayload,
        @DefaultValue("32") int maxJsonDepth,
        @DefaultValue("65536") int maxStringLength,
        @DefaultValue("600") int rateLimitPerMinute,
        @DefaultValue("5m") Duration hmacReplayWindow,
        @DefaultValue("7d") Duration secretRotationWindow,
        @DefaultValue("64") int maxLabels,
        @DefaultValue("256") int maxLabelLength,
        @DefaultValue("5m") Duration clockSkewTolerance,
        @DefaultValue("false") boolean allowPrivateNetwork,
        @DefaultValue List<String> allowedPrivateHosts,
        @DefaultValue("") String encryptionKey) {

    public static final AmisProperties DEFAULTS = new AmisProperties(
            true, 1_048_576, 500, 32, 65_536, 600,
            Duration.ofMinutes(5), Duration.ofDays(7), 64, 256,
            Duration.ofMinutes(5), false, List.of(), "");

    public AmisProperties {
        if (maxPayloadBytes < 1024) {
            throw new IllegalArgumentException("kex.agent.amis.max-payload-bytes doit être >= 1024");
        }
        if (maxAlertsPerPayload < 1) {
            throw new IllegalArgumentException("kex.agent.amis.max-alerts-per-payload doit être >= 1");
        }
        if (maxJsonDepth < 4) {
            throw new IllegalArgumentException("kex.agent.amis.max-json-depth doit être >= 4");
        }
        if (maxStringLength < 256) {
            throw new IllegalArgumentException("kex.agent.amis.max-string-length doit être >= 256");
        }
        if (rateLimitPerMinute < 1) {
            throw new IllegalArgumentException("kex.agent.amis.rate-limit-per-minute doit être >= 1");
        }
        hmacReplayWindow = hmacReplayWindow == null ? Duration.ofMinutes(5) : hmacReplayWindow;
        secretRotationWindow = secretRotationWindow == null ? Duration.ofDays(7) : secretRotationWindow;
        clockSkewTolerance = clockSkewTolerance == null ? Duration.ofMinutes(5) : clockSkewTolerance;
        if (maxLabels < 1 || maxLabelLength < 16) {
            throw new IllegalArgumentException("kex.agent.amis.max-labels/max-label-length invalides");
        }
        allowedPrivateHosts = allowedPrivateHosts == null ? List.of() : List.copyOf(allowedPrivateHosts);
        encryptionKey = encryptionKey == null ? "" : encryptionKey.trim();
    }
}
