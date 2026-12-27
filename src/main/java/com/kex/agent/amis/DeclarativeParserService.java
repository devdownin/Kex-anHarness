// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import com.fasterxml.jackson.databind.JsonNode;
import com.kex.agent.amis.AmisModels.DeclarativeParserDefinition;
import com.kex.agent.amis.AmisModels.ExtractedAlert;
import com.kex.agent.amis.AmisModels.FieldMapping;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.ParseResult;
import com.kex.agent.amis.AmisModels.ParseStatus;
import com.kex.agent.amis.AmisModels.ParserLifecycleState;
import com.kex.agent.amis.AmisModels.ParserShadowResult;

/**
 * Gouvernance du cycle de vie des parseurs déclaratifs DSL (§8.3 & §15) :
 * {@code DRAFT -> TESTED -> SHADOW -> ACTIVE -> DEPRECATED -> RETIRED} (avec retour
 * {@code SHADOW -> DRAFT}).
 *
 * <p>Applique strictement le <strong>principe des quatre yeux</strong> (§15 / §20.3) : l'auteur
 * d'un parseur ne peut jamais le promouvoir lui-même en {@code ACTIVE}. Exécute les parseurs
 * {@code SHADOW} en observation seule sans jamais émettre d'{@code AlertEvent}, et met en cache les
 * parseurs compilés (JSON Pointer + RE2/J) par {@code (id, updatedAt)} pour éviter toute
 * recompilation sur le chemin chaud d'ingestion.
 */
public final class DeclarativeParserService {

    public static final int DEFAULT_DECLARATIVE_PRIORITY = 50;

    public record CreateDeclarativeParserCommand(
            String parserId,
            String parserVersion,
            Integer priority,
            String sourceIdFilter,
            String structureHashFilter,
            List<String> requiredPointers,
            String itemsPointer,
            FieldMapping nameMapping,
            FieldMapping statusMapping,
            FieldMapping severityMapping,
            FieldMapping startsAtMapping,
            FieldMapping endsAtMapping,
            FieldMapping summaryMapping,
            FieldMapping detailsMapping,
            Map<String, String> labelPointers,
            Map<String, String> annotationPointers) {}

    public record ShadowReport(
            String parserId,
            long totalObserved,
            long matchedCount,
            long divergenceCount,
            List<ParserShadowResult> recentResults) {}

    private record CachedCompiled(Instant updatedAt, AlertPayloadParser parser) {}

    private final AmisStore store;
    private final AmisAuditService audit;
    private final AmisMetrics metrics;
    private final Clock clock;
    private final Map<String, CachedCompiled> compiledCache = new ConcurrentHashMap<>();
    private final AtomicLong compileCount = new AtomicLong();

    public DeclarativeParserService(AmisStore store, AmisAuditService audit, AmisMetrics metrics, Clock clock) {
        this.store = store;
        this.audit = audit;
        this.metrics = metrics;
        this.clock = clock;
    }

    /** Nombre de compilations DSL effectivement exécutées (diagnostic et tests de cache). */
    long compileCount() {
        return compileCount.get();
    }

    public DeclarativeParserDefinition createDraft(String tenantId, String actor,
                                                   CreateDeclarativeParserCommand cmd) {
        if (cmd == null) {
            throw new IllegalArgumentException("Définition de parseur obligatoire");
        }
        int priority = cmd.priority() == null ? DEFAULT_DECLARATIVE_PRIORITY : cmd.priority();
        if (priority <= 10 || priority >= 100) {
            throw new IllegalArgumentException(
                    "La priorité d'un parseur déclaratif doit être comprise entre 11 et 99 (entre natifs et générique)");
        }
        Instant now = clock.instant();
        DeclarativeParserDefinition def = new DeclarativeParserDefinition(
                UUID.randomUUID().toString(),
                tenantId,
                cmd.parserId(),
                cmd.parserVersion(),
                ParserLifecycleState.DRAFT,
                priority,
                cmd.sourceIdFilter(),
                cmd.structureHashFilter(),
                cmd.requiredPointers(),
                cmd.itemsPointer(),
                cmd.nameMapping(),
                cmd.statusMapping(),
                cmd.severityMapping(),
                cmd.startsAtMapping(),
                cmd.endsAtMapping(),
                cmd.summaryMapping(),
                cmd.detailsMapping(),
                cmd.labelPointers(),
                cmd.annotationPointers(),
                actor,
                null,
                now,
                now);
        // Validation fail-closed dès la création (JSON Pointer + liste blanche + RE2/J).
        AlertPayloadParser compiled = compileAndTrack(def);
        store.saveDeclarativeParser(def);
        compiledCache.put(def.id(), new CachedCompiled(def.updatedAt(), compiled));
        audit.record(tenantId, actor, "PARSER_DRAFT_CREATED", "DECLARATIVE_PARSER", def.id(),
                null, def.parserId() + "@" + def.parserVersion());
        return def;
    }

