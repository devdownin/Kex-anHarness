// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import com.fasterxml.jackson.databind.JsonNode;
import com.kex.agent.amis.AmisModels.FormatType;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.ParseResult;
import com.kex.agent.amis.AmisModels.ParserSupportResult;

/**
 * Contrat pur et sans effet de bord d'un parseur de payload d'alerte AMIS (§8.1). Aucune I/O ni
 * accès à l'horloge système : garantit le déterminisme du replay et du mode {@code SHADOW}.
 */
public interface AlertPayloadParser {

    record ParseContext(MonitoringSource source, int maxAlertsPerPayload) {}

    String parserId();

    String parserVersion();

    /** Plus petit = priorité plus haute dans la résolution déterministe (§8.2). */
    int priority();

    FormatType formatType();

    ParserSupportResult supports(JsonNode payload, MonitoringSource source);

    ParseResult parse(JsonNode payload, ParseContext context);
}
