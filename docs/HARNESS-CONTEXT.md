# Contexte, résultats paginés et spécialistes

> Guide d'[Argos Supervisor](../README.fr.md), de la [suite ARGOS](https://devdownin.github.io/Argos/).

Ces capacités reprennent quatre principes de Deep Agents dans la pile Spring AI existante :
résultats consultables, compaction du contexte, diagnostics isolés et découverte progressive.
Les quatre fonctions sont indépendantes et **désactivées par défaut** ; `docker-compose.yml` et la pile
d'Argos allument la première (`KEX_AGENT_HARNESS_RESULTS_ENABLED`). Elles ne remplacent
ni les plans durables, ni les approbations, ni la vérification des postconditions.

## Configuration de départ

```yaml
kex:
  agent:
    tools:
      selection-enabled: true
      max-selected-tools: 6
      max-result-characters: 12000  # Minimum 1024 pour les outils du harness.
      rules:
        kafka_explorer__kex_consumer_lag:
          read-only: true
    harness:
      results:
        enabled: true
        retention: 1h
        tenant-results: 100
        tenant-characters: 10000000
        max-result-characters: 2000000
        page-characters: 4000
      compaction:
        enabled: true
        context-tokens: 64000
        trigger-fraction: 0.75
        output-reservation: 4096
        summary-tokens: 1024
        keep-recent-messages: 6
        max-history-characters: 2000000
      discovery:
        enabled: true
        max-results: 8
        keywords:
          kafka_explorer__kex_consumer_lag: [retard, consommation, saturation]
      delegation:
        enabled: true
        max-concurrent: 2
        max-calls: 3
        max-tool-calls: 8
        max-report-characters: 4000
        timeout: 30s
        specialists:
          kafka:
            instructions: >-
              Mesurer le lag et dater les observations. Distinguer valeur absente, zéro
              et couverture partielle. Ne proposer aucune mutation comme déjà autorisée.
            tools: [kafka_explorer__kex_consumer_lag]
```

Les noms ci-dessus sont des **exemples**. Utiliser les noms exacts des callbacks de votre
installation, connexion comprise. Aucun outil inconnu n'est créé par cette configuration.
Déclarer réellement en lecture seule les outils permis au spécialiste. Le suffixe du nom
n'est pas une preuve de lecture seule ; la règle administrateur et l'allowlist de la demande
doivent toutes deux l'autoriser.

## Résultats consultables

Un résultat trop long conserve son début et sa fin, avec un marqueur de troncature et son
SHA-256. Quand le stockage est activé et que les quotas le permettent, il porte aussi une
référence UUID à relire avec :

```json
{"id":"<référence>","offset":0,"limit":1000}
```

L'outil `read_tool_result` renvoie le contenu, les offsets de la page, `nextOffset`,
`hasMore`, la taille d'origine, le SHA-256 et les dates d'observation et d'expiration.
Les offsets comptent des unités UTF-16, comme les plafonds de texte existants. Les paires
Unicode sont conservées. Une page peut être réduite pour respecter le plafond JSON ;
toujours suivre `nextOffset`. Une limite trop petite pour un caractère est refusée.

Le résultat complet passe par les contrôles de contenu sensible **avant stockage**.
À la relecture, Argos Supervisor recoupe le locataire, le périmètre de conversation et de rôles,
l'expiration, la présence actuelle de l'outil, l'allowlist, les règles d'arguments et
les règles de sortie actuelles. Un UUID n'accorde pas un droit de lecture.
Ces données restent balisées comme non fiables.

Un quota atteint ou un résultat dépassant `max-result-characters` produit une notice
explicite de résultat complet indisponible. Aucun nouvel appel métier n'est lancé
pour relire une page. Un résultat tronqué n'établit jamais une couverture exhaustive.
Sous un plafond de sortie trop faible pour porter une référence, l'aperçu reste seul.

Sans `shared-memory`, un fichier JSON privé est remplacé atomiquement ; il ne doit pas
être partagé entre processus. Son chemin par défaut est
`${user.home}/.kex-agent-ai/tool-results.json`. L'image Docker utilise
`/var/lib/kex/tool-results.json`, sur le volume existant.
Avec `shared-memory`, la migration V10 fournit le stockage JDBC et les quotas sont
sérialisés par locataire entre répliques. Elle élargit aussi l'identifiant de conversation
Spring AI à 128 caractères, pour accepter les SHA-256 d'Argos Supervisor, en conservant l'historique
existant. Les expirations sont filtrées et nettoyées
lors des lectures et écritures ; aucune purge périodique n'est promise pendant l'inactivité.
La suppression d'une conversation purge aussi ses résultats dans le périmètre courant.
Les sauvegardes du fichier ou de la base peuvent conserver des données après expiration.

