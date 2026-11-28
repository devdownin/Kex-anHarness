// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.util.List;
import java.util.Optional;

/** Persistance durable des délégations A2A, isolée par locataire ({@code owner}). */
public interface A2aDelegationRepository {

    List<A2aDelegationRecord> list(String owner);

    Optional<A2aDelegationRecord> findById(String owner, String id);

    Optional<A2aDelegationRecord> findByIdempotencyKey(String owner, String idempotencyKey);

    void create(A2aDelegationRecord record);

    /** Remplace de façon optimiste uniquement si la révision stockée vaut {@code expectedRevision}. */
    boolean replace(A2aDelegationRecord record, long expectedRevision);
}
