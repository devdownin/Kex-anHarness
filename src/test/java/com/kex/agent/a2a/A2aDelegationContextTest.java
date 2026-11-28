// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class A2aDelegationContextTest {

    @Test
    void propage_correlation_et_compteur_de_sauts_jusqu_a_max_depth() {
        var root = A2aDelegationContext.root("kex-a", 2);
        var hop1 = root.nextHop("kex-a", "kex-b");

        assertThat(hop1.correlationId()).isEqualTo(root.correlationId());
        assertThat(hop1.hopCount()).isEqualTo(1);
        assertThat(hop1.visitedAgents()).containsExactly("kex-a", "kex-b");
        assertThat(hop1.toHeaders())
                .containsEntry(A2aDelegationContext.HEADER_CORRELATION_ID, root.correlationId())
                .containsEntry(A2aDelegationContext.HEADER_HOP_COUNT, "1")
                .containsEntry(A2aDelegationContext.HEADER_MAX_DEPTH, "2")
                .containsEntry(A2aDelegationContext.HEADER_VISITED, "kex-a,kex-b");

        var hop2 = hop1.nextHop("kex-b", "kex-c");
        assertThat(hop2.hopCount()).isEqualTo(2);
        assertThatThrownBy(() -> hop2.nextHop("kex-c", "kex-d"))
                .isInstanceOf(A2aDelegationLoopException.class)
                .hasMessageContaining("Profondeur maximale");
    }

    @Test
    void bloque_auto_delegation_et_boucle_a_vers_b_vers_a() {
        var root = A2aDelegationContext.root("kex-a", 3);
        assertThatThrownBy(() -> root.nextHop("kex-a", "kex-a"))
                .isInstanceOf(A2aDelegationLoopException.class)
                .hasMessageContaining("Auto-délégation");

        var hop1 = new A2aDelegationContext("corr-1", 1, 3, List.of("kex-a", "kex-b"));
        assertThatThrownBy(() -> hop1.nextHop("kex-b", "kex-a"))
                .isInstanceOf(A2aDelegationLoopException.class)
                .hasMessageContaining("Boucle de délégation");
    }
}
