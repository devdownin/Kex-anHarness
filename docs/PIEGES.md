# Pièges déjà rencontrés

Chaque entrée est un défaut réellement rencontré dans ce dépôt, avec la raison du choix qui l'a
corrigé. Avant de toucher un domaine, lire sa section : la plupart de ces erreurs se refont
naturellement, parce qu'elles ont l'air correctes. Le détail long et l'historique vivent dans le
journal de décisions, [`ARCHITECTURE.md`](ARCHITECTURE.md).

Une nouvelle entrée se range dans la section de son domaine, avec la même forme : le constat en
gras, puis pourquoi, puis ce qui le corrige et le test qui l'aurait attrapé.

## Sommaire

- [Démarrage et configuration](#démarrage-et-configuration) — 6
- [Sécurité, API et canaux de messagerie](#sécurité-api-et-canaux-de-messagerie) — 16
- [Modèle et conversation](#modèle-et-conversation) — 30
- [Serveurs MCP](#serveurs-mcp) — 31
- [Supervision, décisions et mesures](#supervision-décisions-et-mesures) — 28
- [Compétences et mémoire long terme](#compétences-et-mémoire-long-terme) — 12
- [Persistance et migrations](#persistance-et-migrations) — 4
- [Console et espace utilisateur](#console-et-espace-utilisateur) — 64
- [Tests](#tests) — 16
- [CI, image et publication](#ci-image-et-publication) — 12
- [Protocole A2A](#protocole-a2a) — 19

## Démarrage et configuration

Ce qui empêche le contexte Spring de démarrer, ou le fait démarrer en silence sur une configuration inutile.

- **Ne pas déclarer de bean `VectorStore` hors de `kex.agent.knowledge.enabled`** : sans modèle
  d'embeddings, le contexte ne démarre pas. Même piège que le starter JDBC ci-dessous.

- **Deux starters de modèle sur le classpath imposent `spring.ai.model.chat`.** Chaque
  autoconfiguration de modèle s'active en l'absence de propriété (`matchIfMissing`) : sans cette
  ligne, Anthropic et OpenAI déclarent chacun leur `ChatModel` et le contexte échoue au démarrage.
  Les modalités que le starter OpenAI apporte en prime — embeddings, images, modération, audio —
  sont à `none` pour la même raison, et parce qu'un `EmbeddingModel` non demandé satisferait en
  silence la base de connaissance.

- **Ne pas ajouter le starter JDBC hors du profil `shared-memory`** : sa seule présence sur le
  classpath fait échouer le démarrage quand aucune base n'est configurée.

- **Une propriété gardée par un `@Profile` ne dit pas qu'elle ne sert à rien ailleurs.**
  `kex.agent.supervision.schedule.enabled=true` sans le profil `shared-memory` actif ne lève ni
  erreur ni avertissement : `SupervisionScheduleConfig` porte à la fois le `@Profile` et le
  `@ConditionalOnProperty`, donc hors du profil la condition sur la propriété n'est simplement
  jamais évaluée. Lu seul, l'`application.yml` a l'air correct. `SupervisionScheduleConsistencyCheck`
  compare les deux au démarrage et avertit si la propriété est vraie sans le profil qui la rend utile
  — même geste que `LlmProviderCheck`, pas un échec.

- **Un champ de configuration manquant n'est pas toujours une erreur — parfois c'est le défaut.**
  Un premier réflexe avertissait sur toute entrée `kex.mcp.bearer-tokens[]` incomplète, `url-prefix`
  ou `token` manquant confondus. Ça aurait fait crier au démarrage sur l'installation par défaut
  elle-même : `application.yml` déclare un `url-prefix` pour Argos Explorer avec un `token` vide,
  exactement la forme d'un serveur qui ne demande aucune authentification. Seul un jeton *sans*
  préfixe est une erreur sans lecture alternative — il ne s'appliquera jamais à aucune requête —
  et c'est le seul cas que `McpBearerTokenCustomizer` signale désormais.

- **`EnumMap(Map)` refuse une source vide qui n'est pas déjà un `EnumMap`.** Il ne peut alors pas
  déduire le type d'énumération, et lève `IllegalArgumentException` — précisément le cas de la
  première installation, avant tout plancher de confiance par capacité. `new EnumMap<>(Capability.class)`
  puis `putAll(...)` évite la déduction.

## Sécurité, API et canaux de messagerie

Authentification, routes publiques, spécification OpenAPI, rappels Slack et Teams.

- **Ne pas désactiver CSRF globalement** — CodeQL le signale, à juste titre. Il est levé sur
  `/api/**` seulement.

- **Le refus d'authentification appartient à l'`AuthenticationEntryPoint`**, pas au filtre :
  dans le filtre, il bloque aussi les routes en `permitAll` comme `/actuator/health`.

- **Une exception de fournisseur non attrapée ne doit jamais recopier notre propre 401.**
  `AnthropicException` et `OpenAIException` remontaient non gérées depuis `AgentController` ;
  Anthropic répond 401 à une mauvaise clé, et rien ne distinguait alors « votre bearer kex est
  refusé » de « la clé du fournisseur est fausse ». Les deux hiérarchies d'exceptions ont une
  racine commune par fournisseur : `@ExceptionHandler({AnthropicException.class,
  OpenAIException.class})` vers `BAD_GATEWAY` couvre toute la famille sans connaître chaque
  sous-classe, et ne recoupe aucun code que la sécurité ou le rate limit utilisent déjà.

- **Le `permitAll` de la console reste borné au `GET` et aux chemins énumérés.** Un joker de
  racine ferait hériter l'ouverture à toute route future servie ici.

- **Le nom d'un `@PathVariable` se retrouve dans la spécification OpenAPI.** Il doit correspondre
  au vocabulaire de la documentation, pas à une variable interne — le test de la spécification a
  attrapé un `{server}` là où tout le reste disait `{connection}`.

- **Le relais des livrables Argos Architect décide sans bearer, sur un ticket signé.** Un onglet ouvert
  d'un lien n'emporte aucun en-tête : avec `MYARCHITEC_MCP_AUTH_TOKEN`, un lien direct vers
  `/reports/` répondait 401. `GET /api/agent/ui/audit-reports/{ticket}/…` est donc en `permitAll`,
  au préfixe exact et en `GET` seul, et c'est le ticket qui autorise : HMAC-SHA256 sur une échéance et
  un *dossier* (le portail ouvre ses graphiques en relatif), comparé par `MessageDigest.isEqual` avant
  l'échéance. Le jeton d'Argos Architect reste chez Argos Supervisor, aucune redirection n'est suivie (elle
  l'emporterait ailleurs), et le contenu, du HTML d'un autre logiciel, est servi sous
  `Content-Security-Policy: sandbox allow-scripts` sans `allow-same-origin` : ses scripts tournent dans
  une origine opaque, loin du stockage de la console. `externalHref` n'admet en relatif que ce préfixe.

- **Le rappel de messagerie décide sans bearer, sur une signature HMAC.** Slack et Teams n'en émettent
  pas. Trois verrous cumulés, aucun suffisant seul : HMAC sur le corps brut *avec* l'horodatage
  (signer l'un sans l'autre laisse rejouer ou réécrire), correspondance explicite expéditeur → acteur
  d'audit (un acteur générique ferait dire « approuvé par slack », qui n'est pas une personne), et
  extinction par défaut avec refus de démarrer sans secret. La comparaison de signature passe par
  `MessageDigest.isEqual` — un `equals` sur chaîne fuit par son temps de réponse.

- **Chercher une entrée sous l'identité de l'appelant, c'est supposer qu'il en est propriétaire.**
  Approuver une compétence exige `ADMIN` ; en proposer une ne demande que de converser, et celles que
  la boucle de refus produit appartiennent à l'opérateur qui a refusé. `review` cherchait l'entrée
  sous le principal appelant : il fallait donc être à la fois propriétaire *et* administrateur, ce
  qu'aucune clé `OPERATOR` n'est jamais — ces compétences restaient `PENDING` à vie. Le propriétaire
  se résout désormais par l'identifiant (`LearningRepository.ownerOf`), la transition restant atomique
  sur `(owner, id, PENDING)`. Corollaire : rejeter exige `ADMIN` comme approuver, sans quoi un
  opérateur viderait la file de revue d'une autre équipe.

- **Restreindre la revue d'une compétence au locataire de l'appelant referait le même blocage,
  par une autre porte.** Sans locataire déclaré, une clé est son propre locataire : `admin` et
  `ops-console` n'en partagent jamais un par défaut. Exiger que le locataire de l'approbateur
  coïncide avec celui du propriétaire rendrait donc à nouveau inapprouvable, par défaut, tout ce
  que `ownerOf` a été introduit pour rendre approuvable. La revue reste un geste de plateforme,
  transverse par construction — ce qui manquait n'était pas une restriction mais une découverte
  (`GET /api/agent/skills/review-queue`), pour ne plus dépendre de l'audit pour trouver un
  identifiant à trancher.

- **Le bouton d'une notification n'est un raccourci que s'il déclenche vraiment quelque chose.**
  `InboundApprovalController` existait pour approuver depuis Slack sans ouvrir de navigateur, mais
  rien de ce que `SlackChannelAdapter` postait ne pouvait l'appeler : le seul bouton envoyé liait
  vers la console — exactement la friction que la route existe pour éviter. Construite, jamais
  branchée, une capacité reste une promesse non tenue à l'écran.

- **La signature d'interactivité de Slack n'est ni le même secret ni le même calcul que l'entrée
  générique.** Le secret vient de Slack, à la création de l'App ; celui de l'entrée générique est
  choisi par l'exploitant. La base signée diffère aussi (`v0:<horodatage>:<corps>`, résultat
  préfixé `v0=`, contre `<horodatage>.<corps>` en hexadécimal nu) : les confondre laisserait une
  signature calculée pour l'une validée avec le secret de l'autre. Deux classes séparées
  (`SlackRequestSignature`, `InboundSignature`), jamais une seule paramétrée par le format.

- **Un filtre qui lit `getParameter()` avant un contrôleur peut vider `@RequestBody`.** Pour un
  corps `application/x-www-form-urlencoded`, le conteneur consomme le flux dès qu'un `getParameter`
  déclenche l'analyse des paramètres — un appel direct à la méthode du contrôleur ne l'aurait
  jamais révélé, puisqu'il contourne toute la chaîne. `SlackInteractivityWiringTest` poste une vraie
  requête HTTP à travers le contexte Spring complet pour le prouver, plutôt que de le supposer parce
  que ça compile.

- **Une Adaptive Card Teams ne livre nulle part sans un Bot Framework enregistré.** `Action.Submit`
  suppose une identité Azure AD et un canal de messagerie inscrit, bien au-delà d'un webhook
  entrant. Ce n'est pas un manque à combler discrètement plus tard : c'est une limite de la
  plateforme, à dire dans le code et la doc plutôt qu'à contourner par un flux qui semblerait
  fonctionner sans avoir jamais été vérifié contre un vrai tenant Teams.

- **Un style posé par un script oblige à ouvrir la politique de sécurité de la page.** La console n'avait
  pas de `Content-Security-Policy` alors que le jeton vit dans l'onglet ; `mcp-ux.js` ajoutait une balise
  `<style>`, qui aurait exigé `unsafe-inline`. Les styles vont dans `console.css`. `element.style` reste
  permis ; `createElement('style')`, `style="…"` et `onclick="…"` ne le sont pas. Un blocage ne se voit
  que dans la console du navigateur. Test : `ConsoleTest.la_console_n_accepte_que_ses_propres_fichiers`.

- **Une protection livrée éteinte ne protège que ceux qui l'ont lue.** Le masquage des résultats d'outils
  existait, éteint et sans un mot au démarrage : e-mails et jetons lus dans Kafka partaient chez le
  fournisseur du modèle. Il est allumé par défaut (`ToolOutputScrubberTest`).

- **Ne jamais typer un champ de `@RequestBody` en `com.fasterxml.jackson.databind.JsonNode`.** Sous
  Spring Boot 4.2, la liaison HTTP utilise Jackson 3 (`tools.jackson.*`) alors que les beans métier
  injectés utilisent Jackson 2 (`com.fasterxml.jackson.*`) : un DTO de contrôleur portant `JsonNode`
  Jackson 2 lève `HttpMessageConversionException` dès la désérialisation HTTP. Typer le DTO en
  `Object` / `List<Object>` puis convertir via `objectMapper.valueToTree(...)`. Test :
  `AmisSecurityAndMvcTest.rbac_lot4_parseurs_quatre_yeux_et_replay_jobs`.

## Modèle et conversation

Appel du fournisseur, flux SSE, mémoire de conversation, cache, métriques de jetons.

- **Les jetons d'entrée d'une réponse ne disent pas la taille du contexte.** Spring AI additionne les
  tours d'outils dans le relevé rendu à l'appelant : cinq tours sur 20 000 jetons s'y lisent 100 000.
  `ModelUsageMeter` mesure donc à chaque appel, dans `BudgetedChatModel`. Le cache non plus ne se
  compte pas partout pareil : dans `prompt_tokens` chez OpenAI, en plus de l'entrée chez Anthropic.

- **Un message coupé puis recopié se recoupe.** Reprendre une conversation réécrit en mémoire des
  messages que `BoundedChatMemory` avait déjà coupés : la mention de coupe dépassait le plafond, et la
  seconde coupe annonçait quarante caractères manquants au lieu de milliers. Un message déjà coupé
  passe tel quel, et une question se retrouve par son début.

- **Un convertisseur qui lève emporte la réponse du fournisseur.** Un JSON coupé au plafond
  `max-tokens` échouait dans `JsonSchemaOutputConverter.convert` : l'appelant ne recevait ni les jetons,
  ni le motif d'arrêt. Une mission d'architecture sous-comptait son budget, redemandait la même chose,
  trop grosse, et s'arrêtait à la troisième fois comme sur une panne. L'échec est gardé par le
  convertisseur, puis levé avec `usage()` et `finishReason()` (`StructuredOutputException`).

- **Un plafond d'appels n'arrête pas une boucle, il la paie en entier.** Le même appel d'outil, avec le
  même résultat, pouvait se répéter jusqu'aux vingt appels permis. `RepeatedToolCalls` prévient le
  modèle au troisième et n'exécute plus le cinquième. Comparer les textes bruts ne voyait rien :
  l'heure du relevé change à chaque appel.

- **Ne jamais dupliquer la liste des tâches routables dans `AgentService.conversation(...)`.**
  L'extension de `LlmRoutingProperties.Task`, `ChatRequest` et `StructuredChatRequest` aux huit profils
  (`REASONING`, `CODING`, `SQL`, `EXTRACTION`, `SUMMARIZATION`) avait laissé un `Set.of("CHAT",
  "TRIAGE", "DIAGNOSTIC")` dans `AgentService.conversation` qui rejetait immédiatement tout nouvel
  appel en 0 ms avant même d'atteindre le modèle. `VALID_TASKS` dérive désormais directement de
  `LlmRoutingProperties.Task.values()`, vérifié par `AgentServiceTest`.

- **Ne jamais injecter `KafkaOperationalPlaybooks` quand aucun outil n'est permis (`allowedTools` vide).**
  Les playbooks nomment des outils MCP (`kex_consumer_lag`, `kex_dlq_review`…) et s'injectaient
  dès qu'un prompt sans outil mentionnait « lag » ou « prévision », doublant la taille d'entrée des
  petits modèles locaux (`gemma-4-e4b-it`) jusqu'à les faire recopier le schéma JSON au lieu d'y
  répondre. `AgentService.request` conditionne désormais `KafkaOperationalPlaybooks.forRequest` à
  `readable` (`allowedTools == null || !allowedTools.isEmpty()`).

- **`Flux.timeout(Duration)` borne le silence entre deux éléments, pas la durée d'un flux.** Le
  chemin en flux paraissait plafonné comme le chemin bloquant ; il ne l'était pas. Vingt tours
  d'outils entrecoupés de jetons ne dépassent jamais le délai entre deux éléments et tenaient la
  connexion des minutes durant — précisément ce que `kex.agent.request-timeout` existe pour
  empêcher, et ce que `spring.mvc.async.request-timeout` suppose déjà empêché. Un plafond de durée
  se pose avec `takeUntilOther(Mono.delay(...))`, et un flux de test qui débite sans se taire est
  le seul qui distingue les deux : `Flux.never()` passe avec l'une comme avec l'autre.

- **Un échange en échec laisse sa trace en mémoire, et l'identifiant généré ne sort jamais.**
  L'advisor de mémoire écrit le message de l'utilisateur *avant* l'appel au modèle. Sur échec, si
  l'appelant n'avait pas fourni d'identifiant, personne ne connaît celui qui a été tiré : l'entrée
  reste inatteignable et impurgeable — persistée en base sous `shared-memory`. Elle est donc purgée,
  et pour un timeout seulement à la fin de la tâche orpheline : l'appel bloquant n'est pas
  interruptible et écrit sa réponse après coup, une purge immédiate la ferait revenir juste après.

- **`.call().content()` jette le `ChatResponse`**, donc le motif d'arrêt et les jetons consommés.
  Une réponse coupée au plafond `max-tokens` se rendait alors exactement comme une réponse
  complète. `chatResponse()` — et `responseEntity(...)` pour la sortie structurée — gardent les
  deux. `EmptyUsage` compte `0` là où le fournisseur n'a rien dit : à traduire en absence, jamais
  en zéro.

- **Un `Supplier` décoré ne couvre pas un flux.** Le disjoncteur `agent-model` ne protégeait que
  `ask`/`askStructured` : ouvert, il rendait `503` sur `/chat` pendant que `/chat/stream` — ce que
  la console emprunte par défaut — continuait d'appeler le fournisseur en panne, sans même que ses
  échecs comptent. `CircuitBreakerOperator` (`resilience4j-reactor`) le pose sur le flux, après le
  plafond de durée pour que le timeout compte comme un échec, et par `transformDeferred` : l'état
  se lit à la souscription, pas à l'assemblage.

- **`SimpleLoggerAdvisor` écrit en `DEBUG`.** `kex.agent.log-interactions: true` enregistrait
  l'advisor sans qu'une ligne n'apparaisse au niveau par défaut, pendant que la console avertissait
  d'une fuite de prompts inexistante : une propriété qui ment deux fois. Le niveau est posé dans
  `application.yml` ; il ne produit rien tant que la propriété reste fausse, l'advisor n'étant alors
  pas enregistré.

- **`gen_ai.client.token.usage` compte chaque jeton deux fois sans filtre.** Spring AI incrémente
  trois séries par appel — `input`, `output` et `total` — sous le même nom ; `/actuator/metrics`
  sans `?tag=` les additionne. Lire `gen_ai.token.type:total`, et en PromQL filtrer ou regrouper
  sur `gen_ai_token_type`. Le compteur naît au premier appel : son `404` est un vrai zéro, pas une
  mesure absente.

- **Un rejeu n'est l'échange de personne.** `ask` écrit un résumé `UNVERIFIED` en mémoire
  long-terme après chaque réponse : un rejeu contrastif passé par ce chemin en déposerait deux à
  chaque essai, mêlés à ceux des vraies conversations. `AgentService.probe` porte
  `remembered = false` et purge sa fenêtre de conversation, dont personne ne connaît l'identifiant.

- **Le cache du fournisseur suit l'ordre outils → système → messages.** Ce qui change en tête
  invalide tout ce qui suit, historique compris. Le prompt système part donc en deux blocs, l'installation
  puis la demande, avec `multi-block-system-caching` ; et un jeu d'outils qui varie d'un message à
  l'autre coûte plus qu'il n'économise, d'où la sélection éteinte par défaut et triée par nom.

- **Un découpeur SSE retire une seule espace après `data:`, ni zéro ni toutes.** Spring Framework
  7.1 (Boot 4.2) écrit `data: x` là où la version précédente écrivait `data:x` ; le découpeur de
  `chat.js` gardait l'espace, et chaque jeton du chat, comme l'identifiant de conversation, en aurait
  reçu une de trop. La console n'a plus qu'un découpeur, `events()` de `user-stream.js`, testé sous
  Node, et `AgentControllerTest` lit le flux comme un client conforme au lieu de comparer le texte
  brut — avec un jeton qui commence par une espace, le seul cas où les deux formats diffèrent.

- **Un réglage de connexion posé sous `chat.options.` est lu sans erreur et ne sert à rien.** Les profils
  `ollama` et `vllm` y posaient `max-retries: 0` : Spring AI garde l'alias `spring.ai.openai.chat.options.*`
  pour les réglages du *modèle* (`model`, `temperature`…, qu'il relaie), mais `timeout`, `max-retries`,
  `base-url`, `api-key` et `proxy` y restent dans l'alias, que rien ne lit. Le client réessayait donc trois
  fois — chaque fois le prompt entier, sur un modèle local déjà lent — après un plafond de 60 s qui
  s'applique à l'**appel entier, flux compris**, et non au premier octet. Ces réglages se posent à
  `spring.ai.openai.*`, et `LlmConnectionConfigTest` lit la valeur *résolue* par la fonction de
  l'autoconfiguration, jamais la clé : une clé qu'on ne fait que relire passe vert quelle que soit sa portée.

- **Sur `llama-server` avec Gemma 4, `--reasoning-budget 0` seul laisse fuiter la réflexion dans `content`.**
  Sur CPU local, le budget de réflexion illimité par défaut (`2147483647` jetons à ~5 jet/s) bloque
  rapidement le slot unique et allonge les tours au-delà de plusieurs minutes. Passer seulement
  `--reasoning-budget 0` coupe bien la réflexion mais laisse une phrase de raisonnement interne dans
  le champ `content` retourné à Argos Supervisor. Pour désactiver proprement la réflexion dans le gabarit de chat
  Gemma 4 tout en gardant un texte final propre, passer
  `--chat-template-kwargs {"enable_thinking":false}` (sans guillemets internes ni espace dans le JSON
  lorsque l'entrypoint découpe `LLAMA_CPP_EXTRA_ARGS`), et activer
  `kex.agent.tools.selection-enabled=true` pour réduire le prefill initial (~2 800 jetons au lieu
  de ~8 000 avec 21 schémas MCP).

- **Un serveur local compatible OpenAI n'est pas une « passerelle hébergée », mais il a un catalogue.**
  `gateway` disait deux choses à la fois : « un tiers voit passer les prompts » et « un catalogue de modèles
  se lit à `/models` ». Un llama-server derrière le service Compose `llama-cpp` se voyait donc annoncer comme
  un tiers par lequel les contenus Kafka lus « quittent la machine ». Le premier correctif a mis `gateway` à
  faux pour un hôte local — et retiré du même coup le bouton du catalogue : trois cas de `console.mjs`
  échouaient, la CI faisant tourner son faux fournisseur sur `127.0.0.1`. Les deux faits sont maintenant deux
  champs : `gateway` (catalogue lisible) et `local` (`LlmViewService.isPrivateHost`, lu sur la chaîne seule —
  boucle locale, adresses privées, 172.16–31 mais pas 172.32, nom sans point, `.local` / `.internal` —, sans
  DNS, qu'un tiers fait pointer où il veut). Un nom à point reste un tiers, `openrouter.ai.evil.example` compris.

- **Le motif d'une panne du fournisseur est le même sur les deux routes, et sans le corps brut.** Le flux
  rendait « refusé la clé (HTTP 401) » ; la route bloquante renvoyait `ex.getMessage()` — le JSON du
  fournisseur, avec parfois l'identifiant de requête. Une seule fonction (`ModelErrorMessages.modelProviderMessage`)
  sert maintenant les deux routes et l'espace utilisateur (`WorkspaceService`), et dit quoi régler :
  le plafond d'un appel (`InterruptedIOException` d'OkHttp), une adresse fausse (`ConnectException`,
  `UnknownHostException`), un `400` de serveur local (fenêtre dépassée, modèle sans appel d'outils),
  un `402` de crédits, un `404` de modèle.

- **`.stream().content()` a le même défaut que `.call().content()` : il jette `finishReason` et `usage`.**
  Le chemin par défaut de la console et de l'espace utilisateur ne détectait donc jamais une réponse
  coupée au plafond `max_tokens`/`length` et l'archivaient comme complète. `AgentService.streamConversation`
  passe par `.stream().chatResponse()`, émet `AgentEvent.Metadata` (SSE `metadata`) avant `done`,
  empêche la mémorisation long terme d'une réponse tronquée et fait basculer l'espace utilisateur en
  `PARTIAL`.

- **`RoutingChatModel.forEndpoint` doit propager les options portables, pas seulement les outils.**
  Reconstruire des `OpenAiChatOptions` neufs sans recopier `maxTokens`, `temperature`, `topP`,
  `stopSequences` ni `responseFormat` annulait silencieusement les plafonds de `SuggestionService` et
  `ContextCompactor` ainsi que le décodage contraint en sortie structurée dès que `kex.models.enabled`
  était actif — tout en continuant de ne jamais copier clé API, URL ni modèle d'une autre destination.

- **Un JSON structuré entouré de clôtures ```` ```json ```` ou vide ne doit pas renvoyer 400 ni casser un cycle.**
  `JsonSchemaOutputConverter` ne retirait pas les clôtures Markdown que Claude, OpenRouter ou un modèle
  local ajoutent autour d'un objet JSON valide, et laissait `JSON.readTree(null)` lever
  `IllegalArgumentException` (400 côté appelant) au lieu de `StructuredOutputException` (502 amont).

- **Baliser `<tool_result>` avant `ToolCallRecorder.timed` rend l'extrait illisible à `AnswerEvidence`.**
  `HarnessTools.local` entourait le résultat de XML *à l'intérieur* du bloc chronométré :
  `ToolResultEvidence.sanitize` recevait du XML au lieu du JSON, rendait `null`, et tout appel à
  `read_tool_result` ou `delegate_diagnostic` dégradait systématiquement le contrôle en `UNVERIFIABLE`.
  Le balisage se pose désormais à la sortie, comme dans `RecordingToolCallbackProvider`, et le plafond
  d'extrait suit celui des résultats d'outils (12 000 car.).

- **Une consigne JSON-only en queue de prompt (ou `response_format: json_schema` natif) bloque l'appel d'outils sur Gemma 4.**
  `ChatModelCallAdvisor` ajoute `JsonSchemaOutputConverter.getFormat()` à la fin du message utilisateur ;
  rédigé « Réponds uniquement par un objet JSON… » alors que des outils MCP sont exposés (comme dans un
  cycle `askStructured`), `gemma-4-e4b-it` sous `llama.cpp` (`peg-gemma4`) renvoyait aussitôt un verdict
  `UNKNOWN` avec `tool_calls = 0`, et un `response_format: json_schema` simultané bloquait tout appel
  d'outil. `JsonSchemaOutputConverter` adapte désormais la consigne selon `toolsAvailable` pour inviter
  explicitement le modèle à appeler d'abord les outils avant de formater sa réponse finale.

- **Une configuration Resilience4j se relit par son nom seulement si elle a été enregistrée sous ce
  nom.** `registry.circuitBreaker("agent-model", config)` crée une instance, pas une configuration
  nommée : `RoutingChatModel` relisait `getConfiguration("agent-model")`, recevait un `Optional`
  vide et retombait sur la configuration par défaut, qui compte toute exception. Un 400 (prompt trop
  long, schéma d'outil refusé) ouvrait ainsi la destination pour tout le monde au bout de cinq
  appels. Le test de routage passait par `addConfiguration` et ne pouvait pas le voir. La
  configuration est désormais enregistrée (`addConfiguration`), une destination ne s'ouvre que sur
  ce qui fait basculer (transport, 429, 5xx), et `ModelFailures` dit pour les trois lecteurs —
  disjoncteurs, budget, routage — ce qu'un échec révèle du fournisseur. Le test lit le registre de
  production (`ModelFailuresTest`).

- **Un décorateur posé par un `BeanPostProcessor` cache le type du bean qu'il enveloppe.** Avec la
  compaction, `BudgetConfig` remplace le `RoutingChatModel` par un `ContextManagingChatModel` ; la
  vue Modèle, qui cherchait le routeur par son type, ne le trouvait plus et perdait l'état des
  disjoncteurs et les échantillons shadow sans le signaler. Elle part du modèle principal et
  déroule les décorateurs (`RoutingChatModel.find`).

- **Un essai refusé avant toute génération ne garde pas sa réservation de budget.** Connexion
  impossible, 4xx (hors 408), 503 ou 529 : rien n'a pu être facturé, mais la réservation entière —
  prompt et plafond de sortie — restait comptée, et la bascule la multipliait. Pendant une panne, un
  locataire épuisait son budget sans avoir consommé un jeton. Elle est rendue ; un délai, un 500,
  502 ou 504, ou un flux qui a déjà livré un fragment restent ambigus et la gardent.

- **Le plafond de l'échange tombé pendant un outil n'est pas une panne du modèle.** Le disjoncteur
  `agent-model` entoure toute la boucle d'outils : un outil MCP lent qui portait l'échange au-delà de
  `kex.agent.request-timeout` comptait contre le modèle, et quelques-uns le coupaient pour tous.
  `AgentExecution` sait qu'un outil tourne (`ToolCallRecorder.timed`), et `AgentTimeoutException`
  le porte (`duringTool`) jusqu'au disjoncteur, qui l'ignore.

- **Le shadow rejoue le flux, pas seulement l'appel bloquant.** Il n'était lancé que depuis `call()` :
  le chat, qui passe par `stream()`, n'était jamais comparé, et seuls la supervision et l'assistant
  SQL alimentaient les échantillons. Les rejeux simultanés sont plafonnés
  (`RoutingChatModel.MAX_CONCURRENT_SHADOWS`) : au-delà, l'échantillon est sauté et compté
  (`kex.model.shadow{outcome="skipped"}`) plutôt qu'empilé sur une destination facturée.

- **Compléter une sélection d'outils par ordre alphabétique la remplit de bruit.** Avec
  `selection-enabled`, « Où est passée la commande 4711 ? » ne ressemblait à aucun nom d'outil anglais :
  douze outils à score nul partaient quand même, `analyze_ast` en tête, sans `kex_trace_key`. Et la
  procédure Kafka jointe citait des outils que le modèle n'avait pas. Le score nul n'entre plus dans
  la liste, le vocabulaire français des outils Argos est livré, et les outils d'une procédure partent
  avec elle. Un nouvel outil Argos se déclare dans `argos-keywords.properties`
  (`ToolSelectionServiceTest`, sur les noms du vrai catalogue).

## Serveurs MCP

Connexions, initialisation, outils, disjoncteurs, contrat d'Argos Explorer.

- **Ne pas remettre `spring.ai.mcp.client.initialized` à `true`.** En initialisation hâtive, un
  serveur MCP injoignable fait échouer le démarrage de l'application entière.

- **Les serveurs MCP s'adressent par clé de connexion**, jamais par le nom qu'ils annoncent :
  celui-ci est inconnu avant le handshake.

- **Une liste positionnelle `kex.mcp.bearer-tokens[]` s'écrase entre surcouches Docker Compose.**
  Déclarer `KEX_MCP_BEARERTOKENS_0_*` et `_1_*` dans `compose.identity.yml` remplace toute la liste
  Spring Boot et efface l'entrée `[2]` (`X-API-Key` d'Argos RAG), cassant silencieusement `/mcp`
  dès qu'on combine `compose.identity.yml` et `compose.rag.yml`. `McpAuthProperties` expose donc
  une carte nommée `kex.mcp.tokens.<nom>.*` fusionnée en priorité devant la liste historique
  (`McpBearerTokenCustomizerTest.fusionne_les_entrees_nommees_sans_ecraser_les_autres_surcouches`).

- **Le serveur MCP d'Argos Explorer est en lecture seule.** Aucun de ses outils exposés n'est mutant :
  devant lui l'agent observe et recommande, il n'agit pas.

- **« Le SDK n'expose pas la connexion » n'est pas « rien ne peut la lire ».** `SyncMcpToolCallback`
  ne dit pas de quelle connexion il vient, et on en avait conclu que le chemin piloté par le modèle
  devait rester sur un disjoncteur partagé : un serveur en panne coupait les outils des autres. Le
  générateur de noms d'outils (`McpToolNamePrefixGenerator`) reçoit pourtant la connexion — le client
  s'annonce `<nom> - <clé de connexion>` — à l'instant où il baptise chaque outil.
  `ConnectionTrackingToolNames` la retient sans toucher aux noms, que les règles d'outils, les listes
  des tâches et les compétences référencent. Un outil dont la connexion reste inconnue retombe sur le
  disjoncteur commun, jamais sans protection ; les serveurs déclarés à chaud, qui passent déjà par le
  disjoncteur du catalogue, n'en reçoivent pas un second par-dessus (chaque échec comptait deux fois).
  Limite restante : seuls les clients MCP classiques sont suivis, pas les connexions « modern » de
  Spring AI (`McpModernToolNamePrefixGenerator`), que ce projet ne configure pas.

- **Un appel MCP fait à la main commence par `initialize`.** En streamable-HTTP, toute requête
  hors `initialize` sans l'en-tête `Mcp-Session-Id` que celui-ci renvoie est refusée en `400` —
  pas en `401`. Le client Spring AI le fait seul ; un script de diagnostic non :
  `scripts/forecast-stack.py` envoyait `tools/list` d'emblée et déclarait `BLOQUÉ` une pile
  saine. Son serveur factice de test refuse désormais une requête hors session, comme le vrai.

- **L'enveloppe `coverage` d'Argos Explorer n'a pas de champ `complete`.** C'est une
  méthode de son record Java, pas un composant : Jackson ne la sérialise pas, seul `stopReason`
  part sur le fil. Exiger le booléen faisait refuser toute réponse réelle — prévisions, preuve
  d'action, postcondition de tâche — sans un test rouge, les fixtures portant le champ imaginaire.
  Pour une enveloppe d'**outil** : `EXHAUSTED` établit la complétude, un `complete` présent doit
  valoir `true`. Une fixture se recopie d'une réponse réelle, jamais de l'idée qu'on s'en fait.
  La vue Kafka de la console y est tombée à son tour : `Coverage.from` exige le drapeau (il lit
  aussi des enveloppes écrites par le modèle), si bien que chaque relevé réel s'affichait
  « couverture contradictoire ». Une réponse d'outil passe par `Coverage.fromExplorer` ; trouvé en
  branchant la console sur un Explorer réel, que les tests simulés ne remplacent pas.

- **Cacher un outil d'écriture au modèle ne doit pas le retirer à l'action qui en a besoin.** `denied`
  s'appliquait partout, y compris à `McpToolCatalog.call` depuis une décision approuvée : une
  déclaration d'anomalie gouvernée finissait `FAILED`. `governed-only` cache au modèle et à l'appel
  direct ; seul `callGoverned`, réservé à `SupervisionService.execute`, l'atteint. `denied` reste absolu.

- **Un outil MCP rafraîchi avec une autre description est renommé `alt_1_*`, et `SyncMcpToolCallbackProvider` met `tools/list` en cache.**
  `DefaultMcpToolNamePrefixGenerator` indexe ses noms déjà vus sur le record `McpSchema.Tool` complet
  (description et schéma inclus), ce qui déclenchait un renommage `alt_1_` lorsqu'un serveur changeait
  d'outils entre deux scénarios ou rafraîchissements sur la même connexion ; `ConnectionTrackingToolNames`
  ne transmet donc qu'un descripteur réduit au nom au délégué. De plus, `SyncMcpToolCallbackProvider`
  met en cache `tools/list` après le premier appel et appelle toutes les connexions héritées :
  `AgentReliabilityEvalTest` surcharge la connexion `kafka-explorer` d'`application.yml` vers sa
  fixture locale et appelle `invalidateCache()` entre chaque scénario.

- **Une erreur d'outil d'un serveur ajouté à chaud est une exception, comme ailleurs.** Les outils
  Spring AI d'une connexion déclarée lèvent `ToolExecutionException` sur `isError` ; ceux de
  `DynamicMcpToolCallbackProvider` rendaient le texte d'erreur comme un résultat. Le modèle lisait
  donc un échec comme une réponse, et le cache des lectures d'outils l'aurait gardé et servi à
  d'autres appelants. Spring AI rend l'exception au modèle sous forme de message : il lit le même
  texte, mais plus rien ne le prend pour une donnée.

- **Un utilisateur qui dit « je viens de » parle d'un état que le cache n'a pas vu.** La liste des
  topics gardée 60 s répondait « refunds n'existe pas » à qui venait de le créer, avec l'âge du
  résultat en attribut que le modèle ne lisait pas comme un démenti. Le tour qui demande l'état
  présent relit la source (`ToolReadCache.asksForFreshData`, élision « vient d'… » comprise : le test
  l'a attrapée) et rafraîchit l'entrée (`ToolReadCacheTest`, `AgentServiceTest`).

- **Le serveur MCP d'Argos Supervisor ne parlait qu'une version vieille d'un an.** Il négociait `2025-06-18` au
  plus et répondait « version inconnue » à un client 2025-11-25 comme à un client 2026-07-28, qui
  n'envoie même plus `initialize`. Il sert désormais les deux époques sur le même point d'accès
  (`KexMcpServerModernTest`), et le client moderne du SDK officiel est la preuve qu'il est compris
  (`KexMcpServerSdkModernInteropTest`) : un test écrit d'après sa propre lecture de la spécification
  ne vérifie que cette lecture. En mode moderne, en-têtes et `_meta` sont comparés au corps ; les
  laisser diverger laisserait un intermédiaire router ou filtrer sur un nom d'outil qui n'est pas
  celui appelé.

- **Une règle `read-only` peut être plus vieille que l'outil qu'elle décrit.** Le statut « lecture »
  vient de l'opérateur seul, et ouvre le cache des lectures, les réessais et l'emploi comme
  vérificateur. Les annotations des serveurs (`readOnlyHint`, `destructiveHint`) étaient lues pour la
  console et n'agissaient sur rien : un outil devenu mutant côté serveur, une durée de cache encore
  configurée, et le second appel rendait le résultat du premier sans rien exécuter. Une déclaration
  **explicite** de mutation retire désormais ce statut (`DeclaredToolHints`) ; une absence
  d'annotation ne change rien, le défaut de la spécification (`readOnlyHint=false`) retirerait sinon
  la lecture à tous les serveurs qui n'en envoient pas ; et une déclaration de lecture n'accorde rien
  sans règle (`DeclaredToolHintsTest`).

- **Un customizer de requête 2026-07-28 ne voit pas le span de l'appelant.** Le client 2026 construit sa
  requête sur un fil du pool réactif (`loomBoundedElastic-N`, mesuré) : `tracer.currentSpan()` y rend
  `null`, et le serveur ouvrait une trace détachée sans que rien ne le dise. La trace se capture sur le fil
  de l'appelant (`McpModernTraceContext`, branché par `transportContextProvider`) et voyage dans le
  `McpTransportContext` ; le test qui l'a trouvée lit le `traceparent` reçu par un vrai serveur
  (`ModernMcpConnectionIntegrationTest`). Même piège pour tout état attaché au fil.

- **Un champ ajouté à un enregistrement persisté se relit sans lui.** `protocol` est absent des
  enregistrements chiffrés écrits avant lui : `McpServerRegistration` le ramène à `LEGACY` plutôt que de
  refuser de lire un serveur qui fonctionnait (`McpServerRegistrationProtocolTest`).

- **Passer une connexion en MCP 2026-07-28 ne doit pas renommer ses outils.** Le générateur de noms
  moderne de Spring AI préfixe la connexion (`kafka_explorer_kex_list_topics`) quand celui de 2025
  rend le nom simple : basculer le protocole aurait rendu muettes, d'un coup et sans erreur, les
  règles d'outils, les listes des tâches et les compétences. `ConnectionTrackingToolNames` sert les
  deux époques et rend le nom 2025 (`ModernMcpConnectionIntegrationTest`, qui échoue en `LEGACY`
  contre un serveur 2026 seul : la bascule est réelle).

- **Un composant ajouté à `Overview` s'ajoute au schéma de `harness_overview`.** Le schéma de sortie
  est fermé (`additionalProperties: false`) : le champ `business` du lot 6, absent du schéma, faisait
  rejeter toute la vue d'ensemble par le SDK MCP officiel. `KexMcpServerControllerTest` compare
  désormais le schéma aux composants du record.

- **Un nouveau `kind` d'Argos Architect n'est pas un client Kafka sans nom.** `TopologyCrosscheckService`
  rangeait tout `kafka_*` inconnu parmi les « clients sans nom de topic lisible » : les groupes de
  consommateurs (`kafka_consumer_group`, `kafka_group_config`), qui ne nomment aucun topic, auraient
  gonflé les références non résolues et rendu la colonne « non retrouvés dans le code » à jamais non
  conclusive. Ils sont ignorés là et servent au croisement par service. Test :
  `TopologyCrosscheckServiceTest` (fixture d'Explorer, qui en porte deux).

- **Un nouvel outil de décision d'Argos Architect n'est gouverné par personne tant qu'on ne le nomme pas.**
  Les règles `governed-only` vont par nom : `set_human_review` et `apply_batch_review`, ajoutés après
  `apply_human_review`, restaient offerts au modèle, qui pouvait déroger seul à une exigence bloquante.
  Relire la liste des outils qui écrivent une décision à chaque montée de version d'Argos Architect
  (`MyArchitecMcpConnectionTest`).

- **`destructiveHint` ne retirait rien au modèle.** L'annonce ne coupait que le cache et les réessais : un
  outil destructeur sans règle restait appelable en conversation, donc par une consigne glissée dans un
  message lu. Il est désormais retiré tant qu'un opérateur ne l'a pas classé
  (`ToolInvocationPolicy.isWithheldFromModel`), à la liste **et** à l'appel, parce qu'un serveur peut
  changer d'avis entre les deux. Test : `AgentToolRegistryTest`.

- **Une boucle qui sort sur une erreur imprévue doit savoir revenir.** `ManifestEventListener` finissait à
  la première `DataAccessException` : plus aucun manifeste jusqu'au redémarrage, l'agent se disant `UP`.
  Il recrée son consommateur après une pause croissante, et `argosManifestEvents` passe `DOWN` entre-temps.
  La pause s'attend sur un verrou, pas sur `Thread.sleep` : un arrêt n'a pas à la subir.

- **Spring AI ne rend pas le texte d'un outil MCP, mais la liste sérialisée de ses contenus.** Pour une
  connexion déclarée, le callback renvoie `[{"text":"{\"a\":1}"}]` ; les serveurs ajoutés à chaud rendaient
  le texte seul, et toutes les fixtures aussi. Dans une vraie conversation, aucune vue A2UI ne se composait,
  `ToolResultSignals` ne lisait ni `coverage` ni `measured`, et `ToolOutputScrubber` laissait passer
  `\"password\":\"…\"`. `McpResultText.unwrap` s'applique avant tout contrôle. Trouvé en branchant un vrai
  Argos Architect ; une fixture d'outil MCP se copie d'un résultat lu à travers Spring AI
  (`RecordingToolCallbackProviderTest`, `McpResultTextTest`).

- **Un nom d'outil que la demande ne porte pas est une exception, pas une réponse.** Spring AI lève
  `IllegalStateException`, qui coupait tout l'échange : un modèle qui invente un nom, ou reprend celui d'un
  outil `governed-only` cité par une compétence, laissait l'utilisateur sans réponse. Le repli
  `spring.ai.tools.resolution.fallback.enabled` est allumé avec un résolveur qui ne sait que refuser
  (`ToolFailureConfig`). Celui de Spring AI, avec la même propriété, exécuterait l'outil retiré au modèle :
  l'un ne va pas sans l'autre (`ToolFailureConfigTest`, sur le contexte réel).

- **Une connexion absente doit se dire, pas seulement manquer.** Jeton Explorer refusé, serveur éteint
  ou URL fausse donnaient tous une liste d'outils plus courte : le modèle répondait sans ses outils
  Kafka et sans le savoir, la console affichait « Jamais joint » ou « ne déclare aucun service », et le
  journal « Client failed to initialize by explicit API call ». La cause se lit dans la chaîne
  d'exceptions (`McpOutage`), jamais dans le message du SDK, et part vers le modèle, l'appelant et la
  console. Elle va dans le bloc système de la demande, pas dans le premier : une panne invaliderait le
  préfixe mis en cache. Côté 2025, un 404 n'existe que dans le message de l'exception
  (`McpOutageTest`, contre de vrais transports des deux protocoles).

- **Un serveur muet retenait chaque message 40 secondes.** Le provider de Spring AI ouvre lui-même les
  connexions fermées, une par une, pour le délai d'initialisation entier ; la collecte isolée qui prenait
  le relais le payait une seconde fois. `McpConnectionWatch` les ouvre avant lui, en parallèle, une
  poignée de main à la fois par connexion, et n'attend que `kex.mcp.runtime.connect-wait` ; une
  connexion absente n'est alors plus interrogée (`AgentToolRegistryTest`, `McpOutageTest`). Le provider
  de Spring AI porte les connexions des deux protocoles : le contourner pour une seule époque retire
  les outils de l'autre.

- **Les connexions livrées en savaient moins que celles ajoutées à la main.** Aperçu, diagnostic et
  rafraîchissement ne regardaient que les connexions de la console : Argos Explorer et Argos Architect
  répondaient « inconnu », et leurs prompts n'apparaissaient nulle part. Leur client est partagé avec
  l'agent : le relire sans le fermer. Les rafraîchir ne suffit pas à l'écran, le modèle lit le cache de
  Spring AI : sans `McpToolsChangedEvent`, il garde les anciens outils
  (`McpStreamableHttpIntegrationTest`, `McpDeclaredRefreshIntegrationTest`).

- **Argos Architect ignore en silence un `--toolsets` qu'il ne connaît pas.** `essential,argos,kafka` sur une
  image 0.8.1, qui n'a pas `essential`, laisse dix outils sans une erreur : `MYARCHITEC_TOOLSETS=all` avec une
  image figée.

- **Une vue se compose sur le résultat entier, pas sur ce que lit le modèle.** Elle venait après la borne
  de `max-result-chars` : au-delà de 12 000 caractères, le JSON coupé n'était plus lisible et la vue
  disparaissait sans un mot, surtout sur les gros audits. `ToolInvocationPolicy.screenedResult` rend les
  deux textes, filtrés pareil (`RecordingToolCallbackProviderTest`).

- **Le protocole MCP 2026-07-28 rend une autre enveloppe que celui de 2025.** `{"content":[…],
  "structuredContent":…}` au lieu d'une liste : `McpResultText` ne l'ouvrait pas, donc ni vue ni contrôle de
  couverture. Elle n'est ouverte que si le texte et la structure disent la même chose
  (`McpResultTextTest`).

- **Un outil d'une connexion ajoutée en console s'appelle `connexion__outil`.** Chercher un présentateur par
  nom exact le ratait toujours (`A2uiSurfaceComposer.simpleName`, `A2uiSurfaceComposerTest`).

- **Une notification d'avancement arrive sur le fil du transport, pas sur celui de l'outil.** Deux fils
  émettaient alors dans le même flux SSE, et Reactor refuse l'émission concurrente : `ToolCallRecorder.emit`
  est synchronisé. Côté faux serveur, une notification non vidée du tampon part avec la réponse, trop
  tard pour être affichée (`ToolProgressIntegrationTest`).

## Supervision, décisions et mesures

Cycle d'analyse, états, preuves, autonomie, verrous, vérification après action.

- **La carte d'approbation montre l'appel qui part, pas ce que le modèle a proposé.** Elle affichait
  `actionArguments`, alors que l'exécution y superpose les arguments fixes de la liaison, ce que rend la
  simulation et l'identité de la décision : un humain pouvait approuver `source_path: /etc` quand
  `/target` partait, ou ne jamais voir un `allow_build: true` fixé par l'exploitant. `PlannedCall.of`
  est désormais l'unique calcul, appelé par `execute` et par `GET …/decisions/{id}/call` ; chaque
  argument dit son origine, et `SupervisionServiceTest` vérifie que l'appel montré est l'appel envoyé.

- **L'état de l'agent regarde aussi ce qui le rend capable d'agir.** Sans clé de modèle il est
  `DEGRADED`, jamais analysé il est `UNKNOWN` : un vert en tête d'écran affirmerait que tout va
  bien au-dessus d'un bandeau qui dit « Aucune analyse exécutée ».

- **Un état illisible vaut `UNKNOWN`, jamais `OK`.** Une donnée manquante et une donnée saine se
  ressemblent dans un tableau de bord, et les confondre fait rater une panne.

- **Un relevé partiel prouve une présence, jamais une absence.** Un `OK` rendu sur une passe
  incomplète redevient `UNKNOWN` ; un `ERROR` tient. Une couverture non remontée ne dégrade rien —
  la plupart des serveurs MCP n'en portent pas.

- **Une mesure absente n'est jamais zéro.** Un lag à `0` affirme « rattrapé » ; une mesure absente
  n'affirme rien. Les confondre fait lire un consumer à l'arrêt comme un consumer à jour.

- **Le mode d'exécution ne peut que restreindre l'autonomie d'une capacité.** L'élargir depuis le
  mode ouvrirait d'un coup des actions délibérément mises sous supervision.

- **Un plancher de confiance par capacité ne peut que relever le plancher global.** L'abaisser
  rendrait le plancher global illisible : sa valeur ne dirait plus rien sans relire chaque ligne.

- **Un taux calculé sur zéro verdict est un chiffre inventé.** Le taux de pertinence reste `null`
  tant qu'aucun humain n'a tranché : un `0` se lirait « l'agent se trompe toujours ».

- **Pas de `@Scheduled` nu sur le cycle de supervision.** En multi-instance, chaque réplique lancerait
  le sien et les actions partiraient en double. Le planificateur passe toujours par un `CycleLock` : en
  base sous `shared-memory`, local seulement quand l'exploitant déclare `schedule.single-instance`.

- **Le bandeau d'état ne recopie jamais le corps brut d'une exception amont.** `stateReason`
  concaténait `last.failure()` — souvent le JSON renvoyé par le fournisseur du modèle — dans une
  phrase censée s'afficher en tête de chaque écran. Le détail technique reste dans le déroulé du
  cycle et l'audit, qui le portaient déjà ; le bandeau ne dit que où le trouver.

- **`pg_advisory_lock` ne survit pas à un `JdbcTemplate` adossé à un pool.** Un verrou consultatif
  Postgres s'attache à la connexion qui l'a pris ; `JdbcTemplate` en emprunte une par appel, sans
  garantie que l'appel qui relâche tienne la même que celui qui a pris. `SupervisionScheduler` verrouille
  donc avec une ligne à jour d'expiration (`UPDATE ... WHERE locked_until < ?`), qui n'a pas ce
  problème et expire d'elle-même si la réplique qui la tenait tombe en plein cycle.

- **Un battement d'ordonnanceur se garde régulier ; c'est la décision d'agir qui s'adapte.**
  Reprogrammer `@Scheduled` à chaud demanderait de manipuler l'ordonnanceur ; un battement fixe qui
  s'abstient se lit dans les journaux et se teste sans horloge réelle. Et il ne prend pas le verrou
  quand il s'abstient : une réplique qui juge le cycle non dû n'a pas à bloquer les autres.

- **Une anomalie sans outil cité n'est qu'une affirmation.** `CycleAnalysis.findings` exige qu'une
  observation cite un appel abouti du cycle ; sinon ni alerte ni décision, et le processus redevient
  `UNKNOWN`. Une fixture de test qui simule une anomalie doit donc porter l'appel (`MEASURED`) et le
  `tool` de l'observation — sans eux, elle teste désormais l'écartement, pas l'anomalie.

- **Un déclencheur se choisit dans le texte réellement comparé.** Les règles tirées des refus
  auraient pris la capacité pour déclencheur ; mais le prompt du cycle ne nomme jamais les
  capacités, seulement les processus — la règle ne se serait jamais activée. Ses déclencheurs sont
  donc les noms des processus visés par les refus.

- **Une postcondition relue aussitôt l'action ne voit pas un effet appliqué en différé.** Autoroutes
  publie une déclaration sur Kafka et l'applique ensuite : la relecture immédiate rendait l'ancienne
  version, et `VERIFICATION_FAILED` tombait sur une action réussie. `verification.settle` relit une
  contradiction — seulement elle — jusqu'à l'échéance. Le banc de bout en bout de la suite Convergence
  l'a montré ; aucun test unitaire ne le pouvait, le faux outil répondait juste du premier coup.

- **Un échange de cycle ne parle que de son processus.** Chaque processus a désormais son échange ; une
  ligne rendue sur un autre processus est écartée à la fusion, sans quoi elle compterait deux fois.

- **Un audit « append-only » par convention n'est pas un audit infalsifiable.** `JdbcAuditRepository`
  n'écrivait jamais de mise à jour, mais rien n'empêchait d'en faire une en base, et rien ne l'aurait
  montré. Chaque entrée porte maintenant son rang et l'empreinte de la précédente (`AuditChain`), sous
  un index unique qui empêche deux répliques de faire bifurquer la chaîne. Deux détails font tenir
  l'empreinte : l'horodatage est ramené à la milliseconde avant l'écriture (une colonne qui tronque
  davantage rendrait une autre empreinte à la relecture), et chaque champ est encodé avec sa longueur,
  `null` distinct du vide (sans cela, déplacer un caractère d'un champ au suivant ne changerait rien).
  Une chaîne ne voit pas la troncature de sa fin : `headSeq` et `headHash` sont là pour être relevés
  ailleurs.

- **Une alerte déterministe vaut mieux qu'un juge, et ne doit accuser que ce qu'elle établit.** Le
  chat n'avait pas l'équivalent de la règle « une anomalie sans outil cité n'est qu'une affirmation » :
  `AnswerEvidence` compare les chiffres d'une réponse aux résultats d'outils reçus. Trois choix la
  gardent honnête. Un résultat que `ToolResultEvidence` n'a pas pu relire (`result` nul : texte libre,
  trop long) donne `UNVERIFIABLE`, jamais `UNSUPPORTED` — l'absence d'un chiffre n'y prouve rien. La
  comparaison ne garde que les chiffres, donc « 1,5 » passe pour « 15 » : un oubli plutôt qu'une fausse
  accusation. Et un nombre n'est jamais couvert par un préfixe plus court (« 12 » ne fonde pas « 120 »).
  Un motif de nombre trop gourmand avait fait lire « en 2026, 12 partitions » comme un seul nombre :
  une virgule suivie d'une espace ne relie rien, et une espace ne relie que des milliers.

- **Une liste « épuisée » ne l'est que pour ce qu'elle a accepté de lister.** `kex_list_topics` écarte
  les files de rebut (`*.dlq`, `*.dlt`) sauf `includeDeadLetters`, et rend tout de même
  `stopReason: EXHAUSTED`. `kafka_topology_crosscheck` comparait cette liste aux noms du code : sur un
  vrai cluster, `billing.dlq`, bien présent, ressortait « déclaré, non retrouvé dans le cluster » sur un
  relevé dit complet — une absence affirmée à tort. Le croisement demande désormais les files de rebut
  (`KafkaViewService.topics(true)`). Tests : `KafkaViewServiceTest`, `TopologyCrosscheckServiceTest`.

- **`Double.toString` n'est pas la forme JCS d'un nombre.** L'empreinte d'un manifeste ARGOS doit
  être celle d'Argos Architect à l'octet près ; la tentation est de partir de `Double.toString`, qui
  rend bien les chiffres les plus courts depuis le JDK 19 — sauf que sa spécification en garde au
  moins deux, et rend `4.9E-324` là où ECMAScript et Python écrivent `5e-324`. `ManifestHash`
  cherche la plus petite précision qui relit le même double. Les vecteurs de `ManifestHashTest`
  viennent de `manifest_hash.py` : un changement d'un côté se vérifie contre l'autre.

- **Le contrat en vigueur n'est pas la dernière proposition, c'est la dernière approuvée.** Un nouveau
  manifeste passe la proposition approuvée mais pas encore appliquée à `SUPERSEDED` et en ouvre une à
  valider. Ne lire que les états `APPROVED` à `VERIFIED` éteignait donc le contrôle des exigences à
  chaque merge, jusqu'à la validation suivante. `RequirementService.inForce()` se fie à `approvedBy`.
  Test : `RequirementServiceTest.seul_un_contrat_approuve_est_controle_et_un_manifeste_en_attente_ne_l_eteint_pas`.

- **Une part d'erreurs sans erreur n'a pas de série.** Un compteur 5xx naît avec la première erreur :
  `sum(rate(5xx)) / sum(rate(total))` ne rend rien pour un service sain, et le dirait non mesuré. À
  l'inverse, tout remplacer par zéro dirait sain un service jamais collecté. `RequirementQuery` ne met
  `or vector(0)` qu'au numérateur : seul le total prouve que la mesure existe.

- **Une alerte résolue ne parle que pour elle.** `InvestigationEngine.resolved` annulait l'investigation
  reçue même quand d'autres alertes s'y étaient rattachées : la fin de la première faisait taire les
  suivantes, encore actives. Une investigation qui porte des signaux n'est plus annulée ainsi. Test :
  `InvestigationTopologyTest.la_fin_d_une_alerte_n_annule_pas_celles_qui_s_y_sont_rattachees`.

- **Un signal renvoyé n'est pas un signal de plus.** Alertmanager renvoie une alerte active à chaque
  `repeat_interval` : corrélée, elle ajoutait à chaque fois la même ligne à l'investigation. `ingest` la
  rend désormais comme un doublon. Test :
  `InvestigationTopologyTest.un_signal_renvoye_est_un_doublon`.

- **Un fan-out en lot sans sémaphore fait déclencher son propre bulkhead.** `AmisPrometheusClient`
  protège chaque source par un bulkhead à 4 appels simultanés avec rejet immédiat : paralléliser un
  lot de 6 requêtes ENF sur la même source sans borner le lot renvoyait `SOURCE_UNAVAILABLE` sur les
  2 dernières. `AmisRequirementFacade.evaluate` borne chaque lot par un `Semaphore(4)` aligné sur le
  bulkhead. Test : `AmisLot5AndPerformanceTest.d4_facade_enf_evalue_en_parallele_et_preserve_ordre_entree`.

- **L'agent du chat doit lire le constat que la console affiche déjà.** Il ne recevait que
  `pending_decisions` : « qu'est-ce qui ne va pas ? » lui faisait refaire l'enquête outil par outil, à
  côté d'alertes établies. `supervision_state` rend le dernier relevé, daté, en disant quand l'absence
  d'alerte ne prouve rien (aucun cycle, cycle périmé ou en échec). Mêmes rôles que
  `pending_decisions`. Tests : `SupervisionStateToolTest`, `AgentServiceTest`.

- **Un titre écrit par le modèle n'est pas une identité.** L'alerte s'identifiait par processus et
  titre : « Retard de 5 400 messages » devenait une nouvelle alerte au cycle suivant, ancienneté et
  responsable perdus. Le modèle reçoit les alertes ouvertes sous des repères courts (`openAlert`) et
  désigne celle qu'il reconnaît ; un repère hors liste est ignoré. Jamais de rapprochement par
  ressemblance : confondre deux symptômes ferait passer le second pour pris en charge. Test :
  `AlertFollowUpTest`.

- **Une alerte absente du dernier cycle n'est résolue que si ce cycle pouvait la voir.** Processus
  `UNKNOWN`, relevé incomplet, maintenance, anomalie sans mesure citée, cycle en échec ou sans budget :
  elle devient `UNCONFIRMED`, avec la raison, et garde son responsable. Elle disparaissait de l'écran
  sans laisser de trace. Test : `AlertFollowUpTest`.

## Compétences et mémoire long terme

Revue, classement, rejeu, règles tirées des refus, charte.

- **Le nom d'un validateur ne se relit pas dans un motif libre.** L'incident retenu ne gardait que
  la résolution « Confirmée par alice : … » : afficher qui avait validé aurait demandé de parser une
  phrase. L'acteur authentifié est transmis jusqu'à `IncidentRecord.validatedBy` ; un incident plus
  ancien reste validé par construction, mais son validateur s'affiche « non enregistré ». De même,
  une compétence retirée ne garde dans sa fiche que celui qui l'a retirée : son approbateur ne vient
  que de l'audit, et reste `null` hors de la fenêtre d'audit lue (`investigation.OperationalMemory`).

- **L'empreinte d'un `SKILL.md` ne prouve pas que l'entrée le décrit.** L'import vérifiait que les
  octets reçus étaient ceux du manifeste, jamais que le nom et la description du catalogue étaient
  ceux du fichier : un texte pouvait entrer en revue sous l'étiquette d'un autre. L'extension Skills
  exige la comparaison champ par champ ; elle a trouvé les fixtures de `McpSkillImporterTest`, dont
  la description du catalogue n'était pas celle du fichier servi (`frontmatterMismatch`).

- **Une troncature sans critère de tri choisit au hasard.** `limit(5)` sur les compétences
  approuvées suivait l'ordre du dépôt : la sixième n'agissait jamais et rien ne le disait. Un
  plafond se double toujours d'un ordre explicite (`SkillsService.ranked`, la plus récemment
  approuvée d'abord) et d'un endroit où lire ce qui tombe au-delà (`/api/agent/skills/curation`).

- **Noter une compétence sans télémétrie d'usage, c'est inventer un chiffre.** Le curateur ne dit que
  ce qui est mesurable — laquelle agit, laquelle dort, laquelle en double une autre, laquelle n'a pas
  été revue depuis longtemps. Il ne retire rien non plus : retirer change le prompt de toutes les
  conversations suivantes, donc même circuit humain que l'approbation.

- **Un plancher de confiance ne retient pas ce que l'humain reprochait.** Il dit « moins souvent » ;
  le motif de refus, lui, dit pourquoi. Au-delà de N refus concordants, `RepeatedRefusals` part vers
  `skills`, qui en propose une règle — par événement, pour que la supervision n'ait pas à connaître
  la bibliothèque de compétences, ni l'inverse.

- **Une proposition reformulée à chaque passage échappe à la déduplication.** Le texte tiré des refus
  est déterministe et sans appel au modèle : sinon la file de revue voit dix fois la même règle.

- **La charte ne passe pas par une revue, contrairement à une compétence.** Une compétence naît d'une
  proposition du modèle ; la charte n'a pas d'autre auteur qu'un `ADMIN` authentifié, et la faire
  approuver reviendrait à se faire approuver par soi-même. Elle reste de la donnée de référence : elle
  restreint ce que l'agent propose, elle n'élargit jamais une autonomie.

- **Un déclencheur se renormalise à la comparaison, pas seulement à la proposition.** Une entrée
  importée ou écrite hors de `SkillsService.propose` garde sa casse et ses accents : « Lettre morte »
  ne correspondait jamais à une demande normalisée. `matches` normalise les deux côtés.

- **Un index n'a de sens que là où l'on peut lire.** `read_skill` remplace le texte des compétences
  de domaine par une ligne d'index ; une tâche à allowlist vide (planification) ne peut appeler aucun
  outil, et y aurait reçu des procédures qu'elle ne pouvait pas ouvrir. L'index n'est donc posé que
  si un outil est permis, et une invariante reste toujours recopiée en entier.

- **Deux surcharges `f(LearningEntry)` et `f(List<LearningEntry>)` rendent un `null` littéral
  ambigu.** Le rejeu groupé a fait passer `SkillsService.injectable` et `LongTermMemoryService.durable`
  d'une candidate à une liste : garder la surcharge unitaire cassait chaque appelant qui passait
  `null`. Il n'y a donc plus que la liste, vide ou `null` hors rejeu ; `AgentService` a gardé `probe`
  et ajouté `probeTogether`, d'un nom distinct pour la même raison.

- **Un texte identique à une compétence rejetée ou retirée est refusé, y compris par un test.**
  `SkillsService.propose` rend `409` (`SkillAlreadyJudgedException`) ; `console.mjs` retire sa
  procédure en fin de parcours, et une seconde exécution contre le même agent échouait en
  « 409 !== 201 ». Son texte porte donc un horodatage.

- **Une empreinte vérifiée par le navigateur n'est qu'une affirmation.** L'import des compétences
  de l'Explorer recalculait SHA-256 dans la console, puis postait le texte et la « preuve » à
  `POST /api/agent/skills`, qui accepte n'importe quel texte : le serveur ne savait rien de ce qui
  avait été vérifié, Web Crypto manque hors HTTPS, et la compétence partait sans déclencheur — elle
  aurait pesé sur toutes les conversations. L'import passe désormais par `McpSkillImporter`, qui lit
  et vérifie lui-même les octets reçus et pose des déclencheurs tirés du nom.

## Persistance et migrations

Flyway, JDBC, profil shared-memory.

- **Un `CREATE TABLE IF NOT EXISTS` posé à la construction n'est pas une migration, même
  idempotent.** Il ne rejoue rien dans l'ordre et ne dit jamais ce qu'une base donnée porte
  réellement — `kex_agent_memory` avait déjà eu besoin d'un second `ALTER TABLE ADD COLUMN IF NOT
  EXISTS` pour `owner`, preuve que « ça ne change jamais » ne tenait pas. Flyway prend le relais
  sous `shared-memory`, avec la même exclusion par défaut que `DataSourceAutoConfiguration` :
  `FlywayAutoConfiguration` ne se déclenche que sur `flyway-core` au classpath
  (`@ConditionalOnClass`), pas sur un bean `DataSource` déjà là — sans l'exclusion, elle tenterait
  de migrer une base absente hors de ce profil.

- **Retrofiter Flyway sur une base qui tournait déjà sous l'ancien mécanisme veut dire que `V1` doit
  réellement s'exécuter, pas être sautée.** Le défaut de Flyway (`baseline-version: 1`) marquerait
  la première migration « déjà appliquée » sans l'exécuter dès qu'un schéma non vide et non géré
  est détecté — et une table absente de cette base précise (parce que son propre dépôt n'avait
  jamais eu l'occasion de tourner) resterait absente pour de bon. `baseline-version: "0"` place le
  curseur *avant* `V1`, qui garde alors exceptionnellement le style `IF NOT EXISTS` de l'ancien
  mécanisme : elle s'exécute pour de vrai sur toute base, neuve ou partielle, sans jamais échouer
  sur ce qui existe déjà. `FlywayBaselineRetrofitTest` le prouve dans les deux sens.

- **Un dépôt JDBC testé seul, contre son propre H2, ne passe plus par le contexte Spring qui
  applique une migration.** Une DDL réécrite à la main dans le test diverge tôt ou tard de celle
  que la production exécute réellement, en silence. `FlywayTestSchema.migrate(dataSource)` rejoue
  la vraie migration avant chaque test qui construit son propre `DataSource`.

- **Un mot de passe par défaut finit en production.** `kex` / `kex` ouvrait la base des conversations et de
  l'audit à qui lisait le dépôt. Un secret manquant doit arrêter le démarrage, jamais trouver une valeur :
  `${VAR:?…}` dans Compose, `${VAR}` sans défaut dans le YAML de Spring (`SharedMemoryProfileTest`).

## Console et espace utilisateur

Rendu, interactions, accessibilité, surfaces et thèmes de l'interface sans build.

- **Un panneau s'enregistre dans le registre de `core.js`**, avec la clef d'URL qui le rouvre. Un
  panneau ouvert hors registre est fermé au premier routage par les autres, qui ne le connaissent
  pas — et le bouton Retour ne le referme pas.

- **Un tri lit `data-sort` quand l'affiché ne se trie pas.** « il y a 4 min » ou « 200 000 » avec
  son espace fine, rangés par ordre alphabétique, donnent un ordre qui a l'air juste.

- **Une barre de défilement en survol (macOS, la plupart des Chromium) ne prouve rien à l'écran.**
  `.scroll-x` défilait bel et bien, mais sans indice tant qu'on n'avait pas touché le pavé
  tactile — la dernière colonne d'un tableau compact semblait simplement coupée au bord du
  panneau. `scrollbar-width: thin` aide là où le navigateur l'honore ; l'ombre peinte avec le
  contenu (`background-attachment: local` par-dessus `scroll`) ne dépend d'aucun chrome de
  navigateur et tient même là où `::-webkit-scrollbar` est ignoré.

- **Un bouton qui part en requête se désactive le temps de l'appel.** Sans cela, un double-clic
  envoie deux fois : la seconde requête se heurte au verrou d'idempotence (`409`) ou à une ressource
  déjà supprimée (`404`), et l'écran rend un toast rouge pour une action qui a pourtant abouti — le
  pire des retours, puisqu'il pousse à recommencer. `busy(...)` dans `core.js`.

- **Une fonctionnalité éteinte n'est pas une panne.** Une route conditionnée par une propriété rend
  `404` quand elle est désactivée : l'afficher en « Ressource inconnue » sous un bouton « Réessayer »
  fait chercher un incident là où il n'y a qu'une propriété à changer.

- **Une grille de cartes prend `auto-fit`, pas `auto-fill`.** `auto-fill` réserve toutes les
  colonnes qui tiennent dans la largeur, même vides : avec un seul serveur MCP connecté — le cas de
  l'installation par défaut — la carte restait étroite dans un coin à côté d'un vide. `auto-fit`
  réduit les colonnes vides à zéro et laisse le `1fr` de `minmax()` redistribuer l'espace aux cartes
  réelles ; les deux ne divergent que quand les cartes ne remplissent pas une rangée entière.

- **Le sondage de fond ne réinitialise pas un bloc déjà rendu.** `render()` effaçait l'hôte avec le
  témoin « Chargement… », plus étroit que le contenu qu'il remplace, avant chaque réponse — y
  compris au quinzième sondage sur un tableau déjà affiché. Le résultat : un flash toutes les 15
  secondes qui donnait l'impression que le bloc n'occupait plus toute la largeur disponible. Le
  témoin ne s'affiche plus qu'au tout premier rendu, quand l'hôte est encore vide.

- **`.shell` veut une hauteur définie, un `min-height` ne borne rien.** Sans hauteur définie, une
  grille CSS dimensionne ses lignes `fr` sur leur propre contenu, pas sur l'espace restant de
  l'écran : un tableau plus haut que l'écran (Audit, Processus, serveurs MCP) faisait alors défiler
  toute la page, rail et barre du haut compris — ni l'un ni l'autre n'ayant de `position: sticky`
  sur desktop. `overflow: auto` sur `main` ne s'active qu'une fois `.shell` en `height: 100dvh`, pas
  `min-height`.

- **`onCredentialChange` ne se déclenche que sur `credentials.set(...)`, jamais sur un jeton relu
  de `sessionStorage` au chargement.** Un abonné qui ne s'exécute qu'à ce changement-là (`whoami()`)
  reste inerte pour quiconque revient sur un onglet déjà connecté — il faut aussi l'appeler une
  fois, directement, dans le bloc de démarrage qui lit `credentials.get()`.

- **Un `<textarea required>` ajouté à un dialogue partagé bloque aussi son bouton Annuler**, tant
  que les deux boutons `submit` restent dans le même `<form method="dialog">` — la validation
  native HTML porte sur le formulaire entier, pas sur le bouton cliqué. `formnovalidate` sur
  Annuler seul referme cette fenêtre : sans lui, un champ obligatoire empêcherait jusqu'à l'abandon
  de l'action qu'il est censé motiver.

- **Étendre une fonction partagée par une douzaine d'appelants change son contrat de retour, pas
  seulement son corps.** `confirmAction` rendait un booléen partout ; lui ajouter un champ de motif
  ne pouvait pas se faire en renvoyant toujours `{ confirmed, reason }`, qui aurait cassé chaque
  `if (!confirmed)` existant (un objet est toujours vrai). Le nouveau champ ne change donc le
  contrat que pour l'appelant qui le demande explicitement (`reasonLabel` fourni) — jamais pour
  ceux qui ne savent pas qu'il existe.

- **Un tiret non échappé dans une classe de caractères `pattern` casse sous le drapeau `v`.**
  Chromium récent compile l'attribut `pattern` d'un `<input>` avec le drapeau `v` (`unicodeSets`),
  plus strict que le mode historique : `[a-zA-Z0-9._-]`, valide partout ailleurs en JS, y jette
  `Invalid character in character class` — un tiret en fin de classe n'y est plus implicitement
  littéral, contrairement au mode sans drapeau. Resté invisible tant qu'aucun test ne soumettait
  réellement le formulaire porteur du motif : la validation native ne compile le `pattern` qu'à la
  soumission, jamais à l'affichage. `[a-zA-Z0-9._\-]` (tiret échappé) compile sous les deux modes,
  sans changer ce que la classe matche.

- **Sous `scroll-snap-type`, `scrollIntoView({ inline: 'nearest' })` ne garantit pas la visibilité.**
  Le défilement s'arrête à moitié, puis l'aimantation recale sur le début de l'entrée voisine : sur
  mobile, l'entrée courante de la navigation restait coupée au bord droit. L'alignement demandé doit
  être celui de `scroll-snap-align` (`start`).

- **Un module de fonctions pures n'importe pas de module d'interface.** `mcp-services.js` est testé
  sous Node ; y importer `mcp-ux.js` et `mcp-ux-guard.js`, qui touchent `Element` et `document` au
  chargement, cassait ce test — masqué en CI tant qu'un script navigateur antérieur échouait, la
  séquence s'arrêtant au premier échec. Les imports à effet de bord vivent chez l'appelant (`tools.js`).

- **Tomcat ne compresse pas une réponse qui porte un ETag fort.** Le corps compressé n'est plus
  celui que l'ETag désigne : `ShallowEtagHeaderFilter` doit écrire un ETag faible
  (`setWriteWeakETag(true)`), sans quoi `server.compression` reste sans effet sur la console. Le filtre
  ne s'applique pas non plus à `/` ni `/app` : ce sont des renvois internes vers `index.html`, que son
  tampon rendait vides.

- **Une fonction éteinte ne s'appelle plus pour lire son 404.** Le navigateur inscrit chaque 404 dans
  sa console, ce qui fait passer une propriété à `false` pour une panne. `whoami` porte `features`,
  lu dans la présence du contrôleur et pas recopié de ses conditions, et `featureApi` (`core.js`)
  rend le 404 sans requête. Un test qui simule une de ces routes doit aussi déclarer la fonction
  active dans `whoami`, puis recharger la page : la déclaration est lue une fois par jeton.

- **`display: flex` sur un `summary` retire son triangle de dépliage dans Chromium.** Le marqueur
  n'existe que pour `display: list-item` ; une hauteur minimale suffit à agrandir la cible.

- **Un `backdrop-filter` imbriqué dans une surface déjà floutée ne floute que cette surface.** Le menu
  « Réglages », ouvert depuis la barre du haut en verre, laissait lire net le contenu de la page à
  travers lui : son flou ne voyait que la barre. Un menu porte donc sa lisibilité par l'opacité
  (`--glass-popover-bg`), et le flou reste réservé aux plans parents.

- **Une animation d'entrée à l'échelle fausse toute mesure prise à l'ouverture.** `scale(.97)` sur
  le menu « Personnaliser » faisait mesurer ses flèches à 31 px pendant 180 ms, et le contrôle de
  cible de 32 px échouait sur un bouton conforme. Les menus entrent en fondu et en translation
  (`popover-in`) ; l'agrandissement reste aux dialogues et aux tiroirs.

- **Une animation d'entrée en `fill-mode: both` laisse un contexte d'empilement derrière elle.** Le
  `transform` final reste posé sur chaque bloc de la vue ; le `z-index` d'un panneau ouvert dedans y
  reste enfermé, et les blocs peints après lui le recouvrent. Sur la vue d'ensemble, 19 boutons de
  « Personnaliser » sur 20 recevaient en fait le clic d'un indicateur. C'est le conteneur du panneau
  (`.overview-customizer`) qu'il faut relever.

- **Une valeur recopiée d'une feuille à l'autre dérive, et un contrôle de contraste ne protège que les
  fonds qu'il regarde.** L'espace utilisateur (`/app`) recopie les valeurs de la console dans sa propre
  syntaxe (`light-dark()`, quand la console bascule par `data-theme`) ; cinq d'entre elles — `surface`,
  `ink`, `soft`, `line`, le verre épais — avaient déjà divergé sans que personne le voie.
  `user-workspace-tokens.mjs` les compare, au lieu de les partager : deux mécanismes de thème, une
  refonte bien plus large que ce que la dérive justifie. En l'écrivant, il a aussi montré que l'accent
  clair (`#167d73`) ne faisait que 4,24:1 sur le bas du dégradé de fond, là où un lien tombe hors d'un
  panneau : `contrast.mjs` ne le mesurait que sur `--surface`. L'accent clair vaut `#14776d`.

- **Un tableau Markdown s'affichait en barres brutes dans le chat.** `renderMarkdown` ne
  connaissait que listes, titres et paragraphes ; le modèle restitue pourtant volontiers un
  classement en tableau, et la réponse arrivait en `|Rang|Topic|` illisible. `markdown-table.js`
  lit le tableau (GFM : en-tête, séparateur d'au moins trois tirets, alignements, barre échappée),
  testé sous Node ; `chat.js` le rend dans un conteneur qui défile seul. Si en plus les mots
  arrivent collés, ce n'est pas le rendu : c'est un découpeur SSE qui retire l'espace de tête des
  jetons — voir l'entrée sur `data:` dans [Modèle et conversation](#modèle-et-conversation), et
  vérifier que le serveur et la console viennent du même build.

- **Le Markdown d'une réponse se lit sans DOM, se rend sans `innerHTML`, et un renvoi `[source:…]` se masque
  avant d'être lu.** Le chat ne savait rendre que paragraphes, listes à puces et titres, l'espace
  utilisateur rien du tout (la réponse y arrivait en texte brut, barres de tableau et `**` compris).
  `markdown.js` produit un arbre — testé sous Node, entrées hostiles comprises —, `markdown-view.js` le rend
  pour les deux surfaces. Trois règles ont chacune un défaut derrière elles : un lien n'est cliquable que vers
  http(s) ou mailto (`safeHref`), parce qu'une réponse recopie ce que des messages Kafka écrits par un tiers
  contiennent ; un marqueur sans compagnon reste du texte, parce qu'une réponse en flux est tronquée et qu'un
  `**` ouvert ne doit pas mettre le reste de la page en gras ; et les renvois `[source:…]` sont remplacés par
  des caractères d'usage privé avant l'analyse, puis remis en boutons — un id contenant `*` ou `_` aurait
  ouvert une emphase au milieu d'un renvoi, et un renvoi coupé entre deux nœuds n'est plus reconnu. Une réponse
  reçue en partie se rend aussi en Markdown : elle n'est pas du texte brut parce qu'elle est incomplète. Et la
  ligne de séparation d'un tableau n'exige pas trois tirets : `|:--|--:|` est ce que les modèles écrivent.

- **Un délimiteur dans du code inline ne coupe ni une emphase ni un tableau, et une erreur en cours de flux
  n'écrase pas le Markdown déjà reçu.** `closingRun` (`markdown.js`) s'arrêtait sur le `*` de
  ``**Topic `orders.*` en retard**`` et `markdown-table.js` coupait les cellules sur `|` dans `` `a|b` `` ;
  côté `chat.js`, un événement `error` en fin de flux réécrivait la bulle entière en texte brut. Les deux
  analyseurs sautent désormais les extraits entre backticks, et `chat.js` laisse le Markdown partiel en
  forme en ajoutant l'erreur sous la bulle.

- **`overflow-wrap: anywhere` sur une cellule empêche le tableau de défiler.** Le conteneur avait
  `overflow-x: auto`, mais une cellule qui peut se couper n'importe où n'impose aucune largeur
  minimale : le navigateur écrasait les colonnes à la largeur de la bulle au lieu de faire défiler, et
  sur un téléphone « 4 000 000 » ou un nom de topic se lisait un caractère par ligne. Quarante lignes
  repoussaient en plus la saisie hors de vue. Les cellules se coupent entre les mots (`break-word`,
  6 à 40 caractères), une colonne alignée à droite ne se coupe pas (`chat-num`), le conteneur est
  borné en hauteur avec un en-tête collant. `console.mjs` le mesure à 390 px.

- **Chaque geste ajouté à la barre du haut se paie sur le titre de la vue.** `.topbar-id` est le seul
  élément élastique de la barre : trois boutons de plus (locataire, actualisation, panneau
  contextuel) l'ont réduit à 0 px de 1024 à 1440 px, sans débordement visible ni erreur — le titre
  disparaissait simplement, et le clic sur `#crumb` d'un test existant échouait par expiration. Les
  gestes secondaires passent en icône par paliers de largeur, `.topbar-id` garde un `min-width`, et
  `shell.mjs` mesure le titre de 1024 à 1920 px.

- **Sur téléphone, un élément qui dépasse élargit le viewport de mise en page au lieu de déborder.**
  La barre du haut, plus large de 30 px que l'écran, faisait passer `innerWidth` de 390 à 421 :
  aucun défilement horizontal mesuré par `scrollWidth - innerWidth`, mais la barre basse décalée de
  9 px hors de l'écran. Seule la position du rail (`surfaces.mjs`) l'a vu. Un libellé de navigation
  long (« Applications & services ») passait aussi sur trois lignes dans la barre basse : elle porte
  désormais un libellé court (`.nav-label-short`), le nom accessible restant l'`aria-label` complet.

- **« Aucune anomalie » n'est un constat que si un cycle a cherché.** Sur une installation qui n'avait
  jamais lancé de cycle, le Centre d'opérations affichait « Alertes actives : 0 » et « Le dernier
  cycle n'a relevé aucune anomalie […] Aucune intervention humaine n'est requise » : un zéro et une
  absence affirmés sans relevé. Le bloc Triage et l'indicateur testent désormais `lastCycleAt` et
  `lastCycle.failure` avant de conclure, et disent « Non mesuré » avec la raison (`shell.mjs`).

- **La palette de commandes ne garde qu'une entrée par adresse.** Ajouter « Flux & intégrations »
  vers `#/integrations` a fait disparaître « Connexions MCP », qui pointait au même endroit et venait
  après : le dédoublonnage par `href` s'applique avant le filtre de recherche. Une vue renommée
  enrichit les mots-clés de l'entrée existante plutôt que d'en ajouter une seconde.

- **Un panneau ouvert n'est pas forcément le bon panneau.** `restoreDrawerFromUrl` ne faisait rien dès
  qu'un panneau était ouvert : passer d'une fiche d'alerte au topic qu'elle cite, puis Retour, laissait
  le topic affiché sous l'adresse de l'alerte. Le panneau retient désormais l'adresse pour laquelle il a
  été ouvert et se rouvre quand elle change ; une lecture arrivée après la fermeture ne le rouvre plus
  (`exploration.mjs`).

- **Le titre d'une vue appartient à `index.html`.** `mcp-ux.js` réécrivait après chargement le titre
  de `#view-integrations` en « MCP & intégrations » : la navigation, la barre et l'onglet disaient
  « Flux & intégrations », la vue disait autre chose, et seul un test lisant le `h1` rendu l'a vu
  (`flux.mjs`). Un module d'amélioration ajoute des blocs ; il ne renomme pas la vue qui les accueille.

- **Une concomitance n'est pas un incident.** Le bandeau du Centre d'opérations annonçait « Incident
  probable » pour plusieurs processus en anomalie au même cycle, alors que `CorrelatedIncident` ne
  repose que sur la simultanéité. Le libellé est « Regroupement corrélé » partout où ce regroupement
  s'affiche (`console.mjs`, `incidents.mjs`) ; le nom du type Java, lui, est resté.

- **Un outil non classé n'a pas de niveau, même par prudence.** En passant à l'échelle N0–N3, prêter
  N3 aux outils sans annotation (« comme le harnais pour un outil inconnu ») leur imposait une
  confirmation que « Effet à vérifier » n'exigeait pas : la boîte modale restée ouverte a bloqué neuf
  vérifications de `console.mjs` à la suite. Un outil non classé est signalé « Non classé », sans
  niveau ni confirmation (`risk-scale.mjs`) ; la prudence du harnais vaut pour ce que l'agent exécute,
  pas pour ce qu'un humain appelle en le voyant.

- **Un filtre actif doit se lire avant que ses valeurs possibles soient connues.** Le sélecteur
  « Processus » du contexte opérateur ne recevait ses options qu'avec la vue d'ensemble. Ouverts à
  froid (rechargement, lien partagé), Audit ou Décisions filtraient bien sur `order-integration`,
  mais le sélecteur, sans option correspondante, affichait « Tous ». `showContextProcess` pose
  l'identifiant en option provisoire, renommée quand les processus arrivent (`shell.mjs`).

- **Une encre d'état se mesure sur son fond pâle, pas sur le blanc.** `--ok` (#15803d) et `--warn`
  (#b45309) passaient sur blanc mais tombaient à 4,3:1 et 4,4:1 sur `--ok-soft` et `--warn-soft`,
  le fond des étiquettes d'état ; `kbd` en `--ink-3` tombait sous 4,5:1 sur le verre de la barre en
  thème sombre. Les teintes sont assombries (#166534, #a14a0a), `kbd` passe en `--ink-2`, et
  `surfaces.mjs` calcule le ratio de chaque étiquette dans les deux thèmes.

- **Un élément ajouté à une grille à deux colonnes décale tous les suivants.** L'étiquette
  « Regroupement corrélé » (lot 3) a pris la seconde cellule de la carte d'incident : le titre est
  passé dans la première colonne, dimensionnée sur son contenu, et nature et décomptes se sont
  retrouvés dans une seconde colonne de quelques pixels, cassés presque mot par mot. Chaque enfant
  d'une grille dit sa colonne (`grid-column: 1 / -1` pour ce qui couvre la carte) ; le test mesure
  la hauteur des lignes, pas seulement leur présence (`lecture-metier.mjs`).

- **Ôter le JSON d'une décision ne doit pas ôter sa cible.** Les arguments transmis à l'outil
  encombraient la liste des décisions ; les replier partout aurait fait approuver un humain sans
  voir ce qui part vers l'outil d'écriture. Ils quittent la liste, mais restent visibles, lisibles
  clé → valeur, là où l'on approuve (`actionParameters`).

- **Une phrase composée autour d'un texte du modèle ne re-ponctue pas.** « … : ${analysis}. »
  donnait « orders.. » dès que l'analyse finissait sa phrase. Le point n'est ajouté que s'il manque.

- **`flex: 1; min-width: 0` sur un titre de carte le laisse rétrécir à rien.** À 390 px, case,
  heure et étiquette d'état gardaient la ligne : le titre d'une décision tombait à 36 px, cassé mot
  par mot et recouvert par l'étiquette. Une base (`flex: 1 1 12rem`) fait passer l'étiquette à la
  ligne, pas le titre. Rien ne débordait de la page : seul un test à largeur de téléphone le voit.

- **Un `id` est unique dans tout le document, pas seulement parmi les contrôles.** Le titre
  « Protocole » de la page Serveur MCP portait `id="mcp-protocol"`, comme le sélecteur du
  formulaire d'ajout, plus bas dans `index.html`. `$('#mcp-protocol').value` lisait le titre :
  `undefined`, et « 2026-07-28 (sans session) » n'était jamais transmis. Le contrôle des doublons
  de `ui-controls.mjs` ne regardait que les contrôles interactifs ; il regarde tout.

- **Un titre visuellement inutile peut manquer au plan.** Décisions passait de `h1` aux `h3` des
  cartes : un lecteur d'écran qui navigue par titres perd le niveau de la liste. Un `h2.sr-only`
  le rend sans rien changer à l'écran.

- **Une couverture ne se lit pas sur son seul `stopReason`.** « Relevé partiel (EXHAUSTED) »
  affichait le code brut et une contradiction : `EXHAUSTED` dit que tout a été lu, `complete=false`
  dit le contraire. `vocabulary.js` traduit chaque raison et nomme ce cas « couverture
  contradictoire » au lieu de choisir l'un des deux. Test : `src/test/frontend/vocabulary.mjs`.

- **Un score sous son seuil ne s'affiche jamais égal au seuil.** `toFixed(2)` rendait 0.8499
  « 0.85 » à côté d'un seuil de 0.85 et d'un verdict « non retenue ». `formatScore` tronque vers le
  bas quand l'arrondi atteindrait le seuil. Test : `vocabulary.mjs`, `investigations.mjs`.

- **Une mémoïsation partagée ne doit pas absorber un geste explicite.** La liste des topics et la
  carte des flux lisent `/kafka/topics` dans le même chargement ; le cache de 5 s qui leur évite deux
  lectures avalait aussi « Actualiser », qui ne touchait plus le broker. La liste relit toujours,
  la carte réutilise sa lecture. Test : l'assistant Flink SQL de `console.mjs`.

- **Le pointeur suspend le sondage de fond.** `paused()` gèle un tableau ou une carte des flux
  survolé ; un test navigateur qui attend un sondage écarte d'abord la souris laissée par le geste
  précédent, sinon un changement de mise en page suffit à le faire échouer.

- **Un résultat d'audit est une phrase, pas un code.** Le serveur écrit « FAILED — motif », « Échec »
  ou « Expirée » ; l'Activité comparait à `'FAILED'` seul, et chaque échec de l'agent s'affichait
  « OK ». Un audit illisible y passait en outre pour un audit vide. `auditOutcome` lit l'état en tête
  de phrase, et les rangs de la frise disent « non lu ». Test : `dense-views.mjs`.

- **Un ordre enregistré doit être relu dans cet ordre.** La disposition du tableau de bord était
  relue en parcourant l'ordre par défaut : les flèches de « Personnaliser » ne déplaçaient rien, et
  aucun test ne le voyait, seule la visibilité étant vérifiée. L'ordre a maintenant sa clé
  (`kex.agent.dashboard-order`) ; celui des anciennes dispositions, jamais appliqué, est ignoré.
  Test : `dense-views.mjs`.

- **Une source absente ne se dessine pas comme une piste vide.** La fiche incident n'avait ni
  déploiements ni responsable : Kafka n'en garde aucune trace. Les déploiements viennent désormais
  du topic que la CI/CD alimente côté Explorer (`kex_deployment_events`) ; sans source déclarée
  (`NOT_CONFIGURED`, `SOURCE_MISSING`), aucune piste n'est tracée et la légende le dit, car une piste
  vide se lirait « rien n'a été déployé ». Le « responsable » affiché est l'équipe que la topologie
  déclare autour du topic choisi, nommée propriétaire, jamais responsable affecté. Test :
  `src/test/frontend/incident-sources.mjs`, `incidents.mjs`.

- **La topologie est éteinte sur l'agent de la CI.** `topology.load()` rend `{ disabled: true }`
  dès que `whoami` la déclare éteinte, avant toute requête : simuler `/api/agent/topology` seul ne
  suffit pas, il faut aussi allumer `features.topology` dans `whoami`. Test : `incidents.mjs`.

- **Une mesure absente se trie sans valeur, pas par son texte.** `sortable` (`core.js`) lisait le
  texte d'une cellule sans `data-sort` : « non mesuré » n'est pas un nombre, la colonne entière
  basculait en tri alphabétique et la mesure absente remontait en tête au tri décroissant — un
  groupe illisible présenté comme le plus en retard. La vue Kafka (`measuredCell`) avait le même
  motif. Une cellule qui porte `.unmeasured` sans `data-sort` vaut désormais « vide » et reste en
  bas dans les deux sens. Test : `src/test/browser/a2ui.mjs`.

- **Un tableau A2UI vide dit pourquoi quand sa vue le sait.** Le rendu affichait « Aucune ligne
  rendue par l'outil » et ignorait la `note` du `DataTable` : la vue de la file de rejets, qui écrit
  « Aucune clé répétée dans l'échantillon », et la carte de décision, qui écrit « Aucune simulation
  prévue pour cette action », se lisaient comme si l'outil n'avait rien rendu. Les tests des
  présentateurs ne lisaient que le modèle de données, où la phrase était juste. Test :
  `src/test/browser/a2ui.mjs`.

- **Une courbe de tendance coupe sur un trou, elle ne passe pas par zéro.** `sparkline` traçait
  `value ?? 0` : un relevé manquant ressemblait à un retard résorbé. Un cycle en échec rend
  `anomaliesDetected = 0` parce qu'il n'a rien lu ; la tendance le traite comme non mesuré. Test :
  `src/test/browser/console.mjs`.

- **Une règle CSS l'emporte sur un attribut de présentation SVG.** `fill="none"` posé sur le tracé
  des prévisions cédait devant `.forecast-history-line { fill: … }`, écrite pour les points : la
  courbe se remplissait d'aplats. Test : `src/test/browser/forecasts.mjs`.

- **Un `dl` par ligne garde la marge du navigateur.** `definition()` rend un `dl` par couple ; sans
  `margin: 0`, chaque ligne prenait 28 px de vide, sur les cartes de décision comme dans les
  panneaux. Test : `src/test/browser/console.mjs`.

- **La couleur d'un retard suit l'état du processus.** Tout retard non nul s'affichait en orange,
  même sur un processus OK : une couleur d'alerte permanente ne se lit plus. Test :
  `src/test/browser/console.mjs`.

- **Un message lu avant la connexion ne nomme pas la configuration.** Le repli du 503 et le dialogue
  de connexion affichaient `kex.agent.api-key` et `sessionStorage` : inutile à qui veut entrer, et un
  renseignement pour qui n'a pas la clé. Le message dit quoi faire et qui prévenir ; la propriété
  reste dans `docs/CONFIGURATION.md`. Test : `src/test/frontend/user-messages.mjs`.

- **Une vue opt-in ajoutée au rail ne doit ni déplacer les trois entrées de tête ni dépasser 7 entrées primaires.**
  `src/test/browser/shell.mjs` vérifie l'ordre de tête (`overview`, `processes`, `integrations`) et
  `first-run.mjs` borne la barre mobile à 7 entrées primaires. Une vue optionnelle comme *Supervision
  AMIS* se place en entrée secondaire masquée hors `whoami.features.amis` et se charge à la demande
  (`import('./amis.js')`). Tests : `src/test/browser/shell.mjs`, `ConsoleTest`.

- **Une liste tronquée se trie par gravité avant de l'être.** La synthèse gardait huit processus dans
  l'ordre déclaré, favoris en tête : un processus en erreur déclaré neuvième n'y figurait pas. Test :
  `src/test/browser/supervisor-triage.mjs`.

- **Un sondage qui n'apporte rien ne redessine rien.** Toutes les 15 s, la fiche d'incident était
  reconstruite : la preuve ouverte se refermait et les changements Kafka lus disparaissaient. La fiche
  inchangée garde son nœud (`render` accepte un nœud déjà en place) ; redessinée, elle rouvre les
  mêmes preuves. Un âge relatif y passe par `ageText`, sinon il se figerait. L'assistant contextuel ne
  suspend plus le sondage : il est non modal, à côté d'une vue qu'on lit. Test :
  `src/test/browser/supervisor-triage.mjs`.

- **L'assistant ouvert depuis un incident passe par le flux, comme la Conversation.** L'appel bloquant
  le laissait muet jusqu'à la fin, sans arrêt possible, et le contexte transmis taisait depuis quand
  l'incident durait et quel outil portait chaque mesure. Un seul lecteur de flux (`sendStreaming`) sert
  les deux. Test : `src/test/browser/supervisor-triage.mjs`.
- **Un identifiant sans espace sort de son bandeau sans élargir la page.** Le relevé partiel d'une vue A2UI
  nomme ce qui n'a pas été lu ; l'identifiant d'une série suivie fait 64 caractères, et au téléphone sa fin
  était coupée alors que le contrôle de largeur de la page passait. `.a2ui-coverage` coupe donc n'importe où,
  dans la console et dans `/app`, et `a2ui.mjs` mesure le bandeau contre sa vue, pas contre la page.
- **La zone qui défile n'est pas toujours celle qu'on croit.** Au bureau, c'est `main` et non `#transcript` :
  écrire `transcript.scrollTop` n'y faisait rien, et la deuxième réponse d'une conversation restait sous
  l'écran. `chat.js` amène la question envoyée en haut par `scrollIntoView`, qui vaut pour les deux mises en
  page, et cesse dès que quelqu'un a fait défiler. Au téléphone, deux zones emboîtées ne laissaient voir que
  deux lignes : il n'en reste qu'une. Test : `a2ui.mjs`, « la question suivante monte en haut ».
- **Quitter une conversation n'arrête pas ce qu'elle attend.** L'arrêt du flux revenait écrire « Flux
  interrompu » dans la conversation suivante, et un appel bloquant y posait sa réponse. `shownConversation`
  change à chaque départ ; ce qui revient ensuite va dans l'historique, pas à l'écran. Test : `a2ui.mjs`,
  « quitter une conversation pendant la réponse ». Purgée pendant sa réponse, elle se réécrivait même dans le
  navigateur : `purged` l'empêche.
- **La conclusion de l'agent ne sert pas d'entrée à une investigation.** La carte de l'alerte est donnée au
  modèle qui enquête : y copier une réponse de conversation lui dicterait son hypothèse. `answer-actions.js`
  ne transmet que la question. Jointe à une alerte, la réponse est relue par une personne et la note dit
  qu'elle vient de l'agent. Test : `a2ui.mjs`, « ouvrir une investigation transmet la question ».

## Tests

Mockito, Playwright, scripts navigateur et leur indépendance.

- **Un état d'agent qui arrive par deux chemins se simule sur les deux.** La console rend la pastille
  et `#freshness` depuis `/supervision/status` *et* depuis `agent` de `/supervision/overview`. Le test
  « motif d'état long » de `first-run.mjs` ne simulait que `/status` : quand la vue d'ensemble
  répondait après, son état réel (`IDLE`) effaçait l'`ERROR` simulé, et le lien vers le déroulé
  n'apparaissait jamais — rouge en CI selon l'ordre d'arrivée. Simuler un état, c'est simuler
  chaque réponse qui le porte.

- **Une classe `@Configuration` imbriquée dans un test entre dans le contexte de l'application.**
  `@SpringBootApplication` scanne son paquet et tout ce qui est en dessous, classes de test
  comprises dès qu'elles sont sur le classpath. Une configuration de test qui déclarait un
  `ObjectMapper` nu, pour un `ApplicationContextRunner`, a ainsi remplacé celui de l'application
  (déclaré `@ConditionalOnMissingBean`, avec le module `java.time`) dans `HarnessWiringTest`, qui
  échouait ensuite à écrire un `Instant` — dans un autre paquet, sans lien apparent. Une
  configuration de test reste sans `@Configuration` (`@EnableConfigurationProperties` suffit à
  `withUserConfiguration`) et ses beans passent par `withBean`.

- **Deux stubs Mockito qui matchent le même appel : le dernier enregistré gagne**, pas le premier.
  Un test qui stubbe une erreur avant d'appeler un `service(...)` fabriqué par un helper — lequel
  pose son propre stub de succès par défaut — voit ce second stub écraser silencieusement le
  premier. Le stub qui doit compter se pose donc après avoir construit ce qu'il teste.

- **Deux `.dump` dans le même panneau : un sélecteur qui n'en cible qu'un tombe sur le premier
  trouvé.** Le panneau d'invocation d'un outil MCP affiche le schéma (`.dump.muted`) au-dessus du
  résultat une fois qu'un outil déclare son `inputSchema`. Une vérification Playwright qui ciblait
  `.invoke .dump` sans autre précision lisait donc le rappel du schéma, pas le résultat de l'appel
  — un texte plausible, jamais celui attendu, et le test échouait sur un message qui n'avait rien à
  voir avec le défaut qu'il cherchait à couvrir. Le résultat porte désormais sa propre classe
  (`.dump.result`), et c'est elle que le test cible.

- **`page.waitForSelector('sélecteur:not([attribut])')` sur un `<dialog>` ne se résout jamais après
  fermeture.** L'état par défaut attendu est « visible » ; un `<dialog>` sans `open` devient
  `display: none` par défaut, donc justement invisible — la négation matche le sélecteur mais
  jamais l'état qu'on attend. Prouvé en isolant chaque étape du test en échec : le dialogue se
  fermait bel et bien (`dialog.open` valait déjà `false`), seule l'attente échouait. Attendre la
  disparition d'un `<dialog>` se fait sur le sélecteur positif avec `{ state: 'hidden' }`, jamais
  sur sa négation.

- **`invocation.getArgument(0)` sur une méthode à varargs rend le premier élément, pas le tableau.**
  Capturer `toolCallbacks(ToolCallback...)` dans un stub Mockito passe par `getArguments()`.

- **Deux `page.goto` de suite ne rechargent pas forcément une vue.** `route()` ne recharge que si la
  vue diffère de la dernière affichée, et lit `location.hash` quand son gestionnaire tourne, pas à
  la navigation qui l'a provoqué. Quand `#/overview` puis `#/integrations` se terminent avant le
  premier `hashchange`, les deux événements lisent `#/integrations`, trouvent la vue déjà affichée
  et ne rechargent rien : la grille garde les données du cas précédent, et le test attend jusqu'à
  son délai un outil qui n'arrive pas. Invisible à vitesse normale ; en rejouant deux cas
  consécutifs sous un processeur ralenti ×8, 7 itérations sur 15 échouaient. `reopen()`
  (`console.mjs`) attend que la vue intermédiaire soit affichée avant de repartir.

- **Une poignée d'élément gardée d'un `await` à l'autre se détache.** `for (const box of await
  page.$$(…)) await box.check()` échouait en « Element is not attached to the DOM » dès que la
  liste se redessinait entre deux cases. Un `locator` se re-résout à chaque appel.

- **Un contrôle de taille de cible ne protège que ce qu'il regarde, et `check()` ne garde que la
  première ligne de son message.** Les flèches de réordonnancement de « Personnaliser » (`ghost
  compact`, sans hauteur minimale) tombaient sous 32 px ; le contrôle de la vue d'ensemble ne le
  voyait qu'au hasard, et son message ne disait pas quels éléments. Il les nomme maintenant dans
  cette première ligne, et un contrôle ouvre le panneau exprès.

- **Une mesure prise pendant une animation de translation n'est pas entière.** Les flèches de
  « Personnaliser » font 32 px en CSS, mais `getBoundingClientRect()` les lisait à 31,99997 px tant
  que `popover-in` ou `view-enter` translataient leur conteneur : les contrôles de cible de
  `first-run.mjs` échouaient au hasard, plus souvent sous processeur ralenti. Ils arrondissent la
  mesure au centième avant de la comparer ; le seuil reste 32 px.

- **Un test qui a besoin d'un état vide le simule, il ne le suppose pas.** Le cas « Lancer une
  analyse » de `first-run.mjs` lisait l'état réel de l'agent : jamais analysé, sans serveur MCP. Après
  `console.mjs`, qui y laisse cycles et serveurs, il échouait — avec ou sans le changement en cours, et
  aussi sous processeur ralenti, où on l'avait pris pour une course. `blankInstallation(page)` simule
  désormais l'installation vierge par `page.route`.

- **Sous WebKit, l'animation d'un élément masqué ne se termine jamais.** `document.getAnimations()`
  y garde celles des vues cachées (`display: none`), et leur `finished` reste en attente : attendre
  « toutes les animations » a figé le passage WebKit de `surfaces.mjs` jusqu'au délai du job. Seuls les
  éléments affichés (`checkVisibility()`) comptent, et l'attente est bornée.

- **Une simulation se retire dans l'ordre inverse de ce qui la lit.** `console.mjs` retirait les
  précédents simulés d'une compétence fictive avant la file de revue qui la listait : un rendu tombé
  entre les deux, sous processeur ralenti, interrogeait le vrai agent sur un identifiant inconnu, et son
  `409` finissait dans les erreurs du parcours.

- **Un chemin POSIX évalué par `Path.of(...).isAbsolute()` ou `PosixFilePermissions` échoue sous Windows.**
  `StdioIsolationProperties` validait son propre défaut `/usr/bin/docker` via `Path.of(executable).isAbsolute()`
  (qui rend `false` sans lettre de lecteur sous Windows), empêchant tout `@SpringBootTest` de démarrer
  sur un poste Windows ; `DurableStorageLayoutTest` faisait la même hypothèse sur `/var/lib/kex/...`, et
  `IsolatedStdioCommand` supposait `PosixFilePermissions` là où NTFS expose `AclFileAttributeView`.
  Les validations de chemins POSIX et la création de fichier privé gèrent désormais les deux systèmes
  sans assouplir la sécurité (`StdioIsolationPropertiesTest`, `StdioIsolationTest`, `DurableStorageLayoutTest`).

- **Un type partagé posé dans le paquet de son premier utilisateur crée un cycle.** `RiskLevel`
  vivait dans `investigation`, qui importait déjà `supervision` ; l'échelle N0–N3 l'a fait importer
  par `supervision`, et le cycle est passé inaperçu faute de règle. `RiskLevel` vit désormais dans
  `supervision`, et `PackageCycleTest` échoue dès qu'un nouveau cycle entre paquets de premier
  niveau apparaît — les onze antérieurs y sont listés, à retirer à mesure qu'ils se rompent.

- **Ce que l'écran affiche ne prouve pas que le serveur l'a déjà vu.** `supervisor-triage.mjs` lisait
  le compteur de connexions fermées dès que « Réponse arrêtée » s'affichait : sous charge, la
  fermeture arrive quelques millisecondes plus tard et le cas échouait en CI. Un fait observé dans un
  autre processus s'attend, avec une limite. Même règle pour un bloc chargé par une seconde requête :
  `lecture-metier.mjs` lisait l'« Appel exact » dès l'ouverture du tiroir, et `allInnerTexts()`
  n'attend pas, il rend `[]`.

## CI, image et publication

Workflows, cache, image Docker, scan, versions publiées.

- **Un workflow invalide n'a aucun job, et GitHub ne dit pas pourquoi.** Le job
  `topology-crosscheck` posait `${{ runner.temp }}` dans son `env:` de job, où le contexte `runner`
  n'existe pas encore : tout `ci.yml` est tombé en « failure » sans un seul job lancé, ce qui se lit
  comme une PR sans CI. `workflow-lint.yml` passe `actionlint` (épinglé par empreinte) sur chaque
  workflow touché, dans un fichier à part pour rester lisible quand `ci.yml` ne l'est plus.

- **Une installation lente ne partage pas le job des tests.** Le job `browser` installait aussi
  WebKit (`playwright install --with-deps webkit`), qui passe par le miroir apt d'Ubuntu : le
  2026-12-01, de 8 à 21 min pour cette seule étape. À 15 puis à 30 min, le job était annulé alors que
  tous ses parcours avaient réussi, ce qui se lit comme un échec de la PR. WebKit a son job,
  `browser-webkit` (45 min, cache Playwright à lui), et `browser` reste à 15 min sans dépendre du
  miroir.

- **Sur un tag, c'est lui qui fixe la version publiée, jamais une saisie séparée.** `publish.yml`
  réaligne le pom de son propre checkout sur le tag (`versions:set`, jamais commité) avant de
  construire, plutôt que de vérifier puis refuser un écart : un `v0.3.0` posé sur un pom resté en
  `0.2.1` a déjà cassé une publication, avec un tag qui n'était plus récupérable une fois poussé.
  Une version `SNAPSHOT` reste refusée pour la même raison qu'avant : son contenu changerait sous
  un nom censé être figé.

- **L'image se construit deux fois avant de partir sur un registre public.** La première, chargée
  en local (`load`), sert au scan de vulnérabilités ; la seconde, poussée (`push`), relit le même
  cache et ne reconstruit quasiment rien. Pousser d'abord et scanner après publierait une image
  vulnérable avant de savoir qu'elle l'est.

- **Un binaire de l'image de base qu'on n'appelle jamais se retire, il ne se tolère pas.** `pebble`
  vient d'`eclipse-temurin:21-jre`, pas de notre arbre de dépendances : aucune ligne de `pom.xml`
  ne le corrige, et attendre une image amont bloquerait chaque publication jusque-là. L'ENTRYPOINT
  lance `java` directement ; rien ne l'invoque. `tomcat.version` en revanche se corrige dans le
  pom — c'est une propriété que Spring Boot gère et documente pour avancer un composant sans
  attendre sa version mineure suivante.

- **Un paquet de l'image de base qu'on n'appelle jamais se purge aussi.** `curl` et `libcurl4t64`
  viennent d'`eclipse-temurin:21-jre` ; les sondes passent par `/dev/tcp`. Une CVE HIGH sur ce `curl`
  a bloqué le scan Trivy sans qu'aucune ligne du projet ne soit en cause — même raisonnement que
  `pebble`, mais par `dpkg --purge` : Trivy lit la base `dpkg`, pas le système de fichiers.
- **Un paquet de l'image de base qu'on appelle se met à niveau, il ne se purge pas.** La glibc
  d'`eclipse-temurin:21-jre` portait une CVE HIGH corrigée côté Ubuntu (CVE-2026-136270) : le job
  `docker` était rouge sur `main` sans aucune ligne du projet en cause. Le `Dockerfile` met à niveau
  ces seuls paquets (`apt-get install --only-upgrade`) ; un `apt-get upgrade` complet changerait
  l'image à chaque construction sans que personne l'ait décidé.
  `passwd` et `login.defs` ont rejoint la liste avec CVE-2026-150246, pour la même raison.

- **Le cache Maven de setup-java appartient au premier job qui finit, pas au plus complet.** Tous les
  workflows partageaient la clé `cache: maven` ; CodeQL ou `mcp-browser`, qui compilent sans tester,
  l'écrivaient parfois d'abord, sans les modules que Surefire ne résout qu'au lancement des tests. Chaque
  job de test retéléchargeait alors `surefire-junit-platform`, jusqu'au `429` de Maven Central. Un seul
  écrivain désormais, le job `build` de `ci.yml` (`actions/cache`), les autres en lecture seule
  (`actions/cache/restore`) ; `.mvn/maven.config` porte six réessais sur `429` et `503`.

- **Le cache Maven porte aussi la distribution du wrapper, sous les mêmes chemins partout.** Seul
  `~/.m2/repository` était en cache : chaque job retéléchargeait Maven 3.10.2 par le `wget` de `mvnw`,
  qui ne réessaie pas, et un hoquet de repo.maven.apache.org a fait échouer `browser` en douze
  secondes, deux fois, sans qu'aucune ligne du projet ne soit en cause — les réessais de
  `.mvn/maven.config` ne valent qu'une fois Maven lancé. `~/.m2/wrapper` est ajouté à chaque cache, et
  la liste doit rester identique entre l'écrivain et les lecteurs : `actions/cache` range les chemins
  dans la version de la clé, et un lecteur qui en liste d'autres ne restaure rien, sans le dire.
  Le cache ne couvre pas sa propre première exécution : la PR qui l'a ajouté a échoué de la même
  façon, cache vide. L'étape `Fetch Maven` (`./mvnw -v`, quatre essais espacés) suit donc chaque cache
  Maven. `scripts/tests/test_workflow_maven_cache.py` impose les deux.
  La construction de l'image avait gardé le même trou : son `mvnw` tourne sans ce cache, et un seul
  refus de `wget` la faisait échouer. Le `Dockerfile` porte désormais la même boucle.

- **Une variable d'environnement de job l'emporte sur le défaut d'un script.** `explorer-contract`
  déclare `KEX_AGENT_API_KEY: contract-secret` pour tout le job, mais démarrait l'agent avec
  `ci-secret` écrit en dur : `site/capture.mjs`, qui lit la variable, a produit des captures de la page
  de présentation pleines de « Jeton refusé ». L'agent prend maintenant la clé du job, et la capture
  refuse un écran qui montre un bloc en erreur.

- **Un document régénéré peut doubler de poids sans changer d'un pixel.** Les schémas du guide,
  capturés par Playwright en RVB plein, ont fait passer le `.docx` de 850 Ko à 1,28 Mo : l'ancienne
  version avait été optimisée à la main, sans que l'étape soit écrite. `docs/guide/source/optimize.py`
  les réduit à 256 couleurs (440 Ko) et la procédure de régénération le nomme.

- **Un dossier de données ajouté au code s'ajoute au `Dockerfile`.** L'image tourne en uid 10001, sans
  répertoire personnel : un défaut `${user.home}/.kex/…` ou `.kex/…` y est non inscriptible. L'espace
  utilisateur répondait 500 à chaque demande, sans un test rouge, la CI ne sondant que le démarrage.
  `scripts/tests/test_dockerfile_storage.py` relève ces défauts dans le code et exige leur variable.

## Protocole A2A

Client, serveur, délégations durables et découverte gouvernée A2A v1.0.1.

- **Un `HttpClient` qui suit les redirections contourne la validation SSRF.** Valider l'URL initiale
  ne protège pas contre une réponse `302` pointant vers `169.254.169.254` ou `127.0.0.1`. `A2aHttpClient`
  impose `Redirect.NEVER` et refuse explicitement tout statut `3xx` (`A2aClientAndRegistryTest`).

- **Un agent découvert n'est jamais approuvé automatiquement.** La découverte gouvernée
  (`POST /api/agent/a2a/agents/discover`) enregistre tout pair valide en `Origin.DISCOVERED`,
  `TrustLevel.UNTRUSTED`, `approved=false`, `enabled=false` ; `A2aAgentRecord` et `A2aCapabilityPolicy`
  interdisent tout appel tant qu'un `ADMIN` n'a pas approuvé explicitement l'agent (`A2aPhase2Test`).

- **Les en-têtes anti-boucles comptent le dernier maillon comme cible légitime.** `X-Kex-A2A-Visited`
  contient la cible à la fin de la chaîne au moment de l'envoi : rejeter toute présence de `selfAgentId`
  bloquerait le premier saut légitime. `A2aServerService` ne rejette que les apparitions antérieures ou
  multiples, ainsi que tout dépassement de `maxDepth` (`A2aServerTest`).

- **Une tâche terminale ne change plus d'état.** `tasks/cancel` posait `CANCELED`, puis la fin de
  l'exécution, qui tournait toujours, écrivait `COMPLETED` par-dessus : le client qui venait d'annuler
  recevait une tâche réussie. `complete` et `cancel` ne remplacent qu'une tâche active (un `UPDATE`
  gardé par l'état sous `shared-memory`), et l'annulation interrompt l'exécution locale — thread de
  requête ou flux du modèle — dont le drapeau d'interruption est effacé avant de rendre le thread
  (`A2aServerLifecycleTest`).

- **Une tâche active ne s'évince pas.** Le plafond par locataire retirait la plus ancienne tâche quel
  que soit son état : une tâche encore en cours disparaissait et `tasks/get` répondait « introuvable ».
  Les terminées partent d'abord ; au plafond d'actives, la nouvelle requête est refusée.

- **Une réponse coupée au plafond de jetons n'est pas `COMPLETED`.** Le serveur ignorait le motif
  d'arrêt et publiait un texte tronqué comme une tâche réussie ; elle est `FAILED`, le texte partiel
  joint en artefact.
- **Une approbation porte sur une destination, pas sur un identifiant.** Les appels partent vers
  l'URL JSON-RPC de la carte, jeton Bearer compris ; `refreshCard` remplaçait la carte en gardant
  `approved=true`, si bien qu'un pair pouvait déplacer ses appels — et le jeton — vers un autre hôte
  sans nouvelle approbation. Une URL JSON-RPC changée, une première carte arrivée après l'approbation
  ou un endpoint réenregistré ailleurs remettent l'agent en attente (`A2aClientHardeningTest`).

- **Le délai d'un `HttpRequest` ne couvre que les en-têtes.** Une fois ceux-ci reçus, un pair qui
  envoie son corps au compte-gouttes bloquait le lecteur sans fin, disjoncteur compris. `ReadDeadline`
  ferme le flux à l'échéance (`request-timeout` pour une réponse, `stream-timeout` pour un flux SSE) ;
  et le plafond d'octets se compte sur le flux (`BoundedInputStream`), pas après `readLine()`, qui
  accumule une ligne sans fin avant de la rendre.

- **Un identifiant tiré de la carte n'écrase rien.** La découverte nommait l'agent d'après le nom de
  sa carte, que le pair écrit, et `save` remplaçait l'enregistrement existant : un pair pouvait
  prendre l'identifiant d'un agent connu. L'identifiant porte l'empreinte de l'endpoint et un
  identifiant déjà pris répond `ALREADY_KNOWN`.

- **« A2A v1.0 » se vérifie contre le `a2a.proto`, pas de mémoire.** Argos Supervisor se disait v1.0.1 en parlant
  les noms de la 0.3 (`message/send`) et en servant le flux à une URL que la spécification ne connaît
  pas : aucun client conforme ne l'atteignait, et deux Argos Supervisor ne se parlaient que parce qu'ils partageaient
  la même erreur. Méthodes en PascalCase, flux sur le même point d'entrée, `StreamResponse`, codes du
  §5.4, `A2A-Version` ; les anciens noms restent servis pour les Argos Supervisor ≤ 0.43 (`A2aSpecV1Test`).

- **Un code d'erreur de la plage A2A a déjà un sens.** La boucle de délégation répondait `-32002`,
  qui y veut dire « tâche non annulable » : un client conforme aurait compris autre chose. Les refus
  propres à Argos Supervisor prennent un code hors de `-32001..-32099` (`-31001`).

- **La carte d'agent est publique, le JSON-RPC non.** Elle exigeait le rôle CHAT, si bien qu'un pair ne
  pouvait pas lire comment s'authentifier — et que la découverte d'un Argos Supervisor par un autre, qui ne présente
  pas de jeton, échouait toujours. `GET` sur ce chemin exact, rien d'autre (`A2aServerSecurityTest`).

- **Une politique que personne n'appelle n'est pas une garantie.** `A2aCapabilityPolicy` était créée
  comme bean, testée, citée par la feuille de route comme livrée — et aucun code ne l'invoquait.
  L'orchestrateur l'applique désormais à chaque délégation ; et la feuille de route dit ce qu'elle ne
  peut pas faire : A2A ne déclare pas les effets de bord d'une compétence distante.

- **Ouvrir le réseau privé n'ouvre pas les métadonnées du nuage.** `allow-private-network=true`
  sautait toute résolution DNS, donc laissait joindre `169.254.169.254`, qui délivre les identifiants
  de l'instance. Le lien local reste fermé dans ce mode, sauf hôte nommé explicitement.

- **Un disjoncteur compte les pannes, pas les refus.** Celui d'un agent A2A comptait un 401/403 ou
  une erreur JSON-RPC rendue par un pair vivant : un jeton expiré coupait l'agent pour tout le monde.
  `A2aSecurityException` et `A2aRpcErrorException` sont ignorées (`A2aHardeningFollowUpTest`).

- **Un chemin de stockage déclaré doit être transmis.** `FileA2aDelegationRepository` savait écrire
  sur disque, mais le bean le construisait avec `null` : hors `shared-memory`, toute délégation
  disparaissait au redémarrage, clé d'idempotence comprise, et l'image Docker ne prévoyait aucun
  chemin A2A sous `/var/lib/kex` (le registre d'agents tombait dans `/app/.kex`, perdu à chaque
  recréation). `delegations-path` et les deux variables de l'image comblent l'écart.

- **Un délai général ne convient pas à un appel bloquant vers un agent.** `SendMessage` attend la
  fin de la tâche distante ; avec les seules 30 s de `request-timeout`, une étape de mission déclarée
  à 5 min échouait à 30 s. Le délai d'un envoi vient de l'échéance de la délégation, borné entre
  `request-timeout` et `stream-timeout` (`A2aRemainingGapsTest`).

- **Une carte décrit ce que l'agent peut faire ici, pas ce qu'il sait faire ailleurs.** Sans outil
  ouvert aux requêtes A2A (le défaut), la carte annonçait un diagnostic « appuyé sur des preuves
  observables » qu'aucune requête ne pouvait obtenir. Elle n'annonce plus qu'une conversation.

- **Ne pas coupler `tasks.js` directement à un module nommé avec des chiffres.** Le test navigateur
  isolé `src/test/browser/tasks.mjs` filtre les actifs statiques sur `[a-z.-]+` : importer `a2a.js`
  depuis `tasks.js` cassait le chargement ES module de ce test. L'orchestration multi-panneaux vit
  dans `console.js` (`VIEWS.tasks`), comme `VIEWS.agent` et `VIEWS.settings`.
