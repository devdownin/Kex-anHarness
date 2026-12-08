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
        service.delete("kex-internal", ids);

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
    void un_locataire_ne_retire_pas_les_documents_d_un_autre() {
        KnowledgeService service = service();
        List<String> ids = service.add("un", List.of(new KnowledgeDocument("Le topic demo.orders porte les commandes.", null)));

        service.delete("deux", ids);
        var access = new KnowledgeAccess("un", java.util.Set.of("INTERNAL"));
        assertThat(service.search("topic", null, access)).hasSize(1);

        service.delete("un", ids);
        assertThat(service.search("topic", null, access)).isEmpty();
    }

    @Test
    void metadonnees_illisibles_sont_refusees_en_requete_invalide() {
        KnowledgeService service = service();
        for (Map<String, Object> bad : List.<Map<String, Object>>of(Map.of("observedAt", "hier"),
                Map.of("validUntil", "demain"), Map.of("source", 42))) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> service.add(List.of(new KnowledgeDocument("texte", bad))))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
