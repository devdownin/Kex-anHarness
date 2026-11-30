// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.security.Principal;

import com.kex.agent.config.ActorIdentity;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Point d'entrée gouverné d'assistance Flink SQL (génération routée {@code SQL} sans exécution DDL/DML). */
@RestController
@RequestMapping("/api/agent/kafka/sql")
class KafkaSqlAssistController {

    private final KafkaSqlAssistService service;

    KafkaSqlAssistController(KafkaSqlAssistService service) {
        this.service = service;
    }

    @PostMapping("/assist")
    KafkaSqlAssistResponse assist(@Valid @RequestBody KafkaSqlAssistRequest request, Principal principal) {
        String tenant = ActorIdentity.tenantOf(principal);
        return service.assist(tenant == null ? "Anonyme" : tenant, request);
    }
}
