# Observabilité

> Guide d'[Argos Supervisor](../README.fr.md), de la [suite ARGOS](https://devdownin.github.io/Argos/).

Un service dont chaque requête coûte de l'argent se surveille d'abord par le coût. Cette page dit
quelles métriques existent, où les lire et lesquelles méritent une alerte.

## Où

`GET /actuator/prometheus`, au format d'exposition Prometheus.

L'endpoint **n'est pas ouvert** : il porte le modèle utilisé, le volume de jetons consommés et les
outils appelés. Seul `/actuator/health` est en `permitAll`, pour les sondes de conteneur. Le scraper
présente une clé nommée de rôle `METRICS`, qui lit `/actuator/prometheus` et rien d'autre — ni
l'API, ni les autres endpoints d'actuator. La clé `ADMIN` marche aussi, mais un collecteur n'a pas à
pouvoir changer la politique de supervision :

```yaml
kex:
  agent:
    api-keys:
      prometheus: ${KEX_AGENT_METRICS_KEY}
    api-key-roles:
      prometheus: METRICS
```

```yaml
scrape_configs:
  - job_name: kex-agent-ai
    metrics_path: /actuator/prometheus
    authorization:
      type: Bearer
      credentials_file: /etc/prometheus/kex-agent-token
    static_configs:
      - targets: ["kex-agent-ai:8081"]
```

## Ce qui est mesuré

### Coût

| Métrique | Origine | Étiquettes utiles |
|---|---|---|
| `gen_ai_client_token_usage` | Spring AI | `gen_ai_token_type` (`input` / `output` / `total`), `gen_ai_request_model` |
| `gen_ai_client_operation_seconds` | Spring AI | `gen_ai_operation_name`, `gen_ai_request_model`, `error` |

Les compteurs de jetons n'existent que parce qu'un `MeterRegistry` est présent :
`ChatObservationAutoConfiguration` n'enregistre `ChatModelMeterObservationHandler` qu'à cette
condition. `KexAgentApplicationTests` vérifie que le bean est bien là, pour qu'un retrait de la
dépendance Prometheus ne rende pas le coût silencieusement invisible.

Chaque appel incrémente **trois** séries — `input`, `output` et `total`, qui est leur somme. Une
somme sans filtre ni regroupement sur `gen_ai_token_type` compte donc chaque jeton deux fois :
filtrer sur `gen_ai_token_type="total"`, ou regrouper par type comme la requête d'alerte plus bas.
La tuile « Jetons consommés » de la page Système lit `?tag=gen_ai.token.type:total` pour la même
raison. Le compteur n'existe qu'après le premier appel au modèle : avant, l'endpoint répond `404`,
ce que la tuile lit comme un vrai zéro (« 0 depuis le démarrage ») ; toute autre erreur s'affiche
« non mesuré ».

Les compteurs sont agrégés par modèle, **pas par conversation** : un `conversationId` en étiquette
ferait exploser la cardinalité. Pour imputer un coût à un échange précis, lire la réponse plutôt que
les métriques : `POST /api/agent/chat` et `/chat/structured` rendent `usage.inputTokens` et
`usage.outputTokens` — `null` quand le fournisseur ne les compte pas, jamais `0`, une mesure absente
n'étant pas une consommation nulle.

