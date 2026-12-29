<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="site/img/brand/supervisor-dark.svg">
  <img src="site/img/brand/supervisor.svg" alt="Argos Supervisor" width="96">
</picture>

# Argos Supervisor

### Monitor. Detect. Correlate. Act.

**Cessez de demander à l'IA de deviner. Donnez-lui de vrais outils, et gardez le dernier mot.**

[![CI](https://github.com/devdownin/Kex-anHarness/actions/workflows/ci.yml/badge.svg)](https://github.com/devdownin/Kex-anHarness/actions/workflows/ci.yml)
[![CodeQL](https://github.com/devdownin/Kex-anHarness/actions/workflows/codeql.yml/badge.svg)](https://github.com/devdownin/Kex-anHarness/actions/workflows/codeql.yml)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/devdownin/Kex-anHarness/badge)](https://scorecard.dev/viewer/?uri=github.com/devdownin/Kex-anHarness)
[![Java 21](https://img.shields.io/badge/Java-21-orange)](pom.xml)
[![Spring Boot 4.2.1](https://img.shields.io/badge/Spring_Boot-4.2.1-6DB33F?logo=springboot&logoColor=white)](pom.xml)
[![Spring AI 2.1.1](https://img.shields.io/badge/Spring_AI-2.1.1-6DB33F)](pom.xml)
[![MCP](https://img.shields.io/badge/MCP-stdio_·_SSE_·_streamable--HTTP-5A45FF)](docs/MCP.md)
[![A2A](https://img.shields.io/badge/A2A-v1.0.1_JSON--RPC_%2B_SSE-0EA5E9)](docs/A2A-ROADMAP.md)
[![Docker Hub](https://img.shields.io/docker/v/compagnonsdudev/kex-agent-ai?logo=docker&logoColor=white&label=Docker%20Hub&sort=semver)](https://hub.docker.com/r/compagnonsdudev/kex-agent-ai)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-F38D18.svg)](LICENSE)

[Site](https://devdownin.github.io/Kex-anHarness/) · [De l'alerte à l'action](#de-lalerte-à-laction) · [Qui décide de quoi](#qui-décide-de-quoi) · [Démarrage rapide](#démarrage-rapide) · [AMIS](#amis--une-seule-entrée-pour-toutes-vos-alertes) · [Sous le capot](#sous-le-capot) · [Documentation](#documentation) · [English](README.md)

</div>

---

Il est 3 heures du matin. Trois alertes tombent, dont deux parlent de la même chose. Quelqu'un doit comprendre ce qui est cassé, ce qui a changé, et si relancer ce service est sans danger.

Argos Supervisor est un agent IA conçu pour ce moment-là. Il réunit les faits avec de vrais outils, montre les preuves derrière chaque hypothèse et propose une action. **Vous l'approuvez, ou non.** Chaque étape est consignée.

![Centre d'opérations d'Argos Supervisor : processus surveillés, alertes et décisions en attente d'une personne](site/img/overview.png)

## De l'alerte à l'action

```mermaid
flowchart LR
    S["Alertes, métriques,<br/>Kafka, déploiements"] --> C["Corréler<br/>les signaux liés"]
    C --> H["Enquêter<br/>hypothèses et preuves"]
    H --> D["Diagnostiquer<br/>la confiance est calculée"]
    D --> P{"Une personne décide"}
    P -- "approuver" --> X["Agir, puis vérifier"]
    P -- "refuser, avec un motif" --> L["Consigné<br/>comme retour"]
    X --> J["Piste d'audit"]
    L --> J
```

| Étape | Ce que fait l'agent | Ce qu'il ne fait jamais |
|---|---|---|
| **Surveiller** | Suit les processus métier que vous déclarez, à la demande ou selon un calendrier | Afficher du vert quand un état n'a pas pu être lu : il dit `UNKNOWN` |
| **Détecter** | Lit le retard, les rebuts, les métriques Prometheus et les prévisions | Changer une mesure absente en zéro |
| **Corréler** | Regroupe les alertes liées par la topologie ou par le temps, avec les déploiements récents à côté | Présenter une corrélation comme une cause établie |
| **Enquêter** | Éprouve des hypothèses, pas à pas, dans un budget d'appels, de jetons et de temps | Noter sa propre confiance : le score est calculé depuis les résultats d'outils enregistrés |
| **Agir** | Propose l'appel exact, le simule, attend, l'exécute, en vérifie l'effet | Envoyer ce qu'un modèle a écrit à un outil d'écriture sans une personne |

Le moteur d'enquêtes est facultatif : activez-le avec `kex.agent.investigation.enabled`.

![Une enquête : hypothèses, confiance calculée et preuves de chacune](site/img/investigations.png)

## Qui décide de quoi

Chaque action porte un niveau de risque. C'est lui qui fixe la règle, quelle que soit la confiance du modèle.

| Niveau | Exemple | Règle |
|---|---|---|
| **N0** | Lire une métrique, expliquer une requête | L'agent peut le faire |
| **N1** | Changer un niveau de journal | Réversible : seul uniquement si vous avez accordé cette autonomie, sinon il vous attend |
| **N2** | Redémarrer un déploiement | Toujours une personne, et un plan de retour arrière |
| **N3** | Purger un topic, altérer un schéma | Jamais fait par l'agent, même approuvé |

Approuvez depuis la console, depuis Slack avec des retours signés, ou depuis un téléphone avec l'application Argos Pocket. Teams, l'e-mail et les webhooks portent les notifications. La personne qui approuve une proposition de supervision n'est jamais celle qui l'applique.

![Une action et une proposition de supervision, toutes deux en attente d'une personne](site/img/proposals.png)

## Quand il aide

- **Un incident et trop d'alertes.** Obtenez une vue regroupée, les causes probables classées, et les preuves pour les contester.
- **Une question sur le cluster, en langage courant.** *« Le retard de ce groupe augmente-t-il ? »* La réponse cite l'outil qui l'a mesuré, et peut montrer les chiffres en tableau ou en courbe sous le texte (`KEX_UI_A2UI_ENABLED=true`).
- **Une alerte qui change de mains.** Prenez-la en charge, laissez une note, passez-la à un collègue. Elle garde la même identité jusqu'à sa résolution, et n'est jamais dite résolue tant que son processus n'a pas été mesuré.
- **Laisser un agent agir, dans des limites.** Ouvrez une capacité à la fois, suivez la piste d'audit, élargissez quand la confiance est là.
- **Plusieurs serveurs Prometheus et Alertmanager.** Réunissez-les en une seule entrée, quelle que soit la forme de leurs messages.
- **Plusieurs agents sur une mission.** Combinez serveurs MCP et agents A2A, chacun approuvé par un administrateur avant usage.

## Démarrage rapide

À côté d'un [Argos Explorer](https://github.com/devdownin/Kafkaexplorer) déjà lancé, serveur MCP activé :

```bash
docker run --rm -p 8081:8081 \
  -e ANTHROPIC_API_KEY=sk-ant-... \
  -e KEX_AGENT_API_KEY=choisir-un-secret \
  -e KAFKA_EXPLORER_URL=http://host.docker.internal:8080 \
  -e EXPLORER_MCP_AUTH_TOKEN=le-jeton-defini-sur-explorer \
  compagnonsdudev/kex-agent-ai:latest
```

Vous partez de zéro ? Ceci lance Kafka, Argos Explorer, Argos Architect et l'agent. Le premier démarrage construit les deux derniers :

```bash
git clone https://github.com/devdownin/Kex-anHarness.git && cd Kex-anHarness
cp .env.example .env        # renseigner KEX_AGENT_API_KEY, EXPLORER_MCP_AUTH_TOKEN et une clé de modèle
docker compose up -d
```

Ouvrez **`http://localhost:8081`** pour le centre d'opérations, ou **`/app`** pour l'espace utilisateur, et saisissez votre `KEX_AGENT_API_KEY`. La console est en français.

Anthropic, OpenAI, Google Gemini, Mistral AI, OpenRouter et les moteurs locaux comme Ollama ou vLLM conviennent. Des modèles différents peuvent servir des tâches différentes.

## AMIS : une seule entrée pour toutes vos alertes

AMIS, le Monitoring Integration Service, est un module interne d'Argos Supervisor. Il est désactivé par défaut (`KEX_AGENT_AMIS_ENABLED=true` l'active) et se branche sur la supervision que vous avez déjà.

- **Plusieurs serveurs Prometheus.** Requêtes en lecture seule, contrôlées avant de partir, chaque locataire restant sur ses propres données.
- **Alertmanager et webhooks maison.** Authentifiés, limités en taille, et réconciliés pour rattraper une notification perdue.
- **Des formats que personne n'avait prévus.** Un message inconnu est mis de côté et une correspondance est ébauchée d'après sa structure. Un second administrateur doit la promouvoir avant qu'elle compte.
- **Des messages bruts conservés sans risque.** Expurgés avant stockage par défaut, ou chiffrés, et lisibles par un seul rôle dédié.

![AMIS : sources Prometheus et webhooks avec leur état](site/img/amis.png)

Spécification complète : [`docs/ARGOS-SUPERVISION-AMIS.md`](docs/ARGOS-SUPERVISION-AMIS.md).

## Sous le capot

```mermaid
flowchart LR
    MCP["Serveurs MCP<br/>Kafka, code, documents"] --> CORE
    PROM["Prometheus"] --> AMIS
    AM["Alertmanager<br/>et webhooks"] --> AMIS
    AM --> CORE
    subgraph SUP["Argos Supervisor · :8081"]
        AMIS["AMIS<br/>(facultatif)"] --> CORE["Moteur de supervision<br/>et d'enquête"]
        CORE --- GOV["Niveaux de risque,<br/>approbations, audit"]
        GOV --- UI["Console, REST, A2A"]
    end
    CORE --> LLM["Modèle de votre choix"]
    CORE -. "facultatif" .-> PG["PostgreSQL"]
    UI --- PEOPLE["Opérateurs"]
```

| Couche | Technologies |
|---|---|
| **Runtime** | Java 21, Spring Boot 4.2, Spring AI 2.1 |
| **Protocoles** | MCP (client, et serveur sur demande), A2A v1.0.1, A2UI 1.0 |
| **Sûreté** | Resilience4j, RE2/J, clés API ou OIDC, données personnelles et secrets masqués avant le modèle |
| **Stockage** | Mémoire et fichiers par défaut, PostgreSQL pour partager l'état entre instances et chaîner la piste d'audit |
| **Interface** | Console web sans étape de build |

**Ce qu'il laisse à d'autres.** Argos Supervisor ne stocke pas de métriques, ne route pas d'alertes et n'interroge pas Kafka lui-même. Prometheus et Alertmanager gardent leur rôle ; Kafka est lu par un serveur MCP.

### Principaux points d'entrée de l'API

| Besoin | Endpoint |
|---|---|
| Poser une question | `POST /api/agent/chat`, ou `/api/agent/chat/stream` |
| Lire la supervision et les décisions | `/api/agent/supervision/*` |
| Ouvrir une enquête depuis Alertmanager | `POST /api/agent/investigations/alerts` |
| Envoyer un webhook à AMIS | `POST /api/v1/ingestion/webhooks/{endpointId}` |
| Connecter un autre agent | `/.well-known/agent-card.json` et `POST /api/agent/a2a/v1` |

Tout ce qui agit seul ou ouvre une porte est **désactivé par défaut**. Tous les réglages : [`docs/CONFIGURATION.md`](docs/CONFIGURATION.md).

## Feuille de route

| Statut | Capacité |
|---|---|
| **Disponible** | Supervision et approbations, suivi des alertes, enquêtes (agent unique), cœur d'AMIS, MCP, A2A, routage des modèles |
| **En cours** | Évaluer les enquêtes avec de vrais modèles, et mesurer le temps jusqu'au diagnostic |
| **Planifié** | Agents d'enquête spécialisés, remédiation à faible risque avec contrôles différés, stockage objet et tests de charge pour AMIS |
| **À l'étude** | Approuver une action depuis le chat, enrichir la topologie avec les traces OpenTelemetry |

## Documentation

La plupart des guides sont en français.

| Je veux… | À lire |
|---|---|
| Découvrir l'agent sans prérequis | [`docs/guide/README.md`](docs/guide/README.md) |
| Le comprendre en profondeur | [`docs/GUIDE-COMPLET-AGENT.md`](docs/GUIDE-COMPLET-AGENT.md) · [`docs/ARCHITECTURE-LOGICIELLE.md`](docs/ARCHITECTURE-LOGICIELLE.md) |
| Brancher des outils et les encadrer | [`docs/MCP.md`](docs/MCP.md) · [`docs/CARTE-OUTILS.md`](docs/CARTE-OUTILS.md) · [`docs/TOOL-CONTROLS.md`](docs/TOOL-CONTROLS.md) |
| Suivre le moteur d'enquêtes | [`docs/EVOLUTION-3-AIOPS-ROADMAP.md`](docs/EVOLUTION-3-AIOPS-ROADMAP.md) |
| Connecter d'autres agents | [`docs/A2A-ROADMAP.md`](docs/A2A-ROADMAP.md) |
| Choisir et router les modèles | [`docs/MODEL-ROUTING-ROADMAP.md`](docs/MODEL-ROUTING-ROADMAP.md) |
| Surveiller l'agent lui-même | [`docs/OBSERVABILITE.md`](docs/OBSERVABILITE.md) |
| Connaître les règles qui le fondent | [`docs/PIEGES.md`](docs/PIEGES.md) · [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) |

## Contribuer

Lisez [`CONTRIBUTING.md`](CONTRIBUTING.md) et le [`CODE_OF_CONDUCT.md`](CODE_OF_CONDUCT.md), puis vérifiez votre changement :

```bash
./mvnw spotless:apply && ./mvnw verify
```

## Licence et statut

Développement actif : voir [`CHANGELOG.md`](CHANGELOG.md) et [`SECURITY.md`](SECURITY.md). [GNU General Public License v3.0 ou ultérieure](LICENSE). Argos Supervisor s'appelait Kex : le dépôt `Kex-anHarness`, les images `kex-agent-ai` et les réglages `kex.*` gardent ce nom.

---

Argos Supervisor fonctionne avec n'importe quel serveur MCP. Dans la [suite ARGOS](https://github.com/devdownin/Argos), il transforme aussi les contrats exportés par Argos Architect en supervision, une fois qu'une personne les a approuvés.
