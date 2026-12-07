// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.kex.agent.investigation.IncidentRecord;
import com.kex.agent.investigation.ProceduralMemory;
import com.kex.agent.supervision.AuditEntry;

/**
 * Mémoire opérationnelle par compartiment, telle que la console la montre : chaque élément dit
 * <b>qui l'a validé</b>, ou qu'il ne l'a pas été. La frontière est celle que le reste du harnais
 * applique déjà — une compétence n'agit qu'approuvée par un humain nommé, un incident n'est retenu
 * qu'après une confirmation, un souvenir écrit par {@code remember_fact} n'est relu par personne —
 * et cette vue ne fait que la rendre lisible, sans rien décider.
 *
 * <p>L'historique de validation vient de deux sources, nommées sur chaque étape : la fiche elle-même
 * ({@code enregistrement} : création, rejeux, dernière revue) et l'audit ({@code audit} : qui a
 * proposé, approuvé, rejeté, retiré). L'audit lu est borné à ses entrées récentes ; une étape plus
 * ancienne manque alors, et la vue le dit par {@code audit_window} plutôt que de laisser croire
 * qu'elle n'a pas eu lieu. Une compétence retirée garde le nom de qui l'a retirée, pas de qui
 * l'avait approuvée : sans entrée d'audit, cet approbateur reste {@code null}.
 */
public final class OperationalMemory {

    /** Où en est un élément vis-à-vis d'un humain. */
    public enum Validation {
        /** Un opérateur nommé l'a approuvé ou confirmé. */
        VALIDATED,
        /** Proposé, en attente d'une revue : n'agit pas encore. */
        PENDING,
        /** Écrit par l'agent et relu tel quel, sans revue prévue. */
        AGENT_WRITTEN,
        REJECTED,
        RETIRED
    }

    /** Une étape de l'historique ; {@code source} dit d'où elle vient. */
    public record Step(Instant at, String actor, String action, String reason, String source) {}

    public record Item(String compartment, String id, String title, String summary, Validation validation,
                       @JsonProperty("proposed_by") String proposedBy,
                       @JsonProperty("proposed_at") Instant proposedAt,
                       @JsonProperty("validated_by") String validatedBy,
                       @JsonProperty("validated_at") Instant validatedAt,
                       Map<String, String> refs, List<Step> history) {
        public Item {
            refs = refs == null ? Map.of() : Map.copyOf(refs);
            history = history == null ? List.of() : List.copyOf(history);
        }
    }

