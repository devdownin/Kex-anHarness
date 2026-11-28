// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.kex.agent.knowledge.KnowledgeSource;
import com.kex.agent.workspace.WorkspaceResultContract;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import reactor.core.publisher.Sinks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Évaluations déterministes de qualité de restitution LLM : vérifie sans appel payant que
 * l'ordre des événements d'outil en flux, l'ancrage des chiffres dans les preuves, le décodage
 * structuré tolérant aux clôtures Markdown et le contrat de présentation utilisateur restent
 * conformes aux invariants du projet.
 */
class RestitutionQualityEvalTest {

    @Test
    void un_appel_d_outil_en_flux_emet_son_debut_avant_son_resultat() {
        Sinks.Many<AgentEvent> sink = Sinks.many().unicast().onBackpressureBuffer();
        var recorder = new ToolCallRecorder(sink);
        var context = new ToolContext(Map.of(ToolCallRecorder.CONTEXT_KEY, recorder));

        String result = ToolCallRecorder.timed(context, "kex_consumer_lag", () -> "{\"lag\":4200}");
        sink.tryEmitComplete();

        assertThat(result).isEqualTo("{\"lag\":4200}");
        List<AgentEvent> emitted = sink.asFlux().collectList().block();
        assertThat(emitted).hasSize(2);
        assertThat(emitted.get(0)).isEqualTo(new AgentEvent.ToolStart("kex_consumer_lag"));
        assertThat(emitted.get(1)).isInstanceOfSatisfying(AgentEvent.ToolCall.class, call -> {
            assertThat(call.tool()).isEqualTo("kex_consumer_lag");
            assertThat(call.failed()).isFalse();
            assertThat(call.result()).contains("\"lag\":4200");
        });
    }

    @Test
    void un_echec_d_outil_en_flux_emet_debut_puis_echec_sans_fausse_preuve() {
        Sinks.Many<AgentEvent> sink = Sinks.many().unicast().onBackpressureBuffer();
        var recorder = new ToolCallRecorder(sink);
        var context = new ToolContext(Map.of(ToolCallRecorder.CONTEXT_KEY, recorder));

        assertThatThrownBy(() -> ToolCallRecorder.timed(context, "kex_consumer_lag", () -> {
            throw new IllegalStateException("broker unreachable");
        })).isInstanceOf(IllegalStateException.class);
        sink.tryEmitComplete();

        List<AgentEvent> emitted = sink.asFlux().collectList().block();
        assertThat(emitted).hasSize(2);
        assertThat(emitted.get(0)).isEqualTo(new AgentEvent.ToolStart("kex_consumer_lag"));
        assertThat(emitted.get(1)).isInstanceOfSatisfying(AgentEvent.ToolCall.class, call -> {
            assertThat(call.failed()).isTrue();
            assertThat(call.result()).isNull();
        });
    }

    @Test
    void la_restitution_en_tableau_markdown_est_verifiee_par_rapport_aux_outils_et_sources() {
        String markdownTable = """
                | Topic | Consumer group | Retard |
                | --- | --- | ---: |
                | orders | order-consumer | 12 450 |
                | payments | payment-consumer | 3 210 |
                """;
        var okCall = new AgentEvent.ToolCall("kex_consumer_lag", 35, false,
                "2026-11-28T10:00:00Z", "{\"orders\":12450,\"payments\":3210}");
        var partialCall = new AgentEvent.ToolCall("kex_consumer_lag", 35, false,
                "2026-11-28T10:00:00Z", "{\"orders\":12450}");

        assertThat(AnswerEvidence.check(markdownTable, "Lag ?", List.of(okCall)).status())
                .isEqualTo(AnswerEvidence.Status.GROUNDED);

        var partial = AnswerEvidence.check(markdownTable, "Lag ?", List.of(partialCall));
        assertThat(partial.status()).isEqualTo(AnswerEvidence.Status.UNSUPPORTED);
        assertThat(partial.unsupported()).containsExactly("3 210");
    }

    @Test
    void une_mesure_absente_ou_non_verifiable_n_est_jamais_traitee_comme_zero_ni_accusee_a_tort() {
        var absentPayload = new AgentEvent.ToolCall("kex_consumer_lag", 20, false,
                "2026-11-28T10:00:00Z", "{\"topic\":\"orders\",\"lag\":{\"measured\":false}}");
        var fabricated = AnswerEvidence.check("Le retard mesuré est de 1 500 messages.", "Lag ?",
                List.of(absentPayload));
        assertThat(fabricated.status()).isEqualTo(AnswerEvidence.Status.UNSUPPORTED);
        assertThat(fabricated.unsupported()).containsExactly("1 500");

        var unreadable = new AgentEvent.ToolCall("kex_consumer_lag", 20, false,
                "2026-11-28T10:00:00Z", null);
        var uncertain = AnswerEvidence.check("Le retard mesuré est de 1 500 messages.", "Lag ?",
                List.of(unreadable));
        assertThat(uncertain.status()).isEqualTo(AnswerEvidence.Status.UNVERIFIABLE);
    }

    @Test
    void la_sortie_structuree_nettoie_les_clotures_markdown_et_refuse_les_reponses_vides() {
        var converter = new JsonSchemaOutputConverter(Map.of(
                "type", "object",
                "required", List.of("status"),
                "properties", Map.of("status", Map.of("type", "string"))));

        Map<String, Object> parsed = converter.convert("```json\n{\"status\":\"UNKNOWN\"}\n```");
        assertThat(parsed).containsEntry("status", "UNKNOWN");

        assertThatThrownBy(() -> converter.convert("   "))
                .isInstanceOf(StructuredOutputException.class);
        assertThatThrownBy(() -> converter.convert("texte libre sans objet json"))
                .isInstanceOf(StructuredOutputException.class);
    }

    @Test
    void le_contrat_de_presentation_utilisateur_detecte_source_manquante_et_valide_les_preuves_fraiches() {
        Instant now = Instant.parse("2026-11-28T10:00:00Z");
        var freshSource = new KnowledgeSource("s1", "Runbook Kafka", "2026-11-28T09:50:00Z",
                "2026-11-29T00:00:00Z", "Seuil alerte : 10 000 messages");
        var tool = new AgentEvent.ToolCall("kex_consumer_lag", 14, false,
                "2026-11-28T09:59:00Z", "{\"lag\":12450}");

        String validJson = """
                {
                  "kind": "result",
                  "observations": "Retard de 12 450 messages sur orders [source:s1].",
                  "uncertainties": "Aucune mesure sur la DLQ.",
                  "nextAction": "Vérifier l'état des consommateurs.",
                  "findings": [{"text": "Lag élevé", "sourceIds": ["s1"], "toolNames": ["kex_consumer_lag"], "evidenceType": "OBSERVATION"}]
                }
                """;
        var valid = WorkspaceResultContract.validate(validJson, List.of(freshSource), List.of(tool),
                now, name -> true);
        assertThat(valid.text()).isNotNull();
        assertThat(valid.warnings()).isEmpty();

        String staleOrMissing = """
                {
                  "kind": "result",
                  "observations": "Tout semble sain [source:inconnue].",
                  "uncertainties": "Période non précisée.",
                  "nextAction": "Aucune.",
                  "findings": [{"text": "Sain", "sourceIds": ["inconnue"], "evidenceType": "OBSERVATION"}]
                }
                """;
        var invalid = WorkspaceResultContract.validate(staleOrMissing, List.of(freshSource), List.of(),
                now, name -> true);
        assertThat(invalid.warnings()).isNotEmpty();
    }
}
