// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.web;

import java.util.Locale;

import com.kex.agent.config.LlmRoutingProperties;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * {@code POST /api/agent/chat/feedback} : une réponse du chat jugée utile ou non.
 *
 * <p>Un compteur, pas un registre : ni la question, ni la réponse, ni l'auteur de l'avis ne sont reçus.
 * C'est assez pour comparer deux modèles, et rien n'est à purger.
 */
@RestController
@RequestMapping("/api/agent/chat")
class ChatFeedbackController {

    static final String METRIC = "kex.agent.answers.feedback";

    enum Rating { HELPFUL, UNHELPFUL }

    enum Reason { WRONG_FIGURES, INCOMPLETE, OFF_TOPIC, TOO_LONG, OTHER }

    /** @param endpoint la destination du routeur qui a répondu, {@code null} sans routeur */
    record FeedbackRequest(@NotNull Rating rating, Reason reason, @Size(max = 128) String endpoint) { }

    private final MeterRegistry meters;
    private final ObjectProvider<LlmRoutingProperties> routing;

    ChatFeedbackController(MeterRegistry meters, ObjectProvider<LlmRoutingProperties> routing) {
        this.meters = meters;
        this.routing = routing;
    }

    @PostMapping("/feedback")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void record(@Valid @RequestBody FeedbackRequest request) {
        if (request.rating() == Rating.HELPFUL && request.reason() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Un motif n'accompagne qu'un avis « pas utile »");
        }
        meters.counter(METRIC, "rating", tag(request.rating()),
                "reason", request.reason() == null ? "none" : tag(request.reason()),
                "endpoint", knownEndpoint(request.endpoint())).increment();
    }

    /**
     * Le nom vient du navigateur : repris tel quel, il créerait une série Prometheus par valeur envoyée.
     * Seule une destination déclarée devient une étiquette.
     */
    private String knownEndpoint(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) return "default";
        LlmRoutingProperties properties = routing.getIfAvailable();
        return properties != null && properties.endpoints().containsKey(endpoint) ? endpoint : "unknown";
    }

    private static String tag(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
