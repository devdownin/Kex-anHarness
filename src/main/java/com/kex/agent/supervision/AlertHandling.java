// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

/**
 * Le suivi humain résumé sur l'alerte : qui s'en occupe, et ce qui a été dit en dernier.
 *
 * @param pendingHandover relais posé que personne n'a encore pris, {@code null} sinon
 */
public record AlertHandling(String episodeId, String owner, AlertNote pendingHandover, AlertNote lastNote,
                            int noteCount) {
}
