// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Consultation et rafraîchissement manuel de la fraîcheur documentaire Argos RAG
 * ({@code GET/POST /api/agent/supervision/sync/doc-freshness}).
 */
@RestController
@RequestMapping("/api/agent/supervision/sync/doc-freshness")
@ConditionalOnBean(DocFreshnessService.class)
class DocFreshnessController {

    private final DocFreshnessService service;

    DocFreshnessController(DocFreshnessService service) {
        this.service = service;
    }

    @GetMapping
    List<DocFreshnessReading> readings() {
        return service.readings();
    }

    @PostMapping("/check")
    List<DocFreshnessReading> check() {
        return service.check();
    }
}
