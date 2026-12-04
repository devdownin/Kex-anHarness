// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.Set;

import com.kex.agent.supervision.RiskLevel;
import org.junit.jupiter.api.Test;

import static com.kex.agent.investigation.InvestigationState.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InvestigationStateTest {

    @Test
    void lesEtatsTerminauxSontClosEscaladeEtAnnule() {
        assertThat(EnumSet.allOf(InvestigationState.class).stream().filter(InvestigationState::isTerminal))
                .containsExactlyInAnyOrder(CLOSED, ESCALATED, CANCELLED);
        assertThat(CLOSED.next()).isEmpty();
    }

    @Test
    void lesTransitionsDuDiagrammeSontPermises() {
        assertThat(INGESTED.canTransitionTo(TRIAGED)).isTrue();
        assertThat(INGESTED.canTransitionTo(CANCELLED)).isTrue();
        assertThat(EVALUATING.next()).containsExactlyInAnyOrder(INVESTIGATING, DIAGNOSED, ESCALATED);
        assertThat(DIAGNOSED.next()).containsExactlyInAnyOrder(REMEDIATING, AWAITING_APPROVAL, CONFIRMING);
        assertThat(AWAITING_APPROVAL.next()).containsExactlyInAnyOrder(REMEDIATING, ESCALATED);
        assertThat(VERIFYING.next()).containsExactlyInAnyOrder(CLOSED, VERIFICATION_FAILED);
        assertThat(VERIFICATION_FAILED.next()).containsExactly(ESCALATED);
        assertThat(CONFIRMING.next()).containsExactlyInAnyOrder(CLOSED, ESCALATED);
    }

    @Test
    void unRaccourciQuiSauteLeDiagnosticOuLaVerificationEstRefuse() {
        assertThat(INVESTIGATING.canTransitionTo(CLOSED)).isFalse();
        assertThat(DIAGNOSED.canTransitionTo(CLOSED)).isFalse();
        assertThat(REMEDIATING.canTransitionTo(CLOSED)).isFalse();
        assertThat(CLOSED.canTransitionTo(INGESTED)).isFalse();
        assertThat(TRIAGED.canTransitionTo(null)).isFalse();
        assertThatThrownBy(() -> REMEDIATING.transitionTo(CLOSED)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("REMEDIATING -> CLOSED");
        assertThat(REMEDIATING.transitionTo(VERIFYING)).isEqualTo(VERIFYING);
    }

    @Test
    void toutEtatNonTerminalMeneAUnEtatTerminal() {
        for (InvestigationState start : InvestigationState.values()) {
            Set<InvestigationState> seen = EnumSet.of(start);
            var queue = new ArrayDeque<>(Set.of(start));
            boolean terminal = start.isTerminal();
            while (!queue.isEmpty() && !terminal) {
                for (InvestigationState next : queue.poll().next()) {
                    terminal |= next.isTerminal();
                    if (seen.add(next)) queue.add(next);
                }
            }
            assertThat(terminal).as(start.name()).isTrue();
        }
    }

    @Test
    void apresLeDiagnosticLeNiveauDeRisqueDecideDuChemin() {
        assertThat(afterDiagnosis(null, true)).isEqualTo(CONFIRMING);
        assertThat(afterDiagnosis(RiskLevel.N3, true)).isEqualTo(CONFIRMING);
        assertThat(afterDiagnosis(RiskLevel.N2, true)).isEqualTo(AWAITING_APPROVAL);
        assertThat(afterDiagnosis(RiskLevel.N1, false)).isEqualTo(AWAITING_APPROVAL);
        assertThat(afterDiagnosis(RiskLevel.N1, true)).isEqualTo(REMEDIATING);
        assertThat(afterDiagnosis(RiskLevel.N0, true)).isEqualTo(REMEDIATING);
    }

    @Test
    void laMatriceDeRisqueNeLaisseAuModeleQueLaLecture() {
        assertThat(RiskLevel.N0.readOnly()).isTrue();
        assertThat(RiskLevel.N1.readOnly()).isFalse();
        assertThat(RiskLevel.N2.requiresApproval()).isTrue();
        assertThat(RiskLevel.N3.requiresApproval()).isFalse();
        assertThat(RiskLevel.N3.forbiddenToAgent()).isTrue();
        assertThat(RiskLevel.N2.forbiddenToAgent()).isFalse();
    }
}