## Compaction du contexte

Quand activée, la compaction remplace la fenêtre fixe de messages et la coupe par message.
L'historique passe par le dépôt existant de conversation. À chaque tour fournisseur,
Argos Supervisor estime le coût textuel des messages, des contrats d'outils et du schéma de sortie,
avec une réservation de sortie. L'estimation conservative utilise les octets UTF-8 ;
ce n'est pas un tokenizer propre à chaque modèle ni une garantie pour le multimodal.

Configurer `context-tokens` selon la **plus petite fenêtre** des modèles et destinations
de secours utilisés, et `output-reservation` au moins au plus grand plafond de sortie
de ces destinations. Le seuil de 75 % est un réglage de départ à évaluer sur vos tâches.
Quand le seuil est atteint, les anciens messages sont résumés ; les messages récents
restent intacts. Le résumé demande l'objectif initial, les contraintes et corrections,
les sources datées, les incertitudes, les références de résultats et le travail restant.
Il est persisté comme message utilisateur balisé `UNVERIFIED`, jamais comme instruction
système ou connaissance vérifiée. Le prompt de gouvernance reste intact.

Le résumé utilise le même chemin modèle budgété, le même locataire, le même identifiant
de budget de tâche et la garde d'annulation. Aucun outil n'est proposé au modèle de résumé.
Les écritures sont sérialisées et le préfixe est comparé avant remplacement ; un résumé
calculé avant une purge ou une modification concurrente ne ressuscite pas l'ancien contenu.
Les tours suivants de la même boucle réutilisent le résumé au lieu de le recalculer.

Un budget refusé reste un refus. Une fenêtre trop petite pour les instructions, la demande
récente, les schémas ou les appels d'outils indivisibles produit une erreur explicite.
Argos Supervisor ne supprime pas la dernière demande pour faire passer l'appel. Le plafond
`max-history-characters` empêche une croissance illimitée si aucune compaction n'est possible.
La fidélité du résumé reste dépendante du modèle : vérifier les contraintes critiques
et mesurer les pertes d'information avant une activation large.

## Découverte et suivis

La sélection initiale tient compte de la demande et des derniers échanges, dans une
fenêtre de 4 000 caractères ; un mot du message pèse quatre fois plus qu'un mot de l'historique.
Le classement ignore accents, pluriels et « e » final, et un mot que beaucoup d'outils
partagent compte moins. Le vocabulaire français des outils d'Argos Explorer et d'Argos
Architect est livré (`src/main/resources/tools/argos-keywords.properties`) ; les `keywords` de
l'administrateur s'y ajoutent, par nom exact d'outil.

La liste envoyée réunit, dans la limite de `max-selected-tools` : les outils que la procédure
Kafka jointe à la demande cite, ceux que la demande évoque, puis quelques points d'entrée
(topics, processus, retard, trace, SQL, mémoire). Aucun outil sans rapport ne complète la liste.
Un outil manqué reste joignable si `discovery.enabled` est allumé aussi : c'est le réglage à
préférer avec la sélection.
Les descriptions externes ne participent pas au score.

`discover_tools` recherche dans le catalogue autorisé et expose des contrats bornés.
`invoke_discovered_tool` accepte un nom effectivement exposé pendant cet échange et
un objet `arguments`. Il résout à nouveau l'outil autorisé avant l'appel. Un contrat
trop volumineux n'est pas présenté à moitié comme un contrat utilisable.
La découverte est un choix de contexte, jamais une extension de permission.
Une allowlist vide ne donne accès à aucun de ces outils.

## Diagnostics isolés

`delegate_diagnostic` reçoit uniquement le nom d'un spécialiste configuré et son objectif.
Il utilise un nouveau ChatClient sans advisor de mémoire ni historique parent.
Ses callbacks sont l'intersection des outils déclarés pour ce spécialiste, des droits
de la demande racine, des outils actuellement disponibles et des règles de lecture seule.
La lecture seule est recontrôlée à chaque invocation. Aucun outil de délégation ou de
découverte n'est donné au spécialiste ; il ne peut pas créer de sous-spécialiste.

L'identité du locataire, le budget de tâche et la collecte d'événements sont propagés.
Une garde enfant suit l'annulation de la racine et dispose de son propre délai.
Les plafonds portent sur les délégations par échange, les appels d'outils par diagnostic,
la longueur du rapport et les diagnostics simultanés **par instance**. Le budget partagé
reste applicable entre instances ; le sémaphore de concurrence n'est pas distribué.
Un fournisseur qui ignore l'interruption peut terminer plus tard ; la garde refuse
tout nouvel outil et le slot n'est libéré qu'à la fin effective du worker.

