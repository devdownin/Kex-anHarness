// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sous {@code /api/agent/supervision/**} (OPERATOR ou ADMIN) : état de fraîcheur de la documentation
 * indexée dans Argos RAG par rapport aux manifestes ARGOS en vigueur.
 */
@RestController
@RequestMapping("/api/agent/supervision/sync/doc-freshness")
@ConditionalOnExpression("'${kex.agent.argos.manifests.enabled:false}' == 'true' and '${kex.agent.argos.doc-freshness.enabled:true}' == 'true'")
class DocFreshnessController {

    private final DocFreshnessService freshness;

    DocFreshnessController(DocFreshnessService freshness) {
        this.freshness = freshness;
    }

    @GetMapping
    List<DocFreshnessService.ComponentFreshness> reports() {
        return freshness.reports();
    }

    @PostMapping("/check")
    List<DocFreshnessService.ComponentFreshness> check() {
        return freshness.check();
    }
}
