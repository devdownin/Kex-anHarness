// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.Optional;
import java.util.OptionalLong;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Lit un livrable MyArchitec pour le compte d'un lien signé, en présentant le jeton de MyArchitec.
 *
 * <p>Ce que le relais s'interdit, chaque point tenu par un test :
 * <ul>
 *   <li>servir un fichier hors du dossier que le ticket signe, ou un chemin qui remonte ;</li>
 *   <li>suivre une redirection — elle emporterait le jeton vers une adresse que personne n'a configurée ;</li>
 *   <li>transmettre le jeton ou un en-tête de MyArchitec autre que le type du contenu ;</li>
 *   <li>présenter un refus du jeton par MyArchitec comme un fichier absent : c'est une panne de configuration (502).</li>
 * </ul>
 */
@Component
public class AuditReportRelay {

    private final AuditReportProperties properties;
    private final AuditReportTickets tickets;
    private final String upstream;
    private final HttpClient client;

    public AuditReportRelay(AuditReportProperties properties, AuditReportTickets tickets) {
        this.properties = properties;
        this.tickets = tickets;
        this.upstream = AuditReportLinks.upstream(properties.upstreamUrl());
        this.client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(properties.timeout())
                .build();
    }

    /** Un fichier lu chez MyArchitec : son type, sa taille annoncée, et le flux à recopier. */
    public record Report(String contentType, OptionalLong length, InputStream body) { }

    /**
     * @param ticket le ticket du lien
     * @param path   le chemin relatif au dossier publié, tel que l'URL le porte après le ticket
     */
    public Report open(String ticket, String path) {
        if (upstream == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Relais des livrables non configuré (kex.ui.a2ui.audit-reports.upstream-url).");
        }
        String scope = switch (tickets.verify(ticket)) {
            case AuditReportTickets.Valid valid -> valid.scope();
            case AuditReportTickets.Expired expired -> throw new ResponseStatusException(HttpStatus.GONE,
                    "Lien expiré : rouvrez la vue de l'audit pour en obtenir un neuf.");
            case AuditReportTickets.Invalid invalid -> throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Lien invalide ou signé par une autre instance d'Argos Supervisor.");
        };
        String relative = inScope(path, scope).orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Ce lien ne donne accès qu'au dossier « " + (scope.isEmpty() ? "/" : scope) + " »."));
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(upstream + AuditReportLinks.encode(relative)))
                .timeout(properties.timeout()).GET();
        if (!properties.upstreamToken().isEmpty()) {
            request.header("Authorization", "Bearer " + properties.upstreamToken());
        }
        HttpResponse<InputStream> response;
        try {
            response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
        }
        catch (HttpTimeoutException ex) {
            throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "Argos Architect n'a pas répondu à temps.");
        }
        catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Argos Architect injoignable : " + ex.getMessage());
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Lecture interrompue.");
        }
        int status = response.statusCode();
        if (status != 200) {
            close(response.body());
            throw switch (status) {
                case 404 -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Argos Architect ne publie pas ce fichier : « " + relative + " ».");
                case 401, 403 -> new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "Argos Architect a refusé le jeton d'Argos Supervisor (kex.ui.a2ui.audit-reports.upstream-token).");
                default -> new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "Argos Architect a répondu " + status + " pour « " + relative + " ».");
            };
        }
        OptionalLong length = response.headers().firstValueAsLong("Content-Length");
        if (length.isPresent() && length.getAsLong() > properties.maxBytes().toBytes()) {
            close(response.body());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Fichier trop gros pour le relais ("
                    + length.getAsLong() + " octets, plafond kex.ui.a2ui.audit-reports.max-bytes).");
        }
        String type = response.headers().firstValue("Content-Type").orElse("application/octet-stream");
        return new Report(type, length, response.body());
    }

    /** Le plafond, pour le recopieur : un fichier sans taille annoncée est coupé là. */
    public long maxBytes() {
        return properties.maxBytes().toBytes();
    }

    /** Le chemin, s'il est propre et sous le dossier signé ; vide sinon. */
    static Optional<String> inScope(String path, String scope) {
        if (path == null) return Optional.empty();
        String candidate = path.startsWith("/") ? path.substring(1) : path;
        if (candidate.isEmpty() || candidate.indexOf('\\') >= 0) return Optional.empty();
        for (String segment : candidate.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) return Optional.empty();
        }
        return scope.isEmpty() || candidate.startsWith(scope + "/") ? Optional.of(candidate) : Optional.empty();
    }

    private static void close(InputStream body) {
        try {
            body.close();
        }
        catch (IOException ignored) {
            // Rien à sauver d'un corps qu'on abandonne.
        }
    }
}
