// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.Optional;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AuditReportRelayTest {

    @Test
    void seul_un_chemin_propre_sous_le_dossier_signe_passe() {
        assertThat(AuditReportRelay.inScope("/run/a.html", "run")).contains("run/a.html");
        assertThat(AuditReportRelay.inScope("/run/charts/c.svg", "run")).contains("run/charts/c.svg");
        assertThat(AuditReportRelay.inScope("/a.html", "")).contains("a.html");
        for (String path : new String[] {null, "", "/", "/run", "/runx/a.html", "/autre/a.html", "/run/../x",
                "/run/./a", "/run//a", "/run/a\\b", "/run/"}) {
            assertThat(AuditReportRelay.inScope(path, "run")).as(String.valueOf(path)).isEqualTo(Optional.empty());
        }
        assertThat(AuditReportRelay.inScope("/../etc/passwd", "")).isEmpty();
    }
}
