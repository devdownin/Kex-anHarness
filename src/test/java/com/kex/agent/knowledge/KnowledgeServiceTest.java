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

    @Test
    void extrait_le_frontmatter_argos_et_filtre_par_facette_doc_type() {
        KnowledgeService service = new KnowledgeService(
                SimpleVectorStore.builder(new DeterministicEmbeddingModel()).build(),
                new KnowledgeProperties(true, 10, 0.15, ""));
        KnowledgeAccess access = new KnowledgeAccess("kex-internal", java.util.Set.of("INTERNAL"));
        String ontologyDoc = """
                ---
                argos_schema: "argos-rag-doc/v1"
                argos_component_id: "peage-suite"
                argos_system: "peage"
                argos_owner: "team-peage"
                argos_doc_type: "ONTOLOGY"
                argos_commit_sha: "39724b2"
                argos_source_file: "domain-ontology.md"
                ---
                ## Parcours
                Implémentations : `TrajetEntity` (Java), `ParcoursDto` (.NET), `parcours` (Python).
                """;
        String diffDoc = """
                ---
                argos_schema: "argos-rag-doc/v1"
                argos_doc_type: "ARCH_DIFF"
                argos_source_file: "arch-diff.md"
                ---
                Évolution Parcours : delta score +11.1, 3 endpoints retirés depuis la release précédente.
                """;
        String landscapeDoc = """
                ---
                argos_schema: "argos-rag-doc/v1"
                argos_doc_type: "SYSTEM_LANDSCAPE"
                argos_source_file: "system-landscape.md"
                ---
                Cartographie Parcours : couplage inter-services Kafka et SL-SHARED-DB.
                """;
        String dossierDoc = """
                ---
                argos_schema: "argos-rag-doc/v1"
                argos_doc_type: "APPLICATION_DOSSIER"
                argos_source_file: "applications/peage/application.md"
                ---
                Dossier application Parcours : concepts métier partagés et dérives.
                """;

        service.add(List.of(
                new KnowledgeDocument(ontologyDoc, null),
                new KnowledgeDocument(diffDoc, null),
                new KnowledgeDocument(landscapeDoc, null),
                new KnowledgeDocument(dossierDoc, null)));

        List<KnowledgeMatch> onlyDiff = service.search("Parcours", 10, access, null, java.util.Set.of("ARCH_DIFF"));
        assertThat(onlyDiff).hasSize(1);
        assertThat(onlyDiff.getFirst().metadata())
                .containsEntry("argos_doc_type", "ARCH_DIFF")
                .containsEntry("source", "arch-diff.md");

        List<KnowledgeMatch> onlyLandscape = service.search("Parcours", 10, access, null, java.util.Set.of("SYSTEM_LANDSCAPE"));
        assertThat(onlyLandscape).hasSize(1);
        assertThat(onlyLandscape.getFirst().metadata()).containsEntry("argos_doc_type", "SYSTEM_LANDSCAPE");

        List<KnowledgeMatch> onlyDossier = service.search("Parcours", 10, access, null, java.util.Set.of("APPLICATION_DOSSIER"));
        assertThat(onlyDossier).hasSize(1);
        assertThat(onlyDossier.getFirst().metadata()).containsEntry("argos_doc_type", "APPLICATION_DOSSIER");
    }

    @Test
    void l_expansion_polyglotte_remonte_le_service_dotnet_depuis_un_terme_java_et_reste_bornee() {
        KnowledgeService service = new KnowledgeService(
                SimpleVectorStore.builder(new DeterministicEmbeddingModel()).build(),
                new KnowledgeProperties(true, 4, 0.2, ""));
        KnowledgeAccess access = new KnowledgeAccess("kex-internal", java.util.Set.of("INTERNAL"));

        List<String> ontologyIds = service.add(List.of(new KnowledgeDocument("""
                ---
                argos_schema: "argos-rag-doc/v1"
                argos_doc_type: "ONTOLOGY"
                argos_source_file: "domain-ontology.md"
                ---
                ## Parcours
                - `TrajetEntity` ↔ `ParcoursDto` ↔ `parcours`
                """, null)));
        service.add(List.of(new KnowledgeDocument(
                "Le microservice facturation .NET publie ParcoursDto sur le bus interne.",
                Map.of("source", "dotnet-billing.md", "argos_doc_type", "APPLICATION_DOSSIER"))));

        List<KnowledgeMatch> matches = service.search("TrajetEntity", 5, access, null, java.util.Set.of("APPLICATION_DOSSIER"));
        assertThat(matches).hasSize(1);
        assertThat(matches.getFirst().text()).contains("ParcoursDto");

        // Suppression du document ONTOLOGY : les alias disparaissent de l'index d'expansion.
        service.delete(ontologyIds);
        OntologyQueryExpander expander = new OntologyQueryExpander();
        expander.index("t", "d1", "## Mega\n`A1` `A2` `A3` `A4` `A5` `A6` `A7` `A8`");
        String expanded = expander.expand("t", "A1");
        // Borné à 5 termes ajoutés maximum (6 tokens au total avec A1).
        assertThat(expanded.split("\\s+")).hasSize(6);
    }

    @Test
    void le_boost_par_intention_favorise_le_type_documentaire_adapte() {
        assertThat(KnowledgeService.intentBoost("Quels services manipulent le concept Parcours ?", "ONTOLOGY"))
                .isEqualTo(1.25);
        assertThat(KnowledgeService.intentBoost("Quels services manipulent le concept Parcours ?", "APPLICATION_DOSSIER"))
                .isEqualTo(1.25);
        assertThat(KnowledgeService.intentBoost("Qu'est-ce qui a changé depuis la dernière release ?", "ARCH_DIFF"))
                .isEqualTo(1.25);
        assertThat(KnowledgeService.intentBoost("Quel est le couplage inter-services ?", "SYSTEM_LANDSCAPE"))
                .isEqualTo(1.25);
        assertThat(KnowledgeService.intentBoost("Qu'est-ce qui a changé ?", "ONTOLOGY"))
                .isEqualTo(1.0);
    }
}
