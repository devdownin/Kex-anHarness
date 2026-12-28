// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.manifest.DocFreshnessReading;
import com.kex.agent.manifest.DocFreshnessService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class InvestigationDocFreshnessTest {

    @TempDir Path directory;

    @Test
    void attache_la_fraicheur_rag_pour_un_component_id_explicite_sans_jamais_le_deviner() {
        var engine = new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), directory),
                new HypothesisEngine(0.85), tenant -> InvestigationBudget.DEFAULT, Set.of(), Clock.systemUTC());
        @SuppressWarnings("unchecked")
        ObjectProvider<InvestigationRunner> runner = mock(ObjectProvider.class);
        DocFreshnessService freshness = mock(DocFreshnessService.class);
        Instant checkedAt = Instant.parse("2026-12-27T21:00:00Z");
        when(freshness.readingForComponent("order-service")).thenReturn(Optional.of(
                new DocFreshnessReading("order-service", "abc1234", "old9999", List.of("DEX"),
                        1, DocFreshnessReading.Status.STALE, checkedAt, "Le commit indexé diffère")));

        var controller = new InvestigationController(engine, runner, Runnable::run, freshness);
        Principal alice = new UsernamePasswordAuthenticationToken("alice", "n/a");

        String withComponent = controller.open(alice, new InvestigationController.OpenRequest(
                "alertmanager", "KafkaLagHigh", Map.of("component_id", "order-service"), Map.of()))
                .getBody().investigation().id();
        String withoutComponent = controller.open(alice, new InvestigationController.OpenRequest(
                "alertmanager", "OrderServiceLag", Map.of(), Map.of()))
                .getBody().investigation().id();

        var summaries = controller.list(alice);
        var enriched = summaries.stream().filter(s -> s.id().equals(withComponent)).findFirst().orElseThrow();
        assertThat(enriched.docFreshness()).isNotNull();
        assertThat(enriched.docFreshness().componentId()).isEqualTo("order-service");
        assertThat(enriched.docFreshness().status()).isEqualTo("STALE");

        var anonymous = summaries.stream().filter(s -> s.id().equals(withoutComponent)).findFirst().orElseThrow();
        assertThat(anonymous.docFreshness()).isNull();

        var endpointStale = controller.docFreshness(alice, withComponent);
        assertThat(endpointStale.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(endpointStale.getBody().status()).isEqualTo("STALE");

        var endpointUnknown = controller.docFreshness(alice, withoutComponent);
        assertThat(endpointUnknown.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(endpointUnknown.getBody().status()).isEqualTo("UNKNOWN");

        assertThat(controller.docFreshness(alice, "inexistant").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
