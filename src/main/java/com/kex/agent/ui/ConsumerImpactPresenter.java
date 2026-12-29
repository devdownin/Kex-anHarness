// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import static com.kex.agent.ui.A2ui.basic;
import static com.kex.agent.ui.A2ui.kex;
import static com.kex.agent.ui.A2ui.path;
import static com.kex.agent.ui.ToolResultFields.instant;
import static com.kex.agent.ui.ToolResultFields.measured;
import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * Un groupe et un topic vus sous quatre angles : le retard se résorbe-t-il ({@code kex_consumer_lag_trend}),
 * quand sera-t-il rattrapé ({@code kex_catch_up_estimate}), le groupe a-t-il avancé depuis une action
 * ({@code kex_consumer_progress}), combien d'objets métier attendent ({@code kex_pending_business_keys}).
 *
 * <p>Une seule classe : même en-tête, mêmes mesures en ligne, et l'outil se reconnaît à un champ que lui
 * seul rend.
 */
@Component
public class ConsumerImpactPresenter implements SurfacePresenter {

    static final String TREND = "kex_consumer_lag_trend";
    static final String CATCH_UP = "kex_catch_up_estimate";
    static final String PROGRESS = "kex_consumer_progress";
    static final String PENDING = "kex_pending_business_keys";

    /** Un groupe arrêté dont rien n'attend n'est pas en panne : IDLE reste neutre. */
    private static final Map<String, String> TONES = Map.of("CAUGHT_UP", "ok", "CATCHING_UP", "ok",
            "NOT_CATCHING_UP", "warning", "PROGRESSING", "ok", "STALLED", "danger");

    private static final Map<String, String> LABELS = Map.of("CAUGHT_UP", "RATTRAPÉ", "CATCHING_UP", "EN RATTRAPAGE",
            "NOT_CATCHING_UP", "NE RATTRAPE PAS", "NOT_ESTIMABLE", "NON ESTIMABLE", "PROGRESSING", "AVANCE",
            "IDLE", "RIEN À LIRE", "STALLED", "BLOQUÉ", "UNKNOWN", "INCONNU");

    @Override
    public String tool() {
        return TREND;
    }

    @Override
    public Set<String> tools() {
        return Set.of(TREND, CATCH_UP, PROGRESS, PENDING);
    }

