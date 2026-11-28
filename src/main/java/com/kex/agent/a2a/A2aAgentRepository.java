// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.util.List;
import java.util.Optional;

/** Persistance des agents A2A enregistrés (fichier chiffré par défaut, JDBC sous shared-memory). */
public interface A2aAgentRepository {

    List<A2aAgentRecord> findAll();

    Optional<A2aAgentRecord> findById(String id);

    void save(A2aAgentRecord record);

    boolean deleteById(String id);
}
