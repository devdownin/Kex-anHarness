// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.config.LlmRoutingProperties;
import com.kex.agent.harness.SessionDeltaTracker;
import com.kex.agent.memory.FileLearningRepository;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.LongTermMemoryService;
import com.kex.agent.memory.MemoryIdentity;
import com.kex.agent.memory.MemoryProperties;
import com.kex.agent.memory.SkillScope;
import com.kex.agent.skills.SkillsService;
import com.kex.agent.tools.ToolOutputScrubber;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Banc de mesure chiffré avant / après des apports Locira sur les composants réels du harnais :
 * <ol>
 *   <li>Rappel épisodique hybride 5 canaux (RRF + {@link TopologyGraph} + canal {@code VECTOR} via
 *       {@link EmbeddingModel}) face à la recherche lexicale historique (Recall@1 et MRR), plus
 *       repli transparent si le fournisseur d'embeddings échoue.</li>
 *   <li>Économie de volume de contexte sur un dialogue de 6 tours avec {@link SessionDeltaTracker}
 *       ({@code --delta}), réinjection après compaction, et façonnage par
 *       {@link LlmRoutingProperties.CapabilityTier}.</li>
 * </ol>
 */
class BenchLociraImprovementsTest {

    private static final Instant NOW = Instant.parse("2026-10-15T10:00:00Z");
    private static final Clock FIXED = Clock.fixed(NOW, ZoneOffset.UTC);

    @TempDir
    Path tempDir;

