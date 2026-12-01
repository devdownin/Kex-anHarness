// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.tools;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La méthode de mesure avant de changer le défaut du cache, sans modèle ni fournisseur : une trace
 * figée d'appels d'outils, rejouée deux fois sur la même horloge. Le premier passage est à froid, le
 * second, une heure plus tard et cache conservé, dit ce que le cache sert une fois rempli — le 6,2 %
 * puis 99,4 % de DoorDash, ici sur nos outils.
 *
 * <p>Les appels sont rangés en deux catégories, mesurées à part, parce qu'une moyenne cacherait le
 * seul échec qui compte : une mesure de l'instant (retard, comptage SQL) servie depuis le cache. Sur
 * FreshQA, la passerelle de DoorDash perdait justement là. Ici, la catégorie {@code fresh} doit
 * toujours lire la source, quelle que soit la configuration de durée qu'on essaie.
 *
 * <p>La trace livrée est synthétique et le dit : elle fixe le calcul et les garanties, pas un gain.
 */
class ToolReadCacheReplayTest {

    private record Call(long at, String task, String tool, String input, String category) {
    }

    /** Ce qu'un passage a coûté : appels, appels servis, appels arrivés à la source, par catégorie. */
    record Pass(Map<String, int[]> byCategory, Duration oldestServed) {
        int total() {
            return byCategory.values().stream().mapToInt(counts -> counts[0]).sum();
        }

        int served() {
            return byCategory.values().stream().mapToInt(counts -> counts[1]).sum();
        }

        double hitRate() {
            return total() == 0 ? 0 : (double) served() / total();
        }

        /** Le coût que l'article chiffre : appels qui atteignent la source, pour 1000 appels du modèle. */
        long sourceCallsPer1000() {
            return total() == 0 ? 0 : Math.round(1000.0 * (total() - served()) / total());
        }

        int served(String category) {
            int[] counts = byCategory.get(category);
            return counts == null ? 0 : counts[1];
        }
    }

    private static final class Ticking extends Clock {
        private Instant now = Instant.parse("2026-12-01T09:00:00Z");
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private static JsonNode trace() throws IOException {
        try (InputStream in = ToolReadCacheReplayTest.class.getResourceAsStream("/evals/tool-read-trace.json")) {
            return new ObjectMapper().readTree(in);
        }
    }

    private static List<Call> calls(JsonNode trace) {
        List<Call> calls = new ArrayList<>();
        trace.path("calls").forEach(call -> calls.add(new Call(call.path("at").asLong(), call.path("task").asText(),
                call.path("tool").asText(), call.path("input").asText(), call.path("category").asText())));
        return calls;
    }

    private static Map<String, Duration> ttl(JsonNode trace) {
        Map<String, Duration> ttl = new LinkedHashMap<>();
        trace.path("ttl").properties().forEach(field -> ttl.put(field.getKey(), Duration.parse(field.getValue().asText())));
        return ttl;
    }

    /** Rejoue la trace à partir de {@code start} ; le cache, lui, garde ce qu'il tenait. */
    private static Pass replay(ToolReadCache cache, Ticking clock, Instant start, List<Call> calls) {
        Map<String, int[]> byCategory = new LinkedHashMap<>();
        Duration oldest = Duration.ZERO;
        for (Call call : calls) {
            clock.now = start.plusSeconds(call.at());
            Map<String, Object> context = Map.of("kex.model-task", call.task());
            int[] counts = byCategory.computeIfAbsent(call.category(), ignored -> new int[2]);
            counts[0]++;
            Optional<ToolReadCache.Hit> hit = cache.lookup(call.tool(), call.input(), context);
            if (hit.isPresent()) {
                counts[1]++;
                if (hit.get().age().compareTo(oldest) > 0) oldest = hit.get().age();
            }
            else {
                cache.store(call.tool(), call.input(), context, "résultat de " + call.tool());
            }
        }
        return new Pass(byCategory, oldest);
    }

    private static Pass[] run(Map<String, Duration> ttl) throws IOException {
        List<Call> calls = calls(trace());
        Ticking clock = new Ticking();
        ToolReadCache cache = new ToolReadCache(new ToolReadCacheProperties(true, 1000, 200_000,
                Set.of("DIAGNOSTIC", "TRIAGE"), ttl), clock, null, tool -> Optional.of("kafka-explorer"));
        Instant start = clock.now;
        Pass cold = replay(cache, clock, start, calls);
        // Juste après la fin du premier passage : ce que la même heure de console coûte cache rempli.
        Pass warm = replay(cache, clock, start.plusSeconds(calls.getLast().at() + 1), calls);
        return new Pass[] { cold, warm };
    }

    @Test
    void mesure_le_cout_a_froid_et_a_chaud_sans_jamais_servir_une_mesure_de_l_instant() throws IOException {
        JsonNode trace = trace();
        Pass[] passes = run(ttl(trace));
        Pass cold = passes[0];
        Pass warm = passes[1];
        System.out.printf("Cache des lectures, trace %s : %d appels ; à froid %.1f %% servis, %d appels à la source pour 1000 ;"
                        + " à chaud %.1f %% servis, %d pour 1000 ; plus vieux résultat servi : %d s%n",
                "synthétique", cold.total(), 100 * cold.hitRate(), cold.sourceCallsPer1000(),
                100 * warm.hitRate(), warm.sourceCallsPer1000(), warm.oldestServed().toSeconds());

        assertThat(cold.served("fresh")).as("une mesure de l'instant n'est jamais servie depuis le cache").isZero();
        assertThat(warm.served("fresh")).isZero();
        assertThat(cold.served()).as("la trace répète des lectures stables : le cache doit en servir").isPositive();
        assertThat(warm.hitRate()).as("rempli, il sert au moins autant").isGreaterThanOrEqualTo(cold.hitRate());
        assertThat(cold.oldestServed()).isLessThanOrEqualTo(Duration.ofMinutes(5));
        assertThat(warm.oldestServed()).as("jamais au-delà de la plus longue durée déclarée")
                .isLessThanOrEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void une_duree_posee_sur_une_mesure_de_l_instant_se_voit_dans_sa_categorie() throws IOException {
        // Le contrôle que la mesure doit faire échouer : quelqu'un met 30 s sur le retard. La moyenne
        // s'améliore ; la catégorie fresh, elle, montre ce qui a été servi périmé.
        Map<String, Duration> careless = new LinkedHashMap<>(ttl(trace()));
        careless.put("kex_consumer_lag", Duration.ofSeconds(120));
        Pass[] passes = run(careless);
        assertThat(passes[0].served("fresh") + passes[1].served("fresh")).isPositive();
    }

    @Test
    void la_supervision_lit_la_source_meme_quand_la_lecture_est_gardee() throws IOException {
        List<Call> diagnostic = calls(trace()).stream().filter(call -> "DIAGNOSTIC".equals(call.task())).toList();
        assertThat(diagnostic).isNotEmpty();
        Ticking clock = new Ticking();
        ToolReadCache cache = new ToolReadCache(new ToolReadCacheProperties(true, 1000, 200_000,
                Set.of("DIAGNOSTIC", "TRIAGE"), ttl(trace())), clock, null, tool -> Optional.of("kafka-explorer"));
        Pass pass = replay(cache, clock, clock.now, diagnostic);
        Pass again = replay(cache, clock, clock.now, diagnostic);
        assertThat(pass.served() + again.served()).isZero();
    }
}
