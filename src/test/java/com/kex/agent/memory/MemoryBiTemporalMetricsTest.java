// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MemoryBiTemporalMetricsTest {

    private static final Instant NOW = Instant.parse("2026-10-20T12:00:00Z");

    @Test
    void enregistre_les_conflits_bitemporels_et_les_modes_de_lecture() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MemoryProperties props = new MemoryProperties(true, 100, 500, Duration.ofDays(30),
                new MemoryProperties.Skills(5, 3, 3000, Duration.ofDays(90),
                        new MemoryProperties.Probe(Set.of()), 12000));
        MemoryService service = new MemoryService(new InMemoryMemoryRepository(100), props,
                Clock.fixed(NOW, ZoneOffset.UTC), null, registry);

        service.remember("ops", "retention_days = 7", null, "c1");
        String reply = service.remember("ops", "retention_days = 14", null, "c2");
        assertThat(reply).contains("Conflit potentiel");

        service.recall("ops");
        service.recallAt("ops", NOW.minusSeconds(60));

        assertThat(registry.get("kex.memory.bitemporal.conflicts").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("kex.memory.bitemporal.reads").tag("mode", "current").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("kex.memory.bitemporal.reads").tag("mode", "as_of").counter().count()).isEqualTo(1.0);
    }
}
