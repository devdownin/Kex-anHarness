# Vues A2UI pour la supervision — cadrage

Point 5 de la suite d'[`A2UI-ROADMAP.md`](A2UI-ROADMAP.md) : montrer les décisions de supervision en vue
A2UI, avec Approuver et Refuser. Ce document dit ce qui existe, où une vue aurait sa place, ce
qu'elle ne doit jamais faire, et propose un découpage. **Rien n'est livré tant qu'une option n'est pas
choisie.**

**Option A retenue ; S1 et S2 livrées** (section « Livré » plus bas). S3 n'est pas écrite.

## Ce qui existe

- **Les décisions sont des objets du serveur, pas des résultats d'outil.** `Decision` porte l'action, les
  `observations` (chacune avec l'outil cité), l'impact estimé, la confiance, les `actionArguments` figés à
  la création, la `simulation` et l'expiration. `SupervisionService.pending()` les liste.
- **Les vues A2UI actuelles naissent d'un résultat d'outil MCP** dans une conversation
  (`ToolCallRecorder` → `SurfaceComposer`). Aucun outil du chat ne renvoie de décision : le chat ne peut
  pas aujourd'hui répondre à « qu'est-ce qui attend ma validation ? ».
- **Trois endroits tranchent déjà une décision**, tous par `SupervisionService.approve` / `reject`
  (verrou d'idempotence, 409 si déjà tranchée, expiration, audit nominatif) :
  - la Control Center : `POST /api/agent/supervision/decisions/{id}/approve|reject`, rôles `OPERATOR` et
    `ADMIN` ;
  - la messagerie : `InboundApprovalController` (signature HMAC, fenêtre d'horodatage, expéditeur associé
    à un acteur nommé, éteint par défaut) ;
  - côté MCP, Argos Supervisor expose `harness_pending_decisions` en lecture seule : « Cannot approve them ».
- **Lire une décision est réservé à `OPERATOR` et `ADMIN`** (règle par défaut de `/api/agent/**`). Un
  utilisateur `CHAT` ne voit pas les décisions.

## Les règles qu'aucune option ne lève

1. **Ce que le modèle a écrit n'atteint jamais une décision sans un humain.** L'identifiant d'une
   décision vient du serveur (`pending()`), jamais du texte d'une réponse ni d'un argument d'outil rédigé
   par le modèle. Un bouton nomme une vue et une action, comme aujourd'hui (`A2uiActions`).
2. **Une vue ne crée aucun chemin d'approbation.** Elle déclenche `approve` / `reject` existants, avec
   leurs verrous, leur 409 et leur audit, et le rôle exigé est celui de la route actuelle.
3. **Approuver passe par une confirmation explicite** qui répète l'action, la cible, les arguments figés et
   la simulation, comme `user-approvals.js` le fait pour un plan.
4. **Une vue de décision n'est montrée qu'à qui peut lire les décisions** (`OPERATOR`, `ADMIN`).
5. **Une observation sans outil cité se dit comme telle** : affichée « affirmation, aucun outil cité »,
   jamais au même rang qu'une mesure.
6. **Une décision expirée ou déjà tranchée** rend la vue en lecture seule avec l'état réel, relu au
   moment du clic, pas celui du moment de l'affichage.
7. **Aucun bouton d'écriture vers un pair A2A** : les vues A2A restent sans boutons (`A2ui.withoutActions`),
   et une action A2UI entrante ne tranche rien.

## Options

| | Où la vue apparaît | Ce qu'il faut construire | Risque |
|---|---|---|---|
| **A** | Dans le chat, quand l'agent appelle un nouvel outil interne en lecture seule, `pending_decisions`, offert aux seules conversations `OPERATOR` / `ADMIN` | L'outil (comme `MemoryTools`), un `DecisionPresenter`, la carte de décision | Faible en lecture ; l'agent gagne un outil |
| **B** | Dans la messagerie (Slack, Teams), la carte rendue à partir de la même vue | Un rendu A2UI vers Block Kit / Adaptive Cards | Moyen : deux rendus à tenir alignés, la signature entrante existe déjà |
| **C** | Chez un pair A2A, carte en lecture seule | `pending_decisions` exposé en compétence A2A, avec vue sans boutons | Faible ; utile seulement si un pair orchestre l'astreinte |

## Recommandation : A, en trois étapes

1. **S1 — Lecture.** L'outil interne `pending_decisions` (lecture pure, `service.pending()`), offert
   seulement quand l'appelant a `OPERATOR` ou `ADMIN`. `DecisionPresenter` montre l'action, le processus,
   l'impact, la confiance, les observations avec leur outil, les arguments figés, la simulation et
   l'expiration. Un seul bouton, `refresh`, en lecture.
2. **S2 — Aller trancher.** Un bouton « Examiner dans la Control Center », de navigation et non d'écriture :
   une nouvelle action de la liste blanche (`open_decision`), traitée par la page, qui ouvre la décision
   à son adresse. Rien de nouveau ne décide.
3. **S3 — Trancher depuis la vue (si S1–S2 servent).** `approve` et `reject` ajoutés à la liste blanche,
   mais **pas** par le chemin des actions de relecture (`A2uiActions.invoke`, réservé aux outils en
   lecture seule) : une route dédiée qui résout l'identifiant depuis le registre de la vue, exige la
   confirmation (règle 3), vérifie le rôle et l'état au clic (règles 4 et 6), puis appelle
   `SupervisionService.approve` / `reject`.

S3 ne s'écrit qu'après S1 et S2 en service : si « Examiner dans la Control Center » suffit, l'approbation
reste là où elle est déjà gardée.

## Livré : S1 et S2

- **`pending_decisions`** (`PendingDecisionsTool`) — construit par demande, comme `read_skill`. `AgentService`
  ne l'offre qu'à une conversation libre (sans allowlist) dont les rôles capturés à la frontière
  authentifiée (`KnowledgeAccess`) comptent `OPERATOR` ou `ADMIN`. Sans authentification (cycle interne,
  flux détaché du thread de la requête), il n'est pas offert : le défaut est le refus. Il ne lit que
  `SupervisionService.pending()`, rend au plus 20 décisions avec le compte exact, et ne renvoie pas le
  `context` libre que le modèle avait écrit.
- **`DecisionPresenter`** — une carte par décision : processus, capacité, action, impact, confiance (non
  mesurée si absente, jamais 0 %), expiration, observations avec leur outil (« affirmation, aucun outil
  cité » sinon), arguments figés, simulation. Le plafond `kex.ui.a2ui.max-tables` borne le nombre de cartes.
- **« Examiner dans la Control Center »** — l'action `open_decision`, de la liste `NAVIGATIONS` de
  `a2ui-model.js` : un lien `<a>` vers `/#/decisions?decision=<id>`, dont l'identifiant est résolu dans le
  modèle de la vue et validé (`navigationHref`). Rien ne part au serveur ; la page ouverte relit l'état réel,
  ce qui tient la règle 6.
- **Pas de « Rafraîchir »** : le registre des boutons (`A2uiActions`) ne relance que des outils MCP en
  lecture seule, et `pending_decisions` est un outil interne. Reposer la question, ou la Control Center,
  donne l'état du moment.
- Vers un pair A2A, le lien est retiré avec les autres boutons (`A2ui.withoutActions`).

## Tests attendus

- S1 : l'outil absent d'une conversation `CHAT` ; une observation sans outil marquée ; une décision expirée
  en lecture seule ; la conformité aux catalogues.
- S2 : le bouton de navigation n'envoie aucune requête d'écriture.
- S3 : identifiant jamais pris dans le corps du client ; 403 pour `CHAT` ; 409 relayé ; confirmation
  obligatoire dans la console et l'espace utilisateur ; audit nominatif.
