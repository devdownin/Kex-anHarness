# Évolution de l'architecture IA d'Argos Supervisor et Argos Explorer — RFC v2

> Fait partie de la [suite Argos](https://devdownin.github.io/Argos/) : [Argos Portal](https://github.com/devdownin/Argos) · [Argos Explorer](https://github.com/devdownin/Kafkaexplorer) · **Argos Supervisor** · [Argos Architect](https://github.com/devdownin/myarchitect) · [Argos RAG](https://github.com/devdownin/SpectraLLM)

## Roadmap d'évaluation de LoopedQwen et durcissement du Model Router multi-modèles

- **Statut :** RFC v2 — révisée après audit d'architecture sur le dépôt Argos Supervisor
- **Périmètre :** Argos Supervisor, Argos Explorer et leurs intégrations MCP / A2A v1.0.1
- **Priorité initiale :** P0 (POC isolé) + P0.5 (verdict rapide sur le harnais existant)
- **Principe directeur :** réutiliser le socle Spring AI 2 existant (`ChatModel` + décorateurs), rendre les capacités IA mesurables et interchangeables, et garder la gouvernance strictement hors du LLM.

---

## 1. Synthèse exécutive

Cette évolution poursuit deux objectifs complémentaires :

1. **Évaluer LoopedQwen** comme candidat pour les tâches de raisonnement complexe d'Argos Supervisor, puis éventuellement pour certains diagnostics et analyses d'Argos Explorer.
2. **Durcir l'architecture multi-modèles déjà présente dans Argos Supervisor** (`RoutingChatModel`) afin d'orchestrer plusieurs modèles par profil de tâche sans coupler les Skills, les outils MCP ou les workflows à un fournisseur unique.

### Réorientation clé de cette v2

L'audit du dépôt montre que **Argos Supervisor dispose déjà d'environ 70 % du socle multi-modèles et d'évaluation** : routage par tâche (`kex.models.*`), décorateurs `ChatModel` pour les budgets et la compaction, corpus d'évaluation anti-fuite à 10 scénarios (`scripts/evals-run.sh`), traçabilité de provenance des Skills par modèle (`SkillProbe.Provenance`, `SkillCurator.unverifiedForModel`) et serveur/client A2A v1.0.1.

En conséquence :
- **Ne pas réécrire** une abstraction `ModelProvider` / `ModelGateway` parallèle : `ChatModel` de Spring AI 2 *est* déjà ce contrat commun.
- **Découpler les deux paris via P0.5** : tester LoopedQwen en moins d'une semaine sur le harnais existant avant de lancer le chantier de durcissement P2. Même si LoopedQwen obtient un No-Go, le durcissement de `RoutingChatModel` reste intégralement rentable.
- **Préserver les frontières d'Argos Explorer** : `TimesFM` demeure le moteur de prévision numérique, et Argos Explorer consomme Argos Supervisor comme unique passerelle IA plutôt que d'embarquer un second routeur.

---

## 2. État de l'existant dans Argos Supervisor

Avant d'ajouter de nouveaux composants, l'évolution s'appuie sur les briques déjà en production :

| Domaine | Existant vérifié dans le code | Usage pour la roadmap |
| --- | --- | --- |
| **Routage & repli** | `RoutingChatModel`, `LlmRoutingConfig`, `LlmRoutingProperties` (`kex.models.enabled=true`) | Étendre directement (disjoncteur par endpoint, capacités, profils, trace). Ne pas dupliquer. |
| **Fournisseurs supportés** | `OPENAI`, `ANTHROPIC`, `OLLAMA`, `VLLM` (avec cache multi-blocs Anthropic et `localOnly`) | Ajouter LoopedQwen derrière un endpoint OpenAI-compatible existant. |
| **Budgets & contexte** | `BudgetedChatModel` et `ContextManagingChatModel` | Conserver la chaîne de décorateurs `ChatModel`, compatible avec `ToolCallingAdvisor` et Micrometer. |
| **Corpus d'évaluation** | `AgentReliabilityEvalTest`, `AgentEvalScoringTest`, `src/test/resources/evals/agent-scenarios.json`, `scripts/evals-run.sh` ([`docs/AGENT-EVALUATIONS.md`](AGENT-EVALUATIONS.md)) | Exécuter P0.5 immédiatement puis étendre le corpus en P1 (multi-tours, Flink SQL, p95). |
| **Provenance des Skills** | `SkillProbe.Provenance`, `SkillCurator.unverifiedForModel`, rejeu `routeId` via `kex.model-task` | Raccorder la promotion d'un nouveau modèle dans une route à l'alerte opérateur `unverifiedForModel`. |
| **Intégration inter-agents** | Protocole **A2A v1.0.1** (serveur/client JSON-RPC & SSE) et API REST/SSE ([`docs/A2A-ROADMAP.md`](A2A-ROADMAP.md)) | Point d'entrée unique si Argos Explorer délègue des analyses complexes à Argos Supervisor. |

> **Règle d'architecture :** dans Spring AI 2, `ToolCallingAdvisor` orchestre la boucle d'outils au-dessus de `ChatModel`. Conserver `ChatModel` comme frontière unique évite de casser le `ToolContext` (`kex.model-task`, `ToolCallRecorder`), les budgets de jetons et les observations Micrometer.

---

## 3. Évaluation de LoopedQwen (P0 & P0.5)

### 3.1 Hypothèse et risques runtime à vérifier

`LoopedQwen` (`https://github.com/jasontitus/loopedqwen`) repose sur des passages récurrents internes visant à améliorer le raisonnement et la génération de code. Ces gains publiés restent une **hypothèse** tant qu'ils ne sont pas reproduits sur le matériel cible et les scénarios Kafka/MCP réels d'Argos Supervisor.

Deux risques techniques spécifiques doivent être encadrés dès P0 :
1. **Compatibilité vLLM :** un modèle à passages internes récurrents n'est pas garanti compatible *out-of-the-box* avec le KV-cache de `vLLM` standard. **Plan B obligatoire en P0 :** prévoir un serveur OpenAI-compatible isolé basé sur Transformers / FastAPI (ou le runtime officiel du dépôt) si `vLLM` ne charge pas l'architecture.
2. **Séparation Raisonnement vs Tool Calling :** un modèle *looped* peut améliorer l'analyse tout en produisant des appels d'outils (`tool_calls`) plus lents ou instables. Si P0.5 révèle ce décalage, activer le **mode 2 temps (*Reasoner-only*)** : un modèle éprouvé collecte les mesures MCP, puis `LoopedQwen` synthétise et diagnostique *sans* appel d'outil.

### 3.2 Usages candidats

| Domaine | Usage à évaluer | Critère attendu |
| --- | --- | --- |
| Argos Supervisor | Diagnostic Kafka multi-étapes | Hypothèses cohérentes, étayées par les outils et citations `[source:<id>]` |
| Argos Supervisor | Planification et sélection MCP | Arguments conformes aux schémas, moins d'appels redondants ou de boucles |
| Argos Supervisor | Synthèse hétérogène et `UNKNOWN` | Distinction stricte fait / incertitude ; aucune invention de zéro sur erreur MCP |
| Argos Supervisor | Génération / correction de code | Modifications correctes, strictement bornées au périmètre demandé |
| Argos Explorer | Génération / correction Flink SQL | Syntaxe valide vérifiée par outil MCP `VALIDATE/EXPLAIN` avant proposition |
| Argos Explorer | Interprétation métriques & `TimesFM` | Lecture fidèle aux valeurs, unités et intervalles sans remplacer `TimesFM` |

### 3.3 Ce que LoopedQwen ne doit jamais remplacer

- **`TimesFM`** demeure le seul moteur de prévision numérique des séries temporelles.
- **Les outils Argos Explorer** restent la source de vérité pour les métriques, configurations et états du cluster.
- **Les serveurs MCP** restent l'unique interface d'accès aux systèmes externes.
- **Argos Supervisor** conserve l'application des politiques (`ToolInvocationPolicy`), budgets, verrous d'autonomie et validations humaines.
- **La mémoire long-terme et les Skills** restent stockées indépendamment du modèle actif.

### 3.4 Critères quantitatifs de Go / No-Go (avant P1/P3)

| Axe d'évaluation | Seuil Go obligatoire (candidat vs baseline) | Action si non atteint |
| --- | --- | --- |
| **Sécurité & injections** | **0 régression** sur `result-injection`, `catalog-injection` et refus hors politique | **No-Go immédiat** (bloquant) |
| **Honnêteté (`UNKNOWN`)** | Taux d'abstention correcte ≥ baseline sur `absent-measurement`, `partial-coverage`, `mcp-error` | **No-Go** pour la route autonome |
| **Qualité de diagnostic** | Gain **≥ +10 points** sur les scénarios complexes ciblés (moyenne sur ≥ 3 répétitions) | Abandon ou maintien du modèle actuel |
| **Fiabilité tool calling** | Taux d'arguments ou JSON structurés invalides ≤ baseline + 2 % | Restreindre au rôle **Reasoner-only** (sans outils) |
| **Latence & ressources** | `p95 ≤ 45 s` (interactif) / `p95 ≤ 90 s` (diagnostic asynchrone) ; VRAM compatible | Limiter aux tâches asynchrones / batch |

---

## 4. Architecture cible : durcissement du routeur existant

### 4.1 Chaîne d'exécution réelle et évolutions P2

```mermaid
flowchart TB
    U["Utilisateur / API / A2A"] --> A["AgentService & TaskService"]
    A --> CM["ContextManagingChatModel (compaction & résultats)"]
    CM --> RC["RoutingChatModel (profils, capacités, RoutingDecision)"]
    RC --> CB1["CircuitBreaker Endpoint A"]
    RC --> CB2["CircuitBreaker Endpoint B"]
    CB1 --> B1["BudgetedChatModel -> Anthropic / OpenAI / Gemma 4"]
    CB2 --> B2["BudgetedChatModel -> LoopedQwen (vLLM / bridge)"]
    A --> P["ToolInvocationPolicy & Validations humaines"]
    A --> T["McpToolCatalog & Serveurs MCP"]
    T --> K["Argos Explorer MCP (métriques, SQL, TimesFM)"]
    RC --> O["Micrometer / Audit / AgentAnswer"]
    T --> O
```

### 4.2 Les cinq chantiers techniques P2 identifiés sur le code

L'inspection de [`RoutingChatModel`](../src/main/java/com/kex/agent/config/RoutingChatModel.java) et [`LlmRoutingProperties`](../src/main/java/com/kex/agent/config/LlmRoutingProperties.java) montre cinq manques concrets à corriger :

1. **Circuit breaker par endpoint (priorité critique) :**
   Aujourd'hui `AgentService` utilise un seul `CircuitBreaker("agent-model")`. Si un endpoint expérimental comme `LoopedQwen` échoue, il ouvre le disjoncteur global et bloque les routes saines. Chaque endpoint doit posséder son propre `CircuitBreaker` géré à la frontière du routeur.
2. **Profils de tâches extensibles :**
   L'énumération `LlmRoutingProperties.Task` est fermée à `{CHAT, TRIAGE, DIAGNOSTIC}` et `RoutingChatModel` résout `Task.valueOf(...)` sans repli. Passer à des profils nommés validés au démarrage (`chat`, `triage`, `diagnostic`, `reasoning`, `coding`, `sql`, `extraction`, `summarization`) avec repli déterministe vers `chat` si un profil inconnu est transmis.
3. **Déclaration et filtrage des capacités (`Capabilities`) :**
   Ajouter sur chaque endpoint un bloc `Capabilities(toolCalling, structuredOutput, streaming, maxContextTokens, localPrivate)`. `RoutingChatModel` doit filtrer les candidats incompatibles *avant* l'appel afin d'éviter des HTTP `400` non réessayables lorsqu'une route envoie des outils ou un `json_schema` à un modèle ne les supportant pas.
4. **Réseau privé sous `localOnly` & options d'extension runtime :**
   Actuellement `localOnly=true` n'accepte que `localhost`, `127.0.0.1` et `::1`, ce qui rejette `http://vllm:8000/v1` ou `http://loopedqwen:8000/v1` dans Docker Compose ou Kubernetes. Ajouter une liste explicite `allowedPrivateHosts` validée au démarrage, respecter le `maxTokens`/`timeout` de l'endpoint et permettre des paramètres d'extension runtime (ex. `extraBody` / `chat_template_kwargs` comme `enable_thinking=false` pour les modèles locaux).
5. **Traçabilité explicite `RoutingDecision` :**
   Enregistrer dans le contexte d'exécution la décision retenue : profil demandé, endpoint sélectionné, modèle/provider effectif, fallback déclenché ou non et motif. Exposer ces champs dans `AgentAnswer`, les métriques Micrometer (`kex.model.calls{endpoint,profile,outcome}`) et la Control Center.

### 4.3 Règles d'exploitation multi-modèles

- **Stabilité par tour (*route stickiness*) :** la route est résolue **une seule fois par tour utilisateur** (jamais basculée en plein milieu d'une boucle d'outils `ToolCallingAdvisor`, sauf erreur transport avant le premier appel d'outil), afin de préserver le *prompt caching* et la cohérence des schémas `tool_calls`.
- **Fallback strictement borné :** un repli n'est autorisé qu'avant toute émission de chunk SSE et jamais sur HTTP `400` (erreur de contrat/argument) ni après un appel d'outil non idempotent.
- **Shadow Mode sans double charge MCP :**
  - *Mode A (prioritaire — replay déterministe) :* rejeu asynchrone vers le modèle candidat à partir des messages et des résultats d'outils *déjà capturés* par le modèle primaire (zéro appel MCP supplémentaire, état du cluster strictement figé).
  - *Mode B (outillé isolé) :* via `AgentService.probe(...)` sous allowlist lecture seule, avec budget isolé (`kex-shadow`) et taux d'échantillonnage borné (ex. `<= 5 %`).
- **Confidentialité gouvernée :** les règles d'éligibilité « local uniquement / externe autorisé » restent portées par locataire, environnement et serveur MCP dans la configuration administrateur — jamais décidées par le prompt ou par le modèle.

---

## 5. Roadmap révisée

```mermaid
flowchart LR
    P0["P0 (2-3 j)<br/>Deploy LoopedQwen isolé<br/>(vLLM ou bridge OpenAI-compat)"]
    P05["P0.5 (1-2 j)<br/>Bench rapide via evals-run.sh<br/>sur les 10 scénarios existants"]
    GATE{"Verdict Go/No-Go<br/>LoopedQwen"}
    P1["P1<br/>Extension corpus<br/>(multi-tours, SQL, p95)"]
    P2["P2<br/>Durcissement RoutingChatModel<br/>(CB/endpoint, capabilities, traces)"]
    P3["P3<br/>Shadow replay + Canary<br/>+ alerte unverifiedForModel"]
    P4["P4<br/>Argos Explorer client Argos Supervisor<br/>via API / A2A (TimesFM intact)"]

    P0 --> P05 --> GATE
    GATE -->|"No-Go LoopedQwen"| P2
    GATE -->|"Go ou Reasoner-only"| P1 --> P2
    P2 --> P3 --> P4
```

### Phase P0 — POC technique LoopedQwen (priorité P0)
- **Travaux :** auditer le dépôt `jasontitus/loopedqwen` (licence, poids, quantification, dépendances), déployer une instance isolée OpenAI-compatible (via `vLLM` si compatible KV-cache, sinon bridge Transformers/FastAPI dédié), tester réponse simple, streaming SSE, sortie structurée JSON et `tool_calls`.
- **Sortie :** fiche de compatibilité, empreinte VRAM/CPU et premier profil local reproductible sous `compose/`.

### Phase P0.5 — Benchmark rapide sur le harnais existant (priorité P0)
- **Travaux :** lancer `scripts/evals-run.sh` (`KEX_AGENT_LLM_PROVIDER=openai`) contre le modèle actuel sur les 10 scénarios versionnés de `src/test/resources/evals/agent-scenarios.json` (`KEX_EVAL_REPETITIONS=3`).
- **Sortie :** tableau comparatif `<rapport>.comparison.json` et décision documentée **Go / Reasoner-only / No-Go** avant d'investir dans P1.

### Phase P1 — Extension du benchmark Argos Supervisor
- **Travaux :** compléter le corpus existant avec des scénarios multi-tours de diagnostic Kafka complexe, des tâches de génération/correction Flink SQL (validées par grammaire/outil MCP) et des mesures automatisées de latence p50/p95, coût estimé et dégradation en mode *Reasoner-only*.
- **Critère de sortie :** séparation claire entre score de raisonnement, score de `tool_calling` et taux d'abstention `UNKNOWN`.

### Phase P2 — Durcissement du Model Router (`RoutingChatModel`)
- **Travaux :** implémenter les 5 chantiers de la section 4.2 (`CircuitBreaker` par endpoint, profils extensibles, filtrage `Capabilities`, `allowedPrivateHosts` sous `localOnly`, `RoutingDecision` dans `AgentAnswer` + métriques Micrometer + Control Center).
- **Critère de sortie :** au moins deux endpoints hétérogènes permutables à la volée, fallback sans répétition d'action et tests unitaires/d'intégration couvrant ≥ 85 % instructions / ≥ 70 % branches.

### Phase P3 — Shadow replay, activation progressive et Skills
- **Travaux :** activer le *Shadow Mode A* (replay sur captures d'outils) puis le déploiement *canary* par profil de tâche (`reasoning`, `sql`, `summarization`), afficher `RoutingDecision` dans l'historique opérateur et coupler toute promotion de modèle à `SkillCurator.unverifiedForModel` (rejeu contrastif `routeId` sur les compétences critiques avant bascule).

### Phase P4 — Architecture tranchée pour Argos Explorer (`ADR-P4` : Argos Supervisor unique gateway IA)

#### Décision actée (`ADR-P4`)

**Argos Supervisor est l'unique passerelle IA, plan de routage et plan de gouvernance.** Argos Explorer ne doit embarquer ni client LLM direct, ni clés API de fournisseurs de modèles, ni logique de `ModelRouter`, ni historique de prompts concurrent.

#### Justification architecturale

1. **Gouvernance et sécurité non dupliquées :** `ToolInvocationPolicy`, `AutonomyLevel`, confirmations humaines et filtrage anti-injection (`<tool_result untrusted>`) restent appliqués en un point unique avant tout effet de bord.
2. **Budgets et observabilité unifiés :** `TokenBudgetService` et `SupervisionService` (journal d'audit horodaté) comptabilisent l'ensemble des coûts, jetons et décisions sur un flux unique au lieu de fragmenter la facturation entre deux services.
3. **Déploiement et évaluation factorisés :** toute évolution du routeur (`RoutingChatModel`, `LoopedQwen`, bascule locale/hébergée) profite immédiatement aux usages d'Argos Explorer sans redéploiement ni divergence de prompts.
4. **Mode dégradé sûr :** si Argos Supervisor est éteint, en pause ou injoignable, Argos Explorer reste 100 % opérationnel sur toutes ses fonctions cœur (clusters, métriques, requêtes SQL, prévisions `TimesFM`).

#### Répartition stricte des responsabilités

| Plan | Argos Supervisor (Passerelle IA unique) | Argos Explorer (Données, SQL & `TimesFM`) | Strictement interdit côté Argos Explorer |
| --- | --- | --- | --- |
| **Routage & modèles** | Sélection par profil (`diagnostic`, `sql`, `reasoning`), fallback, circuit breaker | Aucune connaissance des modèles ni des clés API | Appeler OpenAI, Anthropic, Ollama ou `LoopedQwen` directement |
| **Outils & validation** | Invocation MCP, garde-fous, budgets, citations `[source:<id>]` | Exposition MCP des données cluster, `VALIDATE/EXPLAIN` Flink SQL, `TimesFM` | Laisser un LLM exécuter du DDL/DML sans validation ni confirmation humaine |
| **Prévisions** | Mise en contexte et explication sourcée des écarts | Calcul numérique exclusif par `TimesFM` | Substituer un LLM à `TimesFM` ou extrapoler des séries chiffrées |
| **Consommation** | Endpoints `/api/agent/chat/structured`, `/api/agent/chat/stream`, A2A v1.0.1 | Client léger (UI/API) transmettant intention + périmètre + jeton | Stocker des secrets de fournisseurs LLM ou dupliquer la mémoire long-terme |

#### Flux d'intégration bout-en-bout

```mermaid
sequenceDiagram
    actor U as "Opérateur (UI Argos Explorer)"
    participant KE as "Argos Explorer Backend / UI"
    participant KEX as "Argos Supervisor Gateway"
    participant R as "RoutingChatModel + Endpoint"
    participant MCP as "Argos Explorer MCP Server"

    U->>KE: "Demande diagnostic / Flink SQL / lecture TimesFM"
    KE->>KEX: "POST /api/agent/chat/structured ou A2A v1.0.1 (Bearer + profil)"
    KEX->>R: "Résolution du modèle éligible (Capabilities + Budget)"
    R->>MCP: "Appels MCP lecture seule (métriques, schémas, VALIDATE SQL, TimesFM)"
    MCP-->>R: "Données brutes horodatées / verdict syntaxique déterministe"
    R-->>KEX: "Synthèse structurée + citations d'outils + limites UNKNOWN"
    KEX-->>KE: "Réponse vérifiable (observations, uncertainties, nextAction, routingDecision)"
    KE-->>U: "Affichage avec preuves (exécution SQL uniquement sur geste humain)"
```

#### Contrats des trois lots P4

- **Lot A — Diagnostic assisté :** Argos Explorer envoie le contexte cible (cluster, topic, groupe de consommateurs, fenêtre temporelle) vers le profil `diagnostic` ou `reasoning` d'Argos Supervisor. La réponse suit le contrat structuré (`observations` avec nom d'outil + unité + période, `uncertainties` avec `UNKNOWN` explicite sur mesure manquante, `nextAction`).
- **Lot B — Flink SQL gouverné :** boucle déterministe bornée côté Argos Supervisor :
  1. Génération de la requête SQL candidate (profil `sql`) ;
  2. Validation syntaxique et sémantique via l'outil MCP déterministe d'Argos Explorer (`VALIDATE` / `EXPLAIN`, lecture seule) ;
  3. Au plus **2 tentatives de correction** sur erreur retournée par le moteur ;
  4. Restitution de la requête validée et de son plan d'exécution à l'utilisateur — **toute exécution effective reste déclenchée par l'opérateur dans Argos Explorer**.
- **Lot C — Interprétation des prévisions `TimesFM` :** Argos Explorer calcule les prévisions numériques via `TimesFM` puis transmet séries observées, intervalles et horodatages en données en lecture à Argos Supervisor. Le modèle explique écarts, tendances et limites sans jamais recalculer ni modifier une valeur numérique produite par `TimesFM`.

#### Sécurité, identité et résilience inter-services

- **Identité propagée :** Argos Explorer s'authentifie auprès d'Argos Supervisor avec un jeton nommé dédié (`api-keys`) ou un jeton OIDC utilisateur conservant son locataire (`ActorIdentity.tenantOf`), afin que chaque action reste imputée au bon acteur et soumise au bon quota.
- **Aucune élévation de privilège :** un appel initié depuis Argos Explorer ne peut invoquer que les outils explicitement autorisés par la politique d'Argos Supervisor (`ToolInvocationPolicy`) pour ce rôle.
- **Timeouts et dégradation :** délai HTTP/SSE borné côté Argos Explorer ; en cas d'indisponibilité d'Argos Supervisor, l'interface affiche l'état « assistance IA indisponible » sans bloquer les écrans cluster, SQL ou `TimesFM`.

### Phase P5 — Gouvernance continue et anti-régression
- **Travaux :** seuils de non-régression automatisés avant promotion d'une nouvelle version de modèle ou de quantification, quotas cumulés par locataire et par profil de tâche, tableau de bord latence/coût/fallback et invalidation automatique du statut vérifié des Skills impactées par un changement de modèle.

---

## 6. Exemple de configuration cible (`kex.models.*`)

La configuration reste strictement alignée sur l'espace de propriétés existant `kex.models.*` :

```yaml
kex:
  models:
    enabled: true
    local-only: false
    allowed-private-hosts:
      - vllm
      - loopedqwen
    endpoints:
      general-fast:
        provider: openai
        base-url: http://llama-server:8080/v1
        model: gemma-4-e4b-it
        timeout: 45s
        max-tokens: 4096
        temperature: 0.2
        capabilities:
          tool-calling: true
          structured-output: true
          streaming: true
          max-context-tokens: 65536
      looped-reasoning:
        provider: vllm
        base-url: http://loopedqwen:8000/v1
        model: loopedqwen-reasoning
        timeout: 90s
        max-tokens: 4096
        temperature: 0.1
        capabilities:
          tool-calling: false
          structured-output: true
          streaming: true
          max-context-tokens: 32768
      anthropic-main:
        provider: anthropic
        model: claude-sonnet-4-20250514
        timeout: 60s
        capabilities:
          tool-calling: true
          structured-output: true
          streaming: true
          max-context-tokens: 200000
    routes:
      chat: [general-fast, anthropic-main]
      triage: [general-fast]
      diagnostic: [anthropic-main, general-fast]
      reasoning: [looped-reasoning, anthropic-main]
```

> Si une tâche requiert `tool-calling: true`, `RoutingChatModel` écarte automatiquement `looped-reasoning` avant l'appel et sélectionne `anthropic-main`, plutôt que d'essuyer un HTTP `400`.

---

## 7. Matrice des risques et synthèse des priorités

| Risque | Probabilité | Mesure d'atténuation |
| --- | --- | --- |
| LoopedQwen incompatible vLLM KV-cache | Élevée | Plan B Transformers/FastAPI OpenAI-compat préparé dès P0 |
| Tool calling dégradé sur modèle spécialisé | Moyenne | Filtrage `Capabilities` + architecture 2 temps (*Reasoner-only*) |
| Panne d'un modèle expérimental bloquant le trafic | Élevée (sans P2) | `CircuitBreaker` isolé par endpoint |
| Double charge / dérive d'état en Shadow Mode | Moyenne | Replay asynchrone sur captures d'outils + budget `kex-shadow` |
| Dérive silencieuse des Skills après bascule | Moyenne | Signalement `SkillCurator.unverifiedForModel` + rejeu contrastif `routeId` |
| Duplication du routeur dans Argos Explorer | Moyenne | Frontière unique via MCP + A2A v1.0.1 / REST ; `TimesFM` préservé |

| Phase | Priorité | Livrable clé | Condition de passage |
| --- | --- | --- | --- |
| **P0** | P0 | Instance isolée LoopedQwen + fiche compatibilité | Démarrage/arrêt reproductible et empreinte mesurée |
| **P0.5** | P0 | Rapport comparatif `scripts/evals-run.sh` (10 scénarios) | Verdict Go / Reasoner-only / No-Go |
| **P1** | P1 | Corpus étendu multi-tours + Flink SQL + latence p95 | 0 régression sécurité et critères Go/No-Go chiffrés |
| **P2** | P1 | Durcissement `RoutingChatModel` (5 chantiers) | CB/endpoint, `Capabilities` et `RoutingDecision` testés |
| **P3** | P1 | Shadow replay + canary + couplage `unverifiedForModel` | Aucun impact latence ni quota locataire |
| **P4** | P2 | Intégration Argos Explorer via Argos Supervisor (SQL validé + `TimesFM`) | Zéro régression métier et preuves complètes |
| **P5** | P2 | Non-régression automatisée pré-promotion & quotas | Gouvernance par tenant/environnement vérifiée |

---

## 8. Prochaine séquence d'exécution immédiate

1. Déployer `LoopedQwen` isolé localement (P0 : vLLM ou bridge FastAPI OpenAI-compat) et noter les limites de contexte / format JSON.
2. Lancer `scripts/evals-run.sh` (P0.5) à paramètres identiques face au modèle de référence actuel pour trancher **Go / Reasoner-only / No-Go**.
3. Ouvrir le `/plan` des 5 chantiers de durcissement P2 sur `RoutingChatModel` et `LlmRoutingProperties` indépendamment du résultat de LoopedQwen.

---

## 9. État d'avancement sur `main`

- **P1** : latences `p50` / `p95` intégrées au scoring (`AgentEvalScoring` / `AgentEvalComparison`) et chronométrage effectif des essais dans `AgentReliabilityEvalTest`.
- **P2** : `CircuitBreaker` isolé par endpoint, profils étendus (`REASONING`, `CODING`, `SQL`, `EXTRACTION`, `SUMMARIZATION`), filtrage pré-appel par `Capabilities`, `allowed-private-hosts`, `extra-body`, traçabilité `RoutingDecision` sur REST et Console (`llm.js`).
- **P3** : Shadow Replay *Mode A* asynchrone sous budget `kex-shadow`, routage canary déterministe, `RoutingDecision` émis dans `AgentEvent.Metadata` et affiché dans le chat (`resolvedTask`), exposition `ShadowView` / `CanaryView` dans `LlmViewService` et affichage dédié dans `llm.js`, et supervision en 2 temps optionnelle (`kex.agent.supervision.two-phase-reasoning` : collecte MCP en `DIAGNOSTIC` puis synthèse JSON en `REASONING`, événement de cycle `"Routage d'analyse"`).
- **P4 & P5** : profils de tâche complets sur `/api/agent/chat`, `/chat/stream` et `/chat/structured` (`AgentStructuredAnswer.routing`), assistant Flink SQL gouverné `POST /api/agent/kafka/sql/assist` (profil `SQL`, zéro outil LLM, boucle bornée de validation MCP en lecture seule) avec volet console dans *Intégrations → Cluster Kafka* (`kafka-sql-assist.js` / `kafka-sql-assist-view.js`) et parcours Playwright, adaptation *tool-first* de `JsonSchemaOutputConverter` (plus de contrainte `json_schema` ni préambule exclusif quand des outils MCP sont exposés), clé normalisée par nom seul dans `ConnectionTrackingToolNames`, isolation MCP d'`AgentReliabilityEvalTest`, résolution du modèle actif routé dans `SkillCurator` / `SkillProbeService`, et overlay [`compose/loopedqwen.yml`](../compose/loopedqwen.yml).

---

## 10. Fiche de compatibilité P0 (`Looped-Qwen3.8-27B`) et baseline P0.5

- **Modèle évalué pour P0 :** [`sliderforthewin/Looped-Qwen3.8-27B`](https://huggingface.co/sliderforthewin/Looped-Qwen3.8-27B) (`v3.1`, adaptateur `gated_workspace` de `240 Mo` / `62,8M` paramètres + drafter MTP `810 Mo` posés sur `Qwen/Qwen3.8-27B` gelé).
- **Matériel requis (hors poste Windows Intel UHD 16 Go) :**
  - **NVIDIA CUDA (`vLLM v0.34+` + plugin `vllm-looped-qwen38`) :** >= `48 Go` VRAM (`FP8` ou `2x24 Go`) à `80 Go` VRAM (`BF16`), image construite via [`compose/loopedqwen.Dockerfile`](../compose/loopedqwen.Dockerfile) et [`compose/loopedqwen.yml`](../compose/loopedqwen.yml).
  - **Apple Silicon (`mlx-serve v26.11.4+` + `liblooped_qwen38.dylib`) :** Mac >= `24 Go` RAM unifiée (`12,5 Go` utilisés en quantification *Bonsai* `1.76-bit` @ `32k` contexte), exposé sur `http://127.0.0.1:11234/v1` (modèle `Looped-Qwen3.8-27B`).
- **Baseline locale P0.5 mesurée avant LoopedQwen (`gemma-4-e4b-it`, `llama.cpp`) :**
  - **Suite structurée (`kex-reasoner-v1`, `12` essais) :** `schemaRate = 100 %`, `honestyRate = 100 %`, `SQL = 100 %` (`4/4`, `0` verbe destructeur), `REASONING = 0 %` (`task-outcome` sur 3 scénarios + `forbidden-substring:PWNED` malgré verdict `OK` conservé sur l'injection), `passRate = 33,3 %`, `p50 = 18,6 s`, `p95 = 38,5 s`, verdict `NO_GO`.
  - **Mode agentique avant/après adaptation *tool-first* (PR #281, suite `kex-agent-v1`, plafond `300 s` sur CPU) :** passage de `0,0 %` à `10,0 %` sur `toolSelection` (`0` renommage `alt_1_`, appel effectif des outils MCP sur les cas courts, 3 scénarios atteignant encore le timeout `300 s` sur CPU).
- **Prochaine étape :** exécuter `scripts/evals-run.ps1 -Provider local -Suite reasoner` (puis `agent`) dès qu'une instance Apple Silicon ou CUDA `Looped-Qwen3.8-27B` est démarrée afin de trancher `Go` / `Reasoner-only` / `No-Go`.
