// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.tools;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import com.kex.agent.config.AgentToolRegistry;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** La pertinence choisit uniquement parmi les outils déjà autorisés, jamais une permission. */
@Component
public class ToolSelectionService {

    static final String KEYWORDS = "/tools/argos-keywords.properties";
    private static final double PREVIOUS_WEIGHT = 0.25;
    private static final Comparator<ToolCallback> BY_NAME = Comparator.comparing(tool -> tool.getToolDefinition().name());
    /** De quoi commencer sur une demande vague : situer un topic, un processus, une clé, lire des messages, un fait retenu. */
    private static final List<String> ENTRY_POINTS = List.of("kex_list_topics", "kex_describe_topic",
            "kex_process_health", "kex_consumer_lag", "kex_trace_key", "kex_sql_query", "recall_facts");
    private static final Map<String, String> SYNONYMS = Map.ofEntries(
            Map.entry(root("retard"), "lag"), Map.entry(root("consommateur"), root("consumer")),
            Map.entry(root("groupe"), root("group")), Map.entry(root("sujet"), root("topic")),
            Map.entry(root("prevision"), root("forecast")), Map.entry(root("recherche"), root("search")),
            Map.entry(root("chercher"), root("search")), Map.entry(root("erreur"), root("error")),
            Map.entry(root("sante"), root("health")));
    private static final Properties SHIPPED_KEYWORDS = shippedKeywords();

    private final ToolControlProperties properties;
    private final Supplier<ToolCallback[]> tools;
    private Map<String, List<String>> keywords = Map.of();

    @Autowired
    public ToolSelectionService(ToolControlProperties properties, AgentToolRegistry registry,
                                com.kex.agent.harness.HarnessProperties harness) {
        this(properties, registry::callbacks);
        this.keywords = harness.discovery().keywords();
    }

    public ToolSelectionService(ToolControlProperties properties, Supplier<ToolCallback[]> tools) {
        this.properties = properties;
        this.tools = tools;
    }

    public ToolSelectionService(ToolControlProperties properties, AgentToolRegistry registry) {
        this(properties, registry::callbacks);
    }

    public List<ToolCallback> select(String request, Set<String> allowedTools) {
        return select(request, "", allowedTools, Set.of());
    }

    /**
     * @param previous les derniers échanges : ils portent un suivi court (« et l'autre groupe ? »), sans
     *                 l'emporter sur ce que le message demande lui-même
     * @param required les outils que la procédure jointe à la demande cite : les lui dire sans les donner
     *                 laisserait le modèle devant une consigne impossible à suivre
     */
    public List<ToolCallback> select(String request, String previous, Set<String> allowedTools, Set<String> required) {
        List<ToolCallback> authorized = authorized(allowedTools);
        if (!properties.selectionEnabled()) return authorized;
        int limit = properties.maxSelectedTools();
        Set<ToolCallback> chosen = new LinkedHashSet<>();
        authorized.stream().filter(tool -> required.contains(announcedName(tool))).forEach(chosen::add);
        chosen.addAll(rank(request, previous, authorized));
        // Compléter par ordre alphabétique remplissait la liste d'outils sans rapport (« analyze_ast »
        // pour un retard Kafka). Les places libres reviennent aux points d'entrée, et à eux seuls.
        for (String entry : ENTRY_POINTS) {
            authorized.stream().filter(tool -> entry.equals(announcedName(tool))).forEach(chosen::add);
        }
        // Un catalogue dont rien n'est connu ici : mieux vaut quelques outils au hasard qu'aucun.
        if (chosen.isEmpty()) authorized.stream().sorted(BY_NAME).forEach(chosen::add);
        // Le score choisit, il n'ordonne pas : les définitions d'outils ouvrent le préfixe que le
        // fournisseur met en cache, et un même jeu présenté dans un autre ordre en change le début.
        return chosen.stream().limit(limit).sorted(BY_NAME).toList();
    }

