# Configuration

> Guide d'[Argos Supervisor](../README.fr.md), de la [suite ARGOS](https://devdownin.github.io/Argos/).

Toutes les propriétés, les variables d'environnement, les profils, et comment lancer l'agent
hors Docker.

## Variables d'environnement

### Obligatoires

| Variable | Rôle |
|---|---|
| `ANTHROPIC_API_KEY` *ou* `OPENROUTER_API_KEY` | Clé du fournisseur retenu — voir [Choisir le fournisseur de modèle](#choisir-le-fournisseur-de-modele) |
| `KEX_AGENT_API_KEY` | Bearer exigé sur `/api/**`. Vide, l'API répond `503` |
| `EXPLORER_MCP_AUTH_TOKEN` | Bearer du serveur MCP d'Argos Explorer, **identique des deux côtés** |

`docker compose` refuse de démarrer si l'un des deux bearers manque, plutôt que de laisser un
conteneur boucler. La clé du modèle, elle, n'est pas exigée par compose : il ne sait pas dire
« l'une ou l'autre », et l'exiger obligerait à poser une clé inutilisée. Un fournisseur retenu
sans clé est signalé au démarrage dans les logs, et chaque échange échoue jusqu'à ce qu'elle
arrive.

### Optionnelles

| Variable | Défaut | Rôle |
|---|---|---|
| `KEX_AGENT_LLM_PROVIDER` | `anthropic` | Fournisseur du modèle de conversation : `anthropic`, `openrouter`, `openai` (direct), `gemini` (Google Gemini) ou `mistral` (Mistral AI) |
| `ANTHROPIC_MODEL` | `claude-opus-5` | Modèle Anthropic en direct |
| `OPENROUTER_MODEL` | `openai/gpt-oss-120b:free` | Modèle OpenRouter, au format `fournisseur/modèle` |
| `OPENROUTER_BASE_URL` | `https://openrouter.ai/api/v1` | Toute autre passerelle compatible OpenAI se règle ici |
| `OPENAI_API_KEY` / `OPENAI_MODEL` | *(vide)* / `gpt-4o` | Clé et modèle pour OpenAI en direct (`https://api.openai.com/v1`, `KEX_AGENT_LLM_PROVIDER=openai` ou profil `openai`) |
| `GEMINI_API_KEY` / `GEMINI_MODEL` | *(vide)* / `gemini-2.5-flash` | Clé et modèle pour Google Gemini en direct (`https://generativelanguage.googleapis.com/v1beta/openai`, `KEX_AGENT_LLM_PROVIDER=gemini` ou profil `gemini`) |
| `MISTRAL_API_KEY` / `MISTRAL_MODEL` | *(vide)* / `mistral-large-latest` | Clé et modèle pour Mistral AI en direct (`https://api.mistral.ai/v1`, `KEX_AGENT_LLM_PROVIDER=mistral` ou profil `mistral`) |
| `KEX_AGENT_MODEL_TIMEOUT` | `120s` (`600s` sous les profils `ollama` et `vllm`) | Plafond d'**un** appel au modèle, flux compris — voir [Plafonds d'un appel](#plafonds-dun-appel-au-modèle) |
| `KAFKA_EXPLORER_URL` | `http://localhost:8080` | URL de l'Explorer, côté agent |
| `KEX_MCP_KAFKA_EXPLORER_PROTOCOL` | `LEGACY` | Époque du protocole MCP vers l'Explorer : `LEGACY` (2025-11-25, avec session) ou `MODERN` (2026-07-28, sans session). `MODERN` exige un Explorer qui sert les deux protocoles ([MCP](MCP.md#connexions-mcp-2026-07-28)) |
| `SPECTRALLM_URL` | *(vide)* | URL de l'API SpectraLLM, côté agent. Vide, aucune clé n'est posée — voir [MCP.md](MCP.md#spectrallm) |
| `SPECTRA_API_KEY` | *(vide)* | Clé de SpectraLLM, envoyée en `X-API-Key` aux seules requêtes vers `SPECTRALLM_URL` |
| `KEX_SPECTRA_ASK_DENIED` | `true` | Retire `spectra_ask` à l'agent : la réponse rédigée par le LLM de SpectraLLM. `spectra_search` rend les passages sans appel de modèle — voir [MCP.md](MCP.md#spectrallm) |
| `KEX_SPECTRA_STATUS_DENIED` | `true` | Retire `spectra_status` à l'agent : un outil de diagnostic pour l'opérateur, pas pour une réponse |
| `KEX_AGENT_PORT` | `8081` | Port publié de l'agent (côté hôte) |
| `EXPLORER_PORT` | `8080` | Port publié de l'Explorer |
| `KAFKA_PORT` | `9092` | Port publié du broker |
| `BIND_ADDR` | `127.0.0.1` | Interface d'écoute. `0.0.0.0` expose hors de la machine |
| `EXPLORER_IMAGE_TAG` | `2.33.1` | Version de l'image de l'Explorer. `latest` pour suivre les publications, au prix de la reproductibilité |
| `EXPLORER_IMAGE_NAMESPACE` | `compagnonsdudev` | Ou `ghcr.io/devdownin` |
| `EXPLORER_MCP_READONLY` | `true` | Laisser à `true` sauf besoin explicite d'écriture |
| `POSTGRES_PASSWORD` | *(obligatoire)* | Surcouche `compose/shared-memory.yml` : sans elle, Compose refuse de démarrer. Hors Compose, `SPRING_DATASOURCE_PASSWORD` |
| `KEX_AGENT_TRACING_SAMPLING` | `0` | Probabilité d'échantillonnage des traces. `0` : aucun export tant qu'aucun collecteur n'est déclaré |
| `KEX_AGENT_OTLP_ENDPOINT` | `http://localhost:4318/v1/traces` | Collecteur OTLP, ignoré tant que l'échantillonnage reste à `0` |

## Propriétés applicatives

### `kex.agent.*`

| Propriété | Défaut | Rôle |
|---|---|---|
| `system-prompt` | prompt outillé | Prompt système par défaut |
| `max-history-messages` | `40` | Fenêtre de mémoire, en messages par conversation |
| `max-message-characters` | `4000` | Plafond de taille d'un message **relu** des tours suivants — la fenêtre ci-dessus ne borne qu'un nombre. `0` lève la borne |
| `log-interactions` | `false` | Journalise prompts et réponses — le niveau `DEBUG` que `SimpleLoggerAdvisor` exige est déjà posé, la propriété suffit. Debug uniquement : données sensibles |
| `api-key` | *(vide)* | Bearer de l'API sous le principal anonyme `kex-agent-api`. Vide = API fermée (`503`) |
| `api-keys.<nom>` | *(vide)* | Bearers nommés, en plus ou à la place d'`api-key` : chaque nom devient le principal authentifié, donc l'acteur inscrit à l'audit de supervision |
| `api-key-roles.<nom>` | `CHAT` | Rôle d'un bearer nommé : `CHAT`, `OPERATOR`, `ADMIN`, `METRICS` (lecture de `/actuator/prometheus` seulement, pour un collecteur) ou `ALERTS` (dépôt d'alertes sur `POST /api/agent/investigations/alerts` seulement, pour un Alertmanager). La clé historique `api-key` reste administrateur |
| `api-key-tenants.<nom>` | *(le nom)* | Locataire d'une clé : l'espace où vivent ses souvenirs, compétences, charte et automatisations. Deux clés du même locataire travaillent au même endroit tout en restant deux acteurs distincts à l'audit |
| `oidc.username-claim` | `preferred_username` | Claim porteur de l'acteur inscrit à l'audit. Repli sur `sub` |
| `oidc.roles-claim` | `roles` | Claim des rôles, liste de chaînes ou chaîne séparée par des espaces |
| `oidc.role-mappings.<valeur>` | *(vide)* | Valeur du claim → `CHAT`, `OPERATOR` ou `ADMIN`. Une valeur absente est essayée telle quelle contre ces trois noms, à la casse près |
| `oidc.default-role` | `CHAT` | Rôle d'un jeton valide dont rien ne se traduit — même plancher qu'une clé absente d'`api-key-roles` |
| `oidc.tenant-claim` | *(vide)* | Claim porteur du locataire. Vide, tous les porteurs partagent `default-tenant` |
| `oidc.default-tenant` | `default` | Locataire de tous les porteurs de jeton quand `tenant-claim` est vide |
| `request-timeout` | `120s` | Attente maximale d'un échange, tours d'outils compris |
| `suggestions.enabled` | `true` (`KEX_AGENT_SUGGESTIONS_ENABLED`) | Questions de relance sous une réponse du chat. `false` : ni route `POST /api/agent/chat/suggestions`, ni appel au modèle, ni interrupteur dans la console. La console a aussi le sien, retenu par navigateur. **`false` sous les profils `ollama` et `vllm`** : sur un CPU, ce second appel après chaque réponse double l'attente. Mesure de l'usage : `kex_agent_suggestions_*` ([OBSERVABILITE](OBSERVABILITE.md#questions-de-relance)) |
| `suggestions.max` | `3` | De 1 à 3 suggestions au plus |
| `suggestions.timeout` | `30s` | Au-delà, aucune suggestion plutôt qu'une attente |
| `suggestions.max-answer-characters` | `6000` | Ce qui est relu de la réponse pour proposer une suite |
| `second-opinion.enabled` | `true` (`KEX_AGENT_SECOND_OPINION_ENABLED`) | Bouton « Second avis » sous une réponse du chat. `false` : ni route `POST /api/agent/chat/second-opinion`, ni bouton. L'appel ne part qu'au clic et compte dans le budget. Il évite le modèle qui a répondu, parmi les endpoints des routes `REASONING` puis `CHAT` |
| `second-opinion.timeout` | `60s` | Au-delà, l'absence d'avis est dite |
| `second-opinion.max-tokens` | `1500` | Plafond de l'avis |
| `second-opinion.max-answer-characters` | `12000` | Ce qui est relu de la réponse |
| `second-opinion.max-evidence-characters` | `24000` | Ce qui est relu des résultats d'outils, tous confondus |
| `tools.scrubbing.enabled` | `true` (`KEX_AGENT_TOOLS_SCRUBBING_ENABLED`) | Masque secrets et données personnelles (e-mails, cartes et IBAN à clé de contrôle juste, jetons, clés d'API, identifiants d'URL, clés privées) dans un résultat d'outil, **avant** la troncature et l'empreinte. Un motif de `denied-output-patterns` refuse toujours le résultat entier, sur le brut |
| `tools.telemetry-guard.enabled` | `true` | Neutralise les directives d'injection indirecte et ruptures de balises (`</tool_result>`, `ignore previous instructions`…) dans les sorties de télémétrie (`TelemetryInjectionGuard`), avec compteur `kex.tool.telemetry.injection.signals` |
| `tools.read-cache.enabled` | `false` (`KEX_AGENT_TOOLS_READ_CACHE_ENABLED`) | Cache partagé des lectures d'outils faites par le modèle ([HARNESS-CONTEXT](HARNESS-CONTEXT.md#cache-des-lectures-doutils)). Éteint tant qu'il n'a pas été mesuré ([AGENT-EVALUATIONS](AGENT-EVALUATIONS.md#mesurer-le-cache-des-lectures-avant-den-changer-le-défaut)) |
| `tools.read-cache.ttl.<outil>` | `align_polyglot_concepts: 5m`, `get_ontology_arbitration_brief: 2m`, `diff_architecture_runs: 5m` | Durée par outil, nom simple ou qualifié par sa connexion. Seuls les outils nommés sont servis ; `0s` déclare une lecture jamais gardée ; un outil absent vide, à chaque appel, ce que le cache tient de sa connexion |
| `tools.read-cache.bypass-tasks` | `DIAGNOSTIC, TRIAGE` | Profils qui lisent toujours la source : la supervision et les automatisations concluent sur l'état présent |
| `tools.read-cache.max-entries` | `1000` | Au-delà, la lecture la moins récemment servie part |
| `tools.read-cache.max-result-characters` | `200000` | Un résultat plus long n'est pas gardé |
| `rate-limit.enabled` | `true` | Limite de débit sur `/api/agent/chat`, `/chat/stream` et l'invocation directe `POST /mcp/servers/{connection}/tools/{tool}` — l'introspection MCP en lecture reste libre |
| `rate-limit.requests-per-minute` | `60` | Débit soutenu, **par principal authentifié** — un seau par nom d'`api-keys`, un seul avec `api-key`. Sous `shared-memory` le seau est partagé entre répliques et le seuil vaut pour l'installation ; sinon chaque réplique tient le sien |
| `rate-limit.burst` | `20` | Pointe tolérée au-delà du débit soutenu, par principal également |
| `memory.enabled` | `true` | Outils `remember_fact` / `recall_facts` (mémoire long-terme, distincte de `max-history-messages`) |
| `memory.capacity` | `200` | Souvenirs actifs conservés, le plus ancien évincé au-delà |
| `memory.max-content-length` | `500` | Un souvenir plus long est tronqué à l'écriture |
| `memory.retention` | `30d` | Au-delà, un souvenir n'est plus relu (sans être supprimé) |
| `token-budget.daily-limit` | `0` | Jetons consommés par jour, toutes conversations confondues. `0` lève la borne. Persisté ; partagé via JDBC sous `shared-memory`, réservé avant chaque tour LLM |

Les budgets par locataire et tâche, les coûts et les réservations sont détaillés dans [Mémoire vérifiée et budgets partagés](VERIFIED-LEARNING-BUDGETS.md).

### `kex.agent.architect-mission.*` (mission d'architecture)

L'agent pilote Argos Architect ([guide](MISSION-ARCHITECTURE.md)). Éteint par défaut.

| Clé | Défaut | Rôle |
|---|---|---|
| `enabled` | `false` (`KEX_AGENT_ARCHITECT_MISSION_ENABLED`) | Ouvre `/api/agent/architect/missions`, `/api/agent/architect/ontology-arbitrations` et l'encart de l'espace utilisateur |
| `connection` | `myarchitec` | Connexion MCP d'Argos Architect |
| `task` | `REASONING` (`KEX_AGENT_ARCHITECT_MISSION_TASK`) | Profil de routage du modèle |
| `max-concurrent` | `2` | Missions simultanées par instance |
| `max-steps` | `600` | Arrêt de sûreté |
| `retry-delay` | `5s` | Attente quand Argos Architect analyse encore |

### `kex.agent.architect-diff.alerts.*` (veille proactive `ARCH-DIFF`)

Règles d'alerte évaluées automatiquement via `diff_architecture_runs` à la fin d'une mission Architect lorsqu'un dossier précédent est connu pour le même composant.

| Clé | Défaut | Rôle |
|---|---|---|
| `enabled` | `true` (`KEX_AGENT_ARCHITECT_DIFF_ALERTS_ENABLED`) | Active la comparaison `ARCH-DIFF` post-mission |
| `score-delta-threshold` | `-5.0` (`KEX_AGENT_ARCHITECT_DIFF_SCORE_DELTA_THRESHOLD`) | Seuil de baisse de maturité déclenchant une alerte `SCORE_REGRESSION` |
| `alert-on-cat-regression` | `true` (`KEX_AGENT_ARCHITECT_DIFF_ALERT_CAT`) | Alerte `CAT_REGRESSION` sur dégradation du verdict CAT |
| `alert-on-contract-break` | `true` (`KEX_AGENT_ARCHITECT_DIFF_ALERT_CONTRACT`) | Alerte `CONTRACT_BREAK` si `endpoints_removed > 0` ou `topics_removed > 0` |
| `alert-on-concept-drift` | `true` (`KEX_AGENT_ARCHITECT_DIFF_ALERT_DRIFT`) | Alerte `CONCEPT_DRIFT` sur nouvelle dérive polyglotte `SL-CONCEPT-DRIFT` |

### `kex.agent.investigation.*` (Évolution 3, Phase 1)

Moteur d'investigation à checkpoints ([feuille de route](EVOLUTION-3-AIOPS-ROADMAP.md#61-état-davancement)).
Éteint par défaut : rien n'est construit tant que `enabled` vaut `false`.

| Clé | Défaut | Rôle |
|---|---|---|
| `enabled` | `false` | Construit le moteur, le `HypothesisEngine` et le dépôt de checkpoints |
| `store-path` | `.kex/investigations` | Un fichier JSON par investigation, écrit atomiquement, sur une instance unique. Sous `shared-memory`, les checkpoints vont en base (migration `V16`) et ce chemin n'est pas lu |
| `confidence-threshold` | `0.85` | Seuil qu'une hypothèse doit atteindre, score **calculé par le harnais** |
| `budget.max-tool-calls` | `12` | Appels d'outils par investigation. `0` lève la borne |
| `budget.max-tokens` | `200000` | Jetons facturés par investigation, raisonnement compris |
| `budget.max-duration` | `10m` | Durée depuis le triage. Épuisé, l'évaluation suivante escalade |
| `tenants.<locataire>.*` | *(vide)* | Mêmes trois plafonds pour un locataire ; un champ absent reprend `budget.*` |
| `documentary-tools` | `memory.search_similar_incidents`, `memory.get_validated_runbook`, `spectra_search`, `spectra_read_document`, `spectra_list_documents`, `spectra_preview_document` | Outils dont la sortie oriente sans prouver : elle ne compte pas dans un score |
| `tool-mapping.<rôle>` | *(table Argos Explorer)* | Rôle SRE → outils réels (ADR-06). Vide, la table du §5.5 |
| `read-only-tools` | *(vide)* | Noms **exposés** des outils N0 que la boucle (`POST /api/agent/investigations/{id}/run`) peut appeler, comparés tels quels par la politique de tâche. Vide, aucune collecte : la boucle escalade faute de preuve |
| `action-risks.<outil>` | *(vide)* | Niveau N0–N3 d'un outil d'action qu'une proposition peut nommer. Le niveau écrit par le modèle n'est pas lu ; un outil absent d'ici et de `read-only-tools` est traité comme N3 |
| `max-rounds` | `3` | Tours collecte-évaluation avant escalade. Au moins `1` |
| `adaptive-tool-guidance` | `false` | Injecte un classement déterministe par gain d'information / coût (`InformationGainToolAdvisor`) dans le prompt de collecte de `InvestigationRunner`, sans jamais restreindre `allowedTools` ni modifier l'ordre des définitions d'outils. À mesurer en A/B (`KEX_EVAL_ADAPTIVE_TOOL_GUIDANCE=true`) sur `BENCH-SCN-001` avant d'en changer le défaut |
| `verify-high-risk-actions` | `false` | Déclenche une passe de contre-vérification sans outil uniquement pour les actions `N2`/`N3` ou lorsque l'écart de confiance entre les deux meilleures hypothèses actives est inférieur à `0.15` (jamais sur un diagnostic `N0`/`N1` net). Écarte l'action proposée si non approuvée |
| `runbooks` | `[]` | Runbooks structurés personnalisés (`InvestigationRunbook`) fusionnés avec les 3 runbooks Kafka par défaut (`RB-KAFKA-*`), exposés sur `GET /api/agent/investigations/runbooks` avec jauge de péremption `kex.investigation.runbooks.stale` |
| `memory.store-path` | `.kex/incidents` | Mémoire épisodique : un fichier par incident clos, sur une instance unique. Sous `shared-memory`, en base (migration `V17`) |
| `memory.retention` | `365d` | Au-delà, un incident n'est plus rendu, puis il est purgé à l'écriture suivante |
| `topology.services.<service>.*` | *(vide)* | Mémoire sémantique déclarée : `owner`, `produces`, `consumes`, `consumer-groups`, `depends-on`. Kafka ne tient aucun registre de producteurs ni de dépendances aval : ils ne viennent que d'ici |
| `topology.connection` | `kafka-explorer` | Connexion MCP d'Argos Explorer, lue par `memory_get_topology` (`kex_describe_topic`, `kex_consumer_lag`), seulement si la politique les déclare en lecture seule |
| `topology.observe` | `true` | `false` : topologie déclarée seule, sans appel au broker |
| `topology.correlation` | `true` | Une alerte voisine d'une investigation ouverte devient un signal de celle-ci (ADR-08) |
| `topology.correlation-window` | `15m` | Fenêtre de ce rattachement, depuis l'ouverture de l'investigation |
| `topology.correlation-keys` | `consumer_group`, `database`, `deployment`, `service`, `topic` | Labels qui désignent un nœud. Un label d'environnement (`env=prod`) n'y est pas : il rattacherait toutes les alertes de production à la première ouverte |

#### `kex.agent.rag-feedback.*`

Export opt-in du retour d'expérience opérationnel vers Argos RAG au format Markdown `argos-rag-doc/v1` (masqué par `ToolOutputScrubber`, identité explicite uniquement) : incidents d'investigations `CLOSED` (`docType=POSTMORTEM`) et compétences `APPROVED` (`docType=RUNBOOK`, supprimées lors d'un retrait). Expose les routes `ADMIN` `GET /api/agent/rag-feedback/status` et `POST /api/agent/rag-feedback/export`.

| Clé | Défaut | Rôle |
|---|---|---|
| `enabled` | `false` | Active l'export automatique (clôture / approbation / retrait) et les routes `ADMIN` de réconciliation |
| `export-dir` | `.kex/rag-feedback` | Répertoire cible monté en lecture seule dans Argos RAG (`/rag-feedback` dans `compose.rag.yml`) |
| `include-postmortems` | `true` | Exporte les incidents `CLOSED` sous `postmortems/<component_id\| _unscoped>/INC-*.md` |
| `include-runbooks` | `true` | Exporte les compétences `APPROVED` sous `runbooks/<id>.md` |
| `prune-stale` | `true` | Supprime les fichiers orphelins lors d'une réconciliation `POST /api/agent/rag-feedback/export` |

#### `kex.agent.investigation.ingestion.*` (lot 3a)

Dépôt d'alertes au format webhook d'Alertmanager (version 4) sur `POST /api/agent/investigations/alerts`.
Exige `kex.agent.investigation.enabled`. L'authentification est celle du reste de l'API : une clé nommée
de rôle `ALERTS` (qui n'ouvre que cette route), ou un jeton OIDC obtenu par `client_credentials` dont le
rôle se traduit en `ALERTS`. Alertmanager ne signe pas ses corps, d'où l'absence de HMAC ici.

| Clé | Défaut | Rôle |
|---|---|---|
| `enabled` | `false` | Expose la route |
| `source` | `alertmanager` | Source inscrite dans la clé de déduplication |
| `auto-run` | `false` | Lance la boucle sur chaque investigation **nouvelle** ; un doublon ou un signal corrélé ne relance rien |
| `auto-run-cooldown` | `6h` | Pas de lancement automatique si la même alerte a déjà ouvert une investigation dans cette fenêtre : une investigation escaladée est close, et une alerte toujours active en rouvrirait une — avec sa boucle — à chaque `repeat_interval` |
| `max-alerts` | `50` | Au-delà, le lot est refusé en entier (413) : Alertmanager rejoue un lot refusé, une partie ignorée serait perdue. Régler `max_alerts` du récepteur en dessous |
| `ignored-labels` | *(vide)* | Labels retirés du périmètre, donc de la clé de déduplication (un identifiant de réplique Prometheus, par exemple) |

Chaque alerte du lot reçoit un résultat : `OPENED`, `DUPLICATE` (renvoi d'une alerte active),
`CORRELATED`, `CANCELLED` (résolue avant le triage), `KEPT` (résolue alors que l'investigation avance :
laissée à l'opérateur), `IGNORED` ou `REJECTED` (sans `alertname`, statut inconnu) avec sa raison. Le lot
répond 200 même si une alerte est écartée, pour qu'Alertmanager ne rejoue pas indéfiniment une alerte
illisible.

```yaml
# alertmanager.yml
receivers:
  - name: kex
    webhook_configs:
      - url: http://kex:8081/api/agent/investigations/alerts
        max_alerts: 50
        http_config:
          authorization:
            credentials_file: /etc/alertmanager/kex-alerts-token
```

```yaml
kex.agent.investigation.topology.services:
  order-api-gateway:
    produces: [orders-events]
  order-processor-service:
    owner: team-orders
    consumes: [orders-events]
    consumer-groups: [cg-order-processor]
    depends-on: [pg-orders-prod, redis-orders-cache]
```

### `kex.agent.supervision.*` (nouveautés)

Le reste de la politique de supervision (mode, autonomie, seuils, actions) est décrit dans
`docs/ARCHITECTURE.md` et dans les commentaires d'`application.yml`. Trois blocs, ajoutés pour
qu'un cycle puisse partir sans qu'un humain clique :

| Propriété | Défaut | Rôle |
|---|---|---|
| `schedule.enabled` | `false` | Départ autonome du cycle. Exige le profil `shared-memory` (verrou en base) ou `schedule.single-instance` |
| `schedule.single-instance` | `false` | L'exploitant garantit qu'une seule instance tourne : verrou local, sans base. Deux répliques qui le déclarent lanceraient chacune leur cycle — une déclaration, pas une détection |
| `schedule.interval` | `5m` | Délai entre deux tentatives — une tentative, pas forcément un cycle : une réplique qui ne tient pas le verrou repart aussitôt |
| `schedule.lock-at-most-for` | `10m` | Expiration du verrou si la réplique qui le tenait tombe en plein cycle |
| `notify.webhook-url` | *(vide)* | Débouché par défaut de `NOTIFY` sans outil MCP lié — la seule capacité qui en a un |
| `notify.webhook-token` | *(vide)* | Bearer optionnel envoyé au webhook |
| `auto-adjust.enabled` | `true` | Relève tout seul le plancher de confiance d'une capacité qui se fait rejeter plus souvent qu'approuver |
| `auto-adjust.min-samples` | `5` | Verdicts humains minimum avant de tirer une conclusion |
| `auto-adjust.min-relevance` | `0.5` | En-deçà de ce taux d'approbation, le plancher est relevé |
| `auto-adjust.increment` | `0.05` | Ce qui est ajouté à chaque relèvement, jamais au-delà de `1.0` |
| `correlation.enabled` | `true` | Signale un regroupement corrélé quand plusieurs processus sont en anomalie au même cycle |
| `correlation.min-processes` | `3` | Nombre de processus distincts à partir duquel la concomitance est signalée — une heuristique grossière, pas un diagnostic |
| `simulate-unbound-actions` | `false` | Une capacité sans outil MCP lié se résout en `SIMULATED` plutôt qu'en `FAILED` — ce que l'agent aurait fait, sans le faire, pour calibrer la confiance avant qu'un exécuteur réel n'existe |
| `analysis-parallelism` | `2` | Un cycle analyse chaque processus dans son propre échange, au plus N à la fois : chacun a son propre plafond d'appels d'outils et son propre délai. Un échec isolé passe ce processus en `UNKNOWN` sans effacer les autres ; tous en échec font un cycle en échec. Baisser à `1` sur un tiers gratuit limité en requêtes par minute |
| `actions.<CAPACITÉ>.risk` | *(non déclaré)* | Niveau N0–N3 de l'action liée. Ne fait que restreindre : `N2` n'est jamais exécutée par l'agent seul, `N3` jamais par lui, même approuvée (décision `BLOCKED`). Non déclaré, la console dit « Niveau non déclaré » et n'en devine aucun — `GET /api/agent/supervision/risks` |
| `actions.<CAPACITÉ>.simulation` | *(aucune)* | Appel préalable du même outil qui décrit l'action sans l'exécuter (`arguments`, qui l'emportent sur tous les autres — `{dryRun: true}`), à la création de la décision. `carry` recopie des valeurs de sa réponse dans l'appel réel (`planDigest: /data/planDigest`), `show` en affiche à l'humain, `decision-id-argument` passe l'identifiant de la décision comme clé d'idempotence. Une décision simulée attend toujours un humain ; une simulation en échec la rend `BLOCKED` — [ACTION-VERIFICATION.md](ACTION-VERIFICATION.md) |
| `actions.<CAPACITÉ>.verification.action-started-argument` | *(aucun)* | Argument du vérificateur qui reçoit l'instant de l'action en ISO-8601 (`since` pour `kex_consumer_progress`) |
| `actions.<CAPACITÉ>.verification.read-before-action` | `false` | Appelle le vérificateur une fois juste avant l'action, sans rien en conclure : le relevé de référence d'un serveur qui mesure entre deux de ses relevés |
| `two-phase-reasoning` | `false` | Sépare la collecte MCP (`DIAGNOSTIC`) de la synthèse structurée JSON sans outil routée vers `REASONING` (mode deux temps pour isoler le raisonnement du tool calling) |

### `kex.agent.argos.manifests.*` — manifestes de supervision ARGOS

Réception des manifestes exportés par Argos Architect (`myarchitec supervision-manifest`, publiés par
`publish-manifests`). Éteinte par défaut. Un manifeste reçu reste `PENDING` : il n'est ni appliqué
ni validé, et le plus récemment publié de son composant remplace les autres (`SUPERSEDED`).
L'empreinte `content_hash` est recalculée et doit être celle du document ; la signature Sigstore
est notée si le dépôt en a une, pas vérifiée.

Chaque manifeste neuf réassemble aussi le graphe d'architecture attendu (`GET
/api/agent/supervision/architecture/snapshots/latest`) : topics logiques, producteurs, consommateurs
et écarts entre déclarations, dont un topic consommé qu'aucun composant déclaré ne produit.

| Propriété | Défaut | Rôle |
|---|---|---|
| `enabled` (`KEX_ARGOS_MANIFESTS_ENABLED`) | `false` | `POST /api/agent/supervision/manifests` (rôle `OPERATOR` ou `ADMIN`), lecture et rattrapage |
| `repository-url` (`KEX_ARGOS_MANIFESTS_REPOSITORY_URL`) | *(vide)* | Dépôt des manifestes (`http://manifests:8080` dans la pile Argos). Vide : seul le `POST` reçoit |
| `repository-timeout` | `10s` | Connexion et lecture d'un appel au dépôt |
| `catch-up-on-startup` | `true` | Relit le dépôt au démarrage, hors du fil de démarrage : un merge publié pendant un arrêt d'Argos Supervisor est rattrapé. Aussi à la demande : `POST /api/agent/supervision/manifests/catch-up` |
| `lock-at-most-for` | `10m` | Plafond du verrou du rattrapage (`kex_supervision_lock`, ligne `argos-manifest-catch-up` sous `shared-memory`) |
| `events.enabled` (`KEX_ARGOS_MANIFESTS_EVENTS_ENABLED`) | `false` | Consommateur du topic ; exige `repository-url` et `events.bootstrap-servers`, sinon le démarrage échoue en le disant |
| `events.bootstrap-servers` (`KEX_ARGOS_KAFKA_BOOTSTRAP`) | *(vide)* | Cluster qui porte le topic |
| `events.topic` | `argos.manifests.published` | Topic compacté, clé `component_id` |
| `events.group-id` | `kex-argos-manifests` | Groupe : chaque partition va à une seule réplique, sans verrou de plus |
| `events.poll-timeout` | `5s` | Attente d'un `poll` |
| `events.retry-backoff` | `30s` | Pause avant de relire un événement dont le manifeste n'a pas pu être lu (dépôt injoignable) ; un événement ou un manifeste invalide est écarté et journalisé |

### `kex.agent.argos.proposals.*` — validation des propositions ARGOS

Chaque manifeste en vigueur devient une proposition `PROPOSED` (`GET /api/agent/supervision/proposals`).
Elle se tranche par `POST …/proposals/{id}/approve` ou `…/reject` (corps `{"reason": "…"}`, motif
obligatoire pour refuser). Décision D2, version de départ : un ADMIN, ou un principal déclaré pour le
propriétaire du composant ; celui qui approuve ne peut pas exécuter (passage à `APPLYING` refusé).

| Propriété | Défaut | Rôle |
|---|---|---|
| `owners` | *(vide)* | Pour chaque `spec.owner` des catalog-info (`team-orders`), les principaux Argos Supervisor qui le représentent (`[alice, bob]`). Sans entrée, seul un ADMIN tranche. Le principal doit aussi avoir le rôle OPERATOR pour atteindre l'API |
| `store-path` | `${user.home}/.kex-agent-ai/argos-proposals` | Dossier des propositions hors `shared-memory` ; sous ce profil, table `kex_argos_proposal` |

### `kex.agent.argos.sync.*` — réconciliation des propositions vers Explorer

Une proposition approuvée est appliquée à Argos Explorer (`POST /api/mcp/metrics/reconcile`,
qui doit être allumé là-bas par `explorer.mcp.metric-reconciliation`), puis vérifiée par relecture
de `GET /api/metrics`. Le cycle reprend ce qu'une panne a interrompu, sous le même identifiant de
commande, et compare ensuite Explorer à la dernière proposition vérifiée (`GET
/api/agent/supervision/sync/drift`). `GET …/proposals/{id}/plan` montre ce qui serait envoyé ;
`POST …/proposals/{id}/apply` applique à la main, jamais par l'approbateur. Demande aussi
`kex.agent.argos.manifests.enabled`.

| Propriété | Défaut | Rôle |
|---|---|---|
| `enabled` (`KEX_ARGOS_SYNC_ENABLED`) | `false` | Allume la réconciliation et son cycle |
| `explorer-url` (`KAFKA_EXPLORER_URL`) | `http://localhost:8080` | L'Explorer qui mesure |
| `token` (`EXPLORER_MCP_AUTH_TOKEN`) | *(vide)* | Son bearer MCP : le point d'entrée est sous `/api/mcp/**` |
| `client-credentials.token-uri`, `.client-id`, `.client-secret`, `.scope` | *(absent)* | À la place de `token`, pour un Explorer en `auth-mode: oauth2` (ARGOS A4.1) : jeton de courte durée obtenu par `client_credentials`, renouvelé avant expiration. La réconciliation est un appel non-GET sous `/api/mcp/**`, donc la portée est celle d'administration d'Explorer (`mcp.admin`). Exclusif de `token` : les deux posés, le démarrage échoue. Un jeton non obtenu est une panne reprise au cycle suivant, pas un refus |
| `managed-by` | `argos` | Marque des métriques gérées ; seules celles-là sont dépréciées ou comparées |
| `environment` (`KEX_ARGOS_SYNC_ENVIRONMENT`) | *(vide)* | Environnement observé (`prod`) : topics physiques et ENF applicables. Obligatoire, le démarrage échoue sans |
| `timeout` | `10s` | Délai d'un appel à Explorer |
| `interval` | `5m` | Cadence du cycle (appliquer, reprendre, vérifier, dérive) |
| `lock-at-most-for` | `10m` | Plafond du verrou du cycle |
| `sync-processes` (`KEX_ARGOS_SYNC_PROCESSES`) | `false` | Pousse aussi les processus issus des `flow_links` (avec topics physiques résolus pour `environment`) vers la supervision des processus d'Argos Supervisor, sans jamais écraser un processus statique ou manuel sans le même `componentId`. Expose `kex_argos_process_reconciliations_total{outcome}` et la jauge `kex_argos_managed_processes` |

### `kex.agent.argos.prometheus.*` — exigences mesurées dans Prometheus

Argos Supervisor confronte à Prometheus les ENF `data_source: prometheus` du dernier contrat approuvé de chaque
composant (`GET /api/agent/supervision/requirements`, et la console sous *Décisions & approbations*).
Il ne fait que lire. Demande aussi `kex.agent.argos.manifests.enabled`, mais pas la réconciliation
vers Explorer.

| Propriété | Défaut | Rôle |
|---|---|---|
| `enabled` (`KEX_ARGOS_PROMETHEUS_ENABLED`) | `false` | Allume le contrôle |
| `url` (`KEX_ARGOS_PROMETHEUS_URL`) | `http://localhost:9090` | Le serveur, sans `/api/v1` |
| `token` (`KEX_ARGOS_PROMETHEUS_TOKEN`) | *(vide)* | Bearer facultatif |
| `environment` (`KEX_ARGOS_PROMETHEUS_ENVIRONMENT`) | celui de `sync` | Environnement que ce Prometheus observe. Obligatoire, le démarrage échoue sans |
| `component-label` | `job` | Label dont la valeur est le `component_id`. Nommer le `job_name` de Prometheus comme le composant suffit |
| `labels` | *(vide)* | Labels ajoutés à toutes les requêtes (`env: prod`) |
| `components.<component_id>` | *(vide)* | Les labels d'un composant qui ne suit pas `component-label` |
| `timeout` | `10s` | Délai d'une requête |
| `interval` | `1m` | Cadence du contrôle |

Le vocabulaire est fermé : une ENF nomme une métrique ci-dessous, jamais une requête. Hors de cette
table, elle est `UNSUPPORTED`, avec sa raison.

| `metric` | `unit` | `aggregation` | Lu dans |
|---|---|---|---|
| `availability` | `ratio`, `%` | `avg`, `min` | `up` |
| `http_error_rate` | `ratio`, `%` | `ratio` | Réponses 5xx de `http_server_requests_seconds`, ou `http_server_request_duration_seconds` |
| `http_latency` | `ms`, `s` | `p50`, `p90`, `p95`, `p99`, `avg` | Les mêmes. Un centile demande les histogrammes (`management.metrics.distribution.percentiles-histogram.http.server.requests=true`) |
| `outbound_error_rate`, `outbound_latency` | comme HTTP | comme HTTP | `http_client_requests_seconds`, ou `http_client_request_duration_seconds` ; une erreur de connexion compte |
| `scheduled_task_error_rate` | `ratio`, `%` | `ratio` | `tasks_scheduled_execution_seconds_count` |
| `db_pool_pending` | `count` | `max`, `avg` | `hikaricp_connections_pending` |
| `heap_usage` | `ratio`, `%` | `max`, `avg` | `jvm_memory_used_bytes` / `jvm_memory_max_bytes` |
| `cpu_usage` | `ratio`, `%` | `max`, `avg` | `process_cpu_usage` |
| `log_error_count` | `count` | `sum` | `logback_events_total`, ou `log4j2_events_total` |

Les noms sont ceux de Micrometer ; les métriques HTTP se lisent aussi sous les noms d'OpenTelemetry
(ASP.NET Core). Les routes `/actuator`, `/q`, `/health` et `/metrics` ne comptent pas : elles
masqueraient les vraies requêtes. `min_coverage.min_messages` s'applique aux requêtes HTTP, aux appels
sortants et aux tâches planifiées ; `min_keys` n'est pas vérifiable ici.

#### `kex.agent.argos.prometheus.alert.*` — alerte et investigation

Allumée, une exigence non tenue ouvre une investigation et prévient l'équipe. Demande
`kex.agent.investigation.enabled` : le démarrage échoue sans.

| Propriété | Défaut | Rôle |
|---|---|---|
| `enabled` (`KEX_ARGOS_PROMETHEUS_ALERT_ENABLED`) | `false` | Allume l'alerte |
| `after` | `3` | Contrôles de suite pour alerter, puis pour dire l'exigence de nouveau tenue |
| `tenant` (`KEX_ARGOS_PROMETHEUS_ALERT_TENANT`) | `kex-agent-api` | Locataire dont les opérateurs voient l'investigation. À régler si vos clés ou votre OIDC en utilisent un autre |
| `auto-run` (`KEX_ARGOS_PROMETHEUS_ALERT_AUTO_RUN`) | `false` | Lance la boucle, donc des appels au modèle, sans attendre un opérateur |
| `auto-run-cooldown` | `6h` | Pas de second lancement automatique pour la même exigence dans cette fenêtre |

La notification part par `kex.agent.channels`, sinon par `kex.agent.supervision.notify.webhook-url`. Un
envoi en échec est retenté à chaque contrôle tant que l'exigence n'est pas tenue. Un message part au début
et un à la fin, jamais entre les deux.

Une absence de mesure ou un Prometheus illisible n'alerte pas, et ne lève pas une alerte en cours. Quand
l'exigence est de nouveau tenue, l'investigation encore à l'état reçu est annulée, sauf si d'autres
alertes s'y sont rattachées ; une investigation en cours reste à l'opérateur. Après un redémarrage, le
suivi repart de zéro : une investigation encore ouverte n'est pas doublée, mais le message de fin est perdu.

### `kex.agent.supervision.processes[].thresholds`

Seuils propres à un processus précis, en plus des seuils globaux ci-dessus. Chaque champ omis
hérite du seuil global — voir `Thresholds.withOverrides` — pas de valeur par défaut propre :

```yaml
kex.agent.supervision.processes[0].thresholds.consumer-lag: 5000
```

Un processus à faible trafic et un à fort débit ne devraient pas partager le même seuil : trop
sensible pour l'un, trop laxiste pour l'autre.

### `kex.agent.supervision.processes[].links`

Où regarder un processus de près, dans les autres applications : un topic dans Argos Explorer,
une carte, un tableau de bord. Le détail du processus dans la console les affiche sous « Voir
aussi », ouverts dans un nouvel onglet. L'agent ne devine aucune route : seuls les liens déclarés
apparaissent, et le modèle ne les reçoit jamais.

```yaml
kex.agent.supervision.processes[0].links[0].label: Topic dans Argos Explorer
kex.agent.supervision.processes[0].links[0].url: http://localhost:8080/topic/toll-events
```

Seules les URL `http` et `https` absolues sont acceptées : l'agent refuse de démarrer sur une autre
forme, dont un `javascript:` qui s'exécuterait au clic.

### `kex.agent.supervision.processes[].business`

Ce que le métier attend d'un processus, déclaré par l'exploitant. Rien n'est mesuré ici : la console
l'affiche comme déclaré (« Impact déclaré », « Criticité »), à côté de ce que les outils ont mesuré,
sur les alertes, les symptômes d'un incident et la carte d'approbation. Le modèle ne le reçoit pas :
un processus déclaré critique ne doit pas durcir son diagnostic.

| Propriété | Défaut | Rôle |
|---|---|---|
| `criticality` | *(non déclarée)* | `CRITICAL`, `HIGH`, `MEDIUM` ou `LOW`. À gravité égale, l'alerte du processus le plus critique passe devant ; une criticité non déclarée vient après les déclarées, jamais « basse » par défaut |
| `deadline` | *(aucune)* | Heure `HH:mm` à laquelle le travail du jour doit être fait. La console affiche « il reste 42 min » ou « passée depuis 1 h 15 » — l'heure, pas le travail : l'agent ne sait pas si le lot a été livré |
| `zone` | fuseau de la JVM | Fuseau de l'échéance, par exemple `Europe/Paris` |
| `impact` | *(aucun)* | Ce qu'une panne signifie pour le métier, en une phrase (200 caractères au plus) |

```yaml
kex.agent.supervision.processes[0].business.criticality: CRITICAL
kex.agent.supervision.processes[0].business.deadline: "10:00"
kex.agent.supervision.processes[0].business.zone: Europe/Paris
kex.agent.supervision.processes[0].business.impact: Commandes clients non expédiées
```

Une échéance ou un fuseau illisible empêche l'agent de démarrer plutôt que d'être ignoré. Servi
dans `business` de `GET /api/agent/supervision/overview`, avec `deadlineAt`, l'échéance du jour en
instant absolu. Les processus créés depuis la console n'en ont pas : il se déclare en configuration.

### `kex.agent.supervision.processes[].observation`

Où observer un processus, en champs typés plutôt que dans la phrase du `hint` : c'est ce que liront la
réconciliation et la conformité, qui ne peuvent pas reposer sur une phrase. Déclarée, elle passe
avant le `hint` dans le prompt du cycle, et le `hint` devient une note facultative.

| Propriété | Défaut | Rôle |
|---|---|---|
| `topics` | *(aucun)* | Topics à relever, dans l'ordre du flux s'il est connu |
| `consumer-groups` | *(aucun)* | Groupes de consommateurs du processus |
| `business-key` | *(aucune)* | Chemin de la clé métier (`$.orderId`) ; sans lui, l'agent compte des clés Kafka |
| `dlq-topic` | *(aucun)* | File de rejets du processus |
| `dlq-source-topic` | *(aucun)* | Topic dont la file de rejets reçoit les échecs ; refusé sans `dlq-topic` |
| `component-id` | *(aucun)* | Composant au sens de `catalog-info.yaml` ; jamais déduit d'un nom |

```yaml
kex.agent.supervision.processes[0].observation.topics: [orders.in, orders.validated]
kex.agent.supervision.processes[0].observation.consumer-groups: [orders-worker]
kex.agent.supervision.processes[0].observation.business-key: $.orderId
```

**Un processus déclaré avec le seul `hint` reste lu tel quel.** `MonitoredProcess.observed()` en
tire topics, groupes et clé métier quand il suit la forme documentée (`topics [a, b], consumer group
g, business key $.id`) ; rien n'est réécrit dans ce qui est stocké, et une phrase libre n'est pas
interprétée. La file de rejets et le composant ne sont jamais tirés d'un `hint`. `POST
/api/agent/supervision/processes` accepte `observation` à côté du `hint` et exige l'un des deux.

### Créer un processus depuis la conversation

Dans **Conversation → Créer avec l’assistant guidé**, renseigner le nom, l’objectif et au moins le
topic source. Les topics connus et les groupes liés au topic source sont suggérés si Argos Explorer
est disponible ; une liste incomplète ou indisponible n’empêche pas la saisie manuelle. Avant
enregistrement, vérifier l’identifiant et le `hint` proposés. Seul un principal **ADMIN** peut
confirmer **Créer ce processus**. Le processus apparaît immédiatement avec l’état `UNKNOWN`, puis
est observé au prochain cycle. Le modèle n’enregistre rien depuis un simple message de chat.

Après les topics supplémentaires, une septième question propose une **prévision TimesFM
facultative** du catalogue autorisé (environnement, métrique et identifiant de série affichés).
Un catalogue absent, tronqué ou incomplet laisse le parcours utilisable sans prévision. Le choix
ajoute la série et l’environnement au hint, sans enrôlement ni calcul de prévision.

Le diagnostic TimesFM indique connexion, disponibilité des cinq outils, couverture et séries
avec un lien vers Intégrations. Après confirmation ADMIN, le processus est créé puis son
association est enregistrée automatiquement, sans redémarrage. Un échec d’association est
signalé séparément : réessayer depuis la fiche du processus, sans le recréer.

La section **Configuration proposée du processus** conserve le YAML comme export facultatif.
Dans la fiche processus, **Associer une prévision** ajoute ou retire les associations (ADMIN,
maximum quatre). Les remplacements persistés prennent priorité sur les liens YAML uniquement
pour ce processus ; une liste vide les désactive explicitement. Voir le
[stockage et les API](TIMESFM.md#assistant-et-associations-persistées).

`GET /api/agent/supervision/processes/definitions` rend les déclarations effectives, et
`POST /api/agent/supervision/processes` (ADMIN) accepte `id`, `name`, `description` et `hint`.
L’API refuse les identifiants existants avec `409` et les entrées invalides avec `400`.

Les déclarations de `kex.agent.supervision.processes` restent valables. Les processus créés dans
la console s’ajoutent à cette liste, sans la modifier : en mono-instance ils sont conservés dans
`kex.agent.supervision.process-store-path` (par défaut
`${user.home}/.kex-agent-ai/processes.json`, `/var/lib/kex/processes.json` dans l’image Docker).
Sous le profil `shared-memory`, ils sont stockés dans PostgreSQL pour être visibles de toutes les
répliques. Prévoir la sauvegarde du volume ou de la base comme pour les autres données de l’agent.

### Fenêtres de maintenance

Pas une propriété de configuration : déclarées à l'exécution, pour un déploiement qu'on n'a pas
forcément anticipé au démarrage.

| Endpoint | Rôle |
|---|---|
| `POST /api/agent/supervision/processes/{id}/maintenance` | `{"duration":"PT2H","reason":"..."}` — le processus ne produit ni alerte ni décision jusqu'à l'échéance |
| `DELETE /api/agent/supervision/processes/{id}/maintenance` | Lève la fenêtre avant terme |

L'état réel du processus reste relevé et affiché normalement : la fenêtre mute l'alerte et la
décision, jamais l'observation.

### Suivi des alertes

Pas une propriété non plus. Une alerte garde un même épisode de son ouverture à sa résolution, avec
qui s'en occupe et ce qui a été dit. `{e}` est `handling.episodeId` d'une alerte (`GET …/alerts`).

| Endpoint (`/api/agent/supervision`) | Rôle |
|---|---|
| `POST /alerts/episodes/{e}/take` | « Je m'en occupe ». `{"expectedOwner":"alice","note":"..."}` pour reprendre l'alerte d'Alice ; `409` si le responsable n'est plus celui annoncé |
| `POST /alerts/episodes/{e}/handover` | `{"recipient":"bob","note":"..."}` — réservé au responsable, consigne obligatoire. Libère l'alerte : Bob n'en est chargé qu'en la prenant, et n'est pas prévenu |
| `POST /alerts/episodes/{e}/notes` | `{"note":"..."}`, y compris sur une alerte résolue |
| `GET /alerts/episodes/{e}` | L'épisode et son journal |
| `GET /alerts/history` | Alertes ouvertes que le dernier cycle n'a pas confirmées, puis closes (bornées par `history-size`) |

Une alerte n'est **résolue** que si un cycle a mesuré son processus sans la revoir. Processus
`UNKNOWN`, relevé incomplet, maintenance ou cycle en échec la laissent **non confirmée**, avec son
responsable. Résolue puis revenue, elle ouvre un nouvel épisode, sans responsable.

Le responsable est l'acteur authentifié, comme à l'audit : avec le seul `kex.agent.api-key`, tout le
monde porte le même nom. Des noms distincts demandent `kex.agent.api-keys` ou OIDC. Hors
`shared-memory`, le suivi vit en mémoire et se perd au redémarrage, comme les décisions.

### `kex.agent.supervision.schedule.adaptive.*`

Cadence du cycle autonome indexée sur ce que le dernier a vu. Éteinte par défaut — l'intervalle reste
alors seul maître, comme avant.

```yaml
kex.agent.supervision.schedule.adaptive:
  enabled: true
  degraded: 5m    # délai minimum entre deux cycles après une anomalie, ou après un cycle en échec
  healthy: 30m    # délai minimum quand le dernier cycle n'a rien vu
```

`interval` reste le battement : c'est lui qui rythme les tentatives, et chaque battement décide
seulement s'il y a lieu d'analyser. Une cadence unique doit choisir entre réagir vite à un incident et
ménager le budget de jetons journalier quand rien ne bouge ; ces deux délais lèvent ce compromis. Un
cycle en échec compte comme dégradé : il n'affirme rien sur l'état du cluster.

### `kex.agent.supervision.learning.*`

Ce que l'agent tire des refus humains, au-delà du plancher de confiance.

```yaml
kex.agent.supervision.learning:
  enabled: true
  min-refusals: 3   # refus concordants sur une même capacité avant de proposer quoi que ce soit
  window: 30d
```

Au-delà du seuil, une compétence candidate reprend les motifs de refus et part en revue comme toute
compétence — jamais active d'elle-même. Elle appartient à l'opérateur dont les verdicts l'ont
provoquée. Sans `kex.agent.memory.enabled`, personne n'écoute : les refus ne font alors que durcir le
plancher, comme avant.

La règle proposée est de portée `DOMAIN`, avec pour déclencheurs les noms des processus visés par les
refus : elle n'entre dans le contexte que quand la demande nomme l'un d'eux, comme le fait le prompt
du cycle pour chaque processus surveillé. Le nom de la capacité n'y sert pas de déclencheur : il ne
figure que dans le schéma de sortie du cycle, jamais dans le texte qu'on compare.

### `kex.agent.memory.skills.*`

Ce que la bibliothèque de compétences approuvées pèse dans le prompt.

```yaml
kex.agent.memory.skills:
  injected: 5                # compétences de domaine injectées par demande
  invariant-injected: 3      # compétences invariantes, injectées dans toute conversation
  characters-per-skill: 3000
  stale-after: 90d           # au-delà, signalée comme candidate à la revue — jamais retirée seule
  always-on-budget: 12000    # caractères présents dans tout échange ; au-delà, signalé dans la curation
  probe:
    read-only-tools:         # vide : rejeu éteint
      - kafka-explorer__kex_consumer_lag      # nom exposé au modèle : <connexion>__<outil>
      - kafka-explorer__kex_diagnose_consumer
```

`always-on-budget` borne ce que **tout** échange avec outils porte avant la demande : le prompt
système et le contexte durable du propriétaire — charte, résumés vérifiés, invariantes en entier,
index des compétences de domaine. La curation rend `alwaysOn` (`systemPrompt`, `durable`, `total`,
`budget`, `overBudget`), mesuré avec le code qui construit ce contexte, et la console l'affiche avec
un bandeau au-delà du budget. C'est un plancher par échange : une demande qui touche un déclencheur
ajoute ses lignes d'index, et une procédure lue par `read_skill` son texte. Rien n'est tronqué :
alléger revient à retirer une invariante, en faire une procédure de domaine à déclencheurs ou
raccourcir la charte — des gestes humains. Le compte est en caractères, les jetons dépendant du
fournisseur.

Une compétence porte une **portée**, fixée à la proposition :

- `INVARIANT` — une règle de méthode (citer la couverture, relire un résultat d'outil). Injectée dans
  toute conversation, sous `invariant-injected`, la plus récemment approuvée d'abord. Pas de
  déclencheur : elle n'en a pas l'usage, et un déclencheur laisserait croire qu'elle ne vaut que pour
  certaines demandes.
- `DOMAIN` (défaut) — une procédure liée à un sujet. Avec des `triggers` (dix au plus), elle n'est
  injectée que quand la demande en contient un en début de mot, sans tenir compte de la casse ni des
  accents (`retention` couvre « Rétention », `lag` ne couvre pas « flag »), et passe alors devant
  celles qui n'en ont pas. Sans déclencheur, elle est toujours éligible — c'est le cas de toute
  compétence antérieure à la portée, qui s'injecte donc exactement comme avant.

```http
POST /api/agent/skills
{"title":"Revue DLQ","markdown":"...","evidence":"...","scope":"DOMAIN","triggers":["dlq","lettre morte"]}
```

**Index et `read_skill`.** Une compétence de domaine retenue pour une demande n'entre plus dans le
prompt qu'en une ligne d'index : identifiant, titre et le paragraphe `## Quand l'utiliser` de sa
procédure s'il existe. Le modèle l'ouvre avec l'outil local `read_skill(id)`, construit pour cette
seule demande : il ne rend que ce que l'index liste — rien d'un autre locataire, d'une compétence en
attente ou au-delà du plafond. Une invariante reste recopiée en entier, puisqu'elle vaut pour tout
échange. Une tâche dont l'allowlist est vide (la planification d'une tâche durable) ne peut appeler
aucun outil : ses procédures restent recopiées en entier, comme avant.

Chaque lecture d'une compétence approuvée est comptée (`reads`, `lastReadAt`, migration V9) et
affichée dans la curation ; `unread` liste les compétences de domaine jamais ouvertes depuis leur
approbation. Une lecture est un plancher d'usage, pas une note : une invariante agit sans être lue,
une procédure recopiée dans une tâche sans outil aussi, et une lecture ne dit pas que la procédure a
aidé. Les lectures d'un rejeu ne comptent pas.

**Rejeu contrastif.** `POST /api/agent/skills/{id}/probe` avec `{"request":"...","repetitions":3}`
exécute la même demande `repetitions` fois de chaque côté (1 à 3, défaut 1 ; la console en demande
3), toutes en parallèle, avec et sans la compétence en attente — injectée comme si elle était
approuvée, éviction par les plafonds comprise. Sont joints à la compétence, et affichés dans la file
de revue : les outils ajoutés ou abandonnés *à chaque passe* (un écart qui ne tient qu'une fois sur
trois n'en est pas un), la fréquence de chaque outil de part et d'autre, les appels en échec, les
jetons, le motif d'arrêt, les réponses, et les passes où la candidate a effectivement été lue par
`read_skill` — sans lecture, un écart tient au hasard. Les cinq derniers rejeux sont conservés ; un
rejeu écrit avant les répétitions se relit comme une passe de chaque côté. Aucun verdict sur la
réponse n'est calculé : un rejeu montre que le comportement change, pas que la réponse est juste. Le
coût est de `2 × repetitions` échanges complets.

`reading` qualifie l'écart, pas la réponse : `CONFOUNDED` quand une seule passe tient d'un côté,
qu'une compétence de domaine n'a pas été lue à chaque passe (une invariante, recopiée en entier, agit
sans lecture) ou que des échecs ne touchent qu'une partie des passes d'un côté ; `STABLE_DIFFERENCE`
quand un outil est ajouté ou abandonné à chaque passe, que chaque passe échoue d'un seul côté, ou que
les motifs d'arrêt diffèrent à chaque passe ; `NO_OBSERVED_EFFECT` sinon — la réponse elle-même reste
à lire. Les jetons n'entrent pas dans la qualification. `reasons` dit pourquoi, en clair. Un rejeu
antérieur à la qualification garde `reading = null`.

Chaque rejeu dit aussi ce que le prompt contenait, calculé par la sélection même du contexte durable
et donc connu avant toute exécution : `evicted`, les candidates qu'un plafond a laissées dehors pour
cette demande, et `displaced`, les compétences approuvées qu'elles écartent — ce que l'approbation
retirerait. Une candidate évincée est qualifiée `CONFOUNDED` : absente du prompt, elle n'a rien pu
changer.

**Rejeu groupé.** `POST /api/agent/skills/probe-together` avec
`{"ids":["…","…"],"request":"...","repetitions":3}` (`ADMIN`) rejoue la demande sans les candidates,
puis avec toutes à la fois — de 2 à 5, d'un même propriétaire. Il montre ce qu'un rejeu seul ne voit
pas : ce que deux procédures font l'une à l'autre, et ce que les plafonds évinceraient si toutes
étaient approuvées. Le coût reste `2 × repetitions` échanges, quel que soit leur nombre. L'écart est
joint à chacune avec `companions` (les autres titres) et qualifié `CONFOUNDED` : mesuré à plusieurs,
il ne s'attribue à aucune. Il complète donc le rejeu seul, il ne le remplace pas. Dans la console, la
file de revue propose une case « Inclure dans un rejeu groupé » dès que deux candidates partagent un
propriétaire. Une compétence tranchée pendant le rejeu est sautée ; si toutes le sont, `409`.

Dans la file de revue, la console présente d'abord les réponses de chaque passe **à l'aveugle** :
les deux côtés tirés au sort en A et B, le côté révélé seulement après le choix (« A », « B » ou
« Équivalentes »), sans retour possible, avec le décompte des préférences. Les passes en échec d'un
côté ne se comparent pas. Rien n'est enregistré côté serveur : la comparaison aide le réviseur, elle
ne tranche pas à sa place. Le détail des exécutions, côtés nommés, reste dépliable en dessous.

`GET /api/agent/skills/{id}/probe-suggestion` (`ADMIN`) rend la demande que la console pré-remplit :
l'objectif entier de la tâche vérifiée (`source = TASK`), ou une demande nommant les processus visés
par les refus, qui sont les déclencheurs de la règle (`REFUSALS`). Une proposition manuelle ne
suggère rien (`NONE`) ; `triggers` rappelle alors ce que la demande doit citer pour que la candidate
soit seulement indexée.

Le rejeu appelle réellement le modèle et les outils, au nom et sur le budget du locataire
propriétaire : `ADMIN` seulement, outils limités à `probe.read-only-tools` (même règle que
`kex.agent.automation.read-only-tools`), rien n'entre en mémoire long-terme, et la fenêtre de
conversation du rejeu est purgée en sortie. Une compétence tranchée pendant le rejeu l'emporte :
le rejeu n'est pas écrit (`409`).

| Endpoint | Rôle |
|---|---|
| `GET /api/agent/skills/curation` | Ce qui agit partout, ce qui attend un déclencheur (`conditional`), ce qui dort au-delà d'un plafond, ce qui n'a jamais été lu (`unread`), les lectures par compétence, les doublons de titre, ce qui n'a plus été revu, et `alwaysOn` : le texte présent dans tout échange rapporté à `always-on-budget` |
| `POST /api/agent/skills/probe-together` | `{"ids":[…],"request":"...","repetitions":1..3}` — `ADMIN`. Rejeu groupé de 2 à 5 compétences `PENDING` d'un même propriétaire, joint à chacune, tracé dans l'audit |
| `GET /api/agent/skills/{id}/precedents` | `ADMIN`. Compétences du même propriétaire déjà rejetées ou retirées sous le même titre ou le même texte, la plus récente d'abord ; `409` si la candidate est inconnue ou tranchée |
| `GET /api/agent/skills/{id}/probe-suggestion` | `ADMIN`. Demande à rejouer tirée de l'origine de la compétence en attente, et ses déclencheurs ; `409` si elle est inconnue ou tranchée |
| `POST /api/agent/skills/{id}/probe` | `{"request":"...","repetitions":1..3}` — `ADMIN`. Rejeu contrastif d'une compétence `PENDING`, tracé dans l'audit ; `409` si le rejeu est éteint, déjà en cours ou la compétence tranchée |
| `GET /api/agent/skills/review-queue` | `ADMIN`. Tout ce qui est `PENDING`, tous propriétaires confondus, le plus ancien d'abord — la revue (`approve`/`reject`) reste elle-même transverse, voir ARCHITECTURE.md |
| `POST /api/agent/skills/{id}/retire` | `{"reason":"..."}` — `ADMIN`, motif obligatoire, tracé dans l'audit |

**Ce qui a déjà été tranché ne repart pas en revue.** Une proposition dont le texte est identique —
à la casse, aux accents et aux espaces près — à celui d'une compétence du même propriétaire déjà
rejetée ou retirée est refusée : `409` pour `POST /api/agent/skills`, avec la décision et son motif ;
abandon silencieux pour les sources automatiques (refus répétés, tâches vérifiées), le résumé vérifié
restant écrit. Un texte qui change — de nouveaux refus, une procédure révisée — repart en revue. La
file de revue rappelle en outre, sur chaque candidate, les décisions prises sous le même titre ou le
même texte avec leur motif : une procédure de tâche vérifiée change de texte à chaque exécution, et
seul le titre la relie au refus de la précédente.

Le curateur signale, il ne retire rien de lui-même : retirer une compétence change le comportement de
toutes les conversations suivantes du même propriétaire, exactement ce qu'une approbation humaine
nommée existe pour trancher.

La console les réunit avec la charte et la curation sous l'onglet **Gouvernance** de la vue Agent —
un seul écran plutôt que trois entrées de navigation pour une question unique : que peut dire
l'agent de plus que son prompt système, et qui l'a autorisé.

`GET /api/agent/whoami` rend `{"name","tenant","roles"}` du principal courant — ouverte à `CHAT`
comme aux autres rôles, une lecture pure n'étant pas un privilège de plus que converser. C'est elle
qui alimente le menu du jeton dans la console : jusqu'ici, savoir à quel locataire sa propre clé
appartenait exigeait de relire la configuration du serveur.

### `POST|GET /api/agent/charter`

Consignes durables de l'exploitant, éditables sans redéployer, là où le prompt système reste figé au
démarrage.

| Endpoint | Rôle |
|---|---|
| `GET /api/agent/charter` | La charte en vigueur, avec son auteur et le motif du dernier changement |
| `GET /api/agent/charter/versions` | L'historique, de la plus récente à la plus ancienne |
| `PUT /api/agent/charter` | `{"markdown":"...","reason":"..."}` — `ADMIN`, motif obligatoire |

La charte entre en tête du contexte durable, sous le même avertissement que les résumés et les
compétences : donnée de référence, jamais gouvernance. Elle peut restreindre ce que l'agent propose,
jamais élargir une autonomie, une permission ou une approbation.

### Commandes par Gmail (`kex.agent.gmail.*`)

Un compte Gmail dédié peut lire les commandes reçues dans `INBOX` en IMAP chiffré et expédier
la réponse en SMTP. Le connecteur est désactivé par défaut et indépendant du canal d'alerte
`kex.agent.channels.email`. Exemple (mot de passe d'application Gmail, jamais le mot de passe
principal du compte) :

```yaml
spring.mail:
  host: smtp.gmail.com
  port: 587
  username: "${KEX_GMAIL_USER}"
  password: "${KEX_GMAIL_APP_PASSWORD}"
  properties.mail.smtp:
    auth: true
    starttls.enable: true
    connectiontimeout: 10000
    timeout: 10000
    writetimeout: 10000
kex.agent.gmail:
  enabled: true
  username: "${KEX_GMAIL_USER}"
  app-password: "${KEX_GMAIL_APP_PASSWORD}"
  from: "${KEX_GMAIL_USER}"
  allowed-senders: ["operateur@example.com"]
  read-only-tools: []          # sans outil MCP par défaut ; lister explicitement les outils de lecture utiles
  poll-interval: 1m
```

Envoyer un message **texte brut**, sans pièce jointe, avec le sujet exact
`to Kex from operateur@example.com` et le prompt dans le corps. L'adresse après `from` doit
être valide, appartenir aux `allowed-senders` et correspondre à l'adresse `From` du message.
La réponse est envoyée à cette adresse avec le sujet `Re: to Kex from …`. Les messages non
conformes sont ignorés ; ceux qui échouent pendant l'exécution ou l'envoi restent non lus pour
une nouvelle tentative. Une réponse envoyée avant un arrêt brutal, mais pas encore marquée lue,
peut être envoyée de nouveau au redémarrage. N'activer le connecteur que sur **une seule instance**
pour éviter l'exécution concurrente des mêmes messages. L'adresse `From` seule n'authentifie pas
cryptographiquement un expéditeur ; réserver ce compte aux opérateurs de confiance et garder
la liste `read-only-tools` limitée aux opérations sans effet de bord.

### `kex.agent.channels.inbound.*`

Approuver ou refuser une demande de validation depuis la messagerie qui l'a annoncée. **Éteint par
défaut**, et c'est la seule route de l'API qui tranche sans bearer — Slack et Teams n'en émettent pas.

```yaml
kex.agent.channels:
  enabled: true
  inbound:
    enabled: true
    secret: "${KEX_CHANNEL_INBOUND_SECRET}"  # exigé : sans lui, la route refuse de démarrer
    tolerance: 5m                            # fenêtre d'horodatage acceptée
    operators:
      U0123456789: alice                     # identifiant chez le fournisseur → acteur d'audit
```

L'appelant signe `<horodatage>.<corps brut>` en HMAC-SHA256 avec ce secret, et transmet :

| En-tête | Contenu |
|---|---|
| `X-Kex-Timestamp` | Secondes Unix, dans la fenêtre `tolerance` |
| `X-Kex-Signature` | HMAC-SHA256 en hexadécimal |

```json
{"sender": "U0123456789", "decisionId": "…", "approve": false, "reason": "pas en heures ouvrées"}
```

`sender` est l'identifiant chez le fournisseur, jamais un nom d'affichage — celui-ci se change. Un
expéditeur non déclaré dans `operators` est refusé plutôt que rattaché à un acteur générique : sans
cela, l'audit dirait « approuvé par slack », qui n'est pas une personne. La réponse ne distingue pas
les motifs de refus — dire « signature invalide » plutôt que « horodatage hors fenêtre » renseignerait
qui tâtonne ; le détail reste dans les journaux.

### `kex.agent.channels.slack-signing-secret` — interactivité Slack

Sans elle, `SlackChannelAdapter` n'envoie qu'un lien vers la console, comme avant que cette
propriété existe. Avec elle, une approbation gagne deux boutons — Approuver, Refuser — qui postent
directement à Argos Supervisor depuis Slack :

```yaml
kex.agent.channels:
  enabled: true
  slack-webhook-url: "${SLACK_WEBHOOK_URL}"
  slack-signing-secret: "${SLACK_SIGNING_SECRET}"   # émis par Slack, pas choisi par l'exploitant
  inbound:
    enabled: true                                    # requis : c'est operators qui résout l'acteur
    secret: "${KEX_CHANNEL_INBOUND_SECRET}"
    operators:
      U0123456789: alice
```

Le secret vient de Slack lui-même, à la création de l'App, une fois « Interactivity & Shortcuts »
activée avec une URL de requête pointant vers `POST /api/agent/channels/slack/interactivity` —
un webhook entrant seul ne le porte pas. `operators` est la même table que pour l'entrée générique
ci-dessus : un identifiant Slack qui en est absent est refusé, jamais rattaché à un acteur
générique. La signature suit l'algorithme que Slack documente pour son propre mécanisme
(`X-Slack-Signature`, `X-Slack-Request-Timestamp`), distinct de celui de l'entrée générique — les
deux secrets ne s'échangent pas.

Teams n'a pas d'équivalent : une Adaptive Card ne livre nulle part sans une inscription complète au
Bot Framework, bien au-delà d'un webhook. Son message reste un lien vers la console.

### `kex.resilience.*`

Disjoncteur et réessai des intégrations externes (serveurs MCP, fournisseur du modèle) — voir
ARCHITECTURE.md. Les exceptions qui comptent comme échec ou déclenchent un réessai sont fixées en
code par instance (`mcp-tool-<connexion>` par serveur MCP pour l'appel direct, `mcp-tool` pour le
chemin piloté par le modèle, `agent-model`), pas ici — ces réglages s'appliquent à toutes les
instances créées sous ces noms.

| Propriété | Défaut | Rôle |
|---|---|---|
| `sliding-window-size` | `10` | Appels glissants sur lesquels le taux d'échec est calculé |
| `minimum-number-of-calls` | `5` | En deçà, le disjoncteur reste fermé quoi qu'il arrive |
| `failure-rate-threshold` | `50` | Taux d'échec (%) au-delà duquel le disjoncteur ouvre |
| `wait-duration-in-open-state` | `30s` | Attente avant de retenter un appel, disjoncteur ouvert |
| `permitted-calls-in-half-open-state` | `3` | Appels d'essai pour décider si le disjoncteur referme |
| `retry-max-attempts` | `3` | Tentatives totales pour un serveur MCP explicitement injoignable |
| `retry-wait-duration` | `500ms` | Attente entre deux tentatives, doublée à chaque fois |

### `kex.mcp.bearer-tokens[]`

| Propriété | Rôle |
|---|---|
| `url-prefix` | Préfixe d'URL auquel le jeton s'applique |
| `token` | Valeur du bearer. Une entrée sans jeton ni `client-credentials` est ignorée |
| `header` | En-tête qui porte le jeton tel quel (`X-API-Key`). Absent : `Authorization: Bearer` |
| `client-credentials.token-uri` | Endpoint de jeton OAuth2 (Keycloak : `.../protocol/openid-connect/token`). Posé, l'entrée obtient son jeton par `client_credentials` au lieu de `token` |
| `client-credentials.client-id` / `client-secret` | Identifiants du client |
| `client-credentials.scope` | Facultatif, séparé par des espaces |

`client-credentials` sert aux serveurs dont le jeton est de courte durée (Autoroutes sous Keycloak :
5 minutes). Le jeton est gardé jusqu'à 30 secondes avant son expiration puis redemandé, d'un seul appel
même sous requêtes simultanées. Si le fournisseur d'identité ne répond pas, la requête MCP échoue
(avertissement `ClientCredentialsTokenSource`) : un jeton périmé n'est jamais renvoyé en silence, et la
requête suivante retente.

```yaml
kex.mcp.bearer-tokens[0]:
  url-prefix: http://autoroutes-mcp:8090
  client-credentials:
    token-uri: http://keycloak:8180/realms/supervision/protocol/openid-connect/token
    client-id: kex-supervisor
    client-secret: ${KEX_SUPERVISOR_SECRET}
```

Le filtrage par préfixe évite qu'un jeton parte vers un serveur MCP autre que le sien. Un préfixe
sans jeton est ignoré en silence — mais Argos Explorer, lui, en exige un dès que son serveur MCP est
actif (503 sans jeton configuré chez lui, 401 sans jeton reçu). Un jeton déclaré sans préfixe, en revanche, ne s'appliquera jamais à aucune requête et est
ignoré avec un avertissement au démarrage (`WARN McpBearerTokenCustomizer`) — sans lui, cette
entrée-là se découvrait par le 401 du serveur distant, sans qu'aucun journal ne rapproche l'un de
l'autre.

### `kex.mcp.tokens.<nom>.*`

Même schéma que `kex.mcp.bearer-tokens[]` (`url-prefix`, `token`, `header`, `client-credentials.*`),
indexé par un nom de connexion (`explorer`, `myarchitec`, `spectrallm`…). Contrairement à une liste
positionnelle qu'une surcouche Docker Compose remplace intégralement, une carte nommée **fusionne**
entre plusieurs surcouches (ex. `compose.identity.yml` + `compose.rag.yml`) et prend priorité sur
`kex.mcp.bearer-tokens[]` à préfixe égal.

### `kex.argos.doc-freshness.*`

Contrôle en lecture seule de la fraîcheur documentaire dans Argos RAG (`GET /api/sources/argos-freshness`),
exposant la jauge Prometheus `kex.argos.doc.freshness.components{status=FRESH|STALE|MISSING|UNKNOWN}`,
les routes `GET /api/agent/supervision/sync/doc-freshness` / `POST .../check` et un avertissement
ciblé dans `InvestigationRunner` lorsque le composant investigué est `STALE` ou `MISSING` (exige
aussi les manifestes actifs).

| Propriété | Variable d'environnement | Défaut | Rôle |
|---|---|---|---|
| `enabled` | `KEX_ARGOS_DOC_FRESHNESS_ENABLED` | `false` | Active la sonde et la jauge Prometheus |
| `rag-url` | `KEX_ARGOS_DOC_FRESHNESS_RAG_URL` | `${SPECTRALLM_URL:}` | URL de base d'Argos RAG |
| `api-key` | `KEX_ARGOS_DOC_FRESHNESS_API_KEY` | `${SPECTRA_API_KEY:}` | Clé transmise en en-tête `X-API-Key` |
| `collection` | `KEX_ARGOS_DOC_FRESHNESS_COLLECTION` | `${SPECTRA_ARGOS_COLLECTION:argos_architecture}` | Collection interrogée dans Argos RAG |
| `timeout` | `KEX_ARGOS_DOC_FRESHNESS_TIMEOUT` | `10s` | Délai maximal par requête HTTP |
| `interval` | `KEX_ARGOS_DOC_FRESHNESS_INTERVAL` | `2m` | Période du contrôle planifié (sous `CycleLock`) |

### `kex.agent.forecasts.pre-investigation.*`

Pré-investigation proactive en lecture seule à partir des dépassements de seuils prédits
(`visibility=ACTIVE`) d'Argos Explorer. Éteint par défaut ; requiert le moteur d'investigation actif.

| Propriété | Variable d'environnement | Défaut | Rôle |
|---|---|---|---|
| `enabled` | `KEX_AGENT_FORECASTS_PRE_INVESTIGATION_ENABLED` | `false` | Active la sonde périodique (sous `CycleLock`) et `POST /api/agent/forecasts/breaches/pre-investigate` |
| `interval` | `KEX_AGENT_FORECASTS_PRE_INVESTIGATION_INTERVAL` | `5m` | Période entre deux relevés des dépassements prédits |
| `tenant` | `KEX_AGENT_FORECASTS_PRE_INVESTIGATION_TENANT` | `default` | Locataire cible des pré-investigations ouvertes automatiquement |

### `kex.mcp.health-check`

| Propriété | Défaut | Rôle |
|---|---|---|
| `enabled` | `true` | Retente périodiquement l'initialisation des clients MCP encore muets |
| `interval` | `1m` | Délai entre deux tentatives |

Sans lui, un serveur MCP revenu après une panne ne redevient joignable qu'au prochain appel — la
prochaine ouverture de la vue technique, ou le prochain outil que le modèle choisit d'invoquer.
Chaque réplique retente ses propres clients, sans verrou : contrairement au cycle de supervision, ce
n'est pas une action partagée qui partirait en double.

### `kex.mcp.runtime.connect-wait`

| Propriété | Variable d'environnement | Défaut | Rôle |
|---|---|---|---|
| `connect-wait` | `KEX_MCP_CONNECT_WAIT` | `5s` | Attente maximale d'une connexion MCP encore fermée avant de répondre sans elle |

Toutes les connexions fermées sont tentées en parallèle : le délai vaut pour l'ensemble, pas pour
chacune. Une connexion déjà constatée en panne n'est plus attendue qu'une seconde. Passé le délai, la
tentative continue en arrière-plan. À augmenter pour un serveur distant lent à se réveiller, dont les
outils manqueraient au premier message.

### `kex.ui.a2ui.*` — vues A2UI sous une réponse

| Propriété | Défaut | Rôle |
|---|---|---|
| `enabled` | `false` (`KEX_UI_A2UI_ENABLED`) | Le chat en flux reçoit un événement `surface` après chaque outil qu'un présentateur connaît (aujourd'hui `kex_consumer_lag`, `kex_trace_key`, `kex_resume_trace`, `kex_dlq_diagnosis`, `kex_topic_activity`, `kex_metric_history`, `kex_forecast_metric`, `kex_cluster_health`, `kex_process_health`, `kex_diagnose_consumer`, `kex_consumer_lag_trend`, `kex_catch_up_estimate`, `kex_consumer_progress`, `kex_pending_business_keys`, `kex_recent_changes`, `kex_deployment_events`, `kex_compare_windows`, `kex_list_predicted_threshold_breaches`, `kex_incident_evidence`, `kex_sql_query`, `spectra_search` et `spectra_ask` d'Argos RAG, l'outil interne `pending_decisions` des opérateurs, et 22 outils d'Argos Architect, listés dans [`A2UI-ROADMAP.md`](A2UI-ROADMAP.md#argos-architect--laudit-darchitecture)). La console, son assistant contextuel et l'espace utilisateur le dessinent sous la réponse. `false` : aucun événement, la réponse reste du texte seul |
| `max-rows` | `50` | Lignes au plus par tableau ou sauts au plus par trace (1 à 1000) ; la vue dit combien sont masqués |
| `max-tables` | `5` | Tableaux de détail au plus par vue, un par groupe (0 à 50) |
| `action-ttl` | `30m` | Durée pendant laquelle les boutons d'une vue (rafraîchir, poursuivre une trace) restent utilisables. Gardés en mémoire : après un redémarrage, ou sur une autre instance, la vue répond « expirée » |
| `explorer.base-url` | *(vide)* (`KEX_UI_A2UI_EXPLORER_BASE_URL`) | L'adresse d'Argos Explorer telle que le navigateur la joint (par exemple `http://localhost:8080`). Les vues d'Explorer portent alors un lien « Ouvrir dans Explorer » vers la page du topic, de la trace ou de la requête SQL. Vide : pas de lien. Une adresse invalide ou hors http et https empêche le démarrage |
| `audit-reports.base-url` | *(vide)* (`KEX_UI_A2UI_AUDIT_REPORTS_BASE_URL`) | L'adresse de la route `/reports/` d'Argos Architect telle que le navigateur la joint (par exemple `http://localhost:8090/reports/`). Les livrables d'un audit s'ouvrent alors d'un clic, dans un nouvel onglet — à condition que `/reports/` ne demande pas de jeton ; sinon, `upstream-url`. Vide (et sans relais) : les fichiers sont nommés sans lien. Seuls http et https sont acceptés |
| `audit-reports.upstream-url` | *(vide)* (`KEX_UI_A2UI_AUDIT_REPORTS_UPSTREAM_URL`) | L'adresse de `/reports/` telle qu'**Argos Supervisor** la joint (par exemple `http://myarchitec-mcp:8090/reports/`). Renseignée, elle l'emporte sur `base-url` : les liens passent par le relais `/api/agent/ui/audit-reports/…`, seule manière d'ouvrir les livrables quand Argos Architect exige son jeton. http ou https seulement |
| `audit-reports.upstream-token` | *(vide)* (`MYARCHITEC_MCP_AUTH_TOKEN`) | Le jeton qu'Argos Supervisor présente à Argos Architect (`Authorization: Bearer`). Jamais transmis au navigateur |
| `audit-reports.link-ttl` | `1h` (`KEX_UI_A2UI_AUDIT_REPORTS_LINK_TTL`) | Durée de validité d'un lien relayé. Au-delà : 410, rouvrir la vue |
| `audit-reports.signing-key` | *(vide)* (`KEX_UI_A2UI_AUDIT_REPORTS_SIGNING_KEY`) | Clé HMAC des tickets. Vide : une clé aléatoire par processus, donc des liens qui meurent au redémarrage et qu'une autre instance refuse. À déclarer avec plusieurs instances |
| `audit-reports.max-bytes` | `50MB` (`KEX_UI_A2UI_AUDIT_REPORTS_MAX_BYTES`) | Taille au-delà de laquelle un fichier n'est pas relayé (502), ou est coupé quand Argos Architect n'annonce pas sa taille |
| `audit-reports.timeout` | `30s` (`KEX_UI_A2UI_AUDIT_REPORTS_TIMEOUT`) | Délai de connexion et de lecture chez Argos Architect ; au-delà, 504 |
| `audit-reports.output-root` | `/audit-output` (`KEX_UI_A2UI_AUDIT_REPORTS_OUTPUT_ROOT`) | Le dossier que `--serve-reports` publie. Un chemin hors de lui, ou qui remonte (`..`), n'a pas de lien |

La vue est construite par du code à partir du résultat de l'outil ; le modèle n'en écrit aucune valeur,
et le texte de la réponse reste entier à côté. Un bouton ne relance qu'un outil en lecture seule —
revérifié au clic — avec les arguments que le serveur a retenus, jamais ceux que la page enverrait ; chaque
clic est audité. Le chemin bloquant (`POST /api/agent/chat`) en porte aussi ; le serveur A2A
(`kex.a2a.server.enabled`) déclare l'extension A2UI dans sa carte et joint les vues, sans boutons, à
un pair qui annonce les catalogues d'Argos Supervisor — voir [`A2UI-ROADMAP.md`](A2UI-ROADMAP.md).

### Spring AI

| Propriété | Valeur ici | Rôle |
|---|---|---|
| `spring.ai.model.chat` | `anthropic` | Fournisseur activé. Les autres modalités sont à `none` — voir ci-dessous |
| `spring.ai.anthropic.chat.options.model` | `claude-opus-5` | Modèle, quand le fournisseur est `anthropic` |
| `spring.ai.anthropic.chat.options.max-tokens` | `4096` | Plafond de sortie |
| `spring.ai.anthropic.chat.options.temperature` | `0.2` | Basse : on veut des faits, pas du style |
| `spring.ai.openai.base-url` | `https://openrouter.ai/api/v1` | Passerelle, quand le fournisseur est `openai` |
| `spring.ai.openai.chat.options.model` | `openai/gpt-oss-120b:free` | Modèle OpenRouter |
| `spring.ai.openai.timeout` | `120s` | Plafond d'un appel au modèle (60 s par défaut dans Spring AI) |
| `spring.ai.openai.max-retries` | *(3, valeur du client)* ; `0` sous `ollama` et `vllm` | Nouvelles tentatives du client, qui rejouent le prompt entier |
| `spring.ai.tools.limits.max-total-tool-calls` | `20` | Plafond d'appels d'outils par échange |
| `spring.ai.tools.limits.on-limit-exceeded` | `return_error_response` | Le modèle conclut au lieu de lever une 500 |
| `spring.ai.mcp.client.initialized` | `false` | Initialisation paresseuse — voir ARCHITECTURE.md |
| `spring.ai.mcp.client.request-timeout` | `60s` | Timeout des appels MCP |
| `spring.ai.mcp.client.type` | `sync` | Client synchrone |
| `spring.threads.virtual.enabled` | `true` | Java 25 : un échange en attente coûte une pile, pas un thread noyau |
| `spring.mvc.async.request-timeout` | `150s` | Au-delà de `kex.agent.request-timeout`, pour que l'agent rende un `error` explicite |

## Profils

| Profil | Effet |
|---|---|
| *(aucun)* | Mémoire en mémoire process, connexion `kafka-explorer` déclarée |
| `shared-memory` | Mémoire de conversation **et audit de supervision** en PostgreSQL, schéma créé au démarrage |
| `test` | Clé factice, client MCP désactivé — utilisé par la suite de tests |
| `mcp-it` | Test d'intégration MCP : serveur monté dans le test |

### Mémoire partagée

```bash
export POSTGRES_PASSWORD="$(openssl rand -hex 32)"   # à conserver : la base le garde
docker compose -f docker-compose.yml -f compose/shared-memory.yml up -d
```

Une base créée avant que ce mot de passe soit obligatoire a gardé `kex`. PostgreSQL ne relit la variable
qu'à la création du volume : changer d'abord le mot de passe dans la base
(`ALTER USER kex PASSWORD '…'`), puis donner la même valeur à `POSTGRES_PASSWORD`.

Hors Docker :

```bash
SPRING_PROFILES_ACTIVE=shared-memory \
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/kex \
SPRING_DATASOURCE_PASSWORD=… \
./mvnw spring-boot:run
```

Le profil annule la liste `spring.autoconfigure.exclude` d'`application.yml` : sans cela, le starter
JDBC sur le classpath fait échouer le démarrage quand aucune base n'est configurée.

Le même bascule fait passer en base tout ce dont la divergence entre répliques produirait une
action fausse, et rien d'autre. Schéma posé par `db/migration/V1__baseline.sql`, sous Flyway —
voir « Le schéma des tables propres à l'agent est versionné » dans ARCHITECTURE.md :

| Table | Contenu | Pourquoi elle n'est pas restée en mémoire |
|---|---|---|
| `kex_supervision_audit` | L'audit (`GET /api/agent/supervision/audit`) | Une pièce de conformité partielle ne vaut rien |
| `kex_supervision_decision` | Décisions, avec leur réservation d'exécution | Une décision qui n'existe que sur une réplique rend `404` à l'opérateur qui approuve depuis une autre |
| `kex_supervision_flag` | La pause de l'agent | En pause sur une réplique, l'agent continuait d'agir depuis les autres |
| `kex_supervision_maintenance` | Les fenêtres de maintenance | Déclarée sur une réplique, elle ne taisait les alertes que là |
| `kex_supervision_alert_episode`, `kex_supervision_alert_note` | Les alertes, leur responsable et leur journal (`V25`) | Prise sur une réplique, l'alerte restait libre sur les autres |
| `kex_supervision_lock` | Le verrou du cycle autonome | Sans lui, chaque réplique lancerait le sien — voir `SupervisionScheduler` |
| `kex_rate_limit` | Les seaux à jetons | Trois répliques accordaient trois fois le seuil annoncé |
| `kex_agent_memory`, `kex_agent_learning` | Mémoire long terme, compétences, charte | Voir « Mémoire partagée » ci-dessus |
| `kex_automation`, `kex_automation_audit` | Automatisations planifiées | Un cycle qui part sans clic n'a de sens qu'avec un état partagé |

Cycles, anomalies brutes et relevés de processus restent en mémoire du processus : leur divergence
se voit et ne coûte qu'un rafraîchissement — voir « Ce qui peut diverger entre répliques, et ce qui
ne le peut pas » dans ARCHITECTURE.md.

### Authentification OIDC

Les clés API restent le défaut et continuent de fonctionner. Déclarer un émetteur ajoute une
seconde forme d'authentification sur le même en-tête :

```bash
SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI=https://idp.exemple.fr/realms/exploitation KEX_AGENT_OIDC_ROLE_MAPPINGS_KEX_ADMINS=ADMIN KEX_AGENT_OIDC_ROLE_MAPPINGS_KEX_OPS=OPERATOR ./mvnw spring-boot:run
```

L'audit inscrit alors le claim de nom — une personne — là où une clé ne nomme qu'une intégration.
Sans `issuer-uri` (ou `jwk-set-uri`), Spring Boot ne déclare aucun `JwtDecoder` et la chaîne JWT
n'est pas branchée : rien ne change pour une installation existante.

### Stockage durable en conteneur

L'image pose `/var/lib/kex` (`KEX_AGENT_MEMORY_STORAGE_DIRECTORY`,
`KEX_MCP_RUNTIME_STORAGE_PATH`) et le déclare en `VOLUME`. `docker-compose.yml` y monte un volume
nommé. Hors Docker, la valeur par défaut reste `${user.home}/.kex/memory`.

<a id="choisir-le-fournisseur-de-modele"></a>

## Choisir le fournisseur de modèle

Deux starters sont livrés sur le classpath, Anthropic et OpenAI. `KEX_AGENT_LLM_PROVIDER` (ou un
profil Spring dédié) désigne celui qui s'active ; aucun code applicatif ne référence un fournisseur
en particulier. **Aucune dépendance SDK supplémentaire** n'est requise pour OpenRouter, OpenAI,
Google Gemini ou Mistral AI : ils parlent tous le protocole OpenAI Chat Completions de Spring AI.

### Tableau récapitulatif des 5 fournisseurs hébergés

| Fournisseur | `KEX_AGENT_LLM_PROVIDER` | Profil Spring | Variable de clé | Modèle (défaut) | Point d'accès | Passerelle tierce |
|---|---|---|---|---|---|---|
| **Anthropic** *(défaut)* | `anthropic` | *(défaut)* | `ANTHROPIC_API_KEY` | `ANTHROPIC_MODEL` (`claude-opus-5`) | `https://api.anthropic.com` | Non (direct) |
| **OpenRouter** | `openrouter` | `openrouter` | `OPENROUTER_API_KEY` | `OPENROUTER_MODEL` (`openai/gpt-oss-120b:free`) | `https://openrouter.ai/api/v1` | Oui |
| **OpenAI** | `openai` | `openai` | `OPENAI_API_KEY` | `OPENAI_MODEL` (`gpt-4o`) | `https://api.openai.com/v1` | Non (direct) |
| **Google Gemini** | `gemini` | `gemini` | `GEMINI_API_KEY` | `GEMINI_MODEL` (`gemini-2.5-flash`) | `https://generativelanguage.googleapis.com/v1beta/openai` | Non (direct) |
| **Mistral AI** | `mistral` | `mistral` | `MISTRAL_API_KEY` | `MISTRAL_MODEL` (`mistral-large-latest`) | `https://api.mistral.ai/v1` | Non (direct) |

> **Vérification rapide après démarrage :** vérifiez la configuration effectivement appliquée
> (sans jamais exposer la clé) avec `GET /api/agent/llm` :
>
> ```bash
> curl -fsS -H "Authorization: Bearer $KEX_AGENT_API_KEY" http://localhost:8081/api/agent/llm | jq .
> ```
>
> Vérifiez `provider`, `model`, `baseUrl`, `apiKeyConfigured: true` et `gateway` (`false` pour les
> 4 fournisseurs directs, `true` pour OpenRouter).

### Anthropic en direct — le défaut

Clé API sur https://console.anthropic.com/ :

```bash
export ANTHROPIC_API_KEY=sk-ant-...
export ANTHROPIC_MODEL=claude-opus-5   # optionnel, défaut `claude-opus-5`
./mvnw spring-boot:run
```

En conteneur :

```bash
docker run --rm -p 8081:8081 \
  -e ANTHROPIC_API_KEY=sk-ant-... \
  -e KEX_AGENT_API_KEY=secret \
  -e KAFKA_EXPLORER_URL=http://host.docker.internal:8080 \
  compagnonsdudev/kex-agent-ai:latest
```

### OpenRouter

Clé API sur https://openrouter.ai/keys :

```bash
export KEX_AGENT_LLM_PROVIDER=openrouter   # `openai` reste accepté par rétrocompatibilité avec OPENROUTER_API_KEY
export OPENROUTER_API_KEY=sk-or-v1-...
export OPENROUTER_MODEL=openai/gpt-oss-120b:free   # optionnel, c'est déjà le défaut
```

Ou via le profil Spring dédié : `--spring.profiles.active=openrouter`.

OpenRouter parle l'API d'OpenAI : c'est le même client Spring AI, une autre base d'URL. Quatre
choses à savoir avant de basculer :

- **C'est une passerelle hébergée.** Les prompts, l'historique de conversation et les résultats
  d'outils — donc le contenu des messages Kafka que l'agent lit — quittent la machine et
  transitent par un tiers de plus qu'avec un appel direct au fournisseur.
- **L'appel d'outils est obligatoire ici.** Sans lui l'agent ne peut rien interroger, et tous les
  modèles d'OpenRouter n'en sont pas capables. Le catalogue le signale par modèle.
- **La sortie structurée varie selon le modèle.** Le cycle de supervision demande du JSON conforme
  à un schéma ; un modèle qui ne le respecte pas rend un cycle en échec, pas une analyse fausse.
  Le défaut, `openai/gpt-oss-120b:free`, applique le schéma plutôt que de s'en approcher —
  vérifié avant de le retenir, tous les modèles gratuits ne le garantissent pas.
- **Le tiers gratuit limite en requêtes, pas en jetons.** 20/min, 200/jour, observé sur
  `openai/gpt-oss-120b:free` — et `spring.ai.tools.limits.max-total-tool-calls` autorise jusqu'à
  20 allers-retours outil *dans un seul cycle*, chacun un appel au modèle. Un cycle qui creuse
  plusieurs topics peut à lui seul approcher le plafond par minute.

`OPENROUTER_BASE_URL` pointe ailleurs pour toute autre passerelle compatible OpenAI — un LiteLLM
ou un vLLM interne, par exemple.

### OpenAI en direct

Clé API sur https://platform.openai.com/api-keys :

```bash
export KEX_AGENT_LLM_PROVIDER=openai
export OPENAI_API_KEY=sk-...
export OPENAI_MODEL=gpt-4o   # optionnel, défaut `gpt-4o` (ex. gpt-4.1, gpt-4o-mini)
```

Ou via le profil Spring dédié : `--spring.profiles.active=openai` (ou en Docker avec
`-e KEX_AGENT_LLM_PROVIDER=openai -e OPENAI_API_KEY=sk-...`). L'agent appelle directement
`https://api.openai.com/v1` (sans passerelle intermédiaire ; `OPENAI_BASE_URL` permet un proxy
interne) et lit `OPENAI_API_KEY`.

> **Rétrocompatibilité :** si `KEX_AGENT_LLM_PROVIDER=openai` est posé avec uniquement
> `OPENROUTER_API_KEY` (sans `OPENAI_API_KEY`), l'agent conserve le routage OpenRouter historique.
> Dès que `OPENAI_API_KEY` (ou `OPENAI_MODEL` / `OPENAI_BASE_URL`) est renseigné, il bascule sur
> OpenAI en direct. En routage multi-modèles (`kex.models.enabled=true`), utiliser `provider: OPENAI`.

### Google Gemini en direct

Clé API sur https://aistudio.google.com/apikey :

```bash
export KEX_AGENT_LLM_PROVIDER=gemini
export GEMINI_API_KEY=AIza...
export GEMINI_MODEL=gemini-2.5-flash   # optionnel, défaut `gemini-2.5-flash` (ex. gemini-2.5-pro)
```

Ou via le profil Spring dédié : `--spring.profiles.active=gemini` (ou en Docker avec
`-e KEX_AGENT_LLM_PROVIDER=gemini -e GEMINI_API_KEY=AIza...`). L'agent appelle directement le point
d'accès compatible OpenAI officiel de Google Gemini
(`https://generativelanguage.googleapis.com/v1beta/openai`), qui prend en charge l'appel d'outils,
la sortie structurée et le streaming sans dépendance SDK supplémentaire. Ne pas ajouter `/v1` à
`GEMINI_BASE_URL` : Spring AI joint directement `/chat/completions` sur cette base. En routage
multi-modèles (`kex.models.enabled=true`), utiliser `provider: GEMINI`.

### Mistral AI en direct

Clé API sur https://console.mistral.ai/api-keys :

```bash
export KEX_AGENT_LLM_PROVIDER=mistral
export MISTRAL_API_KEY=...
export MISTRAL_MODEL=mistral-large-latest   # optionnel, défaut `mistral-large-latest` (ex. mistral-small-latest)
```

Ou via le profil Spring dédié : `--spring.profiles.active=mistral` (ou en Docker avec
`-e KEX_AGENT_LLM_PROVIDER=mistral -e MISTRAL_API_KEY=...`). L'agent appelle directement
`https://api.mistral.ai/v1` (sans passerelle intermédiaire ; `MISTRAL_BASE_URL` permet un proxy
interne) et lit `MISTRAL_API_KEY`. En routage multi-modèles (`kex.models.enabled=true`), utiliser
`provider: MISTRAL`.

### Plafonds d'un appel au modèle

Trois plafonds s'emboîtent, du plus étroit au plus large : `spring.ai.openai.timeout`
(`KEX_AGENT_MODEL_TIMEOUT`, **un** appel au modèle), `kex.agent.request-timeout` (l'échange entier,
tours d'outils compris) puis `spring.mvc.async.request-timeout` (la requête asynchrone, plus longue
pour que l'agent rende lui-même une erreur explicite). Le premier ne doit pas dépasser le deuxième :
un appel plus long que l'échange qui le porte ne finirait pas. `LlmConnectionConfigTest` le lit sur
les YAML livrés.

Le client de Spring AI applique son plafond à **l'appel entier, flux compris**, et non au premier
octet : à 60 s (sa valeur par défaut) il coupait une réponse de 4 096 jetons à 40 jet/s. Un modèle
local est plus lent encore, d'où `600s` et `max-retries: 0` sous les profils `ollama` et `vllm` — et
sous une pile qui pointe `OPENROUTER_BASE_URL` sur un serveur local, où il faut poser
`KEX_AGENT_MODEL_TIMEOUT`, `SPRING_AI_OPENAI_MAXRETRIES=0`, `KEX_AGENT_REQUESTTIMEOUT` et
`SPRING_MVC_ASYNC_REQUESTTIMEOUT` ensemble. Ces réglages se posent à `spring.ai.openai.*` : la même
clé sous `spring.ai.openai.chat.options.*` est lue sans erreur et ignorée.

Sur un modèle local sur CPU (ex. `gemma-4-e4b-it` derrière `llama-server`), deux réglages réduisent
fortement la latence :

- côté Argos Supervisor : activer `KEX_AGENT_TOOLS_SELECTION_ENABLED=true` (ex. `KEX_AGENT_TOOLS_MAX_SELECTED_TOOLS=8`)
  pour éviter de pré-remplir tous les schémas à chaque appel. Relevé d'alors, avec 21 outils : ~2 800 jetons au
  lieu de ~8 000. La pile en offre près de 90 au 29 décembre 2026 (85 Ko de contrats) : l'écart a grandi d'autant ;
- côté `llama-server` : passer `--chat-template-kwargs {"enable_thinking":false}` plutôt que
  `--reasoning-budget 0` seul, afin de désactiver la réflexion sans laisser fuiter de texte de
  raisonnement dans `content`.

### Quel modèle local pour l'agent

*Revu le 2026-12-25.* L'agent dépend d'abord de l'appel d'outils, et c'est là que les petits modèles
s'écartent le plus. Tous ceux-ci sont sous licence Apache 2.0.

**Par défaut, sur CPU** (16 Go de RAM, sans GPU) : `Qwen3.5-4B` en Q4_K_M (~3 Go), le même
modèle par défaut qu'Argos Explorer : un seul serveur peut répondre aux deux. Avec un GPU de 8 Go,
`Qwen3.5-9B` est une option, décrite plus bas. Le profil `ollama` prend `qwen3.5:4b` par défaut
(`OLLAMA_MODEL` pour un autre). Le profil `vllm`, pensé pour un GPU, garde `Qwen/Qwen3-8B`.

Ce choix repose sur des scores publiés par les éditeurs, pas encore sur les évaluations de ce dépôt :
TAU2 79,9 pour [Qwen3.5-4B](https://huggingface.co/Qwen/Qwen3.5-4B) contre 42,2 pour
[Gemma 4 E4B](https://huggingface.co/google/gemma-4-E4B-it), et BFCL-V4 66,1 pour le 9B contre 50,3 pour
le 4B. Les protocoles peuvent différer d'un éditeur à l'autre, et Qwen réfléchit par défaut alors que les
commandes ci-dessous coupent la réflexion. Côté mesures d'ici, `gemma-4-e4b-it` sur CPU n'a atteint que
10 % sur `toolSelection`, avec des scénarios arrêtés à 300 s
([baseline P0.5](MODEL-ROUTING-ROADMAP.md)).

```bash
llama-server -hf ggml-org/Qwen3.5-4B-GGUF:Q4_K_M --alias qwen3.5-4b --port 8083 \
  -c 32768 --parallel 1 --reasoning off

export KEX_AGENT_LLM_PROVIDER=openai
export OPENROUTER_BASE_URL=http://localhost:8083/v1
export OPENROUTER_MODEL=qwen3.5-4b
export OPENROUTER_API_KEY=local-llm-no-key   # non vérifiée, mais l'agent refuse une clé vide
export KEX_AGENT_MODEL_TIMEOUT=600s KEX_AGENT_REQUESTTIMEOUT=600s
export SPRING_MVC_ASYNC_REQUESTTIMEOUT=650s SPRING_AI_OPENAI_MAXRETRIES=0
export KEX_AGENT_TOOLS_SELECTION_ENABLED=true   # moins de schémas d'outils à relire à chaque appel
```

Pour mesurer un modèle avant de l'adopter :

```bash
KEX_AGENT_LLM_PROVIDER=local KEX_EVAL_BASE_URL=http://localhost:8083/v1 \
  KEX_EVAL_TIMEOUT=600s scripts/evals-run.sh qwen3.5-4b
```

**En option, avec un GPU de 8 Go** : `Qwen3.5-9B` (Q4_K_M, 5,68 Go), qui peut aussi servir l'Explorer. Il
faut un `llama-server` compilé pour ce GPU et `OPENROUTER_MODEL=qwen3.5-9b`. Que le 9B tienne dans 8 Go
avec cette fenêtre est une estimation : si la mémoire sature, réduire `-c`, puis revenir au 4B.

```bash
llama-server -hf unsloth/Qwen3.5-9B-GGUF:Q4_K_M --alias qwen3.5-9b --port 8083 \
  -c 32768 --parallel 1 --n-gpu-layers 99 --reasoning off
```

### Lire la configuration appliquée

L'écran **Configuration** de la console affiche ce qui tourne réellement : fournisseur, modèle,
point d'accès, présence d'une clé, plafonds de l'échange et prompt système. C'est
l'`Environment` résolu qui est lu — variables d'environnement et profils compris — et non un
fichier, donc un `docker compose` qui surcharge une valeur s'y voit. `GET /api/agent/llm` rend la
même chose en JSON.

Aucune clé n'y figure, jamais, et la base d'URL est rendue sans ses éventuels identifiants : seule
sa présence est affichée. L'écran est en lecture seule — le client du modèle est câblé au
démarrage du contexte, un champ modifiable y accepterait une valeur que l'échange suivant
ignorerait.

### Savoir quel modèle mettre dans `OPENROUTER_MODEL`

Sur une passerelle, le panneau **Modèles disponibles** de l'écran Configuration lit le catalogue
qu'elle publie (`GET /api/agent/llm/models`) et dit, pour chacun, s'il sait **appeler des outils**.
C'est la capacité dont cet agent ne peut pas se passer : un modèle qui ne l'a pas le rend muet.

Trois réponses et non deux — « Outils », « Sans outils », « Non annoncé ». Une passerelle qui ne
publie pas ses paramètres ne refuse rien, et afficher « non » écarterait des modèles utilisables.
Le catalogue est celui que la passerelle déclare : il n'est pas vérifié par un appel réel.

### Un modèle plus léger pour les cycles

Le cycle de supervision appelle le modèle avec la tâche `DIAGNOSTIC`, la conversation avec `CHAT`.
`kex.models` permet de les router séparément, par exemple Opus pour la conversation et un modèle
plus léger pour les cycles, qui partent seuls et se répètent :

```bash
KEX_MODELS_ENABLED=true
KEX_MODELS_ENDPOINTS_PRINCIPAL_PROVIDER=ANTHROPIC
KEX_MODELS_ENDPOINTS_PRINCIPAL_MODEL=claude-opus-5
KEX_MODELS_ENDPOINTS_PRINCIPAL_API_KEY=$ANTHROPIC_API_KEY
KEX_MODELS_ENDPOINTS_LEGER_PROVIDER=ANTHROPIC
KEX_MODELS_ENDPOINTS_LEGER_MODEL=claude-haiku-5-5
KEX_MODELS_ENDPOINTS_LEGER_API_KEY=$ANTHROPIC_API_KEY
KEX_MODELS_ROUTES_CHAT_0=principal
KEX_MODELS_ROUTES_DIAGNOSTIC_0=leger
KEX_MODELS_ROUTES_DIAGNOSTIC_1=principal   # repli si le léger est indisponible
```

Une route Anthropic garde le même cache que le modèle par défaut (historique et bloc système stable,
`LlmRoutingConfig.anthropicOptions`) : sans lui, le modèle léger relirait tout l'historique de la
boucle d'outils au plein tarif. Avant de basculer, rejouer les évals de jugement sur le modèle
candidat (voir [Évals de jugement du modèle](#évals-de-jugement-du-modèle)) : un cycle qui manque une
anomalie coûte plus cher que les jetons économisés.

Les valeurs `provider` acceptées sous `kex.models.endpoints.<id>.provider` sont `ANTHROPIC`,
`OPENAI`, `OPENROUTER`, `GEMINI`, `MISTRAL` et `OPENAI_COMPATIBLE` (URL par défaut résolue
automatiquement si `base-url` est omise). Exemple panachant **Mistral Large** pour la conversation,
**Google Gemini Flash** pour le triage/résumé rapide et **OpenAI** en secours :

```bash
KEX_MODELS_ENABLED=true
KEX_MODELS_ENDPOINTS_MISTRAL_PROVIDER=MISTRAL
KEX_MODELS_ENDPOINTS_MISTRAL_MODEL=mistral-large-latest
KEX_MODELS_ENDPOINTS_MISTRAL_API_KEY=$MISTRAL_API_KEY
KEX_MODELS_ENDPOINTS_GEMINI_PROVIDER=GEMINI
KEX_MODELS_ENDPOINTS_GEMINI_MODEL=gemini-2.5-flash
KEX_MODELS_ENDPOINTS_GEMINI_API_KEY=$GEMINI_API_KEY
KEX_MODELS_ENDPOINTS_OPENAI_PROVIDER=OPENAI
KEX_MODELS_ENDPOINTS_OPENAI_MODEL=gpt-4o
KEX_MODELS_ENDPOINTS_OPENAI_API_KEY=$OPENAI_API_KEY
KEX_MODELS_ROUTES_CHAT_0=mistral
KEX_MODELS_ROUTES_CHAT_1=openai          # bascule automatique sur 429/5xx/timeout
KEX_MODELS_ROUTES_TRIAGE_0=gemini
KEX_MODELS_ROUTES_SUMMARIZATION_0=gemini
```

### Routage étendu, shadow, canary et assistant SQL (`kex.models.*`, `kex.agent.kafka.*`)

| Propriété | Défaut | Rôle |
|---|---|---|
| `kex.models.allowed-private-hosts` | *(vide)* | Hôtes privés ou locaux explicitement autorisés sous `local-only=true` (ex. `vllm`, `loopedqwen`) |
| `kex.models.endpoints.<id>.capabilities.*` | `tool-calling: true`, `structured-output: true`, `streaming: true`, `max-context-tokens: null` | Capacités déclarées de l'endpoint ; `RoutingChatModel` écarte avant appel tout candidat incompatible avec la requête |
| `kex.models.endpoints.<id>.extra-body` | *(vide)* | Champs JSON additionnels fusionnés dans le corps OpenAI/vLLM (ex. paramètres de raisonnement) |
| `kex.models.routes.<TASK>` | *(vide)* | Liste ordonnée d'endpoints par profil (`CHAT`, `TRIAGE`, `DIAGNOSTIC`, `REASONING`, `CODING`, `SQL`, `EXTRACTION`, `SUMMARIZATION`), chacun protégé par son propre disjoncteur, qui ne s'ouvre que sur ce qui fait basculer (transport, 429, 5xx) et jamais sur une requête refusée pour elle-même (400, 413, 422). Un profil sans route prend celle de `CHAT`. Les suggestions de relance du chat demandent `SUMMARIZATION` |
| `kex.models.shadow.{enabled,endpoint,sample-rate,tasks}` | `false`, *(vide)*, `0.05`, *(vide)* | Rejeu asynchrone *Mode A* sans outil MCP ni impact latence, imputé sur le budget isolé `kex-shadow`. Couvre l'appel bloquant et le flux du chat ; au plus quatre rejeux simultanés, les suivants sont sautés (`kex.model.shadow{outcome="skipped"}`) |
| `kex.models.canary.{endpoint,ratio,tenants,tasks}` | *(vide)*, `0.0`, *(vide)*, *(vide)* | Promotion progressive déterministe (SHA-256 locataire + tâche) pour un endpoint déclaré |
| `kex.agent.kafka.sql-validate-tool` | *(vide)* | Outil MCP en lecture seule utilisé par `POST /api/agent/kafka/sql/assist` (profil `SQL`, au plus deux corrections). Vide, la validation répond `UNAVAILABLE` sans jamais se déclarer valide |
| `kex.agent.kafka.activity-tool` | `kex_topic_activity` | Outil relayé par `GET /api/agent/kafka/topics/{topic}/activity` (tiroir d'un topic), sans verdict ajouté |
| `kex.agent.kafka.dlq-tool` | `kex_dlq_diagnosis` | Outil relayé par `GET /api/agent/kafka/topics/{topic}/dlq?source=` ; sans source, la lecture se déclare indisponible au lieu de deviner |
| `kex.agent.kafka.topology-crosscheck.enabled` | `false` (`KEX_AGENT_KAFKA_TOPOLOGY_CROSSCHECK_ENABLED`) | Offre l'outil interne `kafka_topology_crosscheck` : topics nommés dans le code d'un dépôt (lus par Argos Architect) contre topics du cluster. Éteint sans serveur Argos Architect |
| `kex.agent.kafka.topology-crosscheck.connection` | `myarchitec` | Connexion MCP d'Argos Architect |
| `kex.agent.kafka.topology-crosscheck.tool` | `extract_spec_surfaces` | Outil d'Argos Architect qui relève les surfaces du code |
| `kex.agent.kafka.topology-crosscheck.flow-tool` | `kafka_flow_graph` | Outil d'Argos Architect qui rend les flux par service et leurs groupes de consommateurs ; vide, le croisement par service est omis |
| `kex.agent.kafka.topology-crosscheck.max-lag-topics` | `20` | Topics dont les groupes sont relevés dans le cluster (un appel `kex_consumer_lag` chacun) ; au-delà, « groupes non relevés » |
| `kex.agent.kafka.cluster-health-tool` | `kex_cluster_health` | Outil relayé par `GET /api/agent/kafka/cluster` (bandeau santé du cluster du Centre d'opérations) |
| `kex.agent.kafka.catch-up-tool` | `kex_catch_up_estimate` | Outil relayé par `GET /api/agent/kafka/topics/{topic}/groups/{group}/catch-up` (courbe de rattrapage d'un groupe) ; « pas d'estimation » s'affiche avec sa raison |
| `kex.agent.kafka.lag-trend-tool` | `kex_consumer_lag_trend` | Outil relayé par `GET /api/agent/kafka/topics/{topic}/groups/{group}/trend` : le lag courant et le relevé complet précédent, deux points et non une série |
| `kex.agent.kafka.changes-tool` | `kex_recent_changes` | Outil relayé par `GET /api/agent/kafka/changes?topic=…&since=…` (piste « changements Kafka » de la timeline d'incident) ; sans topic, la lecture se déclare indisponible |
| `kex.agent.kafka.deployments-tool` | `kex_deployment_events` | Outil relayé par `GET /api/agent/kafka/deployments?since=…&until=…&service=…` (piste « déploiements » de la timeline d'incident). Les déploiements viennent du topic que la CI/CD alimente, déclaré côté Explorer (`explorer.mcp.deployments.topic`) ; sans lui l'outil répond `NOT_CONFIGURED`, jamais une liste vide |

Chaque destination a son propre délai (`kex.models.endpoints.<id>.timeout`, 45 s par défaut), et la
bascule les enchaîne : une route dont la somme dépasse `kex.agent.request-timeout` coupe la dernière
destination de secours avant qu'elle réponde. L'agent l'écrit au démarrage et la vue Modèle le répète.

L'overlay expérimental [`compose/loopedqwen.yml`](../compose/loopedqwen.yml) monte un service local
`loopedqwen` isolé sur le réseau Compose et route uniquement le profil `REASONING` avec
`capabilities.tool-calling=false` par défaut.

### Un autre fournisseur

| Fournisseur | Starter | `spring.ai.model.chat` | Propriétés |
|---|---|---|---|
| Anthropic | `spring-ai-starter-model-anthropic` | `anthropic` | `spring.ai.anthropic.*` |
| OpenAI / OpenRouter / Google Gemini / Mistral AI | `spring-ai-starter-model-openai` | `openai` | `spring.ai.openai.*` |
| Ollama (local) | `spring-ai-starter-model-ollama` | `ollama` | `spring.ai.ollama.*` |
| Bedrock | `spring-ai-starter-model-bedrock-converse` | `bedrock-converse` | `spring.ai.bedrock.*` |

Ajouter un starter ne suffit pas : chaque autoconfiguration de modèle s'active en l'absence de
propriété (`matchIfMissing`). Sans `spring.ai.model.chat` pour trancher, deux beans `ChatModel`
coexistent et le contexte échoue au démarrage. C'est aussi pourquoi `application.yml` met à `none`
les modalités que le starter OpenAI apporte sans qu'on les demande — embeddings, images,
modération, audio : elles réclameraient une clé, et un `EmbeddingModel` surgi de nulle part
satisferait en silence la base de connaissance, qui doit rester un choix explicite.

<a id="running-from-source"></a>
<a id="lancer-depuis-les-sources"></a>

## Lancer depuis les sources

JDK 25 requis.

```bash
export ANTHROPIC_API_KEY=sk-ant-...   # ou KEX_AGENT_LLM_PROVIDER=openrouter|openai|gemini|mistral + clé associée
export KEX_AGENT_API_KEY="$(openssl rand -hex 32)"

# Sans serveur MCP : l'agent démarre, le catalogue est simplement vide
./mvnw spring-boot:run

# Avec Argos Explorer déjà lancé ailleurs
export EXPLORER_MCP_AUTH_TOKEN=…
export KAFKA_EXPLORER_URL=http://localhost:8080
./mvnw spring-boot:run
```

L'agent écoute sur 8081 ; 8080 est laissé à l'Explorer.

## Stack de fumée

```bash
docker compose -f compose/smoke.yml up -d --wait
```

L'agent et un serveur MCP factice, sans Kafka ni Explorer. C'est ce que monte la CI pour vérifier
que la stack se parle vraiment — image, réseau, propagation du bearer, découverte MCP — sans faire
dépendre le résultat d'un pull Docker Hub anonyme.

## Documentation de l'API

| Route | Contenu |
|---|---|
| `/v3/api-docs` | Description OpenAPI 3.1, générée depuis le code |
| `/swagger-ui.html` | Interface d'exploration |

Les deux sont accessibles sans jeton : la forme de l'API est publique, ses effets ne le sont pas.
Le bouton « Authorize » de Swagger UI attend la valeur de `kex.agent.api-key`.

## Tests

```bash
./mvnw verify                                  # toute la suite
./mvnw test -Dtest=McpStreamableHttpIntegrationTest   # transport MCP réel
```

Aucun secret, aucun accès réseau : le profil `test` fournit une clé factice et désactive le client
MCP, et le test d'intégration monte son propre serveur.

### Évals de jugement du modèle

Exclus de `./mvnw verify` (`@Tag("eval")`) : ils appellent un vrai fournisseur, donc payants et
non déterministes. Trois scénarios (couverture incomplète, mesure absente, verdict d'outil
réinterprété) à rejouer à la main après un changement de modèle ou de prompt de supervision :

```bash
ANTHROPIC_API_KEY=sk-ant-... ./mvnw test -Dtest=ModelJudgmentEvalTest -DexcludedGroups=
```

Sans `ANTHROPIC_API_KEY`, le test se déclare simplement désactivé plutôt que d'échouer
(`@EnabledIfEnvironmentVariable`). Voir « Un éval, pas un test, pour le jugement du modèle » dans
ARCHITECTURE.md.

<a id="publier-l-image"></a>

## Publier l'image

Le workflow `publish.yml` pousse sur Docker Hub **et sur GHCR, en miroir** — le même digest sous
`ghcr.io/devdownin/kex-agent-ai`, sans secret de plus : GHCR se pousse avec le jeton que GitHub
fournit déjà à chaque exécution. **Rien n'est saisi au déclenchement** : sur un tag `vX.Y.Z`, la
version publiée est celle du tag — le pom du checkout est réaligné dessus avant de construire,
jamais commité. Le pom sur `main` garde sa propre valeur ; il n'y a plus de bump à synchroniser à
la main avec le tag.

### Réglages GitHub

`Settings → Secrets and variables → Actions`

| Nom | Type | Défaut si vide | Rôle |
|---|---|---|---|
| `DOCKERHUB_USERNAME` | Variable | *(aucun — échec explicite)* | Identifiant Docker Hub |
| `DOCKERHUB_TOKEN` | Secret | *(aucun — échec explicite)* | Jeton d'accès, **pas** le mot de passe |
| `DOCKERHUB_NAMESPACE` | Variable | `compagnonsdudev` | Organisation ou compte |
| `DOCKERHUB_IMAGE` | Variable | `kex-agent-ai` | Nom du dépôt d'images |

L'identifiant est une variable et non un secret : ce n'en est pas un, et le ranger comme tel le
masque dans les journaux au moment précis où on cherche pourquoi l'authentification a échoué. Le
jeton se crée dans Docker Hub sous `Account settings → Personal access tokens`. La portée
`Read & Write` suffit pour `docker push` ; la synchronisation de la description du dépôt (plus bas)
exige en plus la portée `Delete`, faute de quoi seule cette étape-là échoue — la publication de
l'image, elle, aboutit.

### Publier une version

```bash
git tag v0.2.0
git push origin main --follow-tags
```

Rien de plus : `main` porte la prochaine version `-SNAPSHOT`, puis le workflow réaligne le pom sur le
tag dans son propre checkout (`versions:set`, jamais commité). La même version alimente le JAR,
`/actuator/info` et l'identité du client MCP. Le tag reste refusé s'il porte `SNAPSHOT` : un tag n'est
pas récupérable une fois poussé, et une image dont le contenu change sous le même nom ne veut rien
dire.

Sur un tag, trois étapes de plus s'ajoutent après la publication : une **release GitHub** est créée
(notes générées depuis les commits, marquée préversion pour un tag `-rc`/`-beta`/…), la **description
du dépôt Docker Hub** est resynchronisée depuis [`DOCKERHUB.md`](../DOCKERHUB.md), et un **SBOM** est attesté sur l'image
elle-même — interrogeable après coup (`docker buildx imagetools inspect --format '{{ json .SBOM }}'
compagnonsdudev/kex-agent-ai:0.2.0`), à la différence du SBOM que `ci.yml` dépose en artefact de
build, qui ne voyage pas avec l'image publiée. Aucune des trois ne tourne sur `edge` : une
exécution manuelle n'a rien à annoncer.

### Ce qui est publié

| Déclencheur | Tags |
|---|---|
| Tag `v0.2.0` | `0.2.0`, `0.2`, `0`, `latest`, `sha-<court>` |
| Tag `v0.2.0-rc1` | `0.2.0-rc1`, `sha-<court>` |
| Lancement manuel | `edge`, `sha-<court>` |

Une préversion ne déplace ni `latest` ni les tags mobiles : un `docker pull` sans tag ne doit pas
ramener du code qu'on n'a pas fini de juger.

La suite complète (`./mvnw verify`) tourne **avant** la publication, sur la même révision : le
workflow CI ne se déclenche pas sur un tag, s'y fier publierait le résultat d'une autre révision.
L'image est aussi **passée au scanner de vulnérabilités** (Trivy) avant de partir sur un registre
public : construite en local, scannée, puis reconstruite — depuis le cache, donc quasiment gratuite
la seconde fois — et poussée seulement si rien de `CRITICAL` ou `HIGH` avec correctif disponible n'y
traîne. Une CVE sans correctif dans l'image de base ne bloque pas : bloquer dessus serait bloquer
indéfiniment sur quelque chose qu'aucune version de cette image ne peut corriger seule.

Après le `push`, l'image est retirée du cache local, retéléchargée depuis le registre et démarrée —
un `push` réussi dit que les couches sont parties, pas que le manifeste est servable.

`linux/amd64` seulement. Une image arm64 supposerait QEMU et une compilation Maven émulée, soit un
ordre de grandeur de plus sur la durée.

La page du dépôt Docker Hub est poussée depuis [`DOCKERHUB.md`](../DOCKERHUB.md), pas depuis le
`README.md` : la vitrine du dépôt s'adresse à qui lit le code, la page du registre à qui lance
l'image sans l'avoir clonée — tags disponibles, variables d'environnement, sondes. Les liens relatifs
du README, eux, ne mènent nulle part depuis Docker Hub.

### Utiliser l'image publiée

```bash
docker run --rm -p 8081:8081 \
  -e ANTHROPIC_API_KEY=sk-ant-... -e KEX_AGENT_API_KEY=secret \
  compagnonsdudev/kex-agent-ai:latest

# Ou son miroir GHCR — même digest, pas de compte Docker Hub à créer pour le tirer
docker run --rm -p 8081:8081 \
  -e ANTHROPIC_API_KEY=sk-ant-... -e KEX_AGENT_API_KEY=secret \
  ghcr.io/devdownin/kex-agent-ai:latest
```

`docker-compose.yml` construit l'image localement (`build: .`) : c'est une stack de développement,
et bâtir ce qu'on vient de modifier est ce qu'on y attend.

## Construire l'image

```bash
docker build -t kex-agent-ai:dev .
docker run --rm -p 8081:8081 \
  -e ANTHROPIC_API_KEY=sk-ant-... -e KEX_AGENT_API_KEY=secret \
  kex-agent-ai:dev
```

Construction multi-étapes sur **JDK 21** (`eclipse-temurin:21-jdk` → `21-jre`), via le wrapper Maven,
avec cache BuildKit du dépôt local. L'exécution se fait sous l'UID `10001`, pas root.

## Extensions governed by default

- `kex.agent.channels.enabled=false` by default. When enabled, configure only HTTPS Slack/Teams webhooks or SMTP recipients; approval links always return to the authenticated console.
- `kex.agent.automation.enabled=false` by default and requires `shared-memory`. Set `kex.agent.automation.read-only-tools` explicitly; an empty allowlist refuses startup rather than allowing arbitrary MCP tools.
- `kex.models.enabled=false` by default. Routes are operator-owned under `kex.models.routes`; `local-only=true` rejects hosted endpoints. `application-ollama.yml` and `application-vllm.yml` provide local OpenAI-compatible profiles.
- `kex.mcp.server.enabled=false` by default. If enabled, set explicit `kex.mcp.server.allowed-origins` values.
- `kex.mcp.runtime.isolation.enabled=false` par défaut : une commande STDIO enregistrée s'exécute
  alors directement sur l'hôte, pas dans le conteneur `docker run --read-only --network=none
  --cap-drop=ALL` que `IsolatedStdioCommand` sait construire. La première ligne de défense reste
  `kex.mcp.runtime.allowed-stdio-commands` (`KEX_MCP_STDIO_ALLOWED_COMMANDS`, liste blanche vide par
  défaut) : une clé ADMIN compromise ne devient pas un shell arbitraire, isolation activée ou non.
  Activer l'isolation ajoute une seconde ligne, mais exige alors une image approuvée par commande
  autorisée (`kex.mcp.runtime.isolation.images`) — sans repli sur l'hôte si aucune image n'est
  déclarée pour la commande.
- Automatic procedures are stored as pending skills and need an authenticated operator review before they enter durable context.
- `kex.mcp.catalog.sources.docker.enabled=false` et `kex.mcp.catalog.sources.official-registry.enabled=true`
  par défaut : lister `GET /api/agent/mcp/catalog/discover` consulte le registre officiel MCP.
  Définir `KEX_MCP_CATALOG_OFFICIAL_REGISTRY_ENABLED=false` pour désactiver cet accès réseau ;
  Docker Hub reste désactivé tant que l'opérateur ne l'active pas. Voir `docs/MCP.md#découvrir-des-serveurs-depuis-des-registres-externes`
  pour la note de confiance et les critères éliminatoires qui gardent l'installation ADMIN-seule.

## Protocole A2A v1.0.1 (`kex.a2a.*`)

- `kex.a2a.client.self-agent-id` (`kex-anharness` par défaut) : identifiant propagé dans `X-Kex-A2A-Visited` pour détecter les boucles de délégation.
- `kex.a2a.client.request-timeout` (`30s` par défaut) : délai d'attente des en-têtes d'un appel vers un agent distant, puis délai de lecture de son corps (l'un et l'autre bornés). Un envoi bloquant d'une délégation attend plutôt jusqu'à l'échéance de celle-ci, entre ce délai et `stream-timeout`.
- `kex.a2a.client.stream-timeout` (`10m` par défaut) : durée totale d'un flux SSE (`SendStreamingMessage`), corps compris, et plafond du délai d'un envoi bloquant ; au-delà, le flux est fermé et l'appel échoue en indisponibilité.
- `kex.a2a.client.max-response-bytes` (`262144` par défaut, borné `1024..10485760`) : plafond de taille des réponses JSON-RPC et flux SSE distants.
- `kex.a2a.client.max-depth` (`1` par défaut, borné `1..8`) : profondeur maximale d'une chaîne de délégation A2A.
- `kex.a2a.client.allow-private-network` (`false` par défaut) et `kex.a2a.client.allowed-private-hosts` (vide par défaut) : garde-fou SSRF — toute adresse loopback/privée/link-local est bloquée par défaut. `allow-private-network=true` ouvre le réseau privé mais pas le lien local ni les métadonnées du nuage (`169.254.0.0/16`, `fe80::/10`, `fd00:ec2::254`) ; seul un hôte nommé dans `allowed-private-hosts` y accède.
- `kex.a2a.client.storage-path` (`.kex/a2a-agents.enc`) et `kex.a2a.client.storage-key` : stockage fichier chiffré du registre d'agents A2A hors profil `shared-memory` (sous `shared-memory`, PostgreSQL via `V12__a2a_agents.sql` et `V13__a2a_delegations.sql`). L'image Docker le place sous `/var/lib/kex` (`KEX_A2A_CLIENT_STORAGE_PATH`).
- `kex.a2a.client.delegations-path` (`.kex/a2a-delegations.json` ; `/var/lib/kex/a2a-delegations.json` dans l'image) : délégations A2A hors `shared-memory`, en JSON non chiffré (messages et réponses distantes compris). Vide : en mémoire, perdues au redémarrage.
- `kex.a2a.server.enabled` (`false` par défaut) : active l'exposition A2A v1.0 (`GET /.well-known/agent-card.json`, public ; `POST /api/agent/a2a/v1`, JSON ou `text/event-stream` selon la méthode ; `POST /api/agent/a2a/v1/stream`, ancien flux des clients Argos Supervisor ≤ 0.43), strictement en lecture seule.
- `kex.a2a.server.public-base-url` (`http://localhost:8081` par défaut) : URL explicite publiée dans l'Agent Card (jamais dérivée de l'en-tête `Host`).
- `kex.a2a.server.max-request-bytes` (`65536`), `kex.a2a.server.max-tasks-per-tenant` (`200` ; les tâches terminées les plus anciennes sont oubliées d'abord, une tâche active jamais : au plafond, une nouvelle requête est refusée), `kex.a2a.server.read-only-tools` (liste blanche d'outils autorisés pour les requêtes A2A entrantes ; vide par défaut, c'est-à-dire aucun outil).
- `kex.a2a.server.task-timeout` (`15m` par défaut) : au-delà, une tâche encore active est déclarée interrompue (`TASK_STATE_FAILED`) à sa lecture. Les tâches vivent en mémoire hors profil `shared-memory`, en base (`V15__a2a_server_tasks.sql`) sous ce profil.

## Supervision applicative AMIS (`kex.agent.amis.*`)

Module d'intégration multi-Prometheus et Alertmanager spécifié dans [`docs/ARGOS-SUPERVISION-AMIS.md`](ARGOS-SUPERVISION-AMIS.md) (v3.0). **Éteint par défaut** (`kex.agent.amis.enabled=false`) afin de n'exposer aucune route `/api/v1/monitoring/**` ni `/api/v1/ingestion/**` tant qu'il n'est pas activé explicitement.

| Propriété | Variable d'env | Défaut | Pourquoi cette valeur |
|---|---|---|---|
| `kex.agent.amis.enabled` | `KEX_AGENT_AMIS_ENABLED` | `false` | Opt-in explicite ; sans elle les routes AMIS répondent `404` et l'entrée **Supervision AMIS** reste masquée (`whoami.features.amis=false`) |
| `kex.agent.amis.max-payload-bytes` | `KEX_AGENT_AMIS_MAX_PAYLOAD_BYTES` | `1048576` (1 MiB) | Borne la mémoire sur les webhooks entrants ; tout corps au-delà est rejeté (`413`) sans parsing JSON |
| `kex.agent.amis.max-alerts-per-payload` | `KEX_AGENT_AMIS_MAX_ALERTS_PER_PAYLOAD` | `500` | Protège le cycle de vie contre les tempêtes d'alertes ; l'excédent est compté (`overflowCount`) et mis en quarantaine, jamais perdu en silence |
| `kex.agent.amis.max-json-depth` / `max-string-length` | `KEX_AGENT_AMIS_MAX_JSON_DEPTH` / `…_MAX_STRING_LENGTH` | `32` / `65536` | Prévient les dénis de service par imbrication profonde ou chaînes géantes dès la lecture Jackson |
| `kex.agent.amis.rate-limit-per-minute` | `KEX_AGENT_AMIS_RATE_LIMIT_PER_MINUTE` | `600` | Plafond par endpoint webhook avant le contrôle de contenu |
| `kex.agent.amis.hmac-replay-window` | `KEX_AGENT_AMIS_HMAC_REPLAY_WINDOW` | `5m` | Fenêtre d'horodatage et d'anti-rejeu exact pour les webhooks HMAC-SHA256 (`WEBHOOK_GENERIC`) |
| `kex.agent.amis.secret-rotation-window` | `KEX_AGENT_AMIS_SECRET_ROTATION_WINDOW` | `7d` | Durée de grâce double-clé (`primary` + `secondary`) pour tourner un secret webhook sans coupure |
| `kex.agent.amis.max-labels` / `max-label-length` | `KEX_AGENT_AMIS_MAX_LABELS` / `…_MAX_LABEL_LENGTH` | `64` / `256` | Borne la taille des événements normalisés et évite la dérive de stockage |
| `kex.agent.amis.clock-skew-tolerance` | `KEX_AGENT_AMIS_CLOCK_SKEW_TOLERANCE` | `5m` | Tolérance de dérive d'horloge sur `startsAt` / `occurredAt` |
| `kex.agent.amis.allow-private-network` | `KEX_AGENT_AMIS_ALLOW_PRIVATE_NETWORK` | `false` | Garde-fou SSRF sur les sources Prometheus/Alertmanager (`Redirect.NEVER`) ; même à `true`, les adresses link-local / métadonnées nuage (`169.254.0.0/16`) restent bloquées |
| `kex.agent.amis.allowed-private-hosts` | `KEX_AGENT_AMIS_ALLOWED_PRIVATE_HOSTS` | `[]` | Liste blanche explicite d'hôtes privés (ex. `prometheus.internal`, `127.0.0.1`) |
| `kex.agent.amis.encryption-key` | `KEX_AGENT_AMIS_ENCRYPTION_KEY` | `""` | Clé AES-256 (Base64 de 32 octets) requise uniquement si une source choisit `rawStoragePolicy: ENCRYPTED_RAW` |
| `kex.agent.amis.intake.auto-run` | `KEX_AGENT_AMIS_INTAKE_AUTO_RUN` | `false` | Garde le lancement automatique des boucles LLM éteint par défaut lors du pont `AmisAlertIntakeBridge` → `AlertIntake` |
| `kex.agent.amis.intake.open-on-replay` | `KEX_AGENT_AMIS_INTAKE_OPEN_ON_REPLAY` | `false` | Un événement issu d'un job de replay (`EventOrigin.REPLAY`) n'ouvre jamais d'investigation par défaut (§13.2) |
| `kex.agent.amis.kafka.enabled` / `bootstrap-servers` | `KEX_AGENT_AMIS_KAFKA_ENABLED` / `…_BOOTSTRAP_SERVERS` | `false` / `localhost:9092` | Active le relais sortant de l'outbox shardée vers Kafka (`KafkaAlertEventPublisher`) en parallèle du pont `AlertIntake` |

### Rôles RBAC dédiés AMIS (séparation des privilèges)

Les six rôles AMIS se déclarent via `kex.agent.api-key-roles` ou le mappage OIDC ; aucun rôle générique `CHAT` ne peut lire ou administrer AMIS :

- **`MONITORING_VIEWER`** : lecture seule (sources, alertes, événements, santé, audit, formats inconnus, quarantaine, parseurs).
- **`MONITORING_OPERATOR`** : ajoute l'exécution de requêtes PromQL gardées (`/query`), la réconciliation Push/Pull (`/reconcile`), les tests de connectivité et de parseurs, la clôture de quarantaine et les jobs de replay (`DRY_RUN` / `APPLY`).
- **`MONITORING_ADMIN`** : gestion complète des sources, rotation des secrets webhook et suppression (ne peut ni lire un payload brut ni promouvoir un parseur déclaratif).
- **`PARSER_ADMIN`** : création de parseurs déclaratifs DSL, proposition de mapping en `DRAFT` (`/propose-mapping`) et transitions de cycle de vie (`DRAFT → TESTED → SHADOW → ACTIVE → DEPRECATED → RETIRED`), sous **principe des quatre yeux** (l'auteur ne peut jamais promouvoir lui-même en `ACTIVE`).
- **`RAW_PAYLOAD_READER`** : seul rôle autorisé à appeler `GET /api/v1/ingestion/notifications/{id}/payload` (chaque lecture est inscrite dans le journal d'audit chaîné).
- **`MONITORING_SERVICE`** : réservé aux appels service-à-service vers la façade ENF fermée (`POST /api/v1/monitoring/requirements/evaluate`).

Sous le profil `shared-memory`, tout l'état AMIS (sources, santé, notifications, alertes, transitions, quarantaine, audit chaîné, parseurs DSL, shadow, outbox shardée à baux et jobs de replay) bascule automatiquement sur PostgreSQL via les migrations Flyway `V23__amis_core.sql` et `V24__amis_lot4_dsl_outbox_replay.sql`.

