// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

/**
 * Publié quand un manifeste neuf a été reçu, après le règlement des états. Les domaines qui en
 * dépendent (réconciliation d'architecture) s'y abonnent plutôt que d'être appelés par la réception :
 * Manifest Management reste extractible en service séparé.
 */
public record ManifestReceivedEvent(ReceivedManifest manifest) {
}