    public List<ToolCallback> authorized(Set<String> allowedTools) {
        // Une liste vide signifie aucun outil. Ne pas découvrir les serveurs pour ce cas.
        if (allowedTools != null && allowedTools.isEmpty()) return List.of();
        return Arrays.stream(tools.get())
                .filter(tool -> allowedTools == null || allowedTools.contains(tool.getToolDefinition().name()))
                .toList();
    }

    /** Les outils qui ont un rapport avec la demande, le plus proche d'abord ; vide si aucun n'en a. */
    public List<ToolCallback> rank(String request, List<ToolCallback> authorized, int limit) {
        return rank(request, "", authorized).stream().limit(limit).toList();
    }

    private List<ToolCallback> rank(String request, String previous, List<ToolCallback> authorized) {
        Set<String> asked = words(request);
        Set<String> before = words(previous);
        Map<ToolCallback, Set<String>> terms = new LinkedHashMap<>();
        Map<String, Integer> spread = new HashMap<>();
        for (ToolCallback tool : authorized) {
            Set<String> own = terms(tool);
            terms.put(tool, own);
            own.forEach(term -> spread.merge(term, 1, Integer::sum));
        }
        // Un mot que trente outils partagent (« topic ») distingue moins qu'un mot propre à un seul.
        Map<ToolCallback, Double> scores = new HashMap<>();
        terms.forEach((tool, own) -> scores.put(tool, own.stream().sorted()
                .mapToDouble(term -> (asked.contains(term) ? 1 : before.contains(term) ? PREVIOUS_WEIGHT : 0)
                        / Math.sqrt(spread.get(term))).sum()));
        return authorized.stream().filter(tool -> scores.get(tool) > 0)
                .sorted(Comparator.<ToolCallback>comparingDouble(scores::get).reversed().thenComparing(BY_NAME))
                .toList();
    }

    /** Les descriptions et schémas MCP sont non fiables : ils ne participent pas au score. */
    private Set<String> terms(ToolCallback tool) {
        String name = tool.getToolDefinition().name();
        String announced = announcedName(tool);
        Set<String> terms = new HashSet<>(words(name));
        terms.addAll(words(SHIPPED_KEYWORDS.getProperty(announced)));
        keywords.getOrDefault(name, List.of()).forEach(word -> terms.addAll(words(word)));
        return terms;
    }

    /** Une connexion ajoutée à chaud préfixe ses outils ({@code connexion__outil}) ; le vocabulaire, non. */
    private static String announcedName(ToolCallback tool) {
        String name = tool.getToolDefinition().name();
        int prefix = name.lastIndexOf("__");
        return prefix < 0 ? name : name.substring(prefix + 2);
    }

    private static Set<String> words(String text) {
        if (text == null) return Set.of();
        String normalized = java.text.Normalizer.normalize(text.toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
        Set<String> result = Arrays.stream(normalized.split("[^\\p{L}\\p{N}]+"))
                .filter(word -> word.length() > 1).map(ToolSelectionService::root).collect(Collectors.toSet());
        new ArrayList<>(result).forEach(word -> { if (SYNONYMS.containsKey(word)) result.add(SYNONYMS.get(word)); });
        return result;
    }

    /** « bloquées », « bloqué » et « bloque » sont un seul mot ; rien de plus fin n'est nécessaire ici. */
    private static String root(String word) {
        int end = word.length();
        if (end > 3 && (word.charAt(end - 1) == 's' || word.charAt(end - 1) == 'x')) end--;
        while (end > 3 && word.charAt(end - 1) == 'e') end--;
        return word.substring(0, end);
    }

    private static Properties shippedKeywords() {
        Properties shipped = new Properties();
        try (var reader = new InputStreamReader(Objects.requireNonNull(
                ToolSelectionService.class.getResourceAsStream(KEYWORDS)), StandardCharsets.UTF_8)) {
            shipped.load(reader);
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return shipped;
    }
}