Le rapport porte `UNVERIFIED`, le nombre d'appels et un indicateur de troncature.
Les erreurs et délais ne deviennent jamais une réussite métier. Une mutation envisagée
doit repasser par les plans, approbations et vérificateurs existants.

## Garde-fous d'exécution et mémoire SIM (arXiv:2611.18856v1)

En complément des quatre blocs ci-dessus, le harnais intègre trois mécanismes inspirés de
*Self-Improvement Memory* (SIM), sans aucune auto-modification autonome en production :

- **Troncature tête + queue unifiée** (`ToolResultPreview.bound`) : utilisée aussi bien pour les
  appels d'outils que pour les étapes de tâches durables (`TaskService`), afin de conserver à la
  fois l'en-tête et les erreurs terminales tout en préservant l'empreinte SHA-256 complète.
- **Verrou borné pré-clôture** (`CompletionGate`, `kex.agent.harness.completion-gate.enabled=false`,
  `max-rejections=1`) : intercepte au plus `max-rejections` fois (anti-deadlock) une conclusion qui
  omet l'échec du dernier outil appelé ou avance des chiffres sans aucun appel d'outil alors que des
  outils en lecture sont disponibles.
- **Rappel de budget d'appels d'outils** (`ToolBudgetReminder`,
  `kex.agent.harness.budget-reminder.enabled=false`, `trigger-fraction=0.8`) : émet une notice
  unique à 80 % de `maxToolCalls` pour inciter le modèle à synthétiser faits mesurés et limites.
- **Arrêt des boucles d'outils** (`RepeatedToolCalls`, toujours actif) : dans un échange, un appel
  répété avec les mêmes arguments qui rend le même résultat est signalé au modèle au troisième, puis
  n'est plus exécuté à partir du cinquième. L'heure du relevé et les identifiants tirés à chaque
  appel ne comptent pas comme une différence ; un résultat qui change remet le compte à zéro.
- **Provenance SIM des compétences & journal du harnais** : `SkillProbe.Provenance` enregistre
  `(provider, model, rootCause, predictedEffects)` sur les rejeux de compétences et
  `SkillCurator.unverifiedForModel` repère les compétences approuvées jamais validées sur un nouveau
  modèle. Les réglages du harnais sont tracés dans [`docs/harness-sim.json`](harness-sim.json)
  (`SelfImprovementMemory`).
- **Porte SIM à 5 invariants (`PromotionGate` & `SkillPromotionDiagnostics`)** : avant d'approuver
  une compétence ou un changement de harnais, `GET /api/agent/skills/{id}/promotion-check` (`ADMIN`,
  bouton **Diagnostic porte SIM** dans la console) évalue cinq garde-fous anti-régression
  (gain cible `> minTargetGain` `0.01`, au moins une prédiction déclarée réalisée, chute *held-out*
  `<= maxHeldoutDrop` `0.01`, latence `p95 <= latencyBudgetMs` `2500.0`, et au moins `confirmPasses`
  `2` passes confirmées) et classe la cause d'échec via `FailureClass` (`STALE_CONTRADICTION`,
  `INTERFACE_CONTRACT`, `COMPLETION_GATE`, `POLICY_CEILING`, `RETRIEVAL_MISS`,
  `CONTEXT_DILUTION`, `UNKNOWN`) pour distinguer un défaut de harnais d'un vrai plafond du modèle.
  Ce diagnostic est **strictement consultatif** : l'approbation finale reste humaine.

## Déduplication de session (`--delta`)

Sur une conversation de plusieurs tours, le même contexte durable (résumés vérifiés, charte,
compétences `INVARIANT` et `DOMAIN`) est autrement renvoyé mot pour mot à chaque tour. Activée par
`kex.agent.harness.delta.enabled=true` (désactivée par défaut ; `max-sessions: 512`), la
déduplication de session (`SessionDeltaTracker`) mémorise par `(locataire, conversation)`
l'empreinte SHA-256 et le numéro de tour de chaque bloc déjà livré :

- **Tour 1 (ou contenu modifié)** : le bloc est injecté intégralement et enregistré.
- **Tours suivants (contenu identique)** : le bloc est omis du prompt et remplacé par une référence
  compacte relisible à la demande via `ContextDeltaReaderTool` (`read_delivered_context`).