    @Test
    void rappel_hybride_5_canaux_surpasse_la_recherche_lexicale_en_recall_et_mrr() {
        FileIncidentStore store = new FileIncidentStore(new ObjectMapper().findAndRegisterModules(),
                tempDir.resolve("incidents.json"));
        // 5 incidents : 2 cibles amont/sémantiques et 3 distracteurs sur d'autres domaines.
        store.save(new IncidentRecord("INC-PG-LOCK", "ops", "INV-1", NOW.minus(Duration.ofDays(2)),
                "PostgresLockContention", Map.of("service", "pg-orders-prod"),
                "requête batch bloque la table orders", "verrou exclusif AccessExclusiveLock sur orders",
                List.of("db_get_active_locks"), "RB-DB-LOCK-01", "terminer le pid bloquant", "sre"));
        store.save(new IncidentRecord("INC-POOL-EXHAUST", "ops", "INV-2", NOW.minus(Duration.ofDays(4)),
                "JdbcPoolExhausted", Map.of("service", "payment-worker"),
                "épuisement des connexions JDBC vers pg-payments", "fuite de session transactionnelle",
                List.of("db_pool_stats"), "RB-JDBC-01", "redémarrer le worker", "sre"));
        store.save(new IncidentRecord("INC-BILLING", "ops", "INV-3", NOW.minus(Duration.ofDays(1)),
                "KafkaConsumerLagHigh", Map.of("service", "billing-worker", "topic", "billing-events"),
                "retard mineur de consommation billing", "pic de facturation mensuelle",
                List.of("kex_consumer_lag"), null, "attendre la résorption", "sre"));
        store.save(new IncidentRecord("INC-INVENTORY", "ops", "INV-4", NOW.minus(Duration.ofDays(3)),
                "KafkaConsumerLagHigh", Map.of("service", "inventory-sync", "topic", "inventory-events"),
                "retard stock entrepôt", "rebalancement partitions",
                List.of("kex_consumer_lag"), null, "aucune action", "sre"));
        store.save(new IncidentRecord("INC-TLS", "ops", "INV-5", NOW.minus(Duration.ofDays(5)),
                "TlsHandshakeFailure", Map.of("service", "auth-gateway"),
                "certificat expiré sur le frontal", "renouvellement ACME bloqué",
                List.of("kex_check_tls"), "RB-TLS-01", "renouveler le certificat", "sre"));

        TopologyGraph graph = new TopologyGraph(Map.of(
                "order-api", new TopologyGraph.Service("ops", List.of("orders-events"), List.of(), List.of(), List.of()),
                "order-processor", new TopologyGraph.Service("ops", List.of(), List.of("orders-events"),
                        List.of("cg-order-processor"), List.of("pg-orders-prod"))));

        EmbeddingModel semanticModel = new ConceptEmbeddingModel();
        EpisodicMemory legacy = new EpisodicMemory(store, new ToolOutputScrubber(), Duration.ofDays(30), FIXED);
        EpisodicMemory hybrid = new EpisodicMemory(store, new ToolOutputScrubber(), Duration.ofDays(30), FIXED, semanticModel);

        // 3 requêtes à vocabulaire décalé :
        // Q1 : alerte aval sur order-processor sans aucun mot commun avec PostgresLockContention -> voisin 1 saut
        // Q2 : requête ouverte purement sémantique ("saturation sockets base paiement") sans mots exacts -> canal VECTOR
        // Q3 : alerte 2 sauts en aval (order-api -> orders-events -> order-processor -> pg-orders-prod) + sémantique verrou
        record Case(String alert, Map<String, String> scope, String query, String expectedId) {}
        List<Case> cases = List.of(
                new Case("ConsumerStalled", Map.of("service", "order-processor"), "files en attente sur commandes", "INC-PG-LOCK"),
                new Case(null, Map.of(), "saturation des sockets base de données paiement", "INC-POOL-EXHAUST"),
                new Case(null, Map.of("service", "order-processor"), "contention transactionnelle bloquante", "INC-PG-LOCK"));

        double legacyRecall1 = 0;
        double hybridRecall1 = 0;
        double legacyMrr = 0;
        double hybridMrr = 0;

        for (Case c : cases) {
            List<EpisodicMemory.Match> before = legacy.search("ops", c.alert(), c.scope(), c.query(), 5);
            List<EpisodicMemory.Match> after = hybrid.searchHybrid("ops", c.alert(), c.scope(), c.query(), graph, 5);
            legacyRecall1 += rankOf(before, c.expectedId()) == 1 ? 1.0 : 0.0;
            hybridRecall1 += rankOf(after, c.expectedId()) == 1 ? 1.0 : 0.0;
            legacyMrr += reciprocalRank(before, c.expectedId());
            hybridMrr += reciprocalRank(after, c.expectedId());
        }
        legacyRecall1 /= cases.size();
        hybridRecall1 /= cases.size();
        legacyMrr /= cases.size();
        hybridMrr /= cases.size();

        assertThat(hybridRecall1).as("Recall@1 hybride 5 canaux vs lexical seul").isEqualTo(1.0).isGreaterThan(legacyRecall1);
        assertThat(hybridMrr).as("MRR hybride 5 canaux vs lexical seul").isEqualTo(1.0).isGreaterThan(legacyMrr);

        // Vérifie aussi que InvestigationMemoryTools active le 5e canal VECTOR même sans graphe topologique.
        var tools = new InvestigationMemoryTools(hybrid, new ProceduralMemory(owner -> List.of()),
                new SemanticMemory(TopologyGraph.EMPTY, TopologyObserver.DISABLED), FIXED);
        var response = tools.searchSimilarIncidents(null, null, null, null,
                "saturation des sockets base de données paiement",
                new ToolContext(Map.of(MemoryIdentity.OWNER_CONTEXT_KEY, "ops")));
        assertThat(response).containsEntry("status", "SUCCESS");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> incidents = (List<Map<String, Object>>) ((Map<String, Object>) response.get("data")).get("incidents");
        assertThat(incidents.getFirst()).containsEntry("incident_id", "INC-POOL-EXHAUST");
        assertThat((List<String>) incidents.getFirst().get("why")).contains("proximité vectorielle");
    }

