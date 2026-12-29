// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

/** Modification demandée sur une connexion écrite dans la configuration : la console ne peut que la lire. */
public class DeclaredMcpServerException extends RuntimeException {

    public DeclaredMcpServerException(String connection) {
        super("La connexion MCP « " + connection + " » est déclarée dans la configuration de l'agent : "
                + "elle se modifie là, pas dans la console");
    }
}