- **Après compaction ou purge de conversation** : `SessionDeltaTracker.clear` réinitialise l'état
  de la session afin de forcer la réinjection intégrale au tour suivant (un résumé de compaction ne
  garantit pas que le détail exact d'une compétence est encore présent).
- **Observabilité & visibilité** : compteurs `kex.harness.delta.blocks` (`delivered`/`omitted`),
  `kex.harness.delta.chars.saved` et `kex.harness.delta.clears` ([OBSERVABILITE](OBSERVABILITE.md#outils)),
  et drapeau `whoami.features.delta` lu par la console.

![Déduplication de session --delta et paliers CapabilityTier](images/delta-et-capability-tier.png)

```mermaid
sequenceDiagram
    participant U as Utilisateur
    participant H as Harnais (SessionDeltaTracker)
    participant C as ContextCompactor
    participant L as LLM
    U->>H: Tour 1 (contexte durable complet)
    H->>L: Blocs intégraux + mémorisation SHA-256
    U->>H: Tours 2..6 (blocs inchangés)
    H->>L: Références compactes (read_delivered_context si besoin)
    Note over C,H: Seuil 75 % atteint : compaction
    C->>H: clear(sessionScope)
    U->>H: Tour suivant après compaction
    H->>L: Réinjection intégrale garantie
```

**Ce qui est mesuré vs limite honnête** : sur le scénario déterministe de 6 tours
(`BenchLociraImprovementsTest`, 4 résumés + 1 compétence invariante + 4 compétences de domaine),
la déduplication réduit le volume de contexte durable de **plus de 60 %**, et réinjecte 100 % après
compaction. En revanche, l'état vit **en mémoire locale de l'instance** (perdu au redémarrage) et
ne réduit pas la facture d'un échange à tour unique.

## Façonnage par palier (`CapabilityTier`)

Chaque endpoint de `kex.models` peut déclarer son palier `capabilities.tier`
([`LlmRoutingProperties.CapabilityTier`](../src/main/java/com/kex/agent/config/LlmRoutingProperties.java),
défaut `MID`), exposé dans `GET /api/agent/llm` (`routing.endpoints[].tier`) et affiché sous forme
de pastille dans **Paramètres → Modèle & routage** :

| Palier | Résumés max | Compétences domaine max | Caractères / compétence | Plafond total / charte | `includeNegativeWarnings` |
|---|---:|---:|---:|---:|---|
| `SMALL_LOCAL` | `2` | `3` | `1 500` | `8 000` / `4 000` | `false` |
| `MID` | `5` | `5` | `3 000` | `16 000` / `8 000` | `true` |
| `FRONTIER` | `5` | `5` | `3 000` | `16 000` / `8 000` | `true` |

`SMALL_LOCAL` borne strictement le contexte durable injecté (`BenchLociraImprovementsTest` vérifie
`smallCtx.length() < midCtx.length()`) pour limiter la dilution d'attention et accélérer le
pré-remplissage sur un petit modèle local CPU. À ce stade, `FRONTIER` partage les mêmes plafonds
numériques que `MID` : l'étiquette prépare une différenciation ultérieure mesurée sans modifier
le comportement existant.

## Impact performance et compromis (synthèse)

![Parcours gouverné d’un appel d’outil en six garde-fous](images/parcours-gouverne-outils.png)

| Mécanisme | Effet attendu sur la performance | Statut de preuve | Compromis / limite |
|---|---|---|---|
| Résultats paginés (`results`) | Évite de repayer de gros JSON à chaque tour | Garanti par construction (`StoredToolResultsTest`) | Demande des appels `read_tool_result` si le modèle doit lire une page précise |
| Compaction (`compaction`) | Empêche le dépassement de fenêtre sur de longues sessions | Garanti par construction (`ContextCompactorTest`) | Le résumé peut perdre une nuance (marqué `UNVERIFIED`) |
| Déduplication `--delta` | `> 60 %` de caractères économisés sur le contexte durable (6 tours) | Mesuré par banc déterministe (`BenchLociraImprovementsTest`) | In-memory par instance ; aucun gain sur un échange d'un seul tour |
| Façonnage `CapabilityTier` | Réduit le pré-remplissage sur `SMALL_LOCAL` | Mesuré par banc déterministe (`BenchLociraImprovementsTest`) | Gain de latence/qualité sur modèle réel à évaluer via Shadow Mode A |
| `ToolReadCache` | Supprime les lectures MCP répétées sur les outils déclarés | Garanti par construction (exact match) | Risque de donnée datée dans le TTL (signalé par `age-seconds`) |
| `CompletionGate` / `BudgetReminder` | Réduit les clôtures prématurées | Garanti par construction (borné anti-deadlock) | Peut ajouter au plus `max-rejections` tour(s) LLM |

## Vérification

```sh
./mvnw -Dtest=StoredToolResultsTest,ContextCompactorTest,HarnessToolsTest,JdbcHarnessTest,ToolSelectionServiceTest,BenchLociraImprovementsTest,SkillPromotionDiagnosticsTest test
./mvnw verify
```

Les tests déterministes couvrent les frontières d'accès, la relecture après reconstruction,
les quotas partagés sur H2 avec la migration réelle, les offsets Unicode, la conservation
du contexte, le budget et l'isolation des diagnostics. Aucun fournisseur LLM payant
n'est appelé par ces tests. La qualité des résumés et diagnostics exige aussi vos évaluations
sur un modèle réel ; aucun gain de coût, de latence ou de qualité n'est présumé.

## Cache des lectures d'outils

Les mêmes questions reviennent d'un échange à l'autre : la liste des topics, la configuration d'un
topic. Chaque fois, c'est un appel MCP, parfois une requête Flink, puis le même texte dans le prompt.
`ToolReadCache` les sert une fois pour tous les appelants, devant les outils que le modèle appelle
(`RecordingToolCallbackProvider`), connexion déclarée comme serveurs ajoutés à chaud. C'est l'idée de
la passerelle de recherche de DoorDash — un cache exact devant les fournisseurs, sorti de l'appel au
modèle —, appliquée aux outils MCP. Le cache sémantique de leur passerelle n'est pas repris : deux
arguments proches peuvent désigner deux topics distincts.

```yaml
kex:
  agent:
    tools:
      read-cache:
        enabled: true
        ttl:
          kex_list_topics: 60s
          kex_topic_configuration: 5m
          kex_consumer_lag: 0s     # une lecture, jamais gardée
          kex_sql_query: 0s
```

- **Seuls les outils nommés sont servis.** Argos Supervisor ne sait pas qu'un outil MCP est sans effet ; le
  servir depuis le cache sauterait l'effet. `0s` déclare une lecture qu'on ne garde pas. Un outil
  absent de la table vide, à chaque appel, ce que le cache tient de sa connexion : rien ne dit qu'il
  n'a rien écrit. Un outil que **son serveur déclare mutant** (`readOnlyHint: false`, ou
  `destructiveHint: true` sans `readOnlyHint: true`) n'est jamais servi, même nommé ici, et vide sa
  connexion comme un outil absent : la durée a pu être écrite avant que l'outil change de nature.
- **Un résultat servi dit son âge** : `<tool_result … cached="true" age-seconds="42">`, et le prompt
  système demande au modèle de le dire quand il cite une mesure qui a pu changer.
- **La supervision et les automatisations lisent la source** (`bypass-tasks`, `DIAGNOSTIC` et
  `TRIAGE`) ; ce qu'elles lisent n'est pas gardé pour les autres. Le contexte d'outils peut aussi
  porter `kex.tool-cache.bypass: true`.
- **Un message qui demande l'état présent relit la source.** « Je viens de créer », « à l'instant »,
  « maintenant », « relance », « just », « now », « again »… : le tour porte
  `kex.tool-cache.refresh: true`, ses lectures vont à la source et remplacent ce que le cache tenait,
  que le tour suivant reçoit. Sans cela, « je viens de créer le topic refunds, le vois-tu ? » recevait
  la liste d'avant et répondait non (corpus de conversations, catégorie `fresh`). Un mot de trop coûte
  une lecture, un mot manquant une réponse fausse : la liste penche vers le premier.
- **La politique passe d'abord** : un résultat gardé n'atteint pas un appelant à qui l'outil est
  refusé, ni une tâche qui ne l'a pas dans sa liste.
- **Une erreur n'est jamais gardée** : un outil en échec lève une exception, y compris pour un serveur
  ajouté à chaud (`DynamicMcpToolCallbackProvider`).
- La clé est l'outil et ses arguments, au seul ordre des champs près : ni la casse ni les espaces ne
  sont normalisés.
- Un appel servi reste un appel d'outil pour le collecteur de l'échange : la console et le contrôle
  des chiffres de la réponse le voient comme les autres.

Le cache vit dans le processus : chaque réplique a le sien, et un redémarrage le vide. Mesure :
`kex_agent_tool_read_cache_total{tool,outcome}` ([OBSERVABILITE](OBSERVABILITE.md#outils)). Avant de
l'allumer, la méthode de [AGENT-EVALUATIONS](AGENT-EVALUATIONS.md#mesurer-le-cache-des-lectures-avant-den-changer-le-défaut).
