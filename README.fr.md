<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="site/img/brand/supervisor-dark.svg">
  <img src="site/img/brand/supervisor.svg" alt="Argos Supervisor" width="96">
</picture>

# ARGOS Supervisor (`AS-SUP`)

### Monitor. Detect. Correlate. Act.

**Cessez de demander à l'IA de deviner. Donnez-lui de vrais outils, une autonomie gouvernée et des preuves vérifiables.**

[![CI](https://github.com/devdownin/Kex-anHarness/actions/workflows/ci.yml/badge.svg)](https://github.com/devdownin/Kex-anHarness/actions/workflows/ci.yml)
[![CodeQL](https://github.com/devdownin/Kex-anHarness/actions/workflows/codeql.yml/badge.svg)](https://github.com/devdownin/Kex-anHarness/actions/workflows/codeql.yml)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/devdownin/Kex-anHarness/badge)](https://scorecard.dev/viewer/?uri=github.com/devdownin/Kex-anHarness)
[![Java 21](https://img.shields.io/badge/Java-21-orange)](pom.xml)
[![Spring Boot 4.2.1](https://img.shields.io/badge/Spring_Boot-4.2.1-6DB33F?logo=springboot&logoColor=white)](pom.xml)
[![Spring AI 2.1.1](https://img.shields.io/badge/Spring_AI-2.1.1-6DB33F)](pom.xml)
[![MCP](https://img.shields.io/badge/MCP-stdio_·_SSE_·_streamable--HTTP-5A45FF)](docs/MCP.md)
[![A2A](https://img.shields.io/badge/A2A-v1.0.1_JSON--RPC_%2B_SSE-0EA5E9)](docs/A2A-ROADMAP.md)
[![Docker Hub](https://img.shields.io/docker/v/compagnonsdudev/kex-agent-ai?logo=docker&logoColor=white&label=Docker%20Hub&sort=semver)](https://hub.docker.com/r/compagnonsdudev/kex-agent-ai)
[![Licence : GPL v3](https://img.shields.io/badge/License-GPLv3-F38D18.svg)](LICENSE)

[Site web](https://devdownin.github.io/Kex-anHarness/) · [Présentation](#présentation-produit) · [Capacités clés](#capacités-clés) · [Intégration AMIS](#amis--monitoring-integration-service) · [Écosystème ARGOS](#écosystème-argos) · [Captures](#captures--démonstrations) · [Démarrage rapide](#démarrage-rapide) · [Feuille de route](#feuille-de-route) · [Documentation](#documentation) · [English](README.md)

</div>

---

> **Argos Supervisor** (code `AS-SUP`) est le nom produit de **Kex / Kex Agent AI** au sein de la [suite ARGOS](#écosystème-argos). Seul le nom affiché change : le dépôt `Kex-anHarness`, les images `compagnonsdudev/kex-agent-ai` et `ghcr.io/devdownin/kex-agent-ai`, les clés `kex.*` et les endpoints `/api/agent/*` conservent leurs identifiants techniques.

---

## Présentation produit

**ARGOS Supervisor (`AS-SUP`)** est le pilier de **supervision opérationnelle, de corrélation d'incidents et d'exécution IA gouvernée par des humains** de la suite **ARGOS**. Bâti sur **Java 21, Spring Boot 4.2.1, Spring AI 2.1.1, MCP, A2A v1.0.1 et A2UI 1.0**, il transforme les signaux bruts d'infrastructure et applicatifs en **diagnostics prouvés, enquêtes structurées et actions validées en sécurité**.

Argos Supervisor réunit quatre couches intégrées au sein d'un même runtime conçu pour la production :

1. **Supervision IA gouvernée & moteur d'enquêtes** — corrèle alertes, flux Kafka, métriques Prometheus, déploiements et dossiers d'architecture sans jamais inventer de chiffre ni franchir une barrière de validation humaine.
2. **Réconciliation conception-exécution ARGOS** — ingère les manifestes canoniques RFC 8785 d'**Argos Architect**, détecte les conflits d'architecture, génère les propositions de supervision et applique les métriques approuvées dans **Argos Explorer**.
3. **AMIS v3.0 (Monitoring Integration Service intégré)** — brique d'intégration technique opt-in multi-tenant connectant plusieurs serveurs Prometheus (Pull) et webhooks Alertmanager/génériques (Push), avec normalisation déclarative sûre en RE2/J.
4. **Centre d'opérations (`/`) & Espace utilisateur (`/app`)** — console web modulaire sans étape de build et APIs REST & A2A v1.0 alimentant **Argos Pocket** sur Android 15+.

---

## Le défi

Les plateformes distribuées en production font face à une surcharge opérationnelle croissante :

- **Bruit d'alertes sans contexte opérationnel.** Alertmanager, serveurs Prometheus multiples et webhooks tiers émettent des notifications fragmentées aux formats JSON hétérogènes, déconnectées des flux métier et des déploiements récents.
- **Dérive entre conception et supervision réelle.** Les contrats d'architecture évoluent plus vite que les alertes configurées à la main ; les angles morts ne sont découverts qu'après un incident.
- **Une IA non gouvernée est inacceptable en production.** Les chatbots génériques hallucinent des mesures, exposent des données sensibles ou proposent des écritures risquées sans piste d'audit, sans plan de retour arrière ni responsabilité humaine.

---

## Vision produit

**Philosophie ARGOS : Comprendre les systèmes. Anticiper les incidents. Maîtriser la complexité.**

ARGOS Supervisor applique des invariants opérationnels non négociables (documentés dans [`docs/PIEGES.md`](docs/PIEGES.md)) :

- **Honnêteté épistémique :** un état illisible vaut `UNKNOWN`, une mesure absente ne vaut jamais `0`, un relevé partiel ne prouve jamais une absence, et une anomalie sans outil cité n'est qu'une affirmation.
- **L'humain garde les commandes :** rien de ce qu'écrit un LLM n'atteint un outil d'écriture sans validation humaine. Les niveaux de risque (`N0`–`N3`) ne font que restreindre, et les actions `N3` restent définitivement interdites à l'agent même si elles étaient approuvées.
- **Gouvernance vérifiable :** chaque décision, proposition et promotion de parseur AMIS laisse un journal d'audit chaîné en SHA-256, avec séparation stricte des rôles (approbateur ≠ exécutant ; règle des quatre yeux).

---

## Capacités clés

### Supervision opérationnelle & autonomie gouvernée par des humains
- **Cycles de supervision & analyse en deux phases :** à la demande par défaut (toute exécution planifiée passe par `CycleLock` / `JdbcCycleLock`) ; découpage optionnel `DIAGNOSTIC` → `REASONING` ; autonomie et planchers de confiance par capacité ; simulateur pré-exécution (`ActionSimulator`) et vérification post-exécution (`ActionVerification`).
- **Risque N0–N3 & canaux de validation :** échelle stricte (`N0` lecture seule, `N1` faible risque réversible, `N2` validation humaine + rollback, `N3` interdit), approbations interactives depuis le Centre d'opérations, **Argos Pocket**, Slack (interactivité signée), Microsoft Teams, Email/Gmail et webhooks génériques ; retours structurés sur refus opérateur (`RejectionCategory`).
- **Tâches durables, mémoire bi-temporelle & compétences :** plans persistés multi-étapes, mémoire opérationnelle bi-temporelle avec rappel hybride RRF 5 canaux, déduplication delta par session, Agent Skills validés par des humains (`kex://skills`) et charte.

### Moteur d'enquêtes AIOps / SRE Évolution 3 (opt-in)
- **Machine à 14 états avec checkpoints (`InvestigationState`) :** `INGESTED → TRIAGED → HYPOTHESIZING → INVESTIGATING → EVALUATING → DIAGNOSED → (REMEDIATING | AWAITING_APPROVAL | CONFIRMING) → VERIFYING → CLOSED` (plus `VERIFICATION_FAILED`, `ESCALATED`, `CANCELLED`), persistée sur disque ou PostgreSQL avec budgets par tenant (appels, jetons, durée).
- **Hypothèses notées par le code :** `HypothesisEngine` calcule le score de confiance de façon déterministe à partir des sorties d'outils enregistrées (jamais auto-déclaré par le LLM) et vérifie la provenance de chaque preuve.
- **3 compartiments mémoire & corrélation :** `EpisodicMemory` (incidents `CLOSED` uniquement, nettoyés), `ProceduralMemory` (runbooks `APPROVED`), `SemanticMemory` (graphe topologique), corrélateur 1-saut `AlertCorrelator`, webhook Alertmanager v4 (`POST /api/agent/investigations/alerts`), corrélation déploiements/PR et pré-enquêtes proactives sur dépassements prévus TimesFM.

### Boucle de contrats conception-exécution ARGOS
- **Ingestion des manifestes & architecture attendue :** réception des manifestes RFC 8785 par API, événement Kafka `argos.manifests.published` et rattrapage depuis le dépôt (empreinte recalculée, jamais crue) ; instantanés du graphe attendu mettant en évidence les incompatibilités (`CONSUMER_WITHOUT_PRODUCER`, `SHARED_CONSUMER_GROUP`, etc.).
- **Propositions, synchronisation Explorer & ENF Prometheus :** une proposition par composant et par commit validée par un `ADMIN` ou le propriétaire déclaré (jamais l'exécutant), réconciliation idempotente vers **Argos Explorer** avec suivi de dérive, évaluation lecture seule du vocabulaire fermé Prometheus (10 métriques) et auto-métriques `kex_argos_*`.
- **Boucle de connaissance RAG :** recherches ciblées dans **Argos RAG** (`componentId`/`docType`), contrôle de fraîcheur documentaire `STALE`/`MISSING` et export `argos-rag-doc/v1` nettoyé des post-mortems `CLOSED` et runbooks `APPROVED`.

### Plateforme IA multi-protocoles (MCP, A2A v1.0.1, A2UI 1.0, routage multi-modèles)
- **Client MCP & serveur MCP gouverné :** connexions `stdio`, `SSE` et `streamable-HTTP` (MCP `2025-11-25` & `2026-07-28` sans état), configuration chiffrée AES, politique par outil, masquage PII/secrets `ToolOutputScrubber` et serveur MCP opt-in (`kex.mcp.server.enabled`).
- **Interopérabilité multi-agents A2A v1.0.1 :** registre client gouverné (approbation `ADMIN`, durci anti-SSRF), serveur A2A v1.0 lecture seule (`/.well-known/agent-card.json` + `/api/agent/a2a/v1` JSON-RPC 2.0 & SSE), délégations durables et orchestration de missions MCP+A2A séquentielles ou parallèles.
- **Vues déterministes A2UI 1.0 :** vues construites en code (jamais générées par le LLM) pour le lag consommateur, les traces, les dead-letters, les flux Kafka, les décisions, le croisement topologique et 11+ vues d'audit Argos Architect.
- **Routage multi-modèles (`RoutingChatModel`) :** fournisseurs directs (Anthropic, OpenAI, Google Gemini, Mistral AI, OpenRouter, Ollama/vLLM/`llama-server`), 8 profils de tâche (`CHAT`, `TRIAGE`, `DIAGNOSTIC`, `REASONING`, `CODING`, `SQL`, `EXTRACTION`, `SUMMARIZATION`), disjoncteurs par endpoint, Canary et Shadow Mode A asynchrone.

---

## AMIS — Monitoring Integration Service

**AMIS v3.0** (`src/main/java/com/kex/agent/amis/`, opt-in via `kex.agent.amis.enabled=false`) n'est **pas une application utilisateur distincte** — c'est un service d'intégration technique embarqué dans **Argos Supervisor** qui relie les briques de supervision externes à ARGOS :

- **Pull multi-Prometheus & `PromqlGuard` :** connexion à plusieurs serveurs Prometheus isolés par tenant avec protection SSRF, disjoncteurs et bulkheads Resilience4j par source, validation PromQL et injection obligatoire de `enforced_label_matchers`.
- **Push webhooks durci (`202 Accepted`) :** ingestion Alertmanager v4 et webhooks JSON génériques avec authentification Bearer/Basic ou HMAC-SHA256 anti-rejeu, rotation double clé, bornes taille/gzip/profondeur JSON, registre de rejets et conservation `SCRUBBED_BEFORE_STORE` (par défaut) ou `ENCRYPTED_RAW` AES-256.
- **Réconciliation Push/Pull & cycle de vie des alertes :** réconciliation sous `CycleLock` contre Prometheus et Alertmanager `/api/v2/alerts` (`SILENCED`/`INHIBITED`), suivi Watchdog/fraîcheur et cycle de vie monotone sur 256 verrous.
- **Normalisation sûre des formats inconnus (DSL RE2/J) :** regroupement par `StructureHash`, DSL déclaratif **RE2/J** (temps linéaire) + JSON Pointer RFC 6901 (`DRAFT → TESTED → SHADOW → ACTIVE → DEPRECATED → RETIRED`) avec règle des **quatre yeux** et rapports de divergence Shadow, plus un proposeur structurel déterministe en `DRAFT` (`deterministic-json-pointer-v1` sur échantillons nettoyés — sans appel LLM à ce stade).
- **Livraison fiable, replay & isolation :** outbox shardée sur 16 shards avec relais Kafka optionnel, replay borné en deux temps (`DRY_RUN`/`APPLY`), pont `AlertIntake` (ignorant `SILENCED`/`INHIBITED`/`REPLAY`), évaluation ENF par lot en Virtual Threads, **7 rôles RBAC AMIS isolés** (`MONITORING_VIEWER`, `MONITORING_OPERATOR`, `MONITORING_ADMIN`, `PARSER_ADMIN`, `RAW_PAYLOAD_READER`, `AUDITOR`, `MONITORING_SERVICE`), audit chaîné SHA-256, RLS PostgreSQL optionnel (`postgres-rls.sql`) et vue console 5 onglets chargée à la demande.

---

## Cas d'usage

- **Corréler des incidents multi-sources sans tempête d'alertes** — Ingérer Alertmanager et webhooks personnalisés via AMIS, dédupliquer et corréler les alertes à 1 saut, recouper Kafka via Argos Explorer et `DEX`/`POSTMORTEM` via Argos RAG, puis formuler une hypothèse causale prouvée.
- **Fermer l'écart entre conception et supervision** — Recevoir les manifestes signés d'Argos Architect, examiner les conflits d'architecture, valider les propositions de métriques avec séparation des rôles, les réconcilier vers Argos Explorer et suivre la dérive.
- **Gouverner les opérations assistées par IA sur poste et mobile** — Contrôler les actions `N2` en attente, les appels d'outils planifiés et les hypothèses d'enquête depuis le Centre d'opérations ou **Argos Pocket** (avec garde biométrique) en enregistrant des motifs structurés en cas de refus.
- **Orchestrer des missions d'ingénierie multi-outils** — Combiner Argos Explorer, Argos Architect, Argos RAG et des agents tiers A2A v1.0 au sein de workflows durables, budgétés et audités.

---

## Pourquoi ARGOS

ARGOS Supervisor ne remplace ni **Prometheus**, ni **Alertmanager**, ni **Grafana**, ni **ELK**. Il se place au-dessus comme **couche gouvernée de corrélation, de réconciliation de contrats et d'investigation**, reliant intention d'architecture (`AS-ARC`), observation temps réel (`AS-EXP`), connaissance opérationnelle (`AS-RAG`) et gouvernance mobile SRE (`AS-PKT`).

### Périmètre — Ce que fait et ne fait pas ARGOS Supervisor (`AS-SUP`)

| ARGOS Supervisor (`AS-SUP`) **fait** | ARGOS Supervisor (`AS-SUP`) **ne fait pas** |
|---|---|
| Corréler les alertes, conduire des enquêtes SRE à checkpoints, appliquer la gouvernance `N0`–`N3` et l'audit SHA-256 | Remplacer le stockage TSDB Prometheus, le routage Alertmanager ou les brokers Kafka |
| Réconcilier les manifestes d'Argos Architect, gouverner les propositions et pousser les métriques approuvées vers Argos Explorer | Faire de l'analyse statique AST de code source ou générer des DAT/DAA/DEX (rôle d'**Argos Architect**) |
| Intégrer plusieurs sources Prometheus et Alertmanager/webhooks via **AMIS v3.0** embarqué | Exécuter des requêtes Flink SQL directement sur les topics Kafka (délégué en lecture seule à **Argos Explorer**) |
| Exposer les APIs REST, MCP (opt-in) et A2A v1.0.1 pour le Centre d'opérations et **Argos Pocket** | Indexer des documents locaux ou fine-tuner des modèles QLoRA/DPO (rôle d'**Argos RAG**) |

---

## Écosystème ARGOS

Argos Supervisor est l'une des **six** applications de la [suite ARGOS](https://devdownin.github.io/Argos/), conçue pour vérifier que ce qui tourne en production correspond à ce que l'architecture avait prévu. Chaque application fonctionne aussi de manière autonome.

| Application | Code | Rôle dans la suite | Liens |
|---|---|---|---|
| **Argos Portal** | `AS-PTL` | **Point d'entrée.** Présente la suite, héberge le socle UI et les contrats canoniques, et démarre la pile Compose | [Site](https://devdownin.github.io/Argos/) · [Dépôt](https://github.com/devdownin/Argos) |
| **Argos Architect** | `AS-ARC` | **Conception.** Documente et audite l'architecture depuis le code et exporte les manifestes de supervision signés | [Site](https://devdownin.github.io/myarchitect/) · [Dépôt](https://github.com/devdownin/myarchitect) |
| **Argos Explorer** | `AS-EXP` | **Observation.** Explore Kafka en Flink SQL, trace les flux, prévoit les métriques et sert un MCP lecture seule | [Site](https://devdownin.github.io/Kafkaexplorer/) · [Dépôt](https://github.com/devdownin/Kafkaexplorer) |
| **Argos Supervisor** *(ce dépôt)* | `AS-SUP` | **Supervision.** Agent IA gouverné par des humains, moteur d'enquêtes, réconciliation des manifestes et intégration **AMIS** | [Site](https://devdownin.github.io/Kex-anHarness/) · [Dépôt](https://github.com/devdownin/Kex-anHarness) |
| **Argos RAG** | `AS-RAG` | **Connaissance.** RAG documentaire local cité, fine-tuning QLoRA/DPO, passerelle OpenAI gouvernée et MCP lecture seule | [Site](https://devdownin.github.io/SpectraLLM/) · [Dépôt](https://github.com/devdownin/SpectraLLM) |
| **Argos Pocket** | `AS-PKT` | **Cockpit mobile SRE.** Client natif Android 15+ pour Argos Supervisor (REST & A2A v1.0) | [Site](https://devdownin.github.io/kex-pocket/) · [Dépôt](https://github.com/devdownin/kex-pocket) |

<!-- ecosystem:start -->
## 🧩 Écosystème

Trois projets open source, publiés sous le même espace Docker Hub, utilisables seuls et branchés entre eux par MCP :

| Projet | Ce qu'il fait | Image | Licence |
|---|---|---|---|
| [Argos Explorer](https://github.com/devdownin/Kafkaexplorer) | Explorer Kafka, l'interroger en Flink SQL, l'auditer avec l'IA — et le servir aux agents en serveur MCP en lecture seule | [`compagnonsdudev/kafkaexplorer`](https://hub.docker.com/r/compagnonsdudev/kafkaexplorer) | AGPL-3.0-or-later |
| [Argos RAG](https://github.com/devdownin/SpectraLLM) | Transformer vos documents en IA privée et fine-tunée — RAG local, fine-tuning, et un serveur MCP sur le corpus | [`compagnonsdudev/spectrallm`](https://hub.docker.com/r/compagnonsdudev/spectrallm) | AGPL-3.0-or-later |
| **Argos Supervisor** *(ce projet)* | Un agent IA gouverné qui agit par des outils MCP — supervision, validations humaines, piste d'audit | [`compagnonsdudev/kex-agent-ai`](https://hub.docker.com/r/compagnonsdudev/kex-agent-ai) | GPL-3.0-or-later |

Comment ils s'emboîtent : Argos Supervisor lit Kafka par le serveur MCP d'Argos Explorer et cherche dans les documents par celui d'Argos RAG ; Argos Explorer peut prendre Argos RAG comme fournisseur de LLM privé.

**Les trois ensemble**, depuis les images publiées — rien n'est construit :

```bash
git clone https://github.com/devdownin/Kafkaexplorer.git && cd Kafkaexplorer
docker compose -f compose/spectra-hub.yml -f compose/spectra-hub.mcp.yml \
  -f compose/ecosystem.yml up -d
```

Les ports, un seul plan pour les trois : **8080** Argos Explorer · **8081** Argos Supervisor · **8088** / **8089** interface / API Argos RAG · **9092** Kafka. La stack propre d'Argos RAG garde 80 / 8080 quand elle tourne seule ; `SPECTRA_UI_PORT=8088 SPECTRA_API_PORT=8089` la place à côté des deux autres.
<!-- ecosystem:end -->

---

## Vue d'architecture

```mermaid
flowchart LR
    subgraph Upstream["Supervision externe & contrats ARGOS"]
        PROM["Serveur(s) Prometheus"]
        AM["Alertmanager /<br/>Webhooks personnalisés"]
        ARC["Argos Architect (AS-ARC)<br/>Manifestes · MCP · 14 Skills"]
        EXP["Argos Explorer (AS-EXP)<br/>MCP lecture seule · Métriques"]
        RAG["Argos RAG (AS-RAG)<br/>MCP lecture seule · Fraîcheur"]
    end

    subgraph SUP["Argos Supervisor (AS-SUP) — Java 21 · Spring Boot 4.2.1 · :8081"]
        AMIS["Module AMIS v3.0 (opt-in)<br/>PromqlGuard · Webhook Push · DSL RE2/J<br/>Réconciliateur Push/Pull · Outbox shardée"]
        CORE["Moteur Supervision &amp; Évolution 3<br/>Enquêtes 14 états · Propositions<br/>RoutingChatModel · Gouvernance N0–N3"]
        UI["Centre d'opérations (/) · Espace (/app)<br/>REST · A2A v1.0.1 · A2UI 1.0"]
        AMIS -- "Pont AlertIntake &amp; ENF" --> CORE
        CORE --- UI
    end

    subgraph Clients["Opérateurs &amp; canaux de notification"]
        PKT["Argos Pocket (AS-PKT)<br/>Android 15+ REST &amp; A2A"]
        CH["Slack · Teams · Email · Webhooks"]
    end

    PROM -- "PromQL lecture seule" --> AMIS
    AM -- "Webhooks Push &amp; /api/v2/alerts" --> AMIS
    AM -- "POST /api/agent/investigations/alerts" --> CORE
    ARC -- "Manifestes RFC 8785 &amp; MCP" --> CORE
    EXP -- "MCP lecture seule" --> CORE
    CORE -- "Réconciliation métriques approuvées" --> EXP
    RAG -- "MCP lecture seule &amp; fraîcheur" --> CORE
    CORE -- "Post-mortems CLOSED &amp; runbooks" --> RAG
    PKT -- "REST &amp; A2A v1.0" --> UI
    CORE -- "Validations &amp; alertes" --> CH
```

---

## Captures & démonstrations

**Centre d'opérations (`/`)** — état global de supervision, processus suivis, alertes actives et décisions gouvernées en attente.
![Centre d'opérations Argos Supervisor — Vue d'ensemble](site/img/overview.png)

**Supervision AMIS v3.0 (`#/monitoring`)** — sources multi-tenant Prometheus Pull & Alertmanager/webhooks Push, bandeau de santé et console diagnostique `PromqlGuard`.
![Argos Supervisor — Intégration AMIS v3.0](site/img/amis.png)

<details>
<summary><strong>Autres écrans du Centre d'opérations — Investigations (Évolution 3), Décisions &amp; propositions ARGOS, Flux &amp; intégrations</strong></summary>

**Investigations Évolution 3 (`#/investigations`)** — machine à 14 états avec checkpoints, score de confiance calculé par le harnais et provenance des preuves.
![Argos Supervisor — Investigations Évolution 3](site/img/investigations.png)

**Décisions &amp; propositions ARGOS (`#/decisions`)** — actions gouvernées en attente de validation et propositions de supervision issues des manifestes RFC 8785.
![Argos Supervisor — Décisions et propositions ARGOS](site/img/proposals.png)

**Flux &amp; intégrations** — vue du cluster Kafka via MCP Argos Explorer, outils découverts et gouvernance en lecture seule.
![Argos Supervisor — Flux et intégrations MCP](site/img/integrations.png)

</details>

<details>
<summary><strong>Schémas d'architecture et mécanismes internes (docs/images/)</strong></summary>

- [`docs/images/architecture-vue-ensemble.png`](docs/images/architecture-vue-ensemble.png) — Vue d'ensemble de l'architecture runtime
- [`docs/images/parcours-gouverne-outils.png`](docs/images/parcours-gouverne-outils.png) — Parcours gouverné d'invocation des outils
- [`docs/images/memoire-4-couches-bitemporelle.png`](docs/images/memoire-4-couches-bitemporelle.png) — Mémoire bi-temporelle en 4 couches
- [`docs/images/rappel-hybride-rrf-5-canaux.png`](docs/images/rappel-hybride-rrf-5-canaux.png) — Rappel hybride RRF à 5 canaux
- [`docs/images/delta-et-capability-tier.png`](docs/images/delta-et-capability-tier.png) — Déduplication delta par session & niveaux de capacité
- [`docs/images/gouvernance-skills-sim-consolidation.png`](docs/images/gouvernance-skills-sim-consolidation.png) — Gouvernance des compétences, SIM & consolidation

</details>

---

## Démarrage rapide

### Docker Compose (pile de référence à quatre services)

Démarre **Apache Kafka 4.4.0** (KRaft), **Argos Explorer** (`:8080`), **Argos Architect MCP** (`:8090`) et **Argos Supervisor** (`:8081`) :

```bash
git clone https://github.com/devdownin/Kex-anHarness.git && cd Kex-anHarness
cp .env.example .env        # renseigner KEX_AGENT_API_KEY, EXPLORER_MCP_AUTH_TOKEN et la clé LLM
docker compose up -d
```

Ouvrez **`http://localhost:8081`** (Centre d'opérations) ou **`http://localhost:8081/app`** (Espace utilisateur).

### Build local & vérification (JDK 21+)

```bash
./mvnw spring-boot:run      # démarre Argos Supervisor sur le port 8081
./mvnw verify               # format (Spotless), licences, tests, JaCoCo (85 % instr / 70 % branches), SBOM CycloneDX
```

---

## Configuration & intégration

### Surface API principale

| Domaine | Endpoints |
|---|---|
| **Conversation & streaming** | `POST /api/agent/chat`, `/api/agent/chat/structured`, `/api/agent/chat/stream` (SSE) |
| **Supervision & décisions** | `GET /api/agent/supervision/{overview,status,alerts,decisions,risks,audit,history,performance}`, `POST .../decisions/{id}/{approve,reject}` |
| **Contrats ARGOS** | `/api/agent/supervision/manifests`, `/architecture/snapshots`, `/proposals`, `/sync/drift`, `/sync/doc-freshness`, `/requirements` |
| **Enquêtes (Évol. 3)** | `/api/agent/investigations`, `/api/agent/investigations/{id}/{run,confirm}`, `POST /api/agent/investigations/alerts` |
| **AMIS v3.0 (opt-in)** | `/api/v1/monitoring/{sources,formats,replay-jobs,requirements/evaluate}`, `POST /api/v1/ingestion/webhooks/{endpointId}` |
| **A2A v1.0.1 & MCP** | `GET /.well-known/agent-card.json`, `POST /api/agent/a2a/v1`, `/api/agent/mcp/**`, `GET /api/agent/whoami` |

### Drapeaux opt-in & posture de sécurité

- Toute capacité autonome, d'intégration externe ou serveur arrive **désactivée par défaut** (`kex.agent.investigation.enabled=false`, `kex.agent.amis.enabled=false`, `kex.a2a.server.enabled=false`, `kex.ui.a2ui.enabled=false`, `kex.mcp.server.enabled=false`).
- Supporte **clé d'API**, **OIDC/JWT** (`spring.security.oauth2.resourceserver.jwt.*`, mappage de rôles Keycloak via `kex.agent.oidc.*`) et jetons sortants OAuth 2.1 `client_credentials`.
- CSRF reste actif hors `/api/**` ; `/actuator/prometheus` exige le rôle `METRICS` ; le profil PostgreSQL (`shared-memory`) active Flyway (`V1`–`V24`), `CycleLock` JDBC et le RLS AMIS optionnel.
- Surcouches Compose optionnelles dans `compose/` : `compose/smoke.yml`, `compose/spectrallm.yml` (MCP Argos RAG).

---

## Socle technique

| Couche | Technologies vérifiées (`pom.xml`) |
|---|---|
| **Runtime & framework** | Java `21`, Spring Boot `4.2.1` (Tomcat `11.0.29`), Spring AI `2.1.1` (Anthropic, OpenAI/OpenRouter/Gemini/Mistral/local, MCP, ChatMemory, VectorStore) |
| **Résilience & sûreté** | Resilience4j `2.4.0` (disjoncteur, retry, bulkhead), Google `re2j` `1.8` (regex AMIS linéaire), NetworkNT JSON Schema Validator `3.0.9`, Spring Security OAuth2 Resource Server |
| **Données & messagerie** | PostgreSQL + Flyway (`24` migrations `V1`–`V24`), `kafka-clients` (sans `spring-kafka`), `VectorStore` optionnel |
| **Protocoles & UI** | MCP `2025-11-25` & `2026-07-28`, A2A `v1.0.1` (JSON-RPC 2.0 + SSE), A2UI `1.0`, Springdoc OpenAPI `3.3.0`, console JS/CSS modulaire sans build |
| **Observabilité & qualité** | Micrometer Prometheus, pont OpenTelemetry OTLP, SBOM CycloneDX `2.9.3`, Spotless `3.12.0`, JaCoCo `0.8.16` (plancher 85 % instructions / 70 % branches) |

---

## Feuille de route

| Statut | Jalon |
|---|---|
| **Implémenté** | Agent IA gouverné, client MCP (`2025-11-25` & `2026-07-28`) & serveur opt-in, `RoutingChatModel` (8 profils, Canary, Shadow Mode A), client/registre/serveur lecture seule/orchestrateur A2A `v1.0.1`, vues déterministes A2UI `1.0`, Centre d'opérations & Espace `/app` |
| **Implémenté** | Supervision gouvernée (`N0`–`N3`, audit SHA-256, Slack/Teams/Email/webhooks, retours structurés sur refus), tâches durables, mémoire bi-temporelle & rappel RRF 5 canaux, boucle contrats ARGOS (manifestes, instantanés architecture, propositions, `metricsync` Explorer, ENF Prometheus, fraîcheur & retour d'expérience RAG) |
| **Implémenté** | Évolution 3 Phases 1, 2 & 3a (`InvestigationRunner` 14 états avec checkpoints, `HypothesisEngine` calculé, 3 mémoires, corrélation 1-saut, webhook Alertmanager v4, pré-enquêtes TimesFM) et **socle AMIS v3.0** (Lots 1–5 : Pull multi-Prometheus + `PromqlGuard`, Push webhooks durci, réconciliateur Push/Pull, DSL RE2/J + quatre yeux + Shadow, proposeur `DRAFT` déterministe, outbox 16 shards, replay borné, pont `AlertIntake`, 7 rôles RBAC AMIS) |
| **En cours** | Évaluation `bench-single` sur LLM réel & instrumentation MTTI (Évolution 3) ; benchmarks matériel réel `Looped-Qwen3.8-27B` (Model Routing) |
| **Planifié** | Sous-agents SRE spécialisés (`kafka`/`app`/`database`/`kubernetes`) & remédiation N0/N1 avec vérification `T+5m`/`T+15m` (Évolution 3) ; catalogue d'agents P3 & tests d'interopérabilité SDK tiers (A2A) ; extensions industrielles AMIS (stockage objet S3 des payloads bruts, partitionnement mensuel PostgreSQL, génération de mapping assistée par LLM, tests charge/chaos 200 notif/s) |
| **À l'étude** | Vues A2UI émises nativement par Explorer via MCP (Phase 4), décisions d'approbation directement dans le chat (A2UI S3), enrichissement topologique `SemanticMemory` par traces OpenTelemetry |

---

## Documentation

| Guide | Sujet |
|---|---|
| [`docs/GUIDE-COMPLET-AGENT.md`](docs/GUIDE-COMPLET-AGENT.md) | Vue pédagogique et architecturale complète |
| [`docs/ARCHITECTURE-LOGICIELLE.md`](docs/ARCHITECTURE-LOGICIELLE.md) · [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | Carte logicielle par composant & journal des décisions ADR |
| [`docs/PIEGES.md`](docs/PIEGES.md) | Invariants non négociables et pièges classés par domaine |
| [`docs/CONFIGURATION.md`](docs/CONFIGURATION.md) | Référence exhaustive des propriétés et variables d'environnement |
| [`docs/ARGOS-SUPERVISION-AMIS.md`](docs/ARGOS-SUPERVISION-AMIS.md) | Spécification supervision applicative & intégration AMIS v3.0 |
| [`docs/EVOLUTION-3-AIOPS-ROADMAP.md`](docs/EVOLUTION-3-AIOPS-ROADMAP.md) | Feuille de route Évolution 3 AIOps/SRE & benchmark `BENCH-SCN-001` |
| [`docs/MCP.md`](docs/MCP.md) · [`docs/CARTE-OUTILS.md`](docs/CARTE-OUTILS.md) · [`docs/TOOL-CONTROLS.md`](docs/TOOL-CONTROLS.md) | Serveurs MCP, 4 familles d'outils & garde-fous |
| [`docs/A2A-ROADMAP.md`](docs/A2A-ROADMAP.md) · [`docs/A2UI-ROADMAP.md`](docs/A2UI-ROADMAP.md) · [`docs/MODEL-ROUTING-ROADMAP.md`](docs/MODEL-ROUTING-ROADMAP.md) | Spécifications A2A v1.0.1, A2UI 1.0 & routage multi-modèles |
| [`docs/HARNESS-CONTEXT.md`](docs/HARNESS-CONTEXT.md) · [`docs/DURABLE-TASKS.md`](docs/DURABLE-TASKS.md) · [`docs/OBSERVABILITE.md`](docs/OBSERVABILITE.md) | Compaction de contexte, tâches durables, métriques, traces & audit |
| [`SECURITY.md`](SECURITY.md) · [`CHANGELOG.md`](CHANGELOG.md) | Politique de sécurité & historique des versions |

---

## Contribuer

Consultez [`CONTRIBUTING.md`](CONTRIBUTING.md), [`CODE_OF_CONDUCT.md`](CODE_OF_CONDUCT.md) et [`AGENTS.md`](AGENTS.md). Avant d'ouvrir une PR, exécutez `./mvnw spotless:apply`, `./mvnw verify` et les contrôles de documentation (`python3 scripts/check-readme-parity.py && python3 scripts/check-ecosystem.py && python3 scripts/check-repository-links.py`).

---

## Licence & statut du projet

- **Statut :** Développement open source actif (`0.6.1-SNAPSHOT`, 630 fichiers Java principaux, 359 suites de tests, plancher 85 % instructions / 70 % branches).
- **Licence :** **GNU General Public License v3.0 ou ultérieure** (`GPL-3.0-or-later`) — voir [`LICENSE`](LICENSE).
