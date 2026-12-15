// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

/**
 * Ce qui empêche deux départs autonomes du même cycle. En multi-instance, une ligne en base
 * ({@link JdbcCycleLock}) ; sur une instance unique déclarée comme telle, la mémoire du processus
 * ({@link LocalCycleLock}).
 *
 * <p>Public pour les autres départs autonomes (rattrapage des manifestes ARGOS) : chacun prend un
 * verrou à son nom, jamais celui du cycle, qui ne doit pas attendre un rattrapage.
 */
public interface CycleLock {

    boolean acquire();

    void release();
}
