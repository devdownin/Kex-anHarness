// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * La mémoire sémantique en lecture, pour la console : services déclarés, leurs dépendances directes,
 * et la vue d'un topic avec l'origine de chaque élément. Rien ne s'y écrit — la topologie se déclare
 * dans la configuration, et ce qu'on voit du broker s'observe, ne se saisit pas.
 *
 * <p>La vue d'ensemble ne touche pas au broker : seul le détail d'un topic observe partitions et
 * groupes, pour qu'ouvrir l'écran ne coûte pas un appel MCP par topic déclaré.
 */
@RestController
@RequestMapping("/api/agent/topology")
@ConditionalOnProperty(prefix = "kex.agent.investigation", name = "enabled", havingValue = "true")
class TopologyController {

    private final SemanticMemory semantic;

    TopologyController(SemanticMemory semantic) {
        this.semantic = semantic;
    }

    @GetMapping
    Map<String, Object> overview() {
        TopologyGraph graph = semantic.graph();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("services", graph.serviceNames().stream().map(semantic::service).toList());
        view.put("topics", graph.topics());
        view.put("origin", "declared");
        return view;
    }

    @GetMapping("/topics/{topic}")
    Map<String, Object> topic(@PathVariable String topic) {
        return semantic.topic(topic);
    }

    @GetMapping("/services/{name}")
    ResponseEntity<Map<String, Object>> service(@PathVariable String name) {
        Map<String, Object> view = semantic.service(name);
        return view == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(view);
    }

}
