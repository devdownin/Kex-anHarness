# Architecture

> Guide d'[Argos Supervisor](../README.fr.md), de la [suite ARGOS](https://devdownin.github.io/Argos/).

Ce document explique **comment l'agent est construit et pourquoi**. Les décisions y sont données
avec la raison qui les a produites — souvent un comportement observé, pas une préférence.

La vue de référence de l'architecture actuelle — paquets, routes, sécurité, persistance, flux —
est dans [`ARCHITECTURE-LOGICIELLE.md`](ARCHITECTURE-LOGICIELLE.md). « Les pièces » ci-dessous en
est une vue réduite, centrée sur le chemin d'une requête.

## Les pièces

```mermaid
flowchart TB
    subgraph web["web/"]
        AC[AgentController]
        SEC[SecurityConfig<br/>ApiKeyAuthFilter]
    end
    subgraph agent["agent/"]
        AS[AgentService]
    end
    subgraph mcp["mcp/"]
        CAT[McpToolCatalog]
    end
    subgraph config["config/"]
        CFG[AgentConfig]
        BT[McpBearerTokenCustomizer]
    end
    SEC --> AC
    AC --> AS
    AC --> CAT
    AS --> CC[ChatClient]
    CFG -.construit.-> CC
    CFG -.construit.-> CAT
    CC --> TCB[ToolCallbackProvider<br/>Spring AI]
    TCB --> CLIENTS[McpSyncClient]
    CAT --> CLIENTS
    BT -.en-tête Bearer.-> CLIENTS
```

| Classe | Rôle |
|---|---|
| `AgentController` | Les 10 routes REST et la traduction des erreurs MCP en codes HTTP |
| `AgentService` | Conversation : identifiant, mémoire, appel bloquant ou flux |
| `McpToolCatalog` | Introspection et invocation directe des serveurs MCP, disjoncteur par connexion, métriques par outil |
| `McpHealthCheckScheduler` | Retente périodiquement l'initialisation des clients MCP encore muets |
| `AgentConfig` | Construit le `ChatClient`, la mémoire, le catalogue |
| `McpBearerTokenCustomizer` | Injecte `Authorization: Bearer` sur les transports MCP HTTP, avertit sur une entrée mal renseignée |
| `SecurityConfig` + `ApiKeyAuthFilter` | Bearer statique sur `/api/**` |
| `SupervisionService` | Le cycle : observer, analyser, décider, agir ; la politique et l'audit |
| `SupervisionController` | Le Control Center côté API : vue d'ensemble, décisions, politique, audit |
| `CycleAnalysis` | Le schéma imposé au modèle et la lecture défensive de ce qu'il rend |
| `KafkaViewService` | Vue technique du cluster : traduit les outils MCP, ne recalcule aucune sémantique Kafka |
| `static/` | La Control Center : console d'exploitation servie par l'agent, sans étape de build |

## Le cycle d'une requête

```mermaid
sequenceDiagram
    participant C as Client
    participant A as AgentController
    participant S as AgentService
    participant CC as ChatClient
    participant M as Claude
    participant X as Serveur MCP

    C->>A: POST /api/agent/chat (Bearer)
    A->>S: ask(conversationId, message)
    S->>CC: prompt().user(...).advisors(conversationId)
    CC->>CC: MessageChatMemoryAdvisor charge l'historique
    CC->>X: tools/list (mis en cache, vidé sur tools/list_changed)
    CC->>M: messages + définitions d'outils
    M-->>CC: tool_use kex_list_topics
    CC->>X: tools/call
    X-->>CC: résultat
    CC->>M: résultat de l'outil
    M-->>CC: réponse finale
    CC-->>S: contenu
    S-->>A: AgentAnswer
    A-->>C: 200
```

La boucle outil ↔ modèle est tenue par Spring AI, pas par ce code. Ce qui est à nous : le choix des
outils exposés, la mémoire, les plafonds, et la traduction des erreurs.

## Décisions

### Initialisation paresseuse des clients MCP

`spring.ai.mcp.client.initialized: false`.

En initialisation hâtive (le défaut), l'autoconfiguration appelle `initialize()` sur chaque client
pendant le refresh du contexte. Constaté en démarrant le JAR avec l'Explorer éteint :

```
Failed to instantiate [java.util.List]: Factory method 'mcpSyncClients' threw exception
with message: Client failed to initialize by explicit API call
```

L'agent ne démarrait pas parce qu'un service tiers était éteint. En paresseux, il démarre, et
`McpToolCatalog` retente l'initialisation à chaque accès — un serveur qui arrive en retard est
rattrapé sans redémarrage. C'est aussi ce qui permet au service `agent` de docker compose de ne pas
attendre la sonde de santé de l'Explorer.

### Un serveur revenu se rattrape sans attendre un appel

`McpToolCatalog.initializePending()` ne joue que quand quelqu'un regarde (`servers()`, `call(...)`).
`McpHealthCheckScheduler` (`kex.mcp.health-check`, actif par défaut) le rejoue périodiquement, sans
verrou : contrairement au cycle de supervision, retenter l'initialisation de ses propres clients
n'est pas une action partagée qu'une seconde réplique dupliquerait. `kex.mcp.server.up` (une jauge
par connexion, 1 initialisé / 0 sinon) rend l'état observable sans attendre le prochain relevé de
`GET /api/agent/mcp/servers`.

### Les serveurs sont adressés par clé de connexion

`/api/agent/mcp/servers/{connection}/...` prend la clé de configuration
(`…connections.<clé>`), pas le nom que le serveur annonce.

La raison est directe : le nom annoncé n'existe qu'après le handshake. Avec l'initialisation
paresseuse, adresser par nom annoncé rendrait un serveur non initialisé **inadressable**, donc
impossible à réveiller. La clé de connexion, elle, est connue dès le démarrage.

`GET /api/agent/mcp/servers` renvoie les deux : `connection` (la clé, celle qui adresse) et
`serverName` (ce que le serveur dit être, `null` tant qu'il n'a pas répondu).

### Le bearer MCP est filtré par préfixe d'URL

Le transport streamable-HTTP de Spring AI n'a pas de propriété d'en-tête. Le point d'extension est
`McpSyncHttpClientRequestCustomizer` — mais un tel bean s'applique à **toutes** les connexions HTTP
MCP. Tel quel, le jeton de l'Explorer partirait aussi vers n'importe quel autre serveur MCP
configuré.

D'où `kex.mcp.bearer-tokens[]`, une liste de couples `url-prefix` / `token` : le customizer ne pose
l'en-tête que sur les requêtes dont l'URI commence par le préfixe déclaré. Un préfixe sans jeton
reste filtré en silence — c'est la forme même d'un serveur MCP par défaut qui ne demande aucune
authentification, celui d'Argos Explorer dans `application.yml`. Un jeton déclaré sans préfixe, à
l'inverse, ne s'appliquera jamais à aucune requête ; un avertissement au démarrage le rapproche
désormais du 401 qu'il cause côté serveur MCP, plutôt que de laisser les deux se découvrir
séparément.

### Un disjoncteur par connexion, pour l'appel direct comme pour le modèle

`McpToolCatalog` isolait un seul disjoncteur (`mcp-tool`) pour toutes les connexions : un serveur MCP
en panne ouvrait un disjoncteur que les appels vers un autre serveur, sain, traversaient aussi. Il en
crée désormais un par connexion (`mcp-tool-<connexion>`), enregistré dès la construction pour
apparaître dans `/actuator/prometheus` et `GET /api/agent/mcp/servers` (`circuitBreakerState`) même
sans trafic.

Cette isolation a d'abord ne couvert que l'appel direct (`POST /mcp/servers/{connection}/tools/{tool}`).
Le chemin piloté par le modèle restait sur un disjoncteur partagé `mcp-tool` : Spring AI construit son
propre callback (`SyncMcpToolCallback`) à partir du `McpSyncClient`, sans exposer publiquement la
connexion dont il vient, et on en avait conclu que rien ne permettait de router vers le bon
disjoncteur. C'était faux : le **générateur de noms d'outils** (`McpToolNamePrefixGenerator`) reçoit,
lui, la connexion — le client MCP s'annonce `<nom du client> - <clé de connexion>` — au moment où il
baptise chaque outil.

