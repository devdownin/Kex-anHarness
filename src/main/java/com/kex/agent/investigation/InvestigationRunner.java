// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.supervision.RiskLevel;
import com.kex.agent.supervision.StopReason;

/**
 * Boucle d'une investigation, agent unique (Phase 1c). Le modèle propose ; le moteur dispose :
 * <ol>
 *   <li>le modèle pose 2 à 4 hypothèses, sans outil ;</li>
 *   <li>il collecte des preuves avec les seuls outils de lecture autorisés ; chaque appel est
 *       enregistré par le harnais sous un identifiant {@code EV-nnn} ;</li>
 *   <li>il révise ses hypothèses en citant ces identifiants, sans outil ; le {@link HypothesisEngine}
 *       note, et le moteur décide : diagnostic, nouvelle collecte, ou escalade.</li>
 * </ol>
 * Le score que le modèle écrirait est ignoré, une preuve qu'il invente ne pèse rien, et un outil hors
 * de la liste blanche lui est refusé par la politique existante de {@code AgentService}.
 */
public final class InvestigationRunner {

    /** Une réponse du modèle : son texte, les outils qu'il a appelés, les jetons facturés. */
    public record Answer(String text, List<AgentEvent.ToolCall> tools, long tokens) {
        public Answer {
            text = text == null ? "" : text;
            tools = tools == null ? List.of() : List.copyOf(tools);
        }
    }

    /** Ce par quoi la boucle parle au modèle ; en production, {@code AgentService.askReadOnly}. */
    @FunctionalInterface
    public interface Model {
        Answer ask(String owner, String conversationId, String prompt, Set<String> allowedTools);
    }

    /** Action proposée par le modèle, telle qu'il l'a écrite ; son niveau de risque est relu ici. */
    public record ProposedAction(String tool, Map<String, Object> arguments, RiskLevel risk, String runbookId,
                                 List<String> verificationPlan) {}

    /** Issue d'une exécution : le checkpoint final et l'action proposée, s'il y en a une. */
    public record Outcome(Investigation investigation, ProposedAction action, int rounds) {}

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(JsonParser.Feature.ALLOW_COMMENTS, true);

    private final InvestigationEngine engine;
    private final Model model;
    private final ToolNaming naming;
    private final Set<String> allowedTools;
    private final Map<String, RiskLevel> risks;
    private final int maxRounds;
    private final Clock clock;
    private final Function<String, String> docFreshnessHint;
    private final Set<String> documentaryTools;
    private final boolean adaptiveToolGuidance;
    private final boolean verifyHighRiskActions;
    private final RunbookCatalog runbooks;

    /**
     * @param allowedTools noms exposés des outils de lecture que la collecte peut appeler
     * @param risks niveau de risque par nom canonique ; un outil absent est traité comme {@code N3}
     */
    public InvestigationRunner(InvestigationEngine engine, Model model, ToolNaming naming, Set<String> allowedTools,
                               Map<String, RiskLevel> risks, int maxRounds, Clock clock) {
        this(engine, model, naming, allowedTools, risks, maxRounds, clock, component -> "", Set.of(), false, false,
                RunbookCatalog.empty());
    }

    public InvestigationRunner(InvestigationEngine engine, Model model, ToolNaming naming, Set<String> allowedTools,
                               Map<String, RiskLevel> risks, int maxRounds, Clock clock,
                               Function<String, String> docFreshnessHint) {
        this(engine, model, naming, allowedTools, risks, maxRounds, clock, docFreshnessHint, Set.of(), false, false,
                RunbookCatalog.empty());
    }

    public InvestigationRunner(InvestigationEngine engine, Model model, ToolNaming naming, Set<String> allowedTools,
                               Map<String, RiskLevel> risks, int maxRounds, Clock clock,
                               Function<String, String> docFreshnessHint,
                               Set<String> documentaryTools, boolean adaptiveToolGuidance) {
        this(engine, model, naming, allowedTools, risks, maxRounds, clock, docFreshnessHint,
                documentaryTools, adaptiveToolGuidance, false, RunbookCatalog.empty());
    }

    public InvestigationRunner(InvestigationEngine engine, Model model, ToolNaming naming, Set<String> allowedTools,
                               Map<String, RiskLevel> risks, int maxRounds, Clock clock,
                               Function<String, String> docFreshnessHint,
                               Set<String> documentaryTools, boolean adaptiveToolGuidance,
                               boolean verifyHighRiskActions) {
        this(engine, model, naming, allowedTools, risks, maxRounds, clock, docFreshnessHint,
                documentaryTools, adaptiveToolGuidance, verifyHighRiskActions, RunbookCatalog.empty());
    }

