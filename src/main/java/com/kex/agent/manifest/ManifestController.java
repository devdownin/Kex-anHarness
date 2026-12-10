// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.util.List;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Réception directe d'un manifeste et lecture de ce qui a été reçu. Sous la règle commune de
 * {@code /api/agent/**} (OPERATOR ou ADMIN) : recevoir n'a aucun effet sur la supervision, le
 * manifeste reste {@code PENDING}. Le corps est le document exporté tel quel, empreinte comprise.
 */
@RestController
@RequestMapping("/api/agent/supervision/manifests")
@ConditionalOnProperty(prefix = "kex.agent.argos.manifests", name = "enabled", havingValue = "true")
class ManifestController {

    private final ManifestService manifests;
    private final ObjectProvider<ManifestCatchUp> catchUp;

    ManifestController(ManifestService manifests, ObjectProvider<ManifestCatchUp> catchUp) {
        this.manifests = manifests;
        this.catchUp = catchUp;
    }

    /** 201 pour un manifeste neuf, 200 pour un manifeste déjà reçu à l'identique. */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ReceivedManifest> receive(@RequestBody String document) {
        ManifestService.Receipt receipt = manifests.receive(document, ManifestOrigin.API, null, null, null);
        return ResponseEntity.status(receipt.imported() ? HttpStatus.CREATED : HttpStatus.OK).body(receipt.manifest());
    }

    /** Le manifeste en vigueur ({@code PENDING}) de chaque composant. */
    @GetMapping
    List<ReceivedManifest> current() {
        return manifests.current();
    }

    @GetMapping("/{componentId}")
    List<ReceivedManifest> history(@PathVariable String componentId) {
        return manifests.history(componentId);
    }

    /** Relire le dépôt maintenant, sans attendre un redémarrage. 503 sans dépôt configuré. */
    @PostMapping("/catch-up")
    ResponseEntity<?> catchUp() {
        ManifestCatchUp runner = catchUp.getIfAvailable();
        if (runner == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ProblemDetail.forStatusAndDetail(
                    HttpStatus.SERVICE_UNAVAILABLE, "Aucun dépôt de manifestes configuré "
                            + "(kex.agent.argos.manifests.repository-url)"));
        }
        return ResponseEntity.ok(runner.run());
    }

    @ExceptionHandler(ManifestRejectedException.class)
    ResponseEntity<ProblemDetail> rejected(ManifestRejectedException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        detail.setProperty("reasons", ex.reasons());
        return ResponseEntity.badRequest().body(detail);
    }

    @ExceptionHandler(ManifestConflictException.class)
    ResponseEntity<ProblemDetail> conflict(ManifestConflictException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage()));
    }
}
