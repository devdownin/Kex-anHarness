// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.requirement;

import java.time.Duration;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Lecture de Prometheus pour les ENF {@code data_source: prometheus} des contrats approuvés. Éteinte
 * par défaut ; en lecture seule, elle n'écrit rien chez Prometheus.
 *
 * @param url            le serveur, sans {@code /api/v1}
 * @param token          bearer facultatif, pour un Prometheus derrière un mandataire authentifié
 * @param environment    l'environnement que ce Prometheus observe ({@code prod}) : il décide quelles
 *                       ENF s'appliquent. Obligatoire, jamais deviné
 * @param componentLabel le label dont la valeur est le {@code component_id}. {@code job} par défaut :
 *                       c'est le seul que Prometheus pose toujours, et il se nomme dans sa configuration
 * @param labels         labels ajoutés à toutes les requêtes ({@code env: prod}), quand un même
 *                       Prometheus collecte plusieurs environnements
 * @param components     pour un composant qui ne suit pas la règle, les labels qui le désignent, à la
 *                       place de {@code componentLabel}
 */
@ConfigurationProperties("kex.agent.argos.prometheus")
public record PrometheusProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("http://localhost:9090") String url,
        @DefaultValue("") String token,
        @DefaultValue("") String environment,
        @DefaultValue("job") String componentLabel,
        Map<String, String> labels,
        Map<String, Map<String, String>> components,
        @DefaultValue("10s") Duration timeout,
        @DefaultValue("1m") Duration interval) {

    private static final Pattern LABEL = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]*");

    public PrometheusProperties {
        labels = labels == null ? Map.of() : Map.copyOf(labels);
        components = components == null ? Map.of() : Map.copyOf(components);
        requireLabel(componentLabel);
        labels.keySet().forEach(PrometheusProperties::requireLabel);
        components.forEach((component, matchers) -> {
            if (matchers.isEmpty()) {
                // Sans label, la requête mesurerait tous les composants à la fois.
                throw new IllegalArgumentException("kex.agent.argos.prometheus.components." + component
                        + " : au moins un label est nécessaire pour désigner ce composant");
            }
            matchers.keySet().forEach(PrometheusProperties::requireLabel);
        });
    }

    private static void requireLabel(String name) {
        if (name == null || !LABEL.matcher(name).matches()) {
            throw new IllegalArgumentException("kex.agent.argos.prometheus : « " + name + " » n'est pas un nom de label");
        }
    }
}