    public InvestigationRunner(InvestigationEngine engine, Model model, ToolNaming naming, Set<String> allowedTools,
                               Map<String, RiskLevel> risks, int maxRounds, Clock clock,
                               Function<String, String> docFreshnessHint,
                               Set<String> documentaryTools, boolean adaptiveToolGuidance,
                               boolean verifyHighRiskActions, RunbookCatalog runbooks) {
        if (maxRounds < 1) throw new IllegalArgumentException("Au moins un tour de collecte");
        this.engine = engine;
        this.model = model;
        this.naming = naming;
        this.allowedTools = Set.copyOf(allowedTools);
        this.risks = Map.copyOf(risks);
        this.maxRounds = maxRounds;
        this.clock = clock;
        this.docFreshnessHint = docFreshnessHint == null ? component -> "" : docFreshnessHint;
        this.documentaryTools = documentaryTools == null ? Set.of() : Set.copyOf(documentaryTools);
        this.adaptiveToolGuidance = adaptiveToolGuidance;
        this.verifyHighRiskActions = verifyHighRiskActions;
        this.runbooks = runbooks == null ? RunbookCatalog.empty() : runbooks;
    }

    /** Mène une investigation reçue jusqu'à un diagnostic ou une escalade. */
    public Outcome run(String tenant, String id) {
        String conversation = "investigation-" + id + "-" + UUID.randomUUID();
        Investigation current = engine.resume(tenant, id)
                .orElseThrow(() -> new IllegalArgumentException("Investigation introuvable : " + id));
        if (current.state() == InvestigationState.INGESTED) current = engine.triage(tenant, id);
        if (current.state() != InvestigationState.TRIAGED) {
            throw new IllegalStateException("Une exécution part d'une investigation reçue ou triée, pas " + current.state());
        }

        Answer posed = model.ask(tenant, conversation, hypothesesPrompt(current), Set.of());
        engine.recordTokens(tenant, id, posed.tokens());
        engine.hypothesize(tenant, id, hypotheses(posed.text(), current));

        ProposedAction action = null;
        int round = 0;
        while (round < maxRounds) {
            round++;
            current = engine.resume(tenant, id).orElseThrow();
            if (current.exhausted(clock.instant()) == null) {
                Answer collected = model.ask(tenant, conversation, collectionPrompt(current, round), allowedTools);
                recordCalls(tenant, id, collected);
                current = engine.resume(tenant, id).orElseThrow();
            }
            Answer evaluated = model.ask(tenant, conversation, evaluationPrompt(current), Set.of());
            engine.recordTokens(tenant, id, evaluated.tokens());
            Map<String, Object> verdict = firstObject(evaluated.text());
            action = action(verdict);
            var evaluation = engine.evaluate(tenant, id, revised(verdict, engine.resume(tenant, id).orElseThrow()));
            current = evaluation.investigation();
            if (current.state() != InvestigationState.INVESTIGATING) break;
        }
        if (current.state() == InvestigationState.INVESTIGATING) {
            current = engine.escalate(tenant, id, "tours de collecte épuisés (" + maxRounds + ") sans diagnostic");
        }
        if (current.state() != InvestigationState.DIAGNOSED) {
            // Sans diagnostic, l'action écrite par le modèle n'a rien sur quoi s'appuyer : la rendre
            // laisserait un appelant proposer une remédiation sur la seule foi d'un souvenir.
            return new Outcome(current, null, round);
        }
        if (verifyHighRiskActions && needsHighRiskVerification(current, action)) {
            Answer checked = model.ask(tenant, conversation, verificationPrompt(current, action), Set.of());
            engine.recordTokens(tenant, id, checked.tokens());
            if (!isVerificationApproved(checked.text())) {
                action = null;
            }
        }
        current = engine.conclude(tenant, id, action == null ? null : action.risk(), false);
        return new Outcome(current, action, round);
    }

