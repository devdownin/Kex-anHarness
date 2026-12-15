// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

/** Niveau d'accès d'une clé API nommée. */
public enum ApiRole {
    CHAT,
    OPERATOR,
    ADMIN,
    /**
     * Lecture de {@code /actuator/prometheus} et rien d'autre : un collecteur n'avait jusqu'ici que
     * la clé {@code ADMIN} pour lire les métriques, et la garder dans sa configuration lui donnait
     * aussi le droit de changer la politique de supervision.
     */
    METRICS,
    /**
     * Dépôt d'alertes sur {@code POST /api/agent/investigations/alerts} et rien d'autre : un
     * Alertmanager n'a pas à lire les investigations ni à piloter la supervision, et la clé
     * {@code OPERATOR} qu'il aurait sinon gardée dans sa configuration lui en donnait le droit.
     */
    ALERTS
}
