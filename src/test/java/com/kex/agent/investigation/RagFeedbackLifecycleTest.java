// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.memory.FileLearningRepository;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.skills.SkillsService;
import com.kex.agent.tools.ToolOutputScrubber;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class RagFeedbackLifecycleTest {

    private static final Instant NOW = Instant.parse("2026-12-27T15:30:00Z");
    private static final Clock FIXED = Clock.fixed(NOW, ZoneOffset.UTC);

    @TempDir
    Path tempDir;

    @Test
    void skills_service_declenche_export_a_lapprobation_et_suppression_au_retrait() {
        FileLearningRepository repo = new FileLearningRepository(
                new ObjectMapper().findAndRegisterModules(), tempDir.resolve("learning.json"), 50);
        SkillsService skills = new SkillsService(repo, FIXED);
        RagFeedbackExporter exporter = new RagFeedbackExporter(
                tempDir.resolve("rag"), true, true, true, new ToolOutputScrubber(), FIXED, null);

        List<String> events = new ArrayList<>();
        skills.onApproved(entry -> {
            exporter.exportRunbook(entry);
            events.add("approved:" + entry.id());
        });
        skills.onRetired(id -> {
            exporter.removeRunbook(id);
            events.add("retired:" + id);
        });

        LearningEntry proposed = skills.propose("equipe-orders", "Runbook Kafka",
                "1. Lire le lag.", "Validé sur incident réel", "conv-1");
        Path expectedFile = tempDir.resolve("rag/runbooks/" + proposed.id() + ".md");
        assertThat(expectedFile).doesNotExist();

        skills.review(proposed.id(), true, "admin", "Validé");
        assertThat(expectedFile).exists();
        assertThat(events).containsExactly("approved:" + proposed.id());

        skills.retire(proposed.id(), "admin", "Obsolète");
        assertThat(expectedFile).doesNotExist();
        assertThat(events).containsExactly("approved:" + proposed.id(), "retired:" + proposed.id());
    }

    @Test
    void skills_service_nexporte_pas_sur_rejet() {
        FileLearningRepository repo = new FileLearningRepository(
                new ObjectMapper().findAndRegisterModules(), tempDir.resolve("learning.json"), 50);
        SkillsService skills = new SkillsService(repo, FIXED);
        RagFeedbackExporter exporter = new RagFeedbackExporter(
                tempDir.resolve("rag"), true, true, true, new ToolOutputScrubber(), FIXED, null);
        skills.onApproved(exporter::exportRunbook);

        LearningEntry proposed = skills.propose("equipe-orders", "Runbook rejeté",
                "1. Faire X.", "Preuve", "conv-2");
        skills.review(proposed.id(), false, "admin", "Non retenu");

        assertThat(tempDir.resolve("rag/runbooks/" + proposed.id() + ".md")).doesNotExist();
        assertThat(exporter.status().runbookFiles()).isZero();
    }

    @Test
    void default_properties_gardent_export_eteint_par_defaut() {
        RagFeedbackProperties defaults = new RagFeedbackProperties(false, null, true, true, true);
        assertThat(defaults.enabled()).isFalse();
        assertThat(defaults.exportDir()).isEqualTo(".kex/rag-feedback");
        assertThat(defaults.includePostmortems()).isTrue();
        assertThat(defaults.includeRunbooks()).isTrue();
        assertThat(defaults.pruneStale()).isTrue();
    }
}