    @Test
    void une_panne_du_fournisseur_d_embeddings_degrade_proprement_vers_les_4_canaux_deterministes() {
        FileIncidentStore store = new FileIncidentStore(new ObjectMapper().findAndRegisterModules(),
                tempDir.resolve("incidents-fallback.json"));
        store.save(new IncidentRecord("INC-1", "ops", "INV-1", NOW.minus(Duration.ofDays(1)),
                "KafkaConsumerLagHigh", Map.of("service", "order-processor"),
                "lag élevé sur orders", "verrou table orders", List.of("kex_consumer_lag"), "RB-1", "ok", "sre"));

        EmbeddingModel failingModel = new EmbeddingModel() {
            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                throw new IllegalStateException("fournisseur embeddings hors ligne");
            }

            @Override
            public float[] embed(Document document) {
                throw new IllegalStateException("fournisseur embeddings hors ligne");
            }
        };

        EpisodicMemory episodic = new EpisodicMemory(store, new ToolOutputScrubber(), Duration.ofDays(30), FIXED, failingModel);
        assertThat(episodic.hasEmbeddings()).isTrue();

        List<EpisodicMemory.Match> matches = episodic.searchHybrid("ops", "KafkaConsumerLagHigh",
                Map.of("service", "order-processor"), "lag orders", TopologyGraph.EMPTY, 5);
        assertThat(matches).hasSize(1);
        assertThat(matches.getFirst().incident().incidentId()).isEqualTo("INC-1");
        assertThat(episodic.forget("ops", "INC-1")).isTrue();
    }

    @Test
    void la_deduplication_delta_economise_plus_de_soixante_pourcent_sur_six_tours_et_reinjecte_apres_compaction() {
        FileLearningRepository repo = new FileLearningRepository(new ObjectMapper().findAndRegisterModules(),
                tempDir.resolve("learning.json"), 50);
        SkillsService skills = new SkillsService(repo, FIXED);
        LongTermMemoryService ltm = new LongTermMemoryService(repo, skills,
                new com.kex.agent.skills.CharterService(repo, FIXED),
                new MemoryProperties(true, 200, 500, Duration.ofDays(30),
                        new MemoryProperties.Skills(5, 3, 3000, Duration.ofDays(90),
                                new MemoryProperties.Probe(java.util.Set.of()), 12000)),
                FIXED);

        String longProcedure = "Étape 1 : lire les métriques de lag partition par partition.\n"
                + "Étape 2 : vérifier les verrous actifs PostgreSQL avant toute action.\n"
                + "Étape 3 : confirmer la corrélation topologique amont/aval sur les brokers Kafka.\n"
                + "Détail opératoire : ".repeat(45);
        var proof = new com.kex.agent.memory.LearningEvidence("VERIFIED", "task:bench", NOW.minusSeconds(300),
                NOW.plus(Duration.ofDays(30)), List.of(), "v1", Map.of(), List.of(), List.of("ok"));
        for (int i = 1; i <= 4; i++) {
            repo.add(new LearningEntry("sum-" + i, "ops", "SUMMARY", "Procédure vérifiée " + i,
                    longProcedure + " #" + i, "sha256=ok", "task-" + i, NOW.minusSeconds(i * 60L),
                    "VERIFIED", null, null, null, proof));
        }
        LearningEntry skill1 = skills.propose("ops", "Invariant Kafka", longProcedure + " skill1",
                "preuve", null, null, SkillScope.INVARIANT, List.of());
        skills.review(skill1.id(), true, "admin", "validé");
        for (int i = 1; i <= 4; i++) {
            LearningEntry domain = skills.propose("ops", "Diagnostic Verrous " + i, longProcedure + " domain-" + i,
                    "preuve", null, null, SkillScope.DOMAIN, List.of("lag", "verrou"));
            skills.review(domain.id(), true, "admin", "validé");
        }

        SessionDeltaTracker tracker = new SessionDeltaTracker(true, 32);
        long baselineChars = 0;
        long deltaChars = 0;
        int turns = 6;
        for (int t = 0; t < turns; t++) {
            baselineChars += ltm.durable("ops", "Analyser lag verrou", List.of(), false).text().length();
            SessionDeltaTracker.Turn turn = tracker.beginTurn("ops:conv-bench");
            Map<String, String> omitted = new LinkedHashMap<>();
            var ctx = ltm.durable("ops", "Analyser lag verrou", List.of(), false,
                    (key, body) -> turn.checkOrRecord(key, body, omitted),
                    LlmRoutingProperties.CapabilityTier.MID);
            deltaChars += ctx.text().length();
            if (t > 0) {
                assertThat(omitted).isNotEmpty();
            }
        }

        double savingsRatio = 1.0 - ((double) deltaChars / baselineChars);
        assertThat(savingsRatio).as("Économie de volume sur 6 tours avec --delta").isGreaterThan(0.60);

        // Après compaction, tracker.clear() force la réinjection intégrale au tour suivant.
        tracker.clear("ops:conv-bench");
        SessionDeltaTracker.Turn afterCompaction = tracker.beginTurn("ops:conv-bench");
        Map<String, String> omittedAfterCompaction = new LinkedHashMap<>();
        String reinjected = ltm.durable("ops", "Analyser lag verrou", List.of(), false,
                (key, body) -> afterCompaction.checkOrRecord(key, body, omittedAfterCompaction),
                LlmRoutingProperties.CapabilityTier.MID).text();
        assertThat(omittedAfterCompaction).isEmpty();
        assertThat(reinjected.length()).isEqualTo((int) (baselineChars / turns));

        // Façonnage par CapabilityTier : SMALL_LOCAL injecte strictement moins de contexte que MID.
        String smallCtx = ltm.durable("ops", "Analyser lag verrou", List.of(), false,
                null, LlmRoutingProperties.CapabilityTier.SMALL_LOCAL).text();
        String midCtx = ltm.durable("ops", "Analyser lag verrou", List.of(), false,
                null, LlmRoutingProperties.CapabilityTier.MID).text();
        assertThat(smallCtx.length()).isLessThan(midCtx.length());
    }

    private static int rankOf(List<EpisodicMemory.Match> matches, String expectedId) {
        for (int i = 0; i < matches.size(); i++) {
            if (expectedId.equals(matches.get(i).incident().incidentId())) {
                return i + 1;
            }
        }
        return -1;
    }

    private static double reciprocalRank(List<EpisodicMemory.Match> matches, String expectedId) {
        int rank = rankOf(matches, expectedId);
        return rank <= 0 ? 0.0 : 1.0 / rank;
    }

    /**
     * Modèle d'embeddings déterministe à 4 axes conceptuels (verrou DB, pool JDBC/paiement, lag Kafka,
     * TLS) pour mesurer le canal {@code VECTOR} sur des synonymes sans dépendance réseau.
     */
    private static final class ConceptEmbeddingModel implements EmbeddingModel {
        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            List<Embedding> out = new java.util.ArrayList<>();
            int idx = 0;
            for (String text : request.getInstructions()) {
                out.add(new Embedding(vectorize(text), idx++));
            }
            return new EmbeddingResponse(out);
        }

        @Override
        public float[] embed(Document document) {
            return vectorize(document == null ? "" : document.getText());
        }

        private static float[] vectorize(String text) {
            String low = text == null ? "" : text.toLowerCase(Locale.ROOT);
            float lock = containsAny(low, "verrou", "lock", "contention", "bloquant", "bloque", "orders") ? 1.0f : 0.0f;
            float pool = containsAny(low, "jdbc", "pool", "socket", "connexion", "paiement", "payment") ? 1.0f : 0.0f;
            float lag = containsAny(low, "kafka", "lag", "billing", "inventory", "partition") ? 1.0f : 0.0f;
            float tls = containsAny(low, "tls", "certificat", "handshake", "acme") ? 1.0f : 0.0f;
            return new float[] { lock, pool, lag, tls };
        }

        private static boolean containsAny(String text, String... terms) {
            for (String term : terms) {
                if (text.contains(term)) return true;
            }
            return false;
        }
    }
}
