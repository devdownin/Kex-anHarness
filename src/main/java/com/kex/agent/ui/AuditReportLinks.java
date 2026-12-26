// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Traduit un chemin rendu par un outil MyArchitec en lien vers sa route {@code /reports/}.
 *
 * <p>L'adresse vient de la configuration et le chemin du résultat de l'outil, jamais du texte du
 * modèle. Un chemin hors du dossier publié, ou qui remonte ({@code ..}), n'a pas de lien : la vue
 * nomme alors le fichier et dit pourquoi il ne s'ouvre pas d'ici.
 *
 * <p>En mode relais ({@code upstream-url}), le lien mène à {@link #RELAY_PATH} avec un ticket signé
 * pour le dossier du fichier : le jeton de MyArchitec reste chez Kex, et le lien expire.
 */
@Component
public class AuditReportLinks {

    /** La route relais de Kex, relative : le navigateur la résout contre l'origine de la console. */
    public static final String RELAY_PATH = "/api/agent/ui/audit-reports/";

    private final AuditReportProperties properties;
    private final AuditReportTickets tickets;
    private final boolean relay;
    private final String base;

    public AuditReportLinks(AuditReportProperties properties) {
        this(properties, new AuditReportTickets(properties));
    }

    @Autowired
    public AuditReportLinks(AuditReportProperties properties, AuditReportTickets tickets) {
        this.properties = properties;
        this.tickets = tickets;
        this.relay = upstream(properties.upstreamUrl()) != null;
        this.base = base(properties.baseUrl());
    }

    /** Une ligne de tableau : libellé, fichier relatif, lien (ou {@code null}) et ce qui empêche le lien. */
    public Map<String, Object> row(String label, String path) {
        Map<String, Object> row = new LinkedHashMap<>();
        String relative = relative(path);
        row.put("label", label);
        row.put("file", relative == null ? path : relative);
        row.put("href", relative == null ? null : href(relative));
        row.put("access", relative == null ? "hors du dossier publié par Argos Architect"
                : configured() ? "ouvrir" : "lien non configuré (kex.ui.a2ui.audit-reports.upstream-url ou base-url)");
        return row;
    }

    /** Les lignes d'une liste de chemins, libellées par leur nom de fichier. */
    public List<Map<String, Object>> rows(Iterable<String> paths) {
        List<Map<String, Object>> rows = new ArrayList<>();
        paths.forEach(path -> rows.add(row(name(path), path)));
        return rows;
    }

    /** Vrai quand un lien peut être construit : la vue le dit une fois plutôt que ligne par ligne. */
    public boolean configured() {
        return relay || base != null;
    }

    /** Une phrase, une fois par vue, qui dit comment les liens s'ouvrent ou pourquoi il n'y en a pas. */
    public String access() {
        if (relay) {
            return "Les liens passent par Argos Supervisor, qui lit le fichier chez Argos Architect avec son jeton ; ils expirent au bout de "
                    + properties.linkTtl().toMinutes() + " min.";
        }
        return base != null ? "Les liens ouvrent la route /reports/ du serveur Argos Architect, dans un nouvel onglet."
                : "Les fichiers sont nommés sans lien : ni kex.ui.a2ui.audit-reports.upstream-url ni base-url "
                        + "ne sont configurées.";
    }

    /** Le relais l'emporte : un lien direct vers une route protégée répondrait 401. */
    private String href(String relative) {
        if (relay) {
            int slash = relative.lastIndexOf('/');
            String scope = slash < 0 ? "" : relative.substring(0, slash);
            return RELAY_PATH + tickets.issue(scope) + "/" + encode(relative);
        }
        return base == null ? null : base + encode(relative);
    }

    String relative(String path) {
        if (path == null || path.isBlank() || path.indexOf('\\') >= 0) return null;
        String root = properties.outputRoot().endsWith("/") ? properties.outputRoot() : properties.outputRoot() + "/";
        String candidate = path.strip();
        if (candidate.startsWith(root)) candidate = candidate.substring(root.length());
        else if (candidate.startsWith("/")) return null;
        for (String segment : candidate.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) return null;
        }
        return candidate;
    }

    static String name(String path) {
        if (path == null) return "fichier";
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    /** Seuls http et https font une adresse : un {@code javascript:} configuré par erreur ne devient pas un lien. */
    private static String base(String configured) {
        return httpUrl(configured);
    }

    /** L'adresse amont du relais, sous la même règle que l'adresse directe. */
    static String upstream(String configured) {
        return httpUrl(configured);
    }

    private static String httpUrl(String configured) {
        if (configured == null || configured.isBlank()) return null;
        try {
            URI uri = URI.create(configured);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https") || uri.getHost() == null) return null;
        }
        catch (IllegalArgumentException ex) {
            return null;
        }
        return configured.endsWith("/") ? configured : configured + "/";
    }

    static String encode(String relative) {
        List<String> segments = new ArrayList<>();
        for (String segment : relative.split("/")) {
            segments.add(URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return String.join("/", segments);
    }
}
