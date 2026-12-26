// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.knowledge;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;

import static org.assertj.core.api.Assertions.assertThat;

class KnowledgeServiceTest {

    private static final KnowledgeProperties PROPERTIES = new KnowledgeProperties(true, 4, 0.5, "");

    private static KnowledgeService service() {
        VectorStore store = SimpleVectorStore.builder(new DeterministicEmbeddingModel()).build();
        return new KnowledgeService(store, PROPERTIES);
    }

    @Test
    void retrouve_un_passage_pertinent() {
        KnowledgeService service = service();
        service.add(List.of(
                new KnowledgeDocument("La rétention des topics demo est de 7 jours.", Map.of("source", "runbook")),
                new KnowledgeDocument("Le déploiement Flink se fait le mardi.", Map.of())));

        List<KnowledgeMatch> matches = service.search("quelle retention sur un topic ?", null);

        assertThat(matches).isNotEmpty();
        assertThat(matches.getFirst().text()).contains("rétention");
        assertThat(matches.getFirst().metadata()).containsEntry("source", "runbook");
    }

    @Test
    void rend_les_identifiants_pour_pouvoir_retirer() {
        KnowledgeService service = service();
        List<String> ids = service.add(List.of(new KnowledgeDocument("Le topic demo.orders porte les commandes.", null)));

        assertThat(ids).hasSize(1);
        service.delete(ids);

        assertThat(service.search("topic", null)).isEmpty();
    }

    @Test
    void ne_rend_rien_sous_le_seuil_de_similarite() {
        KnowledgeService service = service();
        service.add(List.of(new KnowledgeDocument("Le déploiement Flink se fait le mardi.", Map.of())));

        // Un passage sans rapport vaut moins que pas de passage du tout : il coûte du contexte
        // et oriente le modèle à côté.
        assertThat(service.search("comment renouveler un certificat ?", null)).isEmpty();
    }

    @Test
    void masque_les_secrets_avant_indexation_vectorielle() {
        KnowledgeService service = service();
        service.add(List.of(new KnowledgeDocument(
                "Runbook topic demo : contacter astreinte@example.org ou appeler https://kex.local/api?api_key=sk_live_secret999.",
                Map.of("source", "runbook"))));

        List<KnowledgeMatch> matches = service.search("runbook topic demo", null);

        assertThat(matches).isNotEmpty();
        assertThat(matches.getFirst().text())
                .doesNotContain("astreinte@example.org", "sk_live_secret999")
                .contains("[MASQUÉ:email]", "[MASQUÉ:url_query_secret]");
    }

    @Test
    void recherche_a_une_date_passee_as_of_et_rejette_le_futur() {
        java.time.Instant now = java.time.Instant.parse("2026-09-20T12:00:00Z");
        java.time.Clock clock = java.time.Clock.fixed(now, java.time.ZoneOffset.UTC);
        VectorStore store = SimpleVectorStore.builder(new DeterministicEmbeddingModel()).build();
        KnowledgeService service = new KnowledgeService(store, PROPERTIES, clock);
        KnowledgeAccess access = new KnowledgeAccess("kex-internal", java.util.Set.of("INTERNAL"));

        service.add(List.of(
                new KnowledgeDocument("Rétention topic orders v1 : 7 jours.", Map.of(
                        "source", "runbook-v1",
                        "observedAt", "2026-09-10T00:00:00Z",
                        "validUntil", "2026-09-15T00:00:00Z")),
                new KnowledgeDocument("Rétention topic orders v2 : 30 jours.", Map.of(
                        "source", "runbook-v2",
                        "observedAt", "2026-09-16T00:00:00Z",
                        "validUntil", "2026-09-30T00:00:00Z"))));

        // À aujourd'hui (20 sept), seule v2 est valide.
        assertThat(service.search("rétention topic orders", null, access))
                .extracting(KnowledgeMatch::text)
                .allSatisfy(t -> assertThat(t).contains("30 jours"));

        // À la date du 12 sept (asOf), seule v1 existait et était valide.
        assertThat(service.searchAt("rétention topic orders", null, access, "2026-09-12"))
                .extracting(KnowledgeMatch::text)
                .singleElement()
                .satisfies(t -> assertThat(t).contains("7 jours"));

        // Une date future est rejetée.
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> service.searchAt("rétention topic orders", null, access, "2026-09-25"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("futur");
    }
}
