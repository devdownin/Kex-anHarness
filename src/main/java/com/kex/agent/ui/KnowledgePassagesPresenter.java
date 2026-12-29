// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import static com.kex.agent.ui.A2ui.basic;
import static com.kex.agent.ui.A2ui.kex;
import static com.kex.agent.ui.A2ui.path;
import static com.kex.agent.ui.ExplorerViews.column;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * Les passages qu'Argos RAG a trouvés ({@code spectra_search}, {@code spectra_ask}) : de quoi relire la
 * source d'une réponse sans quitter la conversation. La vue dit ce qui a été trouvé, pas ce que la
 * réponse a cité : le modèle a pu n'en retenir aucun.
 */
@Component
public class KnowledgePassagesPresenter implements SurfacePresenter {

    static final String SEARCH = "spectra_search";
    static final String ASK = "spectra_ask";
    static final int MAX_EXCERPT = 500;

    private static final List<Map<String, Object>> COLUMNS = List.of(
            column("rank", "Rang", "number"),
            Map.of("key", "document", "label", "Document", "kind", "link", "hrefKey", "href"),
            column("section", "Section", "text"),
            column("excerpt", "Passage", "text"));

    @Override
    public String tool() {
        return SEARCH;
    }

    @Override
    public Set<String> tools() {
        return Set.of(SEARCH, ASK);
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        JsonNode list = result == null ? null : result.path("passages").isArray() ? result.get("passages")
                : result.has("answer") ? result.get("sources") : null;
        if (list == null || !list.isArray()) return Optional.empty();
        List<JsonNode> passages = ExplorerViews.objects(list);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode passage : passages.subList(0, Math.min(limits.maxRows(), passages.size()))) rows.add(row(passage));

        Map<String, Object> model = new LinkedHashMap<>();
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("header", "note", "passages", "scope")));
        components.add(basic("header", "Row", "children", List.of("title", "collection"), "align", "center"));
        components.add(kex("title", "Title", "text", "Passages trouvés dans les documents"));
        components.add(basic("collection", "Text", "text", path("/collection"), "variant", "caption"));
        components.add(basic("note", "Text", "text", path("/note")));
        components.add(kex("passages", "DataTable", "rows", path("/passages"), "note", path("/passagesNote"),
                "columns", COLUMNS));
        components.add(basic("scope", "Text", "text", path("/scope"), "variant", "caption"));
        String collection = text(result, "collection");
        model.put("collection", collection == null ? "" : "Collection " + collection);
        model.put("note", textOr(result, "note", ""));
        model.put("passages", rows);
        model.put("passagesNote", rows.isEmpty() ? "Aucun passage trouvé dans cette collection."
                : hidden(passages.size() - rows.size(), "passage", "passages", false, "kex.ui.a2ui.max-rows"));
        model.put("scope", rows.isEmpty() ? "" : "Ces passages ont été trouvés par la recherche ; la réponse ne les cite pas forcément tous.");
        return Optional.of(new Presentation(components, model));
    }

    private static Map<String, Object> row(JsonNode passage) {
        String excerpt = textOr(passage, "text", "").strip();
        boolean cut = excerpt.length() > MAX_EXCERPT || passage.path("textTruncated").asBoolean(false);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("rank", number(passage.get("rank")));
        row.put("document", textOr(passage, "sourceFile", textOr(passage, "documentId", "document non nommé")));
        row.put("href", text(passage, "sourceUrl"));
        row.put("section", text(passage, "section"));
        row.put("excerpt", cut ? excerpt.substring(0, Math.min(MAX_EXCERPT, excerpt.length())) + "…" : excerpt);
        return row;
    }
}
