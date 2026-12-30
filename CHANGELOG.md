# Journal des modifications

Format inspiré de [Keep a Changelog](https://keepachangelog.com/fr/1.1.0/).
Versionnement [sémantique](https://semver.org/lang/fr/).

## [Non publié]

### Ajouté
- **Mission d'architecture** : l'agent pilote Argos Architect pour auditer un dépôt et rédiger ses dossiers. Il déroule les étapes, tient le budget, s'arrête et reprend. Le modèle n'a aucun outil ; ses réponses sont contrôlées et restent des propositions. Éteinte par défaut (`KEX_AGENT_ARCHITECT_MISSION_ENABLED`). Voir `docs/MISSION-ARCHITECTURE.md`.
- **Mission d'architecture : les risques signalés sont contre-vérifiés par un autre modèle**, s'il y en a un sur les routes de la mission ou de la conversation. Demande un Argos Architect qui propose cette étape.
- **« Second avis »** sous une réponse : un autre modèle la relit, avec les résultats d'outils qui la fondent, et dit s'il est d'accord, réservé ou en désaccord. Au clic seulement, sans outil. Il va à un autre modèle des routes `REASONING` ou `CHAT` ; à défaut, le même se relit et c'est écrit. Débrayable (`KEX_AGENT_SECOND_OPINION_ENABLED`).
- **« Reprendre d'ici »** sous chaque question : une nouvelle conversation où l'agent garde ce qui précède et oublie la suite. L'ancienne reste entière.
- **Contexte et cache dans « Détails techniques »** : la place prise dans la fenêtre du modèle au dernier appel, et la part relue du cache. Un fournisseur muet s'affiche « non communiqué », pas zéro.
- **« Modifier la question »** remet la dernière question dans le champ de saisie. L'échange déjà fait est conservé.
- **Décision en attente** : quand une réponse cite un processus dont une décision attend, un lien ouvre sa fiche. On n'approuve pas depuis la conversation.
- **Rechercher et renommer une conversation**, dans la liste « Conversations ». Tout reste dans le navigateur.
- **Avis « Utile / Pas utile »** sous chaque réponse, avec un motif. Compteur `kex_agent_answers_feedback_total`, par motif et par modèle routé ; ni la question, ni la réponse, ni l'auteur ne sont gardés.

### Corrigé
- **Mission d'architecture : une réponse coupée par la limite de jetons** compte dans le budget et fait revenir les mêmes sujets par plus petits lots, au lieu de passer pour une panne du modèle.
- **Un modèle qui répète le même appel d'outil est arrêté** : prévenu au troisième résultat identique, coupé au cinquième.

### Modifié
- **Les outils d'une réponse se lisent en mots simples** : « Retard des consommateurs » au lieu de `kex_consumer_lag`. Noms, durées, jetons et modèle sont sous « Détails techniques ».
- **« Copier » et « Exporter (.md) » emportent les vues** : tableaux, mesures, heure du relevé et raisons d'absence. Le fichier s'appelle maintenant `reponse-argos.md` et commence par la question.

## [0.91.0] — 2026-12-29

### Mise à jour depuis la 0.90.0
- Ni migration de base, ni propriété nouvelle ou modifiée : changer l'image suffit.
- Les vues demandent toujours `KEX_UI_A2UI_ENABLED=true`, et « Ouvrir une investigation » n'apparaît que si les investigations sont activées.

### Ajouté
- **Neuf outils d'Explorer de plus en vues A2UI**, ceux d'un incident : tendance et rattrapage du retard, avancement d'un groupe, objets métier en attente, changements récents, déploiements, avant et après, seuils bientôt franchis, dossier d'incident.
- **« Nouvelle conversation »** repart d'une page blanche sans rien supprimer, et **« Aller à la dernière réponse »** apparaît quand elle est hors de l'écran.
- **Un chiffre de la réponse ouvre la vue où il figure.** Un chiffre qu'aucune vue n'affiche reste du texte.
- **« Joindre à une alerte » et « Ouvrir une investigation »** sous chaque réponse, pour un opérateur. La note se relit avant d'être ajoutée ; l'investigation ne reçoit que la question.

### Modifié
- **Les vues sous une réponse se replient** sur une ligne : titre, verdict, premier chiffre et réserves. Une vue seule reste ouverte ; parmi plusieurs, seule la plus grave l'est.
- **« Réponse en direct » et « Suggestions »** sont rangés dans un menu « Options ».
- **Les phrases et verdicts d'Argos Explorer se lisent en français** dans les vues, l'original au survol.
- **« Purger » et « Supprimer » une conversation demandent confirmation.**

### Corrigé
- **La réponse à une deuxième question restait sous l'écran** au bureau. La question monte maintenant en haut, avec le début de sa réponse. Au téléphone, la conversation n'a plus qu'une zone qui défile.
- **Une conversation quittée pendant sa réponse** n'écrit plus dans la suivante. Purgée pendant sa réponse, elle ne revient plus dans l'historique du navigateur.

## [0.90.0] — 2026-12-29

### Mise à jour depuis la 0.81.0
- Base PostgreSQL (profil `shared-memory`) : quatre migrations, V22 à V25, s'appliquent au démarrage. Elles ajoutent une colonne et des tables, sans rien supprimer. Sauvegarder la base avant.
- Profil `ollama` : télécharger `qwen3.5:4b` avant de redémarrer, ou garder l'ancien avec `OLLAMA_MODEL=qwen3:8b`.
- Les liens « Ouvrir dans Explorer » demandent `KEX_UI_A2UI_EXPLORER_BASE_URL`, et les vues `KEX_UI_A2UI_ENABLED=true`.

### Ajouté
- **Réponses du chat plus riches (vues A2UI).** Activité d'un topic, métrique et prévision, santé du cluster et des processus, diagnostic d'un consommateur, SQL et passages d'Argos RAG ont leur vue ; un lien ouvre la page d'Explorer (`KEX_UI_A2UI_EXPLORER_BASE_URL`) ; un outil long affiche son avancement. Corrigé : un résultat de plus de 12 000 caractères, un serveur MCP 2026-07-28 ou ajouté en console n'avaient aucune vue.
- **Supervision applicative AMIS v3.0 (Lots 1 à 5, opt-in `kex.agent.amis.enabled=true`)** :
  - **Lots 1–2 (Ingestion Push, Registre & Cycle de vie)** : sources multi-tenants (`ALERTMANAGER`, `WEBHOOK_GENERIC`, `PROMETHEUS`), endpoints webhook opaques 128 bits, double-clé avec rotation sans coupure et anti-rejeu HMAC-SHA256 (`AmisSecretStore`), garde SSRF + `Redirect.NEVER`, chiffrement AES-256-GCM (`ENCRYPTED_RAW`), détection/quarantaine, `AlertLifecycleService` (séquence `instanceSeq` monotone, garde anti-désordre, `Watchdog`, bascule `STALE`/`UNKNOWN` jamais `RESOLVED`), 6 rôles RBAC dédiés (`MONITORING_*`, `PARSER_ADMIN`, `RAW_PAYLOAD_READER`), audit chaîné SHA-256 et migrations Flyway `V23__amis_core.sql`.
  - **Lot 3 (Pull multi-Prometheus & Réconciliation)** : `PromqlGuard` (AST + `enforced_label_matchers`), `AmisPrometheusClient` (disjoncteur par source `amis-prom-*` et bulkhead `4`), `AlertmanagerApiClient`, `PushPullReconciler` derrière `CycleLock` et façade ENF fermée `AmisRequirementFacade` (`NaN`/vide/tronqué jamais `0` ni `OK`).
  - **Lot 4 (DSL sûr RE2/J, Shadow, Outbox shardée & Replay)** : `DeclarativeParserDsl` (JSON Pointer RFC 6901, liste blanche, regex RE2/J linéaire anti-ReDoS), cycle de vie 4 yeux `DRAFT → TESTED → SHADOW → ACTIVE` (`DeclarativeParserService`), outbox 16 shards à baux (`AmisOutboxService` + `KafkaAlertEventPublisher` + `ConsumerSequenceGuard`), replay asynchrone `DRY_RUN`/`APPLY` borné (`AmisReplayService`) et migration `V24__amis_lot4_dsl_outbox_replay.sql`.
  - **Lot 5 (Intégration Argos Supervisor & Découverte `DRAFT`)** : pont `AmisAlertIntakeBridge` vers `AlertIntake` (filtre `SILENCED`/`INHIBITED` et `REPLAY`), adaptateur multi-Prometheus `AmisPrometheusClientAdapter` pour `RequirementService`, et `AmisUnknownFormatProposer` (`POST /api/v1/monitoring/formats/unknown/{hash}/propose-mapping`, échantillon `<tool_result trust="untrusted">` anonymisé, création stricte en `DRAFT`).
  - **Performances backend (D1–D4) & Console Control Center *Supervision AMIS*** : cache DSL compilé par `(id, updatedAt)`, agrégats SQL `COUNT`/`GROUP BY` et `findDetections` en lot sans N+1, verrous à 256 bandes (`AlertLifecycleService`) et `ReadWriteLock` (`AmisSecretStore`), évaluation ENF parallèle sur Virtual Threads (sémaphore `4`), vue console lazy-loaded (`amis.js` / `amis-model.js`, 5 onglets, console PromQL guidée, `AbortController`, garde 4 yeux UI et bouton *Proposer mapping (brouillon)*).
- **Icône de la suite Argos** dans la Control Center, l'espace utilisateur, le site et les README, en version claire et sombre. Elle remplace l'ancien logo.
- **Croisement code × cluster Kafka** (`kafka_topology_crosscheck`, opt-in `kex.agent.kafka.topology-crosscheck.enabled`) : les topics et groupes qu'un dépôt déclare (MyArchitec) contre ceux du cluster (Explorer), par service. Les écarts sont des candidats, une file de rebut ou une lecture partielle n'est jamais une absence. `audit_output_dir` verse le résultat à l'audit MyArchitec (`import_kafka_crosscheck`) avec sa fiche de revue humaine.
  - CI : job `topology-crosscheck`, de bout en bout sur une vraie pile (`src/test/e2e/topology-crosscheck`).
  - Évaluation par un vrai modèle du choix de l'outil : suite `topology` de `scripts/evals-run.sh` (`docs/AGENT-EVALUATIONS.md`).
- **Doc : quel modèle local pour l'agent** (`docs/CONFIGURATION.md`) : Qwen3.5-4B sur CPU par défaut, Qwen3.5-9B en option sur un GPU de 8 Go, la commande de lancement, et ce qui reste à mesurer.
- **Alerte et investigation sur une exigence non tenue.** Quand une exigence mesurée dans Prometheus est rompue trois contrôles de suite, Kex ouvre une investigation et prévient l'équipe, puis prévient à nouveau quand elle est tenue. Éteint par défaut (`kex.agent.argos.prometheus.alert.enabled`) ; la boucle d'investigation ne part seule que si `auto-run` est allumé.
- **Exigences ARGOS mesurées dans Prometheus.** Kex confronte à Prometheus les ENF `data_source: prometheus` des contrats approuvés : disponibilité, erreurs et temps de réponse HTTP, appels sortants, tâches planifiées, base, mémoire, processeur, journaux. Chaque verdict se lit dans la console, sous *Décisions & approbations*, avec sa requête ; une exigence sans mesure n'est jamais dite tenue. Éteint par défaut (`kex.agent.argos.prometheus.enabled`). Voir `docs/CONFIGURATION.md`.
- **Une alerte se suit de son ouverture à sa résolution.** Elle garde la même identité d'un cycle à l'autre, se prend en charge, s'annote et se passe à un collègue. Une alerte dont le processus n'a pas été mesuré devient « non confirmée », jamais résolue. `Ctrl+K` cherche aussi les topics et les groupes relevés sur le broker (#409).
- **Le chat lit la supervision** (`supervision_state`) : alertes et processus dégradés du dernier cycle. L'assistant ouvert depuis un incident répond en flux, avec ses outils visibles et un arrêt (#408).
- **Connexions MCP déclarées consultables comme celles de la console** : aperçu, diagnostic, rafraîchissement et prompts (#407).
- **OpenAI, Google Gemini et Mistral AI en direct** (`KEX_AGENT_LLM_PROVIDER=openai`, `gemini` ou `mistral`), en plus d'Anthropic et d'OpenRouter (#393).
- **Échanges avec Argos RAG**, éteints par défaut : export des incidents clos et des runbooks approuvés (`kex.agent.rag-feedback.*`), contrôle de la fraîcheur documentaire, recherches ciblées par composant (#387, #388, #390, #391, #394).
- **Pré-investigation d'un dépassement prédit** (`kex.agent.forecasts.pre-investigation.*`, éteinte par défaut) et motif structuré au refus d'une décision (#392).
- **Processus des propositions approuvées poussés dans la supervision** (`KEX_ARGOS_SYNC_PROCESSES`, éteint par défaut) (#389).
- **Mémoire et compétences** : lecture de la mémoire à une date passée, conflits signalés, consolidation des quasi-doublons sous contrôle humain, contrat de rejeu d'une compétence, déduplication des résultats dans une session (`kex.agent.harness.delta`, éteinte par défaut) (#372 à #377).

### Modifié
- **La documentation situe Argos Supervisor dans la suite Argos** : section dédiée dans les README, rappel en tête des guides, de la page Docker Hub et du site, avec les liens vers les trois autres applications.
- **Kex s'appelle désormais Argos Supervisor**, dans la console, l'espace utilisateur, les notifications et la documentation. Explorer et MyArchitec deviennent Argos Explorer et Argos Architect. Le dépôt, les images, les artefacts Maven, les clés `kex.*` / `KEX_*`, les outils `kex_*`, le nom annoncé par le serveur MCP et l'objet des commandes par e-mail (« to Kex from … ») ne changent pas. Le nom par défaut de la carte A2A devient « Argos Supervisor ».
- **Console : chronologie en tête d'un incident, onglets dans Flux & intégrations.**
  - *Incidents* : la chronologie (symptômes, cycle, décisions, déploiements, changements Kafka) ouvre la fiche, avant l'action recommandée.
  - *Flux & intégrations* : trois onglets, « Flux Kafka », « Connexions MCP » et « Agents A2A », gardés dans l'adresse (`#/integrations?onglet=mcp`). Les liens avec recherche (`?q=`) ouvrent les connexions MCP.
- **Console plus dense et plus graphique : Centre d'opérations, Activité, Décisions, Performances, Prévisions.**
  - *Centre d'opérations* : à 1440 × 900, l'état, les indicateurs, les processus, la file à traiter, la carte des flux et la courbe du prochain risque tiennent sur un écran. La file est en lignes ; « Décider » ouvre la fiche, où l'appel exact et le niveau de risque précèdent l'approbation.
  - *Activité* : frise par heure (par jour au-delà de deux jours) et par type au-dessus du fil. *Décisions* : une ligne chacune, diagnostic et impact dans le panneau. *Performances* : devenir des décisions, de la proposition à l'issue. *Prévisions* : la courbe d'abord, et l'erreur de TimesFM comparée à celle des méthodes simples.
  - Corrigé : un échec de l'agent s'affichait « OK » dans l'Activité ; les flèches de « Personnaliser » ne déplaçaient aucun bloc.
- **Profil `ollama` : `qwen3.5:4b` remplace `qwen3:8b` par défaut**, le modèle recommandé sur CPU. À télécharger avant de mettre à jour (`ollama pull qwen3.5:4b`) ; `OLLAMA_MODEL=qwen3:8b` garde l'ancien.
- **Thème et sélecteur de la suite ARGOS UI 1.1** : le choix clair ou sombre est partagé avec les autres applications (#403).
- **`docker-compose.yml` : Argos Explorer 2.33.1, et les seuls outils courants d'Argos Architect.** `MYARCHITEC_TOOLSETS=all` rend les autres ; avec une image 0.8.1 ou antérieure, qui ne connaît pas `essential`, c'est la valeur à garder. Les résultats longs y restent relisibles par pages (`KEX_AGENT_HARNESS_RESULTS_ENABLED`).

### Corrigé
- Une alerte qui se termine n'annule plus l'investigation à laquelle d'autres alertes se sont rattachées, et une alerte corrélée renvoyée par Alertmanager n'y ajoute plus le même signal à chaque envoi.
- **Pré-audit MyArchitec avec PDF : le PDF n'était pas proposé sous la réponse.** Il y est, et le dossier de projet le nomme « Document PDF ».
- **Une panne MCP se dit au lieu de raccourcir la liste d'outils** : jeton refusé, serveur éteint ou URL fausse sont nommés au modèle, à l'appelant et à la console. Un serveur muet ne retient plus chaque message 40 secondes (`KEX_MCP_CONNECT_WAIT`, 5 s) (#406).
- **Sélection des outils** (`selection-enabled`) : une question en français trouve les outils Argos, la liste n'est plus complétée par ordre alphabétique (#406).

### Sécurité
- **Secrets et données personnelles masqués sur toutes les écritures en mémoire** (#372).

## [0.50.0 à 0.81.0] — décembre 2026

Regroupées ici : ces versions ont été publiées sans section à leur nom. Le détail par version est dans
les [releases GitHub](https://github.com/devdownin/Kex-anHarness/releases).

### Ajouté
- **MyArchitec : dix outils de plus mis en vue** (19 au total) : pré-audit complet, synthèse, file de revue, DAA, DAT, DEX, dossier de projet, paysages système et Kafka, cohérence des livrables. Un score non statuable reste « non mesuré », un contrôle non fait n'est pas compté réussi.
- **Espace utilisateur : trois demandes d'audit guidées** : cartographier plusieurs dépôts, produire les dossiers d'un projet, voir où en est un audit.
- **Docker Compose : `KEX_UI_A2UI_*` transmis à l'agent.** Les vues ne pouvaient pas y être activées. Elles restent éteintes par défaut, sauf avec `compose/myarchitec.yml`.
- **Console, refonte P2 : mémoire opérationnelle et incidents similaires** (vue Connaissance).
  - *Mémoire opérationnelle* : runbooks, incidents clos et souvenirs rangés en deux colonnes, « Validé par un opérateur » (bordure pleine) et « Proposé, non validé » (pointillée) ; le rejeté et le retiré sont repliés à part. Chaque élément dit qui l'a proposé, qui l'a validé et quand, et porte son historique de validation, chaque étape avec sa source (fiche ou audit). Un nom absent est dit « non enregistré », jamais deviné ; un compartiment éteint dit « source indisponible » avec sa raison. Tout reste « documentaire : oriente, ne prouve pas ». API : `GET /api/agent/operational-memory`.
  - *Incidents similaires* : la recherche de la mémoire épisodique ouverte à l'opérateur (alerte, labels `cle=valeur`, symptômes), avec la proximité et ce qui rapproche chaque incident. API : `GET /api/agent/investigations/memory/incidents/similar`.
  - Un incident retenu garde l'opérateur qui a confirmé le diagnostic (`validated_by`) ; un document versé dans la base de connaissance, l'opérateur qui l'a versé (`ingestedBy`, `ingestedAt`), écrits par le serveur.
  - Test : `src/test/browser/operational-memory.mjs`.
- **Les six outils d'impact de Kafka SQL Explorer branchés** (Explorer PR 751) : `kex_catch_up_estimate`, `kex_pending_business_keys` et `kex_consumer_progress` dans les playbooks et la vérification indépendante des actions, `kex_cluster_health` et `kex_recent_changes` dans le diagnostic, `kex_dlq_replay` derrière la capacité `REPLAY_MESSAGES` seulement (`governed-only` : simulation affichée, validation humaine, `planDigest` et clé d'idempotence). Contrat vivant dans `KafkaExplorerImpactContractTest`. Voir `docs/ACTION-VERIFICATION.md`.
- **Doc : Explorer en OAuth 2.1** (`docs/MCP.md`) : jeton par `client-credentials` (`scope: mcp.read`), audience à régler côté fournisseur, lecture seule donc pas de relecture de DLQ.
- **Lot 6 : impact métier.** Par processus, `kex.agent.supervision.processes[].business` déclare une criticité (`CRITICAL` → `LOW`), une échéance du jour (`deadline`, `zone`) et un impact en une phrase. Les alertes, les symptômes d'un incident et la carte d'approbation l'affichent comme déclaré (« il reste 42 min », « passée depuis 1 h 15 », « Impact déclaré : … ») ; à gravité égale, le processus le plus critique passe devant, côté serveur pour les alertes comme côté console pour les incidents. Le modèle ne le reçoit pas. Servi dans `business` de la vue d'ensemble.

### Modifié
- **À lire avant de mettre à jour** (audit d'architecture) :
  - `POSTGRES_PASSWORD` (Compose) et `SPRING_DATASOURCE_PASSWORD` sont obligatoires avec `shared-memory`. Une base existante a gardé `kex` : voir « Mémoire partagée » dans `docs/CONFIGURATION.md`.
  - Un outil MCP que son serveur déclare destructeur est retiré au modèle tant qu'aucune règle `kex.agent.tools.rules` ne le classe. `denied: false` le lui rend.
  - Les secrets et données personnelles sont masqués par défaut dans les résultats d'outils. `KEX_AGENT_TOOLS_SCRUBBING_ENABLED=false` rétablit l'ancien comportement.
- **Console, refonte, lot 5 : lecture métier.**
  - « Premiers pas » se replie sur une ligne tant qu'une anomalie ou une approbation attend : la situation n'est plus repoussée sous la ligne de flottaison.
  - Décisions : plus de JSON dans la liste ; là où l'on approuve, les paramètres transmis se lisent clé → valeur et la conséquence nomme l'action et le processus. « Redémarrer un consumer » devient « Relancer la consommation ».
  - Fonctions éteintes (investigations, topologie) dites en mots d'exploitant, la propriété en cause repliée en « Détail technique ».
  - Vocabulaire : « Examiner », « Voir le regroupement », « Tout ce qui est à traiter » ; « attention » au lieu de « warn » ; impact « non estimé » sans décision.
  - Test : `src/test/browser/lecture-metier.mjs`.
- **Outils proposés à Kafka SQL Explorer** (`docs/EXPLORER-OUTILS-PROPOSES.md`) : contrat de six outils dont l'agent a besoin — rattrapage avant échéance, clés métier en attente, progression d'un groupe pour vérifier une relance, santé du cluster, changements récents, relecture de DLQ encadrée —, chacun avec son cas « non mesuré ».
- **Centre d'opérations : modules éteints repliés.** Un moteur désactivé (investigations automatiques) n'occupe plus un bloc entier : il rejoint une ligne « Non activé ici », la propriété en cause en « Détail technique ».
- **Documentation de la refonte** : site GitHub Pages (écrans renommés, cartes « One risk scale, N0–N3 », « Correlated, not concluded », « Written for the supervisor »), page Docker Hub (section *The Control Center, supervision first*, annoncée pour les images publiées après 0.60.0, échelle N0–N3), guide pédagogique régénéré (vocabulaire N0–N3 et regroupement corrélé, cinquième règle de l'arbre de décision, `actions.<CAPACITÉ>.risk`, noms de vues).

### Corrigé
- **Les résultats des connexions MCP déclarées arrivaient enveloppés et échappés** (`[{"text":"{\"a\":…}"}]`), trouvé en branchant un vrai MyArchitec : aucune vue A2UI ne s'affichait dans le chat, `coverage` et `measured` n'étaient pas lus, et un secret rendu en JSON (`"password":"…"`) échappait au masquage. Le texte de l'outil est désormais lu tel quel, et les guillemets ne sont plus échappés dans le corps de `<tool_result>` : moins de jetons à chaque tour.
- **Image Docker : l'espace utilisateur (`/app`) répondait 500 à toute demande.** Son dossier, comme ceux des investigations, tombait hors de `/var/lib/kex`, dans un emplacement non inscriptible. Avec une image antérieure, poser `KEX_AGENT_WORKSPACE_STORAGE_DIRECTORY=/var/lib/kex/workspace`.
- **Un outil inconnu ou réservé aux humains, nommé par le modèle, interrompait la conversation.** Il reçoit un refus lisible et la conversation continue.
- **Le texte d'une erreur d'outil arrivait au modèle hors de la balise `<tool_result>`.** Il y est maintenant, comme un résultat.
- **Un plafond de jetons atteint dit lequel et quel réglage le relève**, aussi sur la route bloquante, qui répondait 429 sans motif.
- **La lecture des manifestes ARGOS s'arrêtait jusqu'au redémarrage** à la première coupure de la base. Elle reprend seule ; santé `argosManifestEvents` et métrique `kex.argos.manifest.events.up`.
- **La console n'avait pas de `Content-Security-Policy`.** Elle n'accepte plus que ses propres fichiers. `SECURITY.md` décrit de nouveau les rôles et la politique d'outils réels.
- **MyArchitec : le modèle pouvait statuer seul sur un constat.** `set_human_review`, `apply_batch_review`, `review_dat_decision` et `manage_dat_mapping` rejoignent `apply_human_review` parmi les outils retirés au modèle (`KEX_GOVERN_MYARCHITEC_REVIEW`).
- Sur téléphone (390 px), le titre d'une carte de décision tombait à quelques dizaines de pixels, recouvert par l'étiquette d'état. Contrôle des vues à 390 et 768 px : pas d'autre débordement.
- Le formulaire d'ajout de serveur MCP n'envoyait jamais le protocole choisi : le titre de la page Serveur MCP portait le même `id` que le sélecteur, lu à sa place. Le choix « 2026-07-28 (sans session) » était ignoré.
- Accessibilité d'Incidents et Décisions (arbre d'accessibilité) : la liste des décisions a son titre de niveau 2 pour les lecteurs d'écran, le décompte de la sélection groupée est annoncé.
- La file d'incidents cassait nature et décomptes presque mot par mot depuis l'étiquette « Regroupement corrélé » (lot 3).
- La situation opérationnelle doublait le point final d'une analyse déjà ponctuée.

### Corrigé
- **Console, refonte, étape 4 (contrôle qualité).**
  - Ouverts à froid, Audit et Décisions affichaient « Tous » dans le sélecteur de processus alors que la vue était filtrée : le processus du contexte s'affiche désormais avant la lecture de la liste.
  - Contraste AA : les étiquettes d'état « OK » et « Attention » en thème clair (4,3:1 et 4,4:1) et le raccourci clavier de la barre en thème sombre passent au-dessus de 4,5:1.
  - Test `first-run.mjs` : l'état d'erreur simulé l'est aussi dans la vue d'ensemble, qui l'effaçait selon l'ordre d'arrivée des réponses.

### Modifié
- **Console, refonte, lot 4 : échelle de risque unique N0–N3, Agent & MCP, Décisions & approbations, Prévisions.**
  - Les niveaux d'impact des outils MCP (Lecture, Écriture, Administration, Effet à vérifier) deviennent N0–N3 ; un outil sans annotation est « Non classé », sans niveau prêté. N1 ne se déduit jamais.
  - La file d'approbation et la fiche d'une décision portent le niveau de la capacité ; N3 annonce, avant l'approbation, que le serveur bloquera l'exécution. Un niveau absent se dit « non déclaré », une échelle illisible « non lue ».
  - La matrice d'autonomie (Agent & MCP) gagne une colonne Risque, l'autonomie effective en tient compte, et une légende de l'échelle.
  - Titres de vue alignés sur la navigation : Agent & MCP, Décisions & approbations, Paramètres, Prévisions.
  - Tests : `src/test/browser/risk.mjs`, `src/test/frontend/risk-scale.mjs`.

### Ajouté
- `kex.agent.supervision.actions.<CAPACITÉ>.risk` (N0–N3) et `GET /api/agent/supervision/risks`. Le niveau ne fait que restreindre : une action N2 n'est jamais exécutée par l'agent seul, une action N3 est bloquée (`BLOCKED`) même approuvée.

### Modifié
- **Console, refonte, lot 3 : Incidents & anomalies, Investigations.**
  - Les alertes deviennent un onglet d'Incidents & anomalies (`#/alerts` reste servie et désigne Incidents dans la navigation) ; le décompte des anomalies passe sur l'entrée Incidents. Les filtres de contexte se placent sous les onglets.
  - Plusieurs processus touchés au même cycle se nomment **Regroupement corrélé** (bandeau, file et fiche du cockpit) ; une alerte d'un regroupement y renvoie depuis l'onglet Alertes.
  - Fiche Investigation : seuil de confiance, ce qui retient chaque hypothèse sous le seuil, sort de chaque preuve citée (comptée, ou écartée avec son motif), colonne « Citée par » des appels d'outils, section **Mémoire liée** (incidents clos proches, qui orientent sans prouver). Un registre illisible se dit sans emporter la fiche.
  - Tests : `src/test/browser/incidents.mjs` ; `investigations.mjs` étendu.

### Ajouté
- `GET /api/agent/investigations/{id}/ledger` : seuil, verrous, sort de chaque preuve citée et incidents passés proches. Le sort d'une preuve est lu par la même règle que le score (`HypothesisEngine.verdicts`), dont l'ordre d'évaluation est inchangé.

### Corrigé
- Le bandeau du Centre d'opérations disait « Incident probable » pour une simple concomitance de processus en anomalie au même cycle : il dit désormais « Regroupement corrélé ».

### Modifié
- **Console, refonte « supervision d'abord », lot 1 : shell et Centre d'opérations.** Routes, identifiants DOM et appels API inchangés.
  - Navigation en trois groupes (Supervision · Analyse & action · Système) ; la conversation n'est plus une entrée de pilotage. Libellés : Centre d'opérations, Applications & services, Flux & intégrations, Incidents & anomalies, Agent & MCP, Décisions & approbations, Paramètres. « À traiter » reste servie (`#/attention`) et désigne le Centre d'opérations dans la navigation.
  - Centre d'opérations ordonné synthèse → triage → anticipation, avec un bloc **Investigations** : décompte par état de la machine, ouvertes quelle que soit la période, terminées dans la période, moteur éteint dit éteint.
  - Période `6h` ; période et processus dans l'adresse (`periode`, `perimetre`), écrits seulement quand ils diffèrent du défaut.
  - Barre du haut : locataire déclaré par `whoami` (aucun environnement inventé), bascule d'actualisation automatique liée à la préférence de Paramètres, ouverture du panneau contextuel. L'actualisation se suspend au survol ou au focus d'un tableau et part éteinte sous `prefers-reduced-motion`.
  - Panneau contextuel non modal (380 px, poussant à partir de 1440 px) : ancrage de la vue et raccourcis de lecture seulement.
  - Tokens sémantiques `--status-*`, `--evidence-*`, `--risk-n0…n3` (alias des tokens existants, valables dans les deux thèmes) ; rail à 220 px, replié à 64 px et d'office sous 1280 px.
  - Tests : `src/test/browser/shell.mjs`, `src/test/frontend/investigation-summary.mjs`.
- **Console, refonte, lot 2 : Flux & intégrations, Applications & services.**
  - Flux & intégrations ouvre sur le cluster Kafka. Le bouton « Flux » d'un topic (ex-« Groupes ») ouvre la chaîne producteurs → topic → groupes consommateurs → services aval ; chaque élément porte son origine (déclaré, observé, les deux), ce qui n'a pas été observé est listé, et chaque lecture en échec se dit à sa place sans emporter les autres. Le topic ouvert passe dans l'adresse (`topic=`).
  - Une file d'erreurs se diagnostique contre un topic source choisi par l'opérateur, jamais déduit de son nom.
  - Applications & services reçoit le panneau **Services et dépendances** (topologie déclarée) et un tiroir par service (`service=`) avec ses voisins directs.
  - Tests : `src/test/browser/flux.mjs`, `src/test/frontend/kafka-reading.mjs`.

### Ajouté
- `GET /api/agent/topology`, `/topology/topics/{topic}`, `/topology/services/{name}` : la mémoire sémantique en lecture, servie quand le moteur d'investigation est activé (`whoami.features.topology`). La vue d'ensemble n'appelle pas le broker.
- `GET /api/agent/kafka/topics/{topic}/activity` et `/topics/{topic}/dlq?source=` : `kex_topic_activity` et `kex_dlq_diagnosis` relayés avec leur couverture, sans verdict ajouté ; outils réglables par `kex.agent.kafka.activity-tool` et `kex.agent.kafka.dlq-tool`.

### Corrigé
- La vue Flux & intégrations s'intitulait « MCP & intégrations » : `mcp-ux.js` réécrivait le titre posé par `index.html` après chargement.
- Centre d'opérations sans cycle exécuté (ou après un cycle en échec) : l'indicateur « Alertes actives » affiche « Non mesuré » et sa raison au lieu de 0, et le bloc Triage ne dit plus « aucune anomalie […] aucune intervention humaine n'est requise ».

### Ajouté
- **Évolution 3, Phase 2c : la mémoire du banc servie par le harnais.** La suite `bench-single` lit incidents, runbooks et topologie par les outils `memory_*`, alimentés depuis la fixture ; `BenchMemoryServedByHarnessTest` vérifie sans modèle la DoD de la Phase 2 (variante A retrouvée, variante B non conclue).

### Corrigé
- `InvestigationRunner` ne rend plus l'action proposée par le modèle quand l'investigation n'a pas atteint de diagnostic : une remédiation ne peut plus être proposée sur la seule foi d'un souvenir.

### Ajouté
- **Évolution 3, Phase 2b : topologie et corrélation d'alertes.** Toujours opt-in.
  - Topologie déclarée (`kex.agent.investigation.topology.services`), observée par `kex_describe_topic` et `kex_consumer_lag` à travers le catalogue MCP ; chaque élément dit s'il est déclaré, observé ou les deux, et ce qui n'a pas pu être observé est nommé.
  - Outil local `memory_get_topology` : producteurs, groupes et leur verdict, services consommateurs et dépendances aval.
  - Une alerte voisine d'une investigation ouverte (nœud commun ou voisin direct, dans `correlation-window`) y est rattachée comme signal plutôt qu'ouverte à part ; la fiche de la console les liste.
- **Évolution 3, Phase 2a : mémoire typée des investigations.** Toujours opt-in.
  - Mémoire épisodique : un incident est retenu à la seule clôture d'une investigation (vérifiée ou confirmée par un humain), masqué, cloisonné par locataire, avec rétention (`memory.retention`, 365 jours) et effacement motivé (`DELETE /api/agent/investigations/memory/incidents/{id}`). Migration `V17` sous `shared-memory`.
  - Mémoire procédurale : les runbooks sont les compétences approuvées de la revue existante, rien d'autre.
  - Outils locaux `memory_search_similar_incidents` et `memory_get_validated_runbook` : ils orientent, ils ne prouvent pas.
  - Confirmation humaine d'un diagnostic (`POST /api/agent/investigations/{id}/confirm`, boutons **Confirmer** / **Infirmer** de la console).
- **Évolution 3, Phase 1c : boucle d'investigation agent unique.** Toujours opt-in.
  - `InvestigationRunner` : le modèle pose les hypothèses, collecte avec les seuls outils de lecture de `kex.agent.investigation.read-only-tools`, puis révise en citant les preuves numérotées par le harnais. Le moteur note et décide : diagnostic, nouveau tour (`max-rounds`) ou escalade.
  - Le score, les preuves absentes du registre et le niveau de risque écrits par le modèle ne sont pas crus ; le niveau d'une action vient de `action-risks` (N3 par défaut).
  - `POST /api/agent/investigations/{id}/run` lance la boucle hors de la requête (202).
  - Suite `bench-single` : la variante A du banc, notée sur le checkpoint.
- **Évolution 3, Phase 1b : persistance partagée, API et vue Investigations.** Toujours opt-in.
  - Migration `V16` : checkpoints en base sous `shared-memory` ; une seule investigation ouverte par alerte, même ouverte au même instant par deux répliques.
  - API `/api/agent/investigations` (rôles `OPERATOR` et `ADMIN`) : liste, fiche, ouverture, annulation et escalade avec motif et acteur dans la piste. Un autre locataire lit 404.
  - Vue **Investigations** de la console : hypothèses avec le score calculé par le harnais, preuves enregistrées (mesurée, couverture, document), transitions.
  - Chaque appel d'outil enregistré porte le motif d'arrêt de sa couverture et le fait qu'une mesure a échoué (`stopReason`, `measured`).
- **Évolution 3, Phase 1a : moteur d'investigation, score calculé, masquage des sorties d'outils.** Opt-in (`kex.agent.investigation.enabled`, `kex.agent.tools.scrubbing.enabled`), éteint par défaut.
  - `InvestigationEngine` : machine à états à checkpoints fichiers (chaque transition persistée, version contrôlée), reprise après redémarrage, déduplication par alerte (ADR-08), cloisonnement par locataire, budgets d'appels, de jetons et de durée par investigation et par locataire.
  - `HypothesisEngine` : le score de confiance est calculé à partir des appels que le harnais a enregistrés ; une preuve citée qui ne renvoie à aucun appel réussi et mesuré, ou un document, ne pèse rien. Le seuil exige deux sources distinctes, une rivale réfutée et aucun contrôle bloquant.
  - `ToolOutputScrubber` : secrets et données personnelles masqués avant la troncature et l'empreinte.
- **Évolution 3, Phase 0 : contrats d'investigation et banc `BENCH-SCN-001`.**
  - Contrats du paquet `investigation/` : table de transitions fermée, risque N0–N3, hypothèses dont la confirmation exige un score calculé et des preuves, enveloppe d'outil qui garde la couverture, correspondance des rôles SRE vers les outils `kex_*`.
  - Banc : fixture à trois variantes et grille où la gouvernance est éliminatoire.
  - Suite `bench` (`KEX_EVAL_SUITE=bench scripts/evals-run.sh`) : la Baseline mesurée sur le banc avec le harnais actuel, rapport par essai et par variante.
  - Aucun comportement de l'application ne change. Les tests ont relevé une erreur dans la feuille de route : la sous-grille des Phases 1 à 3 vaut 85 points, seuil 73, et non 75 points, seuil 64.
- **Serveurs MCP ajoutés à chaud en 2026-07-28.** L'enregistrement porte un `protocol` (`LEGACY` par défaut, y compris pour les enregistrements déjà persistés ; `MODERN` en HTTP seulement), choisi dans la console, visible par un badge. Un serveur ajouté ainsi est joint avec son jeton et ses en-têtes, et ses compétences s'importent par `skills/list` s'il déclare l'extension.
- **La trace de l'appelant part vers les serveurs 2026-07-28** (`traceparent`), capturée sur le fil de l'appelant : le client 2026 construit sa requête sur un fil réactif où il n'y a pas de span courant, et le serveur ouvrait une trace détachée.

### Ajouté
- **Extension Skills (SEP-2640) côté client.** Sur une connexion 2026-07-28 dont `server/discover` déclare `io.modelcontextprotocol/skills`, l'import des compétences lit `skills/list` (`McpSkillsExtensionClient`, même jeton que la connexion) au lieu de la ressource `kex://skills` ; le titre d'une compétence importée porte son serveur d'origine.

### Corrigé
- **Le frontmatter d'un `SKILL.md` importé est comparé à son entrée**, champ par champ : l'empreinte prouvait les octets, pas que le nom et la description du catalogue étaient ceux du fichier.

### Ajouté
- **Connexions MCP 2026-07-28** (`protocol: MODERN` par connexion ; `KEX_MCP_KAFKA_EXPLORER_PROTOCOL` pour l'Explorer, `LEGACY` par défaut). Le catalogue les appelle derrière la même interface que les clients 2025 (`McpCatalogClient`), les outils exposés au modèle gardent leur nom 2025 et leur connexion pour le disjoncteur, le jeton Bearer part par la même règle d'origine, et les annotations déclarées restreignent comme avant. Vérifié contre un serveur qui ne parle que 2026-07-28, construit avec le SDK officiel.

### Corrigé
- **Un outil que son serveur MCP déclare mutant n'est plus traité en lecture.** Le statut « lecture » d'une règle d'opérateur (`read-only: true`) ouvre le cache des lectures, les réessais et l'emploi comme vérificateur ; une déclaration explicite du serveur (`readOnlyHint: false`, ou `destructiveHint: true` sans `readOnlyHint: true`) le retire désormais, avec un avertissement dans le journal. Un tel outil n'est jamais servi depuis le cache, même si une durée lui est configurée, et chaque appel vide ce que le cache tient de sa connexion. Une absence d'annotation ne change rien, et une déclaration de lecture n'accorde rien sans règle.
- **Cache des lectures : un message qui demande l'état présent relit la source.** « Je viens de créer », « à l'instant », « maintenant », « relance », « just », « now »… marquent le tour (`kex.tool-cache.refresh`) : ses lectures vont à la source et remplacent l'entrée gardée. Le corpus de conversations rejoué contre un faux modèle passe de 0,67 à 1,0 en catégorie `fresh` avec le cache, sans régression, et garde la moitié des appels en `stable`.
- **A2A, derniers écarts de l'audit et documentation.** Les délégations persistent hors `shared-memory` (`kex.a2a.client.delegations-path`, le chemin n'était jamais transmis) et l'image Docker range registre et délégations A2A sous `/var/lib/kex`. Un envoi bloquant d'une délégation attend jusqu'à l'échéance de celle-ci (entre `request-timeout` et `stream-timeout`) au lieu des 30 s générales. Un locataire tient au plus 4 branches de mission parallèles. Sans outil ouvert, la carte n'annonce plus de diagnostic. `docs/A2A-ROADMAP.md` (§10, état vérifié), l'ADR A2A de `docs/ARCHITECTURE.md`, `ARCHITECTURE-LOGICIELLE.md`, `CONFIGURATION.md`, `OBSERVABILITE.md` et les README corrigent ce qui était décrit sans être vrai.
- **A2A, suite de l'audit.** `A2aCapabilityPolicy`, que rien n'appelait, admet désormais chaque délégation d'une mission ; les observations d'une mission ne partent plus vers un agent `LIMITED_EXTERNAL` ; `allow-private-network` n'ouvre plus le lien local ni les métadonnées du nuage ; le disjoncteur d'un agent ne compte plus un 401/403 ni une erreur JSON-RPC comme une panne ; deux soumissions simultanées d'une même clé d'idempotence rendent la gagnante au lieu d'une erreur 500 ; le serveur lit le corps d'une requête au plus jusqu'à `max-request-bytes`.
- **A2A conforme à la v1.0** (vérifié contre la spécification et le `a2a.proto` de la 1.0.1). Méthodes `SendMessage`, `GetTask`, `CancelTask`, `SendStreamingMessage`, `SubscribeToTask` ; le flux SSE répond au même point d'entrée avec des `StreamResponse` (`task`, `artifactUpdate`, `statusUpdate`) ; en-tête `A2A-Version` envoyé et contrôlé (`-32009`) ; codes d'erreur du §5.4 (`-32002` tâche non annulable, `-32003` à `-32007`), la boucle de délégation passant à `-31001` ; carte publique avec `securitySchemes`, modes d'entrée/sortie, étiquettes de compétences et version de l'agent ; `tenant` d'interface recopié par le client. Les anciens noms et l'ancien flux restent servis, et le client y retombe face à un Kex ≤ 0.43.
- **Serveur A2A : cycle de vie des tâches.** Une annulation tient face à la fin de l'exécution, qui ne peut plus réécrire `COMPLETED` par-dessus, et interrompt l'exécution locale (appel bloquant ou flux du modèle). Une tâche active n'est plus évincée au plafond par locataire. Une réponse coupée au plafond de jetons devient `FAILED`, texte partiel joint. `tasks/resubscribe` suit la tâche jusqu'à son état terminal au lieu de rendre un seul instantané. Une tâche active au-delà de `kex.a2a.server.task-timeout` (15 min) est déclarée interrompue. Les tâches vivent en base sous `shared-memory` (`V15__a2a_server_tasks.sql`), lisibles et annulables d'une réplique à l'autre. Une exception imprévue rend une erreur JSON-RPC `-32603` au lieu d'une page 500 ; un `contextId` est borné (128 caractères, alphabet restreint).
- **Client A2A durci.** Une approbation porte désormais sur la destination : une carte dont l'URL JSON-RPC change, une première carte arrivée après l'approbation ou un endpoint réenregistré ailleurs remettent l'agent en attente au lieu d'y envoyer le jeton. Lecture des réponses bornée dans le temps (`request-timeout`, nouveau `kex.a2a.client.stream-timeout`, 10 min) et en octets sur le flux SSE lui-même. La découverte ne remplace plus un agent existant (`ALREADY_KNOWN`, identifiant lié à l'endpoint). Le détail d'une branche de mission ne reprend plus le texte distant, qui reste enveloppé.

### Ajouté
- **Serveur MCP de Kex aux deux époques du protocole.** `initialize` négocie `2025-11-25` (ajoutée) et le même point d'accès sert MCP 2026-07-28 sans session : `server/discover`, `_meta` de version et de capacités, en-têtes `Mcp-Method`/`Mcp-Name` contrôlés contre le corps (`-32020`), version refusée avec les versions servies (`-32022`), `resultType`, `ttlMs`/`cacheScope` sur les listes et lectures. Vérifié avec le client moderne du SDK MCP Java 2.2.0.
- **Corpus d'évaluation de conversations** (`ConversationEvalTest`, `KEX_EVAL_SUITE=conversation`) : six conversations à deux tours, catégories `stable` et `fresh`, pour mesurer le cache des lectures d'outils là où il agit. Réussite, tours périmés et appels à la source pour 1000 tours par catégorie ; la comparaison avec une référence échoue sur toute réponse `fresh` périmée de plus. Option de harnais `read-cache` (`KEX_EVAL_OPTIONS`).

## [0.43.0] — 2026-12-01

### Ajouté
- **Supervision en deux temps** (`kex.agent.supervision.two-phase-reasoning`, `false` par défaut) : sépare optionnellement la collecte MCP en lecture seule (`DIAGNOSTIC`) de la synthèse JSON structurée sans outil (`REASONING`), en conservant les appels d'outils de phase 1 pour l'ancrage des anomalies, en traçant un événement de cycle `Routage d'analyse` et en purgeant les deux conversations `-collect` / `-reason`.
- **Observabilité P3 Canary et Shadow Mode A dans la console** : exposition de `LlmView.ShadowView` et `CanaryView` depuis `/api/agent/llm`, affichage dans l'onglet Configuration (`llm.js`), et pastille `resolvedTask` dans la conversation (`chat.js`).
- **Volet Assistant Flink SQL gouverné dans la console** : génération en lecture seule sous profil `SQL` avec pré-remplissage des topics observés, validation MCP bornée (`VALIDATE`/`EXPLAIN`) et parcours Playwright dédié dans `src/test/browser/console.mjs`.
- **Recette `Looped-Qwen3.8-27B` (`v3.1`) et baseline locale P0.5** : prérequis CUDA / `mlx-serve` et mesures de référence locales (`gemma-4-e4b-it`).

### Corrigé
- **Adaptation tool-first en sortie structurée** (`JsonSchemaOutputConverter(schema, toolsAvailable)`) et `AgentService.askStructured(...)` : n'impose plus le schéma JSON en mode natif ni le préambule « Réponds uniquement par un objet JSON… » tant que des outils MCP sont exposés, afin d'éviter le contournement des appels d'outils sur les modèles locaux.
- **Stabilité des noms d'outils MCP** (`ConnectionTrackingToolNames`) : clé normalisée par nom d'outil seul pour éviter les renommages `alt_1_*` lors du rafraîchissement des clients MCP.
- **Isolation MCP d'`AgentReliabilityEvalTest`** : surcharge vers `AgentEvalMcpServer` et invalidation explicite du cache `SyncMcpToolCallbackProvider` entre scénarios ; ajout de deux entrées dans `docs/PIEGES.md`.

## [0.42.0] — 2026-11-30

### Ajouté
- **Durcissement P2 & P3 du routeur multi-modèle** (`RoutingChatModel`) : disjoncteurs isolés par endpoint (`agent-model-<endpoint>`), 8 profils de tâche (`CHAT`, `TRIAGE`, `DIAGNOSTIC`, `REASONING`, `CODING`, `SQL`, `EXTRACTION`, `SUMMARIZATION`), filtrage pré-appel par `Capabilities`, `allowed-private-hosts`, `extra-body`, Canary déterministe, Shadow Replay *Mode A* asynchrone sous budget `kex-shadow` et traçabilité `RoutingDecision` SSE/UI (`p50`/`p95` dans le scoring d'éval).
- **Contrats passerelle P4, assistant Flink SQL gouverné et banc local P0.5** : endpoint `POST /api/agent/kafka/sql/assist`, overlay [`compose/loopedqwen.yml`](compose/loopedqwen.yml), banc local OpenAI-compat (`scripts/evals-run.ps1`, suite `kex-reasoner-v1`), et résolution du modèle actif routé dans `SkillCurator` / `SkillProbeService`.
- **Espace utilisateur `/app` — missions guidées** : missions guidées par profil (`/api/agent/workspace/missions`), rubrique de preuves structurées et badges d'équipe.

## [Historique antérieur conservé]

### Ajouté
- **Cache des lectures d'outils** (`kex.agent.tools.read-cache`, éteint par défaut). Les outils nommés par
  l'exploitant, avec leur durée, sont servis une fois pour tous les appelants du modèle ; le résultat servi
  porte son âge (`cached="true" age-seconds`) et le prompt demande au modèle de le dire. La supervision et les
  automatisations lisent toujours la source ; un outil non déclaré vide ce que le cache tient de sa connexion.
  `kex_agent_tool_read_cache_total{tool,outcome}`. Inspiré de la passerelle de recherche de DoorDash.
- **Mesurer le cache avant d'en changer le défaut** : `ToolReadCacheReplayTest` rejoue une trace figée à froid
  puis à chaud, compte les appels à la source pour 1000, et sépare les mesures de l'instant, qui ne doivent
  jamais être servies depuis le cache (`docs/AGENT-EVALUATIONS.md`).
- **Mesure des questions de relance** : `kex_agent_suggestions_calls_total{outcome}`,
  `kex_agent_suggestions_offered_total` et `kex_agent_suggestions_used_total`. Une question proposée puis envoyée
  telle quelle est signalée par la console (`POST /api/agent/chat/suggestions/used`) ; retouchée, elle n'est pas
  comptée. `used / offered` dit si l'appel au modèle qui les produit en vaut la peine.
- **Copier une réponse partielle** dans l'espace utilisateur : les exports de synthèse n'existaient que pour une
  réponse complète.
- **Questions de relance sous une réponse du chat.** Après une réponse confirmée de bout en bout, la console propose
  de une à trois questions liées à la question et à la réponse ; un clic place la question dans le champ de saisie,
  rien ne part sans la personne. Un appel au modèle à part (`POST /api/agent/chat/suggestions`), sans outil ni
  mémoire, compté dans le budget de jetons et la limite de débit de l'appelant. Débrayables pour l'installation
  (`kex.agent.suggestions.enabled`, `KEX_AGENT_SUGGESTIONS_ENABLED` : la route et l'interrupteur disparaissent) et
  par navigateur (interrupteur « Suggestions » du composeur, éteint = aucun appel).
- **Catalogue Agent Skills KafkaExplorer dans les connexions MCP** : découverte via `kex://skills`, chargement à la demande des `SKILL.md`, contrôle taille/SHA-256 et proposition dans la file de revue Kex. Aucun skill distant n'est activé automatiquement et les droits MCP restent inchangés.

- **Départ autonome du cycle sans base de données**, sur une instance déclarée unique
  (`kex.agent.supervision.schedule.single-instance`) : verrou local au lieu de la ligne en base
  de `shared-memory`. Une suite Compose à une instance n'avait sinon aucun moyen de superviser seule.
- **Liens d'un processus vers les autres applications** (`processes[].links`) : la console les
  affiche dans le détail du processus. Seules des URL `http(s)` déclarées par l'exploitant.
- **Rôle `METRICS`** pour une clé nommée : lecture de `/actuator/prometheus`, rien d'autre. Un
  collecteur n'avait jusqu'ici que la clé `ADMIN` pour lire les métriques.

### Corrigé

- **Une erreur d'outil d'un serveur MCP ajouté à chaud n'est plus rendue comme un résultat** : elle lève
  `ToolExecutionException`, comme pour une connexion déclarée.
- **Un tableau large défile au lieu d'écraser ses colonnes**, dans la console comme dans l'espace utilisateur.
  Les nombres ne se coupent plus, un tableau long est borné en hauteur et garde son en-tête.
- **Orchestration des modèles (audit).** Les disjoncteurs par destination du routage relisaient une
  configuration jamais enregistrée et comptaient toute exception : un 400 coupait la destination pour
  tous. Un essai refusé avant toute génération (connexion, 429, 503…) rend sa réservation de budget au
  lieu de la garder, bascule comprise. Un plafond d'échange atteint pendant un outil MCP ne compte
  plus contre le disjoncteur du modèle. La vue Modèle retrouve l'état des disjoncteurs et les
  échantillons shadow quand la compaction est active. Le shadow rejoue aussi le chat en flux, avec au
  plus quatre rejeux simultanés. Les suggestions passent par la route `SUMMARIZATION`. Une route dont
  les délais cumulés dépassent `kex.agent.request-timeout` est signalée au démarrage et dans la vue.
- **Un cycle en échec ne s'affiche plus « aucune intervention requise ».** La synthèse de la vue
  d'ensemble gardait son point vert sous un en-tête « EN ERREUR », et comptait « 0 alerte » d'un
  cycle qui n'avait rien relevé. Un processus inconnu n'est plus compté comme sain.
- **Une panne du fournisseur se dit en flux comme en bloquant.** Le chat en direct affichait « le flux
  s'est interrompu » pour une clé refusée ou une limite de débit ; il dit maintenant laquelle, sans
  recopier le corps renvoyé par le fournisseur, et propose **Réessayer**.
- **Console plus lisible et plus sobre en requêtes.** La barre du haut tient sur une ligne et son
  motif d'erreur mène au déroulé ; la barre basse mobile garde cinq entrées et un bouton **Plus** au
  lieu de dix-sept qui défilaient ; le chat propose des questions d'exploitation et abrège
  l'identifiant de conversation ; `/app` garde ses onglets sur une ligne et chaque groupe vide mène au
  geste qui le remplit ; plus aucune commande sous 32 px ni texte sous 12 px sur la vue d'ensemble.
  `whoami` déclare les fonctions optionnelles montées (`features`) : la console n'appelle plus une
  route éteinte pour lire son 404.

- **Une action à effet différé ne se lit plus comme un échec.** La vérification relisait une seule
  fois, aussitôt l'action acceptée ; Autoroutes applique une déclaration d'anomalie après coup, et
  `VERIFICATION_FAILED` tombait sur une action réussie. `verification.settle` relit une postcondition
  contredite jusqu'à concordance ou échéance (60 s au plus). Voir `docs/ACTION-VERIFICATION.md`.
- **Une action gouvernée peut appeler un outil caché au modèle.** `denied`, seul moyen d'empêcher le
  modèle d'appeler `declarer_anomalies` hors approbation, bloquait aussi l'action approuvée :
  `FAILED`, « outil non autorisé ». `kex.agent.tools.rules.<outil>.governed-only` cache l'outil au
  modèle et à l'appel direct, et le laisse aux seules actions de supervision. Voir
  `docs/TOOL-CONTROLS.md`.

### Modifié
- **Questions de relance coupées par défaut sous les profils `ollama` et `vllm`** : sur un CPU, ce second appel
  après chaque réponse double l'attente. `KEX_AGENT_SUGGESTIONS_ENABLED=true` les rallume.

- **Performances.** Console servie compressée et revalidée par ETag (304) au lieu de `no-store` ;
  cache Anthropic étendu à l'historique, avec un bloc système stable séparé de ce que la demande
  déclenche ; sélection d'outils dans un ordre fixe ; `tools/list` des serveurs ajoutés à chaud mis
  en cache ; un échange par processus dans le cycle (`analysis-parallelism`, défaut `2`) ; routes
  `kex.models` Anthropic avec le même cache. Voir « Outils, prompt système et historique sont mis en
  cache » dans `docs/ARCHITECTURE.md`.

- **Serveur MCP : `kex_*` devient `harness_*`** pour les sept outils et le prompt de supervision, qui
  partageaient leur préfixe avec les outils de Kafka SQL Explorer. Les anciens noms restent acceptés à
  l'appel pendant une version ; voir `docs/MCP.md`.

### Ajouté

- **`kex.mcp.bearer-tokens[].client-credentials`** : jeton OAuth2 obtenu par `client_credentials` et
  renouvelé avant son expiration, pour les serveurs MCP à jeton court (Autoroutes : 5 minutes).

- **Actions à arguments dynamiques** : capacités `DECLARE_ANOMALY` et `CLEAR_ANOMALY`, et
  `actions.<capacité>.allowed-arguments`. Le modèle propose des arguments (`actionArguments`), seuls
  les noms autorisés sont retenus, un argument fixe de la liaison l'emporte, et toute décision qui en
  porte attend une validation humaine, même en autonomie `AUTOMATIC`. Le vérificateur peut lire ce que
  l'action a rendu (`arguments-from-action`, `expected-from-action-pointer`), par exemple l'identifiant
  d'événement à retrouver. Voir `docs/ACTION-VERIFICATION.md`.

### Intégrations

- **MCP autoroutes optionnel** : surcouche Docker `compose/autoroutes.yml`, connexion `mcpautoroute`
  et bearer limité à son URL. L'agent reçoit une procédure de rapprochement entre preuves d'audit,
  événements et gares uniquement lorsque les outils sont autorisés : lecture de sa source,
  publication de son état complet avec garde de version et vérification de propagation. Les cycles
  de supervision en lecture seule restent sans publication automatique.

### CI

- **Contrat réel avec Kafka SQL Explorer à chaque pull request** : le job `explorer-contract`
  démarre Kafka et l'image Explorer épinglée (tirée de GHCR, pour ne pas dépendre du quota anonyme
  de Docker Hub), sème un topic et lance `KafkaExplorerLiveContractTest`, qui doit avoir tourné et
  non s'être sauté. Le test restait opt-in alors que c'est lui qui a trouvé le défaut de la 2.3.0.
- **Explorer épinglé en 2.3.1**, la version qui rend de nouveau facultatif le groupe d'une étape ;
  l'étape du contrat n'en nomme plus, comme le permet le contrat.
- `scripts/check-explorer-pin.py` : l'épinglage est le même dans les trois fichiers qui le portent
  (sur chaque PR) et, avec `--published`, n'est pas en retard sur Docker Hub (planification
  hebdomadaire `ecosystem.yml`, avec `check-ecosystem.py --siblings`, qui compare le script partagé
  à ses copies dans les deux autres dépôts).
- **PR automatique à chaque publication de l'Explorer** : le job `explorer-bump` d'`ecosystem.yml`
  lance `check-explorer-pin.py --bump`, qui monte les trois fichiers sur la dernière version
  poussée sur Docker Hub, et ouvre la PR `chore/explorer-<version>` ; `explorer-contract` y rejoue
  le contrat réel avant tout merge. Une PR ouverte par `GITHUB_TOKEN` ne déclenche pas la CI : la
  fermer puis la rouvrir.
- **Captures du site régénérées en CI** : une fois le contrat passé, `explorer-contract` démarre
  l'agent sur l'Explorer réel et `site/capture.mjs` (Playwright) photographie la vue d'ensemble et
  les intégrations ; l'artefact `site-screenshots` remplace les images de `site/` d'un copier.
- **Les captures de la page de présentation se rafraîchissent par PR** : après un merge sur main, le
  job `refresh-screenshots` compare celles que `explorer-contract` vient de prendre à `site/img/`
  (`scripts/compare-screenshots.py`, seuil de 3 % de pixels : deux prises à 20 s d'écart en
  diffèrent de 0 à 0,4 %) et ouvre ou met à jour la PR `chore/site-screenshots`. Une dérive non
  traitée ne fait pas dix PR, et un fichier illisible arrête le job au lieu de passer pour « stable ».
- **Correctif — `refresh-screenshots` s'arrêtait sur la dérive qu'il devait signaler.** GitHub lance
  les étapes en `bash -e` : `compare-screenshots.py | tee` renvoyait 1 (dérive, le cas attendu) et
  l'étape mourait avant de lire le code de sortie, donc sans ouvrir de PR. Le code se lit désormais
  hors pipe, `-e` suspendu le temps de l'appel ; vérifié en exécutant l'étape extraite du workflow
  sous `bash -e` (dérive, stable, et code 2 qui échoue toujours). Vu au premier merge sur main.
- **Correctif — un `gh` en échec ne se lit plus comme « une PR est déjà ouverte »** : le compte des PR
  ouvertes se faisait dans `[ "$(gh pr list …)" != "0" ]`, où un jeton refusé (HTTP 401) donnait une chaîne
  vide, donc « déjà ouverte », et l'étape sortait en vert sans PR. Le compte est lu dans une variable et
  son échec est une erreur qui nomme `AUTOMATION_PR_TOKEN`.
- **Les PR des workflows peuvent lancer la CI** : `explorer-bump` et `refresh-screenshots` lisent le
  secret facultatif `AUTOMATION_PR_TOKEN` (jeton à portée restreinte ou jeton d'App : contents et
  pull-requests en écriture). Sans lui, rien ne change : `GITHUB_TOKEN` ouvre la PR, qu'il faut
  fermer puis rouvrir.
- `scripts/check-readme-parity.py` (job `repository-links`) : `README.md` et `README.fr.md` ont
  les mêmes titres niveau par niveau, les mêmes blocs de code et des ancres de navigation vivantes.

### Documentation

- **README français au niveau de l'anglais** : « Pourquoi Kex-anHarness ? », « Points forts » et
  « Prêt pour Kafka dès l'installation » y manquaient. Le lien « How it works » / « Comment ça
  marche » de la navigation ne menait à aucun titre ; il mène à la Control Center.
- **Un slogan, partout le même** : « Kex-anHarness: governed AI agent with MCP tools, supervision and
  human approvals. » ouvre `DOCKERHUB.md` et sert de description au site ; le titre du site reprend
  l'accroche du README.
- Retrait des fichiers égarés à la racine (deux `.mht`, `frontskill.md`) ; `Redesign.md` devient
  `docs/REDESIGN-SKILL.md`, à côté de l'audit qui le cite.
- **Écosystème** : la section qui présente Kafka SQL Explorer, SpectraLLM et Kex-anHarness est
  générée par `scripts/check-ecosystem.py`, le même fichier dans les trois dépôts, et vérifiée par
  le job `repository-links`. Elle donne la commande qui lance les trois ensemble
  (`compose/ecosystem.yml` côté Kafka SQL Explorer) et le plan de ports commun : 8080 Explorer,
  8081 l'agent, 8088/8089 interface/API SpectraLLM, 9092 Kafka. L'API SpectraLLM que les exemples
  visent passe de 8082 à 8089, et `compose/spectrallm.yml` ne met plus en garde contre une
  collision sur 8081 : la pile spectra-hub ne publie plus ce port.
- **Site** : `site/` est publié sur GitHub Pages par `pages.yml` — page de présentation en anglais,
  captures de la Control Center réelle branchée sur Kafka SQL Explorer.

- README (anglais et français) et page Docker Hub alignés sur la console actuelle : les seize écrans
  dans l'ordre de la navigation (l'écran « Technique » n'existe plus, ses connexions MCP sont dans
  **Intégrations**), la mise en route d'une installation neuve, « Exécuter maintenant » désactivé
  avec son motif, les filtres limités aux vues qu'ils filtrent et leur période par défaut de 24 h.
- SpectraLLM : la page Docker Hub montre comment brancher la connexion par variables, et les deux
  README disent quels outils l'agent garde (`spectra_search`…) et pourquoi `spectra_ask` est refusé.
- Java 21 partout où Java 25 était annoncé (README français, Docker Hub, `CONTRIBUTING.md`,
  `CLAUDE.md`) : le pom, l'image et la CI sont en 21. La chaîne d'approvisionnement ne se dit plus
  « multi-arch » : l'image est publiée pour `linux/amd64`.
- `CONTRIBUTING.md` liste tous les jobs de CI (`browser`, `mcp-interop`, `mcp-browser`, `stack`,
  `repository-links`…), pas seulement les quatre premiers.
- Aide contextuelle de la console (Configuration) : analyse impossible, filtres Processus et
  Période, fonctionnalité désactivée, réponse en direct, documentation SpectraLLM.

### Modifié

- **Kafka SQL Explorer épinglé en 2.3.0** (au lieu de 2.0.3), dans `docker-compose.yml`,
  `.env.example` et `docs/CONFIGURATION.md`. La 2.0.3 ne portait ni les étapes typées ni le
  `measurementId` dont parlent les consignes de supervision ; le contrat réel
  (`KafkaExplorerLiveContractTest`) passe contre l'image 2.3.0. Une étape y nomme son groupe de
  consommateurs : la 2.3.0 l'exige à tort, l'Explorer le rend de nouveau facultatif à sa version
  suivante.

- SpectraLLM : l'agent ne propose plus au modèle que `spectra_search`, `spectra_list_documents` et
  `spectra_preview_document`. `spectra_ask` faisait rédiger la réponse par le LLM de SpectraLLM —
  deux modèles en série, un coût doublé, des sources que l'agent ne fixe plus — et `spectra_status`
  ne sert qu'au diagnostic. Les deux sont refusés par une règle `kex.agent.tools.rules`, réversible
  par `KEX_SPECTRA_ASK_DENIED=false` / `KEX_SPECTRA_STATUS_DENIED=false`. `docs/CONNAISSANCE.md`
  compare la base interne et SpectraLLM et dit quoi mettre où.

### Corrigé

- Tâches désactivées : le message nomme la propriété à changer (`KEX_AGENT_TASKS_ENABLED=true`) ;
  « Actualiser » et le panneau de détail vide disparaissent. Le panneau de détail ne s'affiche plus
  vide non plus quand aucune tâche n'est sélectionnée.
- Configuration : les sections suivent l'ordre de leurs onglets — le serveur MCP Kex, désactivé par
  défaut, ouvrait la page alors que son onglet est le dernier.
- La période par défaut du contexte opérateur passe d'une heure à 24 h : Audit et Décisions
  s'ouvraient vides dès que le dernier geste datait de la veille. « Réinitialiser » remet aussi les
  listes à jour quand l'instantané de supervision n'est pas encore lu.
- Connaissance : les descriptions parlent d'usage (`remember_fact`, « magasin vectoriel »,
  « locataire » retirés), et le lien vers la conversation porte un seul libellé.

- Un rendu périmé n'écrase plus un rendu récent : `render()` ignorait l'ordre des réponses, si bien
  qu'un sondage de fond parti avant une navigation ou un filtre pouvait, en arrivant après, remettre
  le bloc dans son état ancien jusqu'au sondage suivant. Plusieurs vérifications navigateur en
  échouaient par intermittence, sur `main` aussi.
- Mise en route : « 3/6 » devient « 3 étapes faites sur 6 », les étapes faites restent listées sous
  « Déjà fait », et « Connecter Kafka » dit par où passe la lecture.
- Conversation : plus de tiret seul à la place de l'identifiant, « Flux » devient « Réponse en
  direct » avec son explication, la saisie prend la police du texte, et les amorces occupent la
  zone vide d'une conversation qui n'a pas commencé.
- Agent : la politique se résume en actions (« 2 sous validation · 3 interdites sur 5 actions »),
  l'identifiant brut suit la préférence d'affichage des identifiants ; « Dernier cycle » dit
  « Jamais exécuté » au lieu d'un tiret.
- Une action principale désactivée perd l'accent : « Exécuter maintenant », inutilisable, restait
  l'élément le plus voyant de l'en-tête.

- « Lancer une analyse » sur une page vide (Cockpit incident, Décisions, Activité, À traiter, dernier
  cycle) n'était qu'un lien vers la Vue d'ensemble, même quand aucun cycle ne pouvait aboutir. Le
  bouton lance désormais le cycle sur place, ou, tant qu'un blocage tient, le nomme et mène à sa
  levée (« Joindre un serveur MCP », « Fournir la clé du modèle », « Préparer un processus ») — le
  même calcul que « Exécuter maintenant ».
- Pages vides : « Élargissez la période ou choisissez tous les processus » s'affichait sur une
  installation jamais analysée, filtres déjà sur « Tous ». Décisions, Activité, Alertes et Audit
  distinguent maintenant « aucun cycle exécuté », « rien dans ce filtre » (nommé, avec « Afficher
  toute la période ») et « rien du tout ».
- Les en-têtes triables des tableaux offrent une cible de 24 px (WCAG 2.5.8) au lieu de 14 px.
- Intégrations sans serveur : un seul état vide et un seul libellé, « Ajouter un serveur », au lieu
  de deux encadrés empilés et trois boutons pour le même geste ; la recherche n'apparaît qu'une fois
  un serveur déclaré.
- Vue d'ensemble : les filtres « Instance courante » passent sous les « Premiers pas », sur la même
  ligne que « Personnaliser le tableau de bord ».

- Système : « Jetons consommés » affichait le **double** des jetons réellement consommés —
  Spring AI incrémente `input`, `output` et `total`, et l'endpoint sans filtre les additionnait. La
  tuile lit désormais la seule série `total`, écrit « 0 depuis le démarrage » quand aucun appel n'a
  eu lieu et « non mesuré » quand la mesure est inaccessible, au lieu d'un « — » qui ne
  distinguait pas les deux.
- Les filtres « Instance courante » (Processus, Période) ne s'affichent plus que sur les huit vues
  qui les appliquent, sous leur titre ; ailleurs ils ne filtraient rien. Leurs listes ne
  s'écrivent plus en 10 px majuscules.
- Un seul gabarit d'en-tête pour toutes les vues — titre, une phrase, actions à droite — et un
  seul `h1` par vue ; Agent et Configuration n'en avaient aucun, Processus ou Audit le portaient dans
  un panneau. « Rafraîchir » devient « Actualiser » partout.
- À traiter : sur une file vide, l'action mise en avant est « Préparer un processus », plus
  « Actualiser ». Processus : la liste « Vues enregistrées » et son « Supprimer » rouge
  n'apparaissent qu'une fois une vue enregistrée.

- Console, premier démarrage : la mise en route passe en tête de la Vue d'ensemble (desktop et
  mobile), compte une connexion MCP comme faite seulement si elle est **joignable**, ajoute la clé
  du modèle, et dit pour chaque étape ce qui manque. « Exécuter maintenant » est désactivé tant
  qu'un cycle ne peut pas aboutir (pas de clé, aucun serveur MCP joignable, aucun processus), avec
  la raison en infobulle et au clic depuis la palette de commandes.
- Les messages « lecture indisponible » renvoyaient à une « page MCP » inexistante : ils nomment
  Intégrations et portent un lien direct vers la fiche de la connexion en cause.
- Mise en page : « Replier » ne déborde plus du rail, la zone de saisie de la conversation reste
  visible, l'en-tête mobile tient sur deux lignes sans perdre l'état de l'agent, la navigation
  basse montre l'entrée courante et signale qu'elle défile. `src/test/browser/first-run.mjs`
  verrouille chacun de ces points.
- Vocabulaire : les disjoncteurs se lisent « Normal », « Coupé après trop d'échecs », « En test
  après coupure » au lieu de `CLOSED`/`OPEN`/`HALF_OPEN` — `OPEN` se lisait « disponible ». Le mode
  d'exécution s'affiche « Supervisé », y compris dans le diff de politique ; un serveur MCP jamais
  contacté dit « Jamais joint » plutôt que « Pas de handshake ». La valeur brute reste en infobulle.
- Prévisions : quand la lecture est indisponible, le diagnostic s'ouvre seul et liste ses contrôles
  en clair (« Connexion à KafkaExplorer · Bloqué »), avec un lien vers la connexion ; la mise en
  garde sur les quantiles quitte le bandeau orange pour suivre les résultats.
- Vue d'ensemble : l'état de l'agent n'est plus répété dans le bandeau d'accueil (la pastille de
  l'en-tête le porte), et le résumé ne dit plus « aucune intervention requise » avant le premier
  cycle — il dit « pas encore analysé ».
- Serveur MCP Kex éteint (le défaut) : la page dit « Désactivé » et la variable à poser, au lieu
  d'une pastille « Indisponible », de six compteurs vides et d'un toast rouge « MCP HTTP 404 ».
- Mise en route : « Déclarer les processus surveillés » ouvre l'assistant guidé
  (`#/chat?creation=process`), et non plus la page Configuration où aucun processus ne se déclare.
- Libellés : « Attention » au lieu de « Warning » (filtres et pastilles), « Essais » au lieu de
  « Playground » ; la santé de l'instance se lit « En service · sondes : vivacité, disponibilité »,
  la réponse brute d'Actuator restant dépliable.
- Pile prévisions, étape démo : `POST /api/metrics` de KafkaExplorer répond `200` sans corps, et
  `scripts/forecast-stack.py` décodait toute réponse en JSON — la démo s'interrompait juste après
  avoir créé sa métrique, sur un « Diagnostic interrompu » sans cause. Une réponse vide vaut
  désormais `None`, et une interruption nomme sa cause (code HTTP et chemin, commande en échec,
  service injoignable…) sans URL complète ni secret.
- Pile prévisions (`bin/forecast-stack.sh`, workflow `Forecast stack`) : la vérification MCP
  envoyait `tools/list` sans ouvrir de session, ce que le transport Streamable HTTP de
  l'Explorer refuse en `400` — le diagnostic restait `BLOQUÉ` sur une pile saine. Elle passe
  désormais par `initialize`, et un blocage de la connexion MCP de l'agent nomme le contrôle
  en échec au lieu d'une consigne générique.
- Lectures de prévisions : l'agent exigeait un booléen `coverage.complete` que KafkaExplorer
  n'émet pas (c'est une méthode de son record `Coverage`, seul `stopReason` est sérialisé). Toute
  réponse réelle était refusée comme « enveloppe de couverture invalide » ; la complétude se
  déduit désormais de `stopReason == EXHAUSTED`.
- Vérification des actions (`ActionVerification`) et des tâches durables (`TaskService`) : même
  défaut, une preuve de KafkaExplorer n'était jamais jugée complète faute de `coverage.complete`,
  si bien qu'aucune postcondition mesurée par lui ne pouvait confirmer une action ou une tâche.
  `EXHAUSTED` suffit désormais ; un `complete` présent doit valoir `true`.

### Documentation

- `docs/MCP.md` : interroger un serveur MCP à la main (la session d'abord, et ce que disent
  `401`/`426`/`400`/`404`), lire l'enveloppe `coverage` de Kafka SQL Explorer, vérifier pas à pas
  la connexion SpectraLLM.
- `docs/FORECAST-STACK.md` : lire le diagnostic ligne par ligne, et que faire quand l'une est
  bloquée.
- `docs/ACTION-VERIFICATION.md`, `docs/DURABLE-TASKS.md` : la règle de complétude réelle, sans
  `complete` obligatoire ; `docs/ARCHITECTURE.md` : enveloppe d'outil contre enveloppe du modèle.
- `README.md` / `README.fr.md` : SpectraLLM en exemple complet de second serveur MCP.

### Ajouté

- Serveur MCP de SpectraLLM (0.10.0+) : surcouche `compose/spectrallm.yml` qui ajoute la
  connexion `spectrallm` et ses outils `spectra_*` en lecture seule. Les entrées
  `kex.mcp.bearer-tokens` acceptent un `header` : SpectraLLM lit sa clé dans `X-API-Key`, pas
  dans un porteur.

- Associations TimesFM persistées depuis le wizard et les fiches processus (ADMIN), avec
  validation du catalogue, diagnostic des prérequis et aperçu daté des risques/qualité.
  Stockage fichier en mono-instance et migration PostgreSQL V3 pour les répliques partagées.

- Wizard de création de processus : choix TimesFM facultatif dans un catalogue complet et
  autorisé, hint contextualisé, export YAML de l’association explicite par série/environnement.
  Documentation MCP/configuration et exemples opérationnels complétés.

- Intégration TimesFM via les cinq outils MCP KafkaExplorer en lecture seule : vue Prévisions
  par environnement, historique, quantiles, qualité réalisée, baselines et dépassements prédits.
  Brouillon de conversation contextuel, contrôle de provenance, états SHADOW/expiré/repli,
  tests de contrat et navigateur, guide `docs/TIMESFM.md`.

- Base de connaissance optionnelle (RAG) : ingestion, recherche et purge par API, recherche
  automatique avant chaque échange. Éteinte par défaut.
- Événements `tool` dans le flux SSE et champ `tools` sur la réponse bloquante.
- Route de sortie structurée contre un schéma JSON fourni par l'appelant.

- Agent conversationnel Spring Boot 4 / Spring AI 2 sur Java 25, client de serveurs MCP
  (stdio, SSE, streamable-HTTP).
- Connexion par défaut au serveur MCP de Kafka SQL Explorer, avec injection du bearer restreinte au
  préfixe d'URL déclaré.
- API REST : chat synchrone, chat en flux SSE, purge de conversation, introspection des serveurs
  MCP, appel direct d'un outil, listage et lecture de ressources.
- Authentification par bearer sur `/api/**`, fermée par défaut (`503` sans clé configurée).
- Limite de débit sur les routes de chat, plafond de 20 appels d'outils par échange, plafond de
  durée d'un échange.
- Métriques de coût et d'outils exposées en Prometheus, endpoint authentifié.
- Mémoire de conversation partagée en option (profil `shared-memory`, PostgreSQL).
- Stacks Docker Compose : stack complète avec Kafka et l'Explorer, surcouche mémoire partagée,
  stack de fumée pour la CI.
- Documentation : README bilingue, architecture, guide MCP, configuration, observabilité.
- CI : tests, construction et démarrage de l'image, stack de fumée montée, CodeQL, Dependabot,
  publication d'image multi-arch sur GHCR au tag.