    /** Un compartiment indisponible porte sa raison : vide et indisponible ne se confondent pas. */
    public record Compartment(String name, boolean available, String reason, List<Item> items) {
        public Compartment {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    public record View(@JsonProperty("generated_at") Instant generatedAt,
                       @JsonProperty("audit_window") int auditWindow,
                       List<Compartment> compartments) {}

    static final String SKILLS = "runbooks";
    static final String INCIDENTS = "incidents";
    static final String FACTS = "facts";

    private static final Set<String> SKILL_ACTIONS = Set.of("Compétence proposée", "Compétence approuvée",
            "Compétence rejetée", "Compétence retirée");

    private OperationalMemory() {}

    /**
     * @param incidents {@code null} quand la mémoire épisodique n'existe pas (investigations éteintes)
     * @param audit     entrées récentes de l'audit, dans n'importe quel ordre
     */
    public static View build(Instant now, List<LearningEntry> skills, List<IncidentRecord> incidents,
                             String incidentsUnavailable, List<MemoryView> facts, List<AuditEntry> audit) {
        List<AuditEntry> trail = audit == null ? List.of() : audit;
        List<Compartment> compartments = new ArrayList<>();
        compartments.add(new Compartment(SKILLS, true, null,
                (skills == null ? List.<LearningEntry>of() : skills).stream().map(entry -> skill(entry, trail)).toList()));
        compartments.add(incidents == null
                ? new Compartment(INCIDENTS, false, incidentsUnavailable, List.of())
                : new Compartment(INCIDENTS, true, null, incidents.stream().map(OperationalMemory::incident).toList()));
        compartments.add(new Compartment(FACTS, true, null,
                (facts == null ? List.<MemoryView>of() : facts).stream().map(OperationalMemory::fact).toList()));
        return new View(now, trail.size(), List.copyOf(compartments));
    }

    static Item skill(LearningEntry entry, List<AuditEntry> audit) {
        List<Step> history = new ArrayList<>();
        AuditEntry proposed = null;
        AuditEntry approved = null;
        for (AuditEntry line : audit) {
            if (!SKILL_ACTIONS.contains(line.action()) || !concerns(line.result(), entry.id())) continue;
            if ("Compétence proposée".equals(line.action())) proposed = line;
            if ("Compétence approuvée".equals(line.action())) approved = line;
            history.add(new Step(line.at(), line.actor(), line.action(), reasonOf(line.result(), entry.id()), "audit"));
        }
        String proposedBy = proposed != null ? proposed.actor() : entry.verification() != null ? "agent" : null;
        if (proposed == null) {
            history.add(new Step(entry.createdAt(), proposedBy, "Compétence proposée", origin(entry), "enregistrement"));
        }
        entry.probes().forEach(probe -> history.add(new Step(probe.observedAt(), probe.actor(), "Rejeu contrastif",
                null, "enregistrement")));
        Validation validation = validation(entry.status());
        boolean reviewAudited = history.stream().anyMatch(step -> "audit".equals(step.source())
                && Objects.equals(step.at(), entry.reviewedAt()) && Objects.equals(step.actor(), entry.reviewedBy()));
        if (entry.reviewedAt() != null && !reviewAudited) {
            history.add(new Step(entry.reviewedAt(), entry.reviewedBy(), reviewLabel(entry.status()), entry.reviewReason(),
                    "enregistrement"));
        }
        history.sort(Comparator.comparing(Step::at, Comparator.nullsFirst(Comparator.naturalOrder())));
        String validatedBy = null;
        Instant validatedAt = null;
        if (validation == Validation.VALIDATED) {
            validatedBy = approved != null ? approved.actor() : entry.reviewedBy();
            validatedAt = approved != null ? approved.at() : entry.reviewedAt();
        }
        else if (validation == Validation.RETIRED && approved != null) {
            validatedBy = approved.actor();
            validatedAt = approved.at();
        }
        Map<String, String> refs = new LinkedHashMap<>();
        if (entry.conversationId() != null) refs.put("conversation_id", entry.conversationId());
        // Même lecture que la mémoire procédurale : un titre sans identifiant retombe sur celui de la
        // compétence, qui n'est pas un identifiant de runbook et n'est donc pas repris.
        String runbook = ProceduralMemory.runbook(entry).runbookId();
        if (!runbook.equals(entry.id())) refs.put("runbook_id", runbook);
        return new Item(SKILLS, entry.id(), entry.title(), excerpt(entry.markdown()), validation, proposedBy,
                entry.createdAt(), validatedBy, validatedAt, refs, history);
    }

    static Item incident(IncidentRecord incident) {
        Map<String, String> refs = new LinkedHashMap<>();
        refs.put("investigation_id", incident.investigationId());
        if (incident.runbookId() != null) refs.put("runbook_id", incident.runbookId());
        if (incident.alertName() != null) refs.put("alert_name", incident.alertName());
        List<Step> history = List.of(new Step(incident.closedAt(), incident.validatedBy(), "Diagnostic confirmé",
                incident.resolution(), "enregistrement"));
        // Un incident n'entre en mémoire qu'après une confirmation humaine (EpisodicMemory.capture) :
        // il est validé par construction, même quand le nom du validateur n'était pas encore retenu.
        return new Item(INCIDENTS, incident.incidentId(), incident.alertName(), incident.rootCause(),
                Validation.VALIDATED, "agent", null, incident.validatedBy(), incident.closedAt(), refs, history);
    }

    static Item fact(MemoryView fact) {
        Map<String, String> refs = fact.conversationId() == null ? Map.of() : Map.of("conversation_id", fact.conversationId());
        return new Item(FACTS, fact.id(), excerpt(fact.content()), fact.content(), Validation.AGENT_WRITTEN, "agent",
                fact.createdAt(), null, null, refs,
                List.of(new Step(fact.createdAt(), "agent", "Souvenir retenu (remember_fact)", null, "enregistrement")));
    }

    private static boolean concerns(String result, String id) {
        return result != null && (result.equals(id) || result.startsWith(id + " : "));
    }

    private static String reasonOf(String result, String id) {
        return result.length() > id.length() + 3 ? result.substring(id.length() + 3) : null;
    }

    private static Validation validation(String status) {
        return switch (status == null ? "" : status) {
            case "APPROVED" -> Validation.VALIDATED;
            case "REJECTED" -> Validation.REJECTED;
            case "RETIRED" -> Validation.RETIRED;
            default -> Validation.PENDING;
        };
    }

    private static String reviewLabel(String status) {
        return switch (status) {
            case "APPROVED" -> "Compétence approuvée";
            case "REJECTED" -> "Compétence rejetée";
            case "RETIRED" -> "Compétence retirée";
            default -> "Revue";
        };
    }

    /** D'où vient une proposition dont l'audit ne garde pas l'auteur, dit sans l'inventer. */
    private static String origin(LearningEntry entry) {
        if (entry.verification() != null) return "tirée d'une tâche vérifiée";
        if (entry.conversationId() != null) return "tirée de la conversation " + entry.conversationId();
        return "auteur non enregistré";
    }

    private static String excerpt(String text) {
        if (text == null) return null;
        String flat = text.strip().replaceAll("\\s+", " ");
        return flat.length() > 240 ? flat.substring(0, 240) + "…" : flat;
    }
}
