// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.kex.agent.mcp.ConnectionTrackingToolNames;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Les boutons des vues A2UI : lesquels sont offerts, à qui, et ce qu'ils relancent.
 *
 * <p>Trois garde-fous, chacun tenu par un test :
 * <ul>
 *   <li><b>lecture seule, vérifiée deux fois</b> — à l'offre puis au clic, par
 *       {@link McpToolCatalog#isReadOnly} : une politique d'outils changée entre les deux l'emporte ;</li>
 *   <li><b>l'appel reste côté serveur</b> — le navigateur ne nomme que la vue et l'action ; outil et
 *       arguments sont ceux de l'appel d'origine ou du résultat, jamais ce que la page envoie ;</li>
 *   <li><b>une vue appartient à l'espace qui l'a reçue</b> — un autre espace n'en déclenche rien,
 *       et apprend seulement que la vue n'existe pas pour lui.</li>
 * </ul>
 *
 * <p>Gardé en mémoire et borné : un redémarrage oublie les vues, qui répondent alors « expirée ». Le
 * prix est un clic de plus pour reposer la question ; l'alternative serait de persister des appels
 * d'outils pour des boutons que personne ne pressera.
 */
@Component
@ConditionalOnProperty(prefix = "kex.ui.a2ui", name = "enabled", havingValue = "true")
public class A2uiActions {

    /** Au-delà, la vue la plus ancienne perd ses boutons : la mémoire ne grandit pas avec l'usage. */
    static final int MAX_SURFACES = 2_000;

    static final String EXPIRED = "Vue expirée ou action non proposée : reposez la question pour une vue neuve.";

    private final ObjectProvider<McpToolCatalog> catalog;
    private final ObjectProvider<ConnectionTrackingToolNames> toolNames;
    private final A2uiProperties properties;
    private final Clock clock;
    private final Map<String, Entry> surfaces = new LinkedHashMap<>(16, 0.75f, false);

    @Autowired
    public A2uiActions(ObjectProvider<McpToolCatalog> catalog, ObjectProvider<ConnectionTrackingToolNames> toolNames,
                       A2uiProperties properties) {
        this(catalog, toolNames, properties, Clock.systemUTC());
    }

    A2uiActions(ObjectProvider<McpToolCatalog> catalog, ObjectProvider<ConnectionTrackingToolNames> toolNames,
                A2uiProperties properties, Clock clock) {
        this.catalog = catalog;
        this.toolNames = toolNames;
        this.properties = properties;
        this.clock = clock;
    }

    /** Une action résolue : où l'envoyer, et quoi envoyer. */
    public record Pending(String connection, SurfaceAction action) { }

    private record Entry(String owner, String connection, Map<String, SurfaceAction> actions, Instant expiresAt) { }

    /**
     * Les actions que la vue peut montrer : aucune sans propriétaire ou sans connexion connue, et
     * seulement celles dont l'outil est en lecture seule sur cette connexion.
     */
    public List<SurfaceAction> admissible(String tool, String owner, List<SurfaceAction> proposed) {
        McpToolCatalog tools = catalog.getIfAvailable();
        Optional<String> connection = connectionOf(tool);
        if (owner == null || tools == null || connection.isEmpty() || proposed == null) return List.of();
        return proposed.stream().filter(action -> tools.isReadOnly(connection.get(), action.tool())).toList();
    }

    public void register(String surfaceId, String tool, String owner, List<SurfaceAction> actions) {
        Optional<String> connection = connectionOf(tool);
        if (actions.isEmpty() || owner == null || connection.isEmpty()) return;
        Map<String, SurfaceAction> byName = new LinkedHashMap<>();
        actions.forEach(action -> byName.put(action.name(), action));
        Instant now = clock.instant();
        synchronized (surfaces) {
            surfaces.values().removeIf(entry -> !entry.expiresAt().isAfter(now));
            while (surfaces.size() >= MAX_SURFACES) {
                surfaces.remove(surfaces.keySet().iterator().next());
            }
            surfaces.put(surfaceId, new Entry(owner, connection.get(), Map.copyOf(byName),
                    now.plus(properties.actionTtl())));
        }
    }

    /**
     * L'action d'une vue, pour cet espace. Inconnue, expirée, d'un autre espace ou non proposée :
     * la même réponse, qui ne dit pas si la vue existe ailleurs.
     */
    public Pending resolve(String surfaceId, String owner, String name) {
        Entry entry;
        synchronized (surfaces) {
            entry = surfaceId == null ? null : surfaces.get(surfaceId);
        }
        if (entry == null || !entry.owner().equals(owner) || !entry.expiresAt().isAfter(clock.instant())
                || name == null || !entry.actions().containsKey(name)) {
            throw new ResponseStatusException(HttpStatus.GONE, EXPIRED);
        }
        return new Pending(entry.connection(), entry.actions().get(name));
    }

    /** Relance l'appel, après avoir revérifié que l'outil est toujours en lecture seule. */
    public McpToolResult invoke(Pending pending) {
        McpToolCatalog tools = catalog.getIfAvailable();
        if (tools == null || !tools.isReadOnly(pending.connection(), pending.action().tool())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "L'outil " + pending.action().tool() + " n'est plus en lecture seule : la vue ne le relance pas.");
        }
        return tools.call(pending.connection(), pending.action().tool(), pending.action().arguments());
    }

    private Optional<String> connectionOf(String tool) {
        ConnectionTrackingToolNames names = toolNames.getIfAvailable();
        return names == null || tool == null ? Optional.empty() : names.connectionOf(tool);
    }

    int size() {
        synchronized (surfaces) {
            return surfaces.size();
        }
    }
}
