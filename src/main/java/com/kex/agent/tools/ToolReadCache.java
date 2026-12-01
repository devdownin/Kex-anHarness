// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.tools;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Les mêmes questions reviennent : la console, l'espace utilisateur et l'assistant SQL redemandent la
 * liste des topics ou la configuration d'un topic à chaque échange, et chaque fois c'est un appel MCP,
 * parfois une requête Flink, puis le même texte ajouté au prompt. Ce cache les sert une fois pour
 * tous les appelants — l'idée de la passerelle de recherche de DoorDash (exact cache devant les
 * fournisseurs, 6,2 % de succès à froid, 99,4 % à chaud), appliquée aux outils MCP.
 *
 * <p>Trois garde-fous, chacun pour une manière de répondre faux :
 * <ul>
 *   <li>seuls les outils nommés dans {@link ToolReadCacheProperties#ttl()} sont servis — Kex ne
 *       devine pas qu'un outil est sans effet ;</li>
 *   <li>un résultat servi porte son âge, que le modèle lit dans la balise {@code tool_result} : une
 *       mesure ancienne ne se présente jamais comme fraîche ;</li>
 *   <li>la supervision et les automatisations lisent toujours la source
 *       ({@link ToolReadCacheProperties#bypassTasks()}), et un appel à un outil non listé de la même
 *       connexion vide ce que le cache en tient, puisqu'il a pu changer ce qu'il lisait.</li>
 * </ul>
 *
 * <p>La clé est l'outil et ses arguments normalisés au seul ordre des champs près : deux arguments qui
 * diffèrent par un espace ou une casse peuvent désigner deux topics distincts, et un cache sémantique
 * servirait la réponse d'une autre question.
 */
@Component
public class ToolReadCache {

    /** Dans le contexte d'outils : {@code true} fait lire la source, quel que soit le profil. */
    public static final String BYPASS = "kex.tool-cache.bypass";
    static final String TASK_KEY = "kex.model-task";

    private static final ObjectMapper CANONICAL = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    private final ToolReadCacheProperties properties;
    private final Clock clock;
    private final MeterRegistry meters;
    private final Function<String, Optional<String>> connectionOf;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);

    public record Hit(String result, Duration age) {
    }

    private record Entry(String tool, String connection, String result, Instant storedAt, Instant expiresAt) {
    }

    @Autowired
    public ToolReadCache(ToolReadCacheProperties properties, ObjectProvider<MeterRegistry> meters,
                         ObjectProvider<com.kex.agent.mcp.ConnectionTrackingToolNames> toolNames) {
        this(properties, Clock.systemUTC(), meters.getIfAvailable(), tool -> {
            var names = toolNames.getIfAvailable();
            return names == null ? Optional.empty() : names.connectionOf(tool);
        });
    }

    public ToolReadCache(ToolReadCacheProperties properties, Clock clock, MeterRegistry meters,
                         Function<String, Optional<String>> connectionOf) {
        this.properties = properties;
        this.clock = clock;
        this.meters = meters;
        this.connectionOf = connectionOf;
    }

    public static ToolReadCache disabled() {
        return new ToolReadCache(ToolReadCacheProperties.disabled(), Clock.systemUTC(), null, tool -> Optional.empty());
    }

    /**
     * Le résultat à servir sans appeler l'outil, s'il y en a un d'assez récent. Compte aussi ce qui
     * n'est pas servi, pour que le taux de succès se lise à froid comme à chaud.
     */
    public Optional<Hit> lookup(String tool, String input, Map<String, Object> context) {
        if (!properties.enabled()) return Optional.empty();
        Duration ttl = ttl(tool);
        if (ttl == null) {
            count(tool, "uncached");
            return Optional.empty();
        }
        if (bypassed(context)) {
            count(tool, "bypass");
            return Optional.empty();
        }
        String key = key(tool, input);
        if (key == null) {
            count(tool, "uncached");
            return Optional.empty();
        }
        Instant now = clock.instant();
        synchronized (entries) {
            Entry entry = entries.get(key);
            if (entry != null && now.isBefore(entry.expiresAt())) {
                count(tool, "hit");
                return Optional.of(new Hit(entry.result(), Duration.between(entry.storedAt(), now)));
            }
            if (entry != null) entries.remove(key);
        }
        count(tool, "miss");
        return Optional.empty();
    }

    /** Retient un résultat obtenu de la source. Un outil non listé vide plutôt sa connexion. */
    public void store(String tool, String input, Map<String, Object> context, String result) {
        if (!properties.enabled()) return;
        Duration ttl = ttl(tool);
        if (ttl == null) {
            // Déclaré à 0s : une lecture qu'on ne garde pas, elle ne change rien. Absent : rien ne dit
            // qu'il est sans effet, et ce qu'il a pu écrire rendrait faux ce que le cache tient.
            if (!declared(tool)) invalidateConnectionOf(tool);
            return;
        }
        if (result == null || result.length() > properties.maxResultCharacters() || bypassed(context)) return;
        String key = key(tool, input);
        if (key == null) return;
        Instant now = clock.instant();
        synchronized (entries) {
            entries.put(key, new Entry(tool, connectionOf.apply(tool).orElse(null), result, now, now.plus(ttl)));
            Iterator<String> eldest = entries.keySet().iterator();
            while (entries.size() > properties.maxEntries() && eldest.hasNext()) {
                eldest.next();
                eldest.remove();
            }
        }
    }

    /** Un appel qui n'est pas une lecture déclarée a pu changer ce que sa connexion rend : on l'oublie. */
    public void invalidateConnectionOf(String tool) {
        Optional<String> connection = connectionOf.apply(tool);
        String prefix = prefix(tool);
        synchronized (entries) {
            entries.values().removeIf(entry -> connection.isPresent()
                    ? connection.get().equals(entry.connection())
                    : prefix != null && prefix.equals(prefix(entry.tool())));
        }
    }

    public void clear() {
        synchronized (entries) {
            entries.clear();
        }
    }

    public int size() {
        synchronized (entries) {
            return entries.size();
        }
    }

    private boolean declared(String tool) {
        if (properties.ttl().containsKey(tool)) return true;
        int separator = tool.indexOf("__");
        return separator >= 0 && properties.ttl().containsKey(tool.substring(separator + 2));
    }

    Duration ttl(String tool) {
        Duration duration = properties.ttl().get(tool);
        if (duration == null) {
            int separator = tool.indexOf("__");
            if (separator >= 0) duration = properties.ttl().get(tool.substring(separator + 2));
        }
        return duration == null || duration.isZero() ? null : duration;
    }

    private boolean bypassed(Map<String, Object> context) {
        if (context == null) return false;
        if (Boolean.TRUE.equals(context.get(BYPASS))) return true;
        Object task = context.get(TASK_KEY);
        return task != null && properties.bypassTasks().contains(task.toString().strip().toUpperCase(java.util.Locale.ROOT));
    }

    /** Outil et arguments ordonnés ; {@code null} pour un argument illisible, qui n'est jamais servi. */
    static String key(String tool, String input) {
        try {
            JsonNode arguments = CANONICAL.readTree(input == null || input.isBlank() ? "{}" : input);
            return tool + "\u0000" + CANONICAL.writeValueAsString(sorted(arguments));
        }
        catch (Exception ex) {
            return null;
        }
    }

    private static Object sorted(JsonNode node) {
        if (node instanceof ObjectNode object) {
            Map<String, Object> ordered = new java.util.TreeMap<>();
            object.properties().forEach(field -> ordered.put(field.getKey(), sorted(field.getValue())));
            return ordered;
        }
        if (node.isArray()) {
            java.util.List<Object> items = new java.util.ArrayList<>();
            node.forEach(item -> items.add(sorted(item)));
            return items;
        }
        return node;
    }

    private static String prefix(String tool) {
        int separator = tool == null ? -1 : tool.indexOf("__");
        return separator > 0 ? tool.substring(0, separator) : null;
    }

    private void count(String tool, String outcome) {
        if (meters != null) meters.counter("kex.agent.tool.read_cache", "tool", tool, "outcome", outcome).increment();
    }
}