    public DeclarativeParserDefinition transition(String tenantId, String actor, String id,
                                                  ParserLifecycleState target, String reason,
                                                  List<JsonNode> samplePayloads) {
        if (target == null) {
            throw new IllegalArgumentException("État cible obligatoire");
        }
        DeclarativeParserDefinition cur = store.findDeclarativeParser(tenantId, id)
                .orElseThrow(() -> new NoSuchElementException("Parseur déclaratif introuvable : " + id));
        validateTransition(cur.status(), target);

        if (target == ParserLifecycleState.TESTED) {
            verifySamples(cur, samplePayloads);
        }
        if (target == ParserLifecycleState.ACTIVE) {
            if (cur.createdBy().equalsIgnoreCase(actor)) {
                throw new IllegalStateException(
                        "Principe des quatre yeux : l'auteur (« " + cur.createdBy()
                                + " ») ne peut pas promouvoir son propre parseur en ACTIVE");
            }
            // Déprécie automatiquement toute version précédemment ACTIVE du même parserId.
            Instant now = clock.instant();
            for (DeclarativeParserDefinition prev : store.listDeclarativeParsers(
                    tenantId, cur.parserId(), ParserLifecycleState.ACTIVE)) {
                if (!prev.id().equals(cur.id())) {
                    store.saveDeclarativeParser(withState(prev, ParserLifecycleState.DEPRECATED, prev.promotedBy(), now));
                    compiledCache.remove(prev.id());
                }
            }
        }
        if (target == ParserLifecycleState.RETIRED && (reason == null || reason.isBlank())) {
            throw new IllegalArgumentException("Un motif est obligatoire pour retirer un parseur (RETIRED)");
        }

        Instant now = clock.instant();
        String promoter = target == ParserLifecycleState.ACTIVE ? actor : cur.promotedBy();
        DeclarativeParserDefinition updated = withState(cur, target, promoter, now);
        store.saveDeclarativeParser(updated);
        if (target == ParserLifecycleState.RETIRED) {
            compiledCache.remove(updated.id());
        } else {
            // Conserve le parseur compilé sous la nouvelle date updatedAt si déjà présent, sinon évince.
            CachedCompiled prev = compiledCache.remove(updated.id());
            if (prev != null && Objects.equals(prev.updatedAt(), cur.updatedAt())) {
                compiledCache.put(updated.id(), new CachedCompiled(updated.updatedAt(), prev.parser()));
            }
        }
        audit.record(tenantId, actor, "PARSER_TRANSITIONED", "DECLARATIVE_PARSER", cur.id(),
                reason, cur.parserId() + "@" + cur.parserVersion() + ":" + cur.status() + "->" + target);
        return updated;
    }

    public List<DeclarativeParserDefinition> listDefinitions(String tenantId, String parserId,
                                                             ParserLifecycleState status) {
        return store.listDeclarativeParsers(tenantId, parserId, status);
    }

    public Optional<DeclarativeParserDefinition> findById(String tenantId, String id) {
        return store.findDeclarativeParser(tenantId, id);
    }

    public List<AlertPayloadParser> activeParsersFor(String tenantId) {
        List<AlertPayloadParser> out = new ArrayList<>();
        for (DeclarativeParserDefinition def : store.listDeclarativeParsers(
                tenantId, null, ParserLifecycleState.ACTIVE)) {
            out.add(getOrCompile(def));
        }
        return out;
    }

    public Optional<AlertPayloadParser> findCompiledVersion(String tenantId, String parserId, String parserVersion) {
        for (DeclarativeParserDefinition def : store.listDeclarativeParsers(tenantId, parserId, null)) {
            if (def.status() == ParserLifecycleState.RETIRED) continue;
            if (parserVersion == null || parserVersion.isBlank() || def.parserVersion().equals(parserVersion)) {
                return Optional.of(getOrCompile(def));
            }
        }
        return Optional.empty();
    }

    /**
     * Exécute en observation seule tous les parseurs {@code SHADOW} du locataire sur le payload réel,
     * compare les alertes extraites à celles du parseur actif et persiste les résultats dans
     * {@code amis_parser_shadow_result} sans jamais émettre d'{@code AlertEvent} (§8.3).
     */
    public void observeShadowParsers(MonitoringSource source, String rawNotificationId,
                                     JsonNode payload, List<ExtractedAlert> activeExtracted) {
        List<DeclarativeParserDefinition> shadows = store.listDeclarativeParsers(
                source.tenantId(), null, ParserLifecycleState.SHADOW);
        if (shadows.isEmpty()) return;

        Instant now = clock.instant();
        List<String> activeSig = signatureOf(activeExtracted);
        for (DeclarativeParserDefinition def : shadows) {
            Instant started = clock.instant();
            try {
                AlertPayloadParser compiled = getOrCompile(def);
                if (!compiled.supports(payload, source).supported()) {
                    continue;
                }
                ParseResult res = compiled.parse(payload,
                        new AlertPayloadParser.ParseContext(source, source.maxAlertsPerPayload()));
                List<String> shadowSig = signatureOf(res.extracted());
                boolean matched = activeSig.equals(shadowSig) && res.status() == ParseStatus.SUCCESS;
                String divergence = matched ? null
                        : "active=" + activeSig + " vs shadow=" + shadowSig + " (status=" + res.status() + ")";
                store.saveShadowResult(new ParserShadowResult(
                        UUID.randomUUID().toString(), source.tenantId(), def.parserId(), def.parserVersion(),
                        rawNotificationId, matched, activeExtracted.size(), res.extracted().size(),
                        divergence, now));
                metrics.recordParserExecution(def.parserId(), "shadow",
                        matched ? "match" : "divergence", Duration.between(started, clock.instant()));
            } catch (RuntimeException ex) {
                store.saveShadowResult(new ParserShadowResult(
                        UUID.randomUUID().toString(), source.tenantId(), def.parserId(), def.parserVersion(),
                        rawNotificationId, false, activeExtracted.size(), 0,
                        "exception:" + ex.getClass().getSimpleName() + ":" + ex.getMessage(), now));
                metrics.recordParserExecution(def.parserId(), "shadow", "error",
                        Duration.between(started, clock.instant()));
            }
        }
    }