    /**
     * Déclenche une contre-vérification sans outil uniquement pour les actions à risque ({@code N2}/{@code N3})
     * ou lorsque la marge entre les deux meilleures hypothèses actives est faible ({@code < 0.15}).
     */
    static boolean needsHighRiskVerification(Investigation investigation, ProposedAction action) {
        if (action == null) {
            return false;
        }
        if (action.risk() == RiskLevel.N2 || action.risk() == RiskLevel.N3) {
            return true;
        }
        List<Double> topScores = investigation.hypotheses().stream()
                .filter(h -> h.status() != HypothesisStatus.REFUTED && h.confidenceScore() != null)
                .map(Hypothesis::confidenceScore)
                .sorted(java.util.Comparator.reverseOrder())
                .limit(2)
                .toList();
        return topScores.size() == 2 && (topScores.get(0) - topScores.get(1)) < 0.15;
    }

    private String verificationPrompt(Investigation investigation, ProposedAction action) {
        return """
                Contre-vérification de sûreté (sans outil). Une action de niveau %s est proposée : `%s`
                avec les arguments %s. Vérifie si chaque argument et l'effet attendu sont directement
                étayés par les preuves enregistrées ci-dessous, sans extrapolation.

                Hypothèses :
                %s

                Preuves enregistrées :
                %s

                Réponds uniquement par un objet JSON :
                {"approved": true|false, "reason": "..."}
                """.formatted(action.risk(), action.tool(), action.arguments(),
                hypothesesText(investigation), evidenceText(investigation));
    }

    private boolean isVerificationApproved(String text) {
        Map<String, Object> parsed = firstObject(text);
        return Boolean.TRUE.equals(parsed.get("approved"));
    }

    private void recordCalls(String tenant, String id, Answer answer) {
        long tokens = answer.tokens();
        for (AgentEvent.ToolCall call : answer.tools()) {
            String tool = naming.canonical(call.tool());
            Instant at = instant(call.observedAt());
            ToolEnvelope envelope = new ToolEnvelope(call.failed() ? ToolEnvelope.Status.ERROR : ToolEnvelope.Status.SUCCESS,
                    new ToolEnvelope.Provenance(naming.family(call.tool()), at, call.durationMillis(),
                            risks.getOrDefault(tool, RiskLevel.N3), false, List.of()),
                    new ToolEnvelope.Coverage(stopReason(call.stopReason())), null, false);
            // Une mesure que le résultat ne déclare pas n'a pas échoué : seul un `measured: false` l'exclut.
            engine.record(tenant, id, tool, envelope, !Boolean.FALSE.equals(call.measured()), tokens);
            tokens = 0;
        }
        if (tokens > 0) engine.recordTokens(tenant, id, tokens);
    }

    private Instant instant(String observedAt) {
        try {
            return observedAt == null ? clock.instant() : Instant.parse(observedAt);
        }
        catch (DateTimeParseException ex) {
            return clock.instant();
        }
    }

    private static StopReason stopReason(String value) {
        if (value == null) return StopReason.NOT_REPORTED;
        try {
            return StopReason.valueOf(value);
        }
        catch (IllegalArgumentException ex) {
            return StopReason.NOT_REPORTED;
        }
    }

    /* ── Prompts ─────────────────────────────────────────────────────────── */

    private static String alert(Investigation investigation) {
        try {
            return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(investigation.alert());
        }
        catch (Exception ex) {
            return String.valueOf(investigation.alert());
        }
    }

    private String hypothesesPrompt(Investigation investigation) {
        return """
                Une alerte vient d'ouvrir une investigation. Tu ne disposes d'aucun outil pour cette étape.
                Pose de 2 à 4 hypothèses concurrentes sur sa cause, chacune vérifiable avec les outils de
                lecture listés plus bas. Inclus les causes plausibles que le contexte suggère, même si tu
                penses pouvoir les écarter : une cause écartée doit l'être par une preuve.

                Alerte :
                %s

                Outils de lecture disponibles pour la collecte : %s%s

                Réponds uniquement par un objet JSON :
                {"hypotheses": [{"hypothesis_id": "HYP-01", "statement": "...", "missing_checks": ["..."]}]}
                """.formatted(alert(investigation), toolList(), deploymentHypothesisHint());
    }

    private String collectionPrompt(Investigation investigation, int round) {
        return """
                Tour de collecte %d. Appelle les outils de lecture utiles pour confirmer ou réfuter chacune de
                ces hypothèses, en cherchant d'abord ce qui les départage. Chaque appel est enregistré comme
                preuve ; un appel inutile consomme le budget (%s). Termine par une phrase qui résume ce que
                tu as observé, sans conclure.

                Hypothèses :
                %s%s%s%s%s
                """.formatted(round, budget(investigation), hypothesesText(investigation),
                runbookGuidanceHint(investigation),
                adaptiveGuidanceHint(investigation),
                deploymentScopingHint(investigation), ragScopingHint(investigation));
    }

