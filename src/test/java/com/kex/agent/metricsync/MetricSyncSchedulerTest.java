// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import com.kex.agent.supervision.CycleLock;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MetricSyncSchedulerTest {

    private final MetricSyncService sync = mock(MetricSyncService.class);
    private final CycleLock lock = mock(CycleLock.class);

    @Test
    void sans_le_verrou_rien_ne_part() {
        when(lock.acquire()).thenReturn(false);

        new MetricSyncScheduler(sync, lock).tick();

        verify(sync, never()).runCycle();
        verify(lock, never()).release();
    }

    @Test
    void le_verrou_est_rendu_meme_si_le_cycle_echoue() {
        when(lock.acquire()).thenReturn(true);
        doThrow(new IllegalStateException("boom")).when(sync).runCycle();

        new MetricSyncScheduler(sync, lock).tick();

        verify(lock).release();
    }
}
