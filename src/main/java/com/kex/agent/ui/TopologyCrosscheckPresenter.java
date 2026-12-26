// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import static com.kex.agent.ui.A2ui.basic;
import static com.kex.agent.ui.A2ui.kex;
import static com.kex.agent.ui.A2ui.path;
import static com.kex.agent.ui.AuditFields.abbreviated;
import static com.kex.agent.ui.AuditFields.column;
import static com.kex.agent.ui.ToolResultFields.hidden;

/**
 * La vue de {@code kafka_topology_crosscheck} : topics déclarés dans le code contre topics du cluster.
 *
 * <p>Ce que la vue s'interdit, chaque point tenu par un test :
 * <ul>
 *   <li>titrer « absent » ou « inutilisé » — les colonnes disent « non retrouvé », et la phrase « un
 *       relevé partiel ne prouve pas une absence » est toujours là ;</li>
 *   <li>taire ce qui n'a pas été résolu — chaque référence non lue est listée, avec son fichier ;</li>
 *   <li>compter un cluster illisible comme vide — son nombre de topics est alors non mesuré.</li>
 * </ul>
 */
@Component
public class TopologyCrosscheckPresenter implements SurfacePresenter {

    static final String TOOL = "kafka_topology_crosscheck";

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        if (result == null || result.has("error") || !result.path("declared").isArray()
                || !result.path("cluster").isObject()) {
            return Optional.empty();
        }
        int rows = limits.maxRows();
        JsonNode cluster = result.get("cluster");
        boolean clusterRead = cluster.path("read").asBoolean(false);
        boolean absenceConclusive = result.path("conclusive").path("absence").asBoolean(false);
        boolean unreferencedConclusive = result.path("conclusive").path("unreferenced").asBoolean(false);
        int unresolved = result.path("unresolved").size();

        Map<String, Object> model = new LinkedHashMap<>();
        JsonNode source = result.path("source");
        String commit = source.path("commit").asText("");
        model.put("source", "Dépôt " + source.path("location").asText("non précisé")
                + (commit.isEmpty() ? ", commit non rendu" : ", commit " + abbreviated(commit))
                + " — lu par Argos Architect ; cluster lu par Argos Explorer.");
        model.put("partial", partial(result, cluster, clusterRead, unresolved));
        model.put("declaredCount", Map.of("measured", true, "value", result.get("declared").size()));
        model.put("unresolvedCount", Map.of("measured", true, "value", unresolved));
        model.put("clusterCount", clusterRead ? Map.of("measured", true, "value", cluster.path("topics").asInt(0))
                : Map.of("measured", false, "reason", cluster.path("unavailable").asText("cluster non lu")));

        Map<String, JsonNode> sites = new LinkedHashMap<>();
        result.get("declared").forEach(entry -> sites.put(entry.path("topic").asText(), entry.path("sites")));
        List<Map<String, Object>> present = topics(result.path("declaredPresent"), sites, rows);
        List<Map<String, Object>> missing = topics(result.path("declaredNotFound"), sites, rows);
        List<Map<String, Object>> unreferenced = topics(result.path("presentNotFoundInCode"), Map.of(), rows);
        model.put("present", present);
        model.put("presentNote", note(present, result.path("declaredPresent").size(),
                result.get("declared").isEmpty() ? "Aucun topic nommé en clair dans le code lu." : "Aucun topic déclaré n'est dans le cluster."));
        model.put("missing", missing);
        model.put("missingCaption", absenceConclusive ? "Déclarés, non retrouvés dans le cluster"
                : "Déclarés, non retrouvés dans le relevé partiel du cluster");
        model.put("missingNote", !clusterRead ? "Cluster non lu : rien ne peut être dit des topics déclarés."
                : note(missing, result.path("declaredNotFound").size(), "Tous les topics déclarés sont dans le cluster."));
        model.put("unreferenced", unreferenced);
        model.put("unreferencedCaption", "Présents, non retrouvés dans le code lu"
                + (unreferencedConclusive ? "" : " (des références n'ont pas pu être résolues)"));
        model.put("unreferencedNote", note(unreferenced, result.path("presentNotFoundInCode").size(),
                clusterRead ? "Chaque topic du cluster est nommé dans le code." : "Cluster non lu."));
        List<Map<String, Object>> pending = new ArrayList<>();
        result.path("unresolved").forEach(site -> {
            if (pending.size() >= rows) return;
            pending.add(Map.of("site", site.path("path").asText("") + ":" + site.path("line").asInt(0),
                    "symbol", site.path("symbol").asText(""), "reason", site.path("reason").asText("")));
        });
        model.put("unresolved", pending);
        model.put("unresolvedNote", unresolved == 0 ? "Toutes les références lues donnent un nom de topic."
                : hidden(unresolved - pending.size(), "référence", "références", true, "kex.ui.a2ui.max-rows"));

