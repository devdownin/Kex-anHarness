# Politique de sécurité

## Signaler une faille

**N'ouvrez pas d'issue publique.** Utilisez l'onglet Security du dépôt, « Report a vulnerability »,
qui ouvre un avis privé.

Merci d'inclure la version ou le commit, les étapes de reproduction, et l'impact tel que vous le
voyez. Une réponse est visée sous 7 jours.

## Surface à connaître avant de déployer

Trois points méritent une décision explicite, pas un défaut hérité.

**L'agent est fermé par défaut, gardez-le fermé.** Sans `kex.agent.api-key`, `/api/**` répond `503`.
Chaque clé porte un rôle (`CHAT`, `OPERATOR`, `ADMIN`, `METRICS`, `ALERTS`) et son propre débit ; un
émetteur OIDC peut s'y ajouter. La clé historique `api-key` est `ADMIN` : donner aux personnes des clés
nommées, limitées au rôle utile.

**L'appel direct d'outil n'a pas de modèle dans la boucle.**
`POST /api/agent/mcp/servers/{connection}/tools/{tool}` exécute l'outil demandé. Ce que le serveur
MCP accepte, cet endpoint le fera faire. L'autorisation est entièrement à la charge de l'appelant.

**Les outils MCP s'exécutent avec les droits de leur serveur.** L'agent hérite des garde-fous du
serveur (lecture seule, deny-list, limitation, audit chez Kafka SQL Explorer). Il y ajoute une politique
d'outils : un outil que son serveur déclare destructeur est retiré au modèle tant qu'aucune règle ne le
classe ([docs/TOOL-CONTROLS.md](docs/TOOL-CONTROLS.md)). Mais il croit cette déclaration : un serveur qui
n'annonce rien, ou qui ment, n'est pas filtré. N'en brancher que de confiance.

## Dispositions déjà en place

- Ports liés à la boucle locale par défaut dans les stacks compose.
- Jeton MCP injecté seulement sur le préfixe d'URL déclaré : le secret d'un serveur ne part pas
  vers un autre.
- `/actuator/prometheus` authentifié — il porte le modèle, les jetons consommés et les outils
  appelés. Seul `/actuator/health` est ouvert.
- Plafonds sur la boucle d'outils, la durée d'un échange et le débit des routes de chat.
- Secrets et données personnelles masqués dans les résultats d'outils avant le modèle.
- `Content-Security-Policy` stricte sur la console : ni script en ligne, ni origine tierce.
- Mot de passe PostgreSQL exigé par le profil `shared-memory`, sans valeur par défaut.
- Conteneur exécuté sous l'UID `10001`.
- CodeQL par pull request et chaque semaine, Dependabot sur maven, actions et docker.
