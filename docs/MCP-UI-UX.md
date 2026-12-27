# UI/UX MCP dans Argos Supervisor

> Fait partie de la [suite Argos](https://devdownin.github.io/Argos/) : [Argos Portal](https://github.com/devdownin/Argos) · [Argos Explorer](https://github.com/devdownin/Kafkaexplorer) · **Argos Supervisor** · [Argos Architect](https://github.com/devdownin/myarchitect) · [Argos RAG](https://github.com/devdownin/SpectraLLM)

Ce document décrit les parcours utilisateur associés à MCP dans le Control Center d'Argos Supervisor. Il complète [MCP.md](MCP.md), qui détaille le protocole, les transports et la configuration technique.

## Objectif

L’interface doit permettre de comprendre MCP sans exiger de connaître immédiatement les transports, les propriétés Spring ou JSON-RPC. Deux usages doivent être distingués dès le premier écran :

1. **Connecter Argos Supervisor à des services MCP** : Argos Supervisor agit comme client MCP et consomme les outils, ressources ou prompts exposés par des serveurs externes.
2. **Connecter des clients à Argos Supervisor** : Argos Supervisor expose son propre serveur MCP à des applications clientes.

Le Control Center présente ces deux directions dans la vue **Flux & intégrations**, onglet **Connexions MCP** (`#/integrations?onglet=mcp`), puis dirige l’utilisateur vers le parcours approprié.

## Connecter Argos Supervisor à des services MCP

L’espace des connexions externes affiche d’abord l’état opérationnel : nombre de connexions, connexions prêtes, connexions à vérifier, fraîcheur du dernier relevé et activité récente.

Une connexion peut être ajoutée, modifiée, désactivée, actualisée, diagnostiquée ou retirée. Le catalogue d’outils est récupéré sans exécuter d’outil.

### Assistant de connexion

L’assistant demande d’abord **où se trouve le serveur** plutôt que d’exposer directement le transport MCP :

| Contexte | Usage | Configuration proposée |
|---|---|---|
| **Sur ce PC** | Serveur local lancé par Argos Supervisor | `stdio` |
| **Réseau privé** | Service sur LAN, VPN ou réseau Docker | Streamable HTTP |
| **Internet** | Service distant | Streamable HTTP, HTTPS et authentification recommandés |

Le transport exact, l’endpoint, les en-têtes HTTP, l’environnement, les commandes locales et les correspondances de capacités restent accessibles dans les paramètres avancés.

Une connexion est testée avant son enregistrement. Le résultat du test doit présenter en priorité : serveur joint ou non, protocole négocié, latence et outils exposés.

## Connecter des clients à Argos Supervisor

La configuration du serveur MCP exposé par Argos Supervisor reste disponible dans **Configuration → Serveur MCP Argos Supervisor**, mais l’espace MCP unifié fournit un accès direct à cette section.

L’utilisateur doit pouvoir vérifier rapidement :

- si le serveur est activé ;
- son état opérationnel ;
- le protocole négocié ;
- le nombre d’outils, ressources, modèles et prompts exposés ;
- les sessions clientes actives ;
- la date du dernier contrôle.

Les détails JSON-RPC et contrats complets restent disponibles dans le catalogue ou le playground, sans encombrer le premier niveau d’information.

## Échelle de risque N0–N3

Un seul référentiel, celui du harnais (`RiskLevel`), pour les outils MCP comme pour les actions à
approuver. Il remplace les anciens niveaux Lecture / Écriture / Administration / Effet à vérifier.

| Niveau | Signification | Comportement UI |
|---|---|---|
| **N0 · Lecture seule** | Lecture seule déclarée ou reconnue | Exécution directe possible |
| **N1 · Faible, réversible** | Déclaré par l’exploitant ; jamais déduit d’une annotation | Confirmation avant appel direct |
| **N2 · Modéré** | Modification possible | Confirmation avant appel direct ; une action N2 n’est jamais exécutée par l’agent seul |
| **N3 · Critique** | Effet destructif, suppression ou changement sensible | Confirmation explicite ; une action N3 n’est jamais exécutée par l’agent, même approuvée |
| **Non classé** | Le serveur ne fournit pas assez d’annotations | Avertissement, aucun niveau prêté |

Pour les actions de supervision, le niveau se déclare par capacité
(`kex.agent.supervision.actions.<CAPACITÉ>.risk`). Il s’affiche dans la file d’approbation, la
fiche d’une décision et la matrice d’autonomie (Agent & MCP), qui en tire l’autonomie effective.
Non déclaré, il se dit « Niveau non déclaré » ; illisible, « Niveau non lu ».

La classification utilise d’abord les annotations MCP du serveur (`readOnlyHint`, `destructiveHint`, `idempotentHint`, etc.). Lorsque ces annotations sont absentes, l’interface utilise des indices prudents fondés sur le nom et la description, sans présenter cette estimation comme une garantie.

Les permissions Argos Supervisor restent l’autorité réelle : une annotation MCP ne contourne ni les règles d’autonomie, ni les permissions, ni les validations humaines.

## Confirmation des mutations

Les appels directs depuis la console ou le playground doivent demander une confirmation lorsque l’outil est classé **N1**, **N2** ou **N3**.

La confirmation indique au minimum :

- l’outil appelé ;
- la connexion concernée ;
- le niveau d’impact ;
- le fait que l’opération peut modifier un système externe.

Une opération classée N3 doit être présentée comme potentiellement destructive lorsqu’elle peut supprimer ou altérer durablement des données.

Le chemin conversationnel reste soumis aux garde-fous ordinaires d'Argos Supervisor : autonomie, capacités, permissions et approbations.

## Fraîcheur et cache

Un catalogue MCP peut rester affiché après un échec d’actualisation. L’interface ne doit jamais le présenter comme fraîchement vérifié.

Elle distingue notamment :

- **Catalogue récupéré il y a …** : dernière récupération réussie ;
- **Catalogue conservé** : données provenant du cache ;
- **Actualisation à vérifier** : une tentative récente a échoué ;
- **Disponibilité non confirmée** : catalogue connu mais connexion courante non validée.

L’âge des informations et leur provenance doivent rester visibles près de la connexion ou du service concerné.

## Diagnostics actionnables

Les erreurs de premier niveau sont formulées comme un problème compréhensible et une action possible, les détails techniques restant disponibles au second niveau.

| Situation | Message utilisateur | Action proposée |
|---|---|---|
| HTTP 401/403 | **Accès refusé** | Vérifier l’authentification ou les permissions |
| HTTP 404 | **Service introuvable** | Actualiser la connexion ou la configuration |
| HTTP 5xx | **Service indisponible** | Réessayer et consulter le diagnostic |
| Erreur réseau | **Connexion impossible** | Vérifier l’adresse, le réseau et l’authentification |
| Catalogue conservé | **Informations potentiellement anciennes** | Actualiser le catalogue |

Les diagnostics techniques peuvent inclure le code HTTP, le transport, la latence, l’historique de santé et les différences entre catalogues, mais ils ne doivent pas être le seul message présenté.

## Catalogue et playground

Le catalogue doit commencer par l’usage métier d’un outil : nom, description, disponibilité et niveau d’impact. Le contrat JSON, l’exemple d’appel et la réponse brute restent disponibles sous forme progressive.

Dans le playground :

1. sélectionner l’opération ;
2. sélectionner la cible ;
3. renseigner les champs dérivés du schéma ;
4. vérifier le niveau d’impact ;
5. confirmer si l’opération écrit ou administre ;
6. exécuter ;
7. consulter d’abord le résultat structuré et textuel, puis le JSON-RPC brut si nécessaire.

## Terminologie UI

La terminologie suivante doit rester stable :

- **Connexion MCP** : configuration permettant à Argos Supervisor de joindre un serveur externe ;
- **Serveur MCP Argos Supervisor** : serveur exposé par Argos Supervisor à des clients externes ;
- **Outil** : action MCP ;
- **Ressource** : donnée adressable par URI ;
- **Prompt** : gabarit MCP fourni par un serveur ;
- **Catalogue** : métadonnées découvertes auprès d’un serveur ;
- **Diagnostic** : état et informations de dépannage d’une connexion.

Éviter d’utiliser indifféremment « service », « serveur » et « intégration » lorsqu’ils décrivent des objets différents.

Termes de la console de supervision :

- **Centre d’opérations** : l’écran d’accueil, lu dans l’ordre synthèse → triage → anticipation ;
  sur 1440 × 900, jusqu’aux risques à venir il se lit sans défiler ;
- **File « Demande une décision »** : une ligne par élément, qui ouvre la fiche. On n’approuve pas
  depuis la ligne : l’appel exact et le niveau de risque se lisent d’abord ;
- **Panneau contextuel** : panneau non modal qui ancre la vue courante (écran · processus · période)
  et n’offre que des gestes de lecture ou de navigation ;
- **Non mesuré** : une valeur que rien n’a relevée — jamais affichée comme `0` ni comme un tiret
  sans explication, toujours avec sa raison.

## Shell de supervision

- La navigation compte trois groupes : **Supervision**, **Analyse & action**, **Système**. La
  conversation reste accessible (groupe Système, panneau contextuel) mais n’est jamais l’accueil.
- Le périmètre affiché est le **locataire** déclaré par `whoami`. Aucun environnement n’est affiché :
  aucune source ne l’expose.
- La période et le processus voyagent dans l’adresse (`periode`, `perimetre`) dès qu’ils diffèrent du
  défaut : un lien partagé rouvre la même vue filtrée.
- L’actualisation automatique se suspend au survol ou au focus d’un tableau, et part éteinte sous
  « mouvement réduit ».

## Flux et services

- Le tiroir d’un topic se lit dans le sens du flux : **producteurs → topic → groupes consommateurs →
  services aval**, puis ce qui n’a pas été observé. Chaque élément porte son origine : *Déclaré*
  (trait pointillé), *Observé*, *Déclaré et observé*. Kafka ne tient aucun registre de producteurs :
  sans déclaration, la console dit « aucun producteur déclaré », jamais « personne ne produit ».
- Les lectures `kex_topic_activity` et `kex_dlq_diagnosis` sont montrées champ par champ, sous le nom
  que l’outil leur donne, avec leur couverture. Un champ nul est « non rendu », une mesure absente
  « non mesuré » : jamais zéro. D’une réponse multi-topics, seule la ligne du topic ouvert est montrée.
- Une file d’erreurs se diagnostique contre un topic source **choisi** : la console ne le déduit pas
  du nom.
- Topologie éteinte (`kex.agent.investigation.enabled=false`) : producteurs, services aval et panneau
  Services le disent, sans requête ; les groupes et leur retard restent lisibles.

## Incidents et investigations

- **Incidents & anomalies** porte deux onglets, *Incidents* et *Alertes* ; `#/alerts` reste une adresse
  servie. Des processus touchés au même cycle forment un **Regroupement corrélé** : une concomitance,
  pas un incident établi ni une cause.
- La fiche d’une investigation montre le **seuil de confiance**, ce qui retient chaque hypothèse sous
  ce seuil et, pour chaque preuve citée, si le harnais l’a **comptée** ou **écartée** et pourquoi
  (aucun appel sous cet identifiant, appel en échec, mesure non faite, document, autre outil, hors
  fenêtre, déjà cité). Ces motifs viennent du serveur (`/ledger`), lus par la même règle que le score.
- **Mémoire liée** : les incidents clos proches, avec ce qui les rapproche. Ils orientent, ne prouvent
  rien et ne comptent pas dans le score.
- **Mémoire opérationnelle** (Connaissance) : « Validé par un opérateur » et « Proposé, non
  validé » ne se mélangent jamais. Validé veut dire approuvé ou confirmé par un humain nommé ;
  un souvenir de `remember_fact` est « écrit par l’agent, jamais revu ». Un validateur que la source
  ne garde pas est dit « non enregistré ». **Incidents similaires** y ouvre la recherche de la
  mémoire épisodique à l’opérateur.

## Lecture métier

La console s'adresse d'abord à qui surveille les processus, pas à qui configure l'agent :

- **L'urgence passe avant la configuration.** Tant qu'une anomalie ou une approbation attend,
  « Premiers pas » se replie sur une ligne (« Afficher les étapes ») au lieu de tenir le haut du
  Centre d'opérations.
- **Une décision se tranche sans JSON.** La liste des décisions ne montre plus les arguments bruts ;
  là où l'on approuve (carte d'approbation, tiroir), ils restent visibles en *Paramètres transmis*,
  clé → valeur : c'est la cible exacte qui atteint l'outil, l'humain doit la voir. La conséquence
  de l'approbation nomme l'action et le processus, sans parler d'outil MCP.
