// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.investigation.FileInvestigationRepository;
import com.kex.agent.investigation.HypothesisEngine;
import com.kex.agent.investigation.InvestigationBudget;
import com.kex.agent.investigation.InvestigationEngine;
import com.kex.agent.supervision.CycleLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ForecastPreInvestigationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-27T21:00:00Z");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir Path directory;

    private InvestigationEngine newEngine() {
        return new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), directory),
                new HypothesisEngine(0.85), tenant -> InvestigationBudget.DEFAULT, Set.of(),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void ouvre_et_deduplique_une_pre_investigation_pour_les_seuls_depassements_actifs() throws Exception {
        ForecastViewService forecasts = mock(ForecastViewService.class);
        JsonNode data = JSON.readTree("""
                [
                  {
                    "environment": "prod",
                    "metricId": "orders-lag",
                    "windowEndAt": 1766872800000,
                    "generatedAt": 1766869200000,
                    "threshold": {
                      "seriesId": "prod:orders-lag",
                      "breached": true,
                      "direction": "ABOVE",
                      "threshold": 5000.0,
                      "visibility": "ACTIVE"
                    }
                  },
                  {
                    "environment": "prod",
                    "metricId": "shadow-lag",
                    "windowEndAt": 1766872800000,
                    "generatedAt": 1766869200000,
                    "threshold": {
                      "seriesId": "prod:shadow-lag",
                      "breached": true,
                      "direction": "ABOVE",
                      "threshold": 100.0,
                      "visibility": "SHADOW"
                    }
                  },
                  {
                    "environment": "prod",
                    "metricId": "visible-only",
                    "windowEndAt": 1766872800000,
                    "generatedAt": 1766869200000,
                    "threshold": {
                      "seriesId": "prod:visible-only",
                      "breached": true,
                      "direction": "ABOVE",
                      "threshold": 100.0,
                      "visibility": "VISIBLE"
                    }
                  }
                ]
                """);
        JsonNode complete = JSON.readTree("""
                {"complete": true, "stopReason": "COMPLETE"}
                """);
        when(forecasts.breaches()).thenReturn(new ForecastViewService.Read(data, complete, JSON.createArrayNode(), false, null));

        InvestigationEngine engine = newEngine();
        var props = new ForecastPreInvestigationProperties(true, Duration.ofMinutes(5), "default");
        var service = new ForecastPreInvestigationService(forecasts, engine, props, Clock.fixed(NOW, ZoneOffset.UTC));

        var first = service.checkNow();
        assertThat(first).hasSize(1);
        assertThat(first.getFirst().seriesId()).isEqualTo("prod:orders-lag");
        assertThat(first.getFirst().attached()).isFalse();
        assertThat(engine.list("default")).hasSize(1);

        var second = service.checkNow();
        assertThat(second).hasSize(1);
        assertThat(second.getFirst().attached()).isTrue();
        assertThat(second.getFirst().investigationId()).isEqualTo(first.getFirst().investigationId());
        assertThat(service.lastTriggered()).hasSize(1);

        var controller = new ForecastPreInvestigationController(service);
        var viaHttp = controller.trigger(new UsernamePasswordAuthenticationToken("alice", "n/a"));
        assertThat(viaHttp).hasSize(1);
    }

    @Test
    void n_ouvre_rien_sur_un_releve_indisponible_tronque_ou_incomplet() throws Exception {
        ForecastViewService forecasts = mock(ForecastViewService.class);
        InvestigationEngine engine = newEngine();
        var props = new ForecastPreInvestigationProperties(true, Duration.ofMinutes(5), "default");
        var service = new ForecastPreInvestigationService(forecasts, engine, props, Clock.fixed(NOW, ZoneOffset.UTC));

        when(forecasts.breaches()).thenReturn(ForecastViewService.Read.failed("Explorer hors ligne"));
        assertThat(service.checkNow()).isEmpty();

        JsonNode incomplete = JSON.readTree("""
                {"complete": false, "stopReason": "TIMEOUT"}
                """);
        when(forecasts.breaches()).thenReturn(new ForecastViewService.Read(
                JSON.createArrayNode(), incomplete, JSON.createArrayNode(), false, null));
        assertThat(service.checkNow()).isEmpty();

        JsonNode complete = JSON.readTree("""
                {"complete": true, "stopReason": "COMPLETE"}
                """);
        when(forecasts.breaches()).thenReturn(new ForecastViewService.Read(
                JSON.createArrayNode(), complete, JSON.createArrayNode(), true, null));
        assertThat(service.checkNow()).isEmpty();
        assertThat(engine.list("default")).isEmpty();
    }

    @Test
    void le_planificateur_respecte_le_verrou_et_le_libere_en_cas_d_erreur() {
        ForecastPreInvestigationService service = mock(ForecastPreInvestigationService.class);
        CycleLock busy = mock(CycleLock.class);
        when(busy.acquire()).thenReturn(false);

        new ForecastPreInvestigationScheduler(service, busy).tick();
        verify(service, never()).checkNow();
        verify(busy, never()).release();

        CycleLock free = mock(CycleLock.class);
        when(free.acquire()).thenReturn(true);
        when(service.checkNow()).thenThrow(new IllegalStateException("panne"));

        new ForecastPreInvestigationScheduler(service, free).tick();
        verify(free).release();
    }
}
