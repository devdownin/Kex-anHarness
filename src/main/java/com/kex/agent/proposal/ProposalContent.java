// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.util.List;

import com.kex.agent.architecture.Incompatibility;

/**
 * Ce que la proposition ferait superviser, tel que le manifeste le déclare — rien n'est déduit.
 *
 * @param processes         un processus par {@code process_id} des liens de flux du composant
 * @param metrics           les ENF qui ont une source de données : ce qu'Explorer mesurerait
 * @param unsupervised      les ENF sans source : {@code NON_SUPERVISED}, citées pour qu'elles ne
 *                          disparaissent pas en silence
 * @param incompatibilities les écarts de l'instantané qui touchent ce composant, montrés à qui valide
 */
public record ProposalContent(List<ProcessProposal> processes, List<MetricProposal> metrics, List<String> unsupervised,
                              List<Incompatibility> incompatibilities) {

    /** Un processus supervisé, en champs typés comme {@code supervision.processes[].observation}. */
    public record ProcessProposal(String processId, List<Step> steps, List<String> topics, List<String> consumerGroups,
                                  String businessKey) {
    }

    public record Step(String name, Integer order, String inputTopic, String outputTopic) {
    }

    /** Une ENF mesurable. Le seuil est recopié tel quel ; sa traduction en métrique d'Explorer est l'affaire d'A2.6. */
    public record MetricProposal(String nfrId, String metric, String unit, String aggregation, String window,
                                 String comparator, Double threshold, String criticality, String dataSource,
                                 List<String> appliesTo) {
    }
}
