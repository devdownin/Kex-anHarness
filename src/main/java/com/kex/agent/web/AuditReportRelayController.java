// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.web;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import com.kex.agent.ui.AuditReportRelay;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Ouvre un livrable MyArchitec depuis un lien de vue A2UI, sans que le navigateur détienne le jeton
 * de MyArchitec ni celui de Kex.
 *
 * <p>La route ne demande pas de bearer : un onglet ouvert d'un lien n'en porte pas. L'autorisation
 * est le ticket signé dans le chemin (voir {@link com.kex.agent.ui.AuditReportTickets}), vérifié par
 * {@link AuditReportRelay} avant toute lecture.
 *
 * <p>Le contenu vient d'un autre logiciel et peut être du HTML avec ses scripts. Il est servi en bac
 * à sable ({@code Content-Security-Policy: sandbox allow-scripts}, sans {@code allow-same-origin}) :
 * ses scripts tournent, mais dans une origine opaque, sans accès au stockage ni aux routes de la
 * console.
 */
@RestController
@RequestMapping("/api/agent/ui")
@ConditionalOnProperty(prefix = "kex.ui.a2ui", name = "enabled", havingValue = "true")
class AuditReportRelayController {

    private final AuditReportRelay relay;

    AuditReportRelayController(AuditReportRelay relay) {
        this.relay = relay;
    }

    @GetMapping("/audit-reports/{ticket}/{*path}")
    void report(@PathVariable String ticket, @PathVariable String path, HttpServletResponse response)
            throws IOException {
        AuditReportRelay.Report report = relay.open(ticket, path);
        response.setContentType(report.contentType());
        report.length().ifPresent(response::setContentLengthLong);
        response.setHeader("Content-Security-Policy", "sandbox allow-scripts");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Cache-Control", "private, no-store");
        long max = relay.maxBytes();
        try (InputStream in = report.body(); OutputStream out = response.getOutputStream()) {
            byte[] buffer = new byte[8192];
            long copied = 0;
            for (int read; (read = in.read(buffer)) >= 0; ) {
                copied += read;
                // Sans taille annoncée, le plafond ne se voit qu'en route : la réponse est coupée,
                // et le navigateur signale un téléchargement incomplet plutôt qu'un fichier entier.
                if (copied > max) throw new IOException("Livrable au-delà du plafond du relais (" + max + " octets)");
                out.write(buffer, 0, read);
            }
        }
    }

    /** Le motif part dans l'onglet : « lien expiré » dit quoi faire, un statut seul non. */
    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail refused(ResponseStatusException ex) {
        return ProblemDetail.forStatusAndDetail(ex.getStatusCode(), ex.getReason());
    }
}