Ces réponses portent aussi `finishReason`, dans le vocabulaire du fournisseur (`max_tokens` chez
Anthropic, `length` chez OpenAI) : sans lui, une réponse coupée au plafond `max-tokens` se lit
exactement comme une réponse complète. Le chemin en flux (`/chat/stream` et l'espace utilisateur)
émet ces mêmes métadonnées (`finishReason` et `usage`) dans un événement SSE `metadata` juste avant
`done` : la console marque le tour concerné et l'espace utilisateur classe une réponse tronquée en
`PARTIAL`.

`kex.agent.token-budget.daily-limit` (`0` par défaut, illimité) plafonne ce que ces mêmes compteurs
accumulent par jour, toutes conversations confondues — le seul frein d'un cycle de supervision qui
part sans clic (`kex.agent.supervision.schedule.enabled`). Budget épuisé, l'état de l'agent passe
`DEGRADED` (`GET /api/agent/supervision/status`) plutôt que de le découvrir dans les métriques
après coup.
Les [réservations persistées](VERIFIED-LEARNING-BUDGETS.md) couvrent tous les tours LLM, les flux interrompus et les coûts configurés des outils. Le profil `shared-memory` partage les budgets entre répliques via JDBC.

### Questions de relance

| Métrique | Étiquettes | Sens |
|---|---|---|
| `kex_agent_suggestions_calls_total` | `outcome` (`offered`, `empty`, `timeout`, `failed`, `unavailable`) | Un appel au modèle pour des suggestions, et son issue |
| `kex_agent_suggestions_offered_total` | — | Questions proposées sous une réponse |
| `kex_agent_suggestions_used_total` | — | Questions envoyées telles quelles après un clic (signalées par la console) |

Chaque suggestion coûte un appel au modèle. `used / offered` dit si cet appel en vaut la peine : une
question retouchée avant l'envoi devient celle de la personne et n'est pas comptée.

### Second avis

| Métrique | Étiquettes | Sens |
|---|---|---|
| `kex_agent_second_opinion_calls_total` | `outcome` (`accord`, `reserves`, `desaccord`, `unreadable`, `timeout`, `failed`, `unavailable`) | Une réponse relue à la demande, et l'issue |

### Avis sur les réponses

| Métrique | Étiquettes | Sens |
|---|---|---|
| `kex_agent_answers_feedback_total` | `rating` (`helpful`, `unhelpful`), `reason` (`none`, `wrong_figures`, `incomplete`, `off_topic`, `too_long`, `other`), `endpoint` | Un avis donné sous une réponse de la conversation (`POST /api/agent/chat/feedback`) |

`endpoint` est la destination du routeur de modèles, `default` sans routeur, `unknown` si le nom reçu
n'est pas déclaré. Part des réponses jugées utiles, par modèle, sur sept jours :

```promql
sum by (endpoint) (increase(kex_agent_answers_feedback_total{rating="helpful"}[7d]))
  / sum by (endpoint) (increase(kex_agent_answers_feedback_total[7d]))
```

Seules les réponses notées comptent : une réponse sans avis n'est ni bonne ni mauvaise.

### Outils

| Métrique | Couvre | Étiquettes |
|---|---|---|
| `spring_ai_tool_call_seconds` | Les outils choisis par le modèle, via Spring AI | `tool_name`, `error` |
| `kex_mcp_tool_call_seconds` | `POST /mcp/servers/{connection}/tools/{tool}`, l'appel direct | `connection`, `tool`, `error` |
| `kex_mcp_server_up` | 1 si le client MCP de cette connexion est initialisé, 0 sinon | `connection` |
| `kex_agent_tool_read_cache_total` | Le cache des lectures d'outils ([HARNESS-CONTEXT](HARNESS-CONTEXT.md#cache-des-lectures-doutils)) | `tool`, `outcome` (`hit`, `miss`, `bypass`, `uncached`) |

`hit / (hit + miss)` par outil donne le taux de succès du cache, à lire sur une fenêtre juste après un
redémarrage (à froid) puis sur une fenêtre ultérieure (à chaud) ; `bypass` compte ce que la
supervision et les automatisations ont lu à la source.

Le second existe parce que le chemin direct ne passe pas par Spring AI : sans lui, la latence et les
échecs de cet endpoint ne seraient mesurés nulle part.

`GET /api/agent/mcp/metrics` agrège le même compteur par connexion et par outil (nombre d'appels,
durée moyenne) pour la console — plus lisible qu'un scrape Prometheus pour un opérateur qui regarde
le Control Center plutôt que Grafana.

### HTTP et JVM

`http_server_requests_seconds` (par `uri`, `status`, `outcome`) et les métriques JVM standard,
fournies par Spring Boot.

### Résilience

| Métrique | Origine | Étiquettes utiles |
|---|---|---|
| `resilience4j_circuitbreaker_state` | `mcp-tool-<connexion>` par serveur MCP, `mcp-tool` (chemin piloté par le modèle), `a2a-agent-<id>` par agent A2A, `agent-model` (fournisseur unique), `agent-model-<endpoint>` (routeur multi-modèle) | `name`, `state` (`closed`/`open`/`half_open`) |
| `resilience4j_circuitbreaker_calls_seconds` | idem | `name`, `kind` (`successful`/`failed`/`not_permitted`) |
| `resilience4j_retry_calls` | `mcp-tool` seulement | `name`, `kind` (`successful_without_retry`/`successful_with_retry`/`failed_with_retry`) |

### Routage multi-modèle

| Métrique / Signal | Couvre | Étiquettes / Détails |
|---|---|---|
| `kex_model_calls_total` (`kex.model.calls`) | Chaque sélection effective ou bascule du routeur `RoutingChatModel` | `endpoint`, `task`, `outcome` (`success` / `fallback_success` / `circuit_open` / `error`) |
| `kex_model_shadow_total` (`kex.model.shadow`) | Replay asynchrone Shadow *Mode A* sous budget `kex-shadow` | `endpoint`, `task`, `outcome` (`ok` / `error`) |
| `GET /api/agent/llm` | Synthèse console sans secret : endpoints, disjoncteurs, Canary actif (`canary`) et Shadow Mode A (`shadow`) | Rôle `OPERATOR` / `ADMIN` (affiché dans Configuration) |
| Événement de cycle `"Routage d'analyse"` | Trace du chemin utilisé lorsque `kex.agent.supervision.two-phase-reasoning=true` | Phase 1 `DIAGNOSTIC` (collecte MCP) + Phase 2 `REASONING` (synthèse JSON) |

### ARGOS (manifestes, propositions, réconciliation)

Sous `kex.agent.argos.manifests.enabled` ; les deux dernières lignes demandent aussi
`kex.agent.argos.sync.enabled`. Jamais de composant ni de commit en étiquette. Une mesure absente vaut
`NaN`, pas zéro.

| Métrique | Couvre | Étiquettes |
|---|---|---|
| `kex_argos_manifest_last_received_age_seconds` | Fraîcheur : temps depuis le dernier manifeste en vigueur reçu (`NaN` sans manifeste) | — |
| `kex_argos_manifest_events_up` | 1 si la lecture de l'événement « manifeste publié » avance, 0 si elle est interrompue. Alerter à 0 pendant plus de 5 min. Même état dans `/actuator/health` (`argosManifestEvents`) | — |
| `kex_argos_manifest_delivery_delay_seconds` | De la publication d'un manifeste à sa réception (quand la date de publication est connue) | — |
| `kex_argos_proposals` | Propositions par état | `state` |
| `kex_argos_proposal_approval_delay_seconds` | De la proposition à son approbation | — |
| `kex_argos_reconciliations_total` | Réconciliations vers Explorer terminées : la réussite est `verified / (verified + failed)` | `outcome` (`verified`, `failed`) |
| `kex_argos_reconciliation_duration_seconds` | D'un essai d'application à sa vérification ou à son échec | `outcome` |
| `kex_argos_proposal_lead_time_seconds` | De l'approbation à la supervision vérifiée, reprises comprises | — |
| `kex_argos_requirements` | Exigences mesurées dans Prometheus, par verdict du dernier contrôle | `status` (`CONFORM`, `BREACHED`, `INCONCLUSIVE`, `UNKNOWN`, `UNSUPPORTED`) |
| `kex_argos_drift_components` | Composants par statut de dérive dans Explorer (`UNKNOWN` : Explorer illisible) | `status` (`CONFORM`, `DRIFTED`, `UNKNOWN`) |
| `kex_argos_drift_check_age_seconds` | Âge du plus ancien contrôle de dérive (`NaN` sans contrôle) | — |

### Protocole A2A v1.0.1

| Métrique | Couvre | Étiquettes |
|---|---|---|
| `kex_a2a_client_calls_total` / `kex_a2a_client_duration_seconds` | Appels sortants JSON-RPC bloquants vers un agent A2A approuvé (les flux SSE ne sont pas comptés) | `operation` (`SendMessage`, `GetTask`, `CancelTask` ; l'ancien nom en plus quand le pair a demandé le repli), `outcome` (`ok`, `error`, `circuit_open`) |
| `kex_a2a_server_requests_total` / `kex_a2a_server_duration_seconds` | Requêtes `SendMessage` entrantes du serveur A2A (`kex.a2a.server.enabled=true` ; les flux ne sont pas comptés) | `method` (`message/send`, nom historique conservé pour ne pas casser les tableaux de bord), `outcome` |
| `kex_a2a_missions_executed_total` / `kex_a2a_missions_duration_seconds` | Missions multi-agents (MCP + A2A) séquentielles ou parallèles | `mode`, `verdict` |

`GET /api/agent/a2a/metrics` expose une synthèse instantanée (`clientCalls`, `clientErrors`, `serverRequests`, `serverErrors`, `missionsExecuted`, `missionsComplete`) sans nécessiter de scraper Prometheus.

### Mémoire, déduplication delta, rappel hybride et consolidation

Étiquettes à faible cardinalité uniquement (jamais de locataire, identifiant de conversation ou nom d'alerte).

| Métrique | Couvre | Étiquettes |
|---|---|---|
| `kex_harness_delta_blocks_total` (`kex.harness.delta.blocks`) | Blocs de contexte évalués par `SessionDeltaTracker` (`kex.agent.harness.delta.enabled=true`) | `outcome` (`delivered`, `omitted`) |
| `kex_harness_delta_chars_saved_total` (`kex.harness.delta.chars.saved`) | Caractères de contexte économisés par déduplication `--delta` | — |
| `kex_harness_delta_clears_total` (`kex.harness.delta.clears`) | Réinitialisations de l'état delta (compaction ou purge de session) | — |
| `kex_memory_bitemporal_conflicts_total` (`kex.memory.bitemporal.conflicts`) | Conflits de croyances opérationnelles détectés lors de `MemoryService.remember` | — |
| `kex_memory_bitemporal_reads_total` (`kex.memory.bitemporal.reads`) | Lectures mémoire de faits (`recall` vs `recallAt` historique) | `mode` (`current`, `as_of`) |
| `kex_recall_intent_total` (`kex.recall.intent`) | Distribution des intentions classées par `QueryIntentRouter` lors du rappel hybride | `intent` (`exact_identifier`, `how_to_runbook`, `incident_diagnosis`, `why_history`, `broad_recall`) |
| `kex_recall_channel_hits_total` (`kex.recall.channel.hits`) | Recherches hybrides ayant produit au moins un candidat par canal RRF | `channel` (`lexical`, `vector`, `topology`, `temporal`, `guardrail`) |
| `kex_recall_vector_fallback_total` (`kex.recall.vector.fallback`) | Replis silencieux du 5e canal vectoriel vers les 4 canaux déterministes | — |
| `kex_memory_consolidation_runs_total` (`kex.memory.consolidation.runs`) | Analyses de consolidation exécutées à la demande (`GET /api/agent/skills/consolidation`) | — |
| `kex_memory_consolidation_proposals_total` (`kex.memory.consolidation.proposals`) | Signaux détectés par la consolidation gouvernée | `kind` (`quasi_duplicate`, `stale_anchor`, `incident_cluster`, `fact_conflict`) |
| `kex_memory_consolidation_drafts_total` (`kex.memory.consolidation.drafts`) | Brouillons de runbooks `PENDING` créés depuis la consolidation | — |

### Supervision applicative AMIS (`argos_amis_*`)

Actif lorsque `kex.agent.amis.enabled=true` (`AmisMetrics`). Aucun `fingerprint`, `alertname`,
identifiant de notification ni URL libre ne figure en étiquette ; le label `tenant_id` est borné à
100 locataires distincts (bascule sur `_other` au-delà) pour protéger la cardinalité Prometheus.

| Métrique | Couvre | Étiquettes |
|---|---|---|
| `argos_amis_webhook_requests_total` (`argos.amis.webhook.requests`) | Requêtes webhook reçues sur `/api/v1/ingestion/webhooks/{endpointId}` | `tenant_id`, `source_key`, `http_status` |
| `argos_amis_webhook_rejected_total` (`argos.amis.webhook.rejected`) | Webhooks rejetés avant traitement (auth, HMAC, taille, JSON, débit) | `tenant_id`, `source_key`, `reason` |
| `argos_amis_webhook_truncated_alerts_total` / `…_overflow_alerts_total` | Alertes tronquées côté émetteur (`truncatedAlerts`) ou dépassant `maxAlertsPerPayload` | `tenant_id`, `source_key` |
| `argos_amis_payload_persist_duration_seconds` | Latence de persistance brute avant réponse `202 Accepted` | `source_key` |
| `argos_amis_payloads_quarantined_total` | Payloads ou items isolés en quarantaine | `tenant_id`, `source_key`, `reason` |
| `argos_amis_parser_executions_total` / `argos_amis_processing_duration_seconds` | Exécutions et latence des parseurs natifs, DSL `active` et `shadow` | `parser_id`, `mode`, `outcome` |
| `argos_amis_prometheus_requests_total` / `…_request_duration_seconds` | Appels Pull vers chaque Prometheus (`query`, `query_range`, `alerts`, `rules`, `ready`) | `tenant_id`, `source_key`, `endpoint`, `outcome` |
| `argos_amis_reconciliation_mismatches_total` | Écarts détectés entre Push Alertmanager et Pull Prometheus (`PushPullReconciler`) | `tenant_id`, `source_key`, `kind` |
| `argos_amis_outbox_deliveries_total` | Livraisons de l'outbox shardée (`published`, `retry`, `dead_letter`) | `tenant_id`, `topic`, `outcome` |
| `argos_amis_replay_jobs_total` | Jobs de replay `DRY_RUN` / `APPLY` terminés, annulés ou en échec | `tenant_id`, `mode`, `outcome` |
| `argos_amis_source_health` | Jeu d'états exclusif par source (`1` pour l'état courant, `0` sinon) | `tenant_id`, `source_key`, `state` (`up`, `degraded`, `down`, `unknown`) |

Chaque source Prometheus dispose en outre de son propre disjoncteur Resilience4j
`amis-prom-<tenant>-<sourceKey>` (exposé dans `resilience4j_circuitbreaker_state`) et d'un
bulkhead de 4 requêtes simultanées. Sans Prometheus, `GET /api/v1/monitoring/health` et
`GET /api/v1/monitoring/audit/integrity` livrent instantanément la synthèse santé, la quarantaine,
la profondeur/ancienneté d'outbox et l'intégrité SHA-256 du journal d'audit AMIS.

Un disjoncteur ouvert (`resilience4j_circuitbreaker_state{state="open"} == 1`) dit qu'une
intégration échoue déjà assez pour que l'agent ait cessé de la solliciter — plus précis et plus
rapide que d'attendre la remontée des `503`/`502` HTTP.

Chaque connexion a son disjoncteur (`mcp-tool-<connexion>`), pour l'appel direct
(`POST /mcp/servers/{connection}/tools/{tool}`) comme pour les outils que le modèle appelle : un
serveur MCP en panne n'échoue vite que ses propres appels, pas ceux des autres. Le disjoncteur
commun `mcp-tool` ne sert plus qu'à un outil dont la connexion n'a pas pu être lue. `McpServerInfo.circuitBreakerState`
et la pastille de la vue technique portent donc l'état réel de la connexion, quel que soit le chemin
qui l'a mise en défaut.

Même état, sans Prometheus : `GET /api/agent/supervision/status` (`circuitBreakers`) et la fiche
Agent du Control Center l'affichent directement, une pastille par disjoncteur.

## Ce qui mérite une alerte

| Signal | Requête | Pourquoi |
|---|---|---|
| Dérive du coût | `sum(rate(gen_ai_client_token_usage_total[1h])) by (gen_ai_token_type)` | Une boucle d'outils ou un prompt qui grossit se voient ici avant la facture |
| Échecs d'outils | `sum(rate(kex_mcp_tool_call_seconds_count{error!="none"}[5m]))` | Un serveur MCP dégradé rend des réponses fausses plutôt qu'une erreur visible |
| Plafond atteint | `rate(http_server_requests_seconds_count{status="504"}[5m])` | Le plafond `kex.agent.request-timeout` se déclenche : échanges trop longs |
| Serveur MCP muet | `kex_mcp_tool_call_seconds_count{error!="none"}` en hausse avec `503` côté HTTP | Initialisation impossible, l'agent tourne sans ses outils |
| Disjoncteur ouvert | `resilience4j_circuitbreaker_state{state="open"} == 1` | Une intégration (serveur MCP, source Prometheus AMIS ou fournisseur du modèle) échoue en série |
| Source AMIS indisponible | `argos_amis_source_health{state="down"} == 1` | Une source Prometheus/Alertmanager ne répond plus ; ses alertes basculeront en `UNKNOWN`, jamais en `RESOLVED` |
| Quarantaine AMIS en hausse | `sum(rate(argos_amis_payloads_quarantined_total[15m])) by (reason) > 0` | Un format webhook inconnu, ambigu ou en overflow nécessite un parseur DSL ou un replay |
| Dead-letter outbox AMIS | `increase(argos_amis_outbox_deliveries_total{outcome="dead_letter"}[15m]) > 0` | Des événements d'alerte normalisés n'ont pas pu atteindre `AlertIntake` / Kafka après tous les essais |

## Traçage

Éteint par défaut (`management.tracing.sampling.probability: 0`) : le pont OpenTelemetry crée un
`Tracer` même sans collecteur en face, mais rien n'est exporté tant qu'une installation ne le
demande pas explicitement. Pour l'activer :

```bash
export KEX_AGENT_TRACING_SAMPLING=1        # ou une fraction, 0.1 par exemple
export KEX_AGENT_OTLP_ENDPOINT=http://collecteur:4318/v1/traces
```

Une trace suit un échange à travers le contrôleur, le `ChatClient`, chaque appel MCP et le modèle —
ce qu'aucune métrique agrégée ne peut reconstituer après coup. L'identifiant de trace apparaît
aussi dans chaque ligne de journal dès qu'un `Tracer` existe, échantillonné ou non : c'est ce qui
relie une ligne de log à sa trace, une fois celle-ci exportée.

Les appels vers les serveurs MCP portent le contexte de trace courant (`traceparent` W3C) : un
serveur MCP lui-même instrumenté rattache sa propre trace à celle de l'agent plutôt que d'en
ouvrir une détachée.

## Journaux

`kex.agent.log-interactions: true` journalise prompts et réponses via `SimpleLoggerAdvisor`. À
réserver au debug : le contenu des échanges y passe en clair.

Cet advisor écrit en `DEBUG`, et le niveau est posé dans `application.yml` pour que la propriété se
suffise à elle-même — sans quoi elle promettait des journaux que le niveau par défaut n'imprimait
jamais, pendant que la console avertissait d'une fuite de prompts qui n'existait pas. L'advisor
n'étant enregistré que lorsque la propriété est vraie, ce niveau ne produit rien tant qu'elle reste
fausse. `KexAgentApplicationTests` le vérifie.

`spring.ai.chat.observations.log-prompt` et `log-completion` font de même au niveau des observations,
avec le même avertissement.

## Intégrité de l'audit

Sous le profil `shared-memory`, chaque entrée d'audit porte son rang et l'empreinte (SHA-256) de la
précédente : une ligne réécrite, retirée ou intercalée en base après coup rompt la chaîne.
`GET /api/agent/supervision/audit/integrity` la relit et rend :

| Champ | Sens |
|---|---|
| `verified` | `true` si chaque maillon est intact, `false` au premier qui ne l'est pas, `null` si rien n'a été vérifié |
| `brokenAt`, `reason` | Le rang du premier maillon en défaut, et ce qui ne va pas |
| `entries`, `legacy` | Maillons vérifiés ; entrées écrites avant la chaîne (lisibles, non vérifiables) |
| `headSeq`, `headHash` | Le dernier maillon |

Une chaîne ne prouve rien d'une **troncature de sa fin** : retirer les dernières lignes laisse une
chaîne plus courte, mais intacte. Relever `headSeq` et `headHash` ailleurs (un journal externe, un
ticket, une alerte périodique) rend cette troncature visible : le rang relevé doit toujours exister,
avec la même empreinte. Sans `shared-memory`, l'audit vit en mémoire et la réponse le dit
(`durable: false`) plutôt que de le déclarer intègre.
