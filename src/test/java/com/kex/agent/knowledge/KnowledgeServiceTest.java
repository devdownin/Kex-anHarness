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

    private static final class Fixture {
        final io.micrometer.core.instrument.simple.SimpleMeterRegistry registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        final KnowledgeService service;
        Fixture(KnowledgeProperties properties) {
            VectorStore store = SimpleVectorStore.builder(new DeterministicEmbeddingModel()).build();
            service = new KnowledgeService(store, properties, java.time.Clock.systemUTC(), new KnowledgeMetrics(registry));
        }
        double count(String name, String... tags) { return registry.get(name).tags(tags).counter().count(); }
    }

    @Test
    void refuse_ce_qui_depasse_les_bornes_et_le_compte_par_raison() {
        var properties = new KnowledgeProperties(true, 4, 0.5, "", "default", java.time.Duration.ofDays(30), 20, 2, 2, 5);
        Fixture f = new Fixture(properties);
        var ok = new KnowledgeDocument("court", null);

        for (List<KnowledgeDocument> bad : List.of(
                List.<KnowledgeDocument>of(),
                List.of(ok, ok, ok),
                List.of(new KnowledgeDocument("x".repeat(21), null)),
                List.of(new KnowledgeDocument("ok", Map.of("a", "1", "b", "2", "c", "3"))),
                List.of(new KnowledgeDocument("ok", Map.of("source", "123456"))))) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> f.service.add(bad))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        assertThat(f.count("kex.knowledge.ingest.rejected", "reason", "batch")).isEqualTo(2);
        assertThat(f.count("kex.knowledge.ingest.rejected", "reason", "size")).isEqualTo(1);
        assertThat(f.count("kex.knowledge.ingest.rejected", "reason", "metadata")).isEqualTo(2);
    }

    @Test
    void compte_ingestion_retrait_et_recherche() {
        Fixture f = new Fixture(PROPERTIES);
        List<String> ids = f.service.add(List.of(new KnowledgeDocument("Le topic demo.orders porte les commandes.", null)));
        f.service.search("topic", null);
        f.service.search("certificat tls", null);
        f.service.delete("kex-internal", ids);

        assertThat(f.count("kex.knowledge.ingest.documents", "outcome", "accepted")).isEqualTo(1);
        assertThat(f.count("kex.knowledge.search", "outcome", "hit")).isEqualTo(1);
        assertThat(f.count("kex.knowledge.search", "outcome", "empty")).isEqualTo(1);
        assertThat(f.count("kex.knowledge.delete.requested")).isEqualTo(1);
    }
}
