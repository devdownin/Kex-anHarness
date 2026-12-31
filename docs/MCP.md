# MCP, de zéro

> Guide d'[Argos Supervisor](../README.fr.md), de la [suite ARGOS](https://devdownin.github.io/Argos/).

Pour déclarer des anomalies de gare à partir des preuves d'audit et des événements récupérés,
voir [l'intégration mcpautoroute](AUTOROUTES.md) : connexion optionnelle, rapprochement avec la gare,
préservation de la source, garde de version et vérification de propagation.

## Revues opérationnelles Kafka

Pour une demande portant sur la configuration des topics, le lag ou les DLQ, l'agent
dispose de procédures de lecture intégrées. Elles s'appuient sur les outils
d'Argos Explorer `kex_topic_configuration`, `kex_topic_policy_review`,
`kex_consumer_lag_trend` et `kex_dlq_review`
en complément des diagnostics déjà présents. La configuration et les réplicas se
lisent avec les exigences du cluster concerné ; un topic sans groupe consommateur
n'est pas automatiquement orphelin. Une politique de topic n'est appliquée que si
elle est configurée pour l'environnement demandé. Le premier relevé de lag n'a pas
de tendance ; un volume partagé configuré dans Argos Explorer permet de retrouver
le relevé sur une autre instance ou après redémarrage. Une DLQ est échantillonnée,
sans retraitement automatique ; ses liens source, retry, surveillance et runbook
sont déclarés par l'opérateur et doivent être vérifiés dans les systèmes concernés.

Les six outils que l'agent avait demandés à l'Explorer
([EXPLORER-OUTILS-PROPOSES.md](EXPLORER-OUTILS-PROPOSES.md)) sont branchés :

| Outil | Où l'agent s'en sert |
|---|---|
| `kex_catch_up_estimate` | Cycle de supervision et procédure « impact métier » : le retard se résorbe-t-il avant l'échéance déclarée ? Son `verdict` fait foi ; `NOT_ESTIMABLE` au premier appel est attendu |
| `kex_pending_business_keys` | Même procédure : « au moins N commandes » quand `exhaustive` vaut `false`, avec la clé métier du hint du processus, jamais devinée |
| `kex_consumer_progress` | Vérificateur de `RESTART_CONSUMER` : relevé de référence avant l'action, preuve après ([ACTION-VERIFICATION.md](ACTION-VERIFICATION.md)) |
| `kex_cluster_health` | Plusieurs processus dégradés au même cycle : la cause commune à écarter d'abord. `UNKNOWN` n'est pas `HEALTHY` |
| `kex_recent_changes` | « Qu'est-ce qui a changé ? » : une corrélation dans le temps, rien avant `observedSince` |
| `kex_dlq_replay` | Jamais par le modèle (`governed-only` par défaut) : seule la capacité `REPLAY_MESSAGES`, simulée puis approuvée, l'appelle |

Les quatre premiers et le cinquième ont un rôle dans la table SRE de l'investigation
(`kafka.estimate_catch_up`, `kafka.count_pending_business_keys`, `kafka.verify_consumer_progress`,
`kafka.get_cluster_health`, `kafka.list_recent_changes`) ; le rejeu n'en a pas, une écriture ne
servant pas la collecte. Le contrat vivant (`KafkaExplorerLiveContractTest`) vérifie la forme des
champs que l'agent lit dès que l'image de l'Explorer les sert, et saute avant.

Ces procédures intégrées sont du code versionné. Les compétences créées ou importées
par un utilisateur suivent toujours le circuit de proposition et de validation humaine.

Ce document est pédagogique : il part du problème, explique le protocole, puis montre comment
brancher un serveur sur cet agent et comment en écrire un.

## Le problème que MCP résout

Un modèle de langage ne sait que ce qu'il a lu à l'entraînement, plus ce qu'on lui met dans le
prompt. Demandez-lui *« combien de messages dans demo.orders ? »* et il produira une réponse
plausible — c'est-à-dire fausse, avec aplomb.

La parade est le **tool calling** : on décrit au modèle des fonctions qu'il peut demander, il
répond « appelle `list_topics` », le programme exécute, renvoie le résultat, le modèle continue.
Chaque intégration était jusqu'ici du code sur mesure, à réécrire pour chaque modèle et chaque
application.

**MCP (Model Context Protocol)** normalise ce contrat. Un serveur MCP déclare ce qu'il sait faire ;
n'importe quel client MCP le découvre et l'utilise, sans code d'intégration. Ce que l'agent y gagne :
brancher Argos Explorer coûte ici **six lignes de YAML**, pas un module.

## Ce qu'un serveur MCP expose

| Primitive | Ce que c'est | Qui décide de l'utiliser |
|---|---|---|
| **Tools** | Des actions : `kex_list_topics`, `kex_sql_query` | Le modèle |
| **Resources** | Des données adressables par URI : `kafka://cluster/topics` | L'application |
| **Prompts** | Des gabarits de prompts réutilisables | L'utilisateur |

Cet agent consomme les **tools** (automatiquement présentés au modèle), les **resources**
(exposées en REST, pas injectées dans le prompt) et les **prompts** (rendus à la demande depuis la
console). Un serveur n'est pas obligé d'avoir les trois ; Argos Explorer et Argos Architect les ont.

## Les trois transports

```mermaid
flowchart LR
    subgraph local["Sur la même machine"]
        AG1[Agent] <-->|stdio<br/>processus enfant| S1[Serveur MCP]
    end
    subgraph remote["Sur le réseau"]
        AG2[Agent] <-->|streamable-HTTP<br/>POST /mcp| S2[Serveur MCP]
        AG2 <-.->|SSE<br/>hérité| S3[Serveur MCP]
    end
```

| Transport | Quand | Configuration |
|---|---|---|
| **stdio** | Le serveur est un exécutable local ; l'agent le lance comme processus enfant | `spring.ai.mcp.client.stdio.connections` |
| **streamable-HTTP** | Le serveur est un service réseau. C'est le transport HTTP actuel | `…streamable-http.connections` |
| **SSE** | Transport HTTP historique, encore servi par des serveurs anciens | `…sse.connections` |

Les trois sont disponibles ici sans dépendance supplémentaire : `spring-ai-starter-mcp-client`
apporte le client et les transports basés sur le `HttpClient` du JDK.

## Brancher un serveur

### Un serveur local (stdio)

```yaml
spring:
  ai:
    mcp:
      client:
        stdio:
          connections:
            filesystem:
              command: npx
              args: ["-y", "@modelcontextprotocol/server-filesystem", "/data"]
              env:
                LOG_LEVEL: info
```

`filesystem` est la **clé de connexion** : c'est elle qui adresse le serveur dans l'API
(`/api/agent/mcp/servers/filesystem/...`), pas le nom que le serveur annoncera.

### Un serveur distant (streamable-HTTP)

```yaml
spring:
  ai:
    mcp:
      client:
        streamable-http:
          connections:
            kafka-explorer:
              url: http://localhost:8080
              endpoint: /mcp
```

### Un serveur authentifié

Le transport de Spring AI ne porte pas d'en-têtes dans ses propriétés. L'agent ajoute donc :

```yaml
kex:
  mcp:
    bearer-tokens:
      - url-prefix: http://localhost:8080
        token: ${EXPLORER_MCP_AUTH_TOKEN}
```

`Authorization: Bearer …` n'est posé que sur les requêtes dont l'URI commence par `url-prefix`.
C'est délibéré : un customizer s'applique à toutes les connexions HTTP, et sans ce filtre le jeton
d'un serveur partirait aussi vers les autres.

**Explorer en OAuth 2.1** (`explorer.mcp.auth-mode=oauth2`, Explorer PR 754) : il n'accepte plus le
jeton statique, seulement un JWT de votre fournisseur d'identité portant le scope `mcp.read` et l'audience
`explorer.mcp.oauth.resource-uri`. L'entrée prend alors `client-credentials` (`scope: mcp.read`) au lieu de
`token`. L'agent n'envoie pas le paramètre `resource` (RFC 8707) : l'audience se règle côté fournisseur
(mapper d'audience Keycloak) ou par `explorer.mcp.oauth.audience`. Sous OAuth l'Explorer reste en lecture
seule, donc `kex_dlq_replay` — et la capacité `REPLAY_MESSAGES` — n'y est pas servi. Suite prévue : le
paramètre `resource` dans `ClientCredentialsTokenSource`, et un essai de bout en bout contre un Explorer OAuth.

Un serveur qui n'attend pas de porteur nomme son en-tête avec `header` ; le jeton y part tel quel :

```yaml
      - url-prefix: ${SPECTRALLM_URL:}
        token: ${SPECTRA_API_KEY:}
        header: X-API-Key
```

### Argos RAG (anciennement SpectraLLM)

[Argos RAG](https://github.com/devdownin/SpectraLLM) expose un serveur MCP en lecture seule :
`spectra_search` (passages et scores, sans appel au LLM), `spectra_read_document` (relecture de la
révision exacte citée avec curseur), `spectra_ask` (réponse RAG avec ses sources),
`spectra_list_documents`, `spectra_preview_document`, `spectra_status`.
À côté des outils d'Argos Explorer, l'agent peut suivre un enregistrement dans le cluster et le
retrouver dans la documentation indexée.

**L'agent en garde quatre** : `spectra_search`, `spectra_read_document`, `spectra_list_documents` et
`spectra_preview_document`. `spectra_ask` est refusé par défaut, parce qu'il fait rédiger la réponse
par le LLM d'Argos RAG. On aurait alors deux modèles en série, un coût doublé, et des sources que
l'agent ne fixe plus lui-même. `spectra_search` rend les mêmes passages sans appel de modèle.
`spectra_status` est refusé aussi : il sert au diagnostic d'un opérateur (`spectra-mcp-probe`
ci-dessous), pas à une réponse.

Lorsque les dossiers d'Argos Architect (`myarchitec rag-export`) et les retours d'expérience
d'Argos Supervisor (`kex.agent.rag-feedback.enabled=true`) sont synchronisés dans Argos RAG
(voir [Argos `docs/rag-sync.md`](https://github.com/devdownin/Argos/blob/main/docs/rag-sync.md)),
`spectra_search` accepte les filtres optionnels `componentId` et `docType` (`DEX`, `DAT`, `DAA`,
`SPEC`, `ADR`, `PR_IMPACT`, `POSTMORTEM`, `RUNBOOK`…). Pendant une investigation AMIS ou d'alerte,
`InvestigationRunner` :

- oriente automatiquement l'agent sur le `component_id` / `service` de l'alerte, son `DEX` et ses
  `POSTMORTEM` / `RUNBOOK` avant d'élargir ;
- **corrèle les déploiements récents** : lorsque `kex_deployment_events` (famille de preuves
  indépendante `deployments`) et/ou `kex_recent_changes` sont autorisés, le harnais impose
  d'explorer l'hypothèse d'une régression de release sur une fenêtre de 2 h, puis recoupe tout
  déploiement détecté avec `spectra_search(componentId=..., docType="PR_IMPACT")` pour identifier
  immédiatement les contrats ou topics modifiés par le commit ;
- **avertit sur la fraîcheur documentaire (`STALE` / `MISSING`)** : [`DocFreshnessService`](../src/main/java/com/kex/agent/manifest/DocFreshnessService.java)
  compare en lecture seule le `argos_commit_sha` indexé dans Argos RAG (`GET /api/sources/argos-freshness`)
  au commit du manifeste en vigueur ; si le `DEX` indexé est en retard, un avertissement explicite
  est injecté dans la collecte pour que l'agent recoupe avec les observations runtime plutôt que
  de suivre une procédure obsolète.

Dans le sens retour (**Supervisor → Argos RAG**), `kex.agent.rag-feedback.enabled=true`
exporte automatiquement au format canonique `argos-rag-doc/v1` (masqué via `ToolOutputScrubber`)
chaque incident issu d'une investigation `CLOSED` (`docType=POSTMORTEM`) et chaque compétence
`APPROVED` (`docType=RUNBOOK`, supprimée si retirée). Un administrateur peut aussi déclencher une
réconciliation complète via `POST /api/agent/rag-feedback/export` (`GET /api/agent/rag-feedback/status`).

Le refus est une règle `kex.agent.tools.rules` (voir [TOOL-CONTROLS.md](TOOL-CONTROLS.md)). Il
s'applique au modèle comme aux appels directs de la console. Pour le lever :
`KEX_SPECTRA_ASK_DENIED=false` ou `KEX_SPECTRA_STATUS_DENIED=false`.

Côté Argos RAG : `SPECTRA_MCP_ENABLED=true` et une `SPECTRA_API_KEY` — sans clé, son `/mcp`
répond 503. Depuis le dépôt Argos Explorer, `compose/spectra-hub.yml` + `compose/spectra-hub.mcp.yml`
en démarrent un.

Côté agent :

```bash
SPECTRALLM_URL=http://host.docker.internal:8089 SPECTRA_API_KEY=… \
  docker compose -f docker-compose.yml -f compose/spectrallm.yml up -d
```

La surcouche ajoute la connexion `spectrallm` par variables d'environnement plutôt que dans
`application.yml`, pour qu'une installation sans SpectraLLM n'ait pas un serveur injoignable dans
sa liste. La clé part en `X-API-Key` (entrée déjà déclarée dans `application.yml`, inerte tant
que `SPECTRALLM_URL` est vide) : SpectraLLM ne lit pas `Authorization`. Hors Docker, déclarer la
connexion comme celle d'Argos Explorer ci-dessus, avec la clé `spectrallm`.

Les trois projets partagent un plan de ports — 8080 Argos Explorer, 8081 l'agent, 8088/8089
interface/API SpectraLLM, 9092 Kafka — si bien que cette pile et celle d'Argos Explorer
tournent côte à côte sans réglage : l'API Spectra y est publiée sur 8089. Pour les trois dans une
seule pile, `compose/ecosystem.yml` du dépôt Argos Explorer (voir la section Écosystème du
README).

Pour vérifier, dans l'ordre où les choses peuvent casser :

1. **SpectraLLM sert-il `/mcp` ?** Depuis le dépôt Argos Explorer,
   `docker compose -f compose/spectra-hub.yml -f compose/spectra-hub.mcp.yml --profile probe run --rm spectra-mcp-probe`
   ouvre une session et liste ses outils. Un `404` y signifie une image antérieure à 0.10.0.
2. **L'agent le voit-il ?** `GET /api/agent/mcp/servers` doit lister une connexion `spectrallm`
   avec `initialized: true` et les quatre outils `spectra_*` autorisés ; `reportedToolCount` compte
   aussi les deux refusés, que le serveur annonce. Absente : la surcouche n'est
   pas appliquée.
   Présente mais vide : l'URL n'est pas joignable depuis le conteneur de l'agent
   (`host.docker.internal` désigne l'hôte, pas un autre conteneur).
3. **Un `401` côté SpectraLLM** : la clé envoyée diffère de la sienne, ou `SPECTRALLM_URL` ne
   correspond pas au préfixe de l'URL réellement appelée — la clé n'est posée que sur les
   requêtes dont l'origine et le chemin commencent par ce préfixe, pour ne jamais fuiter vers un
   autre serveur.

### Argos Architect

[Argos Architect](https://github.com/devdownin/myarchitect) est déclaré **par défaut** sous la connexion
`myarchitec` (`MYARCHITEC_MCP_URL`, défaut `http://localhost:8090/mcp`, ou `http://myarchitec-mcp:8090`
dans `docker-compose.yml`). Il apporte l'audit d'architecture logiciel, l'AST `tree-sitter`, la détection
des dettes/cycles/EOL et la découverte des spécifications fonctionnelles et techniques (`01`/`02`/`03`).

- **Gouvernance par défaut :** `run_static_analysis`, `run_architecture_rules` (`KEX_GOVERN_MYARCHITEC_EXEC=true`)
  et les décisions humaines `set_human_review`, `apply_human_review`, `apply_batch_review`,
  `review_dat_decision` et `manage_dat_mapping` (`KEX_GOVERN_MYARCHITEC_REVIEW=true`) sont retirés au
  modèle (`governed-only: true`) : il ne peut ni statuer ni déroger seul sur un constat. Les outils d'analyse en lecture seule (`bootstrap_audit`, `discover_topology`,
  `extract_spec_surfaces`, `repository_inventory`, etc.) restent accessibles à l'agent.
- **Outils exposés :** `docker-compose.yml` démarre Argos Architect avec
  `--toolsets essential,argos,kafka`, soit 56 outils sur 72, dont 49 pour le modèle une fois la gouvernance
  appliquée. Les autres (`analyze_ast`, `analyze_debt_hotspots`, `compare_audits`, `dependency_graph`…), et les
  vues A2UI de ces trois derniers, reviennent avec `MYARCHITEC_TOOLSETS=all`. Une image 0.8.1 ou antérieure ne
  connaît pas `essential` et l'ignore sans le dire : elle ne garderait qu'une dizaine d'outils, d'où `all` là aussi.
- **Gros résultats :** un relevé de code dépasse vite les 12 000 caractères laissés au modèle. La pile garde la
  suite relisible par pages ([HARNESS-CONTEXT.md](HARNESS-CONTEXT.md#résultats-consultables)).
- **Surcouche externe :** pour pointer vers un serveur Argos Architect déjà lancé sur l'hôte et activer
  son cache lecture seule, utiliser `docker compose -f docker-compose.yml -f compose/myarchitec.yml up -d agent`
  avec `MYARCHITEC_MCP_URL` et `MYARCHITEC_MCP_AUTH_TOKEN`.
- **Compétences nativement importables :** `myarchitec-mcp` expose 14 compétences (`software-architecture-audit`,
  `software-specification-discovery`, les 6 `spec-*` et 6 transverses, dont `project-dossiers` pour le DAA, le DAT
  et le DEX) via `kex://skills` et `skill://{name}/SKILL.md`
  (`POST /api/agent/skills/import/myarchitec`, toujours en file `PENDING`). Après une
  mise à jour d'Argos Architect, relancer l'import puis approuver : le texte approuvé avant ne change pas seul.
- **Vues et livrables :** `KEX_UI_A2UI_ENABLED=true` met en forme les résultats de 19 outils et relaie les
  documents produits ; déjà réglé dans `compose/myarchitec.yml`. Détail dans
  [`A2UI-ROADMAP.md`](A2UI-ROADMAP.md#argos-architect--laudit-darchitecture).

### Administrer les serveurs depuis la console

La vue **Intégrations** de la console ajoute des connexions sans redémarrer. L'assistant teste le
handshake et découvre les outils avant tout enregistrement. Il permet ensuite de désactiver,
modifier, rafraîchir, diagnostiquer ou retirer le serveur, de limiter les outils présentés au
modèle, et de les associer à des capacités métier.

Dans **Connexions MCP → Détails**, chaque service présente son objectif déclaré, ses paramètres
requis ou facultatifs, un exemple à adapter et le contrat complet. Les informations sont récupérées
à la sélection, même pour une connexion désactivée, sans l'activer pour l'agent. L'état de récupération
est distinct de l'état d'activation : chargement, informations récupérées, aucun service exposé,
aucun service autorisé ou échec de connexion avec relance.

Les permissions Argos Supervisor et les effets déclarés par le serveur sont présentés séparément. Une annotation
de lecture ou d'effet destructif reste une déclaration ; une absence d'annotation est affichée
comme un effet non précisé. Un outil déclaré destructeur n'est pas offert au modèle tant qu'aucune
règle ne le classe ([TOOL-CONTROLS](TOOL-CONTROLS.md)). **Utiliser ce service** prépare un prompt dans le chat avec la connexion,
le service et les paramètres à compléter, en conservant le brouillon existant. Le bouton n'envoie
aucun message et n'exécute aucun outil ; une connexion désactivée doit être activée par un
administrateur avant que l'agent puisse l'utiliser.

La fiche présente également les **ressources**, leurs **modèles d'URI** et les **prompts du serveur**,
avec les arguments requis ou facultatifs de ces derniers. La découverte respecte les capacités
annoncées et parcourt les pages du catalogue ; elle ne lit aucun contenu de ressource et ne lance
aucun prompt. Une catégorie non proposée est distinguée d'une liste vide.

Le dernier catalogue complet est conservé **en mémoire côté serveur**, avec sa date de récupération.
Rouvrir la fiche réutilise ce catalogue ; **Actualiser le catalogue** force une nouvelle découverte.
Si celle-ci échoue, les dernières informations restent visibles avec leur date d'origine et un
état obsolète explicite. Ce cache disparaît au redémarrage d'Argos Supervisor ; une modification de la connexion,
une rotation de ses secrets ou son retrait l'invalide. Les permissions sur les outils sont vérifiées
à chaque restitution. L'API conserve `GET /api/agent/mcp/servers/{connection}/preview` et accepte
`?refresh=true` pour forcer l'actualisation.

Les connexions **déclarées dans la configuration** (Argos Explorer, Argos Architect) ont la même fiche :
ressources, prompts, **Diagnostic** et **Actualiser les outils**, qui fait aussi relire la liste au modèle.
Leur fiche relit le serveur à chaque ouverture ; s'il ne répond plus, le dernier catalogue reste affiché
comme obsolète. Les modifier se fait dans la configuration : la console n'en montre pas les boutons, et
l'API répond `409`.

Les connexions de la console restent en mémoire tant que `KEX_MCP_STORAGE_KEY` est vide. Une fois
cette clé définie, la configuration complète — en-têtes, bearer et environnement compris — est
écrite sous forme chiffrée et authentifiée AES-GCM dans `.kex/mcp-servers.enc` (chemin surchargeable
par `KEX_MCP_STORAGE_PATH`). L'export JSON exclut toujours les secrets et l'import laisse les
connexions désactivées jusqu'à leur reconfiguration.

Un transport stdio lance un processus sur la machine de l'agent. Il est donc refusé par défaut,
même à un administrateur. Les commandes permises doivent être énumérées explicitement :

```bash
export KEX_MCP_STDIO_ALLOWED_COMMANDS=npx,uvx
```

Les arguments ne passent jamais par un shell et l'environnement transmis est limité aux valeurs
configurées, en plus de la liste minimale héritée par le SDK MCP.

### Compétences Agent Skills d'Argos Explorer et Argos Architect

Argos Explorer (depuis la 2.9) et **Argos Architect** publient leurs compétences en ressources MCP : un
catalogue `kex://skills` (nom, description, URI et empreinte SHA-256 de chaque `SKILL.md`) et un gabarit
`skill://{name}/SKILL.md` qui rend les octets publiés. La fiche de la connexion propose
**Découvrir les compétences** : **Lire le SKILL.md** affiche le texte, **Proposer à Argos Supervisor** (ou le bouton
d'import groupé) l'importe en revue `PENDING`.

L'import se fait côté serveur — `POST /api/agent/skills/import/{connection}`, réservé à `ADMIN`,
`?name=…` répétable pour n'en prendre que certaines (`McpSkillImporter`). Pour chaque entrée, Argos Supervisor :

1. refuse un nom ou une URI hors de la convention `skill://{nom}/SKILL.md` ;
2. écarte les compétences d'ingénierie `kafkaexplorer-*` (réparer la CI de l'Explorer, publier sa
   version : sans objet pour un cluster) ;
3. lit le `SKILL.md`, **recalcule SHA-256 et la taille sur les octets reçus** et refuse tout écart
   avec le manifeste ;
4. **compare le frontmatter du fichier, champ par champ, avec celui de l'entrée** et refuse toute
   différence : l'empreinte prouve que les octets sont ceux du manifeste, pas que l'entrée décrit ce
   fichier ;
5. propose le texte en `PENDING`, portée `DOMAIN`, avec pour **déclencheurs** les mots du nom sans
   « kafka » (et leur équivalent français quand la forme change : `forecast` → `prévision`) ;
6. ne repropose pas un texte déjà en revue ou approuvé (`KNOWN`), ni un texte qu'un humain a écarté
   (`JUDGED`).

La réponse donne un constat par compétence (`PROPOSED`, `KNOWN`, `JUDGED`, `SKIPPED`, `REFUSED`),
et l'audit garde qui a importé. **Importer n'active rien** : la compétence attend l'approbation d'un
administrateur dans la file de revue habituelle, et n'accorde aucun droit d'outil — ses appels restent
soumis aux règles d'Argos Supervisor et à celles du serveur source. Un serveur sans `kex://skills` répond `409`
(« pas de catalogue ici » n'est pas « aucune compétence »), un serveur sans ressources `501`.

**L'extension Skills (SEP-2640) sur une connexion 2026-07-28.** Quand `server/discover` déclare
`io.modelcontextprotocol/skills`, les entrées viennent de `skills/list` plutôt que de `kex://skills` ;
le reste — fichier lu par `resources/read`, empreinte, frontmatter, revue — est identique. Le client
2026 du SDK n'envoie pas de méthode d'extension : `McpSkillsExtensionClient` envoie `skills/list` en
JSON-RPC, avec les en-têtes et le `_meta` du protocole, la pagination, et l'en-tête d'authentification
calculé par la règle de `kex.mcp.bearer-tokens`. Le titre d'une compétence importée porte son serveur
d'origine (« … (serveur MCP kafka-explorer) ») : deux serveurs peuvent publier le même nom, et c'est
ce titre que l'index des compétences montre au modèle. Un `allowed-tools` déclaré n'accorde rien :
Argos Supervisor n'a pas de droit d'outil attaché à une compétence, seules ses règles d'outils en accordent.

### Prompts d'Argos Explorer

L'Explorer publie six prompts qui décrivent un enchaînement d'outils : `kex_incident_triage`
(`key`, `window`), `kex_dlq_postmortem` (`queue`, `window`), `kex_onboard_domain` (`prefix`),
`kex_schema_drift_check` (`topic`, `baselineSchema`), `kex_flow_health` (`prefix`) et
`kex_forecast_analysis` (`metricId`). La fiche du serveur les liste avec leurs arguments ; **Rendre le
prompt** appelle `POST /api/agent/mcp/servers/{connection}/prompts/{name}` (corps : table des
arguments) et affiche le texte, à copier dans le chat.

Rendre un prompt **n'exécute rien**, ni chez l'Explorer ni chez Argos Supervisor : le texte part dans la
conversation comme toute demande. Argos Supervisor vérifie les arguments requis contre la liste que le serveur
annonce avant de demander le rendu : un prompt rendu avec un trou partirait tel quel, et le modèle
comblerait le trou lui-même.

### Découvrir des serveurs depuis des registres externes

Au-delà des deux entrées curées de `GET /api/agent/mcp/catalog` (GitHub en lecture seule,
Microsoft Learn), `GET /api/agent/mcp/catalog/discover` interroge des registres tiers pour
proposer des candidats non pré-vérifiés par le projet — chacun noté par un calcul de confiance
déterministe plutôt que jugé par le modèle, pour rester reproductible et testable comme toute
autre règle de sécurité de l'agent. Le registre officiel est activé par défaut ; la source Docker
reste optionnelle. Pour modifier ce comportement :

```bash
export KEX_MCP_CATALOG_DOCKER_ENABLED=true
export KEX_MCP_CATALOG_OFFICIAL_REGISTRY_ENABLED=false # désactiver le registre officiel
```

| Source | Ce qu'elle expose |
|---|---|
| Docker MCP Catalog (`hub.docker.com/v2/repositories/mcp/`) | Adoption (tirages, étoiles), fraîcheur ; chaque image `mcp/<nom>` est construite par Docker à partir du dépôt soumis — c'est ce que la note retient pour la provenance de cette source, sans dépendre d'un champ de dépôt que cette API n'expose pas |
| Registre officiel MCP (`registry.modelcontextprotocol.io/v0/servers`) | Dépôt source, paquets déclarés (npm, pypi, cargo, oci, nuget, mcpb), variables d'environnement requises, points d'accès distants, statut et date de mise à jour |

**Note de confiance sur 100**, dix critères pondérés, calculée pour chaque candidat par
`McpTrustScoreCalculator` :

| Critère | Poids |
|---|---|
| Éditeur officiel / identité vérifiée | 20 |
| Provenance source → build vérifiable | 15 |
| Signature / attestation de l'artefact | 10 |
| SBOM disponible | 10 |
| Analyse CVE / dépendances | 10 |
| Projet activement maintenu | 10 |
| Permissions minimales | 10 |
| Outils et effets de bord documentés | 5 |
| Isolation / conteneur disponible | 5 |
| Réputation / adoption | 5 |

Un critère qu'aucune source ne mesure reste `UNKNOWN` — ni compté ni traité comme un échec, même
principe que `Coverage` pour les relevés Kafka. Signature, SBOM et analyse CVE restent `UNKNOWN`
pour tout candidat aujourd'hui : aucune des deux sources branchées ne porte ce signal ; « Éditeur
officiel » n'est retenu que pour un dépôt explicitement ajouté à
`kex.mcp.catalog.trust.trusted-publisher-repositories` (vide par défaut) — le deviner depuis un
nom d'organisation inventerait une confiance que personne n'a accordée.

**Six critères éliminatoires**, indépendants du score, refusent l'installation côté serveur
(`403`) quel que soit le total obtenu — un candidat disqualifié garde sa note affichée, mais
`POST .../install` la refuse toujours :

- binaire sans dépôt source ni paquet issu d'un registre public reconnu ;
- plus de `kex.mcp.catalog.trust.max-required-secrets` secrets requis, ou un nom de variable
  jugé disproportionné (`broad-credential-keywords`) ;
- un argument ou une valeur par défaut qui désigne la racine du système de fichiers ;
- une invocation shell sans paquet de registre public identifié derrière ;
- un point d'accès distant sans en-tête d'authentification déclaré ;
- un point d'accès distant sans description exploitable.

**Installer un candidat** (`POST /api/agent/mcp/catalog/discover/{source}/{id}/install`, `ADMIN`,
`{"connection":"...","bearerToken":"..."}` si requis) rejoue le même `register` que l'ajout manuel
— connexion créée désactivée, testée par un vrai handshake. Deux formes seulement, en attendant
l'introduction d'une correspondance générale pour les autres types de paquets :

- un candidat avec un **point d'accès distant** s'enregistre en transport HTTP ; un modèle d'URL
  (`{variable}`) ou une requête/fragment dans l'URL sont refusés (`400`) plutôt que mal traduits ;
- un candidat **conteneurisé** (source Docker, ou paquet `oci` du registre officiel) s'enregistre
  en transport stdio, `docker run --rm -i <image>` — et exige donc `docker` dans
  `kex.mcp.runtime.allowed-stdio-commands`, comme toute autre commande stdio : la note de confiance
  n'est jamais un raccourci vers cette liste blanche.

### Vérifier

```bash
curl -H "Authorization: Bearer $KEX_AGENT_API_KEY" \
     localhost:8081/api/agent/mcp/servers
```

```json
[{"connection":"kafka-explorer","serverName":"kafka-explorer-mcp","version":"0.1.0",
  "protocolVersion":"2025-11-25","initialized":true,
  "tools":[{"name":"kex_list_topics","description":"…"}]}]
```

Une connexion qui ne sert pas ses outils porte `outage`, avec la cause (`cause`, `message`) et le début
de la panne (`since`) :

| `cause` | Ce qu'il faut vérifier |
|---|---|
| `UNAUTHORIZED` | Le jeton : absent, erroné ou sans droit suffisant (401, 403) |
| `NOT_FOUND` | Le chemin de l'URL : aucun service MCP n'y répond (404, 405) |
| `UNREACHABLE` | Le serveur est arrêté, ou son URL est erronée |
| `NO_RESPONSE` | Le serveur accepte la connexion mais ne répond pas à temps |
| `SUSPENDED` | Le disjoncteur a coupé les appels après plusieurs échecs de suite |
| `FAILED` | Autre échec : la ligne « indisponible » des journaux porte l'erreur d'origine |

La même cause est donnée au modèle, qui doit le dire si la demande dépend de ce serveur, et à
l'appelant : `unavailableServers` dans la réponse de `/api/agent/chat`, événement `unavailable` avant le
premier jeton du flux. La console l'affiche sous la réponse et dans la fiche du serveur.

Un serveur muet ne retient pas la conversation : le premier message l'attend au plus
`kex.mcp.runtime.connect-wait` (5 s), les suivants 1 s, et la connexion se termine en arrière-plan.

## Ce qui se passe au démarrage et à chaque requête

```mermaid
sequenceDiagram
    participant A as Agent
    participant S as Serveur MCP

    Note over A: Démarrage — aucune connexion ouverte
    A->>S: initialize (au premier accès)
    S-->>A: capabilities + serverInfo
    A->>S: notifications/initialized
    Note over A,S: Connexion prête

    loop à chaque requête de chat
        A->>S: tools/list
        S-->>A: outils courants
    end
```

`tools/list` est rejoué à chaque requête : un serveur qui publie un nouvel outil est pris en compte
sans redémarrer l'agent.

### Interroger un serveur à la main : la session d'abord

Le diagramme ci-dessus n'est pas une formalité : en streamable-HTTP, `initialize` **ouvre une
session**. Le serveur répond avec un en-tête `Mcp-Session-Id`, et toute requête suivante doit le
renvoyer. Une requête `tools/list` envoyée d'emblée, sans cet en-tête, est refusée en
**`400 Bad Request`** — pas en `401`, et pas avec une liste vide. Le client Spring AI de l'agent
fait ces trois pas tout seul ; un `curl` ou un script de diagnostic doit les faire lui-même.

```bash
URL=http://localhost:8080/mcp
H=(-H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream'
   -H "Authorization: Bearer $EXPLORER_MCP_AUTH_TOKEN")

# 1. Ouvrir la session et récupérer son identifiant dans les en-têtes de réponse
SESSION=$(curl -s -D - -o /dev/null "${H[@]}" "$URL" -d '{"jsonrpc":"2.0","id":0,"method":"initialize",
  "params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"curl","version":"1"}}}' \
  | awk -F': ' 'tolower($1)=="mcp-session-id"{print $2}' | tr -d '\r')

# 2. Confirmer l'initialisation (notification : pas d'id, réponse 202 sans corps)
curl -s "${H[@]}" -H "Mcp-Session-Id: $SESSION" "$URL" -d '{"jsonrpc":"2.0","method":"notifications/initialized"}'

# 3. Enfin, la vraie question
curl -s "${H[@]}" -H "Mcp-Session-Id: $SESSION" "$URL" -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
```

Lire les codes de retour dans cet ordre évite de chercher au mauvais endroit :

| Réponse | Ce qu'elle veut dire |
|---|---|
| `401` | Le jeton manque ou est faux — le filtre d'authentification passe **avant** le transport |
| `426` | Le serveur exige TLS (`EXPLORER_MCP_REQUIRETLS`) et la requête est en clair |
| `400` | Authentification acceptée, mais requête hors session : `initialize` n'a pas été fait, ou son `Mcp-Session-Id` n'a pas été renvoyé |
| `404` | Rien n'est servi sur ce chemin : mauvaise URL, ou serveur MCP éteint |

`scripts/forecast-stack.py` suit exactement cette séquence ; il envoyait autrefois `tools/list`
directement, et le diagnostic de la pile prévisions affichait `HTTP 400` sur une pile pourtant
saine.

## Lire l'enveloppe `coverage` d'Argos Explorer

Chaque outil d'Argos Explorer répond avec la même enveloppe :

```json
{
  "data": [ ... ],
  "coverage": {
    "topicsRequested": 3, "topicsScanned": 3, "topicsNotReached": [],
    "recordsScanned": 1200, "elapsedMs": 84,
    "stopReason": "EXHAUSTED",
    "windowStart": null, "windowEnd": null, "resumeToken": null
  },
  "warnings": [],
  "truncated": false
}
```

Elle répond à une question qu'une liste seule ne peut pas trancher : **une réponse vide veut-elle
dire « rien n'existe » ou « rien dans ce que j'ai regardé » ?** Le champ qui décide est
`stopReason` :

| `stopReason` | Le relevé… | Un résultat vide prouve… |
|---|---|---|
| `EXHAUSTED` | a lu tout ce qu'il devait lire | une absence |
| `TIME_BUDGET`, `TOPIC_LIMIT`, `RECORD_LIMIT`, `CANCELLED` | s'est arrêté avant la fin | rien : le manque est peut-être dans la part non lue (`topicsNotReached` la nomme) |

**Piège : il n'y a pas de champ `complete` sur le fil.** Côté Explorer, `complete()` est une
*méthode* du record Java `Coverage` (elle vaut `stopReason == EXHAUSTED`), pas un composant du
record ; Jackson ne la sérialise donc pas. Un client qui exige un booléen `coverage.complete`
refuse toutes les réponses réelles — c'est arrivé à trois endroits de l'agent, qui jugeaient
chaque réponse « enveloppe invalide » ou « preuve incomplète ». La règle appliquée désormais :

1. `stopReason` doit valoir `EXHAUSTED` — c'est lui qui établit la complétude ;
2. si un champ `complete` est présent (un autre serveur, ou une enveloppe écrite par le modèle), il
   doit valoir le booléen `true` : il peut retirer la complétude, jamais l'accorder seul ;
3. `topicsNotReached` / `notReached`, s'ils sont présents, doivent être des listes vides.

Elle s'applique aux lectures de prévisions (`ForecastViewService`), à la vérification d'une action
([ACTION-VERIFICATION.md](ACTION-VERIFICATION.md)) et aux postconditions des tâches durables
([DURABLE-TASKS.md](DURABLE-TASKS.md)). L'analyse du cycle de supervision lit, elle, l'enveloppe
que le **modèle** rend : son schéma impose `complete`, et la règle « drapeau **et** `EXHAUSTED` »
y reste — voir « Un relevé partiel prouve une présence, jamais une absence » dans
[ARCHITECTURE.md](ARCHITECTURE.md).

## Connexions MCP 2026-07-28

Une connexion streamable-HTTP déclarée `protocol: MODERN`
(`spring.ai.mcp.client.streamable-http.connections.<clé>.protocol`) parle MCP 2026-07-28 : pas
d'`initialize` ni de session, `server/discover` à la place, l'en-tête `MCP-Protocol-Version` et les
métadonnées `_meta` sur chaque requête. Pour `kafka-explorer`, c'est `KEX_MCP_KAFKA_EXPLORER_PROTOCOL`.

Rien d'autre ne change pour l'exploitant, et c'est voulu :

- **les outils gardent leur nom.** Le générateur de noms moderne de Spring AI préfixe la
  connexion ; `ConnectionTrackingToolNames` rend à la place le nom qu'aurait donné la connexion
  2025, pour que les règles d'outils, les listes des tâches et les compétences continuent de
  s'appliquer, et rattache chaque outil à sa connexion pour le disjoncteur ;
- **le catalogue appelle la connexion comme avant** (`McpCatalogClient`) : supervision, vues
  Kafka et tâches ignorent quelle époque parle le serveur ;
- **le jeton part par la même règle** (`kex.mcp.bearer-tokens`, origine et préfixe de chemin), que
  le transport moderne lit par son propre type de customizer ;
- **les annotations déclarées restreignent toujours** : un outil que le serveur déclare mutant
  n'est pas une lecture, quelle que soit l'époque.

Les serveurs **ajoutés à chaud** depuis la console (ou par `POST /api/agent/mcp/servers`) choisissent
leur protocole de la même façon : champ `protocol` de l'enregistrement, `LEGACY` par défaut — y compris
pour un enregistrement persisté avant l'existence du champ — ou `MODERN`, réservé au transport HTTP (un
processus stdio reste en 2025). La console montre un badge « MCP 2026-07-28 » et la version réellement
négociée. Argos Supervisor y joint le serveur avec le jeton et les en-têtes de l'enregistrement, et, s'il déclare
l'extension Skills, importe ses compétences par `skills/list` à la même adresse.

**La trace de l'appelant suit.** Le contexte de trace courant part vers un serveur 2026-07-28 comme
vers un serveur 2025 (en-tête `traceparent`), mais pas par le même chemin : le client 2026 construit sa
requête sur un fil du pool réactif, où il n'y a pas de span courant, et un customizer qui l'y cherche ne
trouve rien. `McpModernTraceContext` le capture sur le fil de l'appelant et le dépose dans le
`McpTransportContext` du SDK, que le customizer de requête relit.

## Exposer Argos Supervisor comme serveur MCP

Argos Supervisor peut aussi être consommé par un autre client MCP. Cette surface est **opt-in et en lecture seule**
dans sa première phase. Les mêmes observations sont disponibles comme **tools** (`harness_status`, `harness_overview`,
`harness_alerts`, `harness_incidents`, `harness_pending_decisions`) et comme **resources** stables :
`kex://supervision/status`, `kex://supervision/overview`, `kex://supervision/alerts`,
`kex://supervision/incidents` et `kex://supervision/decisions/pending`. Elle n'expose ni lancement de cycle, ni pause, ni
approbation/rejet de décision.

Activez-la explicitement :

```bash
export KEX_MCP_SERVER_ENABLED=true
export KEX_AGENT_API_KEY="$(openssl rand -hex 32)"
```

Le point d'accès Streamable HTTP est `/api/agent/mcp-server` et réutilise l'authentification
Bearer d'Argos Supervisor. Un appelant doit avoir le rôle `OPERATOR` ou `ADMIN`. Les requêtes de navigateur
avec un en-tête `Origin` sont refusées sauf si l'origine est explicitement ajoutée à
`kex.mcp.server.allowed-origins`; les clients serveur-à-serveur sans `Origin` ne sont pas
concernés.

**Deux époques du protocole sur le même point d'accès.** Un client 2025 (`2025-03-26`, `2025-06-18`,
`2025-11-25`, négociée par défaut) ouvre une session par `initialize` et la garde par
`Mcp-Session-Id`. Un client 2026-07-28 ne fait pas de poignée de main : il appelle `server/discover`
s'il veut, puis chaque requête porte `io.modelcontextprotocol/protocolVersion` et
`io.modelcontextprotocol/clientCapabilities` dans `params._meta`, avec les en-têtes
`MCP-Protocol-Version`, `Mcp-Method` et, pour `tools/call`, `resources/read` et `prompts/get`,
`Mcp-Name`. Ce qui différerait entre en-tête et corps est refusé (`-32020`), une version inconnue rend
`-32022` avec la liste des versions servies, `ping` n'existe plus (`-32601`) et une ressource absente
répond `-32602`. Chaque résultat moderne porte `resultType: "complete"`, `serverInfo` dans `_meta`, et
les listes et lectures leur durée de mise en cache (`ttlMs`, `cacheScope: "private"`, la réponse
dépendant de l'appelant authentifié). Le client moderne du SDK Java officiel est testé contre ce point
d'accès (`KexMcpServerSdkModernInteropTest`).

Cette séparation est intentionnelle : le protocole MCP devient un adaptateur entrant vers les
services Argos Supervisor existants, pas un second moteur de gouvernance. Les opérations mutantes seront ajoutées
séparément lorsqu'elles pourront conserver les mêmes garanties d'autorisation, d'approbation et
d'audit que l'API opérateur.

## Écrire son propre serveur MCP

Le plus simple, en Java, est Spring AI côté serveur — c'est ce que fait Argos Explorer :

```java
@Component
class WeatherMcpTools {

    @McpTool(name = "get_forecast", description = "Prévisions pour une ville")
    String forecast(@McpToolParam(description = "Nom de la ville") String city) {
        return service.forecast(city);
    }
}
```

Avec `spring-ai-starter-mcp-server-webmvc`, la méthode est scannée, décrite au format JSON Schema et
servie sur `/mcp`. Trois principes valent la peine d'être repris de l'Explorer :

1. **Le garde-fou est à l'enregistrement, pas à l'invocation.** Un outil qui existe comme bean est
   listé par `tools/list` quoi que son corps refuse ensuite. Pour qu'un outil soit réellement
   indisponible, son bean ne doit pas exister.
2. **Un outil répond à une question, il ne rend pas de la matière première.** `trace_key` vaut mieux
   que six `consume_messages` que le modèle devra corréler lui-même.
3. **Une mesure qui a échoué n'est jamais zéro.** `0` est une affirmation ; publiée à un modèle,
   elle produit une conclusion fausse et confiante. `null` avec une raison est honnête.

## Pour aller plus loin

- [Spécification MCP](https://modelcontextprotocol.io) — le protocole lui-même
- [Référence Spring AI MCP](https://docs.spring.io/spring-ai/reference/api/mcp/mcp-overview.html)
- [`docs/ARCHITECTURE.md`](ARCHITECTURE.md) — comment cet agent s'en sert, et pourquoi ainsi


## Mutations gouvernées

Les mutations MCP entrantes restent désactivées par défaut. Le commutateur
`kex.mcp.server.governed-mutations-enabled` active uniquement la frontière de mutation côté
backend ; il ne crée aucun nouveau chemin d'exécution. Une mutation doit référencer une décision
existante à l'état `PENDING_APPROVAL`. L'approbation ou le rejet est alors délégué à
`SupervisionService`, qui préserve les contrôles de politique, le verrou d'exécution unique,
l'attribution à un acteur humain et la piste d'audit.

Le registre public d'outils MCP reste strictement en lecture seule tant que des outils de
mutation ne sont pas délibérément exposés dans un changement distinct. Cela dissocie l'activation
du contrat gouverné côté backend de l'élargissement de la surface MCP externe.


## Interopérabilité et mutations gouvernées

La CI rejoue une poignée de main de client MCP contre le contrat HTTP public : `initialize`,
`tools/list`, `resources/list` et `prompts/list`. Cela détecte toute dérive sur le fil
indépendamment des tests unitaires du contrôleur.

Les outils MCP modifiant l'état restent désactivés. Les contrats réservés sont
`harness_approve_decision` et `harness_reject_decision` ; ils sont protégés par
`kex.mcp.server.governed-mutations-enabled=false` par défaut et ne sont ni annoncés ni routés.
Une activation future devra acheminer une décision en attente existante via le service
d'approbation/rejet de supervision afin qu'aucun contrôle de politique, d'identité humaine,
d'audit ou de verrou d'exécution ne puisse être contourné.


## Architecture du serveur MCP et diagnostics

Le serveur entrant sépare désormais les descripteurs de protocole dans `McpServerCatalog`, tandis
que le contrôleur HTTP reste responsable du transport et de la répartition JSON-RPC. Les schémas
d'outils et de ressources sortent ainsi du code de transport.

Un appel `initialize` réussi retourne un en-tête `Mcp-Session-Id`. Argos Supervisor associe cette
session au bloc `clientInfo` déclaré par le client MCP et consigne ce libellé séparément de
l'acteur authentifié dans les métadonnées d'audit. L'authentification reste seule souveraine : un
nom déclaré par le client ne remplace jamais l'identité authentifiée.

La découverte Kafka est disponible via `kex://kafka/topics`, `kex://kafka/topics/{topic}`,
`kex://kafka/topics/{topic}/lag` et `kex://kafka/topics/{topic}/consumer-groups`. Les métadonnées
d'un topic exposent le nombre de partitions déjà fourni par la source MCP Kafka configurée. Le
contrat de sortie de `harness_diagnose_topic` est typé plutôt qu'un objet libre.

L'outil en lecture seule `harness_diagnose_process(processId)` corrèle l'instantané courant du
processus (également lisible via le modèle de ressource `kex://supervision/processes/{processId}`),
les alertes actives et les décisions en attente. Il n'exécute, n'approuve et ne rejette rien.

La suite d'interopérabilité exerce les deux versions de protocole prises en charge (`2025-11-25`
et `2026-07-28`), la négociation de session/initialisation et `server/discover`. Toute version de
protocole inconnue est rejetée à la frontière de transport.


## Lectures TimesFM

La connexion Argos Explorer fournit cinq outils canoniques : `kex_list_forecastable_metrics`,
`kex_metric_history`, `kex_forecast_metric`, `kex_list_predicted_threshold_breaches` et
`kex_get_forecast_quality`. Ils lisent des résultats persistés sans lancer d’inférence.
Les ajouter à une éventuelle liste d’outils autorisés de la connexion configurée par
`kex.agent.kafka.connection` ; conserver les restrictions d’environnements, topics et groupes.

Le catalogue est la source des identifiants de séries pour la vue Prévisions et le wizard.
Le champ facultatif `sources` annonce une provenance explicite : `definitionVersion`, `topics`,
`groups`, `complete`. Les ressources liées exigent une provenance complète et autorisée ; les
identifiants masqués par la DLP ne deviennent pas des liens. Les processus liés proviennent
de liens explicites YAML ou persistés depuis la console, jamais d’une déduction depuis les hints.

Une erreur, une série invisible ou une couverture incomplète n’équivaut pas à zéro incident.
Les dates de lecture, de génération et d’évaluation de qualité ont des sens distincts.
Voir le [guide TimesFM](TIMESFM.md) et les [exemples](EXEMPLES.md#timesfm--démonstration-et-prompts-opérationnels).

## Migration : `kex_*` devient `harness_*`

Les sept outils et le prompt de ce serveur ne portent plus le préfixe `kex_`, qu'Argos Explorer
utilise déjà pour ses propres outils : un agent branché sur les deux voyait des noms en double.

| Avant | Après |
|---|---|
| `kex_status`, `kex_overview`, `kex_alerts`, `kex_incidents` | `harness_status`, `harness_overview`, `harness_alerts`, `harness_incidents` |
| `kex_pending_decisions` | `harness_pending_decisions` |
| `kex_diagnose_topic`, `kex_diagnose_process` | `harness_diagnose_topic`, `harness_diagnose_process` |
| prompt `kex_supervision_triage` | prompt `harness_supervision_triage` |
| réservés : `kex_approve_decision`, `kex_reject_decision` | `harness_approve_decision`, `harness_reject_decision` |

Les anciens noms restent acceptés à l'appel (`tools/call`, `prompts/get`) pendant une version, mais
n'apparaissent plus dans `tools/list`. Ils seront retirés à la version mineure suivante.
