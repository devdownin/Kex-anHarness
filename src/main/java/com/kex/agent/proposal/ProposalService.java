// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.architecture.ArchitectureSnapshotTaken;
import com.kex.agent.manifest.ManifestStatus;
import com.kex.agent.manifest.ReceivedManifest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;

/**
 * Domaine Supervision Configuration d'ARGOS (A2.3) : propositions tirées des manifestes, et leur
 * validation humaine. Ce que déclare un dépôt n'atteint jamais la supervision sans un humain : une
 * proposition naît {@code PROPOSED} et ne bouge que par {@link #approve}, {@link #reject} ou
 * {@link #transition}, chacune vérifiée contre la table de {@link ProposalState} et inscrite dans
 * l'historique avec son acteur.
 *
 * <p>Qui valide (D2, version de départ) : un ADMIN, ou un principal que l'exploitant a déclaré pour le
 * propriétaire du composant ({@link ProposalProperties#owners()}). Qui exécute ne peut pas être qui a
 * approuvé : le passage à {@code APPLYING} le refuse.
 */
public class ProposalService {

    private static final Logger log = LoggerFactory.getLogger(ProposalService.class);

    /** L'acteur des transitions qu'aucun humain ne déclenche : création et remplacement. */
    public static final String SYSTEM_ACTOR = "argos";

    private final ProposalRepository repository;
    private final ProposalProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    public ProposalService(ProposalRepository repository, ProposalProperties properties, ObjectMapper objectMapper,
                           Clock clock) {
        this(repository, properties, objectMapper, clock, event -> { });
    }

    public ProposalService(ProposalRepository repository, ProposalProperties properties, ObjectMapper objectMapper,
                           Clock clock, ApplicationEventPublisher events) {
        this.repository = repository;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.events = events;
    }

    static String idOf(String componentId, String commit) {
        return UUID.nameUUIDFromBytes((componentId + "\n" + commit).getBytes(StandardCharsets.UTF_8)).toString();
    }

    @EventListener
    void onSnapshot(ArchitectureSnapshotTaken event) {
        try {
            propose(event);
        } catch (RuntimeException e) {
            log.warn("Proposition non créée pour {}@{} : {}", event.trigger().componentId(), event.trigger().commit(),
                    e.getMessage());
        }
    }

    /**
     * Une proposition par manifeste en vigueur, créée une fois ; les propositions plus anciennes du
     * même composant qui n'ont encore rien appliqué sont remplacées. Un manifeste arrivé déjà
     * remplacé (rattrapage d'un ancien commit) ne propose rien.
     */
    public synchronized Optional<SupervisionProposal> propose(ArchitectureSnapshotTaken event) {
        ReceivedManifest manifest = event.trigger();
        if (manifest.status() != ManifestStatus.PENDING) {
            return Optional.empty();
        }
        String id = idOf(manifest.componentId(), manifest.commit());
        Optional<SupervisionProposal> existing = repository.find(id);
        if (existing.isPresent()) {
            return existing;
        }
        JsonNode document = read(manifest);
        SupervisionProposal proposal = new SupervisionProposal(id, manifest.componentId(), manifest.commit(),
                manifest.contentHash(), text(document.path("component"), "owner"), event.snapshot().id(),
                ProposalContentBuilder.build(manifest.componentId(), document, event.snapshot()),
                ProposalState.PROPOSED, 0, clock.instant(), null, List.of(new SupervisionProposal.Transition(null,
                        ProposalState.PROPOSED, SYSTEM_ACTOR, clock.instant(), "Manifeste " + manifest.commit())));
        if (!repository.create(proposal)) {
            return repository.find(id);
        }
        for (SupervisionProposal older : repository.list()) {
            if (older.componentId().equals(manifest.componentId()) && !older.id().equals(id)
                    && older.state().replaceableWithoutApplying()) {
                move(older, ProposalState.SUPERSEDED, SYSTEM_ACTOR, "Remplacée par le commit " + manifest.commit());
            }
        }
        log.info("Proposition ARGOS {} pour {}@{} : {} processus, {} métrique(s)", id, manifest.componentId(),
                manifest.commit(), proposal.content().processes().size(), proposal.content().metrics().size());
        return Optional.of(proposal);
    }

    public synchronized SupervisionProposal approve(String id, String actor, boolean administrator, String reason) {
        SupervisionProposal proposal = get(id);
        authorize(proposal, actor, administrator);
        return move(proposal, ProposalState.APPROVED, actor, reason == null ? "Approuvée" : reason);
    }

    public synchronized SupervisionProposal reject(String id, String actor, boolean administrator, String reason) {
        SupervisionProposal proposal = get(id);
        authorize(proposal, actor, administrator);
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Un refus dit pourquoi : il revient au propriétaire du composant");
        }
        return move(proposal, ProposalState.REJECTED, actor, reason);
    }

    /**
     * Les transitions de l'application (A2.6). {@code APPLYING} est refusé à l'approbateur : la
     * séparation entre qui approuve et qui exécute ne dépend pas de la discipline de l'appelant.
     */
    public synchronized SupervisionProposal transition(String id, ProposalState to, String actor, String reason) {
        if (to == ProposalState.APPROVED || to == ProposalState.REJECTED) {
            throw new IllegalArgumentException("Approuver et refuser passent par approve et reject");
        }
        SupervisionProposal proposal = get(id);
        if (to == ProposalState.APPLYING && actor.equals(proposal.approvedBy())) {
            throw new ProposalForbiddenException(actor + " a approuvé cette proposition et ne peut pas l'exécuter");
        }
        return move(proposal, to, actor, reason);
    }

    public Optional<SupervisionProposal> find(String id) {
        return repository.find(id);
    }

    /** Toutes, ou celles d'un état ; les plus récentes d'abord. */
    public List<SupervisionProposal> list(ProposalState state) {
        return repository.list().stream().filter(p -> state == null || p.state() == state).toList();
    }

    private void authorize(SupervisionProposal proposal, String actor, boolean administrator) {
        if (!administrator && !properties.represents(actor, proposal.owner())) {
            throw new ProposalForbiddenException(actor + " n'est ni ADMIN ni déclaré pour le propriétaire "
                    + (proposal.owner() == null ? "(aucun propriétaire déclaré)" : proposal.owner())
                    + " (kex.agent.argos.proposals.owners)");
        }
    }

    private SupervisionProposal move(SupervisionProposal proposal, ProposalState to, String actor, String reason) {
        if (!proposal.state().canMoveTo(to)) {
            throw new ProposalConflictException("Transition " + proposal.state() + " → " + to + " refusée pour "
                    + proposal.id());
        }
        SupervisionProposal moved = proposal.moved(to, actor, clock.instant(), reason);
        if (!repository.replace(moved, proposal.revision())) {
            throw new ProposalConflictException("La proposition " + proposal.id() + " a changé entre-temps ; relire");
        }
        events.publishEvent(new ProposalTransitioned(moved, moved.history().get(moved.history().size() - 1)));
        return moved;
    }

    private SupervisionProposal get(String id) {
        return repository.find(id).orElseThrow(() -> new ProposalNotFoundException(id));
    }

    private JsonNode read(ReceivedManifest manifest) {
        try {
            return objectMapper.readTree(manifest.document());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Manifeste stocké illisible", e);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() && !value.textValue().isBlank() ? value.textValue() : null;
    }
}