- **Une fonction éteinte se dit en mots d'exploitant** (« Investigations automatiques
  désactivées », « Topologie non déclarée ») ; la propriété à changer reste dans un *Détail
  technique* replié. Le motif d'une lecture indisponible, lui, reste visible : c'est une cause.
- **Un vocabulaire stable.** « Examiner » ouvre un symptôme partout ; « Voir le regroupement » et
  « Tout ce qui est à traiter » nomment ce qu'ils ouvrent. « Relancer la consommation » remplace
  « Redémarrer un consumer », « attention » remplace « warn ».
- **Pas d'impact promis.** Sans décision proposée, l'impact se dit « non estimé », jamais « à
  confirmer ».

## Critères UX de validation

Une évolution MCP UI/UX est considérée acceptable si :

1. la différence entre **Argos Supervisor consomme MCP** et **Argos Supervisor expose MCP** est compréhensible sans lire de documentation technique ;
2. une configuration locale peut être créée sans connaître les noms des transports MCP ;
3. chaque erreur importante propose une action ;
4. l’âge d’un catalogue conservé est visible ;
5. les outils d’écriture et d’administration sont identifiés avant leur exécution ;
6. une mutation directe exige une confirmation ;
7. les contrats JSON et données brutes restent accessibles sans dominer l’interface ;
8. aucune information sensible n’est affichée durablement ;
9. les états ne reposent pas uniquement sur la couleur ;
10. les parcours restent utilisables au clavier et avec les technologies d’assistance.

