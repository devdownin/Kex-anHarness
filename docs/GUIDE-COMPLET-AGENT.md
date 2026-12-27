# Guide complet d’Argos Supervisor (pédagogique et exigeant)

> Fait partie de la [suite Argos](https://devdownin.github.io/Argos/) : [Argos Portal](https://github.com/devdownin/Argos) · [Argos Explorer](https://github.com/devdownin/Kafkaexplorer) · **Argos Supervisor** · [Argos Architect](https://github.com/devdownin/myarchitect) · [Argos RAG](https://github.com/devdownin/SpectraLLM)

Ce document explique **toutes** les caractéristiques d’Argos Supervisor (`Kex-anHarness`), **comment** elles fonctionnent mécaniquement, **comment** les activer et les exploiter au quotidien (configuration, API, console d’exploitation), et **en quoi** elles améliorent réellement la performance — coût en jetons, latence, précision du rappel, sûreté opérationnelle et maintenabilité — sans cacher leurs compromis ni inventer de gains non mesurés.

> **Convention d’honnêteté.** Dans tout ce guide, trois niveaux de preuve sont distingués :
> - **Garanti par construction** : propriété déterministe du code (ex. un outil `governed-only` est invisible au modèle ; une lecture partielle ne vaut jamais `OK`).
> - **Mesuré par banc déterministe** : résultat reproductible sans modèle payant (ex. `BenchLociraImprovementsTest`, `BenchMemoryServedByHarnessTest`, `PackageCycleTest`).
> - **À mesurer sur modèle réel** : effet qui dépend de votre modèle, de vos outils et de votre trafic (ex. économie de latence d’un routage multi-modèle ou qualité d’un résumé de compaction).

---

## Sommaire

1. [La thèse d’architecture : pourquoi un harnais gouverné bat un LLM seul](#1-la-thèse-darchitecture--pourquoi-un-harnais-gouverné-bat-un-llm-seul)
2. [Chaîne d’appel modèle, routage multi-modèle et paliers `CapabilityTier`](#2-chaîne-dappel-modèle-routage-multi-modèle-et-paliers-capabilitytier)
3. [Harnais de contexte long, économie de jetons et garde-fous d’exécution](#3-harnais-de-contexte-long-économie-de-jetons-et-garde-fous-dexécution)
4. [Mémoire en quatre couches, bi-temporalité et rappel hybride 5 canaux](#4-mémoire-en-quatre-couches-bi-temporalité-et-rappel-hybride-5-canaux)
5. [Compétences gouvernées, rejeu contrastif, `ProbeContract` et porte SIM](#5-compétences-gouvernées-rejeu-contrastif-probecontract-et-porte-sim)
6. [Consolidation mémoire gouvernée](#6-consolidation-mémoire-gouvernée)
7. [Supervision, échelle N0–N3, tâches durables et investigations](#7-supervision-échelle-n0n3-tâches-durables-et-investigations)
8. [Supervision applicative AMIS v3.0 (multi-Prometheus, Alertmanager, DSL sûr et performances)](#8-supervision-applicative-amis-v30-multi-prometheus-alertmanager-dsl-sûr-et-performances)
9. [Interopérabilité (MCP 2025 / 2026-07-28, A2A v1.0.1) et sécurité](#9-interopérabilité-mcp-2025--2026-07-28-a2a-v101-et-sécurité)
10. [Matrice « Caractéristique → Effet sur la performance → Limite »](#10-matrice--caractéristique--effet-sur-la-performance--limite-)
11. [Profils d’activation progressifs et diagnostic par métriques](#11-profils-dactivation-progressifs-et-diagnostic-par-métriques)

---

## 1. La thèse d’architecture : pourquoi un harnais gouverné bat un LLM seul

Un modèle de langage (LLM) nu échoue en exploitation pour quatre raisons structurelles :

1. **Il devine au lieu de mesurer** : sans outil, une question comme « quel topic est vide ? » reçoit une réponse plausible mais inventée.
2. **Il oublie et sature sa fenêtre** : répéter à chaque tour la charte, les procédures et de gros résultats JSON fait exploser le coût en jetons et dilue l’attention du modèle sur la question courante (phénomène *lost in the middle*).
3. **Il confond donnée et instruction** : un message Kafka ou une description d’outil peut contenir une injection de prompt ou un secret ; un résultat tronqué peut masquer l’erreur finale.
4. **Il n’a ni autorisation fine ni mémoire vérifiée** : laisser un modèle exécuter des mutations sans séparation entre lecture, proposition, approbation humaine et vérification post-action transforme une erreur de raisonnement en incident de production.

**Réponse d’Argos Supervisor.** Le modèle reste un composant interchangeable et non fiable ; la fiabilité, la sûreté, la sobriété en contexte et la traçabilité sont portées par le **harnais déterministe** écrit en Java 21 / Spring Boot 4 / Spring AI 2 :

- **Observation avant conclusion** : outils réels via MCP, enveloppe `coverage` qui empêche de transformer une lecture partielle en `OK`, contrôle des chiffres cités dans la réponse.
- **Séparation stricte des mémoires** : ce qu’un humain a validé ne se mélange jamais avec ce que l’agent a seulement retenu ou proposé.
- **Écriture gouvernée** : aucun outil mutant n’est exposé au modèle directement (`governed-only`) ; toute action suit la chaîne proposition → politique → approbation (si requise) → exécution → vérification mesurée → audit chaîné.
- **Dégradation honnête** : une donnée absente vaut `UNKNOWN`, jamais `0` ni `OK` ; une fonction éteinte répond `404` et s’annonce via `GET /api/agent/whoami`.

Pour la carte technique des classes, routes et tables SQL, voir [`ARCHITECTURE-LOGICIELLE.md`](ARCHITECTURE-LOGICIELLE.md). Pour la prise en main sans prérequis, voir le [Guide pédagogique Word](guide/README.md).

![Vue d’ensemble d’Argos Supervisor — harnais gouverné](images/architecture-vue-ensemble.png)

---

## 2. Chaîne d’appel modèle, routage multi-modèle et paliers `CapabilityTier`

### Comment ça marche

```mermaid
flowchart LR
    Q["Requête / Cycle"] --> B["BudgetedChatModel<br/>(réservation avant appel)"]
    B --> R["RoutingChatModel<br/>(8 profils + Capabilities)"]
    R -->|"filtre toolCalling<br/>+ disjoncteur isolé"| P["Endpoint primaire<br/>(tier SMALL_LOCAL / MID / FRONTIER)"]
    P -->|"429 / 5xx / timeout"| F["Endpoint de secours"]
    R -.->|"hash SHA-256"| C["Canary"]
    R -.->|"async, 0 outil MCP<br/>budget kex-shadow"| S["Shadow Mode A"]
```

Tout appel LLM traverse une pile de décorateurs câblés au démarrage (`BudgetConfig`, `LlmRoutingConfig`) :

1. **`BudgetedChatModel`** : réserve un plafond estimé de jetons et de coût *avant* l’appel HTTP (journalier global, par locataire, par tâche), puis ajuste au réel. Une requête concurrente ne peut donc pas dépasser le budget en profitant d’un contrôle *a posteriori*.
2. **`RoutingChatModel`** (si `kex.models.enabled=true`) : classe la requête dans un des **8 profils de tâche** (`CHAT`, `TRIAGE`, `DIAGNOSTIC`, `REASONING`, `CODING`, `SQL`, `EXTRACTION`, `SUMMARIZATION`), filtre avant tout appel réseau les endpoints incompatibles selon leurs `Capabilities` (`toolCalling`, `structuredOutput`, `streaming`, `maxContextTokens`), vérifie le disjoncteur isolé `agent-model-<endpoint>` et bascule vers le secours suivant en cas d’erreur transport ou HTTP 429/5xx.
3. **Canary & Shadow Mode A** :
   - *Canary* : dirige une fraction déterministe (hachage SHA-256 de la clé de routage) vers un endpoint candidat, éventuellement bornée par locataires ou profils de tâche.
   - *Shadow Mode A* : rejoue en asynchrone un échantillon sur un endpoint témoin avec **zéro outil MCP** et sous le budget isolé `kex-shadow`, sans bloquer ni facturer le locataire principal.
4. **Paliers `CapabilityTier` (`SMALL_LOCAL`, `MID`, `FRONTIER`)** : chaque endpoint peut déclarer son palier dans `kex.models.endpoints.<nom>.capabilities.tier` (défaut : `MID`). `LongTermMemoryService` et `AgentService` adaptent automatiquement le budget du contexte durable au palier résolu :

| Palier | Résumés max | Compétences de domaine max | Caractères / compétence | Plafond total / charte | Effet recherché |
|---|---:|---:|---:|---:|---|
| **`SMALL_LOCAL`** | `2` | `3` | `1 500` | `8 000` / `4 000` | Éviter la dilution d’attention et accélérer le pré-remplissage CPU sur un petit modèle local quantifié |
| **`MID`** | `5` | `5` | `3 000` | `16 000` / `8 000` | Chemin équilibré historique (rétrocompatibilité stricte) |
| **`FRONTIER`** | `5` | `5` | `3 000` | `16 000` / `8 000` | Mêmes plafonds que `MID` à ce stade (`includeNegativeWarnings=true`) ; étiquette prête pour une différenciation ultérieure mesurée |

### Comment l’utiliser & l’observer

- **Console** : **Paramètres → Modèle & routage** (`llm.js`) affiche les routes actives, l’état des disjoncteurs, les comparaisons Shadow Mode A et désormais la pastille **`Palier <TIER>`** (avec ses plafonds lisibles au clavier via `aria-describedby`).
- **API** : `GET /api/agent/llm` expose `routing.endpoints[].tier`.
- **Métriques** : `kex_model_calls_total{endpoint,task,outcome}`, `kex_model_shadow_total{endpoint,task,outcome}`.

### Pourquoi cela améliore la performance — et ses limites

- **Gain** : affecter un modèle rapide/économique aux tâches `TRIAGE` ou `SUMMARIZATION` et réserver un modèle fort à `REASONING` réduit coût moyen et latence *sans* exposer un modèle sans *tool calling* à un diagnostic MCP. Sur CPU local, `SMALL_LOCAL` réduit le volume de pré-remplissage avant même le premier jeton généré.
- **Limite** : le bénéfice réel sur vos prompts doit être validé par Shadow Mode A et vos évaluations ([`AGENT-EVALUATIONS.md`](AGENT-EVALUATIONS.md)) ; le routage ne compense jamais une route mal configurée ou des délais cumulés supérieurs à `kex.agent.request-timeout`.

---

## 3. Harnais de contexte long, économie de jetons et garde-fous d’exécution

Le harnais regroupe sept mécanismes indépendants — presque tous **désactivés par défaut** pour éviter toute surprise — qui réduisent la taille du prompt et fiabilisent les boucles d’outils longues :

### 3.1 Résultats paginés hors contexte (`kex.agent.harness.results.enabled`)
Un résultat volumineux est masqué (*scrubbing*), stocké (JSON privé ou table PostgreSQL `kex_tool_result` sous `shared-memory`), et remplacé dans le prompt par un aperçu **tête + queue** (`ToolResultPreview.bound`), son SHA-256 et une référence UUID relisible via `read_tool_result(id, offset, limit)`.
- **Performance** : évite de payer plusieurs fois 50 000 caractères de JSON brut dans l’historique à chaque tour suivant.
- **Sécurité** : la relecture revérifie locataire, rôle, expiration, allowlist et présence actuelle de l’outil.

### 3.2 Déduplication de session `--delta` (`kex.agent.harness.delta.enabled`)
Inspirée de Locira, `SessionDeltaTracker` conserve par session (clé isolée par locataire et rôles, cache LRU borné à `max-sessions: 512`) l’empreinte **SHA-256** de chaque bloc durable déjà transmis au modèle (charte, résumés vérifiés, compétences).
- Au tour initial (ou dès que le contenu change), le bloc complet est injecté.
- Aux tours suivants d’une même session, si l’empreinte est identique, le bloc est remplacé par une **référence compacte** relisible à la demande par le modèle via `read_delivered_context`.
- Dès que `ContextCompactor` compacte l’historique (ou qu’une conversation est purgée/effacée), `tracker.clear(scope)` réinitialise l’état : le tour suivant réinjecte automatiquement les blocs complets pour éviter qu’un bloc ne disparaisse à la fois de l’historique compacté et du prompt courant.
- **Performance mesurée (banc déterministe `BenchLociraImprovementsTest`)** : **> 60 % d’économie de caractères** sur un dialogue de 6 tours comportant 4 résumés vérifiés, 1 compétence invariante et 4 compétences de domaine, avec réinjection intégrale garantie après compaction.
- **Observabilité & UI** : `whoami.features.delta`, pastille dans **Agent & MCP → Performances**, et compteurs Micrometer `kex.harness.delta.blocks{outcome=delivered|omitted}`, `kex.harness.delta.chars.saved`, `kex.harness.delta.clears`.
- **Limite** : sur une conversation à un seul tour, `--delta` n’économise rien (il y a même un coût nul de calcul SHA-256 négligeable). Sur un modèle qui ne rappelle pas `read_delivered_context` lorsque nécessaire après un très long échange, vérifier la qualité en évaluation réelle.

### 3.3 Compaction du contexte (`kex.agent.harness.compaction.enabled`)
Quand l’estimation conservative (octets UTF-8 messages + contrats d’outils + schéma de sortie + réservation de sortie) dépasse `trigger-fraction` (défaut `0.75`) de `context-tokens` (défaut `64 000`), `ContextCompactor` résume les anciens messages via le même chemin modèle budgété (sans outils) et garde intacts les `keep-recent-messages` (défaut `6`) derniers messages.
- **Fiabilité** : le résumé est balisé `UNVERIFIED` (jamais élevé au rang d’instruction système), le préfixe est comparé avant remplacement (anti-résurrection après purge concurrente) et `SessionDeltaTracker` est vidé aussitôt.

### 3.4 Sélection & découverte progressive d’outils (`selection-enabled` / `discovery.enabled`)
- **Sélection lexicale** : réduit le nombre de schémas MCP envoyés au modèle (`max-selected-tools`), triés par nom pour préserver le cache de préfixe du fournisseur. Sur modèle local CPU (21 schémas MCP), [`build.cjs` / retour terrain](MODEL-ROUTING-ROADMAP.md) observe ~2 800 jetons au lieu de ~8 000 avec 8 outils sélectionnés.
- **Découverte progressive** : `discover_tools` et `invoke_discovered_tool` permettent d’accéder à la demande à d’autres outils *déjà autorisés* sans jamais élargir les permissions.

### 3.5 Cache exact des lectures d’outils (`kex.agent.tools.read-cache.enabled`)
`ToolReadCache` met en cache **exact** (clé = outil + arguments normalisés sur l’ordre des clés, jamais sémantique pour ne pas confondre deux topics proches) uniquement les outils explicitement nommés avec un TTL positif.
- Refuse automatiquement tout outil mutant (`readOnlyHint: false` ou `destructiveHint: true`) et invalide le cache de la connexion lorsqu’un outil absent de la table ou mutant est appelé.
- Ajoute `cached="true" age-seconds="…"` dans l’enveloppe `<tool_result>`.
- Contourne le cache pour les cycles de supervision, les automatisations et tout message exprimant un besoin d’état frais (« je viens de créer », « maintenant », « again »…).

### 3.6 Diagnostics isolés (`kex.agent.harness.delegation.enabled`)
`delegate_diagnostic` confie une sous-question en lecture seule à un `ChatClient` neuf, **sans historique parent ni advisor de mémoire**, sur l’intersection stricte des outils du spécialiste, des droits de l’appelant et des règles `read-only`. Évite la contamination du fil principal par des lectures exploratoires verbeuses.

### 3.7 Garde-fous pré-clôture (`CompletionGate` & `ToolBudgetReminder`)
- **`ToolBudgetReminder`** (`budget-reminder.enabled`, `trigger-fraction=0.8`) : émet une notice unique à 80 % de `maxToolCalls` pour pousser le modèle à synthétiser au lieu de boucler jusqu’à la coupure sèche.
- **`CompletionGate`** (`completion-gate.enabled`, `max-rejections=1`) : intercepte au plus une fois (anti-deadlock) une réponse qui omet l’échec du dernier outil appelé ou cite des chiffres sans aucun appel d’outil alors que des outils en lecture sont disponibles.

![Déduplication de session --delta et paliers CapabilityTier](images/delta-et-capability-tier.png)

![Parcours gouverné d’un appel d’outil en six garde-fous](images/parcours-gouverne-outils.png)

Pour la configuration complète de ces sept briques, voir [`HARNESS-CONTEXT.md`](HARNESS-CONTEXT.md).

---

## 4. Mémoire en quatre couches, bi-temporalité et rappel hybride 5 canaux

Le piège classique des systèmes « à mémoire » est de tout verser dans un même index vectoriel : un fait périmé, une hypothèse non vérifiée et un runbook validé par un humain se retrouvent alors sur le même plan. Argos Supervisor sépare **quatre couches** avec des règles d’écriture, de masquage et de preuve distinctes :

| Couche | Qui écrit ? | Validation | Usage |
|---|---|---|---|
| **Mémoire de faits** (`MemoryService`) | Le modèle (`remember_fact`) | Aucune (modifiable/supprimable par opérateur) | Préférences, règles locales, contexte durable |
| **Résumés durables** (`LongTermMemoryService`) | Le harnais (tâches vérifiées) | `UNVERIFIED` → `VERIFIED` / `CONTRADICTED` | Trace factuelle d’exécutions réussies et vérifiées |
| **Mémoire épisodique / procédurale / sémantique** (`investigation`) | Le moteur à la clôture `CLOSED` uniquement | Confirmation humaine ou vérification | Incidents résolus passés, runbooks validés, topologie déclarée + observée |
| **Base de connaissance RAG** (`KnowledgeService`) | Opérateur / `ADMIN` (`POST /api/agent/knowledge`) | Droits `readRole`, environnement, fraîcheur `max-age` | Runbooks documentaires, conventions, preuves datées |

### 4.1 Masquage systématique avant persistance
Avant d’écrire un fait mémoire, un résumé ou un document de connaissance, `ToolOutputScrubber` masque secrets et données personnelles — y compris les paramètres sensibles dans les URL (`url_query_secret`) et de manière récursive dans les paramètres structurés — **même si le masquage des sorties d’outils est désactivé**. La coupure de longueur (`maxContentLength`) intervient *après* le masquage pour ne jamais laisser un fragment de secret non reconnu.

### 4.2 Mémoire bi-temporelle, conflits et lectures historiques `?asOf=`
Inspirée de la gestion bi-temporelle de Locira :
- La migration Flyway `V22__memory_bitemporal.sql` ajoute la colonne `superseded_at` sur les faits mémoire (supportée sur les trois dépôts `InMemory`, `File` et `Jdbc`).
- Lors d’un appel à `remember_fact`, **`OperationalBeliefExtractor.detectConflicts`** compare la nouvelle entrée aux faits actifs du même locataire : si une même clé normalisée change de valeur sans `replaces`, le service avertit explicitement le modèle pour éviter que deux faits contradictoires coexistent en silence.
- Les lectures historiques **`asOf`** (`MemoryTools.recall_facts(asOf=…)`, `GET /api/agent/memory?asOf=…`, `GET /api/agent/knowledge?asOf=…`) restituent exactement l’état actif à une date passée (les dates futures sont refusées en HTTP `400`).
- **Console** : dans **Connaissance**, les panneaux **Mémoire long-terme** et **Base de connaissance** offrent les raccourcis `Maintenant`, `-24 h`, `-7 j`, un sélecteur `datetime-local`, un bandeau `role="status"` « lecture seule » (boutons `Oublier` / `Retirer` masqués dans le passé) et un filtre texte instantané `<search>`.

![Quatre couches mémoire, masquage pré-persistance et chronologie bi-temporelle](images/memoire-4-couches-bitemporelle.png)

### 4.3 Rappel hybride 5 canaux (RRF pondéré + `QueryIntentRouter` + `TopologyGraph`)
La recherche lexicale pure échoue sur les incidents à **vocabulaire décalé** : un symptôme `ConsumerStalled` sur `order-processor` ne partage parfois aucun mot avec l’incident résolu `PostgresLockContention` sur la base amont `pg-orders-prod`.

Le rappel épisodique hybride (`EpisodicMemory.searchHybrid`) combine **5 canaux** :
1. **`LEXICAL`** : même nom d’alerte + recouvrement de mots sur symptômes, cause racine et résolution.
2. **`VECTOR`** *(optionnel)* : similarité cosinus via `ObjectProvider<EmbeddingModel>` (cache borné à 512 vecteurs, purgé sur `forget`/`purge`). En cas de panne du fournisseur d’embeddings, le canal **dégrade silencieusement vers les 4 canaux déterministes** et incrémente `kex.recall.vector.fallback`.
3. **`TOPOLOGY`** : périmètre direct + **voisinage BFS 1–2 sauts** dans `TopologyGraph.neighbourhood(seeds, 2)` (services, topics Kafka, groupes de consommateurs, dépendances).
4. **`TEMPORAL`** : décroissance exponentielle selon l’âge de clôture (`exp(-ageDays / 30)`).
5. **`GUARDRAIL`** : bonus pour les incidents disposant d’un runbook validé par un humain.

Avant fusion, **`QueryIntentRouter`** classe la requête en `< 1 ms` (lexical déterministe, zéro appel LLM) dans 5 intentions (`EXACT_IDENTIFIER`, `HOW_TO_RUNBOOK`, `INCIDENT_DIAGNOSIS`, `WHY_HISTORY`, `BROAD_RECALL`) pour pondérer les canaux. Par exemple, `BROAD_RECALL` renforce `VECTOR` (`1,35`), `INCIDENT_DIAGNOSIS` renforce `TOPOLOGY` (`1,35`), et `EXACT_IDENTIFIER` renforce `LEXICAL` (`1,45`).

**`HybridRecallFusion`** applique ensuite :
- **Weighted RRF** ($K = 60$) : agrège des scores d’échelles incomparables à partir des rangs plutôt que des valeurs brutes.
- **Propagation** (`beta = 0,15`, prête dans la classe mais appelée aujourd’hui avec `List.of()` dans `EpisodicMemory.searchHybrid`) et **bonus de convergence** (`alpha = 0,25`) lorsqu’un même incident ressort sur plusieurs canaux indépendants.
- **Explicabilité** : chaque résultat expose la liste individuelle de ses raisons (`même alerte`, `voisin topologique (1 saut(s))`, `proximité vectorielle`, `runbook validé`, `convergence N canaux`), affichées sous forme de **puces typées** dans **Connaissance → Incidents similaires**.

![Rappel hybride RRF à 5 canaux et dégradation gracieuse](images/rappel-hybride-rrf-5-canaux.png)

**Performance mesurée (`BenchLociraImprovementsTest`)** : sur des requêtes à vocabulaire décalé (alerte aval sans mot commun, requête sémantique ouverte, contention transactionnelle), le rappel hybride 5 canaux atteint **Recall@1 = 1,0 et MRR = 1,0**, strictement supérieur à la recherche lexicale historique. En parallèle, `ProceduralMemory.search` exploite désormais les `triggers()` de `LearningEntry` pour mieux retrouver les runbooks validés.

> **Rappel de gouvernance.** Un souvenir retrouvé — même avec convergence sur 4 canaux — reste marqué `documentary: true` : il oriente la collecte de preuves, il ne permet *jamais* de conclure seul (`BenchMemoryServedByHarnessTest`).

---

## 5. Compétences gouvernées, rejeu contrastif, `ProbeContract` et porte SIM

Une compétence est une procédure réutilisable (`INVARIANT` ou `DOMAIN`). Son cycle de vie interdit toute auto-promotion : `PENDING` → `APPROVED` / `REJECTED` → `RETIRED`. Un texte déjà rejeté ou retiré ne peut pas être reproposé à l’identique (`SkillAlreadyJudgedException`).

Trois couches de qualification aident l’administrateur à trancher **sur des faits mesurés**, sans jamais inventer de score LLM :

1. **Rejeu contrastif & revue à l’aveugle** (`SkillProbeService`, `skills.js`) : exécute `N` passes (1 à 3) *en parallèle* avec et sans la compétence candidate pour lire le même état du cluster. Les réponses sont présentées en A/B tirées au sort pour écarter le biais de confirmation. La provenance `SkillProbe.Provenance` enregistre `(provider, model, rootCause, predictedEffects)`.
2. **Contrats déterministes `ProbeContract`** : champ optionnel dans le dialogue **Rejouer** (ou champ `contract` sur `POST /api/agent/skills/{id}/probe`). Seules des clauses objectivement vérifiables sont évaluées :
   - `contains:<sous-chaîne>` / `not_contains:<sous-chaîne>`
   - `regex:<motif>` *(protégé anti-ReDoS)*
   - `json_keys:<clé1,clé2>`
   - `manual:<texte>` *(explicitement laissé à l’appréciation humaine)*
   Le résumé (`ProbeContract.RunSummary`) apparaît directement sur la carte (`Amélioration stable`, `Régression stable`, `Mesuré`, compteurs référence vs candidate).
3. **Diagnostic consultatif pré-approbation (`SkillPromotionDiagnostics` / `PromotionGate`)** : accessible via **Diagnostic porte SIM** (`GET /api/agent/skills/{id}/promotion-check`, `ADMIN`), il évalue les **5 invariants anti-régression** inspirés de Locira CRSI :
   1. Gain cible mesuré > `minTargetGain` (`0.01`).
   2. Au moins une prédiction déclarée avant test est réalisée (anti-coïncidence).
   3. Non-régression sur le jeu *held-out* (`<= maxHeldoutDrop`).
   4. Budget de latence `p95` respecté.
   5. Confirmation multi-passes (`>= confirmPasses`, défaut `2`).
   Il classe aussi la cause d’échec (`FailureClass` : `STALE_CONTRADICTION`, `INTERFACE_CONTRACT`, `COMPLETION_GATE`, `POLICY_CEILING`, `RETRIEVAL_MISS`, `CONTEXT_DILUTION`, `UNKNOWN`) pour éviter d’empiler des correctifs de harnais face à un vrai plafond de modèle (`POLICY_CEILING`).

> **Invariants intouchables.** `SkillPromotionDiagnostics` retourne toujours `advisoryOnly: true` : seul un `ADMIN` humain approuve ou rejette.

---

## 6. Consolidation mémoire gouvernée

À mesure que les faits, compétences et incidents s’accumulent, la mémoire se dégrade par redondance, ancres obsolètes et contradictions. `MemoryConsolidationService` (exposé par `MemoryConsolidationController` sous `/api/agent/skills/consolidation`, rôle `ADMIN`) exécute **à la demande** — jamais par `@Scheduled` nu, jamais en mutant une compétence `APPROVED` — **quatre passes déterministes** :

| Passe | Critère déterministe | Action guidée dans la console |
|---|---|---|
| **Quasi-doublons** | Similarité Jaccard `>= 0,70` entre deux compétences approuvées de titres différents | Déplier la comparaison + `Retirer la moins lue` (confirmation et motif obligatoires) |
| **Ancres MCP obsolètes** | Outil `kex_*` / `kafka_*` cité dans une compétence approuvée mais absent du `McpToolCatalog` | Lien `Inspecter MCP` (`#/integrations`) + bouton `Retirer` |
| **Grappes récurrentes sans runbook** | `>= 3` incidents `CLOSED` répartis sur `>= 2` investigations distinctes pour une même alerte sans runbook | `Créer brouillon PENDING` (`POST /api/agent/skills/consolidation/draft-runbook`, audité) |
| **Conflits actifs** | Contradiction détectée entre faits actifs par `OperationalBeliefExtractor.detectViewConflicts` | Lien `Voir dans Mémoire` (`#/knowledge?memoryFilter=<clé>`) |

![Consolidation gouvernée en 4 passes, ProbeContract et porte SIM à 5 invariants](images/gouvernance-skills-sim-consolidation.png)

L’onglet **Gouvernance** porte une pastille de comptage (`#governance-pending-badge`) du nombre de compétences `PENDING` en attente, et restaure automatiquement le focus clavier sur la carte suivante (ou le titre de section) après approbation, rejet ou création de brouillon.

---

## 7. Supervision, échelle N0–N3, tâches durables et investigations

```mermaid
flowchart LR
    A["Anomalie sourcée<br/>(outil MCP réussi)"] --> P["Politique & risque N0–N3<br/>(arguments libres -> SUPERVISED)"]
    P -->|"N3 / FORBIDDEN"| B["BLOCKED<br/>(recommandation seule)"]
    P -->|"N2 / confiance basse"| H["PENDING_APPROVAL<br/>(décision humaine)"]
    P -->|"N0–N1 & confiance >= seuil"| E["Exécution"]
    H -->|"Approuvé"| E
    E --> V["Vérification post-action<br/>VERIFIED · FAILED · UNVERIFIED"]
```

- **Cycle de supervision** : garde-fous → relevé → tri des preuves (une lecture partielle `coverage` ne vaut jamais `OK`) → états des processus (contexte métier déclaré : criticité, échéance, impact) → décision (autonomie par capacité, le mode ne peut que restreindre, le plancher propre à une capacité ne peut que relever le global `0.85`) → audit. En multi-instance, la planification exige un verrou distribué PostgreSQL (`shared-memory`).
- **Échelle de risque N0–N3** : affichée à côté de chaque capacité et décision ; une capacité non déclarée est interdite.
- **Vérification post-action** : sans vérificateur lié, une action reste `EXECUTED_UNVERIFIED` ; voir [`ACTION-VERIFICATION.md`](ACTION-VERIFICATION.md).
- **Tâches durables** (`kex.agent.tasks.enabled`) : plan → approbation → exécution → vérification mesurée. Les résumés vérifiés nourrissent automatiquement `LongTermMemoryService` et proposent une compétence `PENDING`. Voir [`DURABLE-TASKS.md`](DURABLE-TASKS.md).
- **Investigations** (`kex.agent.investigation.enabled`) : machine à états traçable, score d’hypothèse calculé par le harnais (jamais auto-déclaré par le modèle), preuves comptées ou écartées avec motif, et banc d’évaluation `BENCH-SCN-001`.
- **Assistant Flink SQL gouverné** (`POST /api/agent/kafka/sql/assist`) : rédaction via le profil `SQL` (zéro outil exposé au modèle) suivie d’une boucle déterministe de validation MCP en lecture seule (`VALIDATE`/`EXPLAIN`, au plus 2 corrections). Jamais exécuté automatiquement.
- **Prévisions TimesFM & réconciliation ARGOS** : lecture des prévisions d’Argos Explorer avec comparaison aux méthodes naïves ([`FORECAST-STACK.md`](FORECAST-STACK.md)), réception des manifestes de supervision (`V19`–`V21`), instantanés d’architecture et contrôle de dérive en lecture seule.

---

## 8. Supervision applicative AMIS v3.0 (multi-Prometheus, Alertmanager, DSL sûr et performances)

### Pourquoi AMIS complète la supervision MCP

La supervision Kafka via Argos Explorer couvre l'état des flux métier, mais une production moderne génère aussi des alertes **Prometheus / Alertmanager** et des webhooks applicatifs hétérogènes répartis sur plusieurs environnements et locataires. Consommer uniquement des webhooks fait perdre les alertes durant une coupure réseau ; n'interroger Prometheus qu'en Pull fait perdre les silences, inhibitions et temps réel Alertmanager. **AMIS v3.0** (`kex.agent.amis.enabled=true`, spécification [`ARGOS-SUPERVISION-AMIS.md`](ARGOS-SUPERVISION-AMIS.md)) combine les deux modèles sans compromettre l'isolation ni la sûreté :

```mermaid
flowchart LR
    AM["Alertmanager / Webhooks<br/>(Bearer · HMAC-SHA256)"] -->|"202 Accepted"| ING["WebhookIngestionService<br/>+ ParserRegistry / DSL RE2/J"]
    PR["Multi-Prometheus<br/>(Pull + PromqlGuard)"] -->|"CircuitBreaker + Bulkhead"| REC["PushPullReconciler<br/>(CycleLock)"]
    ING --> LIFE["AlertLifecycleService<br/>(256 stripes · anti-désordre)"]
    REC --> LIFE
    LIFE --> OUT["AmisOutboxService<br/>(16 shards · baux)"]
    OUT --> BRIDGE["AmisAlertIntakeBridge<br/>(filtre SILENCED/REPLAY)"]
    BRIDGE --> SUP["Argos Supervisor<br/>AlertIntake / Investigations"]
    ING -.->|"Format inconnu"| Q["Quarantaine & Replay<br/>+ Proposition DRAFT"]
```

### Ce qui est garanti par construction

1. **Sécurité & isolement multi-tenant** : endpoints webhook opaques (128 bits d'entropie), rotation double-clé sans coupure (`AmisSecretStore`), anti-rejeu HMAC-SHA256, protection SSRF + `Redirect.NEVER` (`AmisEndpointValidator`), `PromqlGuard` (réécriture AST + injection obligatoire des `enforced_label_matchers`), et 6 rôles RBAC cloisonnés (`RAW_PAYLOAD_READER` seul pour les corps bruts, `PARSER_ADMIN` avec principe des quatre yeux).
2. **DSL déclaratif immunisé contre ReDoS & proposition assistée `DRAFT`** : `DeclarativeParserDsl` interdit toute exécution de code (JSON Pointer RFC 6901 + liste blanche de transformations + regex sur **RE2/J** en temps linéaire). Pour les formats inconnus regroupés par `structure_hash`, `AmisUnknownFormatProposer` (`POST /api/v1/monitoring/formats/unknown/{hash}/propose-mapping`) prépare un échantillon anonymisé encadré `<tool_result trust="untrusted">` et crée un parseur **strictement en `DRAFT`** (passage `TESTED → SHADOW → ACTIVE` par un second administrateur obligatoire).
3. **Cohérence Push/Pull & intégration Supervisor** : `AlertLifecycleService` maintient une séquence `instanceSeq` monotone, ignore tout `firing` retardé sur une alerte déjà résolue, et bascule les alertes expirées en `STALE`/`UNKNOWN` (jamais `RESOLVED`). `AmisAlertIntakeBridge` applique `ConsumerSequenceGuard` et n'ouvre **jamais** d'investigation pour une alerte `SILENCED`, `INHIBITED` ou `REPLAY` ; `AmisPrometheusClientAdapter` raccorde `RequirementService` au multi-Prometheus en gardant `NaN`/vide distinct de `0`.
4. **Optimisations de performance backend (D1–D4) et frontend** :
   - **D1 — Cache DSL compilé** (`DeclarativeParserService`) : zéro recompilation JSON Pointer / RE2/J sur le chemin chaud d'ingestion (`(id, updatedAt)`).
   - **D2 — Agrégats SQL & lectures groupées** (`AmisStore` / `JdbcAmisStore`) : `LEFT JOIN` + `GROUP BY` sur la santé des sources, `COUNT(*)` sur la quarantaine/rejets et `WHERE raw_notification_id IN (...)` suppriment les requêtes N+1 et la désérialisation de 2 000 JSON par appel `/health`.
   - **D3 — Concurrence fine** : 256 verrous à bandes (`ReentrantLock`) par `(tenantId, canonicalKey)` dans `AlertLifecycleService` et `ReentrantReadWriteLock` dans `AmisSecretStore` suppriment la contention inter-locataires.
   - **D4 — Évaluation ENF parallèle** (`AmisRequirementFacade`) : exécution sur Virtual Threads Java 21 bornée par un sémaphore (`4`) aligné sur le bulkhead par source, en préservant l'ordre d'entrée.
   - **Frontend (`amis.js` / `amis-model.js`)** : chargement paresseux (`import('./amis.js')`, zéro octet chargé tant que l'onglet n'est pas ouvert), annulation `AbortController` au changement de vue/onglet et pause du rafraîchissement au survol/focus.

---

## 9. Interopérabilité (MCP 2025 / 2026-07-28, A2A v1.0.1) et sécurité

- **MCP client & serveur** : transports `stdio`, `SSE` et `streamable-HTTP`, époques 2025-11-25 et 2026-07-28 (`protocol: MODERN`), inventaire dynamique chiffré (`mcp-servers.enc`), disjoncteur isolé par connexion (`mcp-tool-<connexion>`), import de compétences MCP vérifié par SHA-256, et exposition d’Argos Supervisor en serveur MCP en lecture seule. Voir [`MCP.md`](MCP.md).
- **A2A v1.0.1** : registre d’agents (`découverte ≠ approbation`), garde SSRF et anti-boucle (`max-depth=1`), serveur strictement lecture seule, délégations durables idempotentes et missions multi-agents (MCP + A2A) à verdict honnête (`COMPLETE`, `PARTIAL`, `NEEDS_INPUT`, `FAILED`, `UNKNOWN`). Voir [`A2A-ROADMAP.md`](A2A-ROADMAP.md).
- **Sécurité par défaut** : clés API nommées / OIDC JWT, isolation stricte par locataire (`ActorIdentity`), enveloppe `<tool_result trust="untrusted">`, `ToolOutputScrubber` (y compris URL sensibles), CSP stricte sur la console (zéro script ni style en ligne), audit chaîné par empreintes sous PostgreSQL (`V11__audit_chain` et `V23__amis_core`).

---

## 10. Matrice « Caractéristique → Effet sur la performance → Limite »

| Caractéristique | Ce qui s’améliore | Preuve disponible | Limite / compromis à connaître |
|---|---|---|---|
| **Routage multi-modèle + `CapabilityTier`** | Coût et latence (modèles légers sur tâches simples, contexte compact sur `SMALL_LOCAL`) | Garanti par construction + testé (`BenchLociraImprovementsTest`) ; gain financier à mesurer en Shadow Mode A | Délais cumulés de repli à garder sous `request-timeout` |
| **Déduplication `--delta`** | Volume de contexte durable sur conversations multi-tours | **> 60 % de caractères économisés** sur 6 tours (`BenchLociraImprovementsTest`) | Gain nul sur 1 tour ; dépend du modèle pour rappeler `read_delivered_context` après de longs échanges |
| **Résultats paginés hors contexte** | Coût cumulé et lisibilité des boucles d’outils verbeuses | Garanti par construction (`StoredToolResultsTest`) | Ajoute un aller-retour d’outil quand le modèle a besoin de pages suivantes |
| **Compaction avec garde de préfixe** | Survie des longues sessions sous plafond de fenêtre | Garanti par construction (`ContextCompactorTest`) | Coût d’un appel LLM de résumé ; fidélité dépendante du modèle (`UNVERIFIED`) |
| **Sélection lexicale d’outils** | Pré-remplissage réduit et cache de préfixe préservé | ~2 800 vs ~8 000 jetons observés sur 21 schémas MCP locaux | Lexicale uniquement (synonymes explicites dans `keywords`) |
| **Cache exact `ToolReadCache`** | Latence et charge MCP sur lectures répétées | Garanti par construction ; mesuré par `kex_agent_tool_read_cache_total` | Local à l’instance ; jamais sémantique ; uniquement pour outils nommés à TTL > 0 |
| **Rappel hybride RRF 5 canaux** | Précision/rappel sur incidents à vocabulaire décalé | **Recall@1 = 1,0, MRR = 1,0** vs lexical seul (`BenchLociraImprovementsTest`) | Canal `VECTOR` exige un `EmbeddingModel` (sinon repli 4 canaux) |
| **Mémoire bi-temporelle (`asOf` + conflits)** | Exactitude temporelle et auditabilité des corrections | Garanti par construction + `V22__memory_bitemporal` | Extraction heuristique des paires clé/valeur ; l’opérateur reste juge |
| **`ProbeContract` + `PromotionGate` (5 invariants)** | Réduction des régressions silencieuses lors des changements de skills/modèles | Garanti par construction (`SkillPromotionDiagnosticsTest`) | Consultatif uniquement ; le rejeu consomme `2 × N` appels LLM |
| **Consolidation mémoire gouvernée** | Hygiène long terme (doublons, ancres mortes, runbooks manquants, conflits) | Garanti par construction (`MemoryConsolidationServiceTest`) | À la demande (`ADMIN`) ; aucun nettoyage automatique sans validation |
| **`CompletionGate` & `ToolBudgetReminder`** | Réduction des clôtures prématurées / chiffres non sourçés | Garanti par construction | Au plus `max-rejections` (1) relance ; coût d’un tour supplémentaire si déclenché |
| **Masquage avant persistance** | Réduction durable du risque de fuite de secrets/PII | Garanti par construction (`ToolOutputScrubber`) | Expressions régulières déterministes : un secret non structuré inhabituel peut échapper |
| **AMIS v3.0 — Cache DSL + Agrégats SQL + Verrous à bandes + Virtual Threads (D1–D4)** | Débit d'ingestion webhook, latence `/health` et `/notifications`, évaluation ENF en lot sans contention inter-locataires | Vérifié par tests unitaires, concurrence & JDBC H2 (`AmisLot5AndPerformanceTest`, `JdbcAmisStoreTest`) | Cache DSL local à chaque réplique (invalidé par `updatedAt` en base) ; concurrence ENF bornée à 4 par lot |
| **AMIS v3.0 — Console lazy-loaded & `AbortController`** | Temps de chargement initial nul hors vue AMIS et absence de courses réseau au changement d'onglet | Vérifié par `ConsoleTest` et `src/test/frontend/amis-model.mjs` | Nécessite le chargement à la demande du module ES au premier clic sur *Supervision AMIS* |

---

## 11. Profils d’activation progressifs et diagnostic par métriques

### Cinq profils prêts à l’emploi

1. **Démarrage minimal (défaut)** : zéro base de données, mémoire en fichiers, supervision à la demande, fonctions avancées éteintes (`404` propre). Idéal pour découvrir la console et valider la connectivité MCP.
2. **Équipe / qualité** : activer `kex.agent.tools.selection-enabled=true`, `kex.agent.harness.results.enabled=true`, `kex.agent.harness.delta.enabled=true`, `kex.agent.tools.read-cache.enabled=true` (TTL explicites par outil en lecture seule) et définir une charte dans **Gouvernance**.
3. **Production multi-instance** : activer le profil `shared-memory` (PostgreSQL + Flyway `V1`–`V24`), `kex.agent.supervision.schedule.enabled=true` (verrou distribué `JdbcCycleLock`), `kex.agent.investigation.enabled=true`, authentification OIDC, budgets journaliers et alertes Prometheus ([`OBSERVABILITE.md`](OBSERVABILITE.md)).
4. **Petit modèle local (ex. CPU / Ollama / llama-server)** : déclarer `capabilities.tier: SMALL_LOCAL`, activer `selection-enabled=true` (ex. 8 outils max), `delta.enabled=true`, `completion-gate.enabled=true`, désactiver le *thinking* dans le gabarit si nécessaire et aligner les trois délais emboîtés.
5. **Supervision applicative multi-Prometheus (AMIS v3.0)** : activer `kex.agent.amis.enabled=true` (avec `shared-memory` en multi-instance), attribuer les 6 rôles RBAC dédiés (`MONITORING_*`, `PARSER_ADMIN`, `RAW_PAYLOAD_READER`), déclarer les hôtes Prometheus privés autorisés (`allowed-private-hosts`) et laisser `kex.agent.amis.intake.auto-run=false` jusqu'à validation en Shadow.

### Tableau de bord des métriques clés (à faible cardinalité)

| Domaine | Métriques Prometheus | Question à laquelle elle répond |
|---|---|---|
| **Économie `--delta`** | `kex_harness_delta_blocks_total{outcome}`, `kex_harness_delta_chars_saved_total`, `kex_harness_delta_clears_total` | Combien de caractères la déduplication économise-t-elle réellement ? La compaction vide-t-elle l’état trop souvent ? |
| **Bi-temporalité mémoire** | `kex_memory_bitemporal_conflicts_total`, `kex_memory_bitemporal_reads_total{mode}` | Les faits se contredisent-ils souvent ? Utilise-t-on les vues `as_of` ? |
| **Rappel hybride RRF** | `kex_recall_intent_total{intent}`, `kex_recall_channel_hits_total{channel}`, `kex_recall_vector_fallback_total` | Quels canaux portent réellement les rappels ? Le fournisseur d’embeddings tombe-t-il en repli ? |
| **Consolidation** | `kex_memory_consolidation_runs_total`, `kex_memory_consolidation_proposals_total{kind}`, `kex_memory_consolidation_drafts_total` | Quels défauts d’hygiène reviennent le plus souvent dans la bibliothèque ? |
| **Routage & cache** | `kex_model_calls_total{endpoint,task,outcome}`, `kex_model_shadow_total`, `kex_agent_tool_read_cache_total{tool,outcome}` | Les bascules ou disjoncteurs se déclenchent-ils ? Quel outil gagne à être mis en cache ? |
| **Supervision AMIS** | `argos_amis_source_health`, `argos_amis_payloads_quarantined_total`, `argos_amis_outbox_deliveries_total`, `argos_amis_reconciliation_mismatches_total` | Une source Prometheus est-elle en panne ? Des formats inconnus s'accumulent-ils ? L'outbox délivre-t-elle sans dead-letter ? |

Pour la liste exhaustive des métriques et seuils d’alerte, voir [`OBSERVABILITE.md`](OBSERVABILITE.md). Pour la référence complète des clés YAML, voir [`CONFIGURATION.md`](CONFIGURATION.md).
