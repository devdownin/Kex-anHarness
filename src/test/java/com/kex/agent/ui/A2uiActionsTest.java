// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.kex.agent.mcp.ConnectionTrackingToolNames;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class A2uiActionsTest {

    private static final SurfaceAction REFRESH = new SurfaceAction(SurfaceAction.REFRESH, "Rafraîchir",
            "kex_consumer_lag", Map.of("topic", "billing.events"));
    private static final SurfaceAction WRITE = new SurfaceAction("refresh_write", "Écrire", "kex_reset_offsets", Map.of());

    private final McpToolCatalog catalog = mock(McpToolCatalog.class);
    private final ConnectionTrackingToolNames names = mock(ConnectionTrackingToolNames.class);
    private final MutableClock clock = new MutableClock();
    private final A2uiActions actions = new A2uiActions(provider(catalog), provider(names),
            new A2uiProperties(true, 50, 5, Duration.ofMinutes(30)), clock);

    A2uiActionsTest() {
        given(names.connectionOf(anyString())).willReturn(Optional.of("explorer"));
        given(catalog.isReadOnly("explorer", "kex_consumer_lag")).willReturn(true);
        given(catalog.isReadOnly("explorer", "kex_reset_offsets")).willReturn(false);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T bean) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        given(provider.getIfAvailable()).willReturn(bean);
        return provider;
    }

    @Test
    void seule_une_action_en_lecture_seule_est_offerte_et_jamais_sans_proprietaire() {
        assertThat(actions.admissible("kex_consumer_lag", "equipe-a", List.of(REFRESH, WRITE))).containsExactly(REFRESH);
        assertThat(actions.admissible("kex_consumer_lag", null, List.of(REFRESH))).isEmpty();

        given(names.connectionOf("outil_local")).willReturn(Optional.empty());
        assertThat(actions.admissible("outil_local", "equipe-a", List.of(REFRESH))).as("connexion inconnue").isEmpty();
    }

    @Test
    void l_action_relance_l_appel_retenu_par_le_serveur() {
        actions.register("kex_s1", "kex_consumer_lag", "equipe-a", List.of(REFRESH));
        McpToolResult answer = new McpToolResult("explorer", "kex_consumer_lag", false, List.of("{}"), null);
        given(catalog.call("explorer", "kex_consumer_lag", Map.of("topic", "billing.events"))).willReturn(answer);

        A2uiActions.Pending pending = actions.resolve("kex_s1", "equipe-a", SurfaceAction.REFRESH);

        assertThat(pending.connection()).isEqualTo("explorer");
        assertThat(actions.invoke(pending)).isSameAs(answer);
    }

    @Test
    void un_autre_espace_une_vue_expiree_ou_une_action_non_offerte_recoivent_la_meme_reponse() {
        actions.register("kex_s1", "kex_consumer_lag", "equipe-a", List.of(REFRESH));

        for (String[] attempt : new String[][] {
                {"kex_s1", "equipe-b", SurfaceAction.REFRESH},
                {"kex_s1", "equipe-a", SurfaceAction.RESUME},
                {"kex_inconnue", "equipe-a", SurfaceAction.REFRESH},
                {null, "equipe-a", SurfaceAction.REFRESH}}) {
            assertThatThrownBy(() -> actions.resolve(attempt[0], attempt[1], attempt[2]))
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode().value()).isEqualTo(410))
                    .hasMessageContaining("Vue expirée");
        }
        clock.advance(Duration.ofMinutes(31));
        assertThatThrownBy(() -> actions.resolve("kex_s1", "equipe-a", SurfaceAction.REFRESH))
                .hasMessageContaining("Vue expirée");
    }

    @Test
    void un_outil_passe_en_ecriture_entre_l_offre_et_le_clic_n_est_pas_relance() {
        actions.register("kex_s1", "kex_consumer_lag", "equipe-a", List.of(REFRESH));
        A2uiActions.Pending pending = actions.resolve("kex_s1", "equipe-a", SurfaceAction.REFRESH);
        given(catalog.isReadOnly("explorer", "kex_consumer_lag")).willReturn(false);

        assertThatThrownBy(() -> actions.invoke(pending)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("plus en lecture seule");
        verify(catalog, never()).call(anyString(), anyString(), any());
    }

    @Test
    void la_memoire_des_vues_est_bornee_et_purgee() {
        for (int i = 0; i < A2uiActions.MAX_SURFACES + 10; i++) {
            actions.register("kex_s" + i, "kex_consumer_lag", "equipe-a", List.of(REFRESH));
        }
        assertThat(actions.size()).isEqualTo(A2uiActions.MAX_SURFACES);
        // La plus ancienne a perdu ses boutons, la plus récente les garde.
        assertThatThrownBy(() -> actions.resolve("kex_s0", "equipe-a", SurfaceAction.REFRESH))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(actions.resolve("kex_s" + (A2uiActions.MAX_SURFACES + 9), "equipe-a", SurfaceAction.REFRESH)).isNotNull();

        clock.advance(Duration.ofHours(1));
        actions.register("kex_neuve", "kex_consumer_lag", "equipe-a", List.of(REFRESH));
        assertThat(actions.size()).as("les vues expirées partent à l'enregistrement suivant").isEqualTo(1);

        actions.register("kex_vide", "kex_consumer_lag", "equipe-a", List.of());
        actions.register("kex_sans_espace", "kex_consumer_lag", null, List.of(REFRESH));
        assertThat(actions.size()).isEqualTo(1);
    }

    /** Une horloge qu'un test avance : l'expiration se vérifie sans attendre trente minutes. */
    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-08T10:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
