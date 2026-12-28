<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="site/img/brand/supervisor-dark.svg">
  <img src="site/img/brand/supervisor.svg" alt="" width="96">
</picture>

# Argos Supervisor

### Arrêtez de demander à l'IA de deviner. Donnez-lui de vrais outils.

**Un agent IA pensé pour la production, construit avec Java 21, Spring Boot 4, Spring AI 2, MCP et A2A v1.0.1.**

[![CI](https://github.com/devdownin/Kex-anHarness/actions/workflows/ci.yml/badge.svg)](https://github.com/devdownin/Kex-anHarness/actions/workflows/ci.yml)
[![CodeQL](https://github.com/devdownin/Kex-anHarness/actions/workflows/codeql.yml/badge.svg)](https://github.com/devdownin/Kex-anHarness/actions/workflows/codeql.yml)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/devdownin/Kex-anHarness/badge)](https://scorecard.dev/viewer/?uri=github.com/devdownin/Kex-anHarness)
[![Java 21](https://img.shields.io/badge/Java-21-orange)](pom.xml)
[![Spring Boot 4.2](https://img.shields.io/badge/Spring_Boot-4.2-6DB33F?logo=springboot&logoColor=white)](pom.xml)
[![Spring AI 2.1](https://img.shields.io/badge/Spring_AI-2.1-6DB33F)](pom.xml)
[![MCP](https://img.shields.io/badge/MCP-stdio_·_SSE_·_streamable--HTTP-5A45FF)](docs/MCP.md)
[![A2A](https://img.shields.io/badge/A2A-v1.0.1_JSON--RPC_%2B_SSE-0EA5E9)](docs/A2A-ROADMAP.md)
[![Docker Hub](https://img.shields.io/docker/v/compagnonsdudev/kex-agent-ai?logo=docker&logoColor=white&label=Docker%20Hub&sort=semver)](https://hub.docker.com/r/compagnonsdudev/kex-agent-ai)
[![Licence : GPL v3](https://img.shields.io/badge/Licence-GPLv3-blue.svg)](LICENSE)

[Site web](https://devdownin.github.io/Kex-anHarness/) · [Pourquoi Argos Supervisor](#-pourquoi-argos-supervisor-) · [Points forts](#-points-forts) · [Démarrage](#-démarrage) · [Ce qu'on peut lui demander](#-ce-quon-peut-lui-demander) · [La Control Center](#-la-control-center) · [Docs](#-documentation) · [Écosystème](#-écosystème) · [🇬🇧 English](README.md)

</div>

---

> **Argos Supervisor est le nouveau nom de Kex.** Il fait partie de la
> [suite Argos](#-la-suite-argos) (code `AS-SUP`). Seul le nom affiché change : le dépôt
> [devdownin/Kex-anHarness](https://github.com/devdownin/Kex-anHarness), les images `kex-agent-ai`, les artefacts Maven et les clés de
> configuration `kex.*` / `KEX_*` gardent leurs identifiants.

## Un agent généraliste à gouvernance forte

Kafka est une intégration de référence, pas une limite : Argos Supervisor peut exploiter des serveurs MCP pour des fichiers, GitHub, SQL ou des systèmes métier. Sa différenciation reste la gouvernance — autonomie par capacité, seuils de confiance, validation humaine et audit. Les compétences réutilisables sont revues par un humain, avec portée, index et rejeu contrastif avant décision. Voir [la vision et les extensions](docs/GOVERNED-GENERAL-AGENT.md).

## ✨ Pourquoi Argos Supervisor ?

La plupart des démos d'agent IA produisent des réponses plausibles tirées de la mémoire du modèle.

**Argos Supervisor, lui, va vérifier.**

Argos Supervisor relie les modèles de langage à des systèmes réels par le
[Model Context Protocol (MCP)](https://modelcontextprotocol.io). Il découvre les outils à
l'exécution, les invoque de façon sécurisée, explique ses décisions et laisse les humains aux
commandes grâce à une console d'exploitation complète.

Une question comme *« quels topics n'ont rien reçu aujourd'hui ? »* devient une vraie interrogation
d'un vrai cluster — pas une supposition bien tournée. Chaque capacité est explicite, chaque action
sensible est contrôlée, et chaque résultat se retrace.

## 🚀 Points forts

- **MCP 2025-11-25 et 2026-07-28** — protocole par connexion (`protocol: MODERN` pour le 2026-07-28, sans session), et les deux protocoles sur le serveur MCP d'Argos Supervisor lui-même ; les outils gardent leur nom dans les deux cas ([docs/MCP.md](docs/MCP.md#connexions-mcp-2026-07-28)).
- **Gestion MCP à l'exécution** — ajouter et tester des serveurs HTTP, SSE ou stdio directement depuis l'interface.
- **Protocole multi-agents A2A v1.0.1** — registre d'agents gouverné, garde-fous SSRF et anti-boucles, serveur A2A lecture seule (`/.well-known/agent-card.json`, JSON-RPC + SSE), délégations durables et orchestration séquentielle/parallèle MCP + A2A.
- **Sessions MCP et Playground** — suivre l'activité et le cycle de vie des sessions, parcourir ressources et modèles de ressources, et exercer les capacités MCP depuis la console.
- **Sûr par défaut** — authentification bearer, configuration MCP chiffrée et listes d'autorisation
  stdio explicites.
- **Permissions par outil** — décider exactement quels outils chaque connexion peut exposer au modèle.
- **Supervision avec l'humain dans la boucle** — approuver, rejeter ou automatiser les actions par capacité.
- **Control Center intégrée** — observer, comprendre, décider, agir et vérifier depuis une seule interface.
- **Diagnostics d'exploitation** — historique de santé, latence, tests de connexion et rafraîchissement des outils à chaud.
- **Configuration portable** — importer et exporter les connexions MCP sans exposer leurs secrets.
- **Plusieurs fournisseurs de modèles et routage par tâche** — Anthropic, OpenAI, Google Gemini, Mistral AI, OpenRouter, runtimes locaux compatibles OpenAI (Ollama, vLLM, llama-server) et routage multi-modèle (`kex.models.*`) sur 8 profils (`CHAT`, `TRIAGE`, `DIAGNOSTIC`, `REASONING`, `CODING`, `SQL`, `EXTRACTION`, `SUMMARIZATION`), avec filtrage par capacités, disjoncteurs par endpoint, Canary déterministe et Shadow Replay *Mode A* sous budget isolé.
- **Assistant Flink SQL gouverné et supervision en 2 temps** — génération Flink SQL en lecture seule validée par boucle MCP bornée (`POST /api/agent/kafka/sql/assist`, sans exécution automatique) dans la console, et analyse de supervision séparable entre collecte MCP (`DIAGNOSTIC`) et synthèse JSON (`REASONING`).
- **Supervision applicative AMIS v3.0 (opt-in)** — Pull multi-Prometheus (`PromqlGuard`, disjoncteurs par source et lots ENF sur Virtual Threads), Push Alertmanager/webhooks (endpoints opaques, rotation double-clé, HMAC-SHA256), réconciliation Push/Pull, DSL déclaratif RE2/J à quatre yeux et mode Shadow, outbox shardée, pont `AlertIntake` et proposition de mapping `DRAFT`.
- **Prêt pour Kafka** — inspecter les topics, tracer des clés métier, diagnostiquer le lag et interroger les données en direct.
- **Prêt pour Docker** — lancer l'agent seul ou démarrer la stack Kafka complète en une commande.

## 🟠 Prêt pour Kafka dès l'installation

L'[intégration optionnelle mcpautoroute](docs/AUTOROUTES.md) permet de déclarer des anomalies de gare
à partir des preuves d'audit et des événements recueillis, en préservant les incidents de sa source
et en vérifiant leur propagation. Elle exige une gare identifiée et des outils d'écriture autorisés.

Il est livré branché sur [Argos Explorer](https://github.com/devdownin/Kafkaexplorer), dont le
serveur MCP expose environ quarante-cinq outils sur Kafka : liste des topics, SQL Flink, inférence de schéma,
traçage d'une clé à travers les topics, audits de cluster, santé des processus, activité des topics,
diagnostic des consumers, santé des flux, vérification avant/après, preuves d'incident, estimation du
rattrapage, clés métier en attente, progression d'un groupe, santé du cluster et changements récents.
Ils sont en lecture seule par défaut ; les rares outils d'écriture, comme la relecture de DLQ sous
approbation, n'existent qu'une fois la lecture seule levée par un exploitant. Le modèle
choisit l'outil adapté ; le serveur MCP applique les garde-fous d'exploitation. Un
`docker compose up` et vous interrogez votre broker en langage naturel — en gardant la piste d'audit
de ce que l'agent a réellement fait.

## ⚡ Démarrage

```bash
export ANTHROPIC_API_KEY=sk-ant-...
export EXPLORER_MCP_AUTH_TOKEN="$(openssl rand -hex 32)"
export KEX_AGENT_API_KEY="$(openssl rand -hex 32)"

docker compose up -d
```

Un autre fournisseur hébergé ? Même commande — changez `KEX_AGENT_LLM_PROVIDER` et la variable de
clé correspondante (ou activez le profil Spring `openrouter`, `openai`, `gemini`, `mistral`) :

```bash
# OpenRouter (passerelle — une clé, plusieurs modèles)
export KEX_AGENT_LLM_PROVIDER=openrouter OPENROUTER_API_KEY=sk-or-v1-...

# OpenAI (en direct)
export KEX_AGENT_LLM_PROVIDER=openai     OPENAI_API_KEY=sk-...

# Google Gemini (en direct)
export KEX_AGENT_LLM_PROVIDER=gemini     GEMINI_API_KEY=AIza...

# Mistral AI (en direct)
export KEX_AGENT_LLM_PROVIDER=mistral    MISTRAL_API_KEY=...
```

Voir [Choisir le fournisseur de modèle](docs/CONFIGURATION.md#choisir-le-fournisseur-de-modele) pour
les modèles par défaut, le routage multi-fournisseurs (`kex.models.*`), les runtimes locaux et la
confidentialité.

L'agent seul, devant un Explorer que vous faites déjà tourner :

```bash
docker run --rm -p 8081:8081 \
  -e ANTHROPIC_API_KEY=sk-ant-... -e KEX_AGENT_API_KEY=secret \
  -e KAFKA_EXPLORER_URL=http://host.docker.internal:8080 \
  compagnonsdudev/kex-agent-ai:latest
```

Trois conteneurs : un broker Kafka 4.3 (KRaft), Argos Explorer avec son serveur MCP allumé, et
cet agent branché dessus. L'Explorer sur **http://localhost:8080**, l'agent sur
**http://localhost:8081**.

```bash
curl -X POST localhost:8081/api/agent/chat \
  -H "Authorization: Bearer $KEX_AGENT_API_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"message":"Liste les topics qui commencent par demo. et dis-moi lesquels sont vides."}'
```

```json
{"conversationId":"3f2b…","content":"Huit topics correspondent à demo.*. Trois sont vides : …"}
```

Ou ouvrez **http://localhost:8081** : la **Control Center**, la console que l'agent sert lui-même.
Le bearer se colle une fois ; il vit dans `sessionStorage` et ne quitte jamais le navigateur.

Pas de Docker ? [Lancez-le depuis les sources](docs/CONFIGURATION.md#lancer-depuis-les-sources) —
JDK 21 et `./mvnw spring-boot:run`.

## 🧭 La Control Center

L'agent sert sa propre console d'exploitation sur `/`, construite autour d'une seule boucle :
**observer → comprendre → décider → agir → vérifier.**

La navigation compte trois groupes — la supervision d'abord, la conversation accessible mais jamais
en page d'accueil. Dans l'ordre de la navigation :

| Écran | Ce à quoi il répond |
|---|---|
| **Centre d'opérations** | Synthèse, triage et anticipation : état global, investigations par état, ce qui demande mon attention, dépassements prédits, ce qui manque pour démarrer — replié sur une ligne tant qu'une anomalie ou une approbation attend ; modules désactivés réunis sur une ligne *Non activé ici* |
| **Applications & services** | État, retard, couverture et tendance de chaque processus, avec des vues enregistrées ; services déclarés et leurs dépendances directes, chacun marqué déclaré ou observé |
| **Flux & intégrations** | Trois onglets, Flux Kafka, Connexions MCP et Agents A2A. Cluster Kafka d'abord : un topic s'ouvre en chaîne producteurs → topic → groupes consommateurs → services aval, une file d'erreurs se diagnostique contre une source choisie ; puis connexions MCP (ajout, test, restriction par outil, diagnostic, import/export, invocation), agents pairs A2A v1.0.1, catalogue recommandé et assistant Flink SQL gouverné |
| **Supervision AMIS** *(sur activation)* | Espace 5 onglets chargé à la demande pour AMIS v3.0 : sources multi-Prometheus/Alertmanager et rotation double-clé, alertes canoniques et réconciliation Push/Pull, quarantaine/formats inconnus avec Replay en 2 étapes (`DRY_RUN` → `APPLY`) et proposition de mapping `DRAFT`, atelier DSL RE2/J 4 yeux & Shadow, et console PromQL guidée (`PromqlGuard`) |
| **Incidents & anomalies** | Deux onglets. *Incidents* : symptômes, preuves, décisions et chronologie sur un seul écran ; des processus touchés au même cycle forment un *Regroupement corrélé*, jamais un incident établi. *Alertes* : regroupées, dédupliquées, liées à un processus, à une recommandation et à leur regroupement. Chacune porte le contexte métier déclaré du processus — criticité, échéance du jour et temps restant, impact — et, à gravité égale, la plus critique passe devant |
| **Investigations** | Hypothèses avec le score calculé par le harnais face au seuil de confiance, ce qui retient chacune sous ce seuil, chaque preuve citée comptée ou écartée avec son motif, les appels d'outils et les incidents clos qui ressemblent — sur activation |
| **Prévisions** | Les prévisions TimesFM lues dans Argos Explorer, avec leur qualité mesurée et l'erreur du modèle face aux méthodes simples |
| **Agent & MCP** | Mode, autonomie et planchers par capacité avec le niveau de risque N0–N3 déclaré et l'autonomie qu'il laisse réellement, performances, notifications, gouvernance, automatisations |
| **Décisions & approbations** | Chaque décision, ses observations, sa confiance, son niveau de risque N0–N3, et ce qu'elle a réellement fait ; là où l'on approuve, les paramètres exacts transmis et ce que déclenche l'approbation, en clair |
| **Tâches** | Plans durables : proposition, approbation, exécution, réussite mesurée — sur activation |
| **Conversation** | Le chat, en flux, avec les outils qu'il a exécutés et la route de modèle retenue |
| **Activité** | Alertes, décisions, actions et changements d'état réunis dans un seul fil, sous une frise par heure et par type |
| **Connaissance** | Mémoire long-terme, résumés durables, base de connaissance |
| **Système** | Santé de l'instance, jetons consommés, requêtes HTTP, mémoire JVM |
| **Audit** | Acteur, action, motif, version de politique, résultat, identifiant de corrélation |
| **Paramètres** | Préférences de la console, modèle résolu, routes multi-modèles (Canary et Shadow Mode A), seuils de détection, surveillance, serveur MCP Argos Supervisor |

L'ancienne file **À traiter** reste servie sur `#/attention`, comme file de triage du Centre
d'opérations. La période (`15m` à `7d`) et le processus voyagent dans l'adresse (`periode`,
`perimetre`) : un lien partagé rouvre la même vue filtrée. Un **panneau contextuel** non modal
ancre la vue courante (écran · processus · période) et n'offre que des raccourcis de lecture.
L'actualisation automatique se suspend au survol ou au focus d'un tableau, et part éteinte sous le
réglage « mouvement réduit » du système.

**Sur une installation neuve**, la Vue d'ensemble s'ouvre sur une mise en route — jeton d'API, clé
du modèle, serveur MCP *joignable*, processus déclarés, premier cycle, Kafka — qui dit, étape par
étape, ce qui manque. **Exécuter maintenant** reste désactivé, le motif en infobulle, tant qu'un
cycle ne peut pas aboutir, et le bouton d'une page vide mène à ce qui lève le blocage plutôt que de
promettre une analyse impossible. Les filtres Processus et Période n'apparaissent que sur les écrans
qu'ils filtrent, et couvrent par défaut les dernières 24 heures.

Quelques partis pris explicites :

- **Un cycle d'analyse ne part sur demande que par défaut, et sans clic seulement là où un verrou
  peut le protéger.** Un planificateur nu ferait lancer son propre cycle à chaque réplique en
  multi-instance, chaque action partant en double. `kex.agent.supervision.schedule.enabled` active
  un départ autonome derrière un verrou partagé, mais seulement sous le profil `shared-memory` — le
  seul endroit où ce verrou peut exister.
- **Rien n'est inventé pour remplir l'écran.** Aucun processus déclaré donne un tableau de bord
  vide, et une mesure que les outils n'ont pas produite vaut `UNKNOWN`, jamais `OK`. Un état qui
  paraît sain parce que la donnée manque est exactement ce qui fait rater une panne.
- **L'autonomie se règle par capacité, et le mode ne peut que la restreindre.** Une capacité absente
  de la politique est interdite : le droit d'agir ne s'hérite pas d'une installation.
- **Chaque capacité peut exiger plus de confiance que le plancher global, jamais moins.** Redémarrer
  un consumer mérite plus de certitude que notifier. Un plancher par capacité ne peut que relever le
  plancher global : l'abaisser affaiblirait en silence la garantie que ce dernier est censé porter,
  et plus personne ne pourrait lire une politique sans vérifier chaque ligne.
- **La confiance ne s'affiche jamais seule.** Elle est toujours accompagnée des observations qui la
  fondent, parce qu'un pourcentage rendu par un modèle n'est pas une probabilité mesurée.
- **Un relevé partiel prouve une présence, jamais une absence.** Les outils MCP qui portent une
  enveloppe `coverage` disent ce qu'ils n'ont *pas* lu ; un `OK` rendu sur une passe explicitement
  incomplète devient `UNKNOWN`, là où un `WARNING` ou un `ERROR` tient — ce qui a été vu a été vu.
- **Le même symptôme deux fois est une alerte, pas deux.** Les alertes sont dédupliquées d'un cycle
  à l'autre et portent leur récurrence ; celle que le dernier cycle ne revoit plus a cessé d'être
  vraie et sort de la liste.
- **L'agent se mesure lui-même, sans inventer de chiffre.** Son taux de pertinence ne compte que les
  recommandations qu'un humain a tranchées — une exécution autonome ne se confirme pas elle-même —
  et reste absent tant que personne n'a tranché, là où un `0` se lirait « toujours faux ».
- **La couleur ne porte jamais un état à elle seule.** Chaque état vient avec un glyphe et un libellé.
- **Une fonctionnalité éteinte n'est pas une panne.** Tâches, base de connaissance ou serveur MCP
  Argos Supervisor désactivés disent quelle variable les allume — pas « ressource inconnue » sous un bouton
  *Réessayer*.
- **Une page vide dit pourquoi elle l'est** — rien n'a encore été analysé, un filtre écarte tout
  (nommé, et levable d'un clic), ou il n'y a vraiment rien.
- **Une action sensible se confirme avec ce qu'elle va faire** — *Confirmer : Redémarrer Consumer
  Integration-02*, pas *Êtes-vous sûr ?*

## 💬 Ce qu'on peut lui demander

Avec Argos Explorer branché, le modèle a de vrais verbes au lieu d'un vague souvenir :

| Vous demandez | L'agent appelle | Vous obtenez |
|---|---|---|
| *« Qu'y a-t-il dans demo.orders ? »* | `kex_preview_messages`, `kex_infer_schema` | De vrais enregistrements, et la structure déduite |
| *« Où est passée la commande ORD-1042 ? »* | `kex_trace_key` | Son parcours entre topics, hop par hop, avec la latence |
| *« Pourquoi la DLQ se remplit ? »* | `kex_run_audit`, `kex_get_audit` | Un diagnostic gradué, pas un dump de métadonnées |
| *« Quels groupes sont en retard ? »* | `kex_consumer_lag` | Le retard en temps : l'âge du plus vieux message non lu |
| *« Le retard d'orders augmente-t-il depuis le dernier relevé ? »* | `kex_consumer_lag_trend` | Évolution et débits entre deux relevés complets ; sans référence, une mesure indisponible |
| *« Le topic orders respecte-t-il la politique prod ? »* | `kex_topic_policy_review` | Vérification des seuils configurés ou `NOT_CONFIGURED` |
| *« billing aura-t-il rattrapé avant 18 h ? »* | `kex_catch_up_estimate`, `kex_pending_business_keys` | L'instant de rattrapage projeté aux débits mesurés, et combien de clés métier attendent — ou pourquoi il n'y a pas d'estimation |
| *« Le cluster est-il en cause ? Qu'est-ce qui a changé ? »* | `kex_cluster_health`, `kex_recent_changes` | Partitions hors ligne ou sous-répliquées, brokers manquants ; changements de configuration, de partitions, d'offsets et de membres depuis le dernier relevé |
| *« Comment traiter orders.dlq ? »* | `kex_dlq_review` | Mesures Kafka bornées et références déclarées vers source, reprises, surveillance et runbook |
| *« Compte les commandes d'hier > 100 € »* | `kex_sql_query` | Le SQL Flink exécuté, et les lignes obtenues |

Le modèle choisit l'outil ; le serveur applique les garde-fous. L'Explorer est en lecture seule par
défaut, avec deny-list, rate limit et journal d'audit — **l'agent en hérite, il ne les remplace pas.**

D'autres prompts — mémoire durable d'une conversation à l'autre, sortie structurée, comment naît
une compétence réutilisable, et les refus qui sont la vraie démonstration — sont dans
[`docs/EXEMPLES.md`](docs/EXEMPLES.md), avec les capacités qui ne sont *pas* des prompts.

## 🧭 La suite Argos

Argos Supervisor est l'une des six applications de la [suite Argos](https://devdownin.github.io/Argos/), dont le but est de vérifier que ce qui tourne en production est bien ce que l'architecture prévoyait. Chaque application fonctionne aussi seule. Voir [la présentation du projet](https://github.com/devdownin/Argos/blob/main/argos.md).

| Application | Code | Rôle dans la suite | Liens |
|---|---|---|---|
| Argos Portal | `AS-PTL` | **Point d'entrée.** Présente la suite, héberge les contrats partagés et la démarre en une seule pile | [site](https://devdownin.github.io/Argos/) · [dépôt](https://github.com/devdownin/Argos) |
| Argos Explorer | `AS-EXP` | **Observation.** Explore Kafka, mesure les flux et les sert aux agents, en lecture seule | [site](https://devdownin.github.io/Kafkaexplorer/) · [dépôt](https://github.com/devdownin/Kafkaexplorer) |
| **Argos Supervisor** *(celle-ci)* | `AS-SUP` | **Supervision.** Traduit la conception en supervision à mettre en place, et agit sous validation humaine | [site](https://devdownin.github.io/Kex-anHarness/) · [dépôt](https://github.com/devdownin/Kex-anHarness) |
| Argos Architect | `AS-ARC` | **Conception.** Documente et audite l'architecture à partir du code, et exporte le manifeste de supervision | [site](https://devdownin.github.io/myarchitect/) · [dépôt](https://github.com/devdownin/myarchitect) |
| Argos RAG | `AS-RAG` | **Connaissance.** RAG documentaire local cité, fine-tuning QLoRA/DPO, MCP en lecture seule et passerelle OpenAI gouvernée | [site](https://devdownin.github.io/SpectraLLM/) · [dépôt](https://github.com/devdownin/SpectraLLM) |
| Argos Pocket | `AS-PKT` | **Cockpit mobile SRE.** Client natif Android 15+ pour Argos Supervisor (REST & A2A v1.0) | [site](https://devdownin.github.io/kex-pocket/) · [dépôt](https://github.com/devdownin/kex-pocket) |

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

## 🔌 Brancher votre propre serveur MCP

Trois transports, aucun code :

```yaml
spring:
  ai:
    mcp:
      client:
        stdio:                       # un processus local
          connections:
            filesystem:
              command: npx
              args: ["-y", "@modelcontextprotocol/server-filesystem", "/data"]
        streamable-http:             # un serveur distant
          connections:
            mes-outils:
              url: https://mcp.interne.example.com
              endpoint: /mcp

kex:
  mcp:
    bearer-tokens:                   # s'il demande une authentification
      - url-prefix: https://mcp.interne.example.com
        token: ${MON_JETON_MCP}
```

Redémarrez, puis `GET /api/agent/mcp/servers` vous dit ce qui a été trouvé. L'histoire complète —
y compris ce qu'est MCP si c'est votre premier — est dans [`docs/MCP.md`](docs/MCP.md).

Vous pouvez aussi les administrer dans **Flux & intégrations → Connexions MCP** : test avant ajout, HTTP ou stdio,
permissions par outil, diagnostics, activation et import/export. Le panneau **Détails** de chaque
connexion montre ses sessions et permet d'appeler un outil, de lire une ressource et de remplir un
modèle de ressource. Définissez
`KEX_MCP_STORAGE_KEY` pour chiffrer et conserver ces connexions ; et, pour stdio, autorisez
explicitement les exécutables avec `KEX_MCP_STDIO_ALLOWED_COMMANDS=npx,uvx`.

### Exemple complet : un second serveur, SpectraLLM

[SpectraLLM](https://github.com/devdownin/SpectraLLM) (0.10.0+) sert un serveur MCP en lecture
seule sur son corpus documentaire indexé. Brancher l'agent sur lui en plus d'Argos Explorer
permet à une même question de traverser les deux : suivre un enregistrement dans le cluster avec
les outils `kex_*`, puis retrouver la procédure qui l'explique avec `spectra_search`.

L'agent garde `spectra_search`, `spectra_list_documents` et `spectra_preview_document`.
`spectra_ask` est refusé par défaut : il ferait rédiger la réponse par le modèle de SpectraLLM —
deux modèles en série, un coût doublé, des sources que l'agent ne fixe plus. `spectra_status` sert
au diagnostic d'un opérateur. Les deux reviennent avec `KEX_SPECTRA_ASK_DENIED=false` /
`KEX_SPECTRA_STATUS_DENIED=false`. Ce qui va dans SpectraLLM et ce qui va dans la base de
connaissance de l'agent — droits, fraîcheur, provenance — est dans
[`docs/CONNAISSANCE.md`](docs/CONNAISSANCE.md#et-spectrallm-).

```bash
SPECTRALLM_URL=http://host.docker.internal:8089 SPECTRA_API_KEY=… \
  docker compose -f docker-compose.yml -f compose/spectrallm.yml up -d
```

Deux leçons valables pour tout serveur : l'identifiant n'est pas toujours un porteur (SpectraLLM
lit `X-API-Key`, d'où `header: X-API-Key` sur son entrée `kex.mcp.bearer-tokens`), et la connexion
s'ajoute par la surcouche plutôt que par défaut, car un serveur déclaré mais non lancé serait
signalé en panne par l'agent. Le détail est dans [`docs/MCP.md`](docs/MCP.md#spectrallm).

### Serveur compagnon intégré par défaut : Argos Architect (`kex://skills` + MCP)

[Argos Architect](https://github.com/devdownin/myarchitect) est déclaré par défaut sous la connexion
MCP `myarchitec` (`MYARCHITEC_MCP_URL`, défaut `http://localhost:8090/mcp`, et intégré à
[`docker-compose.yml`](docker-compose.yml) via `myarchitec-mcp` sur le port **8090**). Il apporte
l'audit d'architecture logicielle, l'analyse AST `tree-sitter`, la détection de dettes/cycles et la
découverte de spécifications fonctionnelles et techniques, et publie 14 compétences via `kex://skills` +
`skill://{name}/SKILL.md` importables en revue humaine depuis la console. Les outils d'exécution
(`run_static_analysis`, `run_architecture_rules`) et les décisions humaines (`set_human_review`,
`apply_human_review`, `apply_batch_review`, `review_dat_decision`, `manage_dat_mapping`) restent
`governed-only: true` par défaut. Le détail est dans [`docs/MCP.md`](docs/MCP.md#argos-architect).

**Croisement code × cluster** (opt-in, `kex.agent.kafka.topology-crosscheck.enabled`) : l'outil
local `kafka_topology_crosscheck` lit les topics et groupes Kafka qu'un dépôt déclare (Argos Architect) et
ceux que le cluster porte (Explorer), puis les range par service : déclarés et présents, déclarés non
retrouvés, présents non retrouvés dans le code lu. Une file de rebut ou une lecture partielle ne passe
jamais pour une absence. Avec `audit_output_dir`, le résultat est versé à l'audit Argos Architect comme
candidats en attente de revue humaine, avec leur fiche. Un sous-dossier de dépôt est lu seul.
Le détail est dans [`docs/A2UI-ROADMAP.md`](docs/A2UI-ROADMAP.md#topologie-déclarée-et-topologie-observée).

## 🔭 API

| Méthode | Route | Rôle |
|---|---|---|
| `POST` | `/api/agent/chat` | Poser une question, obtenir la réponse, le `conversationId`, les outils utilisés, les jetons consommés et le motif d'arrêt |
| `POST` | `/api/agent/chat/structured` | Idem, réponse en JSON conforme à un schéma que vous fournissez |
| `POST` | `/api/agent/chat/stream` | Idem, en événements SSE nommés : `conversation`, `token`, `tool`, `error` |
| `DELETE` | `/api/agent/conversations/{id}` | Oublier une conversation |
| `GET` | `/api/agent/mcp/servers` | Quels serveurs MCP sont connectés, et ce qu'ils exposent |
| `POST` | `/api/agent/mcp/servers/{connection}/tools/{tool}` | Appeler un outil directement, sans modèle |
| `GET` | `/api/agent/mcp/servers/{connection}/resources` | Lister les ressources d'un serveur |
| `GET` | `/api/agent/mcp/servers/{connection}/resource?uri=…` | En lire une |
| `POST` `GET` `DELETE` | `/api/agent/knowledge` | Alimenter, chercher et élaguer la base de connaissance (si activée) |
| `GET` | `/api/agent/supervision/overview` | Tout ce qu'il faut au premier écran, en une requête |
| `POST` | `/api/agent/supervision/cycles` | Lancer un cycle d'analyse maintenant |
| `GET` | `/api/agent/supervision/decisions` | Chaque décision, ses observations et son résultat |
| `POST` | `/api/agent/supervision/decisions/{id}/approve` `…/reject` | Valider ou refuser une action en attente |
| `GET` `PUT` | `/api/agent/supervision/policy` | Mode, autonomie et plancher de confiance par capacité, seuils — versionnés |
| `GET` | `/api/agent/supervision/risks` | Le niveau N0–N3 déclaré pour chaque capacité ; `null` quand il ne l'est pas, jamais deviné |
| `POST` | `/api/agent/supervision/pause` `…/resume` | Suspendre et reprendre les analyses |
| `GET` | `/api/agent/kafka/topics` | Topics, avec les mesures absentes rendues absentes, jamais à zéro |
| `GET` | `/api/agent/kafka/topics/{topic}/lag` | Les groupes qui lisent un topic, avec le verdict de retard de l'outil |
| `GET` | `/api/agent/kafka/topics/{topic}/activity` `…/dlq?source=` | `kex_topic_activity` et `kex_dlq_diagnosis` relayés tels quels avec leur couverture, jamais recalculés |
| `GET` | `/api/agent/investigations/{id}/ledger` | Seuil de confiance, verrous par hypothèse, sort de chaque preuve citée et incidents passés liés — recalculés par le harnais |
| `GET` | `/api/agent/topology` `…/topics/{topic}` `…/services/{name}` | Topologie déclarée et sa part observée, chaque élément avec son origine (moteur d'investigation activé) |
| `POST` | `/api/agent/kafka/sql/assist` | Génération Flink SQL gouvernée avec validation MCP lecture seule bornée (jamais exécutée automatiquement) |
| `GET` | `/api/agent/llm` | Modèle résolu, routes multi-modèles, état Canary & Shadow Mode A, disjoncteurs par endpoint |
| `GET` | `/api/agent/supervision/alerts` | Dédupliquées, priorisées, portant chacune son action en attente |
| `GET` | `/api/agent/supervision/performance` | Ce que vaut l'agent lui-même — pertinence, autonomie, délais |
| `GET` | `/api/agent/supervision/audit` | Qui a fait quoi, pourquoi, sous quelle politique, avec quel résultat |
| `POST` | `/api/v1/ingestion/webhooks/{endpointId}` | Ingestion webhook opaque AMIS (`202 Accepted`, Bearer/Basic ou HMAC-SHA256 anti-rejeu, opt-in) |
| `GET` `POST` | `/api/v1/monitoring/sources` `…/alerts` `…/parsers` `…/replay-jobs` | Sources multi-Prometheus AMIS v3.0, PromQL gardé (`/query`), réconciliation Push/Pull, parseurs DSL RE2/J (4 yeux), proposition de mapping `DRAFT` (`/formats/unknown/{hash}/propose-mapping`) et façade ENF (`/requirements/evaluate`) |

La description OpenAPI est servie sur `/v3/api-docs`, Swagger UI sur `/swagger-ui.html`, et la
Control Center sur `/`. Les trois sont ouverts en `GET` : la *forme* de l'API est déjà publique dans
ce dépôt, et la console est du HTML inerte qui ne porte aucun secret — les cacher ne ferait que les
rendre inutilisables dans un navigateur. Ce qui est protégé, c'est tout ce qui agit ou coûte.

Toute route sous `/api/**` exige `Authorization: Bearer $KEX_AGENT_API_KEY`. `/actuator/health`
reste ouvert pour les sondes de conteneur.

Le flux émet un événement `tool` à chaque outil terminé — nom, durée, échec ou non — pour que la
connexion ne reste jamais muette pendant la minute que peut prendre un outil, et qu'une interface
puisse montrer ce que l'agent fait. La route bloquante rend la même liste dans son champ `tools`.
Le flux s'ouvre sur un événement `conversation` portant l'identifiant — un client qui n'en a pas
fourni peut ainsi enchaîner et purger — et un échec arrive en événement `error` plutôt qu'en socket
qui s'arrête, ce qu'un client ne distingue pas d'une réponse terminée. Chaque échange est plafonné
à `kex.agent.request-timeout` (120s par défaut), tours d'outils compris ; au-delà, la route
bloquante répond `504`.

## 🔐 Posture de sécurité

- **Fermé par défaut.** Pas de `kex.agent.api-key` configurée → `/api/**` répond `503`, pas `200`.
  Un agent qui dépense des jetons et exécute des outils ne se livre pas ouvert.
- **Boucle locale par défaut.** Compose lie tous les ports à `127.0.0.1` ; `BIND_ADDR=0.0.0.0` est
  une décision qu'on prend, pas une qu'on subit.
- **Les jetons restent chez eux.** Le bearer MCP n'est injecté que sur les requêtes correspondant au
  préfixe d'URL déclaré : le secret d'un serveur ne part jamais vers un autre.
- **L'endpoint d'appel direct n'a pas de modèle dans la boucle.** L'autorisation est entièrement à la
  charge de l'appelant. Lire
  [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md#lendpoint-dappel-direct) avant de l'exposer.
- **L'audit peut nommer une personne, pas seulement une clé.** Renseigner
  `spring.security.oauth2.resourceserver.jwt.issuer-uri` et l'agent accepte des jetons OIDC à côté
  de ses clés API : l'audit inscrit alors le claim de nom plutôt qu'un nom d'intégration. Les rôles
  viennent d'une table déclarée, jamais de ce que le jeton dit de lui-même. Sans émetteur, rien ne
  change — aucun décodeur n'est déclaré, aucune chaîne JWT n'est branchée.
- **Le cloisonnement des données est un axe distinct de l'identité.** Mémoire long terme,
  compétences approuvées, charte et automatisations appartiennent à un *locataire* ; le nom est ce
  que l'audit inscrit. Sans déclaration, une clé est son propre locataire — une installation
  existante retrouve ses données exactement là où elle les avait laissées.

## 📚 Documentation

| Document | Contenu |
|---|---|
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | Composants, cycle d'une requête, et les décisions avec leur raison |
| [`docs/MCP.md`](docs/MCP.md) | Ce qu'est MCP, les trois transports, brancher un serveur, écrire le sien |
| [`docs/CONFIGURATION.md`](docs/CONFIGURATION.md) | Toutes les propriétés, les profils, lancer depuis les sources |
| [`docs/OBSERVABILITE.md`](docs/OBSERVABILITE.md) | Métriques de coût et d'outils, scraping, seuils d'alerte |
| [`docs/CONNAISSANCE.md`](docs/CONNAISSANCE.md) | La base de connaissance : pourquoi éteinte, comment l'allumer, l'alimenter et la diagnostiquer, et ce qui la distingue de SpectraLLM |
| [`docs/TOOL-CONTROLS.md`](docs/TOOL-CONTROLS.md) | Règles par outil : refus, réessais en lecture seule, valeurs d'arguments et destinations autorisées |
| [`docs/CARTE-OUTILS.md`](docs/CARTE-OUTILS.md) | Carte visuelle des outils : les 4 familles, le parcours gouverné en 6 étapes et la matrice question → outil |
| [`docs/FORECAST-STACK.md`](docs/FORECAST-STACK.md) | La stack complète Kafka + Explorer + TimesFM, son diagnostic et son dépannage |
| [`docs/MODEL-ROUTING-ROADMAP.md`](docs/MODEL-ROUTING-ROADMAP.md) | Routage multi-modèle par tâche (`kex.models`), Canary, Shadow Mode A, banc local et passerelle P4 `KafkaExplorer` |
| [`docs/EVOLUTION-3-AIOPS-ROADMAP.md`](docs/EVOLUTION-3-AIOPS-ROADMAP.md) | Feuille de route Évolution 3 (AIOps/SRE) : investigations à états, hypothèses, scrubbing PII, matrice N0–N3 et banc `BENCH-SCN-001` |
| [`docs/ARGOS-SUPERVISION-AMIS.md`](docs/ARGOS-SUPERVISION-AMIS.md) | Spécification technique AMIS v3.0 : supervision applicative multi-Prometheus / Alertmanager, réconciliation Push/Pull, RLS, Outbox shardée, quarantaine et replay asynchrone |
| [`docs/AGENT-EVALUATIONS.md`](docs/AGENT-EVALUATIONS.md) | Suites d'évaluation agentique et structurée, seuils `p50`/`p95` et garde-fous anti-régression |
| [`docs/USER-WORKSPACE.md`](docs/USER-WORKSPACE.md) | L'espace utilisateur `/app` : demandes et missions guidées, approbations, historique et compétences d'équipe |
| [`docs/EXEMPLES.md`](docs/EXEMPLES.md) | Exemples de prompts par capacité, ce que l'agent refuse, et une démonstration de cinq minutes |
| [`docs/GUIDE-COMPLET-AGENT.md`](docs/GUIDE-COMPLET-AGENT.md) | Synthèse pédagogique et rigoureuse : toutes les caractéristiques, leur usage, ce qu'elles améliorent et leurs limites |
| [`docs/guide/README.md`](docs/guide/README.md) | Guide pédagogique Word sans prérequis : rôles, cycle de supervision, 26 algorithmes, gains et limites |

## 🧪 Tests

```bash
./mvnw verify
```

La suite de tests tourne sans réseau ni secret. Dont un test d'intégration MCP qui monte un **vrai** serveur
streamable-HTTP derrière un bearer et fait passer le client réel par le handshake, `tools/list`,
`tools/call`, `resources/list` et `resources/read` — le transport est exercé, pas simulé.

La CI construit en plus l'image Docker et la teste — le conteneur doit démarrer **sans aucun serveur
MCP joignable**, refuser un appel non authentifié, et servir un appel authentifié — puis monte une
vraie stack compose (`compose/smoke.yml` : l'agent et un serveur MCP factice) et vérifie que l'agent
découvre le serveur, son outil, et l'appelle à travers le réseau avec le bearer partagé.

## 🗺️ Stack

| Composant | Version |
|---|---|
| Java | 21 |
| Spring Boot | 4.2.0 |
| Spring AI | 2.1.0 |
| Modèle | Anthropic, passerelles compatibles OpenAI (OpenRouter, Ollama, vLLM, llama-server) + routage par tâche |
| MCP | `spring-ai-starter-mcp-client` — stdio, SSE, streamable-HTTP |

## 📖 Lui donner ce que votre équipe sait

Les outils MCP disent ce qui **est** dans le cluster. Ils ne disent pas ce que votre équipe **sait** :
la convention de nommage des topics, le runbook d'une DLQ qui se remplit, pourquoi `demo.orders`
garde 7 jours. Activez la base de connaissance et chaque question y est cherchée d'abord, les
passages pertinents étant ajoutés au prompt.

```bash
curl -X POST localhost:8081/api/agent/knowledge \
  -H "Authorization: Bearer $KEX_AGENT_API_KEY" -H 'Content-Type: application/json' \
  -d '[{"text":"demo.orders garde 7 jours — exigence d audit, ticket OPS-412.",
        "metadata":{"source":"runbook"}}]'
```

Elle est livrée **éteinte** : la recherche exige un modèle d'embeddings, une infrastructure que
l'agent n'impose pas pour démarrer. [`docs/CONNAISSANCE.md`](docs/CONNAISSANCE.md) donne les trois
façons d'en fournir un, et la route `GET` qui exécute exactement la recherche que le modèle voit —
une réponse décevante se diagnostique donc contre la base, elle ne se devine pas.

## 🛡️ Chaîne d'approvisionnement

Chaque image de release est construite depuis un commit tagué et publiée pour `linux/amd64` sur
Docker Hub et GHCR avec son SBOM, après un scan de vulnérabilités de l'image même qui va partir. Le build émet lui-même un SBOM CycloneDX (`target/classes/META-INF/sbom/`), la
CI impose les en-têtes de licence, le format et un plancher de couverture, CodeQL tourne par pull
request et chaque semaine, OpenSSF Scorecard chaque semaine, et Dependabot surveille Maven, Actions
et Docker. Chaque GitHub Action est épinglée par SHA de commit.

## 🤝 Contribuer

[`CONTRIBUTING.md`](CONTRIBUTING.md) pour la marche à suivre et les règles de la maison,
[`SECURITY.md`](SECURITY.md) pour signaler une faille — en privé, jamais en issue.

---

### Des agents qui agissent — et qui en répondent.

Si vous pensez que les agents IA doivent se servir de vrais outils, expliquer leurs décisions et
rester sous contrôle opérationnel, **mettez une étoile au projet et aidez à dessiner ce que devrait
être une IA agentique digne de la production.**

## 📄 Licence

GPL-3.0-or-later — voir [LICENSE](LICENSE).

## Prévisions TimesFM

**Pilotage → Prévisions** lit les prévisions persistées d'Argos Explorer via cinq outils MCP en lecture seule.
Choisissez l’environnement et la métrique autorisée, consultez historique, Q10/Q50/Q90, qualité réalisée,
baselines et dépassements prédits, puis préparez une conversation avec l’agent.
SHADOW, prévisions expirées et replis restent explicites ; Argos Supervisor ne lance ni inférence ni activation.
Consultez le [guide d’intégration et d’exploitation](docs/TIMESFM.md) pour la configuration et les limites de portée.

Le dashboard affiche les risques à venir ; les aides expliquent modes et scores, les ressources
liées ouvrent topics, groupes et processus, et l’actualisation à 60 s reste facultative.
L’assistant de création de processus propose une série autorisée et enregistre l’association sans redémarrage. La fiche processus permet aussi de gérer les liens
et d’examiner risques, échéances et qualité réalisée. Le YAML reste un export facultatif. Voir les [exemples de prompts et du wizard](docs/EXEMPLES.md#timesfm--démonstration-et-prompts-opérationnels).

## Fiabilité et tâches durables

- [Évaluations et seuils de régression](docs/AGENT-EVALUATIONS.md)
- [Vérification indépendante des actions](docs/ACTION-VERIFICATION.md)
- [Plans durables, approbations et reprise](docs/DURABLE-TASKS.md)
- [Politiques d’invocation et sélection des outils](docs/TOOL-CONTROLS.md)

La console Tâches distingue le plan proposé, son approbation, son exécution et sa réussite mesurée.
Les mutations incertaines sont réconciliées sans rejeu. Les tâches et la sélection des outils s’activent explicitement.
Après mise à jour, déclarer les véritables lectures avec `kex.agent.tools.rules.<name>.read-only=true`
pour conserver les réessais MCP transitoires ; les outils non classés ne sont plus rejoués automatiquement.

Les tâches sont éteintes par défaut : l'écran **Tâches** le dit alors et nomme la variable,
`KEX_AGENT_TASKS_ENABLED=true`.

## Espace utilisateur

Ouvrez `/app` pour une interface simple. L’accueil **Mon travail** regroupe les demandes en cours, les décisions et les derniers résultats, avec un état de fraîcheur. Le suivi affiche la dernière activité reçue et signale une minute sans nouvelle information, sans conclure à une panne du serveur. Les résultats réunissent conclusion, sources datées, limites et prochaine action. Les approbations expliquent le périmètre exact, les effets possibles et les limites du retour arrière avant les décisions séparées d’approbation et de lancement.

Fonctions disponibles : demandes libres, demandes guidées, compétences approuvées,
suivi en direct, sources et historique récent. La console experte reste à `/`. Les deux interfaces
proposent un accès réciproque. Voir le [guide utilisateur](docs/USER-WORKSPACE.md) pour les droits,
la portée de l’historique et la distinction entre réponse reçue et réussite vérifiée.

Les clarifications guidées proposent des réponses au choix ; les résultats distinguent constats, incertitudes et prochaine action. Les formulaires de compétences affichent les paramètres, préconditions et vérifications attendues. Les détails techniques du traitement restent dépliables.

L’espace utilisateur permet aussi aux rôles OPERATOR/ADMIN de valider des plans enregistrés par le serveur, avec approbation et lancement séparés. Les favoris sont isolés par compte et conservés sur ce navigateur ; une relance préparée revérifie les compétences et crée une nouvelle conversation uniquement après envoi.


Le centre de notifications propose des préférences pour les résultats, précisions nécessaires et approbations attendues. Les alertes du navigateur nécessitent une autorisation explicite et ne contiennent aucun détail de demande. Elles fonctionnent tant que la page reste ouverte.


L’espace utilisateur propose un contexte processus/période/environnement avec aperçu des fichiers texte, une vue des interventions attendues, un bilan de fin, un historique serveur privé entre appareils et un catalogue de compétences organisé par besoin. L’historique respecte le compte, le locataire et les autorités authentifiées ; il utilise des fichiers locaux atomiques ou JDBC avec le profil shared-memory. Retrouver une demande ne relance jamais son prompt.


Un guide de premier usage explique demande, résultat et approbation, avec trois exemples choisis parmi les compétences disponibles et les demandes guidées. Chaque exemple prépare le formulaire sans le lancer. Le guide peut être rouvert ; son masquage est conservé par compte et locataire sur ce navigateur.

Des missions guidées (`/api/agent/workspace/missions`) accompagnent aussi les opérateurs par profil avec une rubrique de preuves structurées et des badges d'équipe.

## Stack complète avec TimesFM

Pour lancer Kafka, Argos Explorer, PostgreSQL, TimesFM et Argos Supervisor ensemble :

```sh
bin/forecast-stack.sh
```

[Configuration et démarrage](docs/FORECAST-STACK.md).

## Contexte et spécialistes de diagnostic

Résultats d’outils paginés, compaction des conversations, spécialistes de diagnostic en lecture seule et découverte progressive enrichissent le harness gouverné existant. Chaque fonction est désactivée par défaut et conserve les permissions du locataire et les budgets partagés. Voir [la configuration et les limites](docs/HARNESS-CONTEXT.md).

## Orchestration multi-agents A2A v1.0.1

Argos Supervisor implémente le protocole **Agent2Agent (A2A) v1.0.1** (JSON-RPC 2.0 sur HTTP + SSE) en complément de MCP, sans céder aucun invariant de gouvernance :

- **Client & registre d'agents gouverné** (`/api/agent/a2a/agents`) — stockage fichier chiffré ou PostgreSQL (`shared-memory`), approbation `ADMIN` explicite liée à la destination (une carte qui déplace son URL JSON-RPC repasse en attente), découverte gouvernée (`/discover`, toujours `UNTRUSTED` avant validation), protection SSRF (`Redirect.NEVER`, métadonnées du nuage toujours fermées), lectures bornées, disjoncteur dédié (`a2a-agent-<id>`) et en-têtes anti-boucles.
- **Serveur A2A v1.0 en lecture seule** (`kex.a2a.server.enabled=false` par défaut) — publie une carte publique `GET /.well-known/agent-card.json` et un seul point d'entrée JSON-RPC, `POST /api/agent/a2a/v1` (`SendMessage`, `SendStreamingMessage` en SSE sur la même URL, `GetTask`, `CancelTask`, `SubscribeToTask`). Les noms antérieurs à la 1.0 et `POST /api/agent/a2a/v1/stream` restent servis pour les pairs Argos Supervisor ≤ 0.43.
- **Délégations durables & missions multi-agents** (`/api/agent/a2a/delegations`, `/api/agent/a2a/missions`, `/api/agent/a2a/missions/stream`) — suivi isolé par locataire avec empreintes SHA-256, enveloppe `UntrustedText`, orchestration séquentielle/parallèle et métriques Micrometer (`/api/agent/a2a/metrics`).
- **Intégration Control Center** — **Agents A2A** dans *Flux & intégrations* et **Délégations A2A** dans *Tâches*.

Voir [l'architecture et la roadmap A2A](docs/A2A-ROADMAP.md), [la configuration A2A](docs/CONFIGURATION.md#protocole-a2a-v101-kexa2a) et [l'observabilité A2A](docs/OBSERVABILITE.md#protocole-a2a-v101).

## Routage multi-modèle, supervision en 2 temps et assistant Flink SQL

- **Routeur de modèles par tâche (`kex.models.*`)** — oriente `CHAT`, `TRIAGE`, `DIAGNOSTIC`, `REASONING`, `CODING`, `SQL`, `EXTRACTION` et `SUMMARIZATION` entre plusieurs endpoints avec filtrage par capacités, disjoncteurs Resilience4j isolés (`agent-model-<endpoint>`), routage Canary déterministe, Shadow Replay *Mode A* asynchrone sous budget `kex-shadow` dédié et traces `RoutingDecision` dans le chat et Configuration.
- **Supervision en 2 temps (`kex.agent.supervision.two-phase-reasoning`)** — sépare optionnellement la collecte d'outils MCP (`DIAGNOSTIC`) de la synthèse JSON pure (`REASONING`), tout en conservant chaque anomalie ancrée aux appels d'outils de phase 1 pour les endpoints sans appel d'outil.
- **Assistant Flink SQL gouverné** — `POST /api/agent/kafka/sql/assist` (et le volet dédié dans **Flux & intégrations → Flux Kafka**) génère des requêtes Flink SQL sous le profil `SQL` puis exécute une boucle déterministe bornée de validation MCP en lecture seule (`VALIDATE`/`EXPLAIN`), sans jamais rien exécuter automatiquement.
- **Banc d'évaluation local compatible OpenAI** — `scripts/evals-run.sh` / `scripts/evals-run.ps1`, latences `p50`/`p95` et suite `kex-reasoner-v1` ; voir [la feuille de route du routage de modèles](docs/MODEL-ROUTING-ROADMAP.md) et [les évaluations d'agent](docs/AGENT-EVALUATIONS.md).

## Investigations à états (Évolution 3)

Optionnel (`kex.agent.investigation.enabled=false` par défaut), un moteur d'investigation à checkpoints transforme une alerte en diagnostic gouverné :

- **Machine à états explicite** — `OPEN → HYPOTHESES → COLLECTING → EVALUATING → DIAGNOSED → CONFIRMING → VERIFYING → CLOSED`, `ESCALATED` en sortie ; checkpoints sur fichier ou PostgreSQL (`V16`), bornés par un budget d'investigation.
- **Confiance calculée** — le score se compte sur les appels d'outils cités que le harnais a réellement observés, jamais déclaré par le modèle ; une action N2/N3 attend toujours un humain (`POST /api/agent/investigations/{id}/confirm`).
- **Trois compartiments de mémoire** — épisodique (incidents clos, nettoyés, `V17`), procédurale (runbooks approuvés) et sémantique (topologie déclarée confrontée au cluster), servis par les outils locaux `memory_search_similar_incidents`, `memory_get_validated_runbook` et `memory_get_topology`.
- **Corrélation d'alertes** — une seconde alerte sur le même nœud ou un voisin, dans la fenêtre, se rattache à l'investigation ouverte au lieu d'en ouvrir une autre.

Voir [la feuille de route Évolution 3](docs/EVOLUTION-3-AIOPS-ROADMAP.md) et [la configuration](docs/CONFIGURATION.md#kexagentinvestigation-évolution-3-phase-1).

## Supervision applicative (AMIS v3.0)

Optionnel (`kex.agent.amis.enabled=false` par défaut), **AMIS** raccorde Argos Supervisor à des sources Prometheus, Alertmanager et webhooks hétérogènes multi-tenants sans céder aucun invariant d'isolement ni de sûreté :

- **Push & Pull durcis** — endpoints webhook opaques 128 bits avec rotation double-clé et anti-rejeu HMAC-SHA256 (`202 Accepted`), protection SSRF et `Redirect.NEVER` en sortie, validation AST `PromqlGuard` injectant `enforced_label_matchers`, disjoncteurs Resilience4j (`amis-prom-*`) et bulkheads par source, et réconciliation Push/Pull derrière un verrou `CycleLock`.
- **DSL déclaratif anti-ReDoS et gouvernance à quatre yeux** — JSON Pointer (RFC 6901) + transformations sur liste blanche exécutées sur **RE2/J** (temps linéaire), cycle de vie strict (`DRAFT → TESTED → SHADOW → ACTIVE → DEPRECATED → RETIRED`) empêchant l'auto-promotion, cache des parseurs compilés et proposition assistée en `DRAFT` (`POST /api/v1/monitoring/formats/unknown/{hash}/propose-mapping`) depuis un échantillon anonymisé `<tool_result trust="untrusted">`.
- **Cycle de vie déterministe, Outbox shardée et pont Supervisor** — verrouillage à 256 bandes par `(tenantId, canonicalKey)` garantissant une séquence `instanceSeq` monotone et la garde anti-désordre, outbox 16 shards à baux avec relais Kafka optionnel, pont `AmisAlertIntakeBridge` transmettant `ALERT_FIRING` / `ALERT_RESOLVED` à `AlertIntake` tout en ignorant strictement `SILENCED`, `INHIBITED` et `REPLAY`, et adaptateur `AmisPrometheusClientAdapter` + évaluation ENF parallèle sur Virtual Threads (`NaN`/vide ne vaut jamais `0` ni `OK`).
- **RBAC dédié et vue chargée à la demande** — six rôles cloisonnés (`MONITORING_VIEWER`, `MONITORING_OPERATOR`, `MONITORING_ADMIN`, `PARSER_ADMIN`, `RAW_PAYLOAD_READER`, `MONITORING_SERVICE`), migrations PostgreSQL `V23`–`V24` sous `shared-memory`, journal d'audit chaîné SHA-256, agrégats SQL sans requêtes N+1 et vue **Supervision AMIS** 5 onglets chargée paresseusement dans la Control Center.

Voir [la spécification AMIS v3.0](docs/ARGOS-SUPERVISION-AMIS.md), [la configuration AMIS](docs/CONFIGURATION.md#supervision-applicative-amis-kexagentamis), [l'observabilité AMIS](docs/OBSERVABILITE.md#supervision-applicative-amis-argos_amis_) et [le guide complet](docs/GUIDE-COMPLET-AGENT.md#8-supervision-applicative-amis-v30-multi-prometheus-alertmanager-dsl-sûr-et-performances).
