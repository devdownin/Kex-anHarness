// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.SurfaceComposer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Choisit le présentateur de l'outil et emballe sa vue en messages A2UI 1.0.
 *
 * <p>Le bean n'existe que sous {@code kex.ui.a2ui.enabled=true} : éteint, l'agent ne compose rien et
 * le flux ne porte aucun événement {@code surface}.
 */
@Component
@ConditionalOnProperty(prefix = "kex.ui.a2ui", name = "enabled", havingValue = "true")
public class A2uiSurfaceComposer implements SurfaceComposer {

    /**
     * Au-delà, le résultat n'est pas relu : une vue n'a pas à coûter plus cher que la réponse. Un
     * résultat stocké par le harnais (trop long pour le contexte) n'est de toute façon plus du JSON.
     */
    static final int MAX_RESULT_CHARACTERS = 2_000_000;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Map<String, SurfacePresenter> presenters;
    private final A2uiProperties properties;

    public A2uiSurfaceComposer(List<SurfacePresenter> presenters, A2uiProperties properties) {
        this.presenters = presenters.stream()
                .collect(Collectors.toUnmodifiableMap(SurfacePresenter::tool, Function.identity()));
        this.properties = properties;
    }

    @Override
    public Optional<AgentEvent.Surface> compose(String tool, String result) {
        SurfacePresenter presenter = tool == null ? null : presenters.get(tool);
        if (presenter == null || result == null || result.isBlank() || result.length() > MAX_RESULT_CHARACTERS) {
            return Optional.empty();
        }
        JsonNode root;
        try {
            root = JSON.readTree(result);
        }
        catch (Exception ex) {
            // Un texte libre n'a pas de forme à reconnaître : pas de vue plutôt qu'une vue devinée.
            return Optional.empty();
        }
        if (root == null || !root.isObject()) {
            return Optional.empty();
        }
        String surfaceId = "kex_" + UUID.randomUUID().toString().replace("-", "");
        return presenter.present(root, properties).map(view -> new AgentEvent.Surface(tool, surfaceId,
                List.of(A2ui.createSurface(surfaceId, view.components(), view.dataModel()))));
    }
}
