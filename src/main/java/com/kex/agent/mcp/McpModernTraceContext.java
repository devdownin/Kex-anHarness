// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.util.HashMap;
import java.util.Map;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import io.modelcontextprotocol.common.McpTransportContext;

/**
 * Le contexte de trace de l'appelant, porté jusqu'à la requête HTTP d'une connexion MCP 2026-07-28.
 *
 * <p>Le client 2026 construit sa requête sur un fil du pool réactif, où il n'y a pas de span courant :
 * un customizer qui lit {@code tracer.currentSpan()} n'y trouve rien, et le serveur ouvre une trace
 * détachée — mesuré, le fil s'appelle {@code loomBoundedElastic-N}. Le {@link McpTransportContext}
 * est la voie que le SDK prévoit : un fournisseur, appelé sur le fil de l'appelant au moment de
 * l'appel, y dépose les en-têtes de propagation, et le customizer de requête les relit de son
 * troisième argument.
 */
public final class McpModernTraceContext {

    static final String KEY = "kex.trace.headers";

    private final Tracer tracer;
    private final Propagator propagator;

    public McpModernTraceContext(Tracer tracer, Propagator propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    /** À poser sur le client ({@code transportContextProvider}) : évalué sur le fil de l'appelant. */
    public McpTransportContext capture() {
        Span current = tracer.currentSpan();
        if (current == null) {
            // Introspection en arrière-plan ou appel hors d'une requête tracée : rien à propager.
            return McpTransportContext.EMPTY;
        }
        Map<String, String> headers = new HashMap<>();
        propagator.inject(current.context(), headers, Map::put);
        return McpTransportContext.create(Map.of(KEY, headers));
    }

    /** Les en-têtes de propagation que {@link #capture()} a déposés, vides hors d'une trace. */
    @SuppressWarnings("unchecked")
    public static Map<String, String> headersOf(McpTransportContext context) {
        Object found = context == null ? null : context.get(KEY);
        return found instanceof Map<?, ?> map ? (Map<String, String>) map : Map.of();
    }
}
