# A2UI — des vues sous les réponses de l'agent

[A2UI](https://a2ui.org/specification/v1.0-a2ui/) 1.0 est le format déclaratif de Google pour qu'un agent
décrive une interface que le client dessine avec ses propres composants : pas de code exécuté, un
catalogue de composants connu des deux côtés. Kex s'en sert pour restituer un résultat d'outil sous la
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

## Phases

| Phase | Contenu | État |
|---|---|---|
| 1 | Présentateur `kex_consumer_lag`, événement SSE `surface`, catalogue Kex, rendu dans la console, `kex.ui.a2ui.enabled` | **Livrée** |
| 2 | Actions en lecture seule (liste blanche : rafraîchir, tracer une clé), `kex_trace_key` en chronologie | À faire |
| 3 | `DataPart` `application/a2ui+json` sur le serveur A2A, déclarée dans l'AgentCard, texte seul pour un client qui ne l'annonce pas | À faire |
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
- **Catalogues** — le catalogue de base pour `Text`, `Row`, `Column`, `Card` ; le catalogue Kex
  (`src/main/resources/a2ui/catalogs/kex/v1/catalog.json`) pour `Title`, `StatusBadge`,
  `MeasuredValue`, `CoverageBanner`, `DataTable`.
- **Console** — `a2ui-model.js` (messages, pointeurs JSON, mesures ; testé sous Node) et
  `a2ui-renderer.js` (DOM, `textContent` seulement). Un composant hors catalogue n'est pas dessiné et
  la vue le dit. Les vues sont gardées dans la transcription locale et rejouées avec elle.

Sous-ensemble délibéré du protocole : liaisons `@path` et gabarits de liste ; ni fonctions (`@call`), ni
actions, ni markdown dans `Text`. Ce qui en sort est refusé avec une erreur nommée.

## Limites connues

- Seul le chat en flux porte les vues ; le chemin bloquant, l'assistant contextuel et l'espace
  utilisateur (qui reçoit l'événement sans le dessiner) suivront.
- Un résultat que le harnais a stocké parce qu'il était trop long n'est plus du JSON : il n'a pas de vue.
- Le catalogue Kex n'est pas publié à son identifiant : la spécification ne l'exige pas, et un client
  tiers n'en a pas besoin avant la phase 3.

## Tests

| Ce qui est vérifié | Où |
|---|---|
| Présentateur : mesures, tri, couverture, plafonds, forme inconnue, conformité aux catalogues | `ConsumerLagPresenterTest` |
| Enveloppe A2UI, bean éteint par défaut | `A2uiSurfaceComposerTest` |
| Vue émise après l'outil, jamais sur un échec, jamais bloquante | `ToolCallRecorderSurfaceTest` |
| Événement SSE `surface` | `AgentControllerTest` |
| Messages, pointeurs, prototype protégé, mesures | `src/test/frontend/a2ui-model.mjs` |
| Rendu réel, tri, rejeu, composant hors catalogue, téléphone | `src/test/browser/a2ui.mjs` |

La vue que dessine le test navigateur est figée dans `src/test/resources/a2ui/kex_consumer_lag.view.json`
et comparée à la sortie du présentateur (`-Da2ui.regenerate=true` la réécrit après un changement voulu).
