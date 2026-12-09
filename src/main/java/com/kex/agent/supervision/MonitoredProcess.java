// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

/**
 * Un processus d'intégration à surveiller. Volontairement sans vocabulaire Kafka : le domaine
 * décrit ce qu'on surveille, les outils MCP décrivent comment on l'observe. {@code hint} est
 * transmis au modèle pour qu'il sache quels outils interroger pour ce processus précis.
 *
 * @param thresholds seuils propres à ce processus, {@code null} par défaut pour hériter des seuils
 *                   globaux de la politique en vigueur — voir {@link Thresholds#withOverrides}
 * @param links      où regarder ce processus de près, dans les autres applications — voir
 *                   {@link ProcessLink}. Jamais transmis au modèle : ce sont des adresses pour un humain
 * @param business   criticité, échéance et impact déclarés par le métier, {@code null} si rien n'est
 *                   déclaré — voir {@link BusinessContext}. Pas transmis au modèle non plus : il ne
 *                   doit pas durcir son diagnostic parce qu'un processus est déclaré critique
 * @param observation où l'observer, en champs typés — voir {@link ProcessObservation}. {@code null}
 *                    pour un processus déclaré avant ces champs : {@link #observed()} lit alors son hint
 */
public record MonitoredProcess(String id, String name, String description, String hint,
                               ThresholdOverrides thresholds, java.util.List<ProcessLink> links,
                               BusinessContext business, ProcessObservation observation) {

    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public MonitoredProcess {
        links = links == null ? java.util.List.of() : java.util.List.copyOf(links);
        observation = observation == null || observation.isEmpty() ? null : observation;
    }

    public MonitoredProcess(String id, String name, String description, String hint, ThresholdOverrides thresholds,
                            java.util.List<ProcessLink> links, BusinessContext business) {
        this(id, name, description, hint, thresholds, links, business, null);
    }

    /**
     * Ce qu'on sait de l'endroit où observer ce processus : la déclaration typée si elle existe,
     * sinon ce que le hint dit selon sa forme documentée, sinon {@code null}. C'est la migration
     * depuis le hint : rien n'est réécrit dans ce qui est stocké, un processus ancien est lu tel
     * qu'il a été déclaré, et le hint n'est jamais mélangé à une déclaration typée.
     */
    public ProcessObservation observed() {
        return observation != null ? observation : ProcessObservation.fromHint(hint);
    }

    public MonitoredProcess(String id, String name, String description, String hint, ThresholdOverrides thresholds) {
        this(id, name, description, hint, thresholds, java.util.List.of());
    }

    public MonitoredProcess(String id, String name, String description, String hint, ThresholdOverrides thresholds,
                            java.util.List<ProcessLink> links) {
        this(id, name, description, hint, thresholds, links, null);
    }
}
