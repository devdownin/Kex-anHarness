# Outils proposés au serveur MCP de Kafka SQL Explorer

Ce que l'agent demande à Kafka SQL Explorer et que son catalogue ne sert pas encore. Relevé sur
`main` de l'Explorer le 4 décembre 2026 : une cinquantaine d'outils, dont `kex_consumer_lag`,
`kex_consumer_lag_trend`, `kex_topic_activity`, `kex_diagnose_consumer`, `kex_dlq_review`,
`kex_compare_process_state` et `kex_produce_message`. Aucun ne répond aux six besoins ci-dessous.

**État (4 décembre 2026)** : les six outils sont servis par l'Explorer (sa PR 751) et branchés dans
l'agent — voir [MCP.md](MCP.md#revues-opérationnelles-kafka) et
[ACTION-VERIFICATION.md](ACTION-VERIFICATION.md). Les noms de champs ci-dessous sont ceux de la
proposition ; là où l'Explorer a choisi autrement, l'agent lit les siens (`partition` requis pour une
DLQ à plusieurs partitions, `planDigest` exigé à l'appel réel, `verdict` de `kex_consumer_progress`).

Ce document était une **proposition de contrat**, pas une implémentation : l'Explorer reste maître de
ses noms et de ses champs. Il dit ce dont l'agent a besoin, pourquoi, et comment chaque réponse doit
pouvoir dire « non mesuré » sans inventer de chiffre.

| # | Outil | Besoin de l'agent | Priorité |
|---|---|---|---|
| 1 | `kex_catch_up_estimate` | Le retard sera-t-il résorbé avant l'échéance métier ? | Haute |
| 2 | `kex_pending_business_keys` | Combien d'objets métier attendent, pas combien de messages | Haute |
| 3 | `kex_consumer_progress` | L'action a-t-elle fait repartir la consommation ? | Haute |
| 4 | `kex_cluster_health` | Le cluster lui-même est-il en cause ? | Moyenne |
| 5 | `kex_recent_changes` | Qu'est-ce qui a changé avant le symptôme ? | Moyenne |
| 6 | `kex_dlq_replay` | Rejouer une DLQ sous approbation, sans outil générique d'écriture | Moyenne |

Les points 1, 2 et 3 prolongent le lot 6 « impact métier » et la
[vérification indépendante des actions](ACTION-VERIFICATION.md).

## Règles communes

Elles valent pour chaque outil proposé, et ce sont celles que l'Explorer applique déjà.

- **Enveloppe** : `{ "data", "coverage", "warnings", "truncated" }`, avec la même `coverage` que
  les autres outils — voir « Lire l'enveloppe `coverage` » dans [MCP.md](MCP.md). `stopReason`
  décide seul de la complétude ; pas de champ `complete` sur le fil.
- **Valeur mesurée** : toute grandeur qui peut manquer prend la forme
  `{ "value": …, "measured": true|false, "reason": "…" }`. Une mesure absente porte
  `measured: false` et un motif, jamais `0` : un lag à zéro affirme « rattrapé », une mesure
  absente n'affirme rien.
- **Schéma de sortie déclaré** : un `outputSchema` complet. Un schéma fermé
  (`additionalProperties: false`) doit suivre chaque champ ajouté : un champ de plus rejette toute
  la réponse chez un client strict — c'est arrivé côté agent avec `harness_overview`.
- **Annotations** : `readOnlyHint: true` pour les outils 1 à 5. L'outil 6 écrit :
  `readOnlyHint: false`, `destructiveHint: true`, `idempotentHint: true` (voir sa clé).
- **Périmètre** : chaque outil passe par la même garde de topics que les autres
  (`guard.checkTopicScope`). Un topic hors périmètre est refusé, pas lu à moitié.
- **Description** : elle dit ce que l'outil ne prouve pas, comme celles de
  `kex_consumer_lag_trend` (« A growing backlog is a symptom, not a proven cause »).

## 1. `kex_catch_up_estimate` — estimation de rattrapage

**Besoin.** Le lot 6 affiche « Échéance 10:00 : il reste 42 min ». Le superviseur veut savoir si la
consommation rattrapera avant. Aujourd'hui, l'agent n'a que le lag et une tendance entre deux
relevés : il devrait calculer lui-même un débit, ce qu'un modèle fait mal et sans preuve citable.

**Entrée.**

| Champ | Type | Requis | Rôle |
|---|---|---|---|
| `topic` | string | oui | Topic consommé |
| `groupId` | string | oui | Groupe consommateur |
| `windowMinutes` | integer | non, 15 par défaut, 1 à 120 | Fenêtre de mesure des débits |

**Sortie (`data`).**

| Champ | Type | Sens |
|---|---|---|
| `backlogRecords` | valeur mesurée (integer) | Lag courant, toutes partitions |
| `productionRate` | valeur mesurée (number, messages/s) | Offsets de fin, début et fin de fenêtre |
| `consumptionRate` | valeur mesurée (number, messages/s) | Offsets commités, début et fin de fenêtre |
| `estimatedCatchUpAt` | valeur mesurée (instant ISO-8601) | `now + backlog / (consommation − production)` |
| `verdict` | `CATCHING_UP`, `NOT_CATCHING_UP`, `CAUGHT_UP`, `NOT_ESTIMABLE` | Lecture du calcul |
| `windowStart`, `windowEnd` | instant | Fenêtre réellement mesurée |

**Règles.**

- `consumptionRate ≤ productionRate` : `verdict = NOT_CATCHING_UP`, `estimatedCatchUpAt` non
  mesuré avec le motif « la consommation ne dépasse pas la production ». Pas d'instant infini, pas
  d'instant lointain inventé.
- `backlogRecords = 0` mesuré : `CAUGHT_UP`.
- Une partition non lue ou un offset commité absent : débits et estimation non mesurés,
  `NOT_ESTIMABLE`, `stopReason` différent de `EXHAUSTED`, partitions manquantes nommées.
- Un groupe sans commit sur la fenêtre (arrêté) : `consumptionRate` mesuré à `0` — c'est une
  observation, pas une absence — et `NOT_CATCHING_UP`.
- La description précise que l'estimation suppose des débits constants : c'est une projection, pas
  une promesse.

**Usage côté agent.** À côté de l'échéance : « rattrapage estimé 09:35, avant l'échéance » ou
« ne rattrape pas au rythme actuel », l'outil cité comme preuve. Sans estimation, la console dit
« rattrapage non estimable » et pourquoi.

## 2. `kex_pending_business_keys` — clés métier en attente

**Besoin.** « 18 400 messages en attente » ne dit rien à un superviseur métier ; « 312 commandes »
oui. Le lot 6 n'affiche qu'un impact *déclaré*, faute d'outil qui *mesure* combien d'objets métier
sont touchés.

**Entrée.**

| Champ | Type | Requis | Rôle |
|---|---|---|---|
| `topic` | string | oui | Topic consommé |
| `groupId` | string | oui | Groupe consommateur ; la plage lue va de son offset commité à la fin |
| `keyField` | string | non | Chemin JSON du champ métier (`$.orderId`) ; la clé Kafka par défaut |
| `maxRecords` | integer | non, 10 000 par défaut, plafonné par l'Explorer | Budget de lecture |

**Sortie (`data`).**

| Champ | Type | Sens |
|---|---|---|
| `pendingRecords` | valeur mesurée (integer) | Taille de la plage non consommée |
| `recordsRead` | integer | Ce qui a réellement été lu |
| `distinctKeys` | valeur mesurée (integer) | Clés distinctes **dans ce qui a été lu** |
| `keysUnreadable` | integer | Messages lus dont le champ manque ou ne se décode pas |
| `oldestPendingAt` | valeur mesurée (instant) | Horodatage du plus ancien message non consommé |
| `sampleKeys` | string[], 10 au plus | Exemples, pour qu'un humain vérifie |
| `exhaustive` | boolean | `true` seulement si toute la plage a été lue |

**Règles.**

- Plage plus grande que `maxRecords` : `exhaustive = false`, `stopReason = RECORD_LIMIT`. Le
  décompte reste mesuré, mais il est un **minimum** : la description et un `warning` le disent.
  L'outil n'extrapole jamais à la plage entière.
- `keyField` absent de tous les messages lus : `distinctKeys` non mesuré, motif explicite. Jamais
  `0`.
- Les valeurs de `sampleKeys` peuvent être des données personnelles : l'Explorer applique son
  masquage habituel, et l'agent les traite comme le reste des résultats d'outils.

**Usage côté agent.** L'impact devient « au moins 312 commandes en attente, la plus ancienne depuis
08:14 », cité par outil, à côté de l'impact déclaré du lot 6. Le mot « au moins » vient de
`exhaustive = false`, pas du modèle.

## 3. `kex_consumer_progress` — progression d'un groupe

**Besoin.** Après « Relancer la consommation », la vérification
([ACTION-VERIFICATION.md](ACTION-VERIFICATION.md)) doit conclure `VERIFIED` ou
`VERIFICATION_FAILED` sur une mesure indépendante. `kex_compare_process_state` exige une référence
explicite ; la postcondition naturelle est plus simple : les offsets commités ont-ils avancé depuis
l'instant de l'action ?

**Entrée.**

| Champ | Type | Requis | Rôle |
|---|---|---|---|
| `topic` | string | oui | Topic consommé |
| `groupId` | string | oui | Groupe consommateur |
| `since` | instant ISO-8601 | oui | Instant de référence, l'exécution de l'action en général |

**Sortie (`data`).**

| Champ | Type | Sens |
|---|---|---|
| `advanced` | valeur mesurée (boolean) | Au moins une partition a commité au-delà de son offset à `since` |
| `recordsConsumedSince` | valeur mesurée (integer) | Somme des avancées d'offsets commités |
| `partitionsAdvanced`, `partitionsStalled`, `partitionsIdle` | integer | Répartition par partition ; *idle* : rien de nouveau à consommer |
| `lagNow` | valeur mesurée (integer) | Lag courant |
| `groupState` | string | `Stable`, `Empty`, `PreparingRebalance`… tel que Kafka le rend |

**Règles.**

- L'offset commité à `since` vient d'un relevé conservé par l'Explorer (le répertoire partagé de
  `kex_consumer_lag_trend` existe déjà). Sans relevé assez proche de `since`, `advanced` est non
  mesuré, motif « aucun relevé de référence » — jamais `false`.
