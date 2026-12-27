// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.SkillScope;
import com.kex.agent.tools.ToolOutputScrubber;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class RagFeedbackExporterTest {

    private static final Instant NOW = Instant.parse("2026-12-27T15:00:00Z");
    private static final Clock FIXED = Clock.fixed(NOW, ZoneOffset.UTC);

    @TempDir
    Path tempDir;

    @Test
    void exporte_un_postmortem_avec_component_id_explicite_et_masque_les_secrets() throws Exception {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        RagFeedbackExporter exporter = new RagFeedbackExporter(
                tempDir, true, true, true, new ToolOutputScrubber(), FIXED, meters);

        IncidentRecord incident = new IncidentRecord(
                "INC-20261227-a1b2c3",
                "equipe-orders",
                "INV-20261227-a1b2c3",
                NOW,
                "KafkaConsumerLagHigh",
                Map.of("service", "order-service", "topic", "orders-events"),
                "Lag 85000 sur orders-events, contact ops@acme.example",
                "Verrou long sur public.orders, password=SuperSecretPassword123!",
                List.of("kex_consumer_lag", "db.get_active_locks"),
                "RB-PG-LOCK-01",
                "Session 4821 terminée avec token Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ0ZXN0In0.signature123456",
                "alice");

        var exported = exporter.exportIncident(incident).orElseThrow();

        assertThat(exported.docType()).isEqualTo("POSTMORTEM");
        assertThat(exported.componentId()).isEqualTo("order-service");
        assertThat(exported.relativePath()).isEqualTo("postmortems/order-service/INC-20261227-a1b2c3.md");
        assertThat(exported.path()).exists();

        String content = Files.readString(exported.path());
        assertThat(content)
                .startsWith("---\n")
                .contains("argos_schema: \"argos-rag-doc/v1\"")
                .contains("argos_component_id: \"order-service\"")
                .contains("argos_owner: \"equipe-orders\"")
                .contains("argos_doc_type: \"POSTMORTEM\"")
                .contains("argos_source_file: \"postmortems/order-service/INC-20261227-a1b2c3.md\"")
                .contains("# Post-mortem INC-20261227-a1b2c3 — KafkaConsumerLagHigh")
                .contains("`kex_consumer_lag`")
                .contains("Validée par** : alice")
                .doesNotContain("SuperSecretPassword123!")
                .doesNotContain("ops@acme.example")
                .doesNotContain("eyJhbGciOiJIUzI1NiJ9")
                .contains("[MASQUÉ:");

        assertThat(meters.counter("kex.argos.rag.feedback.exports",
                "doc_type", "POSTMORTEM", "outcome", "exported").count()).isEqualTo(1.0);
    }

    @Test
    void ne_devine_jamais_component_id_quand_absent_du_perimetre() throws Exception {
        RagFeedbackExporter exporter = new RagFeedbackExporter(
                tempDir, true, true, true, new ToolOutputScrubber(), FIXED, null);

        IncidentRecord incident = new IncidentRecord(
                "INC-20261227-unscoped",
                "equipe-orders",
                "INV-20261227-unscoped",
                NOW,
                "GenericAlert",
                Map.of("topic", "orders-events"),
                "Symptôme",
                "Cause",
                List.of(),
                null,
                "Résolu",
                "alice");

        var exported = exporter.exportIncident(incident).orElseThrow();
        assertThat(exported.componentId()).isNull();
        assertThat(exported.relativePath()).isEqualTo("postmortems/_unscoped/INC-20261227-unscoped.md");

        String content = Files.readString(exported.path());
        assertThat(content)
                .contains("argos_schema: \"argos-rag-doc/v1\"")
                .contains("argos_doc_type: \"POSTMORTEM\"")
                .doesNotContain("argos_component_id:");
    }

    @Test
    void exporte_uniquement_les_runbooks_approuves_et_supprime_au_retrait() throws Exception {
        RagFeedbackExporter exporter = new RagFeedbackExporter(
                tempDir, true, true, true, new ToolOutputScrubber(), FIXED, null);

        LearningEntry pending = new LearningEntry("sk-pending", "equipe-orders", "SKILL", "Brouillon",
                "1. Vérifier lag", "preuve", "conv-1", NOW, "PENDING", null, null, null,
                null, SkillScope.DOMAIN, List.of("lag"), List.of());
        LearningEntry rejected = pending.reviewed("REJECTED", "admin", NOW, "insuffisant");
        LearningEntry approved = new LearningEntry("sk-approved-01", "equipe-orders", "SKILL",
                "Procédure lag Kafka", "1. Appeler `kex_consumer_lag`.\n2. Vérifier le consumer.",
                "Validé sur INC-001", "conv-1", NOW, "APPROVED", "admin", NOW, "ok",
                null, SkillScope.DOMAIN, List.of("lag", "orders"), List.of());

        assertThat(exporter.exportRunbook(pending)).isEmpty();
        assertThat(exporter.exportRunbook(rejected)).isEmpty();

        var exported = exporter.exportRunbook(approved).orElseThrow();
        assertThat(exported.docType()).isEqualTo("RUNBOOK");
        assertThat(exported.relativePath()).isEqualTo("runbooks/sk-approved-01.md");
        String content = Files.readString(exported.path());
        assertThat(content)
                .contains("argos_schema: \"argos-rag-doc/v1\"")
                .contains("argos_doc_type: \"RUNBOOK\"")
                .contains("argos_owner: \"equipe-orders\"")
                .contains("# Runbook : Procédure lag Kafka")
                .contains("Appeler `kex_consumer_lag`")
                .contains("`lag`, `orders`");

        assertThat(exporter.removeRunbook("sk-approved-01")).isTrue();
        assertThat(exported.path()).doesNotExist();
        assertThat(exporter.removeRunbook("sk-approved-01")).isFalse();
    }

    @Test
    void reconcile_exporte_et_nettoie_les_fichiers_obsoletes() throws Exception {
        RagFeedbackExporter exporter = new RagFeedbackExporter(
                tempDir, true, true, true, new ToolOutputScrubber(), FIXED, null);

        Path stalePostmortem = tempDir.resolve("postmortems/legacy/INC-OLD.md");
        Path staleRunbook = tempDir.resolve("runbooks/sk-retired.md");
        Files.createDirectories(stalePostmortem.getParent());
        Files.createDirectories(staleRunbook.getParent());
        Files.writeString(stalePostmortem, "obsolete");
        Files.writeString(staleRunbook, "obsolete");

        IncidentRecord active = new IncidentRecord("INC-NEW", "equipe-orders", "INV-NEW", NOW,
                "LagHigh", Map.of("component_id", "orders-api"), "symp", "cause", List.of("kex_consumer_lag"),
                null, "ok", "alice");
        LearningEntry activeSkill = new LearningEntry("sk-active", "equipe-orders", "SKILL",
                "Runbook actif", "Étapes vérifiées", "INC-NEW", "c1", NOW, "APPROVED", "admin", NOW, "ok",
                null, SkillScope.DOMAIN, List.of("orders"), List.of());

        RagFeedbackExporter.ReconcileReport report = exporter.reconcile(List.of(active), List.of(activeSkill));

        assertThat(report.postmortemsExported()).isEqualTo(1);
        assertThat(report.runbooksExported()).isEqualTo(1);
        assertThat(report.prunedFiles()).isEqualTo(2);
        assertThat(stalePostmortem).doesNotExist();
        assertThat(staleRunbook).doesNotExist();
        assertThat(tempDir.resolve("postmortems/orders-api/INC-NEW.md")).exists();
        assertThat(tempDir.resolve("runbooks/sk-active.md")).exists();

        RagFeedbackExporter.Status status = exporter.status();
        assertThat(status.enabled()).isTrue();
        assertThat(status.postmortemFiles()).isEqualTo(1);
        assertThat(status.runbookFiles()).isEqualTo(1);
    }

    @Test
    void neutralise_les_tentatives_de_traversee_de_chemin() {
        RagFeedbackExporter exporter = new RagFeedbackExporter(
                tempDir, true, true, true, new ToolOutputScrubber(), FIXED, null);

        IncidentRecord malicious = new IncidentRecord("../evil", "equipe-orders", "INV-1", NOW,
                "Alert", Map.of("service", "../../etc"), "symp", "cause", List.of(), null, "ok", null);
        var exported = exporter.exportIncident(malicious).orElseThrow();
        assertThat(exported.path().toAbsolutePath().normalize()).startsWith(tempDir.toAbsolutePath().normalize());
    }
}
