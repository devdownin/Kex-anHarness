// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.SurfaceComposer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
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
     * Au-delà, le résultat n'est pas relu : une vue n'a pas à coûter plus cher que la réponse. La
     * limite du modèle ({@code max-result-characters}) ne joue pas ici : la vue lit le texte complet.
     */
    static final int MAX_RESULT_CHARACTERS = 2_000_000;

    /** Décimales exactes : lu en double, un montant à vingt chiffres s'afficherait arrondi. */
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    private final Map<String, SurfacePresenter> presenters;
    private final A2uiProperties properties;
    private final ObjectProvider<A2uiActions> actions;
    private final ExplorerLinks links;
    private final Clock clock;

    @Autowired
    public A2uiSurfaceComposer(List<SurfacePresenter> presenters, A2uiProperties properties,
                               ObjectProvider<A2uiActions> actions, ExplorerLinks links) {
        this(presenters, properties, actions, links, Clock.systemUTC());
    }

    A2uiSurfaceComposer(List<SurfacePresenter> presenters, A2uiProperties properties,
                        ObjectProvider<A2uiActions> actions, Clock clock) {
        this(presenters, properties, actions, new ExplorerLinks(new ExplorerUiProperties("")), clock);
    }

    A2uiSurfaceComposer(List<SurfacePresenter> presenters, A2uiProperties properties,
                        ObjectProvider<A2uiActions> actions, ExplorerLinks links, Clock clock) {
        this.presenters = presenters.stream()
                .flatMap(presenter -> presenter.tools().stream().map(tool -> Map.entry(tool, presenter)))
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
        this.properties = properties;
        this.actions = actions;
        this.links = links;
        this.clock = clock;
    }

    @Override
    public Optional<AgentEvent.Surface> compose(ToolOutcome outcome) {
        String tool = outcome == null ? null : outcome.tool();
        String result = outcome == null ? null : outcome.result();
        SurfacePresenter presenter = tool == null ? null : presenters.get(simpleName(tool));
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
        return presenter.present(root, properties).map(view -> {
            List<SurfaceAction> offered = offered(presenter, outcome, root);
            SurfacePresenter.Presentation shown = withFooter(view, offered,
                    links.href(simpleName(tool), root, arguments(outcome.input())).orElse(null));
            if (!offered.isEmpty()) actions.getObject().register(surfaceId, tool, outcome.owner(), offered);
            return new AgentEvent.Surface(tool, surfaceId,
                    List.of(A2ui.createSurface(surfaceId, shown.components(), shown.dataModel())));
        });
    }

    /**
     * Le nom que le serveur a déclaré. Un serveur ajouté dans la console préfixe ses outils du nom de sa
     * connexion ({@code explorer__kex_consumer_lag}) : sans ce repli, aucun d'eux n'avait de vue.
     */
    static String simpleName(String tool) {
        int separator = tool.indexOf("__");
        return separator < 0 ? tool : tool.substring(separator + 2);
    }

    private List<SurfaceAction> offered(SurfacePresenter presenter, ToolOutcome outcome, JsonNode result) {
        A2uiActions registry = actions.getIfAvailable();
        if (registry == null || outcome.owner() == null) return List.of();
        return registry.admissible(outcome.tool(), outcome.owner(),
                presenter.actions(simpleName(outcome.tool()), result, arguments(outcome.input())));
    }

    /**
     * Les arguments d'origine, s'ils sont un objet JSON. Autre chose (absent, illisible) : aucun
     * rafraîchissement, plutôt qu'un appel relancé avec des arguments devinés.
     */
    static Map<String, Object> arguments(String input) {
        if (input == null || input.isBlank()) return null;
        try {
            JsonNode node = JSON.readTree(input);
            return node != null && node.isObject() ? JSON.convertValue(node, ARGUMENTS) : null;
        }
        catch (Exception ex) {
            return null;
        }
    }

    private static final com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>> ARGUMENTS =
            new com.fasterxml.jackson.core.type.TypeReference<>() { };

    /**
     * Le pied de chaque vue : l'heure du relevé — une vue rafraîchie doit se distinguer de la
     * précédente — puis les boutons, du catalogue de base. Ajouté ici plutôt que par chaque
     * présentateur : une vue sans bouton reste exactement celle de son présentateur.
     */
    private SurfacePresenter.Presentation withFooter(SurfacePresenter.Presentation view, List<SurfaceAction> offered,
                                                     String explorerHref) {
        List<Map<String, Object>> components = new ArrayList<>();
        for (Map<String, Object> component : view.components()) {
            if ("root".equals(component.get("id")) && component.get("children") instanceof List<?> children) {
                Map<String, Object> root = new LinkedHashMap<>(component);
                List<Object> extended = new ArrayList<>(children);
                extended.add("footer");
                root.put("children", extended);
                components.add(root);
            }
            else {
                components.add(component);
            }
        }
        List<String> footer = new ArrayList<>(List.of("observed"));
        components.add(A2ui.kex("observed", "Freshness", "at", A2ui.path("/observedAt")));
        for (SurfaceAction action : offered) {
            String id = "action_" + action.name();
            footer.add(id);
            components.add(A2ui.basic(id, "Button", "child", id + "_label", "variant", "borderless",
                    "action", Map.of("event", Map.of("name", action.name(), "context", Map.of()))));
            components.add(A2ui.basic(id + "_label", "Text", "text", action.label()));
        }
        if (explorerHref != null) {
            footer.add("explorer");
            components.add(A2ui.kex("explorer", "ExternalLink", "text", "Ouvrir dans Explorer", "href", explorerHref));
        }
        components.add(A2ui.basic("footer", "Row", "children", footer, "align", "center"));
        Map<String, Object> model = new LinkedHashMap<>(view.dataModel());
        model.put("observedAt", clock.instant().toString());
        return new SurfacePresenter.Presentation(components, model);
    }
}