## Contrôle qualité de la refonte

Douze vues (Centre d'opérations, Incidents, Alertes, Investigations, Prévisions, Applications &
services, Flux & intégrations, Décisions & approbations, Agent & MCP, Audit, Activité, Paramètres)
contrôlées à 1440, 1280 et 1024 px, en thème clair et sombre :

- aucun débordement horizontal, aucune erreur console, titres de vue identiques à la navigation ;
- contraste texte/fond calculé (WCAG AA) sur la vue, la barre, la navigation et le contexte ;
- contexte opérateur conservé d'une vue à l'autre, au rechargement et par lien partagé ; absent des
  vues qu'il ne filtre pas ;
- échec serveur rendu comme une erreur, liste vide comme un état vide, jamais l'un pour l'autre ;
- focus visible à chaque arrêt de tabulation, Échap referme le tiroir et rend le focus au
  déclencheur, palette de commandes au clavier.

Les états non mesurés, la confirmation N1–N3 et le lien de chaque preuve à son appel d'outil sont
couverts par `flux.mjs`, `risk.mjs` et `investigations.mjs`.

## Relation avec la documentation technique

Pour les propriétés Spring, variables d’environnement, transports, politiques de sécurité, persistance chiffrée et APIs REST, voir [MCP.md](MCP.md) et [CONFIGURATION.md](CONFIGURATION.md).
