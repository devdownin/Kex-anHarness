// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.workspace;

import java.util.List;
import java.util.Optional;

import com.kex.agent.workspace.MissionModels.MissionTemplate;

/**
 * Catalogue MVP des trois missions guidées : découvrir un topic, diagnostiquer un incident et
 * vérifier une évolution de schéma. Les gabarits préparent un cadre d'analyse sans jamais lancer
 * d'action automatique ni élargir les permissions MCP.
 */
public final class MissionCatalog {

    private static final List<MissionTemplate> TEMPLATES = List.of(
            new MissionTemplate(
                    "understand-topic",
                    "Comprendre un topic",
                    "Cartographier un topic Kafka (configuration, partitions, consommateurs) en distinguant faits mesurés et zones non observées.",
                    "Découverte Kafka",
                    List.of(
                            "Cadrage : choisir le topic et la question",
                            "Collecte : Argos Supervisor interroge les outils en lecture autorisés",
                            "Vérification : examiner les observations et les limites",
                            "Validation : confirmer la synthèse sourcée"),
                    List.of(
                            "Au moins un outil MCP consulté",
                            "Faits mesurés séparés des données absentes (UNKNOWN)",
                            "Prochaine vérification clairement indiquée"),
                    "Mission « Comprendre un topic » sur « %s ».\n"
                            + "Inspecte ce topic via les outils en lecture autorisés : configuration, partitions, "
                            + "groupes de consommateurs actifs et schémas associés s'ils sont accessibles. "
                            + "Distingue strictement ce qui est mesuré (avec l'outil ou la source), ce qui reste "
                            + "non mesuré ou inaccessible (sans jamais supposer zéro), et propose une suite claire."),
            new MissionTemplate(
                    "diagnose-incident",
                    "Diagnostiquer un incident",
                    "Examiner un retard (lag), une dérive ou une erreur suspectée en signalant explicitement tout outil incomplet ou en échec.",
                    "Investigation MCP",
                    List.of(
                            "Cadrage : préciser le symptôme et le périmètre",
                            "Collecte : mesurer le cluster et les consommateurs",
                            "Vérification : contrôler les échecs d'outils et hypothèses",
                            "Validation : retenir les vérifications suivantes"),
                    List.of(
                            "Appels d'outils réels horodatés (succès ou échec assumé)",
                            "Limites, angles morts et erreurs éventuelles signalés explicitement",
                            "Prochaine étape opérationnelle vérifiable par un humain"),
                    "Mission « Diagnostiquer un incident » concernant « %s ».\n"
                            + "Collecte les faits observables à l'aide des outils autorisés. Si un outil échoue "
                            + "ou ne couvre qu'une partie du périmètre, signale-le explicitement sans conclure à un "
                            + "état sain. Sépare observations, incertitudes et prochaine action avant toute écriture."),
            new MissionTemplate(
                    "verify-schema-evolution",
                    "Vérifier une évolution de schéma",
                    "Préparer ou contrôler une évolution de schéma ou de contrat de données sans contourner les règles de gouvernance.",
                    "Gouvernance",
                    List.of(
                            "Cadrage : nommer le sujet et le changement visé",
                            "Collecte : lire le contrat, les versions ou producteurs impactés",
                            "Vérification : repérer les inconnues et risques de compatibilité",
                            "Validation : approuver le bilan avant action humaine"),
                    List.of(
                            "Consultation des métadonnées ou schémas par outil autorisé",
                            "Incertitudes de compatibilité ou consommateurs non observés documentés",
                            "Décision claire de contrôle préalable avant application"),
                    "Mission « Vérifier une évolution de schéma » pour « %s ».\n"
                            + "Examine le schéma, son historique et les producteurs ou topics liés disponibles en "
                            + "lecture seule. Signale toute compatibilité incertaine, donnée absente ou outil non "
                            + "disponible, et précise les vérifications humaines requises avant toute modification."));

    private MissionCatalog() {
    }

    public static List<MissionTemplate> all() {
        return TEMPLATES;
    }

    public static Optional<MissionTemplate> find(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return TEMPLATES.stream().filter(t -> t.id().equals(id.strip())).findFirst();
    }

    public static String renderPrompt(MissionTemplate template, String subject) {
        return String.format(template.promptTemplate(), subject.strip());
    }
}
