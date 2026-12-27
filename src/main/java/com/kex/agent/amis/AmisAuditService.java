// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Clock;
import java.util.Comparator;
import java.util.List;

import com.kex.agent.amis.AmisModels.AuditEntry;
import com.kex.agent.amis.AmisModels.AuditIntegrity;

/**
 * Service d'audit chaîné par SHA-256 pour AMIS (§15). Chaque locataire possède sa propre chaîne
 * d'empreintes ; toute altération ou suppression intermédiaire est détectée par
 * {@link #verifyIntegrity(String)}.
 */
public final class AmisAuditService {

    private static final String GENESIS_HASH = "0".repeat(64);

    private final AmisStore store;
    private final Clock clock;

    public AmisAuditService(AmisStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    public AuditEntry record(String tenantId, String actor, String action, String targetType,
                             String targetId, String reason, String details) {
        return store.appendAudit(tenantId, actor == null ? "system" : actor, action, targetType,
                targetId, reason, details, clock.instant());
    }

    public List<AuditEntry> list(String tenantId, int limit) {
        return store.listAudit(tenantId, limit);
    }

    public AuditIntegrity verifyIntegrity(String tenantId) {
        List<AuditEntry> ordered = store.listAudit(tenantId, 100_000).stream()
                .sorted(Comparator.comparingLong(AuditEntry::seq))
                .toList();
        String expectedPrev = GENESIS_HASH;
        long expectedSeq = 1L;
        for (AuditEntry entry : ordered) {
            if (entry.seq() != expectedSeq) {
                return new AuditIntegrity(false, expectedSeq - 1, entry.seq(),
                        "Rupture de numérotation au rang " + entry.seq() + " (attendu " + expectedSeq + ")");
            }
            if (!expectedPrev.equals(entry.previousHash())) {
                return new AuditIntegrity(false, expectedSeq - 1, entry.seq(),
                        "Empreinte précédente divergente au rang " + entry.seq());
            }
            String recomputed = InMemoryAmisStore.computeAuditHash(
                    entry.seq(), entry.tenantId(), entry.actor(), entry.action(), entry.targetType(),
                    entry.targetId(), entry.reason(), entry.details(), entry.occurredAt(), entry.previousHash());
            if (!recomputed.equals(entry.entryHash())) {
                return new AuditIntegrity(false, expectedSeq - 1, entry.seq(),
                        "Empreinte altérée au rang " + entry.seq());
            }
            expectedPrev = entry.entryHash();
            expectedSeq++;
        }
        return new AuditIntegrity(true, ordered.size(), null, "Chaîne d'audit intègre");
    }
}