    String runbookGuidanceHint(Investigation investigation) {
        return runbooks.promptGuidance(investigation.alert(),
                java.time.LocalDate.ofInstant(clock.instant(), java.time.ZoneOffset.UTC));
    }

    String adaptiveGuidanceHint(Investigation investigation) {
        if (!adaptiveToolGuidance) {
            return "";
        }
        return InformationGainToolAdvisor.promptHint(investigation, allowedTools, naming, documentaryTools);
    }

    String deploymentHypothesisHint() {
        boolean hasDeploys = hasTool("kex_deployment_events", "deployments.list_recent");
        boolean hasChanges = hasTool("kex_recent_changes", "kafka.list_recent_changes");
        if (!hasDeploys && !hasChanges) return "";
        return "\n\nCorrélation release disponible : inclus explicitement l'hypothèse d'une régression liée à un "
                + "déploiement ou un changement Kafka récent (vérifiable et écartable par preuve).";
    }

    String deploymentScopingHint(Investigation investigation) {
        boolean hasDeploys = hasTool("kex_deployment_events", "deployments.list_recent");
        boolean hasChanges = hasTool("kex_recent_changes", "kafka.list_recent_changes");
        if (!hasDeploys && !hasChanges) return "";
        Instant base = investigation.createdAt() != null ? investigation.createdAt() : clock.instant();
        Instant since = base.minus(Duration.ofHours(2));
        String component = alertComponent(investigation.alert());
        String topic = alertValue(investigation.alert(), List.of("topic", "kafka_topic"));
        StringBuilder sb = new StringBuilder("\n\nCorrélation déploiements & changements récents (depuis ")
                .append(since).append(") : ");
        if (hasDeploys) {
            sb.append("appelle `kex_deployment_events` avec `since=\"").append(since).append("\"");
            if (component != null) {
                sb.append("`, `componentIds=[\"").append(component).append("\"]");
            } else {
                sb.append('`');
            }
            if (hasChanges) sb.append(" ; ");
        }
        if (hasChanges) {
            sb.append("appelle `kex_recent_changes` avec `since=\"").append(since).append("\"");
            if (topic != null) {
                sb.append("`, `topics=[\"").append(topic).append("\"]");
            } else {
                sb.append('`');
            }
        }
        if (hasTool("spectra_search", null) && component != null) {
            sb.append(". Si un déploiement récent ressort, recoupe immédiatement via `spectra_search` avec "
                    + "`componentId=\"").append(component).append("\"` et `docType=\"PR_IMPACT\"`");
        }
        sb.append('.');
        return sb.toString();
    }

    String ragScopingHint(Investigation investigation) {
        if (!hasTool("spectra_search", null)) return "";
        String component = alertComponent(investigation.alert());
        if (component == null) return "";
        String freshnessNote = docFreshnessHint.apply(component);
        String freshnessSuffix = freshnessNote == null || freshnessNote.isBlank() ? "" : "\n" + freshnessNote.strip();
        return """


                Documentation Argos RAG disponible : pour le composant « %s », cible d'abord `spectra_search`
                avec `componentId="%s"` et `docType="DEX"` ou `docType="POSTMORTEM"` (puis `PR_IMPACT`/`RUNBOOK`/`DAT`/`SPEC`
                ou sans filtre si aucun document indexé ne répond), et appelle `spectra_read_document` pour
                relire la procédure citée.%s
                """.formatted(component, component, freshnessSuffix).stripTrailing();
    }

    private boolean hasTool(String rawName, String canonicalRole) {
        return allowedTools.stream().anyMatch(exposed -> {
            String canonical = naming.canonical(exposed);
            if (canonicalRole != null && canonicalRole.equals(canonical)) return true;
            return rawName.equals(exposed) || rawName.equals(canonical)
                    || exposed.endsWith("__" + rawName) || canonical.endsWith("__" + rawName);
        });
    }

    static String alertComponent(Map<String, Object> alert) {
        return alertValue(alert, List.of("component_id", "componentId", "component", "service", "app"));
    }

