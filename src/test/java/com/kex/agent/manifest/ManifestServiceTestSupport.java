// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.io.IOException;

/** L'exemple d'Argos au commit voulu, pour les tests des domaines qui lisent les manifestes. */
public final class ManifestServiceTestSupport {

    private ManifestServiceTestSupport() {
    }

    public static String manifest(String commit) throws IOException {
        return ManifestServiceTest.manifest(commit);
    }
}
