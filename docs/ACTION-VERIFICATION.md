# Vérification indépendante des actions

> Fait partie de la [suite Argos](https://devdownin.github.io/Argos/) : [Argos Portal](https://github.com/devdownin/Argos) · [Argos Explorer](https://github.com/devdownin/Kafkaexplorer) · **Argos Supervisor** · [Argos Architect](https://github.com/devdownin/myarchitect) · [Argos RAG](https://github.com/devdownin/SpectraLLM)

Une réponse MCP sans erreur confirme l'acceptation d'un appel. Elle ne prouve pas que le processus est revenu sous ses seuils. Chaque liaison d'action peut maintenant définir une postcondition administrateur, évaluée sans LLM par un second outil en lecture seule.

| État | Signification |
| --- | --- |
| `EXECUTED_UNVERIFIED` | Appel accepté ; aucun vérificateur indépendant configuré. |
| `VERIFIED` | Une mesure indépendante, structurée et fraîche confirme la postcondition. |
| `VERIFICATION_FAILED` | L'appel a été accepté, mais la mesure contredit la postcondition. |
| `VERIFICATION_UNKNOWN` | L'appel a été accepté, mais la preuve est indisponible, incomplète, périmée ou invalide. |
| `FAILED` | L'action elle-même a échoué. |
| `EXECUTED` | Ancien reçu d'exécution conservé pour les historiques ; aucune preuve indépendante implicite. |

Les états de vérification sont terminaux. Une approbation répétée ne rejoue pas la mutation. Le compteur `actionsExecuted` compte les appels acceptés, y compris ceux dont la vérification a échoué ou reste indéterminée ; ce compteur n'est pas un taux de réussite métier.

## Configuration

L'exemple ci-dessous définit un contrat illustratif pour les outils `restart` et `health` d'un serveur `ops`. Adapter les noms, arguments et pointeurs au schéma réel du serveur utilisé : ces outils ne sont pas fournis par Argos Supervisor.

```yaml
kex:
  agent:
    tools:
      rules:
        "[ops__health]":
          read-only: true
    supervision:
      actions:
        RESTART_CONSUMER:
          connection: ops
          tool: restart
          arguments:
            consumerGroup: orders
          verification:
            connection: ops
            tool: health
            arguments:
              consumerGroup: orders
            result-pointer: /healthy
            expected-value: true
            measured-pointer: /measured
            observed-at-pointer: /observedAt
            max-age: 5m
```

La règle `read-only` est une autorisation locale administrateur. Une description ou annotation annoncée par le serveur MCP ne peut pas accorder ce droit. Les restrictions d'outils et d'arguments habituelles restent applicables. Le vérificateur doit être distinct de l'outil de mutation sur la connexion utilisée.

Le vérificateur doit retourner un objet `structuredContent`, par exemple :

```json
{
  "healthy": true,
  "measured": true,
  "observedAt": "2026-10-04T06:00:00Z",
  "coverage": {
    "stopReason": "EXHAUSTED",
    "topicsNotReached": []
  }
}
```

C'est la forme qu'Argos Explorer envoie réellement : son enveloppe ne porte **pas** de champ
`complete` (voir [Lire l'enveloppe `coverage`](MCP.md#lire-lenveloppe-coverage-dargos-explorer)).

`observedAt` doit dater la mesure effective après l'acceptation de l'action, ne pas être dans le futur et respecter `max-age` (5 minutes par défaut). Synchroniser les horloges de l'agent et du serveur de mesure. Un cache ancien ne constitue pas une preuve après action.

`result-pointer` et `observed-at-pointer` sont des JSON Pointers explicites. `expected-value` est un scalaire YAML typé : booléen, nombre ou chaîne. Les types doivent correspondre ; la chaîne `"true"` ne vaut pas le booléen `true`. Les nombres sont comparés par valeur. Les objets, tableaux, `null`, valeurs absentes et dates invalides rendent la vérification indéterminée.

`measured-pointer` est facultatif ; lorsqu'il est renseigné, il doit désigner le booléen `true`. Si une enveloppe `coverage` est présente, elle doit prouver que la mesure a tout lu :

| Champ | Exigence | Pourquoi |
|---|---|---|
| `stopReason` | `EXHAUSTED` | C'est le seul motif d'arrêt qui dise « rien n'a été laissé de côté » |
| `complete` | absent, ou le booléen `true` | Argos Explorer ne l'émet pas ; un autre serveur qui l'émet à `false` (ou en chaîne `"true"`) retire la preuve |
| `topicsNotReached`, `notReached` | absents, ou listes vides | Un topic non atteint est peut-être celui où la panne persiste |

Une enveloppe qui échoue à l'une de ces règles rend la décision `VERIFICATION_UNKNOWN`, jamais `VERIFIED` ni `FAILED` : on ne sait pas, et on le dit. Une réponse textuelle affirmant que l'action a réussi ne remplace jamais les données structurées.

Les arguments fixes du vérificateur reçoivent `processId` et `decisionId`, imposés par l'agent pour conserver la corrélation avec la décision. Les champs de preuve et le résultat de vérification apparaissent dans le résultat de décision et l'audit. La réception du webhook reste explicitement non vérifiée : elle ne prouve pas qu'un destinataire a traité la notification.

## Gouvernance et limites

La politique actuelle, la pause et les fenêtres de maintenance sont relues immédiatement avant l'exécution, y compris après une approbation humaine. Une capacité devenue interdite est bloquée. Une décision automatique devenue supervisée attend une validation humaine.

Le moteur effectue un seul relevé indépendant après l'action, sans nouvelle décision du modèle, sans attendre une convergence et sans compensation automatique. Si le système a besoin de temps pour se stabiliser, un relevé immédiat négatif reste un échec de postcondition à cet instant. L'opérateur examine la preuve avant de décider d'une nouvelle action. Une future procédure de convergence doit conserver un budget et un délai explicites, sans rejouer la mutation.

## Vérification du développement

Les tests de supervision couvrent : confirmation après appel, postcondition fausse sans réexécution, absence de vérificateur, panne ou erreur du vérificateur, lecture seule non autorisée, résultat textuel seul, preuve manquante, périmée ou incomplète, mutation refusée, changement de politique et pause avant approbation. Un test de binding conserve les configurations existantes et vérifie le contrat typé et la durée par défaut.

```sh
./mvnw -Dtest=SupervisionServiceTest,SupervisionCycleIntegrationTest,ActionBindingTest test
```

## Argos Explorer : progression d'un groupe et rejeu de DLQ

`kex_consumer_progress` est le vérificateur naturel de `RESTART_CONSUMER` : les offsets commités
ont-ils avancé depuis l'action ? Kafka ne garde pas l'historique des commits, l'Explorer compare donc
au dernier de ses propres relevés pris avant `since` (quinze minutes au plus). Deux réglages le
rendent utilisable sans rien supposer du dernier cycle :

```yaml
kex.agent.tools.rules:
  kex_consumer_progress: { read-only: true }   # le droit de vérifier reste une décision locale
kex.agent.supervision.actions:
  RESTART_CONSUMER:
    connection: mon-ordonnanceur
    tool: restart_consumer_group
    verification:
      connection: kafka-explorer
      tool: kex_consumer_progress
      arguments: { topic: orders, groupId: orders-consumer }
      action-started-argument: since   # l'instant de l'action, inconnu d'avance
      read-before-action: true         # relevé de référence de quelques secondes
      result-pointer: /data/advanced/value
      expected-value: true
      measured-pointer: /data/advanced/measured
      observed-at-pointer: /coverage/windowEnd
      settle: 30s                      # le groupe peut mettre quelques secondes à recommiter
```

`advanced` non mesuré (aucun relevé de référence, une partition incomparable) donne
`VERIFICATION_UNKNOWN`, jamais `VERIFICATION_FAILED`. Le relevé d'avant n'est jamais une preuve : un
vérificateur non autorisé ou en panne à ce moment n'empêche pas l'action, et la preuve d'après dit
alors « non mesuré ».

`kex_dlq_replay` est le seul outil d'écriture de l'Explorer. L'agent le déclare `governed-only` par
défaut : le modèle ne le voit pas, seule une action liée et approuvée l'appelle. La liaison simule
d'abord :

```yaml
kex.agent.supervision.actions:
  REPLAY_MESSAGES:
    connection: kafka-explorer
    tool: kex_dlq_replay
    risk: N2
    arguments: { queueTopic: orders.dlq, targetTopic: orders, maxRecords: 100, dryRun: false }
    simulation:
      arguments: { dryRun: true }            # l'emporte sur tout argument, proposé ou fixe
      carry: { planDigest: /data/planDigest } # recopié dans l'appel réel
      show: { recordsSelected: /data/recordsSelected, firstOffset: /data/firstOffset, lastOffset: /data/lastOffset }
      decision-id-argument: idempotencyKey   # une seconde exécution ne republie rien
```

La simulation part à la création de la décision. L'humain lit, clé → valeur, la cible complète et ce
que l'outil dit qu'il ferait ; à la validation, l'appel réel porte l'empreinte du plan, et l'Explorer
refuse si la plage a changé entre-temps. Une décision simulée n'est jamais exécutée sans humain, même
en autonomie `AUTOMATIC`. Une simulation refusée ou sans empreinte rend la décision `BLOCKED` : il n'y
a rien à approuver. Un rejeu prouve un renvoi, pas un traitement — `kex_consumer_progress` sur le topic
source peut servir de vérificateur.

## Arguments proposés et preuve dynamique

Une capacité comme `DECLARE_ANOMALY` agit sur une cible que seul le modèle connaît (la gare). La liaison
la rend possible sans lui donner la main :

```yaml
kex.agent.supervision.actions:
  DECLARE_ANOMALY:
    connection: autoroutes
    tool: declarer_anomalies
    arguments: { source: kex }          # fixe : l'emporte toujours sur le modèle
    allowed-arguments: [gare, anomalies] # seuls noms que le modèle peut proposer
    verification:
      connection: autoroutes
      tool: etat_gare
      arguments-from-action: { eventId: /eventId }  # copié de la réponse de l'action
      expected-from-action-pointer: /eventId
      result-pointer: /eventId
      observed-at-pointer: /observedAt
      settle: 15s   # l'effet est appliqué en différé : relire avant de conclure à l'échec
```

- L'outil d'écriture se déclare `governed-only` dans `kex.agent.tools.rules` : caché au modèle, qui ne
  peut donc pas l'appeler hors approbation, mais appelable par l'action. `denied` le bloquerait aussi
  pour elle (voir `docs/TOOL-CONTROLS.md`).
- Les arguments proposés sont figés dans la décision et affichés à l'humain avant validation.
- Une décision qui en porte n'est jamais exécutée par l'agent seul, quelle que soit l'autonomie.
- Si l'action ne rend pas la valeur pointée, le résultat reste `VERIFICATION_UNKNOWN`, jamais `VERIFIED`.

### Effet appliqué en différé : `settle`

Un serveur qui accepte l'action puis l'applique de façon asynchrone rend encore l'ancienne valeur juste
après : Autoroutes publie la déclaration sur Kafka, son backend l'applique une à deux secondes plus tard.
Sans fenêtre, une action réussie se lisait `VERIFICATION_FAILED`. `settle` (0 par défaut, 60 s au plus)
relit le vérificateur toutes les secondes tant que la postcondition est **contredite** ; le dernier
relevé fait foi et le résultat dit combien de relectures il a fallu. Une preuve absente, incomplète ou
périmée n'est pas relue : attendre ne l'améliore pas. La vérification tient la requête d'approbation
ouverte pendant la fenêtre, d'où sa borne.