- Une partition sans nouveau message produit depuis `since` n'est pas « bloquée » : elle va dans
  un troisième décompte, `partitionsIdle`, et ne fait pas échouer la vérification.

**Usage côté agent.** Une liaison d'action déclare `kex_consumer_progress` comme vérificateur, avec
pour postcondition `advanced.measured == true` et `advanced.value == true`. Non mesuré donne
`VERIFICATION_UNKNOWN`, conformément aux états existants.

## 4. `kex_cluster_health` — santé du cluster

**Besoin.** Plusieurs processus touchés au même cycle forment un « regroupement corrélé ». La
première cause commune à écarter est le cluster ; aucun outil ne l'expose, et un broker en
difficulté se lit aujourd'hui comme une panne de consommateur.

**Sortie (`data`).** `brokersOnline` / `brokersExpected` (le second déclaré par l'exploitant, sinon
non mesuré), `controllerId`, `underReplicatedPartitions`, `offlinePartitions`,
`partitionsBelowMinIsr` (chacun avec les topics concernés, 20 au plus), `verdict`
(`HEALTHY`, `DEGRADED`, `UNAVAILABLE`, `UNKNOWN`).

**Règles.** Une métadonnée illisible vaut `UNKNOWN`, jamais `HEALTHY`. Sans `brokersExpected`
déclaré, un broker manquant ne se voit pas : la description le dit.

