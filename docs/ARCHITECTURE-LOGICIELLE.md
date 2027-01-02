# Architecture logicielle

> Guide d'[Argos Supervisor](../README.fr.md), de la [suite ARGOS](https://devdownin.github.io/Argos/).

Document de référence : ce que le code **est** aujourd'hui, composant par composant. Les raisons
de chaque choix — et l'historique des défauts qui les ont imposés — vivent dans le journal de
décisions [`ARCHITECTURE.md`](ARCHITECTURE.md) ; les propriétés, dans
[`CONFIGURATION.md`](CONFIGURATION.md). Pour une présentation pédagogique, sans prérequis, voir le
[guide Word](guide/README.md). Chaque nom de classe, de route, de table et d'état cité
ici existe dans le code ; un nom qui disparaît du code doit disparaître d'ici.

## Sommaire

1. [Contexte](#1-contexte)
2. [Vue d'ensemble des conteneurs](#2-vue-densemble-des-conteneurs)
3. [Pile technique](#3-pile-technique)
4. [Découpage en paquets](#4-découpage-en-paquets)
5. [Surface HTTP](#5-surface-http)
6. [Sécurité](#6-sécurité)
7. [Chaîne d'appel du modèle](#7-chaîne-dappel-du-modèle)
8. [Flux d'exécution](#8-flux-dexécution)
9. [Persistance et données](#9-persistance-et-données)
10. [Configuration, profils et fonctions optionnelles](#10-configuration-profils-et-fonctions-optionnelles)
11. [Console d'exploitation](#11-console-dexploitation)
12. [Déploiement](#12-déploiement)
13. [Observabilité](#13-observabilité)
14. [Tests et chaîne de qualité](#14-tests-et-chaîne-de-qualité)
15. [Invariants transverses](#15-invariants-transverses)

---

## 1. Contexte

Argos Supervisor est un agent conversationnel et un superviseur d'exploitation. Il ne détient pas de
données métier : il **interroge** des serveurs MCP (par défaut celui d'Argos Explorer, en
lecture seule), **raisonne** avec un fournisseur de modèle, et **recommande ou exécute** des
actions sous une politique d'autonomie gouvernée par des humains.

```mermaid
flowchart LR
    op([Opérateur / Admin]) -->|navigateur| console[Control Center<br/>statique]
    client([Client API / CI]) -->|bearer · OIDC| agent
    console -->|REST + SSE| agent[Argos Supervisor<br/>Spring Boot 4 · :8081]
    agent -->|HTTPS| llm[(Fournisseur de modèle<br/>Anthropic · OpenAI · Ollama · vLLM)]
    agent -->|MCP streamable-HTTP| explorer[Argos Explorer<br/>serveur MCP lecture seule]
    agent -->|MCP HTTP ou stdio isolé| other[Autres serveurs MCP]
    agent -.->|profil shared-memory| pg[(PostgreSQL)]
    agent -->|webhook · Slack · Teams · SMTP| chan[Canaux de notification]
    chan -.->|rappel signé HMAC| agent
    ext([Autre agent / IDE]) -->|MCP JSON-RPC| agent
    prom[(Prometheus)] -->|scrape METRICS| agent
    agent -->|OTLP| otel[(Collecteur OpenTelemetry)]
```

Trois rôles cohabitent dans le même processus :

| Rôle | Entrée | Composant pivot |
|---|---|---|
| Agent conversationnel | `POST /api/agent/chat*` | `AgentService` |
| Superviseur d'exploitation | cycle manuel ou planifié | `SupervisionService` |
| Serveur MCP (Argos Supervisor exposé à d'autres agents) | `POST /api/agent/mcp-server` | `KexMcpServerController` |

## 2. Vue d'ensemble des conteneurs

| Conteneur | Technologie | Responsabilité | Obligatoire |
|---|---|---|---|
| Agent | JAR Spring Boot, image `eclipse-temurin:21-jre`, utilisateur `10001` | API, console, supervision, MCP client et serveur | oui |
| Fournisseur de modèle | API externe ou local (profils `ollama`, `vllm`) | génération, appels d'outils | non (sans clé : état `DEGRADED`) |
| Serveurs MCP | HTTP streamable ou processus stdio | outils, ressources, prompts | non (initialisation paresseuse) |
| PostgreSQL | sous le profil `shared-memory` | état partagé multi-instance, migrations Flyway | non |
| Volume `/var/lib/kex` | fichiers JSON / répertoires | état mono-instance hors `shared-memory` | recommandé |

Les fichiers `compose/` assemblent ces conteneurs : `smoke.yml` (agent + serveur MCP factice),
`demo.yml`, `shared-memory.yml` (PostgreSQL), `forecasts.yml` / `forecast-ci.yml` (pile de
prévision), `autoroutes.yml`, `spectrallm.yml`.

## 3. Pile technique

| Domaine | Choix |
|---|---|
| Langage / runtime | Java 21, threads virtuels (`spring.threads.virtual`) |
| Cadre | Spring Boot 4.2, Spring MVC (pas WebFlux ; Reactor sert aux flux SSE) |
| IA | Spring AI 2.1 : `spring-ai-starter-model-anthropic`, `-openai`, `-mcp-client`, `-model-chat-memory`, `-vector-store`, `-vector-store-advisor` |
| Sécurité | `spring-boot-starter-security`, `oauth2-resource-server` (JWT OIDC optionnel) |
| Résilience | Resilience4j : `circuitbreaker`, `retry`, `reactor`, `micrometer` |
| Persistance | fichiers (défaut) ou JDBC PostgreSQL + Flyway (`shared-memory`) |
| Validation | `spring-boot-starter-validation`, `json-schema-validator` (sortie structurée, arguments d'outil) |
| Documentation API | `springdoc-openapi` (`/v3/api-docs`, `/swagger-ui`) |
| Observabilité | Actuator, Micrometer Prometheus, tracing OpenTelemetry (OTLP) |
| Messagerie | `spring-boot-starter-mail` (canal e-mail, commandes Gmail) |
| Qualité | Spotless (format + en-tête SPDX), JaCoCo (85 % instructions, 70 % branches), CycloneDX (SBOM) |
| Console | HTML/CSS/modules ES natifs, aucune étape de build |

## 4. Découpage en paquets

Racine : `com.kex.agent`. Dépendances dominantes : `web` → `agent` → `config`/`tools`/`mcp`/`memory`
→ fournisseurs ; `supervision` → `agent` + `mcp` ; `execution`, `workspace`, `automation` →
`agent`/`supervision`.

```mermaid
flowchart TB
    web --> agent
    web --> mcp
    workspace --> agent
    workspace --> execution
    automation --> agent
    execution --> agent
    execution --> mcp
    supervision --> agent
    supervision --> mcp
    supervision --> channels
    skills --> memory
    skills --> agent
    agent --> config
    agent --> tools
    agent --> memory
    agent --> harness
    agent --> knowledge
    tools --> mcp
    kafka --> mcp
    ui --> agent
    mcp --> isolation
    channels --> supervision
    architect --> agent
    architect --> mcp
    amis --> investigation
    amis --> requirement
    amis --> tools
    amis --> supervision
    amis --> config
```

### 4.1 `agent` — conversation

| Classe | Rôle |
|---|---|
| `AgentService` | Point d'entrée de toute conversation : `ask`, `askStructured`, `stream`, variantes `askReadOnly`, `askForTask`, `streamReadOnly`, `streamForTask`, rejeux `probe` / `probeTogether`, `clear`. Assemble outils, contexte durable, compétences, connaissance et les deux blocs système. |
| `AgentAnswer`, `AgentStructuredAnswer`, `AgentStream`, `AgentEvent`, `AgentUsage`, `AgentProbe` | Contrats de sortie (texte, JSON validé, flux SSE typé, consommation, rejeu). |
| `JsonSchemaOutputConverter` | Sortie structurée validée contre un JSON Schema fourni par l'appelant. |
| `SuggestionService`, `SuggestionProperties` | Une à trois questions de relance après une réponse du chat : un appel au modèle à part, sans outil ni mémoire, imputé au budget de l'appelant, servi par `ChatSuggestionController` (`POST /api/agent/chat/suggestions`). Débrayable par `kex.agent.suggestions.enabled` et par l'interrupteur de la console. |
| `SecondOpinionService`, `SecondOpinionProperties` | Relecture d'une réponse par un autre modèle, à la demande : ni outil ni mémoire, verdict `ACCORD`, `RESERVES` ou `DESACCORD`, et mention explicite quand c'est le même modèle. Servi par `SecondOpinionController` (`POST /api/agent/chat/second-opinion`). |
| `ModelUsageMeter` | Taille du dernier contexte envoyé et part relue du cache, mesurées à chaque appel par `BudgetedChatModel` et rendues dans `AgentUsage`. |
| `ChatFeedbackController` | `POST /api/agent/chat/feedback` : un avis sur une réponse devient un compteur, sans question, réponse ni auteur. Seul un endpoint déclaré au routeur devient une étiquette. |
| `TokenBudgetService`, `BudgetRepository` (`File…`/`Jdbc…`), `BudgetController` | Budget de jetons journalier, réservé avant l'appel, partagé en base sous `shared-memory`. |
| `ToolCallRecorder`, `ToolResultEvidence` | Trace des appels d'outils d'un échange, preuves citables par la supervision. |
| `AnswerEvidence` | Contrôle déterministe des chiffres d'une réponse de chat : se retrouvent-ils dans les résultats d'outils reçus ? Alerte (`evidence` dans la réponse et dans le flux SSE), jamais un refus. |
| `SkillReaderTool` | Outil `read_skill` : lecture à la demande des compétences de domaine indexées. |
| `TaskToolPolicy` | Allowlist d'outils d'une étape de tâche durable. |
| `KafkaOperationalPlaybooks`, `AutoroutesOperationalPlaybook` | Procédures injectées selon la demande. |

### 4.2 `config` — câblage transverse

| Classe | Rôle |
|---|---|
| `AgentConfig` | `ChatClient` de l'agent (`MessageChatMemoryAdvisor`, `QuestionAnswerAdvisor` optionnel, `SimpleLoggerAdvisor` optionnel) et `ChatMemory` (`BoundedChatMemory`). |
| `BudgetConfig` | `BeanPostProcessor` qui décore tout `ChatModel` (voir §7). |
| `BudgetedChatModel`, `RoutingChatModel`, `LlmRoutingConfig`, `LlmRoutingProperties` | Budget de jetons ; routage par profil de tâche (`kex.models`), filtrage par capacités et palier `CapabilityTier` (`SMALL_LOCAL`, `MID`, `FRONTIER`), disjoncteur isolé par endpoint, Canary et Shadow Mode A. |
| `LlmCatalogService`, `LlmViewService`, `LlmView`, `LlmViewController`, `LlmProviderCheck` | Catalogue des modèles, vue console (routes, `ShadowView`, `CanaryView`), avertissement de démarrage sur la configuration du fournisseur. |
| `SecurityConfig`, `ApiKeyAuthFilter`, `ApiKeyAuthenticationEntryPoint`, `ApiKeyAwareBearerTokenResolver`, `JwtActorConverter`, `ActorIdentity`, `ApiRole` | Authentification bearer / JWT, rôles, identité d'audit (§6), `Content-Security-Policy` de la console. |
| `RateLimitFilter`, `TokenBucket`, `InMemoryRateLimiter`, `JdbcRateLimiter` | Limite de débit par clé, locale ou partagée. |
| `AgentToolRegistry`, `RecordingToolCallbackProvider` | Outils internes exposés au modèle ; enveloppe `<tool_result trust="untrusted">` de chaque résultat. |
| `McpBearerTokenCustomizer`, `ClientCredentialsTokenSource`, `McpTraceContextCustomizer` | Authentification sortante vers les serveurs MCP (statique ou OAuth2 client credentials), propagation du contexte de trace. |
| `ResilienceConfig` | Disjoncteurs `agent-model` et `mcp-tool-<connexion>` (partagé entre l'appel direct et les outils du modèle ; `mcp-tool` seul pour une connexion inconnue), retry. |
| `OpenApiConfig`, `StaticResourceConfig` (dans `web`) | Spécification OpenAPI ; service de la console. |

### 4.3 `tools` — contrôle des outils

| Classe | Rôle |
|---|---|
| `ToolSelectionService` | Sous-ensemble d'outils pertinent pour une demande (éteint par défaut, trié par nom pour préserver le cache du fournisseur). |
| `ToolInvocationPolicy` | Politiques `denied` (absolu) et `governed-only` (caché au modèle et à l'appel direct, atteignable seulement par `McpToolCatalog.callGoverned`). |
| `ToolOutputScrubber`, `TelemetryInjectionGuard`, `ToolResultPreview`, `ToolControlProperties` | Masquage déterministe des secrets/PII, neutralisation anti-injection de la télémétrie (*AIOpsDoom*), troncature des résultats, réglages. |

### 4.4 `mcp` — client, catalogue, serveur

| Sous-ensemble | Classes |
|---|---|
| Invocation | `McpToolCatalog` (`call`, `callGoverned`, ressources, `prompt` → `McpPromptRendering`, diagnostics), `DynamicMcpToolCallbackProvider`, `BudgetedMcpCallback`, `ConnectionTrackingToolNames` (nom d'outil → connexion, pour le disjoncteur par serveur), `McpServerRateLimiter` |
| Époques du protocole | `McpCatalogClient` (interface du catalogue, client 2025 délégué tel quel), `ModernCatalogClient` (connexion 2026-07-28 vue comme un client 2025), `ConnectionTrackingToolNames` (même nom d'outil pour les deux époques), `McpModernTraceContext` (trace de l'appelant portée par le contexte de transport du SDK) |
| Inventaire dynamique | `McpServerRegistration`, `EncryptedMcpServerStore` (fichier chiffré `mcp-servers.enc`), `McpSecretRotation`, `McpConfigurationBundle`, `McpRuntimeServerView`, `McpToolDiff` |
| Santé | `McpConnectionWatch` (ouverture bornée des connexions), `McpOutage` (cause d'une panne), `McpHealthCheckScheduler`, `McpHealthSample`, `McpServerDiagnostics`, `McpConnectionTestResult` |
| Catalogue d'installation | `McpCatalogController`, `McpRecommendedCatalog`, `McpCatalogDiscoveryService`, sources `OfficialMcpRegistrySource` et `DockerMcpCatalogSource`, `McpTrustScoreCalculator` (`McpTrustScore`, `McpTrustCriterion*`) |
| Argos Supervisor comme serveur MCP (`mcp/server`) | `KexMcpServerController` (JSON-RPC, MCP 2025 et 2026-07-28 : `initialize`, `server/discover`, `ping`, `tools/list`, `tools/call`, `resources/*`, `prompts/*`), `McpServerCatalog`, `McpClientSessionRegistry`, `McpServerRateLimiter`, `McpGovernedDecisionService` / `GovernedMutationRequest`, `McpServerAuditPublisher`, `KexMcpServerHealthIndicator` |

Outils exposés par Argos Supervisor : `kex_status`, `kex_overview`, `kex_alerts`, `kex_incidents`,
`kex_pending_decisions`, `kex_diagnose_process`, `kex_diagnose_topic`, `kex_supervision_triage`.
Les mutations passent par une décision gouvernée, jamais par un appel direct.

### 4.5 `isolation`

`IsolatedStdioCommand`, `StdioIsolationProperties` : enveloppe de lancement d'un serveur MCP
stdio (commande, environnement, limites).

### 4.6 `memory` — mémoire et apprentissage

| Classe | Rôle |
|---|---|
| `MemoryService`, `MemoryRepository` (`InMemory…`, `File…`, `Jdbc…`), `MemoryController`, `OperationalBeliefExtractor` | Faits mémorisés par propriétaire, masquage avant écriture, détection des conflits bi-temporels et lectures historiques `asOf` (`superseded_at`). |
| `LongTermMemoryService`, `LongTermMemoryController` | Résumés d'échanges `UNVERIFIED` → `VERIFIED` / `CONTRADICTED`, façonnage du contexte durable selon `CapabilityTier` et déduplication de session. |
| `LearningEntry`, `LearningRepository` (`File…`, `Jdbc…`), `LearningEvidence`, `SkillScope` (`INVARIANT`, `DOMAIN`), `SkillProbe`, `ProbeContract` | Entrées apprises (compétences, résumés), rejeux contrastifs et contrats de sortie déterministes (`contains:`, `not_contains:`, `regex:`, `json_keys:`, `manual:`). |
| `DurableContext`, `DurableFiles`, `MemoryTools` | Contexte durable injecté ; outils de mémoire exposés au modèle (dont `asOf` sur `recall_facts`). |

### 4.7 `skills` — gouvernance des compétences

| Classe | Rôle |
|---|---|
| `SkillsService` | Cycle de vie `PENDING` → `APPROVED` / `REJECTED` → `RETIRED`, classement (`ranked`), injection, déclencheurs normalisés, refus d'un texte déjà jugé (`SkillAlreadyJudgedException`). |
| `SkillProbeService`, `ProbeSuggestion`, `SkillPromotionDiagnostics` | Rejeu contrastif d'une candidate (seule ou groupée, avec contrat `ProbeContract` optionnel), sans écriture en mémoire long-terme, et diagnostic consultatif pré-approbation via `PromotionGate`. |
| `SkillCurator`, `SkillCuration` | Ce qui est mesurable : active, dormante, doublon, non revue. Ne retire rien. |
| `RefusalSkillProposer` | Transforme N refus concordants (`RepeatedRefusals`) en proposition déterministe. |
| `McpSkillImporter`, `McpSkillImportController`, `McpSkillsExtensionClient` | Import des compétences qu'un serveur MCP publie : `skills/list` (extension SEP-2640, connexion 2026-07-28) ou la ressource `kex://skills`, puis `skill://{name}/SKILL.md` ; empreinte SHA-256 recalculée, frontmatter comparé, déclencheurs tirés du nom, entrée en revue `PENDING`. |
| `CharterService`, `CharterController`, `Charter` | Charte versionnée, écrite par un `ADMIN`, hors circuit de revue. |

### 4.8 `harness` — contexte long

| Classe | Rôle |
|---|---|
| `ContextManagingChatModel`, `ContextCompactor`, `CompactingChatMemory`, `ContextSession` | Compaction de l'historique au-delà d'un seuil (`kex.agent.harness.compaction.enabled`), en épinglant les preuves d'investigation (`EV-nnn`, `[bloquant]`, `refuting_evidence`) hors résumé. |
| `SessionDeltaTracker`, `ContextDeltaReaderTool` | Déduplication par session (`kex.agent.harness.delta.enabled`) des blocs inchangés déjà livrés, relecture à la demande (`read_delivered_context`) et réinitialisation automatique après compaction. |
| `ToolResultRepository` (`File…`, `Jdbc…`), `StoredToolResults`, `ToolResult`, `HarnessTools` | Résultats d'outils volumineux stockés hors contexte, relus à la demande. |
| `ConversationLock` | Exclusion par conversation (table `kex_harness_lock` sous `shared-memory`). |
| `UntrustedText` | Marquage du texte d'origine externe. |
| `CompletionGate`, `ToolBudgetReminder`, `SelfImprovementMemory`, `PromotionGate` | Verrou borné pré-clôture, rappel de budget d'outils à 80 %, journal SIM (`docs/harness-sim.json`), porte anti-régression à 5 invariants et classifieur déterministe `FailureClass`. |

### 4.9 `knowledge`

`KnowledgeService`, `KnowledgeController`, `KnowledgeConfig`, `ArgosRagFrontmatter`,
`OntologyQueryExpander` : base vectorielle optionnelle (`kex.agent.knowledge.enabled`) branchée par
`QuestionAnswerAdvisor`, avec extraction du frontmatter `argos-rag-doc/v1`, filtrage par facettes
`argos_doc_type` (`ONTOLOGY`, `ARCH_DIFF`, `SYSTEM_LANDSCAPE`, `APPLICATION_DOSSIER`), boost par
intention dans le reclassement et expansion de requête polyglotte bornée. Le bean `VectorStore`
n'existe que sous cette propriété.

### 4.10 `supervision` — le superviseur

| Groupe | Classes |
|---|---|
| Orchestration | `SupervisionService` (`runCycle`, `approve`, `reject`, `pause`/`resume`, maintenance, politique, vues), `SupervisionController` |
| Analyse | `CycleAnalysis` (findings sourcés, snapshots), `Observation`, `Anomaly`, `Coverage`, `StopReason`, `ProcessSnapshot`, `ProcessHistoryPoint`, `CorrelatedIncident`, `Alert` |
| Suivi des alertes | `AlertTracker` (rattache les anomalies d'un cycle aux alertes ouvertes, conclut ou non à la résolution), `AlertEpisode`, `AlertStatus`, `AlertHandling`, `AlertNote` |
| Politique | `SupervisionPolicy`, `PolicyUpdate`, `Autonomy`, `ExecutionMode`, `Capability`, `Thresholds`, `ThresholdOverrides` |
| Décision | `Decision`, `DecisionStatus`, `ActionBinding` (`preconditions`, `rollback`, `cooldown`, `maxPerHour`), `PreconditionBinding`, `ActionPreconditions`, `RollbackBinding`, `ActionCadenceGuard`, `ForbiddenActionGuard` (verrouillage des opérations Kafka hors périmètre), `SupervisionGuardrailMetrics` (compteurs Micrometer et `AgentPerformance` Palier 3), `AutonomyQualification`, `AutonomyQualificationTracker` (suivi Palier 2 → 3 et rétrogradation automatique par couple `(processId, capability)`, requalification `ADMIN`), `VerificationBinding`, `ActionVerification`, `RepeatedRefusals` |
| Planification | `SupervisionScheduler`, `CycleLock` (`LocalCycleLock`, `JdbcCycleLock`), `SupervisionScheduleConsistencyCheck` |
| État et audit | `SupervisionStateRepository` (`InMemory…`, `Jdbc…`), `AuditRepository` (`InMemory…`, `Jdbc…`), `ProcessDefinitionRepository` (`File…`, `Jdbc…`), `MaintenanceWindow` |
| Notification | `WebhookNotifier`, `NotifyProperties` |

### 4.11 `execution` — tâches durables

`TaskService`, `TaskPlanner`, `TaskGateway`, `TaskContracts`, `TaskController`,
`TaskRepository` (`File…`, `Jdbc…`), `DurableTask`, `TaskPlan`. Activé par
`kex.agent.tasks.enabled`.

### 4.12 `workspace` — espace utilisateur

`WorkspaceService`, `WorkspaceController`, `WorkspaceStore`, `WorkspaceRequest`,
`WorkspaceResultContract`, ainsi que les missions guidées (`MissionController`, `MissionService`,
`MissionCatalog`, `MissionEvaluator`, `MissionStore`, `MissionModels`) : demandes d'un utilisateur
`CHAT`, en flux, reprenables, preuves structurées et liens vers une tâche durable.

### 4.13 `automation`

`AutomationService`, `AutomationController`, `ScheduledTaskExecutor`, `JdbcAutomationRepository`,
`AutomationAudit` : prompts planifiés, uniquement sous `shared-memory` et
`kex.agent.automation.enabled`.

### 4.14 `channels`

`ChannelNotifier` répartit vers `SlackChannelAdapter`, `TeamsChannelAdapter`,
`EmailChannelAdapter`. Entrées signées : `InboundApprovalController` (`InboundSignature`) et
`SlackInteractivityController` (`SlackRequestSignature`) ; commandes par e-mail :
`GmailCommandReceiver`.

### 4.15 `a2a` — protocole Agent-to-Agent (binding JSON-RPC v1.0)

| Groupe | Classes |
|---|---|
| Client et registre | `A2aClient`, `A2aHttpClient` (méthodes v1.0, repli sur les anciens noms, `ReadDeadline` et `BoundedInputStream` pour borner la lecture), `A2aAgentCard`, `A2aTask`, `A2aTaskState`, `A2aStreamEvent`, `A2aEndpointValidator`, `A2aDelegationContext`, `A2aAgentRegistry` (approbation liée à la destination), `A2aAgentRecord`, `EncryptedA2aAgentStore`, `JdbcA2aAgentRepository`, `A2aRegistryController`, `A2aCapabilityPolicy` (admission des délégations de mission) |
| Serveur A2A | `A2aServerProperties`, `A2aServerTaskStore` (`InMemoryA2aServerTaskStore`, `JdbcA2aServerTaskStore` sous `shared-memory`), `A2aServerService`, `A2aServerController` (`/.well-known/agent-card.json` public ; `/api/agent/a2a/v1` en JSON ou SSE selon la méthode ; `/api/agent/a2a/v1/stream`, ancien flux) |
| Délégations et orchestration | `A2aDelegationRecord`, `A2aDelegationRepository`, `FileA2aDelegationRepository`, `JdbcA2aDelegationRepository`, `A2aTaskLifecycleService`, `A2aDelegationController`, `A2aMissionPlan`, `A2aMissionResult`, `A2aMissionOrchestrator`, `A2aMissionController` |
| Observabilité | `A2aMetrics`, `A2aMetricsController` (`/api/agent/a2a/metrics`) |

### 4.16 `kafka`

Vue technique, sans recalcul : `KafkaViewService` (topics, lag via `MeasuredValue`),
assistant Flink SQL gouverné (`KafkaSqlAssistController`, `KafkaSqlAssistService`,
`KafkaSqlAssistRequest`, `KafkaSqlAssistResponse`),
`ForecastViewService`, `ForecastResourceService`, `ForecastReadinessService`,
`ForecastAssociationService` (`File…`/`Jdbc…` repository).
`MetricReconciliationContract` fixe les champs de la réconciliation des métriques d'ARGOS
(`POST /api/mcp/metrics/reconcile` d'Explorer) qu'Argos Supervisor envoie et lit ; un contrat vivant des tests
les rejoue contre l'Explorer du job `explorer-contract`
et saute tant que l'image épinglée ne sert pas ce point d'entrée.

### 4.17 `ui` — vues A2UI des résultats d'outils

Phases 1 à 3 de [`A2UI-ROADMAP.md`](A2UI-ROADMAP.md), éteintes par défaut (`kex.ui.a2ui.enabled`). Un
présentateur par outil met le résultat en forme en code ; le modèle n'écrit aucune valeur de la vue. Les
boutons d'une vue ne relancent qu'un outil en lecture seule, avec l'appel que le serveur a retenu.

| Rôle | Classes |
|---|---|
| Contrat (paquet `agent`) | `SurfaceComposer`, appelé par `ToolCallRecorder` juste après l'enregistrement d'un appel réussi ; l'événement `AgentEvent.Surface` part dans le flux SSE sous le nom `surface` |
| Composition | `A2uiSurfaceComposer` (bean conditionnel, pied de vue : heure du relevé et boutons), `A2uiProperties`, `A2ui` (version, catalogues, forme des messages) ; `SurfaceComposer.ToolOutcome` porte outil, arguments, résultat et espace de l'appel |
| État pour le chat | `SupervisionStateTool` (`supervision_state`, outil interne en lecture seule offert aux seuls `OPERATOR` / `ADMIN`) : alertes (avec leur responsable), alertes non confirmées et processus dégradés du dernier cycle |
| Présentateurs | `SurfacePresenter`, `ToolResultFields` (enveloppe d'Explorer), `ConsumerLagPresenter` (`kex_consumer_lag`), `TracePresenter` (`kex_trace_key`, `kex_resume_trace`), `DeadLetterPresenter` (`kex_dlq_diagnosis`), `DecisionPresenter` (`pending_decisions`, outil interne `PendingDecisionsTool` offert aux seuls `OPERATOR` / `ADMIN` ; l'appel exact vient de `PlannedCall`), `TopologyCrosscheckPresenter` (`kafka_topology_crosscheck`, outil interne `TopologyCrosscheckTool` sur `TopologyCrosscheckService`, croisement par service et groupe dans `FlowClusterCrosscheck`, qui rapproche chaque service de son `component_id` déclaré dans `catalog-info.yaml`) |
| Mesures d'Explorer et d'Argos RAG | `TopicActivityPresenter`, `MetricSeriesPresenter`, `ClusterHealthPresenter`, `ProcessHealthPresenter`, `ConsumerDiagnosisPresenter`, `ConsumerImpactPresenter`, `RecentChangesPresenter`, `DeploymentEventsPresenter`, `WindowsComparisonPresenter`, `PredictedBreachesPresenter`, `SqlResultPresenter`, `KnowledgePassagesPresenter` ; `ExplorerViews` (morceaux communs), `ExplorerLinks` et `ExplorerUiProperties` (lien « Ouvrir dans Explorer ») |
| Argos Architect | `AuditQualityPresenter` (`validate_audit_results`), `AuditComparisonPresenter` (`compare_audits`), `AuditReportPresenter` (`generate_audit_report`), `AuditBootstrapPresenter` (`bootstrap_audit`, `run_pre_audit`), `AuditSummaryPresenter` (`get_audit_summary`), `ReviewQueuePresenter` (`get_review_queue`), `DossierPresenter` (`generate_dex`, `generate_daa`, `generate_dat`, `build_project_dossier`), `LandscapePresenter` (`system_landscape`, `kafka_landscape`), `DossierConsistencyPresenter` (`validate_dossier_consistency`), `DependencyGraphPresenter` (`dependency_graph`), `DebtHotspotsPresenter` (`analyze_debt_hotspots`), `ArchitectureMapPresenter` (`architecture_map`), `KafkaFlowPresenter` (`kafka_flow_graph`, services → topics → services et accès base), `ReviewSheetPresenter` (`export_review_sheet`), `ArchDiffPresenter` (`diff_architecture_runs`), `OntologyPresenter` (`align_polyglot_concepts`, `record_ontology_arbitrations`) ; `AuditFields` (sévérités, points chauds, colonnes communes), `AuditReportLinks` et `AuditReportProperties` (chemin d'Argos Architect → lien relayé ou direct vers sa route `/reports/`), `AuditReportTickets` (ticket signé d'un lien relayé), `AuditReportRelay` et `AuditReportRelayController` (lecture chez Argos Architect avec son jeton) |
| A2A | `A2uiNegotiation` (capacités annoncées par le message), `A2aServerService` (artefacts `application/a2ui+json`, extension dans la carte), `A2ui.withoutActions` (vues sans boutons pour un pair) |
| Actions | `SurfaceAction` (liste blanche : `refresh`, `resume`), `A2uiActions` (registre en mémoire, borné, par espace ; lecture seule revérifiée au clic), `A2uiActionController` (`POST /api/agent/ui/actions`, message `action` A2UI 1.0, audité) |
| Console | `a2ui-model.js` (messages, liaisons, mesures, adresses externes, sans DOM), `a2ui-renderer.js` (rendu, vues repliées), `explorer-phrases.js` (phrases d'Explorer en français), `answer-figures.js` (chiffres reliés aux vues), `answer-actions.js` (joindre à une alerte, ouvrir une investigation), `tool-phrases.js` (outils en mots simples), `answer-export.js` (réponse et vues en Markdown), `answer-decisions.js` (décision en attente), `answer-feedback.js` (avis), branchés dans `chat.js` et l'espace utilisateur ; `user-audit.js` (encart d'audit et étapes, sans DOM) |

Le catalogue d'Argos Supervisor (composants Title, StatusBadge, MeasuredValue, CoverageBanner, DataTable,
HopTimeline, Freshness, TimeSeries, ExternalLink et MermaidDiagram) est
défini dans `src/main/resources/a2ui/catalogs/kex/v1/catalog.json`.

### 4.18 `manifest` — manifestes de supervision ARGOS

Domaine Manifest Management (action A2.1), éteint par défaut (`kex.agent.argos.manifests.enabled`).
`ManifestService` reçoit un manifeste exporté par Argos Architect, en recalcule l'empreinte
(`ManifestHash` : projection et JCS, RFC 8785, à l'octet près comme `manifest_hash.py`), refuse une
version majeure inconnue ou une empreinte fausse (`ManifestRejectedException`) et un second contrat
pour le même commit (`ManifestConflictException`). Un manifeste reçu (`ReceivedManifest`) est
`PENDING` ; le plus récemment publié de son composant est le seul `PENDING`, les autres
`SUPERSEDED` (`ManifestStatus`). Trois chemins (`ManifestOrigin`) : `ManifestController`
(`POST /api/agent/supervision/manifests`), `ManifestEventsHealthIndicator` (dit si cette lecture avance), `ManifestEventListener` (topic
`argos.manifests.published`, client Kafka seul, décalage avancé après traitement) et
`ManifestCatchUp` (relecture du dépôt par `ManifestRepositoryClient`, au démarrage et sur
`POST …/manifests/catch-up`, derrière un `JdbcCycleLock` à son nom). Magasin
`InMemoryManifestStore`, ou `JdbcManifestStore` sous `shared-memory`.

### 4.19 `architecture` — réconciliation d'architecture ARGOS

Domaine Architecture Reconciliation (action A2.2), sous la même propriété que la réception. À
chaque `ManifestReceivedEvent`, `ArchitectureReconciliation` réassemble le graphe attendu depuis les
manifestes en vigueur (`ArchitectureAssembler`, pur et ordonné) : chaque topic logique avec ses
producteurs et consommateurs déclarés, et les écarts entre déclarations (`Incompatibility` :
`CONSUMER_WITHOUT_PRODUCER`, `EVENT_TYPE_NOT_PRODUCED`, `SHARED_CONSUMER_GROUP`,
`FLOW_STEP_CONFLICT`, et `PRODUCER_WITHOUT_CONSUMER` en simple information). L'instantané
(`ArchitectureSnapshot`) est identifié par l'empreinte des versions de manifestes lues et gardé par
`InMemoryArchitectureSnapshotStore`, ou `JdbcArchitectureSnapshotStore` sous `shared-memory`. Il ne
lit pas le cluster et ne change rien à la supervision.

### 4.20 `proposal` — configuration de la supervision ARGOS

Domaine Supervision Configuration (action A2.3), sous la même propriété. À chaque
`ArchitectureSnapshotTaken`, `ProposalService` tire du manifeste en vigueur une `SupervisionProposal`
(contenu `ProposalContent` recopié par `ProposalContentBuilder` : processus des liens de flux, ENF
mesurables, ENF sans source, écarts de l'instantané qui touchent le composant), une par couple
(composant, commit). Les transitions suivent la seule table de `ProposalState` (`PROPOSED`,
`APPROVED`, `REJECTED`, `SUPERSEDED`, `APPLYING`, `APPLIED`, `VERIFIED`, `FAILED`) et sont inscrites
avec leur acteur. Valide un ADMIN ou un représentant déclaré du propriétaire
(`ProposalProperties`, décision D2) ; l'approbateur ne peut pas passer la proposition en
`APPLYING` (`ProposalForbiddenException`). Un manifeste plus récent remplace ce qui n'a rien
appliqué. Persistance à révision (`ProposalConflictException` sur une révision périmée) :
`FileProposalRepository`, ou `JdbcProposalRepository` sous `shared-memory`. Pas sur `TaskService` :
une tâche durable est un plan d'appels d'outils approuvé par un ADMIN, la proposition est un état de
configuration que le propriétaire du composant peut trancher. Chaque transition publie
`ProposalTransitioned`, que `ArgosMetrics` lit avec `ManifestReceivedEvent` pour les indicateurs
d'A2.9 (fraîcheur, délais, réussite des réconciliations ; voir `docs/OBSERVABILITE.md`).

### 4.21 `metricsync` — réconciliation ARGOS vers Explorer

Action A2.6, sous `kex.agent.argos.manifests.enabled` **et** `kex.agent.argos.sync.enabled`
(`MetricSyncProperties`), puisqu'elle écrit dans Argos Explorer. `MetricTranslation` traduit,
pour l'environnement que cet Explorer observe, les ENF `data_source: kafka_explorer` du manifeste
en commandes de `POST /api/mcp/metrics/reconcile` (`MetricReconciliationContract`), vers un modèle
seulement : `consumer_time_lag` → `CONSUMER_TIME_LAG`, `latest_record_age` → `KAFKA_CLUSTER_COUNT`.
Clé `component_id/nfr_id/environnement`, état `NOT_APPLICABLE` hors `applies_to`, topic physique
résolu par l'environnement. Ce qui ne se traduit pas sans choisir (plusieurs topics candidats,
unité, agrégation, métrique inconnue) est écarté avec sa raison, jamais approché.
`MetricSyncService` mène `APPROVED → APPLYING → APPLIED → VERIFIED` par `ProposalService.transition`,
sous un identifiant de commande propre à la proposition (`argos-<id>`) : une panne pendant
`APPLYING` donne `FAILED`, et la reprise renvoie le même identifiant, qu'Explorer reconnaît
(`UNCHANGED`) — rien n'est créé deux fois. Ce que le manifeste ne déclare plus est déprécié, jamais
supprimé. `ExplorerMetricsClient` sépare la panne (reprise seule) du refus (attend un humain).
`MetricSyncScheduler` lance le cycle derrière un `JdbcCycleLock` à son nom : appliquer, reprendre,
revérifier, puis comparer Explorer à la dernière proposition `VERIFIED` de chaque composant
(`DriftReport` : `CONFORM`, `DRIFTED`, ou `UNKNOWN` si Explorer n'a pas pu être lu). Une dérive est
signalée, pas corrigée en silence. `MetricSyncController` sert le plan, l'application manuelle
(refusée à l'approbateur) et la dérive.

### 4.22 `requirement` — exigences ARGOS mesurées dans Prometheus

Sous `kex.agent.argos.manifests.enabled` **et** `kex.agent.argos.prometheus.enabled`
(`PrometheusProperties`), en lecture seule. `RequirementService` prend le dernier contrat approuvé de
chaque composant, même s'il a depuis été remplacé par un manifeste encore à valider, et confronte ses
ENF `data_source: prometheus` à Prometheus (`PrometheusClient`). `RequirementQuery` les traduit par un
vocabulaire fermé : un manifeste nomme une métrique, jamais une requête. `RequirementReading` porte le
verdict : `CONFORM`, `BREACHED`, `INCONCLUSIVE` (pas de mesure, ou sous `min_coverage`), `UNKNOWN`
(Prometheus illisible) ou `UNSUPPORTED` (hors vocabulaire). Il est calculé en code, sans modèle, et
garde la requête pour être refait à la main. `RequirementScheduler` contrôle derrière un
`LocalCycleLock` : les verdicts restent en mémoire, chaque réplique tient donc les siens.
`RequirementController` les sert.

Sous `kex.agent.argos.prometheus.alert.enabled`, `RequirementAlerts` suit chaque verdict d'un contrôle à
l'autre et dépose l'alerte dans le moteur par `AlertIntake`, que partage `AlertWebhookController`. Le
moteur dédoublonne ; `WebhookNotifier` prévient.

### 4.23 `investigation` — mémoire épisodique, rappel hybride et consolidation gouvernée

Activé par `kex.agent.investigation.enabled` (`InvestigationConfiguration`, `InvestigationEngine`,
`InvestigationRunner`, `InvestigationRunbook`, `RunbookCatalog` (runbooks SRE Kafka configurables, `GET /api/agent/investigations/runbooks` et jauge `kex.investigation.runbooks.stale`), `InformationGainToolAdvisor`, `InvestigationMemoryTools`). La mémoire épisodique (`EpisodicMemory`) ne
retient que les investigations closes (`CLOSED`), masquées avant persistance. Lorsqu'un graphe
topologique (`TopologyGraph`, voisinage BFS à 1–2 sauts) ou un modèle d'embeddings optionnel est
disponible, le rappel bascule sur la fusion RRF pondérée 5 canaux (`HybridRecallFusion` : lexical,
vectoriel avec repli transparent, topologique, temporel et garde-fou runbook) pondérée par
`QueryIntentRouter` (`ProceduralMemory` exploite aussi les déclencheurs des runbooks validés).

`MemoryConsolidationService` et `MemoryConsolidationController` exposent une consolidation
déterministe réservée aux `ADMIN` (quasi-doublons entre faits actifs, ancres d'outils MCP obsolètes,
grappes d'incidents récurrents sans runbook et conflits actifs), avec matérialisation explicite
uniquement en brouillon `PENDING` soumis à validation humaine.

### 4.24 `amis` — supervision applicative multi-Prometheus, Alertmanager & DSL sûr

Spécifié dans [`ARGOS-SUPERVISION-AMIS.md`](ARGOS-SUPERVISION-AMIS.md) (v3.0), activé par
`kex.agent.amis.enabled` (`AmisConfig`, `AmisProperties`, `AmisModels`). Zéro cycle de paquets :
`amis` importe `investigation` (`AlertIntake`), `requirement` (`PrometheusClient`), `tools`
(`ToolOutputScrubber`), `supervision` (`CycleLock`) et `config` (`ActorIdentity`) de façon
unidirectionnelle.

| Groupe | Classes |
|---|---|
| Registre, sécurité & audit | `SourceRegistryService`, `AmisEndpointValidator` (SSRF + `Redirect.NEVER`), `AmisSecretStore` (verrou lecture/écriture, double-clé, HMAC-SHA256 anti-rejeu, AES-256-GCM), `AmisAuditService` (chaîne SHA-256), `AmisMetrics` (cardinalité bornée) |
| Ingestion Push & cycle de vie | `AmisWebhookController` (`202 Accepted`), `WebhookIngestionService`, `ParserRegistry`, `AlertPayloadParser`, `AlertmanagerV4Parser`, `GenericAlertParser`, `CanonicalNormalizer`, `AlertLifecycleService` (verrouillage à 256 bandes par `(tenantId, canonicalKey)`, anti-désordre, `Watchdog`, quarantaine) |
| Connecteurs Pull, PromQL & ENF | `PromqlGuard` (AST + `enforced_label_matchers`), `AmisPrometheusClient` (disjoncteur `amis-prom-<tenant>-<sourceKey>` + bulkhead `4`), `AlertmanagerApiClient`, `PushPullReconciler` (derrière `CycleLock`), `AmisRequirementFacade` (vocabulaire fermé, Virtual Threads bornés par sémaphore `4`), `AmisPrometheusClientAdapter` (sous-classe de `PrometheusClient`) |
| DSL sûr, Outbox & Replay | `DeclarativeParserDsl` (JSON Pointer RFC 6901, liste blanche, RE2/J linéaire), `DeclarativeParserService` (quatre yeux, `SHADOW`, cache compilé par `(id, updatedAt)`), `AmisOutboxService` (16 shards, baux, `ConsumerSequenceGuard`), `AlertEventPublisher`, `KafkaAlertEventPublisher`, `AmisReplayService` (`DRY_RUN` / `APPLY`, un seul `APPLY` actif par locataire) |
| Intégration & découverte | `AmisAlertIntakeBridge` (pont vers `AlertIntake`, filtre `SILENCED`/`INHIBITED`/`REPLAY`), `AmisUnknownFormatProposer` (échantillon `<tool_result trust="untrusted">` anonymisé + création stricte `DRAFT`), `AmisMonitoringController` |
| Stockage | `AmisStore`, `InMemoryAmisStore`, `JdbcAmisStore` (agrégats SQL `COUNT`/`GROUP BY`, lectures groupées `findDetections`, migrations `V23` et `V24`) |

### 4.25 `architect` — mission d'architecture

`ArchitectMissionService` déroule la mission qu'Argos Architect décrit étape par étape :
`start_mission`, `next_mission_step`, un appel au modèle sans outil
(`AgentService.askStructuredOnce`), `submit_mission_step`. `ArchitectMissionController`,
`ArchitectMission`, `ArchitectMissionConfig`, `ArchitectMissionProperties`. En fin de mission,
`ArchitectDiffAlertService` (`ArchitectDiffAlertProperties`) exécute `diff_architecture_runs` contre
le dossier précédent du composant et joint les alertes `ARCH-DIFF` (et la carte A2UI) au compte
rendu. `OntologyArbitrationService` et `OntologyArbitrationController` orchestrent l'arbitrage IA de
la bande grise d'ontologie (`AMB-NNN`, Lecteur + Challenger + croisement lecture seule Kafka
Explorer) sans jamais auto-valider (`status: "proposed"`). L'état de reprise vit chez Argos
Architect. Activé par `kex.agent.architect-mission.enabled`.

## 5. Surface HTTP

Surface exposée sous le préfixe commun `/api/agent` (et `/api/v1/monitoring`, `/api/v1/ingestion` pour AMIS) :

| Contrôleur | Base | Routes |
|---|---|---|
| `AgentController` | `/api/agent` | `POST /chat`, `/chat/structured`, `/chat/stream` (SSE) ; `DELETE /conversations/{conversationId}`, `POST /conversations/{conversationId}/branch` ; `/mcp/servers` (GET, POST, `test`), `/mcp/runtime-servers`, `/mcp/servers/{connection}` (PUT, DELETE, `enabled`, `secret`, `refresh`, `diagnostics`, `preview`, `resources`, `resource`), `POST /mcp/servers/{connection}/tools/{tool}`, `POST /mcp/servers/{connection}/prompts/{name}` (rend un prompt du serveur, n'exécute rien), `/mcp/configuration` (GET, POST), `/mcp/storage`, `/mcp/metrics` |
| `SupervisionController` | `/supervision` | `overview`, `status`, `processes` (+ `definitions`, POST), `alerts` (+ `history`, `episodes/{episode}` et ses POST `take`, `handover`, `notes`), `performance`, `cycles` (GET, POST, `current`), `decisions` (+ `{decision}`, `pending`, `approve`, `reject`), `processes/{process}/maintenance` (POST, DELETE), `processes/{process}/history`, `history` (tous les processus sur les mêmes cycles), `audit` (+ `integrity`), `policy` (GET, PUT), `pause`, `resume`, `notify/test` |
| `ManifestController` | `/supervision/manifests` | POST (manifeste exporté : `201` neuf, `200` déjà reçu, `400` refusé avec ses raisons, `409` autre contrat pour ce commit), GET (le `PENDING` de chaque composant), `{componentId}` (historique), `POST catch-up` (`503` sans dépôt) — si `kex.agent.argos.manifests.enabled` |
| `ArchitectureController` | `/supervision/architecture` | `snapshots` (GET, POST : réassemble ; `404` sans manifeste en vigueur), `snapshots/latest`, `snapshots/{id}` — si `kex.agent.argos.manifests.enabled` |
| `ProposalController` | `/supervision/proposals` | GET (`?state=`), `{id}`, `{id}/approve`, `{id}/reject` (motif obligatoire) : `403` hors ADMIN et représentants du propriétaire, `409` transition hors table — si `kex.agent.argos.manifests.enabled` |
| `MetricSyncController` | `/supervision` | `proposals/{id}/plan` (commandes et ENF écartées, rien n'est envoyé), `POST proposals/{id}/apply` (`403` pour l'approbateur, `409` hors `APPROVED`/`FAILED`/`APPLYING`/`APPLIED`), `sync/drift` — si `kex.agent.argos.sync.enabled` |
| `RequirementController` | `/supervision` | `requirements` : dernier verdict de chaque exigence mesurée dans Prometheus — si `kex.agent.argos.prometheus.enabled` |
| `AmisWebhookController` | `/api/v1/ingestion` | `POST /webhooks/{endpointId}` (endpoint opaque 128 bits, Bearer/Basic ou HMAC-SHA256 anti-rejeu, `202 Accepted`) — si `kex.agent.amis.enabled` |
| `AmisMonitoringController` | `/api/v1/monitoring` & `/api/v1/ingestion` | `sources` (CRUD, `rotate-secret`, `health`, `test`, `query`, `reconcile`), `requirements/evaluate`, `notifications` (+ `{id}/payload` réservé `RAW_PAYLOAD_READER`), `rejections`, `parsers` (CRUD, `test`, `transition`, `shadow-report`), `formats/unknown` (+ `{structureHash}/propose-mapping` réservé `PARSER_ADMIN`), `quarantine` (+ `dismiss`), `replay-jobs` (+ `cancel`), `alerts` (+ `history`), `events`, `health`, `audit` (+ `integrity`) — si `kex.agent.amis.enabled` |
| `SkillsController` | `/skills` | GET, POST, `available`, `review-queue`, `curation`, `{id}/retire`, `{id}/probe-suggestion`, `{id}/precedents`, `{id}/promotion-check`, `{id}/probe`, `probe-together`, `{id}/approve`, `{id}/reject` |
| `MemoryConsolidationController` | `/skills/consolidation` | `GET` (rapport déterministe de consolidation), `POST /draft-runbook` (brouillon `PENDING` audité) |
| `McpSkillImportController` | `/skills/import` | `POST /{connection}` (`?name=` répétable) : importe les compétences publiées par un serveur MCP, en revue `PENDING` |
| `CharterController` | `/charter` | GET, PUT, `versions` |
| `TaskController` | `/tasks` | GET, POST, `{id}`, `bindings`, `plan`, `{id}/approve`, `{id}/run`, `{id}/cancel` |
| `WorkspaceController`, `MissionController` | `/workspace/requests`, `/workspace/missions` | GET, `{id}`, `stream` (SSE), `{id}/recover/stream` (SSE), `{id}/plan`, missions guidées |
| `MemoryController`, `LongTermMemoryController` | `/memory`, `/memory/summaries` | lecture (avec `?asOf=` bi-temporel), suppression, `contradict` |
| `KnowledgeController` | `/knowledge` | GET (avec `?asOf=` et `?docType=`), POST, DELETE |
| `McpCatalogController` | `/mcp/catalog` | GET, `{id}/install`, `discover`, `discover/{sourceId}/{candidateId}/install` |
| `KexMcpServerController` | `/mcp-server` | GET (description), POST JSON-RPC |
| `ArchitectMissionController`, `OntologyArbitrationController` | `/architect/missions`, `/architect/ontology-arbitrations` | GET, POST, `{id}`, `{id}/stop` ; POST arbitrage IA bande grise, POST `/decisions` validation humaine gouvernée (OPERATOR, opt-in) |
| `KafkaViewController`, `KafkaSqlAssistController` | `/kafka` | `topics`, `topics/{topic}/lag`, `POST /sql/assist` (génération Flink SQL + validation MCP bornée) |
| `ForecastViewController`, `ForecastResourceController`, `ForecastAssociationController` | `/forecasts` | `metrics`, `breaches`, `series/{seriesId}` (+ `resources`), `readiness`, `processes/{id}` (+ `associations` GET/PUT) |
| `AutomationController` | `/automations` | GET, POST, `audit`, `{id}` (PUT, DELETE) |
| `LlmViewController` | `/llm` | GET, `models` |
| `ChannelStatusController`, `InboundApprovalController`, `SlackInteractivityController` | `/channels` | `status`, `callback`, `slack/interactivity` |
| `A2uiActionController` | `/ui` | `POST /actions` : le message `action` A2UI 1.0 d'un bouton de vue ; rend la vue neuve (si `kex.ui.a2ui.enabled`) |
| `BudgetController`, `WhoAmIController` | — | `GET /budgets`, `GET /whoami` (rôles, `features`) |

Hors `/api` : la console (`/`, `/app`, `/assets/**`), l'actuator (`/actuator/health`,
`/actuator/prometheus`, …) et la spécification (`/v3/api-docs`, `/swagger-ui`). Une route
conditionnée par une propriété rend `404` quand elle est éteinte ; `whoami.features` le dit à la
console avant tout appel.

## 6. Sécurité

### 6.1 Authentification

```mermaid
flowchart LR
    req[Requête] --> rl[RateLimitFilter]
    rl --> res{ApiKeyAwareBearerTokenResolver}
    res -->|clé API connue| ak[ApiKeyAuthFilter<br/>rôles api-key-roles<br/>locataire api-key-tenants]
    res -->|JWT| jwt[Resource server OIDC<br/>JwtActorConverter]
    ak --> authz[Règles SecurityConfig]
    jwt --> authz
    authz -->|refus| ep[ApiKeyAuthenticationEntryPoint<br/>401]
```

- Clés API : `kex.agent.api-key` (rôle `ADMIN`) et `kex.agent.api-keys` /
  `api-key-roles` / `api-key-tenants`. Un JWT OIDC (`kex.agent.oidc`) est accepté en parallèle.
- Le refus appartient à l'`AuthenticationEntryPoint` : dans le filtre, il bloquerait aussi les
  routes `permitAll`.
- CSRF est levé sur `/api/**` seulement.

### 6.2 Matrice d'autorisation (extrait de `SecurityConfig.securityFilterChain`)

| Ressource | `CHAT` | `OPERATOR` | `ADMIN` | `METRICS` | `ALERTS` | Anonyme |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| `GET` console, `/actuator/health`, OpenAPI | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `POST /channels/callback`, `/channels/slack/interactivity` (signature HMAC) | | | | | | ✓ |
| `POST /api/v1/ingestion/webhooks/{endpointId}` (endpoint opaque + Bearer/Basic ou HMAC-SHA256 vérifié par `WebhookIngestionService`) | | | | | | ✓ |
| `GET /ui/audit-reports/{ticket}/**` (relais des livrables Argos Architect, ticket HMAC à échéance) | | | | | | ✓ |
| `POST /chat*`, `POST /ui/actions` (boutons des vues A2UI), `DELETE /conversations/**`, `GET /whoami`, `/skills/available`, espace de travail (lecture, flux) | ✓ | ✓ | ✓ | | | |
| `POST /investigations/alerts` (webhook Alertmanager, lot 3a) | | ✓ | ✓ | | ✓ | |
| `POST /workspace/requests/*/plan`, `/tasks/**`, cycle, pause/reprise, maintenance, tout autre `/api/agent/**` | | ✓ | ✓ | | | |
| Appel direct d'outil MCP, inscription/édition/suppression de serveur, politique, charte, associations de prévision, file de revue, retrait de compétence, import de compétences d'un serveur MCP, contradiction de résumé, suppression de mémoire | | | ✓ | | | |
| `/actuator/prometheus` | | | ✓ | ✓ | | |
| Autres endpoints actuator | | | ✓ | | | |

Le module AMIS définit six rôles dédiés et cloisonnés (sans héritage implicite vers `RAW_PAYLOAD_READER` ni `PARSER_ADMIN`) : `MONITORING_VIEWER` (lecture seule), `MONITORING_OPERATOR` (`/query`, `/reconcile`, `/test`, quarantaine, `/replay-jobs`), `MONITORING_ADMIN` (CRUD sources et rotation de secrets), `PARSER_ADMIN` (parseurs déclaratifs, `/propose-mapping`, transitions 4 yeux), `RAW_PAYLOAD_READER` (seul habilité à lire `/notifications/{id}/payload`, audité) et `MONITORING_SERVICE` (`/requirements/evaluate`).

L'ordre des `requestMatchers` est significatif : la règle générique `/api/agent/**` vient après
toutes les exceptions.

### 6.3 Autres défenses

| Menace | Défense |
|---|---|
| Injection par résultat d'outil | `RecordingToolCallbackProvider` enveloppe chaque résultat en `<tool_result trust="untrusted">` ; `UntrustedText` |
| Rejeu / falsification d'un rappel | HMAC sur corps brut + horodatage, `MessageDigest.isEqual`, correspondance expéditeur → acteur, désactivé par défaut |
| Secrets de serveurs MCP | `EncryptedMcpServerStore`, rotation `McpSecretRotation`, `PATCH …/secret` réservé `ADMIN` |
| Abus de débit | `RateLimitFilter` (local ou JDBC), `McpServerRateLimiter` côté serveur MCP |
| Arguments écrits par le modèle | une décision qui en porte n'est jamais automatique (§8.2) |
| Outils d'écriture | `ToolInvocationPolicy` : `denied`, `governed-only` |
| Image | utilisateur non root `10001`, `pebble`, `curl`, `libcurl4t64` retirés |

## 7. Chaîne d'appel du modèle

`BudgetConfig` décore chaque bean `ChatModel` à sa création :

```mermaid
flowchart LR
    cc[ChatClient<br/>agentChatClient] --> cm{ContextManagingChatModel<br/>si harness.compaction.enabled}
    cm --> bm[BudgetedChatModel]
    bm --> rt{RoutingChatModel<br/>si kex.models.enabled}
    rt --> p1[AnthropicChatModel]
    rt --> p2[OpenAiChatModel<br/>OpenAI · Ollama · vLLM]
```

- Un seul fournisseur actif : `spring.ai.model.chat` (deux starters sur le classpath).
- Le disjoncteur `agent-model` couvre l'appel bloquant (`Supplier` décoré) **et** le flux
  (`CircuitBreakerOperator`, posé après le plafond de durée `takeUntilOther(Mono.delay(...))`).
- `kex.agent.request-timeout` plafonne la durée totale, pas seulement le silence entre jetons.
- Le prompt système part en deux blocs (installation, puis demande) pour le cache du fournisseur.
- Exceptions fournisseur (`AnthropicException`, `OpenAIException`) → `502 BAD_GATEWAY`, jamais `401`.

## 8. Flux d'exécution

### 8.1 Une question en flux

```mermaid
sequenceDiagram
    autonumber
    participant C as Console
    participant AC as AgentController
    participant AS as AgentService
    participant TB as TokenBudgetService
    participant CC as ChatClient
    participant M as Modèle
    participant T as Outils MCP
    C->>AC: POST /api/agent/chat/stream
    AC->>AS: stream(owner, conversationId, message)
    AS->>TB: réservation
    AS->>AS: outils (ToolSelectionService, ToolInvocationPolicy)<br/>contexte durable, compétences, connaissance<br/>2 blocs système
    AS->>CC: prompt + mémoire (MessageChatMemoryAdvisor)
    loop tours d'outils
        CC->>M: requête
        M-->>CC: appel d'outil
        CC->>T: RecordingToolCallbackProvider → McpSyncClient
        T-->>CC: <tool_result trust="untrusted">
    end
    M-->>CC: jetons
    CC-->>AC: Flux<AgentEvent>
    AC-->>C: SSE (data: …)
    AS->>AS: AnswerEvidence : les chiffres de la réponse<br/>sont-ils dans les résultats d'outils ?
    AS-->>C: SSE tool-progress (si le serveur MCP annonce son avancement)
    AS-->>C: SSE surface (après l'outil, si kex.ui.a2ui.enabled et qu'un présentateur le connaît)
    AS-->>C: SSE evidence (seulement s'il y a quelque chose à dire)
    AS->>AS: usage, résumé long-terme UNVERIFIED
```

Sur échec, l'entrée de mémoire d'une conversation à identifiant généré est purgée (à la fin de
la tâche orpheline pour un timeout).

### 8.2 Cycle de supervision

`SupervisionService.runCycle(actor)` :

1. refuse si l'agent est en pause (`AgentPausedException`) ou si `CycleLock.tryLock()` échoue
   (`CycleInProgressException`) ;
2. sans processus déclaré, termine sur un état vide honnête ;
3. vérifie le budget de jetons **avant** d'appeler le modèle ;
4. lance un échange structuré par processus (`askStructuredReadOnly` ou, si
   `kex.agent.supervision.two-phase-reasoning` vaut `true`, phase 1 de collecte MCP en
   `DIAGNOSTIC` suivie d'une phase 2 de synthèse JSON en `REASONING` sans outil) ; ne garde de
   chacun que les lignes de son propre processus ;
5. `CycleAnalysis.findings` écarte toute anomalie sans observation citant un appel d'outil
   abouti ; un processus dont l'analyse a échoué passe en `UNKNOWN` ;
6. une fenêtre de maintenance tait alertes et décisions, jamais l'observation ;
7. `decide(anomaly)` par anomalie retenue.

```mermaid
flowchart TB
    a[Anomalie sourcée] --> cap[Capacité recommandée<br/>défaut NOTIFY]
    cap --> aut[SupervisionPolicy.effectiveAutonomy]
    aut --> args{Arguments<br/>écrits par le modèle ?}
    args -->|oui et AUTOMATIC| sup[→ SUPERVISED]
    args -->|non| f{Autonomie}
    sup --> f
    f -->|FORBIDDEN| blk[BLOCKED<br/>recommandation seule]
    f -->|AUTOMATIC et confiance ≥ plancher| ex[execute]
    f -->|AUTOMATIC sous le plancher| pend[PENDING_APPROVAL]
    f -->|SUPERVISED| pend
    pend --> notif[ChannelNotifier.approval]
    pend -->|approve, verrou par décision| ex
    pend -->|reject| rej[REJECTED → RepeatedRefusals]
    pend -->|échéance| exp[EXPIRED]
    ex --> chk{Pause, maintenance,<br/>politique changée ?}
    chk -->|oui| blk
    chk -->|non| bind{ActionBinding}
    bind -->|NOTIFY sans outil| unv[EXECUTED_UNVERIFIED / FAILED]
    bind -->|aucun outil, simulation| sim[SIMULATED]
    bind -->|aucun outil| fail[FAILED]
    bind -->|outil lié| call[McpToolCatalog.callGoverned]
    call --> ver[ActionVerification.verify]
    ver --> v1[VERIFIED]
    ver --> v2[VERIFICATION_FAILED]
    ver --> v3[VERIFICATION_UNKNOWN]
    ver --> v4[EXECUTED]
```

Capacités : `NOTIFY`, `CREATE_INCIDENT`, `RESTART_CONSUMER`, `REPLAY_MESSAGES`,
`MODIFY_CONFIGURATION`, `DECLARE_ANOMALY`, `CLEAR_ANOMALY`. Autonomie par capacité :
`AUTOMATIC`, `SUPERVISED`, `FORBIDDEN` ; le mode d'exécution (`AUTOMATIC`, `SUPERVISED`,
`MANUAL`) ne peut que la restreindre. Un plancher de confiance par capacité ne peut que relever
le plancher global.

État agrégé de l'agent (`AgentState`) : `OPERATIONAL`, `UNKNOWN`, `DEGRADED`, `ERROR`, `PAUSED`,
`ANALYSING`. État d'un processus (`ProcessState`) : `OK`, `WARNING`, `ERROR`, `UNKNOWN`.

Planification : `SupervisionScheduler` bat à intervalle fixe, décide s'il est dû, puis prend un
`CycleLock` — `JdbcCycleLock` (ligne à expiration `kex_supervision_lock`) sous `shared-memory`,
`LocalCycleLock` seulement si `schedule.single-instance` est déclaré.

### 8.3 Tâche durable

```mermaid
stateDiagram-v2
    [*] --> DRAFT: POST /tasks · /tasks/plan (TaskPlanner)
    DRAFT --> APPROVED: approve (politique en vigueur)
    APPROVED --> RUNNING: run · start (bail lease)
    RUNNING --> VERIFIED: toutes les postconditions vérifiées
    RUNNING --> COMPLETED: étapes abouties, sans preuve complète
    RUNNING --> FAILED
    RUNNING --> PAUSED
    PAUSED --> RUNNING: reprise
    RUNNING --> NEEDS_RECONCILIATION: étape d'écriture interrompue
    NEEDS_RECONCILIATION --> RUNNING
    DRAFT --> CANCELLED
    APPROVED --> CANCELLED
    RUNNING --> CANCELLED
```

À la reprise (`claim`), une étape restée `RUNNING` redevient `PENDING` si elle était en lecture,
`UNKNOWN` (réconciliation requise) si elle pouvait écrire. Un bail (`leaseUntil`) empêche deux
instances d'exécuter la même tâche ; un sémaphore borne les tâches actives ; l'exécution part
sur un thread virtuel.

### 8.4 Compétence apprise

```mermaid
stateDiagram-v2
    [*] --> PENDING: propose (conversation, RefusalSkillProposer, McpSkillImporter)
    PENDING --> APPROVED: approve (ADMIN, après rejeu facultatif)
    PENDING --> REJECTED: reject (ADMIN)
    APPROVED --> RETIRED: retire (ADMIN)
```

Un texte identique à une compétence `REJECTED` ou `RETIRED` est refusé (`409`). `McpSkillImporter` ne
court-circuite pas la revue : il lit `kex://skills` puis chaque `skill://{name}/SKILL.md`, recalcule
SHA-256 et taille sur les octets reçus, refuse tout écart avec le manifeste, écarte les compétences
d'ingénierie `kafkaexplorer-*` et entre en `PENDING` avec des déclencheurs tirés du nom. Les
prompts du serveur (`prompts/list`, `prompts/get`) se rendent sans rien exécuter. Les compétences
`INVARIANT` sont toujours recopiées ; les `DOMAIN` sont indexées et lues par `read_skill` quand un
outil est permis.

## 9. Persistance et données

### 9.1 Variantes de dépôt par profil

| Donnée | Hors `shared-memory` | Sous `shared-memory` (table) |
|---|---|---|
| Mémoire de conversation | `InMemoryMemoryRepository` / `FileMemoryRepository` | `JdbcMemoryRepository` (`kex_agent_memory`) |
| Apprentissage (compétences, résumés) | `FileLearningRepository` | `JdbcLearningRepository` (`kex_agent_learning`) |
| État de supervision | `InMemorySupervisionStateRepository` | `JdbcSupervisionStateRepository` (`kex_supervision_decision`, `kex_supervision_maintenance`, `kex_supervision_flag`, `kex_supervision_alert_episode`, `kex_supervision_alert_note`) |
| Audit | `InMemoryAuditRepository` | `JdbcAuditRepository` (`kex_supervision_audit`) |
| Définitions de processus | `FileProcessDefinitionRepository` | `JdbcProcessDefinitionRepository` (`kex_supervision_process`) |
| Manifestes ARGOS | `InMemoryManifestStore` (rempli par le rattrapage) | `JdbcManifestStore` (`kex_argos_manifest`) |
| Instantanés d'architecture ARGOS | `InMemoryArchitectureSnapshotStore` (100 derniers) | `JdbcArchitectureSnapshotStore` (`kex_argos_architecture_snapshot`) |
| Propositions ARGOS | `FileProposalRepository` | `JdbcProposalRepository` (`kex_argos_proposal`) |
| Supervision applicative AMIS | `InMemoryAmisStore` | `JdbcAmisStore` (`amis_monitoring_source`, `amis_source_health`, `amis_raw_notification`, `amis_alert_instance`, `amis_quarantine_item`, `amis_audit_entry`, `amis_declarative_parser`, `amis_outbox_record`, `amis_replay_job`) |
| Verrou de cycle | `LocalCycleLock` | `JdbcCycleLock` (`kex_supervision_lock`) |
| Limite de débit | `InMemoryRateLimiter` | `JdbcRateLimiter` (`kex_rate_limit`) |
| Budget de jetons | `FileBudgetRepository` | `JdbcBudgetRepository` (`kex_budget_counter`, `kex_budget_reservation`) |
| Tâches durables | `FileTaskRepository` | `JdbcTaskRepository` (`kex_task`) |
| Résultats d'outils (harness) | `FileToolResultRepository` | `JdbcToolResultRepository` (`kex_tool_result`, `kex_harness_lock`) |
| Associations de prévision | `FileForecastAssociationRepository` | `JdbcForecastAssociationRepository` (`kex_forecast_association`) |
| Espace de travail | fichier | JDBC (`kex_workspace_request`) |
| Automatisations | — | `JdbcAutomationRepository` (`kex_automation`, `kex_automation_audit`) |
| Serveurs MCP dynamiques | `EncryptedMcpServerStore` (fichier chiffré) | idem |
| Historique de chat Spring AI | `BoundedChatMemory` | dépôt JDBC Spring AI |

### 9.2 Migrations Flyway

| Version | Objet |
|---|---|
| `V1__baseline` | Tables historiques, en `IF NOT EXISTS` (rétro-installation sur base existante, `baseline-version: "0"`) |
| `V2__supervision_process` | Définitions de processus |
| `V3__forecast_association` | Associations processus ↔ séries |
| `V4__durable_tasks` | Tâches durables |
| `V5__verified_learning` | Statut et preuves de l'apprentissage |
| `V6__shared_budgets` | Compteurs et réservations de budget |
| `V7__workspace_requests` | Espace de travail |
| `V8__skill_scope_and_probes` | Portée des compétences, rejeux |
| `V9__skill_reads` | Lectures de compétences |
| `V10__harness_context` | Résultats d'outils, verrou de conversation |
| `V11__audit_chain` | Chaîne de l'audit : rang, empreinte précédente, empreinte de l'entrée |
| `V19__argos_manifests` | Manifestes de supervision ARGOS reçus, un par couple (composant, commit) |
| `V20__argos_architecture_snapshots` | Instantanés du graphe d'architecture attendu |
| `V21__argos_proposals` | Propositions de configuration ARGOS et leur machine à états |
| `V22__memory_bitemporal` | Horodatage `superseded_at` sur les faits mémoire pour les lectures historiques `asOf` |
| `V23__amis_core` | Tables cœur AMIS : sources, santé, notifications, rejets, détections, alertes, transitions, événements, quarantaine et audit chaîné |
| `V24__amis_lot4_dsl_outbox_replay` | Parseurs déclaratifs DSL, résultats `SHADOW`, outbox shardée à baux et jobs de replay bornés |
| `V25__supervision_alert_follow_up` | Épisodes d'alerte, responsable et journal de suivi |
| `V26__supervision_autonomy_qualification` | Qualification d'autonomie par couple `(process_id, capability)` et état de rétrogradation |

Flyway n'est actif que sous `shared-memory` ; hors de ce profil, `DataSourceAutoConfiguration`
et `FlywayAutoConfiguration` sont exclus. Les tests de dépôt JDBC rejouent la vraie migration
(`FlywayTestSchema.migrate`).

## 10. Configuration, profils et fonctions optionnelles

### 10.1 Profils

| Profil | Effet |
|---|---|
| (aucun) | État en fichiers sous `/var/lib/kex` ou en mémoire ; mono-instance |
| `shared-memory` | PostgreSQL + Flyway pour tout l'état ; prérequis du multi-instance, de la planification partagée et des automatisations |
| `ollama`, `vllm` | Fournisseur local via l'API compatible OpenAI |

### 10.2 Fonctions activables

| Propriété | Défaut | Active |
|---|---|---|
| `kex.agent.supervision.enabled` | `true` | Superviseur et ses routes |
| `kex.agent.supervision.schedule.enabled` | `false` | Cycle planifié (avec `shared-memory` ou `single-instance`) |
| `kex.agent.tasks.enabled` | `false` | Tâches durables |
| `kex.agent.knowledge.enabled` | `false` | Base vectorielle et `QuestionAnswerAdvisor` |
| `kex.agent.memory.enabled` | `true` | Mémoire de faits |
| `kex.agent.automation.enabled` | `false` | Prompts planifiés (`shared-memory` requis) |
| `kex.agent.channels.enabled` / `.inbound.enabled` | `false` | Notifications ; rappels entrants signés |
| `kex.agent.gmail.enabled` | `false` | Commandes par e-mail |
| `kex.agent.rate-limit.enabled` | `true` | Limite de débit |
| `kex.agent.harness.compaction.enabled` | `false` | Compaction du contexte |
| `kex.agent.harness.delta.enabled` | `false` | Déduplication de session (`SessionDeltaTracker` et `ContextDeltaReaderTool`) |
| `kex.mcp.server.enabled` | `false` | Argos Supervisor exposé comme serveur MCP |
| `kex.mcp.health-check.enabled` | `true` | Sondes périodiques des serveurs MCP |
| `kex.models.enabled` | `false` | Routage multi-modèle |
| `kex.ui.a2ui.enabled` | `false` | Vues A2UI des résultats d'outils sous une réponse du chat |
| `kex.agent.argos.manifests.enabled` | `false` | Réception des manifestes ARGOS, rattrapage depuis le dépôt, instantanés d'architecture ; `.events.enabled` ajoute le consommateur Kafka |
| `kex.agent.amis.enabled` | `false` | Supervision applicative AMIS v3.0 (`/api/v1/monitoring/**`, `/api/v1/ingestion/**`, console *Supervision AMIS*) ; `.kafka.enabled` active le relais Kafka de l'outbox ; `.intake.auto-run` autorise le lancement automatique des investigations |

Contrôles de cohérence au démarrage (avertissements, pas échecs) : `LlmProviderCheck`,
`SupervisionScheduleConsistencyCheck`, `AutomationTimeoutConsistencyCheck`,
`McpBearerTokenCustomizer` (jeton sans préfixe).

Le client MCP reste en initialisation paresseuse (`spring.ai.mcp.client.initialized: false`) :
un serveur injoignable ne doit pas empêcher le démarrage. Les serveurs s'adressent par **clé de
connexion**.

## 11. Console d'exploitation

Servie depuis `src/main/resources/static/` (`index.html`, `app/index.html`, `assets/`), sans
build. Modules ES natifs :

| Module | Rôle |
|---|---|
| `core.js` | Registre des panneaux (clé d'URL), routage par `hash`, `busy(...)`, `featureApi`, `confirmAction`, identifiants (`sessionStorage`) |
| `console.js`, `console.css` | Coquille (`.shell` en `height: 100dvh`), navigation |
| `supervision.js`, `overview-summary.js`, `process-creation.js`, `process-forecasts.js` | Supervision, vue d'ensemble, processus |
| `amis.js`, `amis-model.js` | Vue *Supervision AMIS* chargée à la demande (`import('./amis.js')`, 5 onglets : Sources, Alertes & réconciliation, Quarantaine & replay + proposition `DRAFT`, Atelier parseurs DSL 4 yeux & Shadow, Console PromQL guidée) ; annulation des requêtes en vol au changement d'onglet et fonctions pures testées sous Node |
| `chat.js`, `user-stream.js` | Conversation ; découpeur SSE unique `events()` |
| `markdown.js`, `markdown-table.js`, `markdown-view.js` | Le Markdown des réponses : l'arbre (sans DOM, testé sous Node), les tableaux, puis le rendu partagé par le chat et l'espace utilisateur |
| `tools.js`, `mcp-services.js`, `mcp-ux.js`, `mcp-ux-guard.js`, `mcp-server.js` | Serveurs MCP, invocation, Argos Supervisor serveur |
| `skills.js`, `blind-review.js`, `memory.js`, `summaries.js`, `knowledge.js` | Gouvernance de l'apprentissage |
| `kafka-names.js`, `kafka-links.js` | Noms de topics et de groupes relevés sur le broker, pour la recherche globale (Ctrl+K) et les liens des preuves : un nom entier seulement, jamais un nom approchant |
| `tasks.js`, `automations.js`, `channels.js`, `kafka.js`, `kafka-sql-assist.js`, `kafka-sql-assist-view.js`, `forecasts.js`, `llm.js` | Fonctions dédiées |
| `proposals.js`, `proposal-model.js` | Propositions ARGOS dans Décisions & approbations : trancher, appliquer à Explorer, plan, dérive (A2.8) ; panneau caché quand `whoami.features.proposals` vaut false, application et dérive absentes sans `metricSync` |
| `user-*.js`, `user-workspace.css` | Espace de travail utilisateur (`CHAT`) |

`mcp-services.js`, `amis-model.js` et les autres modules de fonctions pures n'importent aucun module d'interface :
ils sont testés sous Node (`src/test/frontend`).

Le rendu repose sur un système de surfaces défini par des jetons en tête de `console.css`. Il
compte quatre matériaux : la base, presque opaque et réservée à la lecture, puis trois verres
(fin, moyen, épais). S'y ajoutent quatre niveaux de profondeur, des rayons, des courbes de
mouvement et six rôles typographiques. Le flou est réservé aux plans parents : rail, barre du
haut, menus, dialogues et tiroirs. Les matériaux redeviennent opaques sans `backdrop-filter` ou en
contraste renforcé. `user-workspace.css` recopie les mêmes valeurs pour l'espace utilisateur.
Sur grand écran (1360 px et plus), la vue d'ensemble devient une grille de douze colonnes dont
chaque bloc occupe une largeur selon son poids, sans changer l'ordre choisi dans
« Personnaliser », où chaque bloc qui partage une rangée peut aussi passer en pleine largeur.

## 12. Déploiement

Image en deux étapes (`Dockerfile`) : construction `eclipse-temurin:21-jdk` avec cache Maven,
exécution `eclipse-temurin:21-jre`, `-XX:MaxRAMPercentage=75.0`, port `8081`, volume
`/var/lib/kex`, utilisateur `10001`. Les chemins de stockage sont fixés par variables
d'environnement (`KEX_AGENT_MEMORY_STORAGE_DIRECTORY`, `KEX_MCP_RUNTIME_STORAGE_PATH`,
`KEX_AGENT_TASKS_STORE_PATH`, …).

```mermaid
flowchart LR
    lb[Répartiteur] --> a1[Agent 1]
    lb --> a2[Agent 2]
    a1 --> pg[(PostgreSQL<br/>shared-memory)]
    a2 --> pg
    a1 --> mcp[Serveurs MCP]
    a2 --> mcp
```

Multi-instance : exige `shared-memory` (verrous de cycle, budget, débit, tâches, conversation en
base). Hors de ce profil, une seule réplique.

Publication (`publish.yml`) : sur tag, version du pom réalignée sur le tag, image construite une
première fois en local pour le scan Trivy, puis poussée depuis le même cache.

## 13. Observabilité

| Signal | Source |
|---|---|
| Santé | `/actuator/health` (public), `KexMcpServerHealthIndicator`, `/api/v1/monitoring/health` (AMIS) |
| Métriques | `/actuator/prometheus` (`METRICS` ou `ADMIN`) ; `kex.mcp.tool.call`, `kex.mcp.server.request`, `kex.mcp.server.up`, `argos.amis.*` ; `gen_ai.client.token.usage` (filtrer `gen_ai.token.type`) ; disjoncteurs Resilience4j (`mcp-tool-*`, `agent-model-*`, `a2a-agent-*`, `amis-prom-*`) |
| Traces | Micrometer Tracing → OpenTelemetry OTLP ; contexte propagé aux serveurs MCP (`McpTraceContextCustomizer`) |
| Audit métier | `AuditRepository` (`/supervision/audit`) et `AmisAuditService` (`/api/v1/monitoring/audit`), chaînés en SHA-256 sous `shared-memory` (`AuditChain`, vérifiés par `/audit/integrity`) ; `McpServerAuditPublisher`, `AutomationAudit` |
| Journal des prompts | `kex.agent.log-interactions` (`SimpleLoggerAdvisor` en `DEBUG`) |

Détail : [`OBSERVABILITE.md`](OBSERVABILITE.md).

## 14. Tests et chaîne de qualité

| Niveau | Contenu |
|---|---|
| Unitaires et intégration Java | 329 classes `*Test` (JUnit, Mockito, MockMvc, H2 + vraie migration Flyway `V1`–`V25`, `reactor-test`, contrôle d'acyclicité des paquets) |
| Fonctions pures de la console | `src/test/frontend/*.mjs` sous Node (dont `amis-model.mjs`, `markdown.mjs`, `contrast.mjs`) |
| Navigateur | `src/test/browser/*.mjs` sous Playwright, contre un agent réel ; `KEX_CPU_THROTTLE` ralentit le processeur |
| Surfaces | `src/test/frontend/contrast.mjs` (contraste AA des jetons, clair et sombre) ; `src/test/frontend/user-workspace-tokens.mjs` (les valeurs recopiées par l'espace utilisateur restent celles de la console, et ses textes passent AA) ; `src/test/browser/surfaces.mjs` (verre, opacité des menus, téléphone, mouvement réduit, contraste renforcé, grille), captures en artefact CI `console-surfaces` (Chromium) et `console-surfaces-webkit` (job `browser-webkit`) |
| Documentation | `scripts/check-architecture-doc.py` (chaque nom cité ici existe dans le code) ; `scripts/check-guide-values.py` (les valeurs du guide pédagogique sont celles de `application.yml`) |
| Contrat de l'Explorer | Le test de contrat live (job CI `explorer-contract`, image épinglée) : les outils de supervision, l'import des compétences publiées (empreintes vérifiées) et le rendu d'un prompt, contre le vrai serveur |
| Évaluations d'agent | `agent-evals.yml`, corpus avec garde anti-fuite ; `KEX_EVAL_OPTIONS` (`compaction`, `results`, `discovery`, `selection`) mesure une option du harnais avant d'en changer le défaut ([`AGENT-EVALUATIONS.md`](AGENT-EVALUATIONS.md)) |

Workflows CI : `ci.yml` (jobs `build`, `mcp-interop`, `browser`, `docker`, `explorer-contract`,
`refresh-screenshots`), `browser-throttled.yml` (hebdomadaire), `mcp-browser.yml`,
`forecast-stack.yml`, `codeql.yml`, `scorecard.yml`, `ecosystem.yml`, `repository-links.yml`,
`publish.yml`, `pages.yml`, `dockerhub-description.yml`.

`./mvnw verify` enchaîne format et en-têtes SPDX (Spotless), tests, couverture (JaCoCo, échec
sous 85 % / 70 %) et SBOM (CycloneDX).

## 15. Invariants transverses

Les règles que tout composant respecte ; leur justification est dans
[`ARCHITECTURE.md`](ARCHITECTURE.md) et [`PIEGES.md`](PIEGES.md).

1. **Absence ≠ zéro ≠ OK.** Une mesure absente reste absente, un état illisible vaut `UNKNOWN`,
   un taux sur zéro verdict vaut `null`.
2. **Une affirmation cite sa source.** Une anomalie sans appel d'outil abouti est écartée.
3. **Le modèle ne déclenche jamais seul ce qu'il a écrit.** Arguments proposés → validation
   humaine ; les outils `governed-only` ne sont atteints que par une décision approuvée.
4. **La politique ne peut que restreindre.** Mode d'exécution et planchers par capacité ne
   relâchent jamais la politique globale.
5. **Tout ce qui part seul passe par un verrou.** Cycle (`CycleLock`), décision (verrou par
   identifiant), tâche (bail), conversation (`ConversationLock`).
6. **Le budget se vérifie avant la dépense.** Cycle et conversation réservent des jetons avant
   l'appel au modèle.
7. **Une fonction éteinte n'est pas une panne.** `404` attendu, annoncé par `whoami.features`.
8. **Le résultat d'un outil est une donnée non fiable**, jamais une instruction.
9. **Ce qui entre dans le prompt a été relu par un humain.** Une compétence importée d'un serveur
   MCP, apprise d'une tâche ou tirée de refus entre en `PENDING` ; une empreinte se recalcule côté
   serveur, jamais sur la foi du navigateur.
10. **Un chiffre cité se retrouve dans un résultat d'outil, ou la réponse le signale** — alerte
    (`AnswerEvidence`), jamais refus.
