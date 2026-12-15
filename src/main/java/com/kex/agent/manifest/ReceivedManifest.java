// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.time.Instant;

/**
 * Un manifeste de supervision tel que Kex l'a reçu. Le document est gardé entier, tel que publié :
 * l'empreinte s'en recalcule à tout moment, et la réconciliation (A2.2) le relira sans dépendre de ce
 * que cette version de Kex savait en extraire.
 *
 * @param publishedAt l'heure de publication dite par l'événement ou le dépôt ; à défaut, l'heure de
 *                    réception. C'est elle qui ordonne deux manifestes d'un même composant
 * @param signature   chemin du paquet de signature Sigstore dans le dépôt, s'il y en a un. Sa présence
 *                    est notée ; sa vérification n'est pas faite ici, et rien ne le laisse croire
 */
public record ReceivedManifest(
        String componentId,
        String system,
        String commit,
        String contentHash,
        String schemaVersion,
        ManifestStatus status,
        ManifestOrigin origin,
        String location,
        String signature,
        Instant publishedAt,
        Instant receivedAt,
        String document) {

    ReceivedManifest withStatus(ManifestStatus newStatus) {
        return new ReceivedManifest(componentId, system, commit, contentHash, schemaVersion, newStatus, origin,
                location, signature, publishedAt, receivedAt, document);
    }
}