    public ShadowReport shadowReport(String tenantId, String parserId, int limit) {
        List<ParserShadowResult> results = store.listShadowResults(tenantId, parserId, limit);
        long matched = results.stream().filter(ParserShadowResult::matched).count();
        long diverged = results.size() - matched;
        return new ShadowReport(parserId, results.size(), matched, diverged, results);
    }

    private AlertPayloadParser getOrCompile(DeclarativeParserDefinition def) {
        CachedCompiled hit = compiledCache.get(def.id());
        if (hit != null && Objects.equals(hit.updatedAt(), def.updatedAt())) {
            return hit.parser();
        }
        AlertPayloadParser compiled = compileAndTrack(def);
        compiledCache.put(def.id(), new CachedCompiled(def.updatedAt(), compiled));
        return compiled;
    }

    private AlertPayloadParser compileAndTrack(DeclarativeParserDefinition def) {
        AlertPayloadParser compiled = DeclarativeParserDsl.compile(def);
        compileCount.incrementAndGet();
        return compiled;
    }

    private void verifySamples(DeclarativeParserDefinition def, List<JsonNode> samples) {
        if (samples == null || samples.isEmpty()) {
            throw new IllegalArgumentException(
                    "Au moins un exemple JSON (samples) est obligatoire pour passer de DRAFT à TESTED");
        }
        AlertPayloadParser compiled = getOrCompile(def);
        for (int i = 0; i < samples.size(); i++) {
            JsonNode sample = samples.get(i);
            if (!compiled.supports(sample, null).supported()) {
                throw new IllegalArgumentException("Exemple #" + i + " non reconnu par supports()");
            }
            ParseResult res = compiled.parse(sample, new AlertPayloadParser.ParseContext(null, 500));
            if (res.status() != ParseStatus.SUCCESS || res.extracted().isEmpty()) {
                throw new IllegalArgumentException("Exemple #" + i + " en échec de parsing : status="
                        + res.status() + ", extracted=" + res.extracted().size());
            }
        }
    }

    private static void validateTransition(ParserLifecycleState from, ParserLifecycleState to) {
        boolean ok = switch (from) {
            case DRAFT -> to == ParserLifecycleState.TESTED;
            case TESTED -> to == ParserLifecycleState.SHADOW || to == ParserLifecycleState.DRAFT;
            case SHADOW -> to == ParserLifecycleState.ACTIVE || to == ParserLifecycleState.DRAFT;
            case ACTIVE -> to == ParserLifecycleState.DEPRECATED || to == ParserLifecycleState.RETIRED;
            case DEPRECATED -> to == ParserLifecycleState.RETIRED;
            case RETIRED -> false;
        };
        if (!ok) {
            throw new IllegalStateException("Transition de parseur interdite : " + from + " -> " + to);
        }
    }

    private static List<String> signatureOf(List<ExtractedAlert> list) {
        if (list == null || list.isEmpty()) return List.of();
        Map<String, String> sorted = new LinkedHashMap<>();
        List<String> out = new ArrayList<>(list.size());
        for (ExtractedAlert a : list) {
            String key = a.name() + "|" + CanonicalNormalizer.normalizeStatus(a.statusRaw())
                    + "|" + CanonicalNormalizer.normalizeSeverity(a.severityRaw());
            sorted.put(key, key);
            out.add(key);
        }
        return out;
    }

    private static DeclarativeParserDefinition withState(DeclarativeParserDefinition d, ParserLifecycleState st,
                                                         String promotedBy, Instant now) {
        return new DeclarativeParserDefinition(
                d.id(), d.tenantId(), d.parserId(), d.parserVersion(), st, d.priority(),
                d.sourceIdFilter(), d.structureHashFilter(), d.requiredPointers(), d.itemsPointer(),
                d.nameMapping(), d.statusMapping(), d.severityMapping(), d.startsAtMapping(),
                d.endsAtMapping(), d.summaryMapping(), d.detailsMapping(), d.labelPointers(),
                d.annotationPointers(), d.createdBy(), promotedBy, d.createdAt(), now);
    }
}
