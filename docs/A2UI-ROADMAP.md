# A2UI — des vues sous les réponses de l'agent

> Guide d'[Argos Supervisor](../README.fr.md), de la [suite ARGOS](https://devdownin.github.io/Argos/).

[A2UI](https://a2ui.org/specification/v1.0-a2ui/) 1.0 est le format déclaratif de Google pour qu'un agent
décrive une interface que le client dessine avec ses propres composants : pas de code exécuté, un
catalogue de composants connu des deux côtés. Argos Supervisor s'en sert pour restituer un résultat d'outil sous la
réponse texte, là où le markdown peine : un tableau de retard par partition, une couverture partielle,
une mesure absente.

## La règle qui guide tout le reste

**La vue est construite par du code à partir de ce que l'outil a rendu ; le modèle n'en écrit aucune
valeur.** L'usage courant d'A2UI fait générer l'interface par le modèle. Ici ce serait une régression :
un tableau de retard rempli par le modèle se lirait comme une mesure sans en être une, ce que
`AnswerEvidence` signale déjà pour le texte.

Conséquences :

- une mesure non mesurée s'affiche « non mesuré » avec la raison de l'outil, jamais 0 ;
- la couverture et les avertissements accompagnent toujours le tableau ;
- le texte de la réponse reste entier : copie, mémoire et contrôle des chiffres portent sur lui ;
- une vue qui ne se compose pas est une vue en moins, jamais un échange en échec.

Plusieurs vues sous une même réponse se replient, dans la console comme dans `/app` : la plus grave reste
ouverte, les autres tiennent sur leur ligne de titre avec leur premier chiffre. Une ligne repliée dit aussi
« relevé avec réserves » et le nombre de lignes en alerte : replier ne doit rien faire passer pour sain.

Un nombre de la réponse devient un lien quand une vue du même tour affiche la même valeur, avec la même
unité (`answer-figures.js`). Le lien dit « cette valeur figure dans cette vue », pas d'où le modèle l'a
tirée. Dates, heures, versions, noms et petits entiers sans unité n'en reçoivent pas.

Les phrases rendues en anglais par Explorer sont traduites à l'affichage (`explorer-phrases.js`), en entier
ou pas du tout, l'original au survol. Le modèle de données de la vue, lui, garde le texte de l'outil.

## Phases

| Phase | Contenu | État |
|---|---|---|
| 1 | Présentateur `kex_consumer_lag`, événement SSE `surface`, catalogue Argos Supervisor, rendu dans la console, `kex.ui.a2ui.enabled` | **Livrée** |
| 2 | Actions en lecture seule (liste blanche : rafraîchir, poursuivre une trace), `kex_trace_key` et `kex_resume_trace` en chronologie, heure du relevé | **Livrée** |
| 3 | `DataPart` `application/a2ui+json` sur le serveur A2A, déclarée dans l'AgentCard, texte seul pour un client qui ne l'annonce pas ; vues aussi sur le chemin bloquant | **Livrée** |
| — | Vues de supervision : `pending_decisions` et sa carte, lien vers la Control Center (option A, S1–S2) ; trancher depuis la vue (S3) reste à décider — [`A2UI-SUPERVISION-SCOPE.md`](A2UI-SUPERVISION-SCOPE.md) | **Livrée** (S1–S2) |
| — | Vues des outils Argos Architect (synthèse, comparaison, livrables, pré-audit, dépendances, dette, cartographie, fiche et file de revue, dossiers, paysages, cohérence), colonne `link` vers sa route `/reports/`, encart « Audit d'architecture » et suivi des étapes dans l'espace utilisateur | **Livrée** |
| — | Gouvernance : l'appel exact d'une décision (outil, arguments et leur origine, cible et commit d'un outil Argos Architect) sur la carte d'approbation | **Livrée** |
| — | Topologie déclarée (code, via Argos Architect) contre observée (cluster, via Explorer) : `kafka_topology_crosscheck` | **Livrée** (opt-in) |
| — | Mesures d'Explorer (activité, métrique et prévision, santé du cluster et des processus, diagnostic d'un consommateur, SQL), passages d'Argos RAG, lien « Ouvrir dans Explorer », avancement des outils longs — [détail](#explorer-argos-rag-et-lavancement-des-outils) | **Livrée** |
| 4 | Explorer produit lui-même les vues (extension MCP d'A2UI) — seulement si un second client en a besoin | Option |

## Phase 1, telle que livrée

```mermaid
sequenceDiagram
    participant M as Modèle
    participant R as ToolCallRecorder
    participant E as Explorer (MCP)
    participant P as A2uiSurfaceComposer
    participant C as Console
    M->>R: appel kex_consumer_lag
    R->>E: tools/call
    E-->>R: {data, coverage, warnings, truncated}
    R-->>C: SSE tool
    R->>P: compose(outil, résultat)
    P-->>C: SSE surface (createSurface A2UI 1.0)
    M-->>C: SSE token… (le texte, inchangé)
```

- **Serveur** — paquet `ui` : `A2uiSurfaceComposer` choisit le présentateur par nom d'outil,
  `ConsumerLagPresenter` recopie les champs qu'il connaît (verdict de l'outil, mesures avec leur
  statut, couverture normalisée — complète seulement sur `EXHAUSTED`, comme Explorer la définit),
  `A2ui` tient la version et la forme des messages. Un seul message `createSurface` porte composants et
  modèle de données.
- **Catalogues** — le catalogue de base pour `Text`, `Row`, `Column`, `Card` ; le catalogue Argos Supervisor
  (`src/main/resources/a2ui/catalogs/kex/v1/catalog.json`) pour `Title`, `StatusBadge`,
  `MeasuredValue`, `CoverageBanner`, `DataTable`.
- **Console** — `a2ui-model.js` (messages, pointeurs JSON, mesures ; testé sous Node) et
  `a2ui-renderer.js` (DOM, `textContent` seulement). Un composant hors catalogue n'est pas dessiné et
  la vue le dit. Les vues sont gardées dans la transcription locale et rejouées avec elle.

Sous-ensemble délibéré du protocole : liaisons `@path` et gabarits de liste ; ni fonctions (`@call`), ni
markdown dans `Text`, et pour seules actions celles de la phase 2. Ce qui en sort est refusé avec une
erreur nommée.

## Phase 2, telle que livrée

```mermaid
sequenceDiagram
    participant C as Console
    participant A as A2uiActionController
    participant R as A2uiActions
    participant E as Explorer (MCP)
    participant P as A2uiSurfaceComposer
    C->>A: POST /api/agent/ui/actions {version, action:{name, surfaceId, context:{}}}
    A->>R: resolve(vue, espace, nom)
    R-->>A: outil + arguments retenus à la composition (ou 410 « vue expirée »)
    A->>R: invoke — lecture seule revérifiée (sinon 403)
    R->>E: tools/call
    E-->>A: résultat
    A->>P: compose(outil, arguments, résultat, espace)
    P-->>C: vue neuve (nouveau surfaceId, nouvelle heure de relevé)
```

- **Trace** — `TracePresenter` met `kex_trace_key` et `kex_resume_trace` en chronologie (composant
  `HopTimeline`) : un saut par ligne, le plus lent désigné par l'outil, une latence absente dite comme
  telle (aucune au premier saut, « horloges incomparables » quand Explorer l'a retirée), des occurrences
  plafonnées lues « au moins N ». Une trace vide sur un relevé partiel dit « non trouvée dans ce qui a
  été lu », pas « introuvable ».
- **Boutons** — un `Button` du catalogue de base, dont l'action est un événement de la liste blanche :
  `refresh` (même outil, mêmes arguments ; pas pour une reprise, dont le jeton ne sert qu'une fois) et
  `resume` (`kex_resume_trace` avec le `resumeToken` du résultat — jamais envoyé au navigateur). Le
  composeur ajoute le pied de vue (heure du relevé, composant `Freshness`, puis les boutons) ; une vue
  sans propriétaire connu, sans connexion MCP connue ou dont l'outil n'est pas en lecture seule n'a pas
  de bouton.
- **Garde-fous** — le navigateur n'envoie que le nom et la vue : outil et arguments restent côté serveur
  (`A2uiActions`), par espace, `kex.ui.a2ui.action-ttl` durant, au plus 2 000 vues. La lecture seule est
  vérifiée à l'offre et au clic ; chaque clic est audité comme un appel MCP direct.
- **Console** — un clic désactive les boutons de la vue le temps de l'appel ; la vue neuve remplace
  l'ancienne à l'écran et dans la transcription locale ; un refus s'affiche sous la vue, qui reste.

## Phase 3, telle que livrée

Le serveur A2A suit l'[extension A2A d'A2UI 1.0](https://a2ui.org/a2a-extension/a2ui/v1.0) :

- **Déclarée, jamais imposée** — la carte d'agent porte l'extension dans `capabilities.extensions`
  (`required: false`, `supportedCatalogIds` : le catalogue de base et celui d'Argos Supervisor,
  `acceptsInlineCatalogs: false`) quand `kex.ui.a2ui.enabled` est vrai.
- **Négociée tour par tour** (`A2uiNegotiation`) — une vue ne part que si le message reçu annonce, dans
  `metadata.a2uiRendererCapabilities["1.0"].supportedCatalogIds` (ou dans les métadonnées d'une partie),
  **les deux** catalogues. Sinon, texte seul, comme avant : l'en-tête `X-A2A-Extensions` n'offre aucun
  catalogue, une autre version est ignorée, et une vue privée de la moitié de ses composants se lirait
  comme complète.
- **Encodée en `DataPart`** — un artefact par vue (`view:<outil>`), `data` = la liste des messages A2UI,
  `metadata.mimeType` = `application/a2ui+json`. `SendMessage` les joint à la tâche, `GetTask` les relit,
  `SendStreamingMessage` envoie chaque vue en `artifactUpdate` dès que son outil a répondu.
- **Sans boutons** (`A2ui.withoutActions`) — un pair A2A ne peut pas rappeler la route de la console, et
  un message `action` entrant n'est pas traité : un bouton serait une promesse qu'aucun clic ne tient.
- **Chemin bloquant** — `AgentAnswer.surfaces` porte les vues de `POST /api/agent/chat`, que la console
  dessine et rejoue comme celles du flux.

## Après la phase 3 : la file de rejets, l'assistant contextuel et l'espace utilisateur

- **`kex_dlq_diagnosis`** — `DeadLetterPresenter` montre les arrivées dans la fenêtre, la part du trafic
  source, la dernière arrivée (format `timestamp`, ajouté au catalogue Argos Supervisor pour `MeasuredValue` et
  `DataTable`), les deux moitiés de la fenêtre et trois tableaux : signatures d'erreur, clés répétées,
  partitions. La vue s'interdit trois choses, chacune tenue par un test :
  - une part non mesurée (source non fournie, fenêtre partielle ou non alignée, source muette) reste
    « non mesuré » avec la raison d'Explorer, jamais 0 % ;
  - les tableaux sont dits « de l'échantillon », et une phrase au-dessus d'eux rappelle qu'ils ne
    décrivent ni toute la fenêtre ni une cause ; un échantillon plafonné le dit ;
  - la tendance est le mot d'Explorer, jamais recalculée à partir des deux moitiés.

  Bouton : `refresh`, le même appel.
- **Assistant contextuel** — le panneau dessine les vues de la réponse bloquante et les rejoue quand il se
  rouvre. Elles sont gardées dans la transcription de la conversation, donc aussi rejouées dans le chat.
- **Espace utilisateur** — l'événement `surface` des deux flux (`/api/agent/chat/stream` et
  `/api/agent/workspace/requests/stream`) est dessiné sous la réponse. Le rendu (`a2ui-renderer.js`) est
  celui de la console, avec des styles propres à l'espace et limités à `.turn-surfaces`. Un bouton
  remplace la vue dans la demande, et un refus s'affiche sous la vue.

## Argos Architect : l'audit d'architecture

[Argos Architect](https://github.com/devdownin/myarchitect) se raccorde à Argos Supervisor comme serveur MCP
(`docker-compose.kex-anharness.yml` de son dépôt). Ses outils rendent du JSON que des présentateurs
mettent en forme, chacun reconnu au nom de l'outil :

| Outil | Présentateur | Ce que la vue s'interdit |
|---|---|---|
| `validate_audit_results` | `AuditQualityPresenter` | Compter un « non vérifiable » comme conforme ou non conforme : il a sa ligne et son taux ; un score indicatif est dit tel, et les réserves de l'outil passent avant les chiffres |
| `compare_audits` | `AuditComparisonPresenter` | Présenter deux audits non comparables comme une évolution, ou recalculer un écart. C'est la seule vue qui liste les constats un par un : aucun autre outil ne les rend |
| `generate_audit_report` | `AuditReportPresenter` | Ouvrir un fichier hors du dossier publié |
| `bootstrap_audit` | `AuditBootstrapPresenter` | Faire passer des constats candidats pour des constats : les limites de la collecte viennent d'abord |
| `dependency_graph` | `DependencyGraphPresenter` | Lire un graphe absent comme « zéro cycle » |
| `analyze_debt_hotspots` | `DebtHotspotsPresenter` | Afficher 0 % de couverture quand aucun rapport n'a été lu |
| `architecture_map` | `ArchitectureMapPresenter` | Présenter un broker cité dans la configuration comme une connexion vérifiée ; la table « Flux Kafka par service » n'apparaît que si l'outil rend `kafka_flow` |
| `kafka_flow_graph` | `KafkaFlowPresenter` | Dire « sans base » d'un service où rien n'a été lu (« aucun accès lu »), taire les appels sans nom de topic, ou compter un compte absent comme zéro |
| `run_pre_audit` | `AuditBootstrapPresenter` | La même chose que `bootstrap_audit`, avec les livrables produits |
| `get_audit_summary` | `AuditSummaryPresenter` | Donner un chiffre à un score non statuable (N/S) : il est « non mesuré » |
| `get_review_queue` | `ReviewQueuePresenter` | Présenter un indice automatique comme un constat instruit |
| `generate_dex`, `generate_daa`, `generate_dat`, `build_project_dossier` | `DossierPresenter` | Ouvrir un fichier hors du dossier publié, ou taire un document non produit |
| `system_landscape`, `kafka_landscape` | `LandscapePresenter` | Faire passer un dépôt non lu pour un dépôt sans échange ; affiche aussi l'ontologie polyglotte quand `domain_ontology` est présent |
| `validate_dossier_consistency` | `DossierConsistencyPresenter` | Compter un contrôle non fait comme réussi |
| `diff_architecture_runs` | `ArchDiffPresenter` | Recalculer un delta ou injecter du HTML/script dans le diagramme Mermaid (`MermaidDiagram` rendu en SVG pur `flowchart LR`, compatible CSP strict) |
| `align_polyglot_concepts`, `record_ontology_arbitrations` | `OntologyPresenter` | Auto-valider une proposition IA : chaque paire `AMB-NNN` reste `proposed` et n'ouvre qu'une navigation gouvernée `open_ontology_review` |

- **Livrables.** Les outils rendent des chemins de leur propre système de fichiers (`/audit-output/…`).
  `AuditReportLinks` les traduit en liens vers la route `/reports/` qu'Argos Architect publie avec
  `--serve-reports`, de deux manières :
  - **relais** (`kex.ui.a2ui.audit-reports.upstream-url`, l'emporte) — le lien mène à
    `/api/agent/ui/audit-reports/{ticket}/…` sur Argos Supervisor, qui lit le fichier chez Argos Architect en présentant
    `MYARCHITEC_MCP_AUTH_TOKEN`. Le ticket (`AuditReportTickets`) signe le dossier du fichier et une
    échéance (`link-ttl`, 1 h) : les graphiques que le portail ouvre en relatif passent, rien d'autre.
    Le contenu est servi en bac à sable (`Content-Security-Policy: sandbox allow-scripts`), sans cookie
    ni en-tête d'Argos Architect autre que son type, sans suivre de redirection, sous `max-bytes`. Un
    lien expiré répond 410 « rouvrez la vue », un jeton refusé par Argos Architect 502 ;
  - **direct** (`base-url`) — le navigateur joint Argos Architect lui-même, ce qui ne marche que sans jeton.

  Sans l'une ni l'autre, ou pour un chemin hors du dossier publié ou qui remonte, le fichier est nommé
  sans lien et la vue dit pourquoi. La cellule `link` n'ouvre qu'une adresse http ou https, ou le
  chemin du relais, dans un nouvel onglet sans `opener` ; le navigateur revérifie (`externalHref`).
- **Boutons.** `compare_audits`, `dependency_graph`, `analyze_debt_hotspots`, `architecture_map` et
  `kafka_flow_graph` proposent `refresh`, filtré comme les autres par l'annotation en lecture seule que déclare le serveur.
  Les outils qui écrivent (`validate_audit_results` avec `rewrite_summary`, `generate_audit_report`,
  `bootstrap_audit`) n'en proposent aucun.
- **Espace utilisateur.** Quand une compétence Argos Architect approuvée est disponible
  (`software-architecture-audit`, `software-specification-discovery`, importées depuis `kex://skills`),
  l'encart « Audit d'architecture » propose des demandes guidées qui reprennent les prompts MCP
  d'Argos Architect. Toutes restent en lecture seule et nomment les deux outils qui exécutent du code pour les
  exclure. Le champ du formulaire demande un dépôt, pas un processus. Dans le détail d'une demande, les
  étapes de l'audit (collecte, analyse, contrôle qualité, livrables) se cochent aux appels reçus ; une
  étape sautée n'est pas cochée (`user-audit.js`). Trois demandes couvrent plusieurs dépôts, les
  dossiers d'un projet (DAA, DAT, DEX) et l'état d'un audit déjà fait.

### Gouvernance : ce que l'humain approuve

La carte d'une décision ne montrait que les arguments **proposés par le modèle**. Or les arguments
fixes de la liaison (`kex.agent.supervision.actions.<capacité>.arguments`), ce que rend la simulation et
l'identité de la décision l'emportent sur eux à l'exécution : la carte pouvait montrer `source_path:
/etc` quand `/target` partait. `PlannedCall` calcule désormais l'appel une fois, pour l'exécution comme
pour l'affichage :

- `GET /api/agent/supervision/decisions/{decision}/call` (204 sans outil lié) nourrit la carte
  d'approbation et le tiroir de la Control Center ; `pending_decisions` le porte aussi, et la vue A2UI
  l'affiche. Chaque argument dit son origine (modèle, liaison, simulation, décision).
- Pour les outils Argos Architect qui exécutent du code (`run_static_analysis`, `run_architecture_rules`) et
  pour `apply_human_review`, la carte dit en clair le dépôt, le **commit** (« non figé » quand `ref`
  manque : l'analyse portera sur l'état du dépôt à l'exécution), le dossier de sortie, les analyseurs, et
  si le build du dépôt s'exécute. L'espace de travail isolé est dit « selon la description de l'outil » :
  Argos Supervisor ne le vérifie pas.
- La revue des constats ne se tranche pas dans une vue. `export_review_sheet` a la sienne
  (`ReviewSheetPresenter`) : les comptes et le lien vers `human-review.yml`, aucun bouton. Appliquer la
  fiche (`apply_human_review`) réécrit les résultats : c'est une décision, approuvée par un humain.

### Topologie déclarée et topologie observée

`kafka_topology_crosscheck` (outil interne, `kex.agent.kafka.topology-crosscheck.enabled`) appelle
`extract_spec_surfaces` d'Argos Architect sur un dépôt et `kex_list_topics` d'Explorer, et croise en code
(`TopologyCrosscheckService`). La vue (`TopologyCrosscheckPresenter`) a trois colonnes : déclarés et
présents ; déclarés, non retrouvés dans le cluster ; présents, non retrouvés dans le code lu. Elle porte
toujours « un relevé partiel ne prouve pas une absence », puis ce qui rend ce relevé-ci partiel, et liste
chaque référence non résolue.

**Versé à l'audit, sans fichier.** Avec `audit_output_dir` (le dossier d'un audit amorcé par
`bootstrap_audit`), l'outil passe son propre résultat à `import_kafka_crosscheck` d'Argos Architect, qui en
fait des constats candidats (`human_review: pending`) et exporte la fiche `human-review.yml` ; la réponse
porte `audit` (constats, fiche, ou la raison d'un échec, qui ne retire pas le croisement). Le modèle ne
fournit que le dossier : recopier le croisement d'un outil à l'autre l'aurait laissé en retrancher ou en
inventer. L'appel passe par `McpToolCatalog.call`, donc une règle `denied` ou `governed-only` posée sur
`import_kafka_crosscheck` l'arrête aussi par ce chemin.

**Ce qu'Argos Architect relève.** Quatre sources de noms, chacune lue en clair : `@KafkaListener(topics =
"…")` (`kafka_listener`), les envois (`kafka_producer` : `KafkaTemplate.send`, `ProducerRecord`,
`@SendTo`, `setDefaultTopic`, `KStream.to`), les lectures (`kafka_consumer` : `subscribe`, `assign`
remonté jusqu'à `partitionsFor`, sources Kafka Streams) et la configuration (`kafka_topic_config` :
`application*.yml|properties`, défauts d'une classe `@ConfigurationProperties`). Un appel par variable ou
accesseur n'a de nom que si Argos Architect l'a relié à **une seule** valeur de configuration du même service
(`resolved_via`) ; sinon il reste non résolu, candidats cités. Le croisement ignore le défaut d'une classe
qu'un fichier redéfinit, signale un `${VAR:défaut}` (l'environnement peut remplacer le nom) et ne compte
plus à part un client dont les appels du fichier sont relevés. Chaque site dit son rôle (écouteur,
producteur, consommateur, configuration). Sur Argos Explorer, quatre topics internes sont nommés
(`internal.audit.history`, `.field.mappings`, `.metrics.config`, `.mcp.audit`), en écriture comme en
lecture ; restent quatorze références — douze lectures et un envoi vers un topic choisi par
l'utilisateur, et le pool de consommateurs : la colonne « non retrouvés dans le code » reste non
conclusive, à juste titre pour un explorateur générique.

**Par service, avec les groupes de consommateurs.** Le groupe est le seul lien entre une classe et ce que
le cluster montre. Le croisement appelle aussi `kafka_flow_graph` d'Argos Architect
(`kex.agent.kafka.topology-crosscheck.flow-tool`) — qui lit les `groupId` des écouteurs, les `group.id`
posés dans le code et `spring.kafka.consumer.group-id` — puis, pour au plus `max-lag-topics` topics du
code, les groupes qu'Explorer voit dessus (`kex_consumer_lag`). `FlowClusterCrosscheck` en tire, par arête
du graphe : groupe actif, connu sans membre, **non vu** (seulement si les groupes du topic ont tous été
examinés ; sinon « non retrouvé dans un relevé partiel », compte examiné/existant cité), groupe non lu dans
le code (comparaison impossible, pas négative) ; pour un envoi, topic vide sur un nombre d'enregistrements
**mesuré** seulement. Les groupes vus qu'aucun service ne déclare sont listés à part, titrés « relevé du
code partiel » tant qu'un identifiant de groupe du code reste illisible. Un échec de `kafka_flow_graph` est
dit sous les tableaux par topic, qu'il ne retire pas. Sur Explorer, les deux groupes sont calculés
(préfixe + usage) : Argos Architect ne les devine pas, et chaque lecture y est « groupe non lu ».

## Explorer, Argos RAG et l'avancement des outils

| Outil | Présentateur | Ce qu'on voit |
|---|---|---|
| `kex_topic_activity` | `TopicActivityPresenter` | Un graphique d'arrivées par topic, le dernier message, les tranches sans message |
| `kex_metric_history`, `kex_forecast_metric` | `MetricSeriesPresenter` | Les relevés, puis la prévision en tirets avec sa bande d'incertitude |
| `kex_cluster_health` | `ClusterHealthPresenter` | Verdict, brokers en ligne et attendus, contrôles faits par l'outil |
| `kex_process_health`, `kex_incident_evidence` | `ProcessHealthPresenter` | Verdict, messages produits, plus grand retard, consommateurs, activité |
| `kex_diagnose_consumer` | `ConsumerDiagnosisPresenter` | Verdict de l'outil, retard, âge du plus ancien message en attente, membres |
| `kex_sql_query` | `SqlResultPresenter` | Les lignes, le moteur qui a répondu, ses avertissements |
| `kex_consumer_lag_trend` | `ConsumerImpactPresenter` | Le retard augmente ou diminue, débits de production et de consommation |
| `kex_catch_up_estimate` | `ConsumerImpactPresenter` | Quand le retard sera rattrapé, à débits constants |
| `kex_consumer_progress` | `ConsumerImpactPresenter` | Si le groupe a avancé depuis une action, partitions bloquées |
| `kex_pending_business_keys` | `ConsumerImpactPresenter` | Combien d'objets métier attendent ; « au moins » si le comptage est interrompu |
| `kex_recent_changes` | `RecentChangesPresenter` | Configuration, partitions, groupes et offsets modifiés, entre deux relevés |
| `kex_deployment_events` | `DeploymentEventsPresenter` | Les mises en ligne, la plus récente d'abord ; sans source, « inconnus, pas absents » |
| `kex_compare_windows` | `WindowsComparisonPresenter` | Deux périodes côte à côte, écart entre étapes voisines |
| `kex_list_predicted_threshold_breaches` | `PredictedBreachesPresenter` | Les séries dont la prévision franchit le seuil, puis les autres |
| `spectra_search`, `spectra_ask` | `KnowledgePassagesPresenter` | Les passages et leur source, sans rien ajouter au texte |

- **La vue lit le résultat entier.** Le modèle reçoit un texte borné (`max-result-chars`) ; la vue se compose
  sur le résultat complet, filtré par les mêmes contrôles de secrets.
- **Composants ajoutés au catalogue** : `TimeSeries` (courbe ou barres, trou laissé vide, tableau
  équivalent dépliable) et `ExternalLink`.
- **`ExplorerLinks`** construit l'adresse d'une page d'Explorer à partir de `explorer.base-url` et des
  arguments de l'appel. Vide : aucun lien. L'agent ne vérifie pas que la page répond.
- **Avancement** — `ToolProgress` pose un `progressToken` sur l'appel et relaie les
  `notifications/progress` du serveur en événement SSE `tool-progress` (au plus un tous les 250 ms), sous les
  deux protocoles MCP. Le message affiché vient du serveur : il passe par les mêmes filtres que le résultat.
  Un serveur qui n'envoie rien ne change rien à l'écran.

Restent sans vue les outils qui listent ou préparent (`kex_list_topics`, `kex_infer_schema`,
`kex_build_join`…) : le texte du modèle leur suffit.

## Limites connues

- Sans `signing-key`, chaque processus tire sa clé : un lien relayé meurt au redémarrage, et une
  autre instance derrière le même répartiteur ne le reconnaît pas. Plusieurs instances déclarent la clé.
- Le ticket est dans l'URL : qui détient le lien lit le dossier jusqu'à l'échéance, comme un lien de
  partage. `Referrer-Policy: no-referrer` l'empêche de fuir par les pages ouvertes depuis le portail.
- Aucun outil d'Argos Architect ne rend la liste complète des constats d'un audit : elle vit dans
  `audit-results.json`. La vue ne montre les constats un par un que dans une comparaison.


- Les boutons sont gardés en mémoire : après un redémarrage ou sur une autre instance, ils répondent
  « vue expirée ». Reposer la question donne une vue neuve.
- Dans l'espace utilisateur, les vues vivent dans l'historique de l'onglet : une demande durable relue
  depuis le serveur (`WorkspaceRequest.Turn`) n'en porte pas.
- Un pair A2A reçoit les vues sans boutons : les actions A2UI entrantes (`action` en `DataPart`) ne sont
  pas traitées.
- Les fixtures de `kex_metric_history`, `kex_forecast_metric`,
  `kex_list_predicted_threshold_breaches` et `spectra_search` sont écrites d'après les
  types des serveurs, pas captées sur un serveur vivant.
- Le catalogue Argos Supervisor n'est pas publié à son identifiant (la spécification ne l'exige pas) : un client A2A
  tiers doit l'embarquer pour l'annoncer, sinon il reçoit le texte seul.

## Tests

| Ce qui est vérifié | Où |
|---|---|
| Présentateur : mesures, tri, couverture, plafonds, forme inconnue, conformité aux catalogues | `ConsumerLagPresenterTest` |
| Décisions : affirmation marquée, arguments figés, confiance jamais 0 %, un seul bouton et c'est un lien | `DecisionPresenterTest`, `PendingDecisionsToolTest` |
| `pending_decisions` offert aux seuls `OPERATOR` / `ADMIN` | `AgentServiceTest` |
| L'appel montré est celui qui part ; origine de chaque argument ; commit non figé, build, revue | `PlannedCallTest`, `SupervisionServiceTest`, `SupervisionControllerTest`, `DecisionPresenterTest`, carte et tiroir dans `lecture-metier.mjs` |
| Fiche de revue : lien, aucun bouton | `MyArchitecPresentersTest`, `a2ui.mjs` |
| Topologie : trois colonnes, relevé partiel, références non résolues, cluster illisible non compté zéro, versement à l'audit tel que calculé | `TopologyCrosscheckServiceTest`, `TopologyCrosscheckPresenterTest`, `TopologyCrosscheckToolTest`, `AgentServiceTest`, `a2ui.mjs` |
| Topologie de bout en bout : vrai Kafka, Explorer épinglé, Argos Architect, agent, modèle simulé ; verdicts par service, DLQ trouvée, groupe inconnu du code | job `topology-crosscheck` de `ci.yml`, `src/test/e2e/topology-crosscheck/` |
| File de rejets : part jamais 0 %, tableaux de l'échantillon, tendance de l'outil, plafonds | `DeadLetterPresenterTest` |
| Trace : latence jamais zéro, trace vide sur relevé partiel, plafond d'occurrences, actions offertes | `TracePresenterTest` |
| Vues d'Explorer et d'Argos RAG, conformité au catalogue, liens | `ExplorerPresentersTest`, `ExplorerLinksTest`, `a2ui-model.mjs`, `a2ui.mjs` |
| Vue composée sur le résultat entier, enveloppe moderne, avancement sous les deux protocoles | `RecordingToolCallbackProviderTest`, `McpResultTextTest`, `ToolProgressTest`, `ToolProgressIntegrationTest` |
| Enveloppe A2UI, pied de vue, boutons admis seulement, bean éteint par défaut | `A2uiSurfaceComposerTest` |
| Registre : lecture seule à l'offre et au clic, espace, expiration, borne | `A2uiActionsTest` |
| Message `action`, contexte du client ignoré, audit, erreurs expliquées | `A2uiActionControllerTest` |
| Vue émise après l'outil avec ses arguments et son espace, jamais sur un échec, gardée sans flux | `ToolCallRecorderSurfaceTest` |
| A2A : carte, négociation, `DataPart` sans boutons, `GetTask`, flux, texte seul sinon | `A2aViewsTest`, `A2uiTest` |
| Événement SSE `surface` | `AgentControllerTest` |
| Messages, pointeurs, prototype protégé, mesures, liste blanche d'actions, adresses externes, remplacement dans la transcription | `src/test/frontend/a2ui-model.mjs` |
| Rendu réel, tri, rejeu, hors catalogue, chronologie, cycle d'un bouton, vue expirée, chemin bloquant, file de rejets, décisions et leur lien, vues Argos Architect et liens externes, assistant contextuel, téléphone | `src/test/browser/a2ui.mjs` |
| Argos Architect : non vérifiable à part, score indicatif, compte absent jamais zéro, audits non comparables, liens des livrables, couverture non mesurée, erreur de l'outil sans vue | `MyArchitecPresentersTest` (sur de vrais résultats de ses outils), `AuditReportLinksTest` |
| Encart d'audit selon les compétences approuvées, demandes en lecture seule, étapes cochées aux seuls appels reçus | `src/test/frontend/user-audit.mjs` |
| Espace utilisateur : vue sous la réponse, bouton, rejeu, 390 px sans débordement, encart d'audit, étapes et liens des livrables | `src/test/browser/user-workspace.mjs` |

Les vues que dessine le test navigateur sont figées dans `src/test/resources/a2ui/*.view.json` (et `myarchitec/*.view.json`) et
comparées à la sortie de leur présentateur (`-Da2ui.regenerate=true` la réécrit après un changement voulu).