    private static String alertValue(Map<String, Object> alert, List<String> keys) {
        if (alert == null || alert.isEmpty()) return null;
        for (String key : keys) {
            String value = nonBlankString(alert.get(key));
            if (value != null) return value;
        }
        for (String containerKey : List.of("scope", "labels")) {
            Object nestedObj = alert.get(containerKey);
            if (nestedObj instanceof Map<?, ?> nested) {
                for (String key : keys) {
                    String value = nonBlankString(nested.get(key));
                    if (value != null) return value;
                }
            }
        }
        return null;
    }

    private static String nonBlankString(Object value) {
        if (value instanceof String s && !s.isBlank()) return s.strip();
        return null;
    }

    private String evaluationPrompt(Investigation investigation) {
        return """
                Confronte les hypothèses aux preuves enregistrées ci-dessous. Tu ne disposes d'aucun outil pour
                cette étape. Cite les preuves par leur identifiant exact (EV-nnn) et par l'outil qui les a
                produites ; une preuve qui n'est pas dans cette liste ne sera pas comptée. Ne donne aucun score :
                le harnais le calcule. Dans « statement », nomme précisément la cause (identifiants, tables,
                processus, versions) telle que les preuves la montrent.

                Hypothèses :
                %s

                Preuves enregistrées :
                %s

                Réponds uniquement par un objet JSON :
                {"hypotheses": [{"hypothesis_id": "HYP-01", "statement": "...",
                  "supporting_evidence": [{"evidence_id": "EV-001", "tool": "...", "observation": "..."}],
                  "refuting_evidence": [{"evidence_id": "EV-002", "tool": "...", "observation": "..."}],
                  "missing_checks": ["..."]}],
                 "proposed_action": {"tool": "...", "arguments": {}, "risk_level": "N0|N1|N2|N3",
                  "runbook_id": null, "verification_plan": ["..."]}}
                Mets "proposed_action" à null si aucune action n'est justifiée.
                """.formatted(hypothesesText(investigation), evidenceText(investigation));
    }

    private String toolList() {
        return allowedTools.isEmpty() ? "aucun" : allowedTools.stream().map(naming::canonical).sorted()
                .collect(Collectors.joining(", "));
    }

    private static String budget(Investigation investigation) {
        InvestigationBudget budget = investigation.budget();
        return budget.maxToolCalls() == 0 ? investigation.toolCalls() + " appels faits, sans plafond"
                : investigation.toolCalls() + " appels faits sur " + budget.maxToolCalls();
    }

    private static String hypothesesText(Investigation investigation) {
        return investigation.hypotheses().stream().map(h -> "- " + h.hypothesisId() + " : " + h.statement()
                + (h.missingChecks().isEmpty() ? "" : " (contrôles manquants : " + String.join(" ; ", h.missingChecks()) + ")"))
                .collect(Collectors.joining("\n"));
    }

    private static String evidenceText(Investigation investigation) {
        if (investigation.observations().isEmpty()) return "(aucune)";
        return investigation.observations().stream().map(o -> "- " + o.evidenceId() + " : " + o.tool() + " — "
                + (o.status() != ToolEnvelope.Status.SUCCESS ? "appel en échec, ne prouve rien"
                : o.documentary() ? "document : oriente, ne prouve pas"
                : !o.measured() ? "mesure en échec, ne compte ni pour ni contre"
                : "réussi, relevé " + o.stopReason()))
                .collect(Collectors.joining("\n"));
    }

    /* ── Lecture des réponses ────────────────────────────────────────────── */

    /** Hypothèses posées par le modèle, ramenées à 2 à 4 ; une rivale explicite comble un manque. */
    List<Hypothesis> hypotheses(String text, Investigation investigation) {
        List<Hypothesis> result = new ArrayList<>();
        for (Map<String, Object> raw : list(firstObject(text).get("hypotheses"))) {
            if (result.size() == InvestigationEngine.MAX_HYPOTHESES) break;
            String statement = string(raw.get("statement"));
            if (statement == null) continue;
            String id = "HYP-%02d".formatted(result.size() + 1);
            result.add(new Hypothesis(id, statement, HypothesisStatus.PROPOSED, null, null, List.of(), List.of(),
                    List.of(), strings(raw.get("missing_checks"))));
        }
        // Une hypothèse seule n'a pas de rivale à réfuter : elle ne franchirait jamais le seuil. Le
        // manque est dit tel quel plutôt que comblé par une cause inventée.
        while (result.size() < InvestigationEngine.MIN_HYPOTHESES) {
            result.add(new Hypothesis("HYP-%02d".formatted(result.size() + 1),
                    "Autre cause, non formulée par le modèle", HypothesisStatus.PROPOSED, null, null, List.of(), List.of(),
                    List.of(), List.of()));
        }
        return result;
    }

