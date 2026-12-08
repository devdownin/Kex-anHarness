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
import static com.kex.agent.ui.AuditFields.counted;
import static com.kex.agent.ui.AuditFields.fileColumns;
import static com.kex.agent.ui.ToolResultFields.text;

/**
 * La fiche de revue contradictoire d'un audit MyArchitec ({@code export_review_sheet}) : combien de
 * constats et d'exigences attendent un relecteur, et le lien vers la fiche.
 *
 * <p>Ce que la vue s'interdit, chaque point tenu par un test :
 * <ul>
 *   <li>trancher — aucun bouton ne valide, ne conteste ni ne déroge un constat. La fiche se remplit
 *       hors de Kex, et son application ({@code apply_human_review}) réécrit les résultats de l'audit :
 *       elle passe par une décision approuvée, jamais par un clic dans une vue ;</li>
 *   <li>relancer l'export d'un bouton — il réécrit la fiche, et effacerait une revue en cours.</li>
 * </ul>
 */
@Component
public class ReviewSheetPresenter implements SurfacePresenter {

    static final String TOOL = "export_review_sheet";

    private final AuditReportLinks links;

    public ReviewSheetPresenter(AuditReportLinks links) {
        this.links = links;
    }

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        String sheet = result == null ? null : text(result, "review_sheet_path");
        if (sheet == null) return Optional.empty();
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("findings", counted(result.get("findings_count")));
        model.put("requirements", counted(result.get("requirements_count")));
        model.put("files", List.of(links.row("Fiche de revue (YAML)", sheet)));
        model.put("access", links.access());
        model.put("how", "Chaque constat y passe de « pending » à « validated », « contested » ou « waived » "
                + "(une dérogation exige sa raison). L'application de la fiche (apply_human_review) réécrit les "
                + "résultats de l'audit : elle se demande comme une action, et un humain l'approuve.");

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("title", "counts", "how", "access", "files")));
        components.add(kex("title", "Title", "text", "Revue humaine de l'audit"));
        components.add(basic("counts", "Row", "children", List.of("findings", "requirements")));
        components.add(kex("findings", "MeasuredValue", "label", "Constats à relire", "value", path("/findings")));
        components.add(kex("requirements", "MeasuredValue", "label", "Exigences à relire",
                "value", path("/requirements")));
        components.add(basic("how", "Text", "text", path("/how")));
        components.add(basic("access", "Text", "text", path("/access"), "variant", "caption"));
        components.add(kex("files", "DataTable", "caption", "Fiche", "rows", path("/files"), "columns", fileColumns()));
        return Optional.of(new Presentation(components, model));
    }

    @Override
    public List<SurfaceAction> actions(String tool, JsonNode result, Map<String, Object> arguments) {
        return List.of();
    }
}
