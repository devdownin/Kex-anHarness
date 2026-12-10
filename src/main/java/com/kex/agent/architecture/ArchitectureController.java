// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architecture;

import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Lecture des instantanés, et réassemblage à la demande ; sous la règle commune de {@code /api/agent/**}. */
@RestController
@RequestMapping("/api/agent/supervision/architecture")
@ConditionalOnProperty(prefix = "kex.agent.argos.manifests", name = "enabled", havingValue = "true")
class ArchitectureController {

    private static final int MAX_LIMIT = 100;

    private final ArchitectureReconciliation reconciliation;

    ArchitectureController(ArchitectureReconciliation reconciliation) {
        this.reconciliation = reconciliation;
    }

    /** 404 sans manifeste en vigueur, comme {@code latest}. */
    @PostMapping("/snapshots")
    ResponseEntity<ArchitectureSnapshot> snapshot() {
        return ResponseEntity.of(reconciliation.snapshot());
    }

    @GetMapping("/snapshots")
    List<ArchitectureSnapshot> recent(@RequestParam(defaultValue = "20") int limit) {
        return reconciliation.recent(Math.clamp(limit, 1, MAX_LIMIT));
    }

    /** 404 tant qu'aucun manifeste n'a été reçu : un graphe vide affirmerait qu'il n'y a rien à superviser. */
    @GetMapping("/snapshots/latest")
    ResponseEntity<ArchitectureSnapshot> latest() {
        return ResponseEntity.of(reconciliation.latest());
    }

    @GetMapping("/snapshots/{id}")
    ResponseEntity<ArchitectureSnapshot> find(@PathVariable String id) {
        return ResponseEntity.of(reconciliation.find(id));
    }
}
