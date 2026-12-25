// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.security.Principal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.config.ActorIdentity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AlertWebhookControllerTest {

    @TempDir Path directory;

    InvestigationEngine engine;
    final List<String> runs = new ArrayList<>();

    AlertWebhookController controller(boolean autoRun, boolean withRunner, List<String> ignoredLabels, int maxAlerts) {
        engine = new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), directory),
                new HypothesisEngine(0.85), tenant -> InvestigationBudget.DEFAULT, Set.of(), Clock.systemUTC());
        InvestigationRunner runner = withRunner ? new InvestigationRunner(engine, (owner, conversation, prompt, tools) -> {
            runs.add(owner);
            return new InvestigationRunner.Answer("{}", List.of(), 0);
        }, new ToolNaming(Set.of(), SreToolMapping.KAFKA_EXPLORER), Set.of(), Map.of(), 1, Clock.systemUTC()) : null;
        @SuppressWarnings("unchecked")
        ObjectProvider<InvestigationRunner> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(runner);
        return new AlertWebhookController(new AlertIntake(engine, provider, Runnable::run),
                new AlertIngestionProperties(true, "alertmanager", autoRun, java.time.Duration.ofHours(6), maxAlerts, ignoredLabels));
    }

    AlertWebhookController controller() {
        return controller(false, false, List.of(), 50);
    }

    static Principal alertmanager() {
        return new UsernamePasswordAuthenticationToken("alertmanager", "n/a", List.of());
    }

    static AlertWebhookController.Alert alert(String status, Map<String, String> labels) {
        return new AlertWebhookController.Alert(status, labels, Map.of("summary", "Lag élevé"),
                "2026-12-15T07:45:00Z", null, "http://prometheus/graph", "fp-" + labels.hashCode());
    }

    static AlertWebhookController.Payload payload(AlertWebhookController.Alert... alerts) {
        return new AlertWebhookController.Payload("4", "firing", "kex", "http://alertmanager:9093", 0,
                java.util.Arrays.asList(alerts));
    }

    static final Map<String, String> LAG = Map.of("alertname", "KafkaConsumerLag", "topic", "orders-events",
            "consumergroup", "billing", "severity", "critical");

    @Test
    void une_alerte_active_ouvre_une_investigation_et_son_renvoi_est_un_doublon() {
        var controller = controller();

        var first = controller.receive(alertmanager(), payload(alert("firing", LAG)));
        var again = controller.receive(alertmanager(), payload(alert("firing", LAG)));

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        var opened = first.getBody().results().getFirst();
        assertThat(opened.outcome()).isEqualTo(AlertWebhookController.Outcome.OPENED);
        assertThat(opened.runStarted()).isFalse();
        var duplicate = again.getBody().results().getFirst();
        assertThat(duplicate.outcome()).isEqualTo(AlertWebhookController.Outcome.DUPLICATE);
        assertThat(duplicate.investigation()).isEqualTo(opened.investigation());

        String tenant = ActorIdentity.tenantOf(alertmanager());
        Investigation investigation = engine.resume(tenant, opened.investigation()).orElseThrow();
        assertThat(investigation.alert()).containsEntry("alert_name", "KafkaConsumerLag")
                .containsEntry("source", "alertmanager").containsEntry("fingerprint", opened.fingerprint())
                .containsEntry("external_url", "http://alertmanager:9093");
        // Le nom d'alerte n'est pas un label de périmètre : il est déjà dans la clé.
        assertThat(investigation.dedupKey()).isEqualTo(InvestigationEngine.dedupKey(tenant, "alertmanager",
                "KafkaConsumerLag", Map.of("topic", "orders-events", "consumergroup", "billing", "severity", "critical")));
    }

    @Test
    void un_label_ignore_ne_fait_pas_ouvrir_une_investigation_par_replique() {
        var controller = controller(false, false, List.of("replica"), 50);
        var a = new java.util.HashMap<>(LAG);
        a.put("replica", "prometheus-0");
        var b = new java.util.HashMap<>(LAG);
        b.put("replica", "prometheus-1");

        var results = controller.receive(alertmanager(), payload(alert("firing", a), alert("firing", b)))
                .getBody().results();

        assertThat(results).extracting(AlertWebhookController.Result::outcome)
                .containsExactly(AlertWebhookController.Outcome.OPENED, AlertWebhookController.Outcome.DUPLICATE);
    }

    @Test
    void une_alerte_resolue_avant_le_triage_annule_l_investigation_recue() {
        var controller = controller();
        String id = controller.receive(alertmanager(), payload(alert("firing", LAG))).getBody().results().getFirst()
                .investigation();

        var resolved = controller.receive(alertmanager(), payload(alert("resolved", LAG))).getBody().results().getFirst();

        assertThat(resolved.outcome()).isEqualTo(AlertWebhookController.Outcome.CANCELLED);
        assertThat(resolved.investigation()).isEqualTo(id);
        Investigation cancelled = engine.resume(ActorIdentity.tenantOf(alertmanager()), id).orElseThrow();
        assertThat(cancelled.state()).isEqualTo(InvestigationState.CANCELLED);
        assertThat(cancelled.events().getLast().reason()).isEqualTo("Alerte résolue par alertmanager avant le triage");
        // Plus rien d'ouvert : une seconde résolution n'a rien à faire.
        assertThat(controller.receive(alertmanager(), payload(alert("resolved", LAG))).getBody().results().getFirst()
                .outcome()).isEqualTo(AlertWebhookController.Outcome.IGNORED);
    }

    @Test
    void une_alerte_resolue_pendant_l_investigation_la_laisse_a_l_operateur() {
        var controller = controller();
        String id = controller.receive(alertmanager(), payload(alert("firing", LAG))).getBody().results().getFirst()
                .investigation();
        String tenant = ActorIdentity.tenantOf(alertmanager());
        engine.triage(tenant, id);

        var resolved = controller.receive(alertmanager(), payload(alert("resolved", LAG))).getBody().results().getFirst();

        assertThat(resolved.outcome()).isEqualTo(AlertWebhookController.Outcome.KEPT);
        assertThat(resolved.reason()).contains("TRIAGED");
        assertThat(engine.resume(tenant, id).orElseThrow().state()).isEqualTo(InvestigationState.TRIAGED);
    }

    @Test
    void une_alerte_illisible_est_ecartee_sans_faire_refuser_ses_voisines() {
        var controller = controller();

        var receipt = controller.receive(alertmanager(), payload(alert("firing", Map.of("topic", "t")),
                alert("pending", LAG), null, alert("firing", LAG))).getBody();

        assertThat(receipt.received()).isEqualTo(4);
        assertThat(receipt.results()).extracting(AlertWebhookController.Result::outcome).containsExactly(
                AlertWebhookController.Outcome.REJECTED, AlertWebhookController.Outcome.REJECTED,
                AlertWebhookController.Outcome.REJECTED, AlertWebhookController.Outcome.OPENED);
        assertThat(receipt.results()).extracting(AlertWebhookController.Result::reason)
                .containsExactly("Label alertname absent", "Statut inconnu : pending", "Alerte vide", null);
    }

    @Test
    void un_lot_trop_grand_est_refuse_en_entier_pour_etre_rejoue() {
        var controller = controller(false, false, List.of(), 1);

        var refused = controller.receive(alertmanager(), payload(alert("firing", LAG), alert("firing", LAG)));

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
        assertThat(refused.getBody().results().getFirst().reason()).contains("max-alerts");
        assertThat(engine.list(ActorIdentity.tenantOf(alertmanager()))).isEmpty();
    }

    @Test
    void un_corps_qui_n_est_pas_un_webhook_v4_est_refuse() {
        var controller = controller();

        assertThatThrownBy(() -> controller.receive(alertmanager(),
                new AlertWebhookController.Payload("4", null, null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("alerts");
        assertThatThrownBy(() -> controller.receive(alertmanager(),
                new AlertWebhookController.Payload("3", null, null, null, null, List.of())))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("version 4");
        assertThat(controller.invalid(new IllegalArgumentException("x")).getStatus()).isEqualTo(400);
    }

    @Test
    void la_troncature_annoncee_par_alertmanager_est_rendue() {
        var controller = controller();

        var receipt = controller.receive(alertmanager(), new AlertWebhookController.Payload("4", "firing", "kex", null, 3,
                List.of(alert("firing", LAG)))).getBody();

        assertThat(receipt.truncatedBySender()).isEqualTo(3);
    }

    @Test
    void le_lancement_automatique_ne_part_que_sur_une_investigation_nouvelle() {
        var controller = controller(true, true, List.of(), 50);

        var opened = controller.receive(alertmanager(), payload(alert("firing", LAG))).getBody().results().getFirst();
        int calls = runs.size();
        // La boucle a tourné et escaladé : l'investigation est close, le renvoi en ouvre une autre…
        var reopened = controller.receive(alertmanager(), payload(alert("firing", LAG))).getBody().results().getFirst();

        assertThat(opened.runStarted()).isTrue();
        assertThat(opened.reason()).isNull();
        assertThat(reopened.outcome()).isEqualTo(AlertWebhookController.Outcome.OPENED);
        assertThat(reopened.investigation()).isNotEqualTo(opened.investigation());
        // … sans relancer de boucle dans la fenêtre de garde : une alerte active coûterait une boucle par renvoi.
        assertThat(reopened.runStarted()).isFalse();
        assertThat(reopened.reason()).contains(opened.investigation()).contains("ESCALATED");
        assertThat(calls).isPositive();
        assertThat(runs).hasSize(calls).containsOnly(ActorIdentity.tenantOf(alertmanager()));
    }

    @Test
    void un_doublon_ne_relance_pas_la_boucle() {
        controller();
        List<Runnable> pending = new ArrayList<>();
        InvestigationRunner runner = new InvestigationRunner(engine, (owner, conversation, prompt, tools) ->
                new InvestigationRunner.Answer("{}", List.of(), 0),
                new ToolNaming(Set.of(), SreToolMapping.KAFKA_EXPLORER), Set.of(), Map.of(), 1, Clock.systemUTC());
        @SuppressWarnings("unchecked")
        ObjectProvider<InvestigationRunner> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(runner);
        var controller = new AlertWebhookController(new AlertIntake(engine, provider, pending::add), new AlertIngestionProperties(true, "alertmanager",
                true, java.time.Duration.ofHours(6), 50, null));

        controller.receive(alertmanager(), payload(alert("firing", LAG)));
        var duplicate = controller.receive(alertmanager(), payload(alert("firing", LAG))).getBody().results().getFirst();

        assertThat(duplicate.outcome()).isEqualTo(AlertWebhookController.Outcome.DUPLICATE);
        assertThat(duplicate.runStarted()).isFalse();
        assertThat(pending).hasSize(1);
    }

    @Test
    void sans_boucle_configuree_le_lancement_automatique_ne_part_pas() {
        var controller = controller(true, false, List.of(), 50);

        var opened = controller.receive(alertmanager(), payload(alert("firing", LAG))).getBody().results().getFirst();

        assertThat(opened.outcome()).isEqualTo(AlertWebhookController.Outcome.OPENED);
        assertThat(opened.runStarted()).isFalse();
        assertThat(opened.reason()).isEqualTo("aucune boucle d'investigation configurée");
    }

    @Test
    void une_boucle_qui_echoue_n_empeche_pas_la_reponse() {
        controller();
        InvestigationRunner failing = new InvestigationRunner(engine, (owner, conversation, prompt, tools) -> {
            throw new IllegalStateException("modèle indisponible");
        }, new ToolNaming(Set.of(), SreToolMapping.KAFKA_EXPLORER), Set.of(), Map.of(), 1, Clock.systemUTC());
        @SuppressWarnings("unchecked")
        ObjectProvider<InvestigationRunner> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(failing);
        var controller = new AlertWebhookController(new AlertIntake(engine, provider, Runnable::run),
                new AlertIngestionProperties(true, "alertmanager", true, java.time.Duration.ofHours(6), 50, null));

        var response = controller.receive(alertmanager(), payload(alert("firing", LAG)));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().results().getFirst().runStarted()).isTrue();
    }

    @Test
    void les_reglages_refusent_une_source_vide_ou_un_plafond_nul() {
        assertThatThrownBy(() -> new AlertIngestionProperties(true, " ", false, java.time.Duration.ZERO, 50, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AlertIngestionProperties(true, "am", false, java.time.Duration.ZERO, 0, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new AlertIngestionProperties(true, "am", false, java.time.Duration.ZERO, 1, null).ignoredLabels()).isEmpty();
    }
}
