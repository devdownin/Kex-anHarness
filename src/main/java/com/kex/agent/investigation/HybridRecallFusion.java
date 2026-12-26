// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Fusion hybride déterministe inspirée de Locira ({@code fuse_and_converge}) :
 * <ul>
 *   <li><b>Weighted RRF</b> ({@code K = 60}) combinant plusieurs canaux de classement sans calibrage fragile ;</li>
 *   <li><b>Spreading activation</b> ({@code beta = 0.15}) propageant le score sur les arêtes de graphe ;</li>
 *   <li><b>Bonus de convergence</b> ({@code alpha = 0.25}) récompensant un candidat retrouvé par plusieurs
 *       canaux indépendants.</li>
 * </ul>
 */
public final class HybridRecallFusion {

    static final double RRF_K = 60.0;
    static final double ALPHA_CONVERGENCE = 0.25;
    static final double BETA_SPREAD = 0.15;

    public record Candidate(String id, double rawScore, List<String> reasons) {
        public Candidate {
            reasons = reasons == null ? List.of() : List.copyOf(reasons);
        }

        public Candidate(String id, double rawScore, String reason) {
            this(id, rawScore, reason == null || reason.isBlank() ? List.of() : List.of(reason));
        }
    }

    public record Edge(String sourceId, String targetId, double weight) {}

    public record FusedItem(String id, double score, Set<QueryIntentRouter.Channel> channels,
                            double convergenceBonus, List<String> reasons) {
        public FusedItem {
            channels = Set.copyOf(channels);
            reasons = List.copyOf(reasons);
        }
    }

    private HybridRecallFusion() {}

    public static List<FusedItem> fuse(Map<QueryIntentRouter.Channel, List<Candidate>> channelHits,
                                       QueryIntentRouter.RoutingPlan plan,
                                       List<Edge> graphEdges) {
        if (channelHits == null || channelHits.isEmpty()) {
            return List.of();
        }
        QueryIntentRouter.RoutingPlan effectivePlan = plan == null
                ? QueryIntentRouter.route("") : plan;

        Map<String, Accumulator> fused = new LinkedHashMap<>();
        channelHits.forEach((channel, hits) -> {
            if (hits == null || hits.isEmpty()) return;
            double weight = effectivePlan.weight(channel);
            for (int rank = 0; rank < hits.size(); rank++) {
                Candidate hit = hits.get(rank);
                if (hit == null || hit.id() == null || hit.id().isBlank()) continue;
                double rrf = weight / (RRF_K + rank + 1.0);
                Accumulator acc = fused.computeIfAbsent(hit.id(), ignored -> new Accumulator());
                acc.channels.add(channel);
                acc.score += rrf;
                for (String r : hit.reasons()) {
                    if (r != null && !r.isBlank()) {
                        acc.reasons.add(r);
                    }
                }
            }
        });

        if (fused.isEmpty()) {
            return List.of();
        }

        // Propagation sur le graphe (spreading activation) à partir des scores de base RRF.
        if (graphEdges != null && !graphEdges.isEmpty()) {
            Map<String, Double> baseScores = new LinkedHashMap<>();
            fused.forEach((id, acc) -> baseScores.put(id, acc.score));
            for (Edge edge : graphEdges) {
                if (edge == null || edge.weight() <= 0.0) continue;
                Double srcScore = baseScores.get(edge.sourceId());
                Accumulator dst = fused.get(edge.targetId());
                if (srcScore != null && dst != null) {
                    dst.score += BETA_SPREAD * edge.weight() * srcScore;
                }
            }
        }

        // Bonus de convergence multi-canaux : un candidat confirmé par k canaux reçoit 1 + 0.25*(k-1).
        List<FusedItem> ranked = new ArrayList<>(fused.size());
        fused.forEach((id, acc) -> {
            int extraChannels = Math.max(0, acc.channels.size() - 1);
            double convergenceBonus = ALPHA_CONVERGENCE * extraChannels;
            double total = acc.score * (1.0 + convergenceBonus);
            ranked.add(new FusedItem(id, total, acc.channels, convergenceBonus, new ArrayList<>(acc.reasons)));
        });
        ranked.sort(Comparator.comparingDouble(FusedItem::score).reversed().thenComparing(FusedItem::id));
        return List.copyOf(ranked);
    }

    private static final class Accumulator {
        private final EnumSet<QueryIntentRouter.Channel> channels = EnumSet.noneOf(QueryIntentRouter.Channel.class);
        private final Set<String> reasons = new LinkedHashSet<>();
        private double score;
    }
}
