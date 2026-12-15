// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

/**
 * Un second contrat pour un commit déjà reçu. Le dépôt des manifestes refuse déjà de réécrire un
 * fichier ; Kex refuse de même, plutôt que de garder le premier ou le dernier sans le dire.
 */
public class ManifestConflictException extends RuntimeException {

    ManifestConflictException(String componentId, String commit, String knownHash, String receivedHash) {
        super("Le commit " + commit + " de " + componentId + " a déjà un manifeste (" + knownHash
                + ") ; celui-ci en décrit un autre (" + receivedHash + "). Un commit n'a qu'un contrat.");
    }
}
