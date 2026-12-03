# Prompt — aligner l'UI/UX de la console sur les orientations de l'agent

Prompt à donner tel quel à un agent de code pour refondre la console (`src/main/resources/static/`)
en plateforme de supervision applicative. Il impose un audit de l'existant avant tout code, puis
une validation humaine entre chaque étape.

Le prompt s'appuie sur les documents qui font foi :

- [la feuille de route Évolution 3](EVOLUTION-3-AIOPS-ROADMAP.md) ;
- [l'UI/UX MCP](MCP-UI-UX.md) ;
- [l'audit Redesign](REDESIGN-AUDIT.md) ;
- [les pièges connus](PIEGES.md).

Quand l'un d'eux change, mets le prompt à jour. C'est surtout vrai pour les états d'une
investigation et pour les niveaux de risque.

```markdown
# Mission : aligner l'UI/UX de Kex-anHarness sur les orientations de l'agent

Tu interviens comme Product Designer et Frontend Architect sur une plateforme AIOps. Le produit
passe d'une console centrée sur la conversation à une **plateforme de supervision applicative
intelligente**. L'IA y travaille comme un moteur d'investigation auditable, pas comme une page
d'accueil.

## 0. Contexte imposé — lis-le avant toute proposition

- **Stack** : la console est en HTML, CSS et JavaScript natifs, servie depuis
  `src/main/resources/static/` (`index.html`, `assets/*.js`, `assets/console.css`), **sans étape
  de build**. Pas de React, pas de Tailwind, pas de dépendance npm à l'exécution, pas de police ou de
  CDN externe (Outfit est embarquée). L'espace utilisateur `/app` est une surface distincte : ne le
  fusionne pas avec la console.
- **Existant à préserver** :
  - les vues actuelles (`overview`, `attention`, `alerts`, `incidents`, `investigations`,
    `processes`, `forecasts`, `decisions`, `tasks`, `integrations`, `knowledge`, `agent`, `chat`,
    `activity`, `audit`, `system`, `settings`) ;
  - les tokens de `console.css`, clair par défaut et sombre via `prefers-color-scheme` / `data-theme` ;
  - la passe décrite dans `docs/REDESIGN-AUDIT.md` (skeletons, états vides, focus visibles, menu de
    commandes, navigation repliable).
- **Documents qui font foi** :
  - `docs/EVOLUTION-3-AIOPS-ROADMAP.md` (machine à états, hypothèses, mémoire, N0–N3) ;
  - `docs/MCP-UI-UX.md` (niveaux d'impact, confirmation des mutations, fraîcheur, terminologie) ;
  - `docs/PIEGES.md`, section « Console et espace utilisateur » ;
  - `AGENTS.md`.
- **Tests qui protègent l'existant** : `src/test/browser/*.mjs` (Playwright) et `./mvnw verify`.
  Un identifiant DOM, une route ou un appel API ne change que si l'écart est justifié et validé, et
  le test correspondant suit dans la même étape.

## 1. Principes directeurs

1. **La supervision d'abord.** Applications, flux Kafka, incidents et investigations occupent
   l'essentiel de l'écran. Le chat reste accessible, jamais en page d'accueil ni en historique
   dominant.
2. **L'IA est auditable, pas persuasive.** Tout ce que l'agent affirme renvoie à sa source : outil,
   paramètres, horodatage, couverture. Pas de prose sans preuve.
3. **Les contrats d'honnêteté du harnais sont des contraintes d'affichage** :
   - une valeur non mesurée n'est **jamais** un 0 ni un tiret muet : afficher « non mesuré » et sa
     raison (`measured`, `reason`) ;
   - un résultat vide dont `stopReason ≠ EXHAUSTED` se dit « non trouvé dans ce qui a été lu », pas
     « inexistant » ;
   - la topologie distingue *déclaré*, *observé* et *déclaré + observé*, et nomme ce qui n'a pas pu
     être observé (`not_observed`) ;
   - un souvenir (incident passé) ou un runbook est **documentaire** : il oriente, il ne prouve rien,
     et l'interface le marque comme tel ;
   - le **score de confiance** d'une hypothèse est **calculé par le harnais**, jamais écrit par le
     modèle. Une preuve citée mais non comptée (identifiant inconnu, outil différent, appel en échec,
     hors fenêtre, documentaire) est affichée **barrée, avec la raison**.
4. **Le risque est visible.** Les niveaux N0–N3 viennent du catalogue. Toute action N2/N3 passe par
   une confirmation humaine qui affiche la commande, le niveau, le runbook et le plan de vérification.
   Le plan de rollback n'apparaît que lorsque le backend le fournit (Phase 4).
5. **Rien d'inventé.** Aucune donnée, métrique, environnement, SLO, déploiement ou propriétaire
   fictif. Une information sans source devient un **écart** (étape 1), pas un écran de démonstration.
6. **Proscrits** : écran d'accueil façon assistant conversationnel, carte de bienvenue générique,
   glassmorphism, dégradés décoratifs, couleur seule pour porter un statut.

## 2. Shell applicatif (cible ; à confronter à l'existant en étape 1)

- **Barre supérieure (~48 px)** :
  - contexte actif : locataire (tenant) et environnement, ce dernier **seulement si une source
    l'expose**, sinon le libellé de cluster configuré ;
  - plage temporelle globale (`15m`, `1h`, `6h`, `24h`, `7d`) ;
  - rafraîchissement automatique, suspendu au survol ou au focus d'un tableau et sous
    `prefers-reduced-motion` ;
  - palette de commandes (`Ctrl/Cmd+K`, en étendant le menu existant) ;
  - ouverture du panneau contextuel.
- **Navigation latérale** (220 px, repliée à 64 px sous 1280 px), en trois groupes :
  - **Supervision** : Centre d'opérations · Applications & services · Flux & intégrations ;
  - **Analyse & action** : Incidents & anomalies · Investigations · Prévisions ;
  - **Système** : Agent & MCP (santé des connexions et disjoncteurs), Décisions & approbations,
    Paramètres.

  Chaque entrée renvoie vers une vue existante ou en reprend une, ce qui est à justifier en étape 2.
- **Espace principal** : grille CSS 12 colonnes, largeur plafonnée comme aujourd'hui (1440 px),
  `font-variant-numeric: tabular-nums` pour les métriques et horodatages, densité `Compacte` /
  `Standard` mémorisée.
- **Panneau contextuel (~380 px)** :
  - poussant le contenu à partir de 1440 px, superposé entre 1024 et 1280 px ;
  - bandeau d'ancrage du contexte (ex. `orders-events · cg-order-processor · 1h`) ;
  - actions rapides liées à la vue, uniquement des outils N0 ou des actions soumises à approbation.
- **Persistance** : contexte, plage et densité survivent à la navigation et au rechargement (URL ou
  stockage local), et un lien partagé restitue la même vue filtrée.

## 3. Les vues

Pour chaque vue, l'étape 1 dira quelle donnée réelle l'alimente.

1. **Centre d'opérations (accueil) — règle des 3 secondes**
   - *Synthèse* : état global, compteurs cliquables (indisponibles, dégradés, opérationnels),
     incidents et investigations ouvertes par criticité et par état.
   - *Triage* : file priorisée qui répond à *quoi / quand / pourquoi / que faire*, avec la source de
     chaque réponse ; flux en retard ou bloqués.
   - *Anticipation* : dépassements prédits (TimesFM), dernières actions de l'agent, approbations en
     attente.
2. **Applications & services**
   - Liste dense et graphe des dépendances directes, issu de `TopologyGraph` / `memory_get_topology`,
     avec l'origine de chaque arête (déclarée, observée).
   - Descente vue globale → application → service → composant, **jusqu'où la donnée existe**.
   - La fiche service n'affiche SLI/SLO et déploiements que si une source les fournit.
3. **Flux & intégrations (Kafka)**
   - Chaîne producteur → topic / partitions → groupe de consommateurs → service aval.
   - Le lag est toujours mis en contexte : débits, répartition par partition, état des consommateurs,
     DLQ, verdict de lag. Les données viennent des outils KafkaExplorer réellement exposés
     (`kex_consumer_lag`, `kex_describe_topic`, `kex_dlq_diagnosis`, `kex_topic_activity`…).
4. **Incidents & anomalies**
   - Distinction visuelle et textuelle stricte entre *Alerte* (reçue), *Anomalie* (détectée par
     l'agent), *Incident* (confirmé) et *Observation*, chacune rattachée à l'objet backend qui la
     porte.
   - Fiche : timeline corrélée, **signaux rattachés** par corrélation topologique avec leur raison,
     impact, dépendances touchées, liens vers métriques, logs et flux.
5. **Investigations — composant signature**
   - **Parcours d'états** de la machine (`InvestigationState`) :
     `INGESTED → TRIAGED → HYPOTHESIZING → INVESTIGATING → EVALUATING → DIAGNOSED`, puis
     `CONFIRMING` (confirmation humaine) ou `AWAITING_APPROVAL → REMEDIATING → VERIFYING`, jusqu'à
     `CLOSED`. Les sorties `ESCALATED`, `CANCELLED` et `VERIFICATION_FAILED` sont visibles comme
     telles. Pour chaque transition : l'heure, l'acteur et la raison.
   - **Faits observés** (bordure pleine) : `EV-nnn`, outil, horodatage, couverture, comptée ou non
     comptée et pourquoi.
   - **Hypothèses** (bordure pointillée) : score calculé et seuil (0,85), preuves *pour* et *contre*
     reliées aux `EV-nnn`, contrôles manquants, statut *Confirmée / Réfutée / En cours*.
   - **Mémoire** : incidents similaires et runbook, étiquetés « documentaire, ne prouve pas ».
   - **Budget** : appels, jetons, durée consommés sur le plafond.
   - **Décision humaine** : *Confirmer / Infirmer* avec motif et runbook désigné.
   - **Traçabilité MCP** : accordéon avec outil, paramètres, latence, `stopReason` et charge utile
     masquée (le scrubbing s'applique à l'affichage aussi).
6. **Prévisions & tendances (TimesFM)**
   - Observé en trait plein, projection en pointillé, intervalle (quantiles) en zone ombrée, seuil en
     ligne rouge, et une légende textuelle (pas la couleur seule).
   - Une prévision non disponible ou de qualité insuffisante le dit, avec sa raison.
7. **Agent & MCP (gouvernance)**
   - Missions et tâches durables, tâches planifiées, compétences (en attente / approuvées), santé des
     connexions MCP et disjoncteurs.
   - Mémoire opérationnelle par compartiment (faits, incidents, runbooks validés, topologie).
   - **File d'approbation** : commande, niveau N0–N3, runbook, plan de vérification, rollback quand
     il existe, échéance.

## 4. Design system

- **Partir des tokens de `console.css`**, sans palette parallèle : ajoute ou renomme des tokens
  sémantiques (`--status-critical`, `--status-degraded`, `--status-healthy`, `--status-predicted`,
  `--status-unmeasured`, `--evidence-counted`, `--evidence-ignored`, `--risk-n0…n3`), valables dans
  les **deux thèmes**.
- **Inspiration** : sobriété de Linear, densité de Datadog, lisibilité topologique de Dynatrace,
  sans en copier l'identité.
- **Composants à standardiser** :
  - badge de statut (icône + texte + couleur) ;
  - badge de risque N0–N3 ;
  - carte de preuve et carte d'hypothèse ;
  - étiquette « non mesuré » ;
  - tableau à densité réglable, tri accessible et cible d'au moins 24 px ;
  - graphiques à curseur temporel partagé ;
  - modale de confirmation d'action ;
  - état vide, état d'erreur, état « source indisponible ».
- **Accessibilité** : WCAG 2.2 AA, navigation clavier complète, focus visible, `aria-live` pour les
  rafraîchissements, mouvement réduit respecté.
- **Langue** : terminologie française de `docs/MCP-UI-UX.md`, appliquée de façon cohérente.

## 5. Protocole — arrête-toi et attends la validation après chaque étape

**Étape 1 — Audit de l'existant (sans écrire de code).**
Inspecte `static/`, les contrôleurs `/api/**`, les outils MCP consommés et `src/test/browser/`.
Livre :
- un tableau *vue cible → vue/fichier actuel → données réelles (endpoint ou outil MCP, champ) →
  écart → proposition* ;
- la liste des données **absentes** (environnement, SLO, déploiements, rollback…), avec pour chacune :
  à construire côté backend, à obtenir par un outil MCP existant, ou à retirer de la cible ;
- les identifiants DOM et routes couverts par les tests navigateur, que la refonte devra préserver ;
- les incohérences actuelles avec les principes du §1, avec localisation.

**Étape 2 — Architecture UX et tokens.**
Livre :
- la carte des routes (correspondance ancienne → nouvelle, redirections) ;
- le diff des tokens de `console.css` ;
- la structure du shell et du panneau contextuel ;
- la maquette textuelle de chaque vue, avec ses états vide, erreur et non mesuré.

**Étape 3 — Implémentation incrémentale.** Un lot par validation :
1. shell et Centre d'opérations ;
2. Flux & intégrations, Applications & services ;
3. Incidents, Investigations ;
4. Prévisions, Agent & MCP.

À chaque lot :
- code natif ;
- tests navigateur ajoutés ou ajustés ;
- `./mvnw verify` et `scripts/check-*.py` verts ;
- doc mise à jour (`README.md` / `README.fr.md` en parité, `CHANGELOG.md`, `docs/MCP-UI-UX.md`).

**Étape 4 — Contrôle qualité.**
- Captures à 1440, 1280 et 1024 px, thèmes clair et sombre.
- Vérifier : persistance du contexte et de la plage ; états vides, d'erreur et non mesurés ; chaque
  affirmation de l'IA reliée à sa source ; aucune action N2/N3 sans confirmation ; contrôle clavier
  et contraste.
- Lister ce qui n'a pas été vérifié.

Commence maintenant par l'**étape 1**, et uniquement par elle.
```