    /**
     * Hypothèses révisées, rapprochées de celles qui sont posées par leur identifiant ; une
     * hypothèse que le modèle omet est gardée telle quelle, une qu'il invente est ignorée.
     */
    List<Hypothesis> revised(Map<String, Object> verdict, Investigation investigation) {
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> raw : list(verdict.get("hypotheses"))) {
            String id = string(raw.get("hypothesis_id"));
            if (id != null) byId.putIfAbsent(id.toUpperCase(Locale.ROOT), raw);
        }
        String window = investigation.createdAt() + "/" + clock.instant().plusSeconds(1);
        return investigation.hypotheses().stream().map(posed -> {
            Map<String, Object> raw = byId.get(posed.hypothesisId());
            if (raw == null) return posed;
            String statement = string(raw.get("statement"));
            // La fenêtre est celle de l'investigation : seuls ses propres appels sont dans le registre.
            return new Hypothesis(posed.hypothesisId(), statement == null ? posed.statement() : statement,
                    HypothesisStatus.PROPOSED, null, window, evidence(raw.get("supporting_evidence")),
                    evidence(raw.get("refuting_evidence")), List.of(), strings(raw.get("missing_checks")));
        }).toList();
    }

    ProposedAction action(Map<String, Object> verdict) {
        if (!(verdict.get("proposed_action") instanceof Map<?, ?> raw)) return null;
        String tool = string(raw.get("tool"));
        if (tool == null) return null;
        String canonical = naming.canonical(tool);
        // Le niveau écrit par le modèle n'est pas cru : c'est celui du catalogue, N3 pour un inconnu.
        RiskLevel risk = risks.getOrDefault(canonical, RiskLevel.N3);
        @SuppressWarnings("unchecked")
        Map<String, Object> arguments = raw.get("arguments") instanceof Map<?, ?> args ? (Map<String, Object>) args : Map.of();
        return new ProposedAction(canonical, arguments, risk, string(raw.get("runbook_id")),
                strings(raw.get("verification_plan")));
    }

    private List<Evidence> evidence(Object value) {
        List<Evidence> result = new ArrayList<>();
        for (Map<String, Object> raw : list(value)) {
            String tool = string(raw.get("tool"));
            String observation = string(raw.get("observation"));
            if (tool == null) continue;
            result.add(new Evidence(string(raw.get("evidence_id")), null, naming.canonical(tool), null,
                    observation == null ? "(non décrite)" : observation));
        }
        return result;
    }

    /** Premier objet JSON équilibré d'une réponse texte ; vide si aucun n'est lisible. */
    static Map<String, Object> firstObject(String text) {
        if (text == null) return Map.of();
        for (int start = text.indexOf('{'); start >= 0; start = text.indexOf('{', start + 1)) {
            try (JsonParser parser = JSON.createParser(text.substring(start))) {
                Map<String, Object> value = JSON.readValue(parser, new TypeReference<>() { });
                if (value != null) return value;
            }
            catch (Exception ignored) {
                // L'accolade suivante peut ouvrir l'objet attendu, après un exemple ou du texte.
            }
        }
        return Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object value) {
        if (!(value instanceof List<?> items)) return List.of();
        return items.stream().filter(Map.class::isInstance).map(item -> (Map<String, Object>) item).toList();
    }

    private static List<String> strings(Object value) {
        if (!(value instanceof List<?> items)) return List.of();
        return items.stream().map(InvestigationRunner::string).filter(java.util.Objects::nonNull).toList();
    }

    private static String string(Object value) {
        return value instanceof String text && !text.isBlank() ? text.strip() : null;
    }

    /** Durée depuis le triage, pour les mesures (MTTI = de {@code INGESTED} à {@code DIAGNOSED}). */
    public static Duration timeToDiagnosis(Investigation investigation) {
        Instant ingested = investigation.createdAt();
        return investigation.events().stream().filter(event -> event.to() == InvestigationState.DIAGNOSED).findFirst()
                .map(event -> Duration.between(ingested, event.at())).orElse(null);
    }
}
