// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.util.List;

/** Un manifeste illisible, d'une version majeure inconnue ou dont l'empreinte ne le décrit pas. */
public class ManifestRejectedException extends RuntimeException {

    private final List<String> reasons;

    ManifestRejectedException(List<String> reasons) {
        super("Manifeste refusé : " + String.join(" ; ", reasons));
        this.reasons = List.copyOf(reasons);
    }

    public List<String> reasons() {
        return reasons;
    }
}
