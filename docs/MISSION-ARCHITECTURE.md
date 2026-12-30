# Mission d'architecture

> Guide d'[Argos Supervisor](../README.fr.md), de la [suite ARGOS](https://devdownin.github.io/Argos/).

L'agent pilote [Argos Architect](https://github.com/devdownin/myarchitect) pour mener un audit et rédiger les dossiers d'un dépôt : lecture du code, relecture des constats, recherche des preuves, récit, puis documents.

## Activer

`KEX_AGENT_ARCHITECT_MISSION_ENABLED=true`, avec la connexion MCP `myarchitec`. Argos Architect doit exposer `start_mission`, `next_mission_step` et `submit_mission_step`.

L'encart « Mission d'architecture » apparaît alors dans `/app` pour les rôles `OPERATOR` et `ADMIN`. Par l'API :

| Route | Effet |
|---|---|
| `POST /api/agent/architect/missions` | Lance ou reprend : `source`, `outputDir`, `ref`, `depth` (`quick`, `standard`, `full`), `budgetUsd` |
| `GET /api/agent/architect/missions` et `/{id}` | Suivi, dans l'espace de l'appelant |
| `POST /api/agent/architect/missions/{id}/stop` | Arrêt après l'étape en cours |

## Propriétés

| Propriété `kex.agent.architect-mission.*` | Défaut | Rôle |
|---|---|---|
| `enabled` | `false` | Ouvre les missions |
| `connection` | `myarchitec` | Connexion MCP d'Argos Architect |
| `task` | `REASONING` | Profil de routage du modèle |
| `max-concurrent` | `2` | Missions simultanées par instance |
| `max-steps` | `600` | Arrêt de sûreté |
| `retry-delay` | `5s` | Attente quand Argos Architect analyse encore |

## Choix

- **La boucle est du code, pas une consigne.** Une étape ne peut être ni sautée ni déclarée faite par le modèle.
- **Le modèle n'a aucun outil.** Il répond à une question à la fois, avec le code qu'Argos Architect lui montre. Ses réponses ne sont écrites qu'après contrôle, et comme propositions.
- **Les risques sont contre-vérifiés par un autre modèle**, pris sur la route de `task` puis sur celle de `CHAT`. Il voit donc le code, lui aussi. Sans autre modèle, ou s'il est en panne, celui qui a lu se relit ; `mission.md` nomme l'auteur de chaque avis.
- **L'accord humain est le lancement**, pour un dépôt, un dossier et un budget donnés. Dans une conversation, ces trois outils doivent rester `governed-only` : la surcouche `compose/kex-myarchitec.yml` d'Argos Architect le fait.
- **Rien n'entre en mémoire long terme** : des extraits de code n'ont pas à ressortir ailleurs.
- **Un coût sans tarif configuré est inconnu, pas nul.** Régler `kex.agent.token-budget.input-token-cost-micros` et `output-token-cost-micros` pour que le budget en dollars arrête la mission ; sinon, la limite de jetons d'Argos Architect joue seule.

## Limites

- La liste des missions vit en mémoire : un redémarrage la vide. L'avancement, lui, est dans le dossier de sortie ; relancer reprend.
- Le verrou « une mission par dossier » vaut pour une instance de l'agent.
- Trois pannes du modèle de suite arrêtent la mission.