## 5. `kex_recent_changes` — ce qui a changé

**Besoin.** « Qu'est-ce qui a changé juste avant ? » est la première question d'un diagnostic de
cause. Ni l'agent ni l'Explorer n'y répondent aujourd'hui.

**Entrée.** `topics` (liste), `since` (instant).

**Sortie (`data`).** Une liste d'événements datés : configuration de topic modifiée (clé, ancienne
et nouvelle valeur), nombre de partitions changé, offsets d'un groupe remis à zéro ou reculés,
membres d'un groupe apparus ou disparus, topic créé ou supprimé.

**Règles.** Kafka ne garde pas d'historique : l'Explorer ne peut rapporter que ce qu'il a observé
entre deux de ses relevés. `coverage.windowStart` dit depuis quand il observe ; avant cet instant,
« aucun changement » ne prouve rien. Une liste vide sur une fenêtre non couverte est donc
accompagnée d'un `stopReason` autre que `EXHAUSTED`.

## 6. `kex_dlq_replay` — relecture d'une DLQ encadrée

**Besoin.** La capacité `REPLAY_MESSAGES` ne peut aujourd'hui se lier qu'à `kex_produce_message`,
qui écrit n'importe quoi n'importe où. Une action approuvée en N2 doit viser un outil dont la
portée est celle de l'action, et rien de plus.

