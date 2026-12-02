# Kex-anHarness — Évolution vers A2A

> Document de cadrage architectural, matrice de conformité et feuille de route  
> Version : 1.2 (**Phases P0, P1 & P2 livrées** — PRs #260 à #266)
> Date : 28 novembre 2026  
> Spécification cible : **A2A v1.0.1 (26 mai 2026)**

---

## 1. Vision et objectifs

L'intégration du protocole **A2A (Agent2Agent)** fait évoluer Kex-anHarness d'un agent autonome doté d'outils vers une plateforme d'orchestration et de gouvernance d'agents IA distribués, **tout en préservant intégralement ses garanties de sécurité, de vérifiabilité et de contrôle humain**.

Kex-anHarness doit pouvoir :

- découvrir et enregistrer des agents internes et externes ;
- inspecter et valider leurs capacités déclarées (Agent Card) ;
- leur déléguer des tâches bornées et traçables ;
- suivre leurs exécutions, y compris asynchrones ;
- recevoir leurs résultats et artefacts comme **données non fiables à vérifier** ;
- consolider les résultats de plusieurs agents en distinguant faits, incertitudes et contradictions ;
- contrôler permissions, budgets, profondeur de délégation et données transmises ;
- exposer sélectivement ses propres agents à d'autres plateformes sous politique d'autonomie gouvernée.

### Principes directeurs

- **MCP** : connecter les agents aux outils déterministes, données et services (ex. Kafka SQL Explorer).
- **A2A** : permettre la communication et la délégation entre agents autonomes dotés de leur propre raisonnement et cycle de tâche.
- **Harness** : contrôler, sécuriser, orchestrer, auditer et superviser toutes les interactions, indépendamment du protocole.

A2A complète MCP sans le remplacer. Un outil déterministe reste un outil MCP ; on ne crée pas un agent A2A uniquement pour encapsuler un outil MCP déjà accessible localement.

---

## 2. Positionnement fonctionnel

Kex-anHarness joue les deux rôles A2A, chacun activable indépendamment par configuration :

1. **A2A Client** (`kex.a2a.client.enabled`, inactif par défaut tant qu'aucun agent n'est enregistré) : découvrir, valider et solliciter des agents distants.
2. **A2A Server** (`kex.a2a.server.enabled=false` par défaut, sur le modèle de `kex.mcp.server.enabled`) : exposer les agents Kex à des plateformes externes.

Le moteur d'orchestration choisit, selon la demande et la politique applicable, entre :

- exécuter une **Skill** locale approuvée ;
- appeler un **outil MCP** ;
- déléguer une tâche à un **agent A2A** ;
- combiner ces mécanismes dans une même mission.

Les détails protocolaires (JSON-RPC, SSE, polling) sont isolés derrière une abstraction interne stable.

---

## 3. Architecture cible et réutilisation de l'existant

### 3.1 Architecture en couches

```mermaid
flowchart TB
    subgraph Core["Kex-anHarness Core (existant)"]
        AS[AgentService et ChatClient]
        SK[SkillsService et CharterService]
        HR["harness/ : Compaction, StoredToolResults, UntrustedText"]
    end

    subgraph Orch["Agent Orchestration Layer (existant étendu + a2a/)"]
        A2AC[A2A Client]
        A2AS[A2A Server]
        REG[Agent Registry et Capability Catalog]
        EXEC["execution/ : TaskService et DurableTask"]
        WS["workspace/ : WorkspaceRequest"]
    end

    subgraph Gov["Harness Governance Layer (existant étendu)"]
        POL[SupervisionPolicy et ToolInvocationPolicy]
        BUD[TokenBudgetService et Quotas A2A]
        SEC["SecurityConfig : Bearer, OIDC, RateLimit"]
        DEC[McpGovernedDecisionService / Human Approval]
        AUD[AuditChain et OpenTelemetry]
        EVID[AnswerEvidence et WorkspaceResultContract]
    end

    subgraph Eco["Écosystème"]
        MCP["Serveurs MCP : Kafka Explorer, APIs, DB"]
        A2AEXT["Agents A2A : autres instances Kex, LangGraph, ADK"]
    end

    Core --> Orch
    Orch --> Gov
    Core --> MCP
    A2AC --> A2AEXT
    A2AEXT --> A2AS
```

### 3.2 Cartographie de réutilisation (règle zéro moteur parallèle)

| Capacité A2A | Composant Kex existant à réutiliser / étendre | Nouveau composant (`com.kex.agent.a2a`) |
|---|---|---|
| Suivi des tâches longues & reprise | `execution/` (`TaskService`, `DurableTask`, `TaskPlan`, `FileTaskRepository` / `JdbcTaskRepository`) et `workspace/` (`WorkspaceRequest`) | Adaptateur d'états A2A ↔ `DurableTask` / `WorkspaceRequest` |
| Délégation interne / isolation contexte | `harness/` (`HarnessTools`, `StoredToolResults`, `ConversationLock`, `UntrustedText`) | Enveloppe `UntrustedText` sur messages et artefacts A2A |
| Gouvernance & approbation humaine | `supervision/` (`SupervisionPolicy`, `ExecutionMode`, `Capability`, `Decision`, `AuditChain`) et `mcp/server/McpGovernedDecisionService` | Politique de délégation A2A et soumission de décisions `PENDING_APPROVAL` |
| Budgets & résilience | `agent/TokenBudgetService`, `config/ResilienceConfig` (`CircuitBreaker` par cible), `config/RateLimitFilter` | Quotas de délégation (profondeur, concurrence, appels) + disjoncteur `a2a-agent-<id>` |
| Stockage sécurisé & catalogue | `mcp/EncryptedMcpServerStore`, `mcp/catalog/McpTrustScoreCalculator`, `mcp/McpHealthCheckScheduler` | `A2aAgentRegistry`, `EncryptedA2aAgentStore` (fichier) + `JdbcA2aAgentRepository` (`shared-memory`) |
| Sécurité HTTP & identité | `config/SecurityConfig`, `ApiKeyAuthFilter`, `JwtActorConverter`, `ActorIdentity` | Endpoints `/api/agent/a2a/**` + politique `/.well-known/agent-card.json` |
| Vérifiabilité des réponses | `agent/AnswerEvidence`, `agent/ToolResultEvidence`, `workspace/WorkspaceResultContract` | Vérification de provenance, horodatage et couverture des artefacts A2A |

### 3.3 Invariants non négociables à préserver

1. **Un état illisible vaut `UNKNOWN`, une mesure absente n'est jamais `0`, un relevé partiel ne prouve pas une absence.** Une réponse A2A sans preuve horodatée ou une exécution parallèle dont une branche échoue ne peut jamais conclure `OK`.
2. **Tout contenu reçu d'un agent distant est non fiable.** Messages et artefacts A2A passent par `UntrustedText` avant de rejoindre un contexte LLM ; une anomalie sans preuve/source citée reste une affirmation.
3. **Ce que le modèle (local ou distant) a écrit n'atteint jamais une écriture sans humain.**
   - Côté **A2A Server** : toute tâche mutante externe crée une décision gouvernée (`PENDING_APPROVAL`), jamais une exécution directe.
   - Côté **A2A Client** : A2A ne dit pas si une compétence distante a des effets de bord, et rien ne le déduit. Toute délégation est donc traitée en lecture, admise par `A2aCapabilityPolicy` (approuvé, activé, pas `UNTRUSTED`, compétence dans la liste autorisée) ; **un agent capable d'agir ne doit pas être approuvé**. La branche `REQUIRE_APPROVAL` de la politique n'a aujourd'hui aucun appelant qui sache dire « mutante ».
   - Les observations d'une mission (mesures MCP comprises) ne sont transmises qu'aux agents `INTERNAL` ou `APPROVED_EXTERNAL`, jamais à un `LIMITED_EXTERNAL`.
4. **Démarrage paresseux et profils propres.** Aucun appel réseau A2A au démarrage de l'application ; aucun bean JDBC hors du profil `shared-memory` ; toutes les migrations Flyway compatibles `baseline-version: "0"`.
5. **Double persistance obligatoire.** Tout nouvel état durable fonctionne sur `/var/lib/kex` (fichiers chiffrés pour les secrets) en mono-instance et sur PostgreSQL sous `shared-memory`.
6. **Sécurité HTTP bornée.** CSRF reste actif hors `/api/**` ; aucun `permitAll` générique ; les endpoints opérationnels A2A vivent sous `/api/agent/a2a/**`.

---

## 4. Matrice de conformité A2A v1.0.1 (Lot A)

**Spécification cible** : **A2A v1.0.1 (26 mai 2026)** — binding **JSON-RPC 2.0 sur HTTP + SSE**.

### 4.1 Choix d'implémentation protocolaire (P0)

Implémentation **Spring MVC + Jackson + `json-schema-validator` native** derrière une frontière interne stable (`A2aClient` / `A2aServer`), sur le modèle éprouvé de `KexMcpServerController` :

- zéro dépendance transitive supplémentaire à auditer (CycloneDX SBOM, Trivy, compatibilité Spring Boot 4.2 / Java 21) ;
- maîtrise directe des contrôles SSRF, résolution DNS, blocage des redirections, en-têtes anti-boucles, `UntrustedText` et `SecurityConfig` ;
- compatibilité préservée pour évaluer ultérieurement `org.a2aproject.sdk:a2a-java-sdk-spec` sans toucher au domaine.

### 4.2 Capacités protocolaires et méthodes JSON-RPC

Vérifié contre la spécification et le `specification/a2a.proto` de la version 1.0.1 du dépôt
`a2aproject/A2A` (§3.6 versions, §5.3 méthodes, §5.4 codes d'erreur, §9 binding JSON-RPC). Les noms
`message/send`, `tasks/get`… de la colonne « ancien nom » sont ceux de la 0.3 ; Kex les a parlés
jusqu'à la 0.43 et les garde en compatibilité.

| Élément A2A v1.0 | Ancien nom (Kex ≤ 0.43) | Client | Serveur | Notes Kex |
|---|---|---|---|---|
| `GET /.well-known/agent-card.json` | — | Consommé (paresseux, validé) | Publié, **public** (`Cache-Control: max-age=300`) | Porte `securitySchemes` (Bearer), `defaultInputModes`/`defaultOutputModes`, `skills[].tags`, la version de l'agent ; aucune donnée interne |
| `supportedInterfaces` (`JSONRPC`, `protocolVersion: "1.0"`) | — | Première interface JSONRPC 1.x ; `tenant` recopié dans chaque requête | Publié sur `/api/agent/a2a/v1` | Major.Minor seulement (§3.6) |
| En-tête `A2A-Version` | — | Envoyé (`1.0`) à chaque requête | Une version nommée autre que 1.0 → `-32009` | En-tête absent toléré (clients Kex antérieurs) au lieu d'être lu comme 0.3 |
| `SendMessage` | `message/send` | Supporté, repli sur l'ancien nom si `-32601` | Supporté (bloquant) | `returnImmediately` → `-32004` ; partie non texte → `-32005` |
| `GetTask` | `tasks/get` | Supporté (même repli) | Supporté | Isolation stricte par locataire (`ActorIdentity`) |
| `CancelTask` | `tasks/cancel` | Supporté (même repli) | Supporté, interrompt l'exécution locale | Tâche terminée → `-32002` |
| `SendStreamingMessage` (SSE, même URL) | `message/stream` sur `…/v1/stream` | Supporté ; repli sur l'ancien point d'entrée puis sur `SendMessage` | Supporté | `StreamResponse` v1 : `task`, puis `artifactUpdate`, puis `statusUpdate` terminal |
| `SubscribeToTask` | `tasks/resubscribe` sur `…/v1/stream` | — | Supporté | L'état courant puis chaque transition jusqu'au terminal (fragments non rejoués) ; tâche terminée → `-32004` |
| `ListTasks` | — | — | `-32004` | Non pris en charge |
| `GetExtendedAgentCard` | — | — | `-32007` | Aucune carte étendue |
| `*TaskPushNotificationConfig` | — | — | `-32003` | `capabilities.pushNotifications: false` ; exige signature HMAC et protection SSRF de retour avant toute ouverture |
| Transports gRPC / HTTP+JSON | — | Non supportés | Non supportés | JSON-RPC + SSE |

Boucle ou profondeur de délégation (en-têtes `X-Kex-A2A-*`) : code `-31001`, propre à Kex, hors de
la plage `-32001..-32099` réservée aux erreurs A2A (la 0.43 utilisait `-32002`, qui y signifie « tâche
non annulable »).

### 4.3 Mapping des états de tâche A2A v1.0.1 ↔ Kex

| État A2A v1.0.1 | Catégorie | État `WorkspaceRequest` / `DurableTask` | Verdict supervision / consolidation |
|---|---|---|---|
| `TASK_STATE_SUBMITTED` | Actif | `RUNNING` / `DRAFT` | En cours (non conclusif) |
| `TASK_STATE_WORKING` | Actif | `RUNNING` | En cours (non conclusif) |
| `TASK_STATE_INPUT_REQUIRED` | Interrompu | `NEEDS_INPUT` / `PAUSED` | Action humaine requise |
| `TASK_STATE_AUTH_REQUIRED` | Interrompu | `NEEDS_INPUT` / `PAUSED` | Autorisation ou approbation requise |
| `TASK_STATE_COMPLETED` | Terminal | `COMPLETE` (ou `PARTIAL` si couverture incomplète) | Soumis à contrôle `UntrustedText` + `AnswerEvidence` |
| `TASK_STATE_FAILED` | Terminal | `ERROR` / `FAILED` | Dégrade la consolidation (`PARTIAL` / `UNKNOWN`, jamais `OK`) |
| `TASK_STATE_CANCELED` | Terminal | `INTERRUPTED` | Dégrade la consolidation (`PARTIAL` / `UNKNOWN`) |
| `TASK_STATE_REJECTED` | Terminal | `ERROR` (motif refus explicite) | Refus distingué d'une panne réseau |
| `TASK_STATE_UNSPECIFIED` / inconnu | Repli | `PARTIAL` | Toujours traduit en `UNKNOWN` (jamais `OK`) |

---

## 5. Roadmap

La trajectoire est progressive en quatre phases (**P0 → P3**), avec les garde-fous critiques de boucle, de disjoncteur et d'isolation livrés **dès P0**.

### Phase P0 — Fondations A2A sûres (critique) — ✅ Livrée

- **Lot A (Audit, conformité & ADR)** — ✅ PR #260 : matrice A2A v1.0.1 ci-dessus + ADR dans `docs/ARCHITECTURE.md`.
- **Lot B (A2A Client & Agent Registry)** — ✅ PR #261 :
  - découverte paresseuse et validation de schéma de l'Agent Card ;
  - protection SSRF (validation URL/DNS, blocage des plages privées par défaut sauf allowlist explicite, interdiction des redirections non validées) ;
  - disjoncteur Resilience4j par agent (`a2a-agent-<id>`), timeouts bornés, messages d'erreur normalisés (`ModelErrorMessages`) ;
  - **anti-boucles dès P0** : propagation `correlationId`, `traceparent`, `hopCount`, `visitedAgents`, `maxDepth=1` par défaut ;
  - Agent Registry double persistance (`EncryptedA2aAgentStore` sur `/var/lib/kex` + `JdbcA2aAgentRepository` sous `shared-memory`), distinguant `LOCAL`, `CONFIGURED`, `DISCOVERED` (**découverte ≠ approbation**).
- **Lot C (A2A Server & Agent Card)** — ✅ PR #262 :
  - publication de `/.well-known/agent-card.json` (expurgée) et endpoints `/api/agent/a2a/v1` derrière `kex.a2a.server.enabled=false` ;
  - authentification `ApiKeyAuthFilter` / JWT OIDC, `RateLimitFilter`, isolation par locataire ;
  - exécution lecture seule ou création de décision gouvernée `PENDING_APPROVAL` pour toute demande mutante ;
  - démonstration reproductible entre deux instances Kex indépendantes.

### Phase P1 — Orchestration multi-agents (haute) — ✅ Livrée

- **Lot D (Cycle de vie unifié)** — ✅ PR #263 : mapping `DurableTask` / `WorkspaceRequest`, idempotence, annulation, timeouts et `input-required`.
- **Lot E (Orchestration séquentielle & parallèle + consolidation)** — ✅ PR #264 : sélection MCP / Skill / A2A selon allowlist et disponibilité ; enveloppe `UntrustedText` ; consolidation vérifiable (`AnswerEvidence`, `UNKNOWN`/`PARTIAL` si branche en échec ou mesure absente).
- **Lot F (Streaming SSE & intégration UI)** — ✅ PR #265 : `message/stream`, `tasks/resubscribe`, `POST /api/agent/a2a/missions/stream` et panneaux **Agents A2A** (*Intégrations*) & **Délégations A2A** (*Tâches*) dans la Control Center.

### Phase P2 — Gouvernance et Harness avancé (stratégique) — ✅ Socle livré (PR #266)

- **Observabilité, politique par capacité & découverte gouvernée** — ✅ PR #266 : `A2aMetrics` (compteurs et durées Micrometer `kex.a2a.*` + `GET /api/agent/a2a/metrics`), `A2aCapabilityPolicy` (admission des délégations ; appliquée par l'orchestrateur depuis l'audit du 2026-12-02, elle ne l'était par aucun appelant auparavant), découverte gouvernée `POST /api/agent/a2a/agents/discover` (`ADMIN`, enregistrement strict en `DISCOVERED`/`UNTRUSTED`), documentation opérationnelle (`CONFIGURATION.md`, `ARCHITECTURE-LOGICIELLE.md`, `OBSERVABILITE.md`, `PIEGES.md`).
- **Extensions optionnelles** : quotas atomiques inter-répliques de mission et propagation distribuée W3C `traceparent` enrichie.

### Phase P3 — Écosystème ouvert d'agents (évolution produit)

- **Lot I (Agent Catalog administré & interopérabilité)** : catalogue d'organisation (approbation/révocation), tests d'interopérabilité A2A v1.0.1 natifs (LangGraph, Google ADK, CrewAI, Semantic Kernel).
- **Lot J (Publication multi-agents Kex & workflows réutilisables)** : cartes d'agents Kex spécialisées (*Kafka Operations*, *Forecast*, *Knowledge*, *Supervisor*) et bibliothèque de scénarios versionnés.

---

## 6. MVP de référence — Kex Multi-Agent Kafka Diagnosis (MCP + A2A)

> « Mon consumer Kafka présente une augmentation du lag. Analyse la situation actuelle, indique si une saturation est probable dans les prochaines heures et confronte le diagnostic aux précédents documentés. »

Acteurs mobilisés (complémentarité réelle MCP + A2A sans wrappers artificiels) :

1. **Kex-anHarness Supervisor** : orchestre, applique politiques/quotas et consolide avec provenance.
2. **Kafka SQL Explorer (via MCP — outil déterministe)** : collecte lag actuel, débit, état des consumers et couverture (`stopReason`).
3. **Kex Forecast / Diagnostic Agent (via A2A — seconde instance Kex)** : analyse la tendance via TimesFM et restitue prévisions, horizon et incertitudes.
4. **Agent documentaire / RAG externe (via A2A — SpectraLLM ou agent externe)** : recherche runbooks et précédents datés.

Toute contradiction (ex. prévision rassurante face à un lag critique mesuré) ou indisponibilité d'une branche est signalée explicitement ; toute action corrective passe par `PENDING_APPROVAL`.

---

## 7. Évolution UX / UI (ancrée dans la console existante)

Sans créer de nouvelles entrées top-level dans la sidebar (conservée en 3 sections *Opérer*, *Superviser*, *Plateforme*) et sans étape de build frontend :

- **Intégrations** (*Plateforme*) : onglet **Agents A2A** à côté de MCP (registre, Agent Card, score de confiance, test, diagnostic, disjoncteur).
- **Tâches** & **Activité** (*Superviser*) + **Cockpit incident** (*Opérer*) : suivi des tâches A2A, graphe parent/enfant et **timeline unifiée** (LLM, MCP, A2A, Skills, décisions Harness, validations humaines).
- **Agent** (*Plateforme*), **Décisions** (*Opérer*) & **Audit** (*Plateforme*) : politiques A2A, quotas/budgets, approbations et `AuditChain`.
- **Espace utilisateur (`/app`)** : langage métier sans jargon protocolaire dans `#progress` et `#run-activity`.

---

## 8. Stratégie de tests et CI hors-ligne

- **Serveur A2A de fixtures local (`127.0.0.1`)** sur le modèle de `AgentEvalMcpServer` : Agent Card valide/invalide, `message/send`, `message/stream`, `tasks/get`, `tasks/cancel`, `input-required`, timeouts et erreurs HTTP.
- **Tests de sécurité dès P0** : SSRF, redirections, boucles `A → B → A`, dépassement `maxDepth`, rejet d'agent découvert non approuvé, injection de prompt dans un artefact A2A distant.
- **Double persistance & qualité** : tests `File…` + `Jdbc…` (H2 + `FlywayTestSchema`), compatibilité Windows/Linux, JaCoCo ≥ 85 % instructions / ≥ 70 % branches, Spotless, tests Node (`src/test/frontend/*.mjs`) et Playwright (`src/test/browser/*.mjs`, y compris sous `KEX_CPU_THROTTLE=8`).

---

## 9. Références

- Spécification A2A v1.0.1 (26 mai 2026) : https://a2a-protocol.org/ et https://a2a-protocol.org/latest/
- Dépôt A2A : https://github.com/a2aproject/A2A
- Documentation MCP : https://modelcontextprotocol.io/
- Documentation Kex-anHarness : [`ARCHITECTURE-LOGICIELLE.md`](ARCHITECTURE-LOGICIELLE.md), [`ARCHITECTURE.md`](ARCHITECTURE.md), [`PIEGES.md`](PIEGES.md), [`DURABLE-TASKS.md`](DURABLE-TASKS.md), [`HARNESS-CONTEXT.md`](HARNESS-CONTEXT.md), [`MCP.md`](MCP.md)