    @Override
    public List<SurfaceAction> actions(String tool, JsonNode result, Map<String, Object> arguments) {
        return ExplorerViews.refresh(tool, arguments);
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        JsonNode data = result == null ? null : result.get("data");
        if (data == null || !data.isObject() || text(data, "groupId") == null) return Optional.empty();
        View view = new View();
        if (data.has("lagChange")) trend(view, data);
        else if (data.has("backlogRecords")) catchUp(view, data);
        else if (data.has("recordsConsumedSince")) progress(view, data);
        else if (data.has("distinctKeys")) pending(view, data, limits.maxRows());
        else return Optional.empty();

        Map<String, Object> model = new LinkedHashMap<>();
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children",
                List.of("header", "explanation", "measures", "facts", "coverage")));
        String topic = text(data, "topic");
        ExplorerViews.header(components, model, view.title,
                text(data, "groupId") + (topic == null ? "" : " sur " + topic), view.verdict, view.tone);
        components.add(basic("explanation", "Text", "text", path("/explanation")));
        components.add(basic("measures", "Row", "children", List.copyOf(view.measures.keySet())));
        components.addAll(view.components);
        components.add(basic("facts", "Text", "text", path("/facts"), "variant", "caption"));
        ExplorerViews.coverageBanner(components, model, result);
        model.put("explanation", view.explanation);
        model.put("facts", String.join(" · ", view.facts));
        model.putAll(view.measures);
        return Optional.of(new Presentation(components, model));
    }

    private static void trend(View view, JsonNode data) {
        view.title = "Tendance du retard";
        view.verdict = text(data, "verdict");
        view.tone = ConsumerLagPresenter.tone(view.verdict);
        Number change = number(data.path("lagChange").get("value"));
        // Le sens se lit sur la variation de l'outil ; sans elle, la vue ne conclut pas.
        view.explanation = change == null ? "Tendance non mesurée : il faut deux relevés complets du même groupe."
                : change.longValue() > 0 ? "Le retard augmente." : change.longValue() < 0 ? "Le retard diminue."
                : "Le retard est stable.";
        view.measure("current", "Retard actuel", measured(data.get("currentLag")), "messages");
        view.measure("previous", "Retard au relevé précédent", measured(data.get("previousLag")), "messages");
        view.measure("change", "Variation", measured(data.get("lagChange")), "messages");
        view.rates(data.get("producerRecordsPerSecond"), data.get("consumerRecordsPerSecond"));
        view.date("previousAt", "Relevé précédent", measured(data.get("previousAtMs")));
        if (text(data, "caveat") != null) view.facts.add(text(data, "caveat"));
    }

    private static void catchUp(View view, JsonNode data) {
        view.title = "Rattrapage du retard";
        view.judged(data);
        view.measure("backlog", "Retard", measured(data.get("backlogRecords")), "messages");
        view.rates(data.get("productionRate"), data.get("consumptionRate"));
        view.date("catchUpAt", "Rattrapé vers", instant(data.get("estimatedCatchUpAt")));
        view.facts.add("Projection à débits constants, pas une promesse");
        view.unmeasured(data);
    }

    private static void progress(View view, JsonNode data) {
        view.title = "Avancement d'un consommateur";
        view.judged(data);
        view.measure("consumed", "Messages validés depuis", measured(data.get("recordsConsumedSince")), "messages");
        view.measure("lagNow", "Retard restant", measured(data.get("lagNow")), "messages");
        view.date("baseline", "Relevé de référence", instant(data.get("baselineAt")));
        view.count(data, "partitionsAdvanced", "partition avancée", "partitions avancées");
        view.count(data, "partitionsStalled", "partition bloquée", "partitions bloquées");
        view.count(data, "partitionsIdle", "partition sans rien à lire", "partitions sans rien à lire");
        view.unmeasured(data);
    }

    private static void pending(View view, JsonNode data, int max) {
        view.title = "Objets métier en attente";
        boolean exhaustive = data.path("exhaustive").asBoolean(false);
        // Un comptage interrompu est un minimum : l'afficher seul le ferait passer pour le total.
        view.verdict = exhaustive ? "COMPTAGE COMPLET" : "AU MOINS";
        view.tone = exhaustive ? "info" : "warning";
        view.explanation = exhaustive ? "" : "Tout n'a pas été lu : le nombre d'objets est un minimum.";
        view.measure("keys", exhaustive ? "Objets distincts" : "Objets distincts, au moins",
                measured(data.get("distinctKeys")), "");
        view.measure("pending", "Messages en attente", measured(data.get("pendingRecords")), "messages");
        view.date("oldest", "Plus ancien en attente", instant(data.get("oldestPendingAt")));
        view.facts.add("Clé lue : " + textOr(data, "keyField", "clé Kafka du message"));
        List<String> samples = new ArrayList<>();
        data.path("sampleKeys").forEach(key -> { if (key.isTextual()) samples.add(key.textValue()); });
        if (!samples.isEmpty()) {
            view.facts.add("Exemples : " + String.join(", ", samples.subList(0, Math.min(max, samples.size()))));
        }
        view.count(data, "keysUnreadable", "message sans clé lisible", "messages sans clé lisible");
        view.unmeasured(data);
    }

    /** Ce qu'un des quatre outils remplit. */
    private static final class View {
        private String title;
        private String verdict;
        private String tone = "unknown";
        private String explanation = "";
        private final Map<String, Object> measures = new LinkedHashMap<>();
        private final List<Map<String, Object>> components = new ArrayList<>();
        private final List<String> facts = new ArrayList<>();

        void judged(JsonNode data) {
            String judged = text(data, "verdict");
            verdict = judged == null ? "INCONNU" : LABELS.getOrDefault(judged, judged);
            tone = judged == null ? "unknown" : "IDLE".equals(judged) ? "info" : TONES.getOrDefault(judged, "unknown");
            explanation = textOr(data, "explanation", "");
        }

        void measure(String id, String label, Map<String, Object> value, String unit) {
            measures.put(id, value);
            components.add(unit.isEmpty() ? kex(id, "MeasuredValue", "label", label, "value", path("/" + id))
                    : kex(id, "MeasuredValue", "label", label, "value", path("/" + id), "unit", unit));
        }

        void date(String id, String label, Map<String, Object> value) {
            measures.put(id, value);
            components.add(kex(id, "MeasuredValue", "label", label, "value", path("/" + id), "format", "timestamp"));
        }

        void rates(JsonNode production, JsonNode consumption) {
            measure("produced", "Production", measured(production), "msg/s");
            measure("read", "Consommation", measured(consumption), "msg/s");
        }

        void count(JsonNode data, String field, String one, String many) {
            Number count = number(data.get(field));
            if (count != null && count.longValue() > 0) facts.add(count + " " + (count.longValue() > 1 ? many : one));
        }

        void unmeasured(JsonNode data) {
            int count = data.path("partitionsUnmeasured").size();
            if (count > 0) facts.add(count + (count > 1 ? " partitions non mesurées" : " partition non mesurée"));
        }
    }
}
