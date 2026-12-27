// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.TokenBudgetService;
import com.kex.agent.mcp.McpToolCatalog;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.tracing.Tracer;
import org.springframework.context.ApplicationEventPublisher;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Fabrique de test pour exposer un {@link SupervisionService} réel hors package {@code supervision}. */
public final class SupervisionTestSupport {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-27T15:00:00Z"), ZoneOffset.UTC);

    private SupervisionTestSupport() {
    }

    public static SupervisionService service(Path storeFile, List<MonitoredProcess> staticProcesses) {
        Thresholds thresholds = new Thresholds(1000, 5.0, Duration.ofMinutes(5), 50, Duration.ofMinutes(15));
        SupervisionProperties properties = new SupervisionProperties(true, staticProcesses, ExecutionMode.SUPERVISED,
                0.85, thresholds, Map.of(), Map.of(), Map.of(), 200, Duration.ofMinutes(30), Duration.ofMinutes(15),
                new SupervisionProperties.Schedule(false, Duration.ofMinutes(5), Duration.ofMinutes(10),
                        new SupervisionProperties.Adaptive(false, Duration.ofMinutes(5), Duration.ofMinutes(30))),
                new SupervisionProperties.AutoAdjust(true, 5, 0.5, 0.05),
                new SupervisionProperties.Learning(true, 3, Duration.ofDays(30)),
                new SupervisionProperties.Correlation(true, 3), false);
        WebhookNotifier notifier = mock(WebhookNotifier.class);
        when(notifier.send(any(), any())).thenReturn(Optional.empty());
        return new SupervisionService(mock(AgentService.class), mock(McpToolCatalog.class), properties, CLOCK,
                () -> false, mock(Tracer.class),
                CircuitBreakerRegistry.ofDefaults(), new InMemoryAuditRepository(200), notifier,
                mock(TokenBudgetService.class), mock(ApplicationEventPublisher.class),
                new InMemorySupervisionStateRepository(200),
                new FileProcessDefinitionRepository(new ObjectMapper(), storeFile));
    }

    public static MonitoredProcess createManualProcess(SupervisionService service, String id, String name,
                                                       String description, String hint, String actor) {
        return service.createProcess(new ProcessCreationRequest(id, name, description, hint, null), actor);
    }
}