**Entrée.**

| Champ | Type | Requis | Rôle |
|---|---|---|---|
| `queueTopic` | string | oui | DLQ source |
| `targetTopic` | string | oui | Doit être la source déclarée de la DLQ (`kex_dlq_review`), sinon refus |
| `fromOffset`, `toOffset` ou `maxRecords` | integer | oui, l'un des deux | Plage bornée ; plafond imposé par l'Explorer |
| `dryRun` | boolean | non, `true` par défaut | Décrit ce qui partirait, n'écrit rien |
| `idempotencyKey` | string | oui si `dryRun = false` | Une seconde exécution avec la même clé ne republie rien |

**Sortie (`data`).** `dryRun`, `recordsSelected`, `recordsPublished` (valeur mesurée, `0` mesuré en
simulation), `skippedAlreadyReplayed`, `firstOffset`, `lastOffset`, et un `planDigest` qui résume la
plage. Une exécution réelle doit présenter le `planDigest` d'une simulation : l'Explorer refuse si
la plage a changé entre-temps.

**Règles.** `readOnlyHint: false`, `destructiveHint: true`. Côté agent, la liaison passe par la
validation humaine N2 et le niveau de risque déclaré ; l'humain approuve la simulation, ses
paramètres affichés clé → valeur, jamais un texte du modèle.

## Branchement côté agent, une fois l'outil servi

Pour chaque outil livré par l'Explorer :

1. le décrire dans `McpToolCatalog` et, s'il sert la supervision, dans le hint des processus
   concernés ([CONFIGURATION.md](CONFIGURATION.md)) ;
2. lire ses valeurs mesurées avec `MeasuredValue.from` et sa couverture avec la règle
   « `stopReason` d'abord » ;
3. outils 1 et 2 : les afficher à côté du contexte métier déclaré, en les distinguant (« mesuré »
   contre « déclaré ») ;
4. outil 3 : l'offrir comme vérificateur par défaut de `RESTART_CONSUMER` ;
5. outil 6 : lier `REPLAY_MESSAGES` à lui plutôt qu'à `kex_produce_message`, simulation d'abord ;
6. ajouter un test de contrat dans `explorer-contract` (CI), qui échoue si l'Explorer change la
   forme d'un champ que l'agent lit.
