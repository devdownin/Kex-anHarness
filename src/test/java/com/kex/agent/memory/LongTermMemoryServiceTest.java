// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import com.kex.agent.agent.AgentEvent;
import com.kex.agent.skills.Charter;
import com.kex.agent.skills.CharterService;
import com.kex.agent.skills.SkillsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class LongTermMemoryServiceTest {

    private static final MemoryProperties.Skills SKILLS =
            new MemoryProperties.Skills(5, 3000, Duration.ofDays(90));

    private final LearningRepository repository = mock(LearningRepository.class);
    private final SkillsService skills = mock(SkillsService.class);
    private final CharterService charter = mock(CharterService.class);
    private final MemoryProperties properties = new MemoryProperties(true, 100, 1000, Duration.ofDays(7), SKILLS);
    private final Clock clock = Clock.fixed(Instant.parse("2026-09-20T12:00:00Z"), ZoneId.of("UTC"));
    private LongTermMemoryService service;

    @BeforeEach
    void setUp() {
        given(charter.current(any())).willReturn(Charter.NONE);
        service = new LongTermMemoryService(repository, skills, charter, properties, clock);
    }

    @Test
    void records_completion_without_inventing_success_or_proposing_procedure() {
        AgentEvent.ToolCall call = new AgentEvent.ToolCall("kex_list_topics", 10L, false);

        service.recordSuccessfulTask("user1", "conv-1", "list topics", "found 5 topics", List.of(call));

        verify(repository).add(any(LearningEntry.class));
        org.mockito.Mockito.verifyNoInteractions(skills);
    }

    @Test
    void fetches_summaries_and_context_and_forgets() {
        LearningEntry summary = new LearningEntry("s-1", "user1", "SUMMARY", "title", "Markdown summary",
                "evidence", "conv-1", clock.instant(), "READY", null, null, null);

        given(repository.list("user1", "SUMMARY", clock.instant().minus(properties.retention())))
                .willReturn(List.of(summary));
        given(skills.approved("user1")).willReturn(List.of());
        given(repository.delete("user1", "s-1")).willReturn(true);

        assertThat(service.summaries("user1")).containsExactly(summary);
        assertThat(service.context("user1")).doesNotContain("Markdown summary");
        assertThat(service.forget("user1", "s-1")).isTrue();
    }

    @Test
    void masque_les_secrets_dans_les_resumes_et_taches_verifiees() {
        var captor = org.mockito.ArgumentCaptor.forClass(LearningEntry.class);
        service.recordSuccessfulTask("user1", "conv-sec",
                "Vérifier https://broker.local?token=TokSecret1234",
                "Contact ops@example.org, Authorization: Bearer abcdefghijklmnopqrstuvwxyz",
                List.of());
        verify(repository).add(captor.capture());
        assertThat(captor.getValue().title()).doesNotContain("TokSecret1234").contains("[MASQUÉ:url_query_secret]");
        assertThat(captor.getValue().markdown())
                .doesNotContain("TokSecret1234", "ops@example.org", "abcdefghijklmnopqrstuvwxyz")
                .contains("[MASQUÉ:url_query_secret]", "[MASQUÉ:email]", "[MASQUÉ:authorization]");

        var step = new com.kex.agent.execution.TaskPlan.Step("s1", "Vérifier ops@example.org", "kex:describe",
                java.util.Map.of("url", "https://api.local?api_key=SecretKey9876",
                        "nested", List.of("password=Hunter2Pass", 42),
                        "meta", java.util.Map.of("contact", "admin@example.org")),
                List.of(), null);
        var plan = new com.kex.agent.execution.TaskPlan("Audit https://api.local?token=ObjTok555",
                List.of("Précondition ops@example.org"), List.of(step));
        var result = new com.kex.agent.execution.DurableTask.StepResult("s1",
                com.kex.agent.execution.DurableTask.StepStatus.VERIFIED,
                "out", "sha256-abc", clock.instant(), "OK pour ops@example.org");
        var task = new com.kex.agent.execution.DurableTask("t-1", "user1", "alice", 1L, plan, "fp-1",
                com.kex.agent.execution.DurableTask.Status.VERIFIED, List.of(result),
                "alice", "v1", "w1", null, clock.instant(), clock.instant(), "ok");
        given(repository.list("user1", "SUMMARY", Instant.EPOCH)).willReturn(List.of());

        service.recordVerifiedTask(task);

        var verifiedCaptor = org.mockito.ArgumentCaptor.forClass(LearningEntry.class);
        verify(repository, org.mockito.Mockito.times(2)).add(verifiedCaptor.capture());
        LearningEntry verified = verifiedCaptor.getAllValues().get(1);
        assertThat(verified.markdown())
                .doesNotContain("SecretKey9876", "Hunter2Pass", "admin@example.org", "ObjTok555", "ops@example.org")
                .contains("[MASQUÉ:url_query_secret]", "[MASQUÉ:secret]", "[MASQUÉ:email]");
        assertThat(verified.verification().parameters().toString())
                .doesNotContain("SecretKey9876", "Hunter2Pass", "admin@example.org");
    }
}