`ConnectionTrackingToolNames` remplace le générateur par défaut (l'autoconfiguration de Spring AI
s'efface devant un bean de ce type), nomme à l'identique — pas une lettre de changée, les règles
d'outils, les listes autorisées des tâches et les compétences s'y réfèrent — et retient
`nom d'outil → connexion`. `AgentToolRegistry` choisit alors, par outil, le disjoncteur
`mcp-tool-<connexion>` : le même que l'appel direct, donc un seul état à ouvrir par serveur. Un outil
dont la connexion est inconnue retombe sur le disjoncteur commun `mcp-tool`, jamais sans protection.
Un outil des serveurs déclarés à chaud (`DynamicMcpToolCallbackProvider`) passe déjà par le catalogue :
il n'a plus de second disjoncteur par-dessus, qui comptait chaque échec deux fois sur le même état.

### Coût et schéma des outils, exposés à la console

`McpToolInfo.inputSchema` recopie le schéma JSON déclaré par le serveur (`McpSchema.Tool.inputSchema`)
: la console l'affiche avant l'invocation directe d'un outil, pour remplacer deviner les arguments
par les lire. `McpToolCatalog.metrics()` (`GET /api/agent/mcp/metrics`) agrège le compteur
`kex.mcp.tool.call` par connexion et par outil — nombre d'appels et durée moyenne, toutes issues
confondues — pour la même vue, sans passer par Prometheus.

### Plafond de la boucle d'outils

```yaml
spring.ai.tools.limits.max-total-tool-calls: 20
spring.ai.tools.limits.on-limit-exceeded: return_error_response
```

Sans plafond, un modèle qui s'entête sur un outil tourne jusqu'au timeout HTTP, à vos frais.
`RETURN_ERROR_RESPONSE` plutôt que `THROW` : le modèle reçoit l'erreur et conclut, là où l'exception
rendrait une 500 sans réponse à l'appelant.

### Deux fournisseurs de modèle, un seul activé

Le classpath porte les starters Anthropic et OpenAI ; `spring.ai.model.chat` — réglé par
`KEX_AGENT_LLM_PROVIDER` — désigne celui qui s'active. OpenRouter parle l'API d'OpenAI, c'est donc
le client OpenAI pointé sur `https://openrouter.ai/api/v1`, sans une ligne de code applicatif :
`AgentConfig` reçoit un `ChatClient.Builder` et ne sait pas d'où il vient.

Cette propriété n'est pas cosmétique. Chaque autoconfiguration de modèle de Spring AI s'active en
l'absence de propriété (`matchIfMissing`) : sans elle, les deux déclarent leur `ChatModel` et le
contexte échoue au démarrage sur un bean ambigu. Même raison pour les modalités que le starter
OpenAI apporte en prime — embeddings, images, modération, audio — toutes à `none` : elles
exigeraient une clé, et un `EmbeddingModel` apparu sans qu'on le demande satisferait en silence la
base de connaissance, qui doit rester un choix explicite. `LlmProviderTest` verrouille les deux
comportements plutôt que la documentation seule.

Ce que la bascule coûte est dit dans [CONFIGURATION.md](CONFIGURATION.md#choisir-le-fournisseur-de-modèle) :
une passerelle hébergée voit passer les prompts et les résultats d'outils, l'appel d'outils — dont
cet agent ne peut pas se passer — dépend du modèle choisi, et la sortie structurée du cycle de
supervision aussi.

`LlmViewService` lit cette configuration dans l'`Environment` résolu, et sert à la fois
`GET /api/agent/llm` — l'écran Configuration de la console — et l'avertissement de démarrage. Une
seule lecture pour les deux : séparées, elles finiraient par diverger, et un écran qui contredit
les logs fait douter des deux. Rien n'en sort qui ressemble à un secret : la clé n'apparaît que
par sa présence, et la base d'URL est reconstruite sans ses identifiants ni sa chaîne de requête,
parce qu'un `https://jeton@passerelle/` recopié tel quel finirait dans une capture d'écran.

Le fournisseur retenu sans clé ne fait pas échouer le démarrage : `LlmProviderCheck` le signale et
laisse l'application monter. Même posture que `kex.agent.api-key` — `/actuator/health`, la console
et l'introspection MCP doivent rester joignables, puisque c'est là qu'on ira regarder pourquoi rien
ne répond.

Le défaut d'`OPENROUTER_MODEL` est `openai/gpt-oss-120b:free`, pas un modèle payant pris comme
exemple : appel d'outils natif et sortie structurée avec application du schéma, vérifiés avant de
le retenir plutôt que supposés — un tiers gratuit qui accepte `tools` sans imposer le schéma
rendrait un cycle en échec silencieux, pas une analyse fausse mais une régression qu'on ne verrait
pas venir. Le tiers gratuit limite en requêtes (20/min, 200/jour), pas en jetons ; un cycle qui
creuse plusieurs topics peut à lui seul approcher le plafond par minute, puisque
`spring.ai.tools.limits.max-total-tool-calls` autorise vingt allers-retours outil dans un seul
échange.

### Outils, prompt système et historique sont mis en cache côté Anthropic

`spring.ai.anthropic.chat.options.cache-options.strategy: CONVERSATION_HISTORY`, avec
`multi-block-system-caching: true`. Une boucle d'outils peut compter vingt tours dans un même
échange, et chacun renvoie au modèle tout ce qui précède, résultats d'outils compris : sans point de
cache sur l'historique (ce que `SYSTEM_AND_TOOLS` ne posait pas), chaque tour le refacturait au plein
tarif.

Le préfixe mis en cache suit l'ordre outils → système → messages : tout ce qui change en tête
invalide ce qui suit. D'où trois règles.

- **Le prompt système part en deux blocs** (`AgentService.request`). Le premier ne dépend que de
  l'installation (gouvernance, playbook Autoroutes déterminé par les outils présents) ; le second
  porte ce que la demande déclenche (playbook Kafka, compétences, charte, références). Le point de
  cache se pose sur le premier. En un seul bloc, une compétence déclenchée par un mot du message
  changeait le prompt entier, et l'historique qui le suit ne se relisait plus jamais depuis le cache.
- **Les définitions d'outils gardent un ordre fixe.** La sélection d'outils
  (`kex.agent.tools.selection-enabled`) trie le jeu retenu par nom ; le score choisit, il n'ordonne
  pas. Elle reste éteinte par défaut : un jeu qui change d'un message à l'autre invalide tout le
  préfixe, historique compris, et coûte alors plus en écritures de cache qu'il n'économise en
  définitions. À n'allumer que là où le catalogue dépasse ce que le modèle lit utilement.
- **`tools/list` n'est pas rejoué à chaque requête.** Les connexions déclarées au démarrage passent
  par le cache de `SyncMcpToolCallbackProvider`, vidé sur `notifications/tools/list_changed` ; les
  connexions ajoutées à chaud par `McpToolCatalog.dynamicServers`, avec un TTL de 30 s, vidé aussi
  au rafraîchissement, au changement de client et sur la même notification.

Spring AI porte cette configuration nativement (`AnthropicCacheOptions`, vérifié dans
`spring-ai-anthropic` 2.0.2) ; `LlmProviderTest` verrouille que les propriétés se lient — un préfixe
mal orthographié se lierait sans erreur et laisserait simplement le cache inactif. En dessous du seuil
minimal côté Anthropic, la pose d'un point de cache est ignorée sans erreur. Une route `kex.models`
vers Anthropic reçoit le même cache (`LlmRoutingConfig.anthropicOptions`).

Spécifique à Anthropic : OpenRouter n'a pas cette option ici, la mise en cache y dépend de la
passerelle et du modèle choisis, pas d'une propriété de ce projet.

### L'état de l'agent n'est pas celui du dernier cycle

La pastille en tête d'écran répondait à « le dernier cycle s'est-il bien passé ? », pas à « cet
agent peut-il faire son travail ? ». Une instance sans clé de modèle affichait donc `OPERATIONAL`,
au-dessus d'un bandeau disant « Aucune analyse exécutée » : les deux moitiés de l'écran se
contredisaient, et c'est la verte qu'on croit.

`SupervisionService` consulte maintenant `ModelAvailability`, une interface d'une méthode que
`LlmViewService` implémente — la supervision n'a que faire du modèle retenu ni de sa température.
L'ordre des règles dit ce qui prime : pause, analyse en cours, échec constaté, clé manquante,
jamais analysé, données périmées, processus inconnus. L'échec passe avant l'absence de clé parce
que c'est un fait, là où la clé n'est qu'une cause probable — et l'écran Configuration la nomme.

`AgentState.UNKNOWN` est distinct de `DEGRADED` : rien n'a été mesuré, ce qui n'affirme ni que tout
va bien, ni que quelque chose va mal. `AgentStatus.stateReason` porte le motif, faute de quoi un
« DÉGRADÉ » envoie chercher la cause dans les journaux alors qu'elle est connue au moment du calcul.

L'absence n'est retenue que lorsqu'elle est **établie** : un fournisseur dont la configuration
n'est pas lue ici ne dégrade rien. Dégrader sur une ignorance rendrait l'indicateur faux dans
l'autre sens.

`stateReason` ne porte plus le détail brut d'un cycle en échec. `last.failure()` est le message
de l'exception qui a interrompu le cycle — pour un fournisseur qui refuse la clé, souvent le corps
JSON de sa propre réponse d'erreur — et ce texte se retrouvait tel quel dans le bandeau affiché en
tête de chaque écran, y compris ceux qui n'ont rien de technique. Le déroulé du cycle et l'audit
portent déjà ce même message (`CycleEvent` et `record(...)` le reçoivent l'un comme l'autre) ; le
bandeau se contente d'une phrase constante disant où le trouver.

### La console est vérifiée au navigateur, en CI

La suite Java sert les fichiers de la console et vérifie que les chemins d'API qu'ils citent
existent ; elle n'exécute pas une ligne de JavaScript. Les défauts d'interface corrigés jusqu'ici
ont tous été trouvés à la main — donc une fois, sans garantie de non-retour.

`src/test/browser/console.mjs` les rejoue dans Chromium : rechargement de l'écran après saisie du
jeton, pastille qui ne ment pas sur un agent qui n'a rien analysé, tri numérique avec les valeurs
absentes en bas, support d'outils non annoncé distinct d'absent, panneau qui retient le focus,
bouton Retour qui le referme, panneau rouvert depuis son adresse, filtre qui survit au
rechargement, bandeau hors ligne, tableau compact qui signale qu'il défile, arguments hors schéma
refusés sans appel réseau, export CSV qui déclenche un téléchargement, sélection groupée qui
approuve chaque décision cochée, tendance tracée dès deux cycles connus, diff avant/après sur une
mise à jour de politique, reprise d'une conversation depuis l'historique local, un incident corrélé
affiché en bannière, une fenêtre de maintenance déclarée puis proposée à la levée, un exemple
pré-rempli pour un outil à paramètres contre un objet vide pour un outil qui n'en attend aucun, un
résultat d'appel d'outil qui survit au sondage de fond tant que son panneau reste ouvert et reprend
dès qu'on le referme, et aucune erreur de script sur le parcours.

Playwright n'est pas une dépendance du projet : le job de CI l'installe hors de l'arborescence et
son chemin arrive par `PLAYWRIGHT_MODULE`. Un `package.json` à la racine ferait vivre une seconde
chaîne de construction pour un seul fichier. Le script démarre lui-même une passerelle factice
réduite à `/models` : la CI ne sort jamais vers un tiers.

Ce script a payé le jour où il a été écrit : il a attrapé un panneau — celui du catalogue — ouvert
hors du registre d'adresses, que le bouton Retour ne refermait donc pas.

### Mémoire : en mémoire par défaut, partagée sur demande

`MessageWindowChatMemory` sur `InMemoryChatMemoryRepository`. Deux instances derrière un load
balancer ne verraient pas les mêmes conversations.

Le profil `shared-memory` bascule sur PostgreSQL. Il ne pouvait pas être le défaut : le simple fait
d'avoir le starter JDBC sur le classpath fait échouer le démarrage sans base
(`Failed to determine a suitable driver class`). Les autoconfigurations JDBC sont donc exclues dans
`application.yml`, et le profil **annule** cette liste — une liste de propriétés n'est pas fusionnée
entre sources, la source la plus prioritaire gagne en entier.

### Ce que l'agent retient hors base a besoin d'un volume

Souvenirs long terme, compétences approuvées par un humain, charte et connexions MCP chiffrées
vivent dans des fichiers tant que `shared-memory` n'est pas actif. Ils vivaient donc dans la couche
d'écriture du conteneur, qui part avec lui : un `docker compose up --force-recreate` les emportait,
sans que rien ne le dise — l'agent redémarrait très bien, simplement amnésique, et une compétence
qu'un administrateur avait pris le temps d'approuver n'existait plus.

Le chemin est posé explicitement (`KEX_AGENT_MEMORY_STORAGE_DIRECTORY`,
`KEX_MCP_RUNTIME_STORAGE_PATH`) plutôt que laissé à `user.home` : l'uid `10001` n'a pas d'entrée
dans `/etc/passwd`, `getpwuid` n'a donc rien à rendre, et la valeur de repli dépend de la JVM. Un
chemin absolu ne dépend d'aucune des deux. `VOLUME /var/lib/kex` empêche l'écriture dans la couche
du conteneur ; `docker-compose.yml` monte un volume nommé par-dessus, qui reste préférable.

`DurableStorageLayoutTest` lit le `Dockerfile` et vérifie que les noms déclarés alimentent bien les
propriétés que le code lit, en passant par la traduction réelle de Spring
(`SystemEnvironmentPropertySource`) plutôt qu'une règle réécrite : une faute de frappe dans un
`ENV` ne fait rien échouer au démarrage, elle rend seulement l'agent amnésique.

### Mémoire long-terme : un outil que le modèle choisit d'appeler, jamais une capture automatique

`MessageWindowChatMemory` oublie par troncature : passé `max-history-messages`, un fait dit plus tôt
sort de la fenêtre sans qu'aucune conversation future ne puisse le retrouver. `remember_fact` et
`recall_facts` (`com.kex.agent.memory`) comblent ce manque, mais pas en élargissant la fenêtre — la
panne la plus citée sur la mémoire des agents est l'absence de garde d'écriture : sans elle, chaque
observation devient permanente et la relecture finit par ne renvoyer que du bruit.

La garde tient à deux niveaux. Le modèle décide *quoi* écrire — le prompt système lui dit de ne
retenir qu'un fait opérationnel durable, jamais un détail propre à l'échange en cours ni une
information déjà disponible ailleurs. `MemoryService` décide *combien* en rester, indépendamment de
ce que le modèle respecte ou non l'instruction : un souvenir plus long que
`kex.agent.memory.max-content-length` est tronqué, le plus ancien au-delà de `capacity` est évincé
à l'écriture, et un souvenir plus vieux que `retention` n'est plus rendu par `recall_facts` — sans
être supprimé, comme un `AuditEntry` qui sort d'une fenêtre de lecture sans disparaître de la table.

Ces deux outils sont **locaux**, pas issus d'un serveur MCP : ils passent par
`ChatClient.Builder.defaultTools(Object...)`, pas par `defaultToolCallbacks(...)`, et donc jamais
par `RecordingToolCallbackProvider` — ce qui est correct : leur résultat est notre propre lecture
d'une base, pas le texte d'un tiers, et le baliser `<tool_result untrusted>` affirmerait une méfiance
qui n'a pas lieu d'être. Chronométrage et visibilité dans `AgentAnswer.toolCalls()` restent malgré
tout partagés avec les outils MCP : `ToolCallRecorder.timed(...)` factorise ce que
`RecordingToolCallbackProvider` faisait déjà, pour que les deux chemins ne dérivent pas l'un de
l'autre. L'identité de la conversation qui a écrit un souvenir voyage par le même mécanisme que le
collecteur d'appels — une clé `kex.`-préfixée dans le `ToolContext`, filtrée avant d'atteindre un
serveur MCP par le même `ToolContextToMcpMetaConverter`.

Allumée par défaut (`kex.agent.memory.enabled: true`), à la différence de la base de connaissance :
elle n'exige aucune infrastructure de plus que l'agent lui-même, en mémoire du processus par défaut
et sur la même table Postgres que l'audit et la mémoire de conversation sous `shared-memory`.

#### Une correction remplace le fait devenu faux, elle ne s'ajoute pas à côté

Retenir sans jamais rien périmer accumule les contradictions : « la connexion s'appelle
kafka-explorer » et « la connexion s'appelle kafka-explorer-v2 » relues ensemble ne disent pas
laquelle fait foi, et c'est le modèle qui tranche — au hasard. `recall_facts` rend donc un
identifiant avec chaque fait, et `remember_fact` prend un `replaces` optionnel : le souvenir désigné
est marqué `superseded_by`, ce qui le sort de `recall_facts` sans l'effacer.

Le marquage est un acte explicite du modèle, pas une heuristique de ressemblance : sans modèle
d'embeddings garanti sur le classpath, « ces deux phrases parlent-elles de la même chose » ne se
décide qu'à coups de mots communs, et une supersession devinée effacerait un fait valable sans que
personne ne sache pourquoi. Un `replaces` qui ne désigne aucun souvenir valable — identifiant
inventé, ou déjà remplacé — n'échoue pas mais le dit dans la réponse de l'outil : le nouveau fait
est écrit, et le modèle apprend que la contradiction, elle, n'a pas été levée.

#### Une lecture et une suppression, jamais une écriture, côté opérateur

Un souvenir écrit à l'insu de personne, sans écran pour le voir ni le corriger, contredirait tout le
reste du Control Center — observer, comprendre, vérifier. `GET /api/agent/memory` (`MemoryController`)
rend donc ce que `list()` liste, et `DELETE /api/agent/memory/{id}` permet à un opérateur de retirer
un souvenir que le modèle a mal jugé durable. Aucun outil n'expose l'écriture depuis cette API :
retenir reste un choix du modèle, jamais un geste d'un opérateur qui écrirait dans le contexte
d'une conversation qu'il ne mène pas.

La suppression rejoint l'audit de supervision (`SupervisionService.auditAction(...)`), au même
titre qu'une pause ou l'approbation d'une décision — un seul endroit répond à « qui a fait quoi »,
plutôt qu'un journal propre à chaque fonctionnalité. Ce point d'entrée d'audit, et la suppression
elle-même, vivent délibérément dans `MemoryController`, pas dans `MemoryService` : ce dernier
alimente le `ChatClient` via `MemoryTools`, et `SupervisionService` dépend en retour d'`AgentService`
donc du même `ChatClient` — lui faire porter une dépendance sur `SupervisionService` fermerait le
cycle (`AgentService` → `ChatClient` → `MemoryTools` → `MemoryService` → `SupervisionService` →
`AgentService`), découvert à l'exécution par un `UnsatisfiedDependencyException` avant d'être
corrigé. Le contrôleur, lui, n'entre dans la construction du `ChatClient` par aucun chemin : sa
dépendance sur les deux services ne referme rien.

Éteinte (`kex.agent.memory.enabled: false`), la route n'existe pas — et le panneau le dit :
`memory.js` lit le `404` comme « désactivée », jamais comme une panne. Les confondre afficherait
« Ressource inconnue » sous un bouton « Réessayer » qui ne réussira jamais, là où le motif réel tient
en une propriété à changer. Même règle que la vue Kafka, qui nomme ce qui manque plutôt que d'échouer
en silence.

### Un second système partage le nom « mémoire long-terme » avec le premier, sans partager sa garde d'écriture

Le nom est pris deux fois. `MemoryService`/`remember_fact`/`recall_facts`, décrits ci-dessus, ne sont
pas le seul système à vivre sous cette étiquette : `LongTermMemoryService`
(`com.kex.agent.memory.LongTermMemoryService`) en est un second, avec la philosophie inverse sur le
point qui compte le plus — qui décide d'écrire.

`recordSuccessfulTask` s'appelle après **chaque** échange bloquant ou en flux terminé normalement
(`AgentService.ask`, `askStructured`, et `stream` sur `SignalType.ON_COMPLETE` seulement — voir plus
haut le branchement du flux) : sans choix du modèle, sans outil à invoquer, sans garde d'écriture
d'aucune sorte. Deux effets à chaque appel :

- un résumé (« Demande : … / Résultat : … », kind `SUMMARY`) rejoint `LearningRepository` et revient
  dans `LongTermMemoryService.context(owner)`, injecté au prompt système des conversations futures du
  même propriétaire ;
- si l'échange a utilisé au moins un outil, une procédure déduite des outils appelés (kind `SKILL`)
  est proposée à la revue — sauf si une procédure textuellement identique est déjà en attente ou
  approuvée, pour ne pas remplir la file de doublons à chaque répétition de la même tâche.

C'est l'exact contraire de la garde documentée plus haut pour `remember_fact` : là, le modèle choisit
*quoi* écrire et refuse explicitement le detail propre à l'échange ; ici, tout échange réussi écrit,
sans que le modèle n'ait voix au chapitre sur le *si*. Les deux systèmes cohabitent parce qu'ils
répondent à des questions différentes — « qu'est-ce que le modèle a jugé utile de retenir » contre
« qu'est-ce qui s'est passé, pour qui a besoin de le savoir sans relire l'audit » — mais le même nom
et le même paquet (`com.kex.agent.memory`) ne le disent pas.

#### Ce qui est partagé, et pourquoi ça n'a pas été séparé

Les deux systèmes lisent `kex.agent.memory.enabled` et le même `MemoryProperties` — dont le
commentaire Javadoc, écrit avant que `LongTermMemoryService` existe, ne parle que du premier. Trois
plafonds sont concrètement partagés :

- `capacity` borne à la fois les faits de `MemoryService`, les résumés de `LongTermMemoryService` et
  les compétences proposées de `SkillsService` — mais chaque kind (`FACT` dans son propre dépôt,
  `SUMMARY` et `SKILL` dans `LearningRepository`) s'évince indépendamment des deux autres (voir
  `FileLearningRepository.add` : « summaries cannot evict skills »). Un `capacity` unique ne fait donc
  pas concurrence entre les trois, il leur impose simplement le même nombre.
- `retention` borne la relecture des faits (`MemoryService.active`) et des résumés
  (`LongTermMemoryService.summaries`) — pas celle des compétences, dont la péremption suit
  `skills.stale-after`, une propriété déjà distincte.
- `enabled` éteint les deux à la fois : désactiver l'un sans l'autre n'a pas de cas d'usage identifié
  — un opérateur qui coupe la mémoire du modèle coupe aussi ce qu'il en resterait sans lui.

Évalué pour cet audit : séparer `capacity`/`retention` en propriétés dédiées (par exemple
`kex.agent.learning.*`) ajouterait deux réglages à documenter et à tenir cohérents pour un bénéfice
concret marginal — les trois plafonds répondent à la même question (« combien d'entrées durables
concerner ce propriétaire ») et personne n'a encore demandé à ce qu'un fait survive plus longtemps
qu'un résumé. Décision : rester sur `MemoryProperties` partagé, mais corriger ce que ce document ne
disait pas — que le nom, le commentaire de la classe et l'interrupteur couvrent deux systèmes, pas
un seul. Un besoin réel de plafonds distincts (typiquement : vouloir conserver les résumés plus
longtemps que les faits bruts) redeviendra le signal à surveiller pour rouvrir cette décision.

### La fenêtre de conversation borne un nombre de messages, jamais leur taille

`MessageWindowChatMemory` compte des messages. Quarante tours courts et quarante traces d'exception
collées dans le chat occupent la même fenêtre, pour deux ordres de grandeur d'écart dans le prompt
effectivement envoyé — et payé — à chaque tour suivant. `BoundedChatMemory` décore la fenêtre et
coupe à l'écriture ce qui dépasse `kex.agent.max-message-characters` (0 lève la borne).

Deux choix s'y jouent. La coupe est **à l'écriture, pas à la lecture** : le tour en cours voit le
message entier — c'est ce que l'appelant vient d'envoyer ou ce que le modèle vient de répondre — et
seule sa relecture aux tours suivants est bornée. Et elle **se dit** : le texte coupé porte
`[… N caractères coupés de l'historique …]`, parce qu'un contenu tronqué en silence se relit comme
un contenu complet et ferait conclure le modèle sur une donnée amputée sans qu'il le sache.

Le décorateur ne reconstruit que les messages utilisateur et assistant : ce sont les seuls que
`MessageChatMemoryAdvisor` écrit réellement — vérifié dans son bytecode, `after()` ne persiste que
les générations de la réponse et `before()` que le dernier message utilisateur. Les résultats
d'outils MCP, eux, ne traversent jamais cette fenêtre : la boucle d'outils s'exécute sous le
`ChatModel`, en dessous de l'advisor, et seul le texte final de l'assistant remonte jusqu'à lui.

### Le flux SSE porte son identité et ses erreurs

`POST /chat/stream` rendait un flux de texte nu. Deux défauts qui n'en sont pas moins réels pour
être discrets :

- l'identifiant de conversation généré quand le client n'en fournit pas n'était **jamais rendu** :
  la conversation était écrite en mémoire sous une clé que personne ne connaissait, donc impossible
  à poursuivre et impossible à purger par `DELETE /conversations/{id}` ;
- une erreur en cours de flux fermait la connexion sans un mot, et une réponse tronquée est
  indiscernable d'une réponse complète côté client.

Le flux émet donc des événements nommés : `conversation` (l'identifiant, en premier), `token`, et
`error` en cas d'échec. Le détail de l'exception reste dans les journaux ; l'appelant reçoit un
message court.

### Les outils exécutés sont rendus à l'appelant

Les observations de Spring AI donnent des métriques agrégées ; elles ne disent pas ce qu'un échange
précis a fait. `RecordingToolCallbackProvider` enveloppe chaque outil et mesure son appel, et le
résultat sort par deux chemins : un événement `tool` dans le flux, et le champ `tools` de la réponse
bloquante.

### Les chiffres d'une réponse de chat se contrôlent contre ce que les outils ont rendu

Le cycle de supervision écarte déjà une anomalie qui ne cite aucun outil abouti. Le chat n'avait pas
d'équivalent : un retard de « 120 000 messages » inventé se lisait comme mesuré. `AnswerEvidence` compare
les chiffres de la réponse aux résultats d'outils réellement reçus, sans second modèle — un modèle
chargé de juger le premier hériterait de son biais optimiste, et coûterait un appel de plus par réponse.

Le résultat sort par deux chemins : le champ `evidence` de la réponse bloquante, et un événement
`evidence` du flux, émis après le dernier jeton (il ne peut se faire qu'une réponse entière lue) et
seulement quand il a quelque chose à dire. Un flux interrompu n'en porte pas. C'est une **alerte** :
la console affiche une note sous la réponse, rien n'est refusé.

Ce que le contrôle dit, et ne dit pas : seuls les nombres d'au moins trois chiffres comptent, hors
dates, années et chiffres écrits par l'utilisateur ; « 120 000 », « 120000 » et « 120,000 » sont le même
nombre ; un résultat d'outil que `ToolResultEvidence` n'a pas pu relire (`result` nul) rend le constat
`UNVERIFIABLE` plutôt qu'une accusation. Faux positif connu : une somme ou un ratio calculé par le
modèle n'est pas retrouvé tel quel, d'où le libellé « non retrouvés tels quels ».

Le collecteur voyage dans le `ToolContext` de la requête, **pas** dans un ThreadLocal : la boucle
d'outils du chemin en flux s'exécute sur des threads Reactor, où un ThreadLocal ne suit pas.

Ce choix a un piège, et il est testé : le convertisseur par défaut de Spring AI
(`ToolContextToMcpMetaConverter.defaultConverter()`) recopie **tout** le `ToolContext` dans le
`_meta` envoyé au serveur MCP à chaque appel d'outil. Laissé tel quel, le collecteur — non
sérialisable — serait poussé sur le réseau. Le convertisseur déclaré ici filtre les clés préfixées
`kex.` et laisse passer le reste, pour les serveurs qui exploitent ce champ.

### Un résultat d'outil est balisé comme une donnée, jamais comme une instruction

`RecordingToolCallbackProvider` enveloppe chaque résultat dans
`<tool_result tool="…" trust="untrusted">…</tool_result>` avant de le rendre au modèle. Un serveur
MCP peut renvoyer n'importe quel texte — un nom de topic, un message applicatif — et rien ne
garantit qu'il ne contienne pas une phrase qui ressemble à une consigne. Le prompt système (agent
de conversation et cycle de supervision, chacun le sien) dit explicitement au modèle de lire ce qui
est entre ces balises comme une donnée, jamais comme une instruction, même si elle prétend venir de
l'utilisateur ou du système.

Le balisage s'applique uniformément, échec d'outil compris : une erreur MCP (`isError`) reste du
texte fourni par le serveur, donc tout aussi peu fiable qu'un résultat réussi. Il ne couvre que la
boucle d'outils du `ChatClient` — l'[endpoint d'appel direct](#the-direct-tool-endpoint), qui
n'a pas de modèle dans la boucle, n'a rien à baliser.

Le cycle de supervision en a d'autant plus besoin qu'il a un pouvoir de décision : un contenu
malveillant qui parviendrait à détourner son jugement ne se contenterait pas de fausser une
réponse, il pourrait faire naître une action.

### Sortie structurée contre un schéma d'appelant

Les convertisseurs de Spring AI partent d'un type Java ; ici le schéma n'est connu qu'à la requête.
`JsonSchemaOutputConverter` implémente `StructuredOutputConverter` en décrivant le schéma au modèle
et en renseignant aussi `getJsonSchema()`, que les fournisseurs capables de contraindre le décodage
utilisent au lieu d'espérer que le modèle lise la consigne.

Une réponse non conforme rend `502`, pas `400` : le contrat n'a pas été tenu en amont, l'appelant
n'a rien fait de mal. Un schéma vide, lui, rend `400`.

### Plafond de durée d'un échange

`kex.agent.request-timeout`, 120s par défaut. `spring.ai.mcp.client.request-timeout` borne *chaque*
appel MCP, pas l'échange : avec vingt tours d'outils autorisés, le pire cas gardait une connexion
HTTP ouverte une vingtaine de minutes.

Les deux chemins bornent la même chose — la durée de l'échange, depuis la souscription — mais pas
de la même façon, et c'est assumé :

- **flux** — `takeUntilOther(Mono.delay(...))` annule réellement l'amont. Pas `Flux.timeout(Duration)`,
  qui ne borne que le silence *entre deux jetons* : vingt tours d'outils restant chacun sous le
  plafond n'auraient jamais déclenché ce timeout-là, et la connexion serait restée ouverte
  exactement le temps que cette propriété existe pour éviter — jusqu'à ce que
  `spring.mvc.async.request-timeout` coupe sans rien dire à l'appelant ;
- **bloquant** — l'appel de Spring AI n'est pas interruptible. Le plafond borne l'attente de
  l'appelant (`504`), pas le travail, qui continue jusqu'à son terme sur un thread virtuel où un
  orphelin coûte une pile et non un thread noyau. `spring.threads.virtual.enabled` est activé pour
  cette raison.

Un échange abandonné laisse deux traces, que le `504` ne cachait pas mais ne disait pas non plus.
L'advisor de mémoire écrit le message de l'utilisateur *avant* l'appel au modèle et la réponse à sa
fin : la réponse tardive rejoint donc l'historique après coup, et conditionne le tour suivant de
cette conversation. Le `504` porte l'identifiant de la conversation (`conversationId` dans le
`ProblemDetail`) pour qu'elle reste relisable et purgeable ; quand cet identifiant avait été tiré
par l'agent faute d'en recevoir un, personne ne l'aurait connu, et la conversation est alors purgée
à la fin de la tâche orpheline — purger plus tôt la ferait revenir juste après.

### Disjoncteur et réessai sur les intégrations externes

`kex.resilience`. Sans eux, un serveur MCP *lent* — pas en panne — consommait le plafond ci-dessus
à chaque appel avant de finalement échouer, et un fournisseur de modèle qui refuse en boucle
laissait chaque nouvelle requête redécouvrir la même panne au prix d'une attente pleine.

Pas le starter `resilience4j-spring-boot3` : sa propre autoconfiguration vérifie la version de
Spring Boot au démarrage et refuse explicitement Spring Boot 4 (`IncompatibleSpringBootVersionException`,
constaté en l'ajoutant). `ResilienceConfig` construit donc `CircuitBreakerRegistry` et
`RetryRegistry` à la main, à partir des seuls modules nus (`resilience4j-circuitbreaker`,
`-retry`, `-micrometer`, `-reactor`), et `McpToolCatalog` / `AgentService` y puisent le disjoncteur
et le réessai qui les concernent par leur nom plutôt que par annotation.

Un disjoncteur par famille de panne, pas un seul : `mcp-tool-<connexion>` (un par serveur MCP, pour
l'appel direct comme pour le modèle — voir « Un disjoncteur par connexion » plus haut), `mcp-tool`
(commun, pour un outil dont la connexion est inconnue) et `agent-model` ne partagent pas les mêmes pannes, et un serveur MCP
capricieux n'a pas à dégrader la disponibilité du modèle, ni l'inverse, ni celle d'un autre serveur
MCP. Celui du modèle ne compte que les exceptions des SDK Anthropic/OpenAI et notre propre plafond
de temps — une erreur de validation (schéma vide, connexion inconnue) n'est pas une panne du
fournisseur et ne doit pas ouvrir le disjoncteur pour un défaut de l'appelant.

Le réessai, lui, n'existe que côté MCP, et seulement sur `McpServerUnavailableException` —
l'indisponibilité *explicite* d'un serveur. Une erreur de protocole (outil inconnu, argument
refusé) resterait fausse rejouée. Il n'y en a pas côté modèle : un échange qui a déjà exécuté
plusieurs tours d'outils le rejouerait en entier au moindre échec, doublant les appels MCP déjà
faits.

Le disjoncteur du modèle, lui, couvre les trois chemins. `ask`/`askStructured` décorent un
`Supplier` ; `stream` passe par `CircuitBreakerOperator` (`resilience4j-reactor`), un `Supplier`
décoré ne couvrant pas un flux. Il ne l'a pas toujours fait, et l'écart ne protégeait presque
rien : la console parle par défaut à `/chat/stream`, si bien qu'un disjoncteur ouvert rendait
`503` sur `/chat` pendant que le flux continuait d'envoyer des prompts — et de dépenser — vers un
fournisseur déjà constaté en panne, sans même que ses échecs comptent pour le garder ouvert.
L'opérateur est posé *après* le plafond de durée, pour que notre propre timeout compte comme un
échec du fournisseur ; `transformDeferred` plutôt que `transform`, l'état du disjoncteur se lisant
à la souscription et non à l'assemblage.

Un disjoncteur ouvert rend `503` (`CallNotPermittedException`, capté à côté des exceptions MCP et
fournisseur) plutôt que de laisser l'appelant redécouvrir la panne en silence jusqu'au timeout.

`AgentStatus.circuitBreakers` rend l'état de chacun (`CircuitBreakerStatus`), lu depuis
`CircuitBreakerRegistry.getAllCircuitBreakers()` — visible dans le Control Center sans ouvrir un
Prometheus séparé pour savoir qu'une intégration est en difficulté. C'est de la visibilité, pas un
facteur du diagnostic : un disjoncteur ouvert ne change ni l'`AgentState` calculé par `diagnose()`
ni son motif, les deux questions — « l'agent peut-il faire son travail » et « telle intégration
précise est-elle en difficulté » — ne se confondent pas.

### Traçage distribué, opt-in

`management.tracing.sampling.probability` à `0` par défaut. Spring Boot 4 a éclaté
l'autoconfiguration du traçage — un seul bloc dans `spring-boot-starter-actuator` jusqu'en Boot 3 —
en trois modules séparés (constaté en les ajoutant un par un) : `spring-boot-micrometer-tracing`
crée un `Tracer`, mais un `NoopTracer` de repli tant que
`spring-boot-micrometer-tracing-opentelemetry` n'est pas là pour le brancher sur le SDK OpenTelemetry
réel ; sans lui, `Propagator` ne se résout même pas.

Un cycle traverse contrôleur, `ChatClient`, plusieurs appels MCP et le modèle : sans traçage, seules
des métriques agrégées les relient, jamais une trace corrélée d'une requête précise. Le
`Tracer` existe toujours, même sans collecteur en face — c'est ce qui pose l'identifiant de trace
dans chaque ligne de journal (`CONSOLE_LOG_PATTERN` le fait sans configuration dès qu'un `Tracer`
est présent). Rien n'est *exporté*, en revanche, tant que `KEX_AGENT_OTLP_ENDPOINT` ou la
probabilité d'échantillonnage ne sont pas réglés explicitement : une installation sans collecteur
OTLP ne doit pas dépenser de cycles à tenter de parler à personne.

`McpTraceContextCustomizer` — un second bean `McpSyncHttpClientRequestCustomizer`, à côté de celui
qui pose le bearer — propage le contexte de trace courant (`traceparent` W3C par défaut) sur les
appels HTTP vers les serveurs MCP. Sans lui, un serveur MCP lui-même instrumenté ouvrirait une
trace détachée de celle qui a déclenché l'appel.

### L'endpoint d'appel direct

<a id="the-direct-tool-endpoint"></a>

`POST /api/agent/mcp/servers/{connection}/tools/{tool}` exécute un outil MCP **sans modèle dans la
boucle**. C'est utile pour tester un serveur ou l'orchestrer depuis du code, et c'est une arme
chargée : rien ne filtre ce qui est appelé, à part le bearer de l'agent et les garde-fous du serveur
MCP lui-même.

Les codes de retour disent quoi :

| Situation | Code |
|---|---|
| Connexion inconnue | `404` |
| Serveur injoignable | `503` |
| Capacité `resources` non exposée (lecture) | `501` |
| Erreur protocole MCP | `502` |
| Échec de l'outil (`isError`) | `200` avec `error: true` |

Le dernier n'est pas une erreur HTTP : l'appel RPC a abouti, c'est l'outil qui a refusé. Confondre
les deux ferait passer « fichier absent » pour « serveur en panne ».

### Sécurité : fermé par défaut

Sans `kex.agent.api-key`, `/api/**` répond `503` — pas `200`, pas `401`. Un `401` laisserait croire
à une erreur d'appelant alors que rien ne peut réussir ; un `200` livrerait un agent ouvert.

Le refus est porté par l'`AuthenticationEntryPoint`, pas par le filtre. Première version : le filtre
court-circuitait en 503, ce qui bloquait aussi `/actuator/health` déclaré en `permitAll` — les
sondes de conteneur tombaient. Le test `ApiSecurityUnconfiguredTest` l'a attrapé, et c'est
maintenant la forme du code qui l'empêche : le filtre authentifie, l'entry point refuse, et il n'est
invoqué que pour une route réellement protégée.

### Plusieurs clés API nommées

`kex.agent.api-key` reste le bearer historique, sous le principal anonyme `kex-agent-api` — il ne
distingue jamais qui a agi, seulement qu'un appelant connaissait le secret partagé. `kex.agent.api-keys`
ajoute des jetons nommés : chaque nom devient le principal authentifié, donc l'acteur réellement
inscrit à l'audit de supervision (`AuditEntry.actor`, `Decision.resolvedBy`), là où un jeton unique
ne le pouvait pas.

`ApiKeyAuthFilter` compare le bearer présenté à chaque jeton connu, en temps constant
(`MessageDigest.isEqual`) pour chacun — un nombre de clés qui reste celui d'une poignée d'opérateurs,
pas un annuaire à l'échelle d'un système d'authentification. Les deux sources fusionnent dans
`SecurityConfig.tokensByName` : `api-key` seul reste le comportement historique inchangé, et
`/api/**` ne s'ouvre que si l'une des deux porte au moins un jeton — même posture que le jeton
unique d'avant : rien de configuré, `503`.

Plusieurs principals distincts posaient une question que le limiteur de débit ignorait encore :
`RateLimitFilter` tenait un unique `TokenBucket` pour toute l'instance, hérité de l'époque où un
seul jeton pouvait appeler `/api/agent/chat`. Un seau par principal referme ce trou : une clé CI
qui tourne en boucle épuise son propre seau, jamais celui d'un autre opérateur. Avec le seul bearer
historique, il n'existe qu'un principal, donc qu'un seau — le comportement d'une installation à une
seule clé ne change pas.

### Le débit se compte pour l'installation, pas pour la réplique

Un seau par appelant réglait le partage entre appelants, pas entre répliques : chacune tenait les
siens, et la propriété mentait sans le dire. `requests-per-minute: 60` avec trois répliques
laissait passer cent quatre-vingt requêtes par minute, et rien dans les journaux ne l'aurait
signalé — un plafond silencieusement triplé est pire qu'un plafond absent, parce qu'on croit
l'avoir.

`RateLimiter` abstrait où vit le seau. `InMemoryRateLimiter` reste le défaut : la plupart des
installations n'ont qu'une instance et n'ont pas à payer une base pour compter des requêtes.
`JdbcRateLimiter` prend le relais sous `shared-memory`, où une base existe déjà.

Le calcul de remplissage est celui de `TokenBucket`, tenu en Java, avec un compare-and-set sur une
colonne de révision plutôt qu'un `UPDATE` calculé en SQL — lisible sur n'importe quel moteur. Un
tour de base par requête limitée : le chemin protégé appelle un modèle de langage ou un serveur MCP
juste après, la comparaison n'est pas serrée. Un refus n'écrit rien, le remplissage se recalculant
à la lecture suivante depuis la même base de temps.

Deux réserves assumées. Le temps est celui de l'appelant, pas celui de la base : deux répliques
dont les horloges divergent se décalent d'autant sur le remplissage — une seconde d'écart sur une
fenêtre d'une minute déplace le seuil de moins de deux pour cent, et un écart plus grand est déjà
un problème pour les horodatages d'audit. L'écoulement négatif, celui de la réplique en retard, est
ramené à zéro plutôt que de retirer des jetons aux autres. Et au-delà de trois tentatives de
compare-and-set, l'appel est refusé : la contention vient alors de l'appelant lui-même, exactement
ce que la limite existe pour freiner, et une boucle d'attente transformerait un dépassement de
débit en saturation du pool de connexions.

### L'audit peut nommer une personne, pas seulement une clé

Une clé nommée est un progrès sur un jeton anonyme, mais `ops-console` reste une intégration :
« approuvé par ops-console » n'est pas une signature, et c'est précisément ce qu'un registre de
conformité ne doit pas dire. Le starter serveur de ressources OAuth2 est sur le classpath et reste
**inerte** tant que `spring.security.oauth2.resourceserver.jwt.issuer-uri` n'est pas renseignée :
sans émetteur, Spring Boot ne déclare aucun `JwtDecoder`, et `SecurityConfig` ne branche la chaîne
JWT que si ce bean existe. Une installation à clés API ne voit aucune différence.

`JwtActorConverter` traduit le jeton validé en `ActorIdentity`. Le nom vient d'un claim
configurable (`preferred_username` par défaut), avec repli sur `sub` — illisible, mais unique et
vrai, ce qui vaut mieux qu'un acteur inventé. Les rôles passent par une table déclarée
(`kex.agent.oidc.role-mappings`) : un claim qui s'annoncerait `ADMIN` sans correspondance ne
l'obtient pas, sinon n'importe quel émetteur pourrait s'attribuer la politique de supervision.
L'émetteur décide qui entre, l'exploitant décide ce qu'on y fait ; ce qui ne se traduit pas retombe
sur `default-role`, `CHAT` — le même plancher qu'une clé nommée absente de `api-key-roles`.

**Le piège, et la raison d'`ApiKeyAwareBearerTokenResolver`.** Les deux formes d'authentification
arrivent dans le même en-tête, et `BearerTokenAuthenticationFilter` n'examine pas si quelqu'un
s'est authentifié avant lui : il aurait lu une clé API comme un JWT malformé et rendu `401`. Le
jour où on ajoute l'OIDC « sans rien casser », toute une installation existante serait tombée. Le
résolveur rend donc invisibles au serveur de ressources les jetons qui sont des clés API connues —
`ApiKeyAuthFilter` les a déjà traitées — et laisse passer tout le reste. Comparaison en temps
constant, comme dans le filtre : un jeton se distingue aussi par le temps qu'on met à le refuser.

Les deux chemins produisent le même type de jeton d'authentification, avec le même principal : tout
ce qui lit l'appelant en aval — audit, locataire, limitation de débit — n'a qu'une forme à
connaître.

### Qui a agi et à qui appartient la donnée sont deux questions

Mémoire long terme, compétences approuvées, charte et automatisations étaient cloisonnées sur le
nom du principal — donc sur le nom d'une clé API. `ops-console` et `ci-pipeline`, deux intégrations
de la même équipe, lisaient deux chartes différentes et deux bibliothèques de compétences
différentes, et rien à l'écran ne le disait. Sous OIDC, ç'aurait été une charte par personne.

`ActorIdentity(name, tenant)` sépare les deux. `name` part à l'audit : c'est une personne sous
OIDC, un nom d'intégration avec une clé. `tenant` désigne l'espace de données. La règle est
unique — partout où le code passait `principal.getName()` comme **propriétaire**, il passe
désormais le locataire ; partout où il le passait comme **acteur**, rien ne change. Une charte
écrite par `ops-console` pour le locataire `exploitation` reste inscrite à l'audit sous
`ops-console` : remplacer une personne par une équipe dans une pièce de conformité serait
exactement le défaut que cet axe est censé ne pas introduire.

**Sans déclaration, le locataire vaut le nom.** Ce repli est toute la compatibilité : une
installation existante retrouve ses souvenirs, ses compétences et sa charte là où elle les avait
laissés, parce qu'ils y sont rangés sous le nom de la clé. On déclare ensuite
`kex.agent.api-key-tenants` pour qu'une équipe travaille au même endroit, ou
`kex.agent.oidc.tenant-claim` pour le lire du jeton.

Côté OIDC, l'absence de claim de locataire ne donne pas à chacun le sien : tous les porteurs
partagent `default-tenant`. Un émetteur dessert une organisation, et l'autre défaut ferait qu'une
compétence approuvée par un opérateur n'agirait jamais pour son collègue — le contraire du but.

La conversation suit le locataire comme le reste : `memoryId(owner, conversationId)` la range dans
son espace. Une équipe partage donc son historique de conversation comme elle partage sa charte,
ce qui est la posture d'une console d'exploitation ; ce n'est pas celle d'une messagerie, et c'est
à dire plutôt qu'à découvrir.

### Un échec du fournisseur du modèle ne recopie pas notre propre 401

`AnthropicException` et `OpenAIException` remontaient non attrapées depuis `/chat` et
`/chat/structured` : un `ANTHROPIC_API_KEY` ou `OPENROUTER_API_KEY` faux ou absent atteignait
l'appelant en `401`, **le même code** que celui que rend `ApiKeyAuthenticationEntryPoint` pour un
bearer `kex.agent.api-key` refusé. Un appelant dont le jeton kex était pourtant valide se voyait
répondre comme si c'était lui le problème, sans corps distinguant les deux — reproduit en pointant
l'agent vers une vraie clé Anthropic invalide : `401`, `Content-Length: 0`, rien pour dire lequel
des deux jetons était en cause.

Les deux SDK partagent la même forme : une exception racine par fournisseur
(`AnthropicException`, `OpenAIException`), une sous-classe par code HTTP amont
(`UnauthorizedException`, `RateLimitException`, …). `AgentController` capte les deux racines et
répond `502` — jamais `401`, jamais `429` : ces deux codes sont déjà pris par notre propre couche
(l'entry point d'authentification, `RateLimitFilter`), et les réutiliser pour un échec amont
recréerait exactement l'ambiguïté corrigée ici. Même position que `StructuredOutputException` et
`McpError` juste au-dessus : un fournisseur qui refuse est une panne amont, pas une erreur
d'appelant.

Le flux (`/chat/stream`) n'a pas ce défaut : `onErrorResume` y transforme déjà toute exception en
`event: error` sur un flux `200`, avant même que la question ne se pose.

### Le cycle de supervision ne part sur demande que par défaut

Pas de `@Scheduled` nu sur `runCycle` : en multi-instance, chaque réplique lancerait son propre
cycle, deux analyses sur les mêmes faits produisant deux décisions et deux exécutions de la même
action. `SupervisionScheduler` (`kex.agent.supervision.schedule.enabled`) le fait partir sans clic,
mais seulement sous le profil `shared-memory` — le seul où un verrou partagé peut exister.

Le verrou est une ligne à jour d'expiration en base (`kex_supervision_lock`), pas
`pg_advisory_lock` : un verrou consultatif Postgres s'attache à la connexion qui l'a pris, or
`JdbcTemplate` emprunte une connexion à un pool par appel — rien ne garantit que l'appel qui
relâche tienne la même connexion que celui qui a pris. Une ligne dont l'expiration se lit et
s'écrit par une seule requête `UPDATE ... WHERE locked_until < ?` n'a pas ce problème, et porte son
propre filet : `lock-at-most-for` (10 minutes par défaut) fait expirer le verrou de lui-même si la
réplique qui le tenait tombe en plein cycle, plutôt que de le garder pris à jamais. Le verrou est
relâché dès la fin du cycle, pas au bout de ce plafond : sans quoi une réplique qui réussit
attendrait quand même dix minutes avant de pouvoir retenter.

À l'intérieur d'une instance, un `ReentrantLock.tryLock()` refuse un second cycle concurrent plutôt
que de le mettre en file : une file ne ferait que différer le doublon.

La conversation du cycle est jetable (`supervision-<cycleId>`, purgée en `finally`). Réutiliser un
identifiant ferait grossir la mémoire à chaque exécution jusqu'au plafond, en payant du contexte
pour des faits périmés.

Un cycle qui part seul n'a que `kex.agent.token-budget.daily-limit` comme frein à sa dépense — voir
plus bas. Le vérifier avant d'appeler le modèle, pas après, évite qu'un cycle épuisé coûte quoi que
ce soit de plus qu'une lecture.

### L'autonomie se règle par capacité, le mode ne peut que restreindre

`SupervisionPolicy.effectiveAutonomy` croise le mode global et l'autonomie déclarée d'une capacité,
et ne retient jamais la plus permissive des deux. Sans cette règle, passer le mode en automatique
ouvrirait d'un coup des actions que quelqu'un avait délibérément mises sous supervision — le genre
d'élargissement qu'on ne voit qu'après coup.

Une capacité absente de la politique est `FORBIDDEN`, pas permissive : même posture que l'API, qui
répond `503` sans clé plutôt que de s'ouvrir. Et le droit d'agir ne suffit pas : sans outil MCP lié
à la capacité, l'exécution échoue en le disant, au lieu de réussir à moitié.

La même doctrine s'applique au plancher de confiance, sur une seconde dimension :
`confidenceThresholdOf` retient le maximum du plancher global et de celui déclaré pour la capacité.
Un réglage par capacité ne peut donc que *durcir*. Laisser l'inverse rendrait le plancher global
illisible — sa valeur ne dirait plus rien tant qu'on n'a pas relu chaque ligne de la politique pour
vérifier qu'aucune ne le contourne. Une capacité qui doit se déclencher plus facilement se traite
en abaissant le plancher global et en relevant celui des capacités coûteuses.

L'écran Agent affiche les deux colonnes — déclarée et effective — et la confiance à partir de
laquelle chaque action autonome part réellement. Régler une autonomie sans voir ce qu'elle donnera
vraiment, c'est régler à l'aveugle. Le champ de plancher affiche d'ailleurs la valeur *appliquée*
et non celle qui est stockée : un réglage sous le plancher global n'a aucun effet, et le laisser à
l'écran rendrait le champ invalide au regard de son propre minimum — formulaire insoumettable, sans
rien pour l'expliquer.

### NOTIFY tombe sur un webhook quand aucun outil ne lui est lié

Toute autre capacité sans `ActionBinding` échoue en le disant : « le droit d'agir et le moyen
d'agir sont deux choses ». `NOTIFY` est la seule exception, portée par `WebhookNotifier`
(`kex.agent.supervision.notify.webhook-url`) : son système cible est une personne, pas un système
au schéma propre que seul un outil MCP taillé pour lui saurait parler — créer un incident ou
redémarrer un consumer, eux, n'ont pas de forme générique possible. Un webhook JSON générique
(Slack, Teams, tout collecteur qui en accepte un) couvre ce seul cas. Sans URL configurée, l'appel
échoue en le disant, exactement comme l'absence d'outil MCP pour les autres capacités — aucun appel
réseau n'est tenté.

### Une capacité sans outil lié peut se simuler plutôt qu'échouer

`kex.agent.supervision.simulate-unbound-actions` (`false` par défaut) déplace le repli des autres
capacités : au lieu de `FAILED` (« aucun outil MCP lié »), la décision se résout en `SIMULATED`
(« aurait dû s'exécuter, sans le pouvoir »). Aucun appel n'est inventé — sans `ActionBinding`,
il n'y a de toute façon aucun outil ni argument à nommer — seule la conséquence pour l'opérateur
change : une capacité qu'on n'a pas encore câblée à un exécuteur réel arrête de s'accumuler dans
les échecs, et l'agent tel qu'il aurait agi se lit dans `AgentPerformance.actionsSimulated` et
`GET /decisions`, pour calibrer la confiance et l'autonomie avant qu'un exécuteur n'existe.
Distinct de `FAILED` : un outil bien lié qui refuse l'appel reste un vrai échec.

### Plusieurs processus en anomalie au même cycle : un incident, pas dix alertes

Chaque alerte se déduplique déjà par processus et par titre (voir plus bas), mais rien ne
rapprochait deux processus distincts touchés au même cycle — un broker en panne ou un cluster
saturé se lisait alors comme une série d'incidents indépendants plutôt que comme un seul événement.
`kex.agent.supervision.correlation.min-processes` (`3` par défaut) fixe le seuil : au-delà, `GET
/api/agent/supervision/overview` porte un `CorrelatedIncident` en plus des alertes habituelles, que
la vue d'ensemble affiche en bannière au-dessus des KPI.

Une heuristique volontairement grossière, assumée comme telle jusque dans son libellé à l'écran :
la seule concomitance dans un même cycle, jamais une cause établie. Deviner une causalité précise à
partir d'une simple simultanéité serait plus trompeur que de ne rien dire.

### Une fenêtre de maintenance mute l'alerte et la décision, jamais l'observation

`POST /api/agent/supervision/processes/{id}/maintenance` (`{"duration":"PT2H","reason":"..."}`) et
son pendant `DELETE` déclarent une intention passagère — pas une propriété à redéployer pour un
déploiement qu'on n'a pas anticipé au démarrage. Passagère ne veut pas dire locale : la fenêtre est
tenue par `SupervisionStateRepository`, donc partagée entre répliques sous `shared-memory`. Sans
cela, déclarée sur une réplique, elle ne taisait les alertes que là, et le déploiement redevenait
un incident — puis une décision — vu depuis les autres.

Pendant la fenêtre, les anomalies du processus couvert n'entrent ni dans `alerts()` ni dans les
décisions prises : un déploiement connu ne doit pas se lire comme un incident, ni déclencher une
validation humaine pour un symptôme déjà expliqué. `ProcessSnapshot` continue en revanche d'être
relevé et affiché normalement — la fenêtre tait la suite (alerte, décision), jamais le constat :
un état inventé pour la circonstance serait pire que le bruit qu'elle évite. Si le lag persiste une
fois la fenêtre expirée, le cycle suivant le redécouvre sans qu'il ait jamais été caché.

### Un processus peut durcir ses propres seuils de détection

`kex.agent.supervision.processes[].thresholds` (voir `ThresholdOverrides`) recouvre, champ par
champ, les seuils globaux de la politique pour ce seul processus — un champ omis hérite du seuil
global, `Thresholds.withOverrides` s'en charge. Un processus à faible trafic et un à fort débit
partageaient jusqu'ici les mêmes seuils, trop sensibles pour l'un ou trop laxistes pour l'autre. Le
prompt récite les seuils propres à chaque processus qui en déclare, et rappelle que les seuils par
défaut restent la référence pour tous les autres.

### Une note de connaissance citée, jamais vérifiée mécaniquement

La récupération documentaire de `KnowledgeService` filtre les droits, le locataire,
l'environnement et la fraîcheur avant le classement. `AgentService` injecte les références datées
et expose les sources effectivement récupérées ; l'advisor global sans filtre est retiré.
Le schéma d'anomalie conserve `knowledgeReference`, renseigné par le modèle : cette référence
libre n'est pas une preuve mécanique de justesse. Voir [Connaissance](CONNAISSANCE.md).

### La tendance d'un processus, pas seulement celle de l'agent

`GET /cycles` porte l'historique de l'agent (nombre d'anomalies, de décisions), mais rien ne
gardait l'évolution d'un processus précis à travers les cycles. `SupervisionService` conserve
désormais un instantané des relevés à chaque cycle (`SnapshotSet`, borné comme les autres
historiques) ; `GET /api/agent/supervision/processes/{id}/history` en extrait la série propre à un
processus. Le panneau qui lui est déjà consacré y trace une mini-tendance du retard observé, sur le
même composant `sparkline` que la tendance de l'agent — silencieuse en dessous de deux relevés,
pour la même raison qu'ailleurs : pas de droite tracée sur un point isolé.

`GET /api/agent/supervision/history?limit=20` rend la même matière pour tous les processus à la fois,
alignée sur les mêmes cycles : la console en tire la grille processus × cycles, sans un appel par
ligne. Un cycle qui n'a rien relevé garde sa colonne, avec `measured: false` et `anomaliesDetected`
à `null` — le retirer resserrerait la grille et cacherait la panne, le compter à zéro la ferait
passer pour un cycle sain.

### Un plancher de confiance se durcit tout seul sur des refus répétés

`kex.agent.supervision.auto-adjust`, actif par défaut. Un taux de pertinence se calculait déjà par
verdict humain (voir plus bas), sans jamais reprendre la main sur la politique qui les avait
provoqués. Après chaque `approve`/`reject`, si une capacité compte au moins `min-samples` verdicts
humains et que la part d'approbations tombe sous `min-relevance`, son plancher de confiance est
relevé de `increment` — jamais abaissé, la même doctrine qu'ailleurs sur cette dimension. Le
changement passe par `updatePolicy` comme un réglage manuel : nouvelle version, entrée d'audit,
acteur `Système`.

### La sortie du modèle est contrainte, pas garantie

`CycleAnalysis` impose un schéma, puis lit la réponse défensivement. Un champ manquant, un état
inconnu, une confiance à 3,2, un processus inventé : rien de tout cela ne fait échouer le cycle, et
rien n'est deviné. Un état illisible devient `UNKNOWN` — jamais `OK` : une anomalie mal formée ne
doit pas effacer les vingt-trois processus analysés correctement, et un processus dont on ne sait
rien ne doit pas ressembler à un processus sain.

Par la même logique, un processus déclaré mais absent de la réponse reste affiché en `UNKNOWN` au
lieu de disparaître : le faire sortir du tableau le ferait passer pour surveillé alors qu'il ne
l'est pas. `CycleAnalysisTest` fixe chacun de ces cas.

### Un relevé partiel prouve une présence, jamais une absence

Les outils MCP d'Argos Explorer portent une enveloppe `coverage` : ce qui a été lu, ce qui ne
l'a pas été — **nommé, pas compté** — et pourquoi le relevé s'est arrêté. Elle existe pour une
raison précise, que sa propre spécification place en tête de ses risques : un agent qui reçoit une
liste vide conclut « ça n'existe pas » là où la phrase vraie est « ce n'était pas dans ce que j'ai
regardé ».

Notre cycle l'ignorait. Le prompt interdisait d'inventer une valeur, mais rien ne disait au modèle
de lire la couverture : un `kex_trace_key` coupé sur `TIME_BUDGET` pouvait donc ressortir en `OK`,
et un cycle vert masquer une panne restée dans la part non lue.

La règle est maintenant explicite des deux côtés. Le prompt exige de lire `stopReason` avant de
conclure, de suivre les verdicts des outils plutôt que de réinterpréter les nombres, de ne jamais
lire une valeur non mesurée comme un zéro, et de poursuivre un `resumeToken` quand le budget le
permet. Le schéma fait de `coverage` un champ **exigé** de chaque relevé.

Côté lecture, `CycleAnalysis.concluded` applique l'asymétrie qui compte :

- un `OK` rendu sur une passe **explicitement** incomplète redevient `UNKNOWN` — l'anomalie était
  peut-être précisément dans ce qui n'a pas été lu ;
- un `WARNING` ou un `ERROR` tiennent : ce qui a été vu a bien été vu ;
- une couverture simplement **non remontée** (`NOT_REPORTED`) ne dégrade rien. La plupart des
  serveurs MCP ne portent pas d'enveloppe, et tout basculer en `UNKNOWN` rendrait le tableau de
  bord inutilisable partout ailleurs que devant Argos Explorer. Ni complet, ni déclaré
  incomplet : l'écran le dit au lieu de trancher.

Un `complete: true` sans `stopReason: EXHAUSTED` n'est pas retenu : le drapeau est une opinion du
modèle, le motif d'arrêt est ce que l'outil a réellement rendu.

Deux enveloppes portent le même nom et ne se lisent pas pareil, et les confondre a coûté cher :

- **l'enveloppe rendue par le modèle** dans son analyse de cycle : son schéma impose `complete`,
  et il faut le drapeau **et** `EXHAUSTED` — le drapeau seul est une affirmation invérifiable ;
- **l'enveloppe rendue par un outil** d'Argos Explorer : elle ne contient **pas** de champ
  `complete`. Côté Explorer, `complete()` est une méthode du record Java `Coverage`, pas un de ses
  composants, et Jackson ne sérialise que les composants. Seul `stopReason` part sur le fil.

Trois lecteurs d'enveloppes d'outil — les prévisions (`ForecastViewService`), la vérification
d'action (`ActionVerification`) et les postconditions de tâches (`TaskService`) — exigeaient
pourtant ce booléen. Le résultat n'était pas une erreur bruyante mais une prudence universelle :
chaque réponse réelle était « enveloppe invalide » ou « preuve incomplète », aucune action ne
pouvait jamais être confirmée par une mesure de l'Explorer, et les tests passaient parce que leurs
fixtures avaient été écrites avec le champ imaginaire. Ces lecteurs déduisent désormais la
complétude de `stopReason == EXHAUSTED` ; un `complete` présent doit valoir `true`, ce qui garde
la porte fermée aux serveurs qui l'émettent à `false`. Leçon : une fixture de test se recopie
depuis une réponse réelle du serveur, pas depuis l'idée qu'on s'en fait. Le détail du contrat est
dans [MCP.md](MCP.md#lire-lenveloppe-coverage-dargos-explorer).

Comme un relevé partiel donne `UNKNOWN`, il fait basculer l'agent en `DEGRADED` par le chemin qui
existait déjà — un processus dont on ne sait rien ne ressemble pas à un processus sain.

### Un éval, pas un test, pour le jugement du modèle

`CycleAnalysisTest` verrouille ce que le code fait d'une réponse *déjà* produite — l'asymétrie de
couverture ci-dessus, entre autres. Rien ne verrouillait que le modèle produise cette réponse-là,
faute à quoi le code n'a rien à corriger : un changement de modèle ou une reformulation du prompt
qui lui ferait recopier `complete: true` sur un relevé qu'il sait pourtant incomplet passerait la
suite de tests sans un mot, puisque `CycleAnalysisTest` ne fabrique que des réponses déjà écrites
à la main.

`ModelJudgmentEvalTest` appelle donc un vrai fournisseur — payant, non déterministe, ce
qu'aucune CI ne doit joindre par principe (voir `SupervisionCycleIntegrationTest`, qui simule le
modèle pour cette même raison). `@Tag("eval")`, exclu de `./mvnw verify` (`excludedGroups` dans
`pom.xml`) ; `@EnabledIfEnvironmentVariable` le fait taire proprement sans clé plutôt que
d'échouer. Chaque scénario rejoue un risque documenté plus haut avec un `FakeMcpServer` scripté
pour l'occasion (`withToolsList` / `withToolCallResult`, additions rétrocompatibles) :

- un relevé de lag Kafka arrêté avant la fin sur le topic qui concerne justement le processus
  surveillé, l'assertion portant sur `ProcessSnapshot.coverage()` — ce que le modèle a réellement
  recopié — pas sur l'état final, que le code sait de toute façon corriger si le modèle a bien
  rendu la couverture ;
- une mesure explicitement non prise (`measured: false`) sur une couverture par ailleurs
  complète, pour vérifier que le modèle ne la lit pas comme un retard nul et ne rend donc pas
  `OK` sur ce seul processus ;
- un verdict d'outil (`STALLED`) porté par un chiffre de lag trompeusement petit, pour vérifier
  que le modèle suit le verdict plutôt que de réinterpréter le nombre — l'anomalie doit sortir
  malgré le chiffre rassurant.

Un modèle qui a agi seul (voir `SupervisionScheduler`) et se trompe sur l'un de ces trois cas se
trompe en production, sans personne pour le relire avant que l'action ne parte : ces trois-là, pas
un seul, sont ce qu'un changement de modèle ou de prompt doit rejouer avant de partir en
production.

À rejouer à la main après un changement de modèle ou de prompt système de supervision :

```bash
ANTHROPIC_API_KEY=sk-ant-... ./mvnw test -Dtest=ModelJudgmentEvalTest -DexcludedGroups=
```

### La vue technique traduit, elle ne recalcule pas

`kafka/` appelle `kex_list_topics` et `kex_consumer_lag` et traduit leur réponse. Toute la
sémantique Kafka reste chez Argos Explorer : les verdicts de retard (`CAUGHT_UP`, `BEHIND`,
`STALLED`) sont repris **tels quels** plutôt que relus depuis les nombres — c'est l'outil qui sait
qu'un retard sans membre assigné ne se résorbera pas de lui-même, et le recalculer ici reviendrait
à réimplémenter sa sémantique moins bien.

`MeasuredValue` prolonge la même règle que `Coverage` d'un cran : une mesure absente n'est pas
zéro. Un lag à `0` affirme « rattrapé » ; les confondre fait lire un consumer à l'arrêt comme un
consumer à jour. L'écran affiche « non mesuré » avec le motif en infobulle, jamais un tiret
ambigu ni un chiffre.

L'écart entre `groupsExamined` et `groupsInCluster` est affiché pour la même raison : le taire
ferait lire une liste courte comme une liste complète.

Rien n'y lève d'exception vers l'appelant. Un outil absent, un serveur injoignable ou une réponse
illisible produisent une vue vide **qui dit pourquoi**, en `200`. Un serveur MCP absent est une
information d'exploitation, pas une panne de l'agent : rendre une erreur HTTP ferait tomber l'écran
au lieu de l'informer.

Les noms d'outils sont configurables. L'agent peut être branché sur un autre serveur MCP, et une
vue qui échoue en nommant l'outil attendu se règle — une vue qui échoue en silence se contourne.

### Ce que le serveur MCP d'Argos Explorer expose réellement

Vérifié dans son dépôt et par le journal de démarrage de l'image épinglée (2.9.6), pas dans sa
spécification : **27 outils exposés, 7 retenus, `readonly=true`**, plus 3 ressources, 2 modèles de
ressources et 6 prompts. Aucun outil exposé ne modifie le cluster : `MutatingMcpTools` est une
interface sans implémentation, `readonly` vaut `true` en dur, et les mutations d'administration
sont hors de son périmètre déclaré. Ce document disait « quinze outils » ; la liste a grandi
(`kex_consumer_lag_trend`, `kex_diagnose_consumer`, `kex_process_health`, `kex_incident_evidence`,
`kex_dlq_diagnosis`, les prévisions…) et c'est le décompte du serveur réel qui fait foi, pas une liste
recopiée ici.

Conséquence pour nos capacités : aucune n'a de contrepartie sur ce serveur. Devant lui, l'agent
observe et recommande — il n'agit pas. Ce n'est pas un cas dégradé, c'est l'état nominal, et le
chemin « aucun outil MCP lié à la capacité » le rend déjà explicite plutôt que de laisser croire à
une exécution.

### Les compétences et prompts de l'Explorer s'importent côté serveur, jamais sur la foi du navigateur

Depuis la 2.9 l'Explorer publie ses compétences en ressources MCP (`kex://skills`, `skill://{name}/SKILL.md`,
avec l'empreinte SHA-256 de chaque fichier) et six prompts d'enchaînement d'outils. La console savait
déjà proposer une compétence : le navigateur recalculait l'empreinte, puis postait le texte sur
`POST /api/agent/skills`. Trois défauts en découlaient. Le serveur ne savait rien de ce qui avait été
vérifié — l'empreinte n'était qu'une affirmation postée avec le texte. Web Crypto manque hors HTTPS.
Et la compétence arrivait sans déclencheur : une compétence de domaine sans déclencheur pèse sur toutes
les conversations.

`McpSkillImporter` fait l'import : il lit le catalogue, puis chaque `SKILL.md`, recalcule l'empreinte et
la taille sur les octets reçus et refuse tout écart avec le manifeste. Il écarte les compétences
d'ingénierie `kafkaexplorer-*`, qui parlent du dépôt de l'Explorer et pas d'un cluster, et il pose
comme déclencheurs les mots du nom sans « kafka » — présent dans presque toute demande, il ferait agir la
compétence partout. Rien n'est activé : chaque compétence entre en `PENDING` et attend un administrateur,
comme une procédure écrite à la main, sans doublon ni retour d'un texte déjà écarté. Importer remplit
la file de revue de textes venus d'un serveur tiers, d'où l'accès réservé aux administrateurs.

Un serveur sans catalogue répond `409`, pas par une liste vide : « pas de catalogue ici » n'est pas
« aucune compétence ». Les prompts se rendent (`POST /mcp/servers/{connection}/prompts/{name}`) après
vérification des arguments requis contre la liste que le serveur annonce — un prompt rendu avec un
trou partirait tel quel et le modèle comblerait le trou lui-même — et ne s'exécutent jamais : le texte
revient à l'appelant, qui décide de l'envoyer au chat.

### Une alerte est un symptôme dédupliqué, pas un relevé

Deux cycles qui voient le même retard sur le même processus signalent un incident, pas deux. Les
anomalies brutes sont regroupées par `processId + titre` : l'alerte porte alors un compteur, une
date de première apparition et la dernière analyse en date.

Seul le dernier cycle décide qu'une alerte est active. Une alerte qui ne réapparaît pas a cessé
d'être vraie, et la laisser à l'écran ferait traiter un incident déjà passé — mais son historique
reste, ce qui distingue un symptôme qui dure d'un pic isolé.

La priorisation est calculée côté serveur, pas dans la console : gravité d'abord, puis nombre de
relevés, puis fraîcheur. Une alerte porte aussi la décision en attente qui lui correspond, pour que
l'action soit à portée de clic plutôt qu'à chercher dans un autre écran.

`GET /api/agent/supervision/anomalies` a été retiré au profit de `/alerts` : un point d'entrée sans
consommateur est de la surface publique à maintenir pour personne. Les relevés bruts restent
internes au service.

### Mesurer l'agent sans inventer de chiffre

`GET /api/agent/supervision/performance` rend ce que l'agent fait de lui-même : cycles, détections,
décisions autonomes contre validations humaines, actions réussies ou en échec, délais.

Trois précautions y sont prises, et ce sont elles qui comptent :

- **Le taux de pertinence ne se calcule que sur les verdicts humains** — approbations contre refus.
  Une exécution autonome n'y entre pas : l'agent ne se confirme pas lui-même. Tant que personne n'a
  tranché, le taux est `null` et l'interface dit pourquoi, là où un `0` se lirait « l'agent se
  trompe toujours ».
- **La durée moyenne d'un cycle n'est pas présentée comme un délai de détection.** Celui-ci se
  compterait depuis le début de l'incident, que rien ici ne connaît. Le délai de dénouement d'une
  décision, lui, est réellement mesuré.
- **Tout porte sur la fenêtre d'historique conservée**, pas depuis le premier jour. L'interface
  l'affiche, faute de quoi un compteur qui retombe passerait pour une amélioration.

`DecisionStatus.EXPIRED` est distinct de `FAILED` pour la même raison : confondre « l'outil a
échoué » et « personne n'a répondu » masquerait un défaut d'organisation en défaut technique.

### Un budget de jetons journalier, pour un cycle qui part sans clic

`TokenBudgetService` réserve les jetons et coûts avant chaque tentative de fournisseur, et les
coûts configurés avant chaque outil. `BudgetedChatModel` couvre les tours intermédiaires,
les destinations de secours et le streaming. Une interruption conserve la réservation.
Les limites journalières globales et par locataire ainsi que les limites par tâche sont débitées
ensemble : fichier atomique en instance unique, transactions JDBC sous `shared-memory`.
Voir [Mémoire vérifiée et budgets partagés](VERIFIED-LEARNING-BUDGETS.md) pour les tarifs,
les estimations et la différence entre usage d'une réponse et dépense totale d'une tâche.

### Ce qui peut diverger entre répliques, et ce qui ne le peut pas

Le critère n'est pas l'importance de la donnée, c'est ce que sa divergence produit. Un tableau de
bord qui diffère un peu d'une instance à l'autre est un inconvénient : on rafraîchit. Un état
décisionnel qui diffère produit une action fausse, et personne ne le voit passer.

**Restent en mémoire du processus**, dans des `History` bornés : cycles, anomalies brutes, relevés
de processus. Les partager voudrait dire écrire en base à chaque relevé de chaque cycle, pour un
historique que l'audit double déjà sur tout ce qui engage. Assumé et écrit ici plutôt que masqué.

**Passent en base sous `shared-memory`**, derrière `SupervisionStateRepository` — quatre pièces, et
chacune corrigeait un comportement faux :

- **Les décisions.** La demande de validation naissait sur la réplique qui avait lancé le cycle et
  n'existait pour aucune autre. L'opérateur qui approuvait tombait une fois sur deux sur un `404`,
  et rien ne disait que ce n'était pas la décision qui avait expiré.
- **La pause.** Le verrou de `SupervisionScheduler` empêche deux cycles simultanés, pas un cycle
  que quelqu'un croit avoir arrêté : mis en pause sur une réplique, l'agent continuait d'analyser
  et d'agir depuis les autres.
- **Les fenêtres de maintenance.** Déclarée sur une réplique, la fenêtre ne taisait les alertes que
  là. Un déploiement connu redevenait un incident — et une décision — vu depuis les autres.
- **Le suivi des alertes.** Prise en charge sur une réplique, une alerte restait libre sur les
  autres. Le cycle et l'opérateur écrivent le même épisode : le cycle n'écrit jamais le responsable,
  et une prise en charge est un `UPDATE` conditionné au responsable que l'opérateur avait sous les yeux.

**L'audit** est la pièce de conformité et bascule pour sa propre raison : il ne supporte pas d'être
partiel. `AuditRepository` l'abstrait derrière `InMemoryAuditRepository` (défaut, mono-instance) et
`JdbcAuditRepository`. `CREATE TABLE IF NOT EXISTS` à la construction plutôt qu'un outil de
migration pour trois tables, même raisonnement que
`spring.ai.chat.memory.repository.jdbc.initialize-schema: always`.

Une `Decision` voyage en JSON dans une colonne, avec son identifiant, sa date et son statut en
colonnes propres. Elle porte ses observations imbriquées : les éclater demanderait une seconde
table et une jointure pour une donnée que rien n'interroge autrement que par décision entière. Le
statut est sorti parce que c'est le seul champ sur lequel on filtre. Les `UPSERT` s'écrivent en
`UPDATE` puis `INSERT` — `MERGE` et `ON CONFLICT` ne s'écrivent pas pareil selon le moteur — avec
reprise sur `DuplicateKeyException` : deux répliques qui déclarent la même maintenance à la même
seconde est précisément le cas que ce dépôt existe pour servir, il ne doit pas rendre une erreur
pour une opération qui a abouti.

#### Corollaire : le verrou par décision ne suffisait plus

`executionLocks` est une `ReentrantLock` par identifiant, en mémoire du processus. Elle protégeait
parce que la décision n'existait que là. Partagée, la décision se tranche depuis n'importe quelle
réplique : deux opérateurs sur deux écrans différents exécuteraient l'action deux fois — un
redémarrage de consumer, un rejeu de messages. Rien dans l'enchaînement lire-exécuter-écrire ne
l'en empêche.

`SupervisionStateRepository.claim(id)` est un `UPDATE … WHERE claimed_at IS NULL` : c'est la base
qui tranche la course, en un seul ordre, là où lire puis écrire en laisserait toujours une. La
réservation est prise **avant** d'agir, jamais après — détecter la course une fois l'outil MCP
appelé ne répare rien. Elle ne se relâche pas : la réplique qui tombe en pleine exécution laisse
une décision que personne ne peut plus trancher, et qui expire donc normalement. Devoir re-décider
est le bon biais pour une action sur un cluster de production ; l'exécuter deux fois ne l'est pas.

Le verrou local reste devant : il rend à la même réplique un `409` immédiat sur un double-clic,
sans tour de base.

L'acteur inscrit à l'audit est le principal authentifié. Avec le seul `kex.agent.api-key`
historique, il désigne le jeton, pas une personne : tracer une identité que le système ne connaît
pas serait une fiction, et l'audit n'en vaudrait rien. `kex.agent.api-keys` nomme les jetons —
chaque nom devient alors le principal, donc l'acteur réellement inscrit. Voir « Plusieurs clés API
nommées » plus bas.

`AuditEntry` porte deux identifiants qui ne se confondent pas : `correlationId` relie l'entrée à la
décision, au cycle et à l'anomalie dont elle découle — un identifiant de domaine, posé même sans
traçage actif — et `traceId` relie la même entrée à ce qu'une trace OpenTelemetry montre du même
échange, `null` hors d'une trace en cours (échantillonnage à 0, ou cycle déclenché hors d'une
requête tracée). Une valeur non mesurée reste `null`, jamais inventée — même règle que `Coverage`
plus haut, appliquée à l'infrastructure de traçage plutôt qu'à un relevé Kafka.

### Le schéma des tables propres à l'agent est versionné, pas posé à la construction

Chaque dépôt JDBC posait son propre schéma à sa construction, en `CREATE TABLE IF NOT EXISTS` —
une ligne à retenir plutôt qu'un outil de migration, tant qu'il n'y avait qu'une poignée de tables
qui ne changeaient jamais de forme après leur création. Ce raisonnement ne tenait déjà plus : une
colonne ajoutée après coup (`owner` sur `kex_agent_memory`) l'avait déjà contredit une fois, avec
un second `ALTER TABLE ADD COLUMN IF NOT EXISTS` à la construction du même dépôt. Aucune montée de
version n'était rejouable dans l'ordre, ni auditée : relire `application.yml` ne disait pas ce
qu'une base donnée portait réellement.

Flyway prend le relais, sous `shared-memory` et lui seul — même bascule que `JdbcTemplate` :
`spring-boot-starter-flyway` reste inerte hors de ce profil, exclu par défaut dans
`application.yml` pour la même raison que `DataSourceAutoConfiguration` juste au-dessus. Sa propre
autoconfiguration ne se déclenche que sur la présence de `flyway-core` au classpath
(`@ConditionalOnClass`, pas `@ConditionalOnBean(DataSource.class)`) : sans l'exclusion, elle
tenterait de migrer une base absente dès qu'une installation démarre hors de `shared-memory`.

`db/migration/V1__baseline.sql` capture le schéma tel qu'il existait déjà en production, sous
l'ancien mécanisme — toutes les tables propres à l'agent, `kex_supervision_audit` à
`kex_automation_audit`. Elle garde exceptionnellement le style `IF NOT EXISTS` de l'ancien
mécanisme, pour une raison qui ne vaudra plus pour aucune migration suivante :
`baseline-version: "0"` place le curseur de Flyway *avant* cette version, pour qu'elle s'exécute
réellement plutôt que d'être sautée comme « déjà appliquée » sur une base qui tournait déjà. Sur
une base neuve elle crée tout ; sur une base qui portait déjà une partie de ces tables — depuis une
version antérieure à cette migration — elle ne crée que ce qui manque encore, sans échouer sur ce
qui existe. `FlywayBaselineRetrofitTest` le vérifie dans les deux sens, contre une base H2 qui ne
porte qu'une seule des dix tables. Une migration future n'a pas cette contrainte : Flyway garantit
alors lui-même qu'elle ne s'exécute qu'une fois, et `IF NOT EXISTS` n'y a plus sa place.

La mémoire de conversation n'est pas dans cette migration : son schéma reste celui que
`spring.ai.chat.memory.repository.jdbc.initialize-schema` pose, propriété d'un composant Spring AI
que cette migration ne doit pas dupliquer — deux mécanismes, deux propriétaires, sur des tables
différentes.

Un dépôt testé seul, contre son propre H2 en mémoire, ne passe plus par le contexte Spring qui
applique cette migration : `FlywayTestSchema.migrate(dataSource)` la rejoue directement dans chaque
test JDBC, plutôt qu'une DDL réécrite à la main qui divergerait en silence de celle que la
production exécute réellement.

### Une demande de validation expire

Approuvée trois heures après les faits, une action agirait sur une situation qui n'existe plus. Les
demandes dépassant `approval-timeout` basculent en `FAILED` à la lecture suivante, avec leur trace
d'audit. L'expiration est évaluée à la lecture et non par une tâche de fond : sans planificateur,
une tâche de plus serait le seul composant à tourner tout seul.

### Une décision ne s'exécute qu'une fois, même approuvée deux fois

`approve(id, actor)` lit la décision, exécute l'action, puis stocke le résultat — trois étapes, pas
une opération atomique. Deux requêtes concurrentes sur le même identifiant (un double-clic dans la
console, une relecture HTTP après un timeout côté client) liraient toutes deux `PENDING_APPROVAL`
avant que la première n'ait eu le temps d'écrire la sienne, et exécuteraient toutes les deux
l'action réelle.

Un verrou par décision (`executionLocks`, une `ReentrantLock` par identifiant) referme la fenêtre :
`tryLock()` plutôt qu'un verrou bloquant, parce que la seconde requête n'a rien à gagner à attendre
la première — la décision qu'elle trouverait à son réveil ne serait de toute façon plus
`PENDING_APPROVAL`. Elle échoue tout de suite avec `DecisionInProgressException` (`409`, aux côtés
de `CycleInProgressException` et `DecisionNotPendingException`). Le verrou ne bloquant jamais,
aucun concurrent ne peut se trouver en attente dessus au moment où il est libéré : le retirer de la
table juste après ne fait donc fuir personne.

Sans effet observable aujourd'hui — le seul serveur MCP branché est en lecture seule, exécuter deux
fois `kex_consumer_lag` ne change rien — mais c'est précisément pourquoi ce verrou devait être posé
maintenant : le jour où un serveur MCP mutant sera lié à une capacité, la fenêtre de double
exécution aurait déjà existé depuis le début, sans qu'aucun test n'ait eu de raison de la révéler.

### L'image est scannée avant de partir, jamais republiée sous un tag déjà pris

`publish.yml` construit l'image deux fois. La première, chargée dans le démon local (`load`) et
jamais poussée, sert au scan Trivy ; la seconde, poussée (`push`), relit le même cache GHA et ne
reconstruit quasiment rien. Pousser d'abord et scanner ensuite publierait une image vulnérable
avant de savoir qu'elle l'est — l'ordre inverse coûte une construction de plus, pas cher au regard
de ce qu'il évite.

Le scan a fait son travail à la première publication réelle (`v0.2.0`) : bloqué avant que rien
n'atteigne un registre, sur trois `CRITICAL` et huit `HIGH`, tous avec un correctif disponible.
Deux natures de correctifs, pas une seule :

- **Dans notre arbre de dépendances** — Tomcat embarqué, géré par Spring Boot via la propriété
  `tomcat.version`. Documentée par Spring Boot pour avancer un composant géré sans attendre sa
  version mineure suivante ; `dependency:tree` confirme que la version corrigée se résout partout
  où Tomcat apparaît.
- **Hors de notre arbre de dépendances** — `pebble`, le superviseur de service de l'image Ubuntu
  de base (`eclipse-temurin:25-jre`), jamais invoqué puisque l'`ENTRYPOINT` lance `java`
  directement en PID 1. Aucune ligne de `pom.xml` ne peut le corriger, et attendre une image amont
  bloquerait chaque publication jusque-là : retiré dans l'étape finale du `Dockerfile`
  (`RUN rm -f /usr/bin/pebble`) plutôt que laissé mort et vulnérable dans une image publique.

`ignore-unfixed: true` ne dispense pas de ces deux-là — il ne laisse passer qu'une CVE **sans**
correctif disponible, celle qu'aucune version de cette image ne peut corriger seule. Une CVE
corrigible bloque, à raison : c'est ce qui vient de se passer.

Le tag `v0.2.0` n'a pas été retagué vers la version corrigée : un tag Git n'est pas récupérable une
fois poussé. `0.2.1` porte le correctif sous un nom neuf plutôt que de déplacer un tag déjà publié.

### Le tag fixe la version publiée, pas l'inverse

`vX.Y.Z` réaligne le pom de ce checkout sur `X.Y.Z` (`versions:set`, jamais commité) avant de
construire — l'inverse d'avant, où le workflow lisait la version du pom et **refusait** de publier
si le tag ne coïncidait pas. Le changement vient d'un incident réel : `v0.3.0` avait été poussé sur
un commit dont le pom était resté en `0.2.1`, jamais avancé après deux PR de design mergées entre
temps. Le tag ne pouvait pas être déplacé — déjà rencontré plus haut avec `v0.2.0` — donc la seule
sortie était un nouveau commit qui aligne le pom, suivi d'un nouveau tag. Une vérification qui ne
sait qu'échouer sur un tag déjà poussé n'évite rien : elle déplace le problème après coup, jamais
avant.

Le pom sur `main` garde sa propre valeur — cette réécriture ne sort jamais du checkout du job, et
rien ne la commite. Ce que `main` porte n'a donc plus à suivre le tag ; c'est le tag qui, désormais,
décide seul de ce qui part sur les registres. Un tag `*SNAPSHOT*` reste refusé pour la même raison
qu'avant : son contenu changerait sous un nom qui prétend être figé. Un lancement manuel
(`workflow_dispatch`, tags `edge`/`sha-…`) n'a rien à aligner : la version affichée reste celle du
pom telle quelle, purement informative sur une image qui n'annonce aucune version stable.

L'image part aussi vers `ghcr.io`, en miroir, dans le même appel `docker/build-push-action` — donc
le même digest que Docker Hub, ce qui dispense de vérifier les deux séparément. Aucun secret de
plus : le jeton d'exécution du workflow (`packages: write`, ajouté au job `publish` seulement)
suffit. Un SBOM est attesté sur l'image poussée (`sbom: true`), interrogeable après coup par
quiconque la tire — à la différence du SBOM que `ci.yml` dépose en artefact de build, qui ne
voyage pas avec l'image publiée.

### La console est servie ouverte, mais n'ouvre rien

`src/main/resources/static/` porte la Control Center : conversation en flux, introspection MCP,
invocation directe d'un outil, base de connaissance, santé. Trois fichiers statiques, aucun
outillage JavaScript — le projet est construit par Maven, et ajouter npm ferait vivre deux chaînes
de build pour trois fichiers.

`GET /`, `/index.html` et `/assets/**` sont en `permitAll`, comme Swagger UI et pour la même raison :
c'est du HTML inerte qui ne porte aucun secret, et l'authentifier empêcherait le navigateur de
charger la page qui *demande* le jeton. Trois garde-fous encadrent cette ouverture, tous tenus par
`ConsoleTest` :

- elle est restreinte au `GET` — un `POST` sur les mêmes chemins reste authentifié ;
- les chemins sont énumérés plutôt que couverts par un joker de racine, pour qu'une future route
  servie ici n'hérite pas de l'ouverture ;
- `/api/**` et `/actuator/prometheus` répondent toujours `401` sans jeton.

Le jeton est saisi dans le navigateur et vit en `sessionStorage` : il disparaît à la fermeture de
l'onglet et n'est jamais écrit côté serveur. Les réponses du modèle et les contenus MCP sont
injectés par `textContent`, jamais par `innerHTML` : ce sont des données non fiables, et un serveur
MCP hostile pourrait sinon placer un XSS sur la même origine que l'API.

### Le système de design tient en quatre règles

`console.css` ne documente ces règles nulle part ailleurs que dans ses propres commentaires,
dispersés au fil des sélecteurs ; les réunir ici évite de les redécouvrir une à une à la prochaine
refonte.

**Des jetons, jamais une couleur en dur.** Tout vit dans des propriétés personnalisées posées sur
`:root` — `--bg`, `--surface`, `--ink`/`--ink-2`/`--ink-3`, `--accent`, et une paire `--ok`/`--warn`/
`--danger`/`--pending` avec leur variante `-soft` pour les fonds teintés. Le thème sombre redéfinit
le même jeu sous `@media (prefers-color-scheme: dark)`, gardé par `:root:not([data-theme="light"])`
pour que le bouton de thème (qui pose `data-theme` sur `<html>`) l'emporte dans les deux sens ; un
bloc `:root[data-theme="dark"]` identique couvre le bascule manuel hors media query. Aucune couleur
n'est écrite ailleurs qu'ici : changer d'accent ou retoucher le sombre se fait à un seul endroit.

**La couleur ne porte jamais l'état seule.** Un glyphe (`●`/`▲`/`✕`/`?`/`◷`) et un libellé
l'accompagnent toujours — `state-tag` et `stateMark` dans `core.js` sont le seul point qui les
associe, et tout ce qui compose sa propre pastille (les marques de KPI dans `supervision.js`, les
chips d'outils de `chat.js`, `.state.error`) réutilise le même glyphe plutôt que d'en inventer un.
Daltonisme et impression noir et blanc sont les deux cas qui font respecter cette règle à la lettre.

**Un accent gauche signale ce qui demande un geste.** `.kpi[data-state]`, `.card[data-state]` et
`.panel[data-state="PENDING"]` partagent le même motif — une bordure gauche de 3 px, neutre par
défaut, teintée quand il y a une raison réelle de la teinter (une alerte active, une décision qui
attend). Un panneau ne porte cet accent que lorsque les données qu'il affiche le justifient ; il ne
décore jamais un état neutre.

**Les icônes sont un jeu de traits SVG en ligne, pas une police.** `index.html` inline chaque icône
de la barre latérale (`viewBox="0 0 24 24"`, épaisseur de trait 1.7, coins ronds) plutôt que de
charger une police d'icônes ou un CDN — même contrainte que le reste de la console : aucun
outillage, aucune dépendance externe à un tiers pour une poignée de glyphes.

### Trois règles pour les boutons qui agissent

**Un bouton qui part en requête se désactive** (`busy(...)` dans `core.js`). Sans cela, un
double-clic envoie deux fois : la seconde requête se heurte au verrou d'idempotence (`409`) ou à une
ressource déjà supprimée (`404`), et l'écran rend **un toast rouge pour une action qui a pourtant
abouti** — le pire des retours, puisqu'il pousse à recommencer. Les boutons liés à une saisie
(`#send`, « Invoquer », « Exécuter maintenant ») le faisaient déjà chacun à leur façon ; les actions
de carte — « Approuver », « Refuser », « Oublier » — ne le faisaient pas du tout.

**Un bouton répété par ligne porte de quoi le distinguer.** « Oublier », « Groupes », « Examiner »,
« Détail », « Ressources » reviennent une fois par ligne ou par carte : un lecteur d'écran n'entend
sinon que le même mot autant de fois qu'il y a de lignes, sans jamais dire sur quoi il agirait.
Chacun porte donc un `aria-label` qui nomme son sujet — le fait retenu, le topic, l'alerte, la
décision, la connexion MCP.

**Un bouton de rafraîchissement par vue, pas par panneau.** Toutes les vues n'en ont qu'un
(Décisions, Audit, Configuration) ; la vue Technique en avait accumulé un par panneau, soit trois
pour un même geste, au-dessus d'un sondage de fond qui les rafraîchit déjà tous les quinze secondes.
Le bouton restant rafraîchit la vue entière et le dit dans son `aria-label`, faute de pouvoir le
dire par sa position — il est posé dans l'en-tête du premier panneau, comme partout ailleurs.

### Une grille de cartes s'étire, elle ne laisse pas un vide à côté d'une carte seule

`.servers-grid`, `.cards` et `.tiles` posaient `grid-template-columns:
repeat(auto-fill, minmax(Npx, 1fr))`. `auto-fill` calcule combien de colonnes tiennent dans la
largeur disponible et les réserve toutes, qu'elles portent une carte ou non : avec un seul serveur
MCP connecté, la carte occupe la première colonne à sa largeur minimale et le reste de la grille
reste vide — visuellement, une carte étroite dans un coin plutôt qu'étirée sur le panneau.
`auto-fit` calcule les mêmes colonnes mais réduit à zéro celles qui ne portent aucune carte, et le
`1fr` de `minmax()` redistribue l'espace ainsi libéré aux cartes réelles. Les deux se comportent
identiquement dès que les cartes remplissent une rangée ; ils ne divergent que dans le cas justement
le plus visible en usage réel — un agent qui n'a encore qu'un seul serveur MCP branché, l'exemple
même de l'installation par défaut. `.split` et `.kpis-grid` avaient déjà `auto-fit` ; les trois
autres grilles de cartes suivent maintenant la même règle.

### Un tableau qui défile le dit, sans compter sur le chrome du navigateur

`.scroll-x` défilait déjà horizontalement — `overflow-x: auto` suffit — mais rien à l'écran ne le
disait. macOS et la plupart des Chromium masquent la barre tant qu'on n'a pas touché le pavé
tactile ; dans un panneau à moitié de largeur (le tableau compact de la vue d'ensemble, à côté de
« Demande une décision »), la dernière colonne semblait donc simplement coupée au bord.

Deux indices, indépendants l'un de l'autre : `scrollbar-width: thin` (et `::-webkit-scrollbar` en
repli) pose une barre fine mais toujours visible là où le navigateur personnalise le chrome de
défilement ; une ombre peinte avec le contenu tient partout ailleurs, y compris là où ce chrome ne
se laisse pas personnaliser (Safari récent ignore `::-webkit-scrollbar`). Cette ombre superpose
deux dégradés : un halo fixé à l'écran (`background-attachment: scroll`) et un « cache » qui se
déplace avec le contenu (`local`), posé au bord droit du tableau — arrivé en bout de défilement, le
cache glisse par-dessus le halo et l'efface, sans une ligne de JavaScript pour l'observer.

### Le sondage de fond ne réinitialise pas un bloc déjà rendu

`render()`, dans `core.js`, factorise les trois états d'une section asynchrone — chargement,
contenu, erreur — pour la plupart des vues qui s'auto-rafraîchissent (`processes`, `decisions`,
`alerts`, `audit`, la vue Technique). Elle posait le témoin « Chargement… » sur l'hôte avant
*chaque* appel, y compris les sondages de fond toutes les 15 secondes sur un bloc déjà affiché :
ce témoin (`<p class="state loading">`) est plus étroit que le tableau ou la grille qu'il
remplace un instant, d'où un flash régulier qui donnait l'impression que le bloc n'occupait plus
toute la largeur disponible — repéré sur la grille des serveurs MCP de la vue Technique, mais
présent partout où `render()` est appelée en fond.

Le témoin ne s'affiche plus que lorsque l'hôte est encore vide (`!host.firstChild`), c'est-à-dire
au tout premier rendu. Un sondage de fond sur un bloc déjà rendu laisse l'ancien contenu affiché
jusqu'à ce que le nouveau soit prêt, puis les échange en un seul geste — sans état intermédiaire à
montrer.

### L'icône vient de la suite Argos

Argos Supervisor porte l'icône que la suite lui donne : un radar et sa coche de validation humaine. Les
fichiers de `assets/brand/` sont copiés du socle commun
([`ui/dist/brand`](https://github.com/devdownin/Argos/tree/main/ui/dist/brand) du dépôt Argos), en deux
tuiles, claire et sombre, que `.brand-mark` choisit selon le thème. Des SVG sans texte ni police : nets à
toute taille, sans outillage d'image dans la chaîne de build. Un changement d'icône se fait dans le socle,
jamais ici.

### L'historique des conversations est une commodité du navigateur, pas une fonctionnalité du serveur

`ChatMemory` retient les échanges par `conversationId`, sans lister les identifiants connus ni
porter de dimension par principal — avec `kex.agent.api-keys` (plusieurs jetons nommés), rien côté
serveur ne dit quelle conversation appartient à quel jeton. Lister « les conversations récentes »
depuis le serveur exposerait donc les échanges de tout le monde à qui que ce soit d'authentifié,
et ajouter cette dimension pour une liste de confort aurait été disproportionné.

`chat.js` tient à la place un index (`kex.agent.conversations`) et une transcription par
conversation (`kex.agent.conversation.<id>`) dans `localStorage` du navigateur — jamais dans
`sessionStorage`, contrairement au jeton d'API : l'historique doit survivre à la fermeture de
l'onglet, le jeton ne doit pas y survivre. Reprendre une conversation ne rejoue aucun appel : elle
réaffiche la transcription déjà vue dans ce navigateur et continue d'écrire vers le même
`conversationId`, dont la mémoire complète, elle, reste bien côté serveur. Une conversation ouverte
sur un autre appareil ou après un vidage du stockage local reste invisible ici — un manque assumé,
pas une régression : rien de plus n'est inventé.

### La sélection groupée rejoue l'endpoint existant, elle n'en ajoute pas

Approuver ou refuser plusieurs décisions à la fois (vue Décisions) ne crée pas de route « par
lot » côté serveur : chaque décision cochée appelle `POST .../decisions/{id}/approve` (ou
`/reject`) comme le ferait un clic individuel, en parallèle (`Promise.allSettled`). Chaque décision
reste individuellement auditée et protégée par son propre verrou d'état
(`DecisionInProgressException`) : un lot n'a besoin de rien de plus que ce chemin déjà correct, et
un échec partiel se lit dans le résultat (« 1/2 traitée, 1 en échec ») plutôt que d'échouer le lot
entier sur une seule décision déjà tranchée entre-temps.

### Un diff avant/après, pas seulement l'état visé

Confirmer une mise à jour de politique (mode, autonomie, seuils) affichait déjà l'état proposé,
mais jamais ce qui changeait vraiment par rapport à l'existant — un opérateur qui ajuste un seul
champ parmi dix devait deviner les neuf autres depuis sa propre mémoire. `policyDiff` et
`thresholdsDiff` (`supervision.js`) comparent la politique chargée à ce que le formulaire s'apprête
à envoyer et ne listent que ce qui diffère, en `intitulé : avant → après` — les lignes que
`confirmAction` sait déjà afficher, sans nouveau composant. Rien ne change : sans différence, la
politique s'enregistre directement, comme avant.

### Une antisèche de schéma côté client, jamais une seconde autorité

`schemaErrors` (`core.js`) vérifie les arguments d'un appel direct d'outil MCP contre le schéma
JSON que `McpToolInfo.inputSchema` expose, avant l'aller-retour réseau — type, `required`, `enum`,
bornes numériques et longueurs, rien de plus. `$ref`, `allOf`/`anyOf`/`oneOf` et les schémas
composés ne sont pas couverts : les rejeter en silence serait pire que ne pas les vérifier, et le
serveur MCP reste de toute façon la seule autorité sur ce qu'il accepte réellement. Un schéma que
cette antisèche approuve peut encore être refusé côté serveur ; l'inverse — refuser ici ce que le
serveur aurait accepté — ne doit jamais arriver, d'où l'étendue volontairement restreinte.

### Un outil à paramètres se pré-remplit d'un exemple, jamais d'un objet vide

Le panneau d'invocation directe d'un outil MCP posait `{}` dans le champ d'arguments quel que soit
le schéma déclaré, y compris pour un outil dont chaque paramètre est requis — l'opérateur devait
relire le schéma affiché juste au-dessus, deviner la forme attendue, et la retaper à la main avant
le premier essai. `exampleFromSchema` (`core.js`) construit à la place une valeur plausible pour
chaque propriété déclarée : le `example`, les `examples` ou le `default` du serveur priment
toujours quand ils existent, sinon le premier `enum`, sinon une valeur type par type (une chaîne
`"exemple"`, adaptée au `format` connu — date, date-heure, uuid, email, URI — un nombre à son
`minimum` sinon zéro, un objet ou un tableau récursés sur leurs `properties`/`items`). Un outil sans
paramètre (`properties` vide ou absent) garde `{}` : il n'y a rien à y deviner. Cette valeur reste
un point de départ à corriger, jamais une garantie — `schemaErrors` continue de vérifier ce qui part
réellement au clic sur Invoquer, exemple pré-rempli ou saisie manuelle traités à l'identique.

### Un panneau d'invocation ouvert suspend le sondage de fond de sa grille, pas l'inverse

Le résultat d'un appel direct d'outil MCP disparaissait entre 9 et 19 secondes après l'appel, selon
le moment où il tombait dans le cycle de 15 secondes de `REFRESH_MS` (`console.js`) : `servers()`
(`tools.js`) reconstruit `#servers` en entier à chaque sondage de fond comme à chaque clic sur
Rafraîchir, panneau d'invocation ouvert ou non — la grille n'a aucune idée qu'un opérateur est en
train de lire un résultat qu'elle s'apprête à effacer. `paused()`, dans `console.js`, ne le savait
pas non plus : il ne suspend le sondage global que sur un tiroir ou une boîte de dialogue ouverts,
jamais sur ce panneau, une simple `<section>` insérée dans la carte de son serveur plutôt qu'un
composant que la coque connaît.

`servers()` se retire désormais du jeu tant qu'un `.invoke` traîne dans `#servers`, plutôt que
d'apprendre à `paused()` un troisième cas particulier : suspendre tout le sondage de fond de
l'application pour un panneau propre à un seul écran en aurait fait un mécanisme bien plus large que
le défaut qu'il corrige, et rien ne garantit qu'il se referme jamais — la vue Technique reste cachée
tant qu'on ne l'affiche pas, mais son contenu ne se vide pas pour autant en changeant d'écran. Un
panneau qui ne se refermait jamais aurait donc figé cette seule grille pour de bon ; un bouton
Fermer, posé sur les deux panneaux que `tools.js` ouvre (invocation et ressources), rend cette sortie
explicite plutôt que de compter sur le hasard d'un futur clic sur un autre outil.

### Une tendance a besoin d'au moins deux points, jamais d'une droite inventée

`sparkline` (`core.js`) trace les anomalies détectées sur les derniers cycles (`GET
.../cycles`, rendu du plus récent au plus ancien côté serveur — voir `History` — inversé ici pour
un tracé chronologique). En dessous de deux cycles connus, elle rend `null` plutôt qu'un trait :
une tendance sur un seul point n'existe pas, et une valeur par défaut à zéro laisserait croire à
une accalmie qui n'a simplement pas encore été mesurée — le même principe que « une mesure absente
n'est jamais zéro », appliqué à un tracé plutôt qu'à un nombre.

### Deux `.dump` dans le même panneau : le sélecteur qui n'en cible qu'un

Le panneau d'invocation directe d'un outil MCP porte deux blocs `<pre class="dump">` une fois le
schéma affiché : le rappel du schéma (`.dump.muted.schema-hint`) et le résultat de l'appel
(`.dump.result`). Une vérification automatisée qui cible `.invoke .dump` sans plus de précision
tombe sur le premier des deux trouvés dans le document — le rappel de schéma, pas le résultat —
et lit un texte qui a l'air plausible sans être celui qu'on voulait lire. `.dump.result` désigne le
second sans ambiguïté ; le même risque existe pour tout panneau qui affiche plusieurs `<pre
class="dump">` à la fois.

### `.shell` a besoin d'une hauteur définie, pas d'un plancher

`.shell` ne portait qu'un `min-height: 100dvh`. Une grille CSS dont le conteneur n'a qu'un plancher
de hauteur, sans hauteur *définie*, dimensionne ses lignes `fr` sur leur propre contenu plutôt que
sur l'espace qu'il reste à l'écran — c'est le contenu qui commande, pas l'inverse. Concrètement : dès
qu'un tableau dépassait la hauteur visible (Audit, Processus, la liste des serveurs MCP), la ligne
`main` de la grille grandissait avec lui, et c'est **toute la page** qui se mettait à défiler — rail
de navigation et barre du haut compris, ni l'un ni l'autre n'ayant de `position: sticky` ou `fixed`
sur desktop (contrairement au mobile, où ils en ont déjà une, pour la même raison). L'opérateur
perdait la navigation, le statut de l'agent et « Exécuter maintenant » exactement au moment de
parcourir une longue liste — l'usage le plus courant de ces écrans. `overflow: auto` était déjà posé
sur `main`, mais ne pouvait jamais s'activer faute de hauteur bornée en amont : un enfant de grille
en overflow non visible ne force sa ligne à grandir que si cette ligne peut encore grandir, jamais au
détriment d'une taille de conteneur déjà fixée. `height: 100dvh` fixe cette taille ; `main` redevient
le seul conteneur qui défile.

Effet de bord corrigé avec : `main` ne réinitialisait jamais son défilement au changement de vue —
seul un attribut `hidden` change, ce n'est pas un nouveau document. Quitter un long tableau scrollé
ouvrait donc l'écran suivant déjà scrollé, son en-tête hors champ. `route()`, dans `console.js`, remet
`main.scrollTop` à 0 à chaque changement de vue.

### Un toast se ferme d'un geste, et se tait sous la souris

Un toast n'avait ni bouton de fermeture ni pause au survol : sa minuterie tournait sans savoir qu'on
était en train de le lire, action associée comprise, et il pouvait disparaître pendant qu'on
l'attrapait à la souris. `toast()`, dans `core.js`, ajoute un bouton `.toast-close` à chaque toast et
suspend sa minuterie tant que le pointeur reste dessus — le temps déjà écoulé est conservé, pas
remis à zéro, pour ne pas prolonger indéfiniment un toast qu'on survole par inadvertance.

### Le plus ancien toast cède la place, il ne s'empile pas indéfiniment

Une rafale d'actions — approbation groupée sur plusieurs décisions, plusieurs échecs à la suite —
empilait les toasts sans limite, au point de couvrir une bonne partie de l'écran. `toast()` retire
maintenant le plus ancien avant d'en afficher un cinquième (`MAX_TOASTS` dans `core.js`), sans se
soucier de sa minuterie propre : la retirer du DOM suffit, et sa minuterie déjà posée finira par
tenter de la retirer une seconde fois sans effet — `Node.remove()` sur un nœud déjà détaché ne fait
rien.

### Le composer grandit avec son contenu, même posé par script

`#prompt` grandit déjà à la saisie (`input` sur le champ). `prefill()`, dans `chat.js`, pose un
brouillon par script depuis une alerte ou un processus (paramètre `draft` de l'URL) sans jamais
déclencher cet événement : un brouillon de plusieurs lignes restait coincé dans une zone d'une seule
ligne tant que l'opérateur n'avait pas lui-même tapé un caractère. `resizeComposer()` factorise le
calcul et se déclenche aussi bien à la saisie qu'au préremplissage — et à la remise à zéro du champ
après l'envoi, qui appelait la même paire de lignes séparément.

### Le fil de conversation ne force le bas que si on y était déjà

Le gestionnaire du jeton de flux (`event.name === 'token'`, dans `sendStreaming`) forçait
`transcript.scrollTop = transcript.scrollHeight` à chaque jeton reçu, sans condition. Remonter lire
un message précédent pendant que la réponse continuait de s'écrire ramenait donc la vue en bas au
jeton suivant, rendant la lecture impossible en pratique — l'utilisateur perdait sa position à
chaque caractère reçu du modèle. Le défilement automatique ne se redéclenche désormais que si le fil
était déjà proche du bas (`nearBottom()`, un seuil de 56 px) **juste avant** ce jeton : la mesure se
prend avant d'ajouter le texte, parce qu'une fois ajouté `scrollHeight` a déjà grandi et ne dit plus
rien de la position antérieure.

Cette règle ne vaut plus que pour le panneau contextuel. Dans la Conversation, la question envoyée monte
en haut et la réponse s'écrit dessous, sans suivre la fin : on lit depuis le début. Faire défiler arrête
ce suivi jusqu'à la question suivante (`followQuestion`, `keepQuestion`).

### Qui approuve n'est pas qui propose

La revue d'une compétence exige `ADMIN`. La proposer n'exige rien de plus que de converser — chaque
échange réussi en propose une — et celles que la boucle d'apprentissage tire des refus appartiennent
à l'opérateur dont les verdicts les ont provoquées, un rôle `OPERATOR` par définition : refuser une
décision ne demande pas davantage.

`SkillsService.review` cherchait pourtant l'entrée sous l'identité de l'appelant, le contrôleur lui
passant le principal authentifié comme propriétaire. Approuver supposait donc d'être à la fois le
propriétaire **et** administrateur. Aucune clé `OPERATOR` ne l'est : les compétences issues de refus
étaient structurellement inapprouvables, et restaient `PENDING` à vie. La boucle ne pouvait jamais se
refermer.

Le propriétaire se résout désormais par l'identifiant — `LearningRepository.ownerOf` — et la
transition reste atomique sur `(owner, id, PENDING)` : cette résolution ne fait que dire à qui
l'entrée appartient, elle ne relâche aucune garantie. Une entrée supprimée entre les deux appels fait
échouer la revue comme une entrée inconnue.

La compétence reste celle de son propriétaire : c'est son contexte qu'elle enrichit une fois
approuvée, et l'acteur garde trace de qui a tranché. Corollaire nécessaire : rejeter exige `ADMIN`
comme approuver. Une revue qui porte sur n'importe quel propriétaire et ne demanderait qu'`OPERATOR`
d'un côté laisserait vider la file de revue d'une autre équipe.

### La revue reste transverse aux locataires, par choix assumé — et se découvre désormais

L'axe locataire (voir plus haut) cloisonne mémoire, charte et bibliothèque de compétences par
défaut. La revue d'une compétence y échappe volontairement : elle continue de porter sur n'importe
quel propriétaire, pas seulement ceux du locataire de l'administrateur qui approuve.

L'alternative — exiger que les deux coïncident — romprait exactement ce que la section précédente
vient de corriger. Sans locataire déclaré, une clé nommée est son propre locataire : un `ADMIN`
nommé `admin` et un `OPERATOR` nommé `ops-console` ne partagent jamais le même locataire par
défaut, quelle que soit la déclaration `api-key-tenants`. Restreindre la revue au même locataire
rendrait donc inapprouvable, par défaut, exactement ce que `ownerOf` a été introduit pour rendre
approuvable — le même blocage, revenu par une autre porte.

La revue reste donc un geste d'administration à portée de plateforme, au même titre que la gestion
des serveurs MCP ou la base de connaissance unique — pas une donnée de locataire. Ce qui manquait
réellement n'était pas une restriction, mais une façon de *trouver* ce qu'on a le droit de
trancher : `GET /api/agent/skills/review-queue` (`ADMIN`) liste tout ce qui est `PENDING`, tous
propriétaires confondus, du plus ancien au plus récent — là où il fallait auparavant lire un
identifiant dans l'audit, entrée par entrée, sans jamais savoir combien il en restait.

### Le rappel de messagerie apprend l'interactivité native de Slack

`InboundApprovalController` (`POST /api/agent/channels/callback`) existe pour qu'un opérateur
d'astreinte approuve depuis son téléphone sans ouvrir de navigateur. Mais jusqu'ici, rien de ce que
`SlackChannelAdapter` postait ne pouvait déclencher cet appel : le seul bouton envoyé était
« Examiner dans Argos Supervisor », un lien vers la console — exactement la friction que la route existe pour
éviter.

`SlackInteractivityController` (`POST /api/agent/channels/slack/interactivity`) reçoit le clic
d'un bouton Approuver/Refuser. Une route de plus, pas une extension de l'existante : le format du
corps (formulaire, un seul champ `payload` portant du JSON encodé) et l'algorithme de signature
sont ceux que Slack documente pour son mécanisme d'interactivité — base signée `v0:<horodatage>:
<corps>`, résultat préfixé `v0=` — et diffèrent de ceux d'`InboundSignature`. Les confondre
laisserait une signature calculée pour l'une validée avec le secret de l'autre ;
`SlackRequestSignature` est une classe séparée pour cette raison précise.

Les deux routes partagent en revanche `channels.inbound.operators` : c'est la même question, qui a
le droit de décider sans bearer, quel que soit le transport par lequel la demande arrive. Un
identifiant Slack absent de cette table est refusé, jamais rattaché à un acteur générique — même
raison que pour l'entrée générique.

Rien de ceci ne s'active en se contentant d'ajouter un webhook. `channels.slack-signing-secret` est
une propriété distincte de `slack-webhook-url` : elle vient de Slack lui-même, à la création de
l'App, une fois « Interactivity & Shortcuts » activée avec une URL de requête — un webhook entrant
seul ne la porte pas. Sans elle, `SlackChannelAdapter` continue de n'envoyer que le lien vers la
console, exactement comme avant que cette capacité existe.

**Teams reste volontairement lié à la console, pas à un bouton.** L'action `Action.Submit` d'une
Adaptive Card ne livre nulle part sans une inscription complète au Bot Framework — une identité
Azure AD, un canal de messagerie enregistré — bien au-delà d'un webhook entrant. Ce n'est pas un
manque laissé ouvert : c'est la limite réelle d'un webhook Teams, dite ici plutôt que contournée
par un flux qui semblerait fonctionner sans jamais avoir été vérifié contre un vrai tenant.

`SlackInteractivityWiringTest` vérifie un point que rien d'autre ne peut prouver : que le corps brut
traverse intact la chaîne de filtres réelle — sécurité comprise — pour un
`Content-Type: application/x-www-form-urlencoded`. Un filtre qui lirait `getParameter()` avant le
contrôleur consommerait le flux et viderait `@RequestBody` ; aucun appel direct à la méthode du
contrôleur ne l'aurait révélé.

### La console apprend qui elle regarde, et ce que l'agent sait au-delà de son prompt

Trois fonctionnalités livrées début — la revue transverse, la curation, la charte — n'avaient
d'écran nulle part : approuver une compétence, la retirer ou lire ce que la charte dit ne se
faisait qu'à l'API. L'onglet « Gouvernance » de la vue Agent les réunit, plutôt que de les
disperser en trois entrées de navigation pour une question unique — que peut dire l'agent de plus
que son prompt système, et qui l'a autorisé.

**`GET /api/agent/whoami` n'existait pas non plus.** Un opérateur pouvait déclarer un locataire par
clé sans jamais voir, depuis la console, à quel locataire *sa propre* clé appartenait — la seule
façon de le savoir était de lire `application.yml` ou de suivre une charte jusqu'à son auteur dans
l'audit. La route rend l'acteur, le locataire et les rôles du principal courant ; ouverte à `CHAT`
comme aux autres rôles, parce que lire sa propre identité n'est pas un privilège de plus que
converser. L'étiquette qu'elle alimente vit dans le menu du jeton, à côté de « Jeton actif » — pas
un nouvel écran, le même endroit où le jeton se gère déjà.

**Un piège que le premier jet a raté.** `onCredentialChange` ne se déclenche que sur un appel à
`credentials.set(...)` ; le jeton relu depuis `sessionStorage` au chargement de la page n'y passe
jamais. Sans un appel direct à `whoami()` dans le bloc de démarrage, l'étiquette serait restée
vide indéfiniment pour quiconque revient sur un onglet déjà ouvert — exactement le genre de défaut
que seul un rechargement réel, pas un premier essai après connexion, révèle.

**La revue reste ce qu'elle a toujours été : transverse.** La file (`#skills-review-queue`)
n'affiche aucun filtre par locataire — voir « La revue reste transverse aux locataires » plus haut
pour pourquoi ce n'est pas un oubli. Approuver ou rejeter y reste un geste d'administration, sans
motif de saisie : `confirmAction` couvre le chemin nominal avec un motif fixe
(« Approuvée/Rejetée depuis la console »), comme les décisions de supervision le faisaient déjà.

**Retirer, en revanche, exige un motif — et `confirmAction` ne savait pas en demander un.**
`SkillsService.retire` refuse un motif vide côté serveur ; aucun dialogue de la console n'avait de
champ de saisie libre avant celui-ci. `confirmAction({ reasonLabel, reasonRequired })` ajoute un
`<textarea>` au dialogue partagé plutôt que d'en créer un second : la promesse rend `{ confirmed,
reason }` seulement quand `reasonLabel` est fourni, un booléen sinon — un opt-in qui ne change rien
pour la douzaine d'appelants existants qui ne passent jamais ce paramètre.

**Le piège qui serait passé inaperçu sans le test navigateur.** `#confirm-accept` et le bouton
Annuler partagent le même `<form method="dialog">` ; un `<textarea required>` bloque la validation
native du formulaire entier, Annuler compris, à moins que ce bouton précis porte
`formnovalidate`. Sans lui, un motif de retrait vide aurait empêché jusqu'à l'abandon de l'action —
`SlackInteractivityWiringTest` avait déjà montré, pour une autre raison, qu'un défaut de ce genre
ne se découvre qu'en conduisant un vrai navigateur, jamais en relisant le code.

**Un second piège, cette fois dans le test lui-même.** La première version attendait
`page.waitForSelector('dialog#confirm:not([open])')` pour confirmer la fermeture après Annuler —
un sélecteur qui matche bien un dialogue fermé, mais que l'état « visible » implicite de
`waitForSelector` ne peut jamais satisfaire, puisqu'un `<dialog>` sans `open` devient `display:
none`. Le formulaire se fermait correctement à chaque essai ; seule l'attente échouait,
systématiquement, ce que des exécutions répétées avec un état propre ont fini par isoler en
instrumentant chaque étape jusqu'à trouver laquelle bloquait réellement. La correction attend la
disparition du dialogue (`{ state: 'hidden' }`) sur le sélecteur positif, jamais sur sa négation.

### Une compétence a une portée, et se rejoue avant d'être tranchée

Deux constats tirés de *Harness²* (arXiv 2610.14224), qui améliore un harness d'agent sans vérité
terrain : séparer les modifications *invariantes* (planification, vérification, usage des outils) de
celles *de domaine* est ce qui pèse le plus dans son ablation, et une modification ne se retient que
sur un écart de comportement observé dans des conditions identiques. La bibliothèque de compétences
manquait des deux.

**La portée.** Un seul plafond (`injected`, trié par fraîcheur d'approbation) laissait une procédure
de lag approuvée hier évincer « toujours citer la couverture », approuvée le mois dernier et utile à
toutes les conversations. `SkillScope` sépare les deux : `INVARIANT` sous `invariant-injected` dans
toute conversation, `DOMAIN` sous `injected` et seulement quand la demande touche l'un de ses
`triggers`. `SkillsService.injectable` est la seule sélection — le contexte durable comme le rapport
de curation la lisent, pour qu'ils ne puissent pas diverger. Une compétence antérieure garde
`scope = NULL` en base (V8) et se lit `DOMAIN` sans déclencheur : exactement l'injection d'avant.

Le déclencheur est déterministe et sans modèle — minuscules, sans accents, en début de mot — pour la
même raison que le curateur compare les titres plutôt que les contenus : un rapprochement jugé par le
modèle ne serait pas reproductible d'une conversation à l'autre.

**Le rejeu.** Un réviseur approuvait sur la preuve textuelle de la proposition, sans savoir si la
procédure changeait quoi que ce soit. `SkillProbeService` exécute une même demande deux fois, en
parallèle — pour qu'un lag qui bouge entre deux exécutions séquentielles ne passe pas pour un effet
de la compétence —, la candidate injectée par `injectable` comme si elle venait d'être approuvée.
L'écart se joint à l'entrée (`probes`, cinq retenus) ; aucun verdict n'est calculé, conformément à
l'article lui-même : la stochasticité de l'exécution et les biais communs aux deux passages
limitent ce qu'un écart prouve. Un sélecteur « la meilleure des deux » par un juge modèle aurait
été un chiffre non reproductible de plus.

Ce que le rejeu peut affirmer, en revanche, se mesure. *Harness²* classe chaque modification
`helped`, `hurt`, `no observed effect` ou `confounded`, et préfère `confounded` dès qu'une seule
exécution porte l'écart. Argos Supervisor en garde la partie déterministe : `SkillProbe.Reading` dit si l'écart est
lisible (`CONFOUNDED`, `NO_OBSERVED_EFFECT`, `STABLE_DIFFERENCE`), jamais s'il est bon — `helped` et
`hurt` demanderaient un juge. `CONFOUNDED` l'emporte sur tout écart : une passe unique, une candidate
de domaine non lue à chaque passe ou des échecs épars empêchent d'attribuer l'écart à la procédure.
Les jetons restent hors de la qualification : sans seuil fondé, toute variation passerait pour un
effet.

La demande à rejouer, enfin, n'est plus inventée par le réviseur. Une question qui ne touche aucun
déclencheur n'indexe même pas la candidate, et le rejeu concluait à l'absence d'effet d'une compétence
que le modèle n'avait jamais pu lire. `ProbeSuggestion` la tire de l'origine — l'objectif entier d'une
tâche vérifiée (la première ligne de la procédure, le titre étant tronqué), ou les processus visés par
les refus, qui sont les déclencheurs de la règle — et la console la pré-remplit sans l'imposer.

*Harness²* rappelle enfin que le texte toujours présent est la forme la plus chère d'une consigne :
il entre dans chaque échange, que la demande en ait besoin ou non, et pousse le modèle vers le
plafond de sortie. Le plafond `invariant-injected` bornait un nombre, pas un poids — trois invariantes
de 3 000 caractères plus une charte de 8 000 passaient sans un mot. `SkillCuration.AlwaysOn` mesure
le prompt système et le contexte durable avec `LongTermMemoryService.durable` lui-même, pour que le
compte ne diverge jamais de ce que le modèle reçoit, et le rapporte à `always-on-budget`. Le
dépassement est signalé, jamais corrigé : tronquer une invariante changerait en silence ce qu'un
humain a approuvé.

Le rejeu seul, enfin, ne voyait qu'une compétence à la fois, quand l'article compose ses candidats
avant de retenir un harness. Deux procédures approuvées le même jour peuvent se contredire, ou
dépasser ensemble un plafond et évincer une approuvée — rien ne le montrait avant que ce soit fait.
`SkillProbeService.probeTogether` rejoue la demande avec toutes les candidates à la fois, au même
coût qu'un rejeu seul. L'écart est joint à chacune mais qualifié `CONFOUNDED` : mesuré à plusieurs,
il ne s'attribue à aucune, et l'article lui-même réserve `confounded` à ce cas. Les évictions
(`evicted`, `displaced`) sont calculées par `SkillsService.injectable`, la sélection même du prompt,
pour tout rejeu, seul ou groupé : elles sont déterministes et précèdent l'exécution.

L'article tient enfin une bibliothèque d'expérience : ce qui a été retenu, et pourquoi. Argos Supervisor avait le
pourquoi — le motif de chaque rejet et de chaque retrait — mais ne s'en servait jamais : un texte
déjà rejeté repartait en revue, et une procédure de tâche vérifiée, dont le texte change à chaque
exécution, revenait sans que le réviseur sache qu'il l'avait déjà écartée. `SkillsService.propose`
refuse désormais un texte identique à une décision `REJECTED` ou `RETIRED`
(`SkillAlreadyJudgedException`), et `precedents` rappelle celles prises sous le même titre. Le
rapprochement reste textuel et déterministe : juger que deux procédures « disent la même chose »
demanderait le modèle, donc un verdict non reproductible.

Le même article sélectionne parmi des candidats anonymes et mélangés, en rappelant que retenir la
sortie du harness non modifié est une issue valable. Le réviseur humain d'Argos Supervisor avait le biais
inverse sous les yeux : chaque réponse portait son côté, et il avait souvent proposé la compétence
lui-même. `blind-review.js` tire au sort l'ordre des deux réponses de chaque passe et ne révèle le
côté qu'après le choix, qui ne se refait pas. Le choix n'est pas persisté : une préférence de lecture
n'est ni une mesure ni une approbation, et la faire peser dans `reading` y ferait entrer un juge.

Ce que l'article fait et qu'Argos Supervisor ne reprend pas : réécrire seul le prompt système et les garde-fous.
Ici la surface modifiable reste la bibliothèque de compétences, et tout passe par une approbation
humaine nommée.

Le rejeu appelle réellement le modèle et les outils : `ADMIN`, allowlist de configuration
(`probe.read-only-tools`, vide par défaut, donc éteint), et `AgentService.probe` ne nourrit pas la
mémoire long-terme — sans cela, chaque rejeu aurait déposé deux résumés `UNVERIFIED` parmi ceux des
vraies conversations — et purge la fenêtre de conversation, dont personne ne connaît l'identifiant.

### Un index plutôt que des procédures recopiées, et ce qu'il permet enfin de mesurer

Cinq procédures de 3000 caractères pesaient dans chaque prompt, utiles ou non à la demande. Comme la
bibliothèque de *Harness²*, qui expose un index consulté à la demande, le contexte durable ne liste
plus une compétence de domaine que par une ligne ; `read_skill` en rend le texte. L'outil est
construit pour chaque demande à partir de l'index de cette demande : il n'interroge jamais le dépôt,
si bien qu'aucun identifiant inventé n'atteint un autre locataire ou une compétence en attente.

Deux exceptions, et chacune a sa raison. Une invariante reste recopiée : elle vaut pour tout échange,
et la faire lire d'abord, c'est risquer qu'elle ne le soit jamais. Une tâche à allowlist vide ne
peut appeler aucun outil : un index y serait une procédure perdue, d'où le retour au texte complet.
`read_skill` reste hors de l'allowlist des tâches pour la même raison — il ne lit que ce que le
prompt annonce déjà.

Le gain annexe est une mesure que le curateur n'avait pas : combien de fois une procédure a été
ouverte. C'est un plancher d'usage, rien de plus — une lecture ne dit pas que la procédure a aidé.
Le rejeu, de son côté, dit enfin si la candidate a été lue ; il répète chaque côté jusqu'à trois
fois et ne retient comme écart que ce qui tient à chaque passe. Les rapports d'évaluation portent
le coût à côté du score, comme l'article publie le nombre d'étapes à côté de chaque résultat, et
comparent deux harnesses avec le même modèle.

### Une anomalie cite la mesure qui la fonde

Le cas d'étude de *Harness²* tient en une faute de méthode : des chiffres jamais rapprochés de leur
source. Le cycle de supervision avait la même faille sous une autre forme — une anomalie se
contentait d'observations en texte libre, et rien ne vérifiait qu'un outil les avait rendues. Le
modèle pouvait donc ouvrir une alerte, voire une décision, sur une valeur qu'il n'avait pas lue.

Chaque observation porte désormais `tool`, le nom de l'outil dont le résultat la contient.
`CycleAnalysis.findings` ne retient une anomalie que si l'une de ses observations cite un appel
enregistré par `ToolCallRecorder` et abouti — un appel en échec n'a rien mesuré. Le nom court
(`kex_consumer_lag`) ou préfixé (`kafka-explorer__…`, `alt_<n>_…`) suffit ; un suffixe quelconque, non,
les noms d'outils contenant eux-mêmes des `_`. L'anomalie écartée ne déclenche ni alerte ni décision
mais reste dans le déroulé du cycle, et un processus que le modèle classait en `WARNING` ou `ERROR` sur
la seule foi de telles anomalies redevient `UNKNOWN`. C'est la règle « un état illisible vaut
`UNKNOWN` », appliquée à une affirmation sans mesure. Le contrôle est déterministe et ne demande aucun
second appel au modèle.

## Ce que les tests couvrent

| Test | Ce qu'il verrouille |
|---|---|
| `McpStreamableHttpIntegrationTest` | Le transport MCP réel, bearer compris, sur un serveur HTTP monté dans le test |
| `ApiSecurityTest` / `…UnconfiguredTest` | 401 / 200 / 503, et la sonde de santé jamais bloquée |
| `McpToolCatalogTest` | Introspection, appel, ressources, serveur injoignable, capacité absente |
| `AgentServiceTest` | Propagation du `conversationId` à l'advisor de mémoire, plafond de durée des deux chemins (dont un flux qui débite sans se taire), purge d'une conversation que l'échec rend inatteignable, jetons et motif d'arrêt rendus |
| `AgentControllerTest` | Contrat HTTP des 10 routes |
| `SharedMemoryProfileTest` | Le profil `shared-memory` remplace bien le dépôt en mémoire |
| `KexAgentApplicationTests` | Le contexte démarre sans aucun serveur MCP configuré |
| `ConsoleTest` | La console est servie sans jeton, n'ouvre ni `/api/**` ni le `POST`, et appelle les routes qui existent |
| `KafkaViewServiceTest` | La traduction des outils sur des charges utiles conformes à la forme réelle d'Explorer : mesure absente jamais lue comme zéro, verdict repris tel quel, serveur injoignable rendu en vue vide motivée |
| `SupervisionCycleIntegrationTest` | Le cycle jusqu'à un appel d'outil MCP réel : contexte Spring complet, transport streamable-HTTP, bearer, audit. Seul le modèle est simulé |
| `SupervisionServiceTest` | Autonomie, seuil de confiance, expiration, pause, cycle en échec, péremption des données |
| `CycleAnalysisTest` | Ce qui arrive quand le modèle rend autre chose que le schéma demandé, et l'asymétrie de la couverture : un `OK` partiel devient `UNKNOWN`, une erreur partielle reste une erreur |
| `SupervisionControllerTest` | Contrat HTTP du Control Center, dont 409 sur conflit d'état et 404 sur décision inconnue |
| `McpToolCatalogTest` (résilience) | Réessai sur un serveur MCP explicitement injoignable, puis fail-fast une fois le disjoncteur ouvert, isolation du disjoncteur par connexion, jauge de disponibilité, agrégation des métriques par outil |
| `McpHealthCheckSchedulerTest` | Le sondage périodique retente bien l'initialisation des clients muets |
| `McpBearerTokenCustomizerTest` | Filtrage par préfixe, et avertissement au démarrage sur une entrée mal renseignée |
| `SupervisionScheduleConsistencyCheckTest` | Avertissement quand `kex.agent.supervision.schedule.enabled=true` sans le profil `shared-memory` |
| `AgentServiceTest` / `AgentControllerTest` (disjoncteur) | Le disjoncteur `agent-model` ouvre après plusieurs pannes du fournisseur ; `CallNotPermittedException` rend `503` |
| `McpTraceContextCustomizerTest` | Propagation du contexte de trace courant sur les appels MCP, rien hors d'une trace en cours |
| `ApiKeyAuthFilterTest` | Principal nommé par jeton, jeton historique, jeton inconnu ou en-tête absent |
| `ApiKeyPrincipalTest` | Deux opérateurs nommés distincts dans l'audit de supervision |
| `LlmProviderTest` (cache) | Le préfixe de propriété du cache Anthropic est le bon, jusqu'au `ChatModel` réellement construit |
| `ModelJudgmentEvalTest` *(`@Tag("eval")`, hors `verify`)* | Trois jugements du modèle configuré, à la main sur un vrai appel au fournisseur : couverture incomplète recopiée plutôt que masquée, mesure absente non lue comme un zéro, verdict d'outil suivi plutôt qu'un chiffre réinterprété |
| `RecordingToolCallbackProviderTest` (balisage) | Chaque résultat d'outil part balisé `<tool_result untrusted>`, y compris sans collecteur et sur l'appel à un seul argument |
| `RateLimitTest` (par clé) | Deux clés nommées ont chacune leur seau ; l'une épuisée n'affame pas l'autre |
| `SupervisionServiceTest` (verrou, trace, disjoncteurs) | Une seconde approbation concurrente échoue avec `DecisionInProgressException` sans exécuter deux fois l'action ; `AuditEntry.traceId` reprend la trace en cours ou reste `null` hors d'une trace ; `AgentStatus.circuitBreakers` liste les disjoncteurs connus |
| `JdbcAuditRepositoryTest` | Le SQL et le mappage d'une ligne d'audit, sur H2 |
| `SharedSupervisionAuditTest` | Le profil `shared-memory` bascule bien l'audit sur `JdbcAuditRepository`, et une entrée écrite s'y relit |
| `MemoryServiceTest` | La garde d'écriture : contenu vide ignoré, souvenir tronqué au-delà de `max-content-length`, le plus ancien évincé au-delà de `capacity`, un souvenir périmé n'est plus relu ; la supersession : une correction sort le fait devenu faux, un `replaces` inconnu ou déjà remplacé le dit sans perdre le nouveau fait ; et la suppression : `forget` rend l'entrée supprimée, un identifiant inconnu lève `UnknownMemoryException` |
| `MemoryToolsTest` | `remember_fact` et `recall_facts` se répondent l'un à l'autre, l'identifiant rendu permet de corriger un fait, l'appel fonctionne sans identité de conversation et se chronomètre quand un collecteur est présent |
| `JdbcMemoryRepositoryTest` | Le SQL, le mappage d'une ligne, la borne de capacité et la supersession côté base, sur H2 |
| `BoundedChatMemoryTest` | Un message relu est coupé au-delà de `max-message-characters`, la coupe est dite dans le texte, un message court reste intact, lecture et purge restent déléguées |
| `MemoryControllerTest` | Contrat HTTP de la lecture et de la suppression : 204 sur suppression, 404 sur identifiant inconnu sans rien auditer, l'audit porte le contenu supprimé |
| `SharedMemoryRepositoryTest` | Le profil `shared-memory` bascule bien la mémoire long-terme sur `JdbcMemoryRepository`, un souvenir écrit s'y relit, et une suppression par un opérateur rejoint l'audit de supervision sur la même base |
| `SupervisionSchedulerTest` | Le verrou en base sur H2 : un cycle part quand il est libre, aucun quand une autre réplique le tient, reprise à l'expiration, relâché dès la fin du cycle plutôt qu'au plafond, y compris quand le cycle lève |
| `WebhookNotifierTest` | Contre un vrai serveur HTTP : succès, webhook qui refuse, absence de configuration sans appel réseau |
| `TokenBudgetServiceTest` | Illimité à zéro, épuisement au plafond configuré, usage absent jamais compté, remise à zéro le lendemain |
| `SupervisionServiceTest` (NOTIFY sans outil, budget, durcissement automatique) | Le repli webhook de NOTIFY et son échec ; un cycle non exécuté et l'état dégradé quand le budget est épuisé ; le plancher d'une capacité relevé après des refus majoritaires, jamais avec trop peu de verdicts ou une pertinence suffisante |
| `ThresholdsTest` | `withOverrides` : un champ omis hérite du seuil global, un champ déclaré remplace le sien seul |
| `SupervisionServiceTest` (maintenance) | Une fenêtre tait l'alerte et la décision sans fausser l'état relevé ; levée avant terme, les décisions repartent ; processus inconnu refusé ; l'aperçu liste les fenêtres actives |
| `SupervisionServiceTest` (incidents corrélés) | Trois processus distincts en anomalie au même cycle forment un incident ; deux n'y suffisent pas |
| `SupervisionServiceTest` (simulation, connaissance, seuils par processus, historique) | Une capacité sans outil lié se résout en `SIMULATED` quand demandé ; une note de connaissance citée se retrouve sur l'alerte ; un processus avec seuils propres les récite dans le prompt ; l'historique d'un processus suit son état à travers les cycles, refusé pour un processus inconnu |
| `CycleAnalysisTest` (`knowledgeReference`) | Une note citée est reprise telle quelle ; son absence reste absente, jamais inventée |
| `SupervisionControllerTest` (maintenance, historique) | Déclaration et levée d'une fenêtre, 404 sur un processus inconnu, contrat HTTP de la tendance par processus |

## Plans et exécution vérifiable

Le parcours [tâches durables](DURABLE-TASKS.md) persiste plan, approbation, version et résultats
avant chaque effet. Les états de [vérification d’action](ACTION-VERIFICATION.md) complètent
`EXECUTED` historique : action acceptée, résultat confirmé, postcondition échouée ou preuve
indéterminée. Les [contrôles des outils](TOOL-CONTROLS.md) s’appliquent avant invocation et
réservent les réessais aux lectures explicitement déclarées. Le prompt de gouvernance est
conservé quand les procédures et souvenirs sont ajoutés au contexte. Les outils sont exposés
par requête, sans catalogue par défaut qui contournerait une sélection vide.

## Évolution A2A v1.0.1 (Lot A — ADR)

L'intégration du protocole **A2A (Agent2Agent)** cible la spécification **A2A v1.0.1 (26 mai 2026)**
sur le binding **JSON-RPC 2.0 sur HTTP + SSE** (sans push webhooks en P0). La feuille de route, la
matrice de conformité et le mapping des états figurent dans [`A2A-ROADMAP.md`](A2A-ROADMAP.md).

Décisions actées avant le Lot B :

- **Zéro moteur parallèle** : le cycle de vie A2A (`TASK_STATE_*`) s'appuie sur `DurableTask`
  (`execution/`) et `WorkspaceRequest` (`workspace/`) ; la gouvernance, les budgets, l'audit et les
  approbations humaines réutilisent `SupervisionPolicy`, `ToolInvocationPolicy`,
  `TokenBudgetService`, `McpGovernedDecisionService` et `AuditChain`.
- **Implémentation Spring MVC native en P0** : client et serveur A2A s'appuient sur Spring MVC,
  Jackson et `json-schema-validator` (déjà présents, comme `KexMcpServerController`) derrière une
  frontière interne stable afin de maîtriser directement SSRF, redirections, `SecurityConfig` et
  surface SBOM/Trivy.
- **Sécurité et démarrage paresseux** : aucun appel réseau A2A au démarrage ; endpoints exposés sous
  `/api/agent/a2a/**` derrière `kex.a2a.server.enabled=false` ; `/.well-known/agent-card.json`
  expurgé de toute topologie interne ; double persistance fichier chiffré (`/var/lib/kex`) +
  PostgreSQL/Flyway (`shared-memory`, `baseline-version: "0"`).
- **Garde-fous dès P0** : anti-boucles (`correlationId`, `hopCount`, `visitedAgents`, `maxDepth=1`
  par défaut), disjoncteur Resilience4j dédié par agent (`a2a-agent-<id>`), enveloppe
  `UntrustedText` sur tout message ou artefact distant, et règles strictes `UNKNOWN`/`PARTIAL`
  (mesure absente jamais lue comme zéro, branche en échec interdisant un verdict global `OK`).
- **Ancrage UX sans inflation de navigation** : intégration dans les vues existantes (*Intégrations*,
  *Tâches*, *Activité*, *Cockpit incident*, *Agent*, *Décisions*, *Audit*) et langage métier sans
  jargon protocolaire dans `/app`.

### Ce que l'audit du 2 décembre 2026 a changé à ces décisions

Les décisions ci-dessus décrivaient une intention ; l'audit du client et du serveur (PRs #289 à
#293) les a confrontées au code, et trois d'entre elles ne tenaient pas.

- **« Zéro moteur parallèle » n'est pas l'état réel.** Les délégations ont leur propre cycle
  (`A2aDelegationRecord`, `A2aTaskLifecycleService`) et ne gardent d'une `WorkspaceRequest` ou d'une
  `DurableTask` que l'identifiant. Le choix est maintenu — un cycle de vie A2A n'a pas la forme d'une
  tâche durable locale — et la feuille de route le dit désormais.
- **La gouvernance ne passe pas par une décision `PENDING_APPROVAL`.** Le serveur n'a aucun chemin
  d'écriture ; côté client, A2A ne déclare pas les effets de bord d'une compétence distante. La
  délégation est donc traitée en lecture, admise par `A2aCapabilityPolicy`, et ne pas approuver un
  agent capable d'agir reste une règle d'exploitation.
- **« A2A v1.0.1 » se vérifie contre le `a2a.proto`.** Les noms de méthode étaient ceux de la 0.3 et
  le flux vivait à une URL que la spécification ne connaît pas. Le binding JSON-RPC suit désormais la
  v1.0 (méthodes, `StreamResponse`, `A2A-Version`, codes du §5.4), les anciens noms restant servis
  pour les Argos Supervisor ≤ 0.43. Le détail et ce qui reste ouvert sont dans
  [`A2A-ROADMAP.md`](A2A-ROADMAP.md#10-état-vérifié-au-2-décembre-2026).


## MCP 2026-07-28 : deux époques côte à côte (ADR)

**Contexte.** La révision 2026-07-28 du protocole supprime `initialize` et la session : chaque requête
porte sa version et ses capacités, `server/discover` remplace la poignée de main. Spring AI 2.1.0 sait la
parler, mais son serveur ne la sert qu'*à la place* de l'ancienne, et son générateur de noms d'outils
préfixe la connexion là où celui de 2025 rend le nom simple.

**Décisions.**

- **Les deux époques coexistent, partout.** Le serveur MCP d'Argos Supervisor sert 2025-11-25 et 2026-07-28 sur le
  même point d'accès, choisis par `MCP-Protocol-Version` (`KexMcpServerController`) ; côté client, le
  protocole se choisit par connexion (`protocol: MODERN`), `LEGACY` par défaut. Basculer d'un coup aurait
  coupé tout client ou tout serveur encore en 2025, c'est-à-dire presque tous.
- **Le catalogue ne sait pas quelle époque parle un serveur.** `McpCatalogClient` reprend les noms et les
  types du client 2025, `ModernCatalogClient` convertit à la frontière. Supervision, vues Kafka, tâches,
  disjoncteurs et cache des lectures n'ont rien à apprendre.
- **Un outil garde son nom.** Les règles d'outils, les listes des tâches et les compétences y sont
  écrites : un renommage au changement de protocole les aurait rendues muettes sans erreur.
  `ConnectionTrackingToolNames` sert les deux générateurs.
- **Ce que le serveur dit de ses outils ne fait que restreindre.** Un `readOnlyHint: false` ou un
  `destructiveHint: true` explicite retire le statut « lecture » que l'opérateur a accordé
  (`DeclaredToolHints`) ; une absence d'annotation ne change rien, et une annotation ne rend jamais
  lecture un outil que l'opérateur n'a pas classé. Un outil déclaré destructeur est en plus retiré au
  modèle tant qu'aucune règle ne le classe.
- **Les extensions se négocient dans `server/discover`.** L'extension Skills (SEP-2640) n'est lue que si
  le serveur la déclare ; le client 2026 du SDK n'envoie pas de méthode d'extension, donc
  `McpSkillsExtensionClient` envoie `skills/list` lui-même. Le frontmatter reçu est comparé champ par
  champ à l'entrée : l'empreinte prouve les octets, pas l'étiquette.

**Conséquences et limites.** Les serveurs ajoutés à chaud depuis la console restent en 2025, la
propagation du contexte de trace n'est pas portée sur les connexions modernes, et `ttlMs` ne vaut que pour
`server/discover`, les listes et `resources/read` — jamais pour `tools/call` : les durées du cache des
lectures restent donc déclarées à la main (`tools.read-cache.ttl`). Détail et mode d'emploi :
[`MCP.md`](MCP.md#connexions-mcp-2026-07-28).

## Vues A2UI des résultats d'outils (ADR)

**Contexte.** Une réponse de chat sur un retard de consommateurs est un tableau de partitions écrit en
markdown, que le modèle recopie — ou résume — à partir du résultat de l'outil. A2UI 1.0 (Google) permet à
un agent de décrire une interface que le client dessine avec un catalogue de composants qu'il connaît.

**Décisions.**

- **Le code compose la vue, pas le modèle.** Un présentateur par outil (`SurfacePresenter`) recopie les
  champs du résultat ; le modèle n'écrit aucune valeur de la vue. L'usage prévu par A2UI, où le modèle
  génère l'interface, aurait rendu indiscernables une mesure et une affirmation — l'exact défaut que
  `AnswerEvidence` signale déjà dans le texte.
- **La vue s'ajoute au texte.** Elle part dans le flux après l'outil (`AgentEvent.Surface`), le texte est
  inchangé : copie, mémoire long terme et contrôle des chiffres continuent de porter sur lui, et un
  client qui ignore l'événement ne perd rien.
- **Un rendu maison, sans build.** Les rendus officiels (Lit, Angular, Flutter) demandent une chaîne de
  construction que la console n'a pas. Un sous-ensemble strict — cinq composants Argos Supervisor, quatre du
  catalogue de base, liaisons `@path` — tient en deux modules, l'un sans DOM et testé sous Node.
- **Éteint par défaut** (`kex.ui.a2ui.enabled`), la spécification venant de paraître.

- **Des boutons qui ne portent que leur nom** (phase 2). Le message `action` du navigateur nomme la vue et
  l'événement ; l'outil et ses arguments sont ceux que le serveur a retenus en composant la vue
  (`A2uiActions`), et l'outil doit être en lecture seule à l'offre comme au clic. Une page modifiée ne
  peut donc ni changer d'outil ni d'arguments, et un modèle qui a écrit les arguments d'origine n'atteint
  pas d'outil d'écriture par ce chemin. Le registre est en mémoire : une vue rejouée après un redémarrage
  répond « expirée » plutôt que de relancer un appel qu'il ne connaît plus.

- **Vers un pair A2A, seulement s'il les demande** (phase 3). L'extension A2UI est déclarée non requise ;
  une vue ne part qu'à un message annonçant les deux catalogues d'Argos Supervisor, et sans ses boutons : un pair ne
  peut pas les honorer, et un client qui n'annonce rien garde exactement le texte d'avant.

**Conséquences et limites.** Chaque outil à restituer demande un présentateur écrit et testé ; c'est le
prix de la règle. Le détail des phases suivantes (actions, A2A) est dans [`A2UI-ROADMAP.md`](A2UI-ROADMAP.md).

## Investigations à états (Évolution 3, ADR)

**Contexte.** Une supervision en un appel ne sait ni reprendre un diagnostic interrompu, ni dire sur quelles preuves elle conclut, ni se souvenir d'un incident déjà résolu.

**Décision.**

- *Une machine à états, pas un prompt.* `InvestigationEngine` porte les transitions ; le modèle propose des hypothèses et des citations, le moteur décide. `CLOSED` n'est atteignable que depuis `VERIFYING` ou depuis `CONFIRMING` confirmé par un humain : une investigation close est une investigation vérifiée.
- *Une confiance calculée.* `HypothesisEngine` ne crédite une citation que si l'outil cité a réellement été appelé dans la fenêtre de l'investigation ; une preuve inventée ne compte pour rien.
- *Le risque vient du catalogue.* Une action inconnue vaut N3 ; N2 et N3 attendent toujours une confirmation humaine.
- *Trois mémoires séparées.* Épisodique (`EpisodicMemory`, nettoyée par `ToolOutputScrubber` avant écriture, rétention bornée, effacement journalisé), procédurale (`ProceduralMemory`, runbooks au statut APPROVED seulement) et sémantique (`SemanticMemory`, topologie déclarée marquée *déclarée / observée* contre le cluster via MCP en lecture seule). Un souvenir est un indice à revérifier, jamais une preuve.
- *Pas d'action sans diagnostic.* `InvestigationRunner` ne rend l'action proposée par le modèle que si l'investigation a atteint `DIAGNOSED` ; une escalade n'en porte aucune, pour qu'aucune remédiation ne parte d'un souvenir seul.
- *Corrélation par le graphe.* `AlertCorrelator` rattache une alerte qui partage un nœud, ou un voisin direct, avec une investigation ouverte dans la fenêtre ; deux pas dans le graphe ne suffisent pas.

**Conséquences.** Le diagnostic coûte plusieurs tours et un budget dédié ; en échange, il se reprend après redémarrage, s'audite et se mesure sur `BENCH-SCN-001` ([feuille de route](EVOLUTION-3-AIOPS-ROADMAP.md)).