        flows(result.path("flows"), rows, model);

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("title", "source", "partial", "counts",
                "present", "missing", "unreferenced", "unresolved", "flows", "undeclared")));
        components.add(kex("title", "Title", "text", "Topologie déclarée et topologie observée"));
        components.add(basic("source", "Text", "text", path("/source"), "variant", "caption"));
        components.add(basic("partial", "Text", "text", path("/partial")));
        components.add(basic("counts", "Row", "children", List.of("declared_count", "cluster_count", "unresolved_count")));
        components.add(kex("declared_count", "MeasuredValue", "label", "Topics nommés dans le code",
                "value", path("/declaredCount")));
        components.add(kex("cluster_count", "MeasuredValue", "label", "Topics dans le cluster",
                "value", path("/clusterCount")));
        components.add(kex("unresolved_count", "MeasuredValue", "label", "Références non résolues",
                "value", path("/unresolvedCount")));
        components.add(kex("present", "DataTable", "caption", "Déclarés et présents", "rows", path("/present"),
                "note", path("/presentNote"), "columns", topicColumns()));
        components.add(kex("missing", "DataTable", "caption", path("/missingCaption"), "rows", path("/missing"),
                "note", path("/missingNote"), "columns", topicColumns()));
        components.add(kex("unreferenced", "DataTable", "caption", path("/unreferencedCaption"),
                "rows", path("/unreferenced"), "note", path("/unreferencedNote"),
                "columns", List.of(column("topic", "Topic", "text"))));
        components.add(kex("unresolved", "DataTable", "caption", "Références que le croisement n'a pas pu lire",
                "rows", path("/unresolved"), "note", path("/unresolvedNote"), "columns", List.of(
                        column("site", "Fichier", "text"), column("symbol", "Classe", "text"),
                        column("reason", "Pourquoi", "text"))));
        components.add(kex("flows", "DataTable", "caption", "Flux du code face au cluster, par service",
                "rows", path("/flows"), "note", path("/flowsNote"), "columns", List.of(
                        column("service", "Service", "text"), column("role", "Rôle", "text"),
                        column("topic", "Topic", "text"), column("groups", "Groupe(s) du code", "text"),
                        column("finding", "Constat", "text"))));
        components.add(kex("undeclared", "DataTable", "caption", path("/undeclaredCaption"),
                "rows", path("/undeclared"), "note", path("/undeclaredNote"), "columns", List.of(
                        column("topic", "Topic", "text"), column("group", "Groupe", "text"),
                        column("state", "État", "text"))));
        return Optional.of(new Presentation(components, model));
    }

    /** Le croisement par service : absent ou illisible, il le dit au lieu de montrer des tableaux vides. */
    static void flows(JsonNode flows, int max, Map<String, Object> model) {
        List<Map<String, Object>> rows = new ArrayList<>();
        List<Map<String, Object>> undeclared = new ArrayList<>();
        model.put("flows", rows);
        model.put("undeclared", undeclared);
        if (!flows.path("read").asBoolean(false)) {
            String why = flows.path("reason").asText("croisement par service non rendu");
            model.put("flowsNote", "Flux par service non croisés : " + why + ".");
            model.put("undeclaredCaption", "Groupes vus, non déclarés dans le code lu");
            model.put("undeclaredNote", "Flux par service non croisés.");
            return;
        }
        flows.path("rows").forEach(row -> {
            if (rows.size() >= max) return;
            List<String> groups = new ArrayList<>();
            row.path("groups").forEach(group -> groups.add(group.asText()));
            rows.add(Map.of("service", row.path("service").asText(""), "role", row.path("role").asText(""),
                    "topic", row.path("topic").asText(""),
                    "groups", row.path("role").asText("").equals("consomme")
                            ? (groups.isEmpty() ? "non lu" : String.join(", ", groups)) : "—",
                    "finding", row.path("finding").asText("")));
        });
        flows.path("undeclaredGroups").forEach(row -> {
            if (undeclared.size() >= max) return;
            undeclared.add(Map.of("topic", row.path("topic").asText(""), "group", row.path("group").asText(""),
                    "state", row.path("state").asText("")));
        });
        int total = flows.path("rows").size();
        List<String> notes = new ArrayList<>();
        notes.add(total == 0 ? "Aucun flux nommé dans le code lu."
                : hidden(total - rows.size(), "flux", "flux", false, "kex.ui.a2ui.max-rows"));
        JsonNode notRead = flows.path("lagTopicsNotRead");
        if (notRead.size() > 0) {
            notes.add(notRead.size() + " topic(s) au-delà de kex.agent.kafka.topology-crosscheck.max-lag-topics : "
                    + "leurs groupes n'ont pas été relevés.");
        }
        model.put("flowsNote", String.join(" ", notes.stream().filter(n -> !n.isBlank()).toList()));
        boolean conclusive = flows.path("conclusive").path("undeclared").asBoolean(false);
        int unnamed = flows.path("unnamedGroups").asInt(0);
        model.put("undeclaredCaption", "Groupes vus, non déclarés dans le code lu"
                + (conclusive ? "" : " (relevé du code partiel)"));
        int totalUndeclared = flows.path("undeclaredGroups").size();
        String undeclaredNote = totalUndeclared == 0 ? "Chaque groupe vu sur ces topics est déclaré dans le code."
                : hidden(totalUndeclared - undeclared.size(), "groupe", "groupes", false, "kex.ui.a2ui.max-rows");
        if (unnamed > 0) {
            undeclaredNote = (undeclaredNote.isBlank() ? "" : undeclaredNote + " ")
                    + unnamed + " identifiant(s) de groupe du code n'ont pas pu être lus : un groupe listé ici peut être l'un d'eux.";
        }
        model.put("undeclaredNote", undeclaredNote);
    }

    /** La phrase de tête : toujours la règle, puis ce qui rend ce relevé-ci partiel. */
    private static String partial(JsonNode result, JsonNode cluster, boolean clusterRead, int unresolved) {
        List<String> reasons = new ArrayList<>();
        if (!clusterRead) reasons.add("le cluster n'a pas été lu (" + cluster.path("unavailable").asText("") + ")");
        else if (!cluster.path("complete").asBoolean(false)) reasons.add("la liste des topics du cluster est partielle");
        if (unresolved > 0) reasons.add(unresolved + " référence(s) du code n'ont pas de nom de topic lisible");
        if (result.path("codeTruncated").asBoolean(false)) reasons.add("Argos Architect a plafonné le relevé du code");
        String rule = "Un relevé partiel ne prouve pas une absence.";
        return reasons.isEmpty() ? rule + " Ici, les deux relevés sont complets."
                : rule + " Ici : " + String.join(" ; ", reasons) + ".";
    }

    private static List<Map<String, Object>> topics(JsonNode names, Map<String, JsonNode> sites, int rows) {
        List<Map<String, Object>> list = new ArrayList<>();
        names.forEach(name -> {
            if (list.size() >= rows) return;
            List<String> where = new ArrayList<>();
            sites.getOrDefault(name.asText(), com.fasterxml.jackson.databind.node.MissingNode.getInstance())
                    .forEach(site -> where.add(site.path("path").asText("") + ":" + site.path("line").asInt(0)
                            + (site.hasNonNull("role") ? " (" + site.get("role").asText() + ")" : "")));
            list.add(Map.of("topic", name.asText(), "sites", String.join(", ", where)));
        });
        return list;
    }

    private static String note(List<Map<String, Object>> shown, int total, String empty) {
        return total == 0 ? empty : hidden(total - shown.size(), "topic", "topics", false, "kex.ui.a2ui.max-rows");
    }

    private static List<Map<String, Object>> topicColumns() {
        return List.of(column("topic", "Topic", "text"), column("sites", "Nommé dans", "text"));
    }

    @Override
    public List<SurfaceAction> actions(String tool, JsonNode result, Map<String, Object> arguments) {
        // Outil interne à Kex, sans connexion MCP : le bouton Rafraîchir ne saurait où le relancer.
        return List.of();
    }
}
