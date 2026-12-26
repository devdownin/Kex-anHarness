// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Instant;
import java.util.List;

import com.kex.agent.memory.LearningEntry;
import com.kex.agent.skills.SkillAlreadyJudgedException;
import com.kex.agent.supervision.SupervisionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;

@WebMvcTest(MemoryConsolidationController.class)
@AutoConfigureMockMvc(addFilters = false)
class MemoryConsolidationControllerTest {

    @Autowired
    MockMvcTester mvc;

    @MockitoBean
    MemoryConsolidationService consolidation;

    @MockitoBean
    SupervisionService supervision;

    @Test
    void expose_le_rapport_de_consolidation_et_cree_un_brouillon_audite() {
        var report = new MemoryConsolidationService.ConsolidationReport(
                Instant.parse("2026-12-15T10:00:00Z"), "kex-internal",
                List.of(), List.of(), List.of(), List.of());
        given(consolidation.analyze("kex-internal")).willReturn(report);

        assertThat(mvc.get().uri("/api/agent/skills/consolidation"))
                .hasStatusOk()
                .bodyJson()
                .extractingPath("$.owner").isEqualTo("kex-internal");

        LearningEntry draft = new LearningEntry("sk-draft", "kex-internal", "SKILL",
                "Runbook proposé — Lag", "md", "ev", "INC-1", Instant.parse("2026-12-15T10:00:00Z"),
                "PENDING", null, null, null);
        given(consolidation.materializeRunbookDraft("kex-internal", "KafkaConsumerLagHigh")).willReturn(draft);

        assertThat(mvc.post().uri("/api/agent/skills/consolidation/draft-runbook")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"alertName\":\"KafkaConsumerLagHigh\"}"))
                .hasStatus(HttpStatus.CREATED)
                .bodyJson()
                .extractingPath("$.id").isEqualTo("sk-draft");
        verify(supervision).auditAction("Anonyme", "Brouillon de runbook consolidé", "sk-draft : KafkaConsumerLagHigh");
    }

    @Test
    void traduit_les_erreurs_en_400_404_et_409() {
        willThrow(new IllegalStateException("Aucune grappe")).given(consolidation)
                .materializeRunbookDraft("kex-internal", "Inconnue");
        willThrow(new IllegalArgumentException("Invalide")).given(consolidation)
                .materializeRunbookDraft("kex-internal", "Bad");
        LearningEntry rejected = new LearningEntry("sk-old", "kex-internal", "SKILL", "T", "M", "E",
                null, Instant.parse("2026-12-15T10:00:00Z"), "REJECTED", "admin",
                Instant.parse("2026-12-15T10:00:00Z"), "non");
        willThrow(new SkillAlreadyJudgedException(rejected)).given(consolidation)
                .materializeRunbookDraft("kex-internal", "DejaRejetee");

        assertThat(mvc.post().uri("/api/agent/skills/consolidation/draft-runbook")
                .contentType(MediaType.APPLICATION_JSON).content("{\"alertName\":\"Inconnue\"}"))
                .hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.post().uri("/api/agent/skills/consolidation/draft-runbook")
                .contentType(MediaType.APPLICATION_JSON).content("{\"alertName\":\"Bad\"}"))
                .hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.post().uri("/api/agent/skills/consolidation/draft-runbook")
                .contentType(MediaType.APPLICATION_JSON).content("{\"alertName\":\"DejaRejetee\"}"))
                .hasStatus(HttpStatus.CONFLICT);
    }
}
