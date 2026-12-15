// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * La vue technique du cluster. Aucun gestionnaire d'erreur ici : le service ne lève pas, il rend
 * une vue vide qui dit pourquoi. Un serveur MCP absent est une information d'exploitation, pas une
 * panne de l'agent, et la console doit pouvoir l'afficher plutôt que de tomber sur un code d'erreur.
 */
@RestController
@RequestMapping("/api/agent/kafka")
class KafkaViewController {

    private final KafkaViewService kafka;

    KafkaViewController(KafkaViewService kafka) {
        this.kafka = kafka;
    }

    @GetMapping("/topics")
    KafkaTopics topics() {
        return kafka.topics();
    }

    /** Le nom du topic est dans le chemin : c'est le vocabulaire de la documentation Kafka. */
    @GetMapping("/topics/{topic}/lag")
    KafkaTopicLag lag(@PathVariable String topic) {
        return kafka.lag(topic);
    }

    @GetMapping("/topics/{topic}/activity")
    KafkaReading activity(@PathVariable String topic) {
        return kafka.activity(topic);
    }

    /** Le topic du chemin est la file d'erreurs ; {@code source} est celui dont elle reçoit les rejets. */
    @GetMapping("/topics/{topic}/dlq")
    KafkaReading deadLetters(@PathVariable String topic, @RequestParam(required = false) String source) {
        return kafka.deadLetters(topic, source);
    }

    @GetMapping("/cluster")
    KafkaReading cluster() {
        return kafka.clusterHealth();
    }

    @GetMapping("/topics/{topic}/groups/{group}/catch-up")
    KafkaReading catchUp(@PathVariable String topic, @PathVariable String group) {
        return kafka.catchUp(topic, group);
    }

    @GetMapping("/topics/{topic}/groups/{group}/trend")
    KafkaReading lagTrend(@PathVariable String topic, @PathVariable String group) {
        return kafka.lagTrend(topic, group);
    }

    /** {@code topic} se répète : {@code ?topic=a&topic=b}. {@code since} est un instant ISO-8601. */
    @GetMapping("/changes")
    KafkaReading changes(@RequestParam(name = "topic", required = false) List<String> topics,
                         @RequestParam(required = false) String since) {
        return kafka.recentChanges(topics, since);
    }

    /** {@code service} se répète ; {@code since} et {@code until} sont des instants ISO-8601. */
    @GetMapping("/deployments")
    KafkaReading deployments(@RequestParam(required = false) String since,
                             @RequestParam(required = false) String until,
                             @RequestParam(name = "service", required = false) List<String> services) {
        return kafka.deployments(since, until, services);
    }
}
