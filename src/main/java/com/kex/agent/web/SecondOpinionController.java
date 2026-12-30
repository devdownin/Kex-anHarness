// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.web;

import java.security.Principal;
import java.util.List;

import com.kex.agent.agent.SecondOpinionService;
import com.kex.agent.config.ActorIdentity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /api/agent/chat/second-opinion} : une réponse du chat relue par un autre modèle.
 *
 * <p>La console renvoie l'échange qu'elle affiche : le serveur ne garde pas les résultats d'outils
 * d'une réponse passée. L'avis ne vaut donc que pour ce texte, et n'entre dans aucune mémoire.
 */
@RestController
@RequestMapping("/api/agent/chat")
@ConditionalOnProperty(prefix = "kex.agent.second-opinion", name = "enabled", havingValue = "true", matchIfMissing = true)
class SecondOpinionController {

    private final SecondOpinionService opinions;

    SecondOpinionController(SecondOpinionService opinions) {
        this.opinions = opinions;
    }

    record EvidenceRequest(@NotBlank @Size(max = 200) String tool, @Size(max = 60) String observedAt,
                           @Size(max = 50_000) String result) { }

    record OpinionRequest(@NotBlank @Size(max = 32_000) String question,
                          @NotBlank @Size(max = 200_000) String answer,
                          @Size(max = 50) List<@Valid EvidenceRequest> evidence,
                          @Size(max = 200) String endpoint) { }

    @PostMapping("/second-opinion")
    SecondOpinionService.Opinion review(@Valid @RequestBody OpinionRequest request, Principal principal) {
        String tenant = ActorIdentity.tenantOf(principal);
        List<SecondOpinionService.Evidence> evidence = request.evidence() == null ? List.of()
                : request.evidence().stream().map(item -> new SecondOpinionService.Evidence(item.tool(),
                        item.observedAt(), item.result())).toList();
        return opinions.review(tenant == null ? "Anonyme" : tenant, request.question(), request.answer(), evidence,
                request.endpoint());
    }
}
