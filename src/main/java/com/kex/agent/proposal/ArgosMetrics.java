// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.kex.agent.manifest.ManifestReceivedEvent;
import com.kex.agent.manifest.ManifestStore;
import com.kex.agent.manifest.ReceivedManifest;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.context.event.EventListener;

/**
 * Premiers indicateurs d'ARGOS (A2.9) : fraîcheur des manifestes, délais de la chaîne
 * publication → validation → supervision vérifiée, réussite des réconciliations.
 *
 * <p>Étiquettes à faible cardinalité seulement ({@code state}, {@code outcome}) : un composant ou un
 * commit n'y entre jamais. Une mesure absente vaut {@code NaN}, jamais zéro : sans manifeste reçu, la
 * fraîcheur est inconnue, elle n'est pas « à l'instant ».
 */
public class ArgosMetrics {

    /** Les lectures du dépôt sont regroupées sur une collecte : huit jauges, une lecture. */
    private static final Duration CACHE = Duration.ofSeconds(1);

    private final MeterRegistry registry;
    private final ManifestStore manifests;
    private final ProposalService proposals;
    private final Clock clock;
    private volatile Instant countedAt = Instant.MIN;
    private volatile Map<ProposalState, Long> counts = Map.of();

    public ArgosMetrics(MeterRegistry registry, ManifestStore manifests, ProposalService proposals, Clock clock) {
        this.registry = registry;
        this.manifests = manifests;
        this.proposals = proposals;
        this.clock = clock;
        for (ProposalState state : ProposalState.values()) {
            Gauge.builder("kex.argos.proposals", this, m -> m.count(state))
                    .description("Propositions ARGOS par état")
                    .tag("state", state.name())
                    .register(registry);
        }
        Gauge.builder("kex.argos.manifest.last.received.age", this, ArgosMetrics::lastReceivedAge)
                .description("Temps écoulé depuis le dernier manifeste en vigueur reçu ; NaN sans manifeste")
                .baseUnit("seconds")
                .register(registry);
    }

    @EventListener
    void onManifestReceived(ManifestReceivedEvent event) {
        ReceivedManifest manifest = event.manifest();
        if (manifest.publishedAt() != null && manifest.receivedAt() != null
                && !manifest.receivedAt().isBefore(manifest.publishedAt())) {
            timer("kex.argos.manifest.delivery.delay", "De la publication d'un manifeste à sa réception par Argos Supervisor")
                    .record(Duration.between(manifest.publishedAt(), manifest.receivedAt()));
        }
    }

    @EventListener
    void onTransition(ProposalTransitioned event) {
        SupervisionProposal proposal = event.proposal();
        SupervisionProposal.Transition transition = event.transition();
        switch (transition.to()) {
            case APPROVED -> timer("kex.argos.proposal.approval.delay",
                    "De la proposition à son approbation par un humain")
                    .record(nonNegative(proposal.proposedAt(), transition.at()));
            case VERIFIED, FAILED -> {
                String outcome = transition.to() == ProposalState.VERIFIED ? "verified" : "failed";
                Counter.builder("kex.argos.reconciliations")
                        .description("Réconciliations vers Explorer terminées, par issue")
                        .tag("outcome", outcome)
                        .register(registry)
                        .increment();
                last(proposal.history(), ProposalState.APPLYING).ifPresent(start -> Timer
                        .builder("kex.argos.reconciliation.duration")
                        .description("D'un essai d'application à sa vérification ou à son échec")
                        .tag("outcome", outcome)
                        .register(registry)
                        .record(nonNegative(start, transition.at())));
                if (transition.to() == ProposalState.VERIFIED) {
                    last(proposal.history(), ProposalState.APPROVED).ifPresent(approved ->
                            timer("kex.argos.proposal.lead.time",
                                    "De l'approbation à la supervision vérifiée dans Explorer, reprises comprises")
                                    .record(nonNegative(approved, transition.at())));
                }
            }
            default -> {
                // Les autres transitions ne mesurent rien de plus que la jauge par état.
            }
        }
    }

    private Timer timer(String name, String description) {
        return Timer.builder(name).description(description).register(registry);
    }

    private double count(ProposalState state) {
        Instant now = clock.instant();
        if (Duration.between(countedAt, now).compareTo(CACHE) > 0 || now.isBefore(countedAt)) {
            Map<ProposalState, Long> fresh = new EnumMap<>(ProposalState.class);
            for (SupervisionProposal proposal : proposals.list(null)) {
                fresh.merge(proposal.state(), 1L, Long::sum);
            }
            counts = fresh;
            countedAt = now;
        }
        return counts.getOrDefault(state, 0L);
    }

    private double lastReceivedAge() {
        return manifests.current().stream().map(ReceivedManifest::receivedAt).filter(java.util.Objects::nonNull)
                .max(Instant::compareTo)
                .map(last -> Math.max(0, Duration.between(last, clock.instant()).toMillis()) / 1000d)
                .orElse(Double.NaN);
    }

    private static Optional<Instant> last(List<SupervisionProposal.Transition> history, ProposalState state) {
        for (int i = history.size() - 1; i >= 0; i--) {
            if (history.get(i).to() == state) {
                return Optional.of(history.get(i).at());
            }
        }
        return Optional.empty();
    }

    private static Duration nonNegative(Instant from, Instant to) {
        Duration duration = Duration.between(from, to);
        return duration.isNegative() ? Duration.ZERO : duration;
    }
}
