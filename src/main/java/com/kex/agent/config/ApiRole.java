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
    ALERTS,
    /** AMIS : consultation des sources, notifications (métadonnées), alertes et santé. */
    MONITORING_VIEWER,
    /** AMIS : tests de connexion, diagnostic PromQL, test de parseur, replay et quarantaine. */
    MONITORING_OPERATOR,
    /** AMIS : administration des sources, endpoints et rotation de secrets. */
    MONITORING_ADMIN,
    /** AMIS : création et promotion des parseurs / mappings déclaratifs (séparation des tâches). */
    PARSER_ADMIN,
    /** AMIS : lecture auditée des payloads bruts conservés. */
    RAW_PAYLOAD_READER,
    /** AMIS : lecture et vérification d'intégrité de la chaîne d'audit. */
    AUDITOR,
    /** AMIS : compte technique de Supervisor limité à la façade ENF et à la lecture des alertes. */
    MONITORING_SERVICE
}
