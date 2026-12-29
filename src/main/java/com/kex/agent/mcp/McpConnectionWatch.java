// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Ouvre les connexions MCP sans faire attendre l'appelant derrière un serveur muet, et retient
 * pourquoi une connexion manque.
 *
 * <p>Un serveur qui accepte la connexion sans répondre tenait chaque message du chat pendant tout le
 * délai d'initialisation du SDK, deux fois. Ici, la poignée de main tourne à part, une seule à la
 * fois par connexion, et chacun l'attend le temps qu'il s'accorde : elle se termine derrière lui, et
 * la connexion revient d'elle-même au message suivant.
 */
final class McpConnectionWatch {

    private static final Logger log = LoggerFactory.getLogger(McpConnectionWatch.class);

    /**
     * Attente accordée à une connexion déjà constatée en panne : de quoi reprendre un serveur
     * relancé, qui répond en quelques millisecondes, sans payer le délai entier à chaque message.
     */
    static final Duration KNOWN_OUTAGE_WAIT = Duration.ofSeconds(1);

    private final Duration wait;
    private final Map<String, CompletableFuture<Void>> running = new ConcurrentHashMap<>();
    private final Map<String, McpOutage> outages = new ConcurrentHashMap<>();

    McpConnectionWatch(Duration wait) {
        this.wait = wait;
    }

    /** Tente toutes les connexions en attente en parallèle, et rend la main au plus tard au délai. */
    void openAll(Map<String, McpCatalogClient> pending) {
        record Attempt(String connection, McpCatalogClient client, CompletableFuture<Void> handshake, Duration patience) { }
        long started = System.nanoTime();
        List<Attempt> attempts = new ArrayList<>();
        pending.forEach((connection, client) -> attempts.add(new Attempt(connection, client, start(connection, client),
                outages.containsKey(connection) && KNOWN_OUTAGE_WAIT.compareTo(wait) < 0 ? KNOWN_OUTAGE_WAIT : wait)));
        for (Attempt attempt : attempts) {
            Duration left = attempt.patience().minusNanos(System.nanoTime() - started);
            await(attempt.connection(), attempt.client(), attempt.handshake(), left);
        }
    }

    /**
     * Pour un appel explicite, qui veut une réponse ou la cause de son absence : le délai entier est
     * accordé même à une connexion déjà en panne.
     */
    void open(String connection, McpCatalogClient client) {
        Optional<RuntimeException> failure = await(connection, client, start(connection, client), wait);
        if (failure.isPresent()) throw new McpServerUnavailableException(connection, failure.get());
    }

    private CompletableFuture<Void> start(String connection, McpCatalogClient client) {
        return running.computeIfAbsent(connection, key -> {
            CompletableFuture<Void> handshake = new CompletableFuture<>();
            Thread.ofVirtual().name("kex-mcp-connect-" + connection).start(() -> {
                try {
                    client.initialize();
                    recovered(connection);
                    running.remove(connection, handshake);
                    handshake.complete(null);
                }
                catch (Throwable ex) {
                    failed(connection, ex);
                    running.remove(connection, handshake);
                    handshake.completeExceptionally(ex);
                }
            });
            return handshake;
        });
    }

    private Optional<RuntimeException> await(String connection, McpCatalogClient client,
                                             CompletableFuture<Void> handshake, Duration left) {
        try {
            handshake.get(Math.max(0, left.toMillis()), TimeUnit.MILLISECONDS);
            return Optional.empty();
        }
        catch (TimeoutException ex) {
            synchronized (this) {
                // La poignée de main peut avoir abouti entre l'échéance et ici : ne pas poser une panne derrière elle.
                if (client.isInitialized()) return Optional.empty();
                outages.computeIfAbsent(connection, key -> announce(key, McpOutage.Cause.NO_RESPONSE, ex));
            }
            return Optional.of(new IllegalStateException(McpOutage.Cause.NO_RESPONSE.label(), ex));
        }
        catch (ExecutionException ex) {
            return Optional.of(ex.getCause() instanceof RuntimeException cause ? cause
                    : new IllegalStateException(ex.getCause()));
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return Optional.of(new IllegalStateException("Attente de la connexion MCP interrompue", ex));
        }
    }

    synchronized void failed(String connection, Throwable failure) {
        McpOutage.Cause cause = McpOutage.Cause.of(failure);
        McpOutage known = outages.get(connection);
        if (known != null && known.cause() == cause) return;
        McpOutage outage = announce(connection, cause, failure);
        outages.put(connection, known == null ? outage : McpOutage.of(connection, cause, known.since()));
    }

    synchronized void recovered(String connection) {
        if (outages.remove(connection) != null) log.info("Serveur MCP '{}' de nouveau joignable", connection);
    }

    Optional<McpOutage> outage(String connection) {
        return Optional.ofNullable(outages.get(connection));
    }

    /** Journalisé au changement de cause seulement : chaque message retente, et répéterait la ligne. */
    private McpOutage announce(String connection, McpOutage.Cause cause, Throwable failure) {
        Throwable root = failure;
        for (int depth = 0; root.getCause() != null && depth < 20; depth++) root = root.getCause();
        log.warn("Serveur MCP '{}' indisponible : {} ({})", connection, cause.label(), root.toString());
        log.debug("Détail de l'échec du serveur MCP '{}'", connection, failure);
        return McpOutage.of(connection, cause, Instant.now());
    }
}
