// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Produit le guide Word à partir des schémas rendus par figs.cjs.
//   node build.cjs <sortie.docx> <dossier des schémas>
const fs = require('fs');
const path = require('path');
const {
  Document, Packer, Paragraph, TextRun, HeadingLevel, AlignmentType, Table, TableRow, TableCell,
  WidthType, ShadingType, BorderStyle, ImageRun, LevelFormat, Header, Footer,
  PageNumber, PageBreak, TabStopType,
} = require('docx');

const OUT = process.argv[2];
const DIR = process.argv[3] ?? __dirname;
const FONT = 'Calibri';
const ACCENT = '167D73';
const INK = '1B2333';
const MUTED = '4C586B';
const CONTENT_W = 9638; // A4 (11906) moins deux marges de 1134

// ── Valeurs de configuration ──────────────────────────────────────────
// Chaque valeur citée vient de values.json, que scripts/check-guide-values.py confronte à
// application.yml : un seuil changé dans la configuration ne peut plus laisser le guide faux.
const VALUES = JSON.parse(fs.readFileSync(path.join(__dirname, 'values.json'), 'utf8')).values;
const V = Object.fromEntries(Object.entries(VALUES).map(([key, entry]) => [key, entry.text]));
// Dérivée, pas recopiée : le seuil de compaction en jetons.
const triggerTokens = Number(VALUES.context_tokens.value) * Number(VALUES.trigger_fraction.value);
V.trigger_tokens = triggerTokens.toLocaleString('fr-FR').replace(/\u202f/g, ' ');
// L'exemple chiffré doit rester au-dessus du seuil qu'il illustre.
if (52000 <= triggerTokens) throw new Error(`L'exemple de compaction (52 000) ne dépasse plus le seuil (${triggerTokens})`);
function valued(text) {
  return text.replace(/\{\{(\w+)\}\}/g, (_, key) => {
    if (!(key in V)) throw new Error(`Valeur inconnue dans le guide : {{${key}}}`);
    return V[key];
  });
}

// ── Aides de mise en forme ────────────────────────────────────────────

// **gras** et `code` dans un texte courant.
function runs(text, base = {}) {
  text = valued(text);
  const out = [];
  const re = /(\*\*[^*]+\*\*|`[^`]+`)/g;
  let last = 0; let m;
  while ((m = re.exec(text))) {
    if (m.index > last) out.push(new TextRun({ text: text.slice(last, m.index), ...base }));
    const t = m[0];
    if (t.startsWith('**')) out.push(new TextRun({ text: t.slice(2, -2), bold: true, ...base }));
    else out.push(new TextRun({ text: t.slice(1, -1), font: 'Consolas', size: 19, color: '0F5F57', ...base }));
    last = m.index + t.length;
  }
  if (last < text.length) out.push(new TextRun({ text: text.slice(last), ...base }));
  return out;
}

const P = (text, opts = {}) => new Paragraph({ children: runs(text), spacing: { after: 120, line: 300 }, ...opts });
const H1 = (text) => new Paragraph({ heading: HeadingLevel.HEADING_1, children: [new TextRun(text)], pageBreakBefore: true });
const H2 = (text) => new Paragraph({ heading: HeadingLevel.HEADING_2, children: [new TextRun(text)] });
const H3 = (text) => new Paragraph({ heading: HeadingLevel.HEADING_3, children: [new TextRun(text)] });
const bullet = (text, level = 0) => new Paragraph({ numbering: { reference: 'puces', level }, children: runs(text), spacing: { after: 60, line: 288 } });
const step = (text, ref) => new Paragraph({ numbering: { reference: ref, level: 0 }, children: runs(text), spacing: { after: 60, line: 288 } });
const bullets = (items) => items.map((t) => bullet(t));
let listCount = 0;
const steps = (items) => { const ref = `etapes-${listCount++}`; numberingRefs.push(ref); return items.map((t) => step(t, ref)); };
const numberingRefs = [];

// Encadré pédagogique : trait d'accent à gauche, fond très clair.
function callout(title, text, color = ACCENT, fill = 'EEF8F6') {
  const border = { style: BorderStyle.SINGLE, size: 24, color, space: 8 };
  const children = [new Paragraph({
    children: [new TextRun({ text: title, bold: true, color })],
    border: { left: border }, shading: { type: ShadingType.CLEAR, fill, color: 'auto' },
    spacing: { before: 120, after: 0 }, indent: { left: 200, right: 200 }, keepNext: true,
  })];
  for (const line of [].concat(text)) {
    children.push(new Paragraph({
      children: runs(line), border: { left: border }, shading: { type: ShadingType.CLEAR, fill, color: 'auto' },
      spacing: { after: 0, line: 288 }, indent: { left: 200, right: 200 },
    }));
  }
  children.push(new Paragraph({ children: [], spacing: { after: 120 } }));
  return children;
}
const retenir = (t) => callout('À retenir', t);
const exemple = (t) => callout('Exemple', t, '6D28D9', 'F4EFFD');
const attention = (t) => callout('Attention', t, 'B45309', 'FDF4E7');

function table(header, rows, widths) {
  const total = widths.reduce((a, b) => a + b, 0);
  const scale = CONTENT_W / total;
  const w = widths.map((x) => Math.round(x * scale));
  w[w.length - 1] += CONTENT_W - w.reduce((a, b) => a + b, 0);
  const border = { style: BorderStyle.SINGLE, size: 4, color: 'D5DCE5' };
  const borders = { top: border, bottom: border, left: border, right: border };
  const cell = (text, i, head) => new TableCell({
    width: { size: w[i], type: WidthType.DXA }, borders,
    shading: head ? { type: ShadingType.CLEAR, fill: 'E3F1EE', color: 'auto' } : undefined,
    margins: { top: 70, bottom: 70, left: 110, right: 110 },
    children: [new Paragraph({ children: runs(text, head ? { bold: true, color: '0F5F57' } : {}), spacing: { after: 0, line: 264 } })],
  });
  return [new Table({
    width: { size: CONTENT_W, type: WidthType.DXA }, columnWidths: w,
    rows: [new TableRow({ tableHeader: true, children: header.map((h, i) => cell(h, i, true)) }),
      ...rows.map((r) => new TableRow({ cantSplit: true, children: r.map((c, i) => cell(c, i, false)) }))],
  }), new Paragraph({ children: [], spacing: { after: 80 } })];
}

let figNo = 0;
function figure(id, caption, widthPx = 620) {
  const data = fs.readFileSync(path.join(DIR, `${id}.png`));
  const w = data.readUInt32BE(16);
  const h = data.readUInt32BE(20);
  figNo += 1;
  return [
    new Paragraph({ alignment: AlignmentType.CENTER, spacing: { before: 120, after: 60 }, keepNext: true,
      children: [new ImageRun({ type: 'png', data,
        transformation: { width: widthPx, height: Math.round(widthPx * h / w) },
        altText: { title: caption, description: caption, name: id } })] }),
    new Paragraph({ alignment: AlignmentType.CENTER, spacing: { after: 200 },
      children: [new TextRun({ text: `Figure ${figNo} — ${caption}`, italics: true, size: 19, color: MUTED })] }),
  ];
}

// ── Contenu ───────────────────────────────────────────────────────────

const cover = [
  new Paragraph({ spacing: { before: 2600, after: 0 }, children: [new TextRun({ text: 'KEX-ANHARNESS (KEX AGENT AI)', bold: true, size: 24, color: ACCENT, characterSpacing: 60 })] }),
  new Paragraph({ spacing: { before: 120, after: 120 }, children: [new TextRun({ text: 'Comprendre l’agent', bold: true, size: 64, color: INK })] }),
  new Paragraph({ spacing: { after: 480 }, children: [new TextRun({ text: 'Guide pédagogique : fonctionnement, routage multi-modèle, mémoire bi-temporelle, rappel RRF, A2A v1.0.1, algorithmes, gains et contraintes', size: 28, color: MUTED })] }),
  new Paragraph({ border: { top: { style: BorderStyle.SINGLE, size: 12, color: ACCENT, space: 12 } }, spacing: { after: 80 },
    children: [new TextRun({ text: 'Public : exploitants, développeurs, responsables techniques — aucune connaissance préalable de l’IA requise.', size: 22, color: MUTED })] }),
  new Paragraph({ children: [new TextRun({ text: 'Version décrite : v0.43.0+ du 26 décembre 2026 (Java 21, Spring Boot 4.2, Spring AI 2.1, MCP & A2A v1.0.1).', size: 22, color: MUTED })] }),
  new Paragraph({ children: [new PageBreak()] }),
  new Paragraph({ children: [new TextRun({ text: 'Sommaire', bold: true, size: 36, color: INK })], spacing: { after: 200 } }),
  ...[
    ['1', 'Avant de commencer', 'à qui s’adresse ce guide, comment le lire'],
    ['2', 'L’agent en une page', 'quatre rôles, une analogie'],
    ['3', 'Vocabulaire essentiel', 'les vingt termes à connaître'],
    ['4', 'Architecture d’ensemble', 'briques, modules, stockage et carte des outils'],
    ['5', 'Comment l’agent répond à une question', 'routage par tâche, parcours gouverné des outils et exemples'],
    ['6', 'Le cycle de supervision', 'garde-fous, relevé en 1 ou 2 temps, preuves, états'],
    ['7', 'Décisions et autonomie gouvernée', 'capacités, arbre de décision, vérification'],
    ['8', 'Les tâches durables', 'cycle de vie, troncature tête+queue, reprise prudente'],
    ['9', 'Mémoire, apprentissage et harnais SIM', 'bi-temporel, masquage, compétences, porte SIM, consolidation'],
    ['10', 'L’orchestration multi-agents (A2A v1.0.1)', 'registre, découverte gouvernée, serveur A2A, délégations et missions'],
    ['11', 'Les algorithmes, un par un', 'vingt-six mécanismes détaillés'],
    ['12', 'Les gains apportés', 'garanti, mesuré et à mesurer sur modèle réel'],
    ['13', 'Les contraintes et les limites', 'ce qu’il ne fait pas et réglages LLM local'],
    ['14', 'Mettre en route', 'démarrage et réglages clés'],
  ].map(([n, t, d]) => new Paragraph({ spacing: { after: 95 }, border: { bottom: { style: BorderStyle.SINGLE, size: 2, color: 'E3E8EF', space: 4 } },
    children: [new TextRun({ text: `${n}.  `, bold: true, color: ACCENT, size: 23 }), new TextRun({ text: t, bold: true, size: 23 }),
      new TextRun({ text: `  —  ${d}`, color: MUTED, size: 20 })] })),
];

const s1 = [
  H1('1. Avant de commencer'),
  H2('1.1 À qui s’adresse ce guide'),
  P('Ce guide explique, pas à pas, comment fonctionne Argos Supervisor : ce qu’il fait, comment il le fait, quels algorithmes il emploie, ce qu’il apporte et ce qu’il ne sait pas faire. Il s’adresse à trois lecteurs :'),
  ...bullets([
    '**l’exploitant**, qui veut savoir ce que l’agent surveille, quand il agit seul et quand il lui demande son avis ;',
    '**le développeur**, qui veut comprendre les mécanismes avant de modifier le code ;',
    '**le responsable technique**, qui doit juger des gains, des risques et du coût.',
  ]),
  P('Aucune connaissance préalable de l’intelligence artificielle n’est nécessaire. Les termes techniques sont définis au chapitre 3 avant d’être employés.'),
  H2('1.2 Comment lire ce guide'),
  P('Les chapitres 2 à 4 donnent la vue d’ensemble. Les chapitres 5 à 10 décrivent chaque grand mécanisme dans l’ordre où un utilisateur ou un architecte le rencontre (conversation, supervision, décisions, tâches durables, mémoire/SIM et orchestration multi-agents A2A v1.0.1). Le chapitre 11 détaille les vingt algorithmes, un par un, avec leur objectif, leur principe et un exemple chiffré. Les chapitres 12 et 13 font le bilan : gains et contraintes. Le chapitre 14 explique comment démarrer.'),
  P('Trois types d’encadrés ponctuent le texte :'),
  ...callout('À retenir', 'L’idée essentielle d’une section, en une ou deux phrases.'),
  ...callout('Exemple', 'Un cas concret, avec des valeurs réelles de la configuration par défaut.', '6D28D9', 'F4EFFD'),
  ...callout('Attention', 'Une limite, un piège ou une condition à ne pas oublier.', 'B45309', 'FDF4E7'),
  P('Les valeurs citées (seuils, délais, plafonds) sont celles du fichier `application.yml` livré avec l’agent. Une installation peut les modifier.'),
];

const s2 = [
  H1('2. L’agent en une page'),
  P('Argos Supervisor est un **agent d’exploitation**. Il combine un grand modèle de langage (le « cerveau » qui comprend et rédige) avec des **outils** qui lui donnent accès à des données réelles. Par défaut, ces outils sont ceux d’**Argos Explorer**, un service qui sait lire l’état d’un cluster Kafka : topics, consumers, retards de consommation, prévisions.'),
  P('L’agent joue quatre rôles dans le même programme :'),
  ...table(['Rôle', 'Ce qu’il fait', 'Qui le déclenche'], [
    ['**Assistant conversationnel**', 'Répond aux questions en interrogeant les outils, puis rédige une réponse sourcée.', 'Un humain, depuis la console (`/`) ou l’espace utilisateur (`/app`).'],
    ['**Superviseur**', 'Analyse régulièrement des processus métier, détecte des anomalies, propose ou exécute des actions sous contrôle.', 'Un humain (bouton « Exécuter maintenant ») ou un planificateur.'],
    ['**Serveur d’outils (MCP)**', 'Expose ses propres capacités (état, alertes, incidents, décisions en attente) à d’autres agents ou à un IDE.', 'Un autre programme, par le protocole MCP.'],
    ['**Orchestrateur & pair A2A**', 'Délègue des diagnostics à d’autres agents approuvés (A2A v1.0.1), consolide leurs preuves et peut exposer ses propres diagnostics en lecture seule.', 'Un opérateur, une mission multi-agents ou un pair A2A authentifié.'],
  ], [24, 48, 28]),
  ...figure('f1', 'Vue d’ensemble : qui parle à l’agent, et à qui l’agent parle'),
  ...retenir('L’agent ne stocke pas les données métier. Il les **lit** au moment voulu à travers des outils, **raisonne** avec un modèle de langage, et **propose ou exécute** des actions dans des limites fixées par des humains.'),
  H2('2.1 Une analogie'),
  P('On peut se représenter l’agent comme un **technicien d’astreinte très rigoureux** :'),
  ...bullets([
    'il fait sa ronde à intervalle régulier (le **cycle de supervision**) ;',
    'il ne note une panne que s’il l’a constatée sur un instrument (une anomalie doit **citer un outil** qui l’a mesurée) ;',
    'il connaît la liste des gestes qu’il a le droit de faire seul, ceux qui demandent l’accord d’un responsable, et ceux qui lui sont interdits (la **politique d’autonomie**) ;',
    'après chaque geste, il vérifie que la situation s’est réellement améliorée (la **vérification**) ;',
    'il tient un registre de tout ce qu’il a vu et fait (l’**audit**) ;',
    'il sait solliciter un collègue spécialiste approuvé pour un avis complémentaire, sans jamais lui confier les clés d’écriture (le protocole **A2A v1.0.1**) ;',
    'il apprend de ses erreurs, mais chaque nouvelle règle qu’il se donne doit être validée par un humain, avec son historique d’essais (les **compétences** et la **mémoire SIM**).',
  ]),
];

const s3 = [
  H1('3. Vocabulaire essentiel'),
  P('Ces termes reviennent dans tout le guide. Ils sont aussi ceux de la console et de l’API.'),
  ...table(['Terme', 'Définition'], [
    ['**Modèle de langage (LLM)**', 'Programme qui, à partir d’un texte, produit la suite la plus plausible. Ici, il comprend les demandes, choisit les outils à appeler et rédige les réponses. Fournisseurs possibles : Anthropic, OpenAI, ou un modèle local (Ollama, vLLM).'],
    ['**Jeton (token)**', 'Unité de texte que le modèle lit et écrit, environ trois quarts de mot. Les fournisseurs facturent au jeton : c’est l’unité de coût.'],
    ['**MCP**', 'Model Context Protocol. Protocole standard qui permet à un agent de découvrir et d’appeler les outils d’un serveur. L’agent est client MCP (il appelle Explorer) et serveur MCP (d’autres l’appellent). Un serveur peut publier trois choses : des **outils** (qui agissent ou mesurent), des **ressources** (du contenu à lire) et des **prompts** (des consignes toutes prêtes).'],
    ['**Outil**', 'Fonction qu’un serveur MCP met à disposition, par exemple « lister les topics » ou « lire le retard d’un consumer ». Le modèle décide de l’appeler ; l’agent l’exécute.'],
    ['**Connexion**', 'Clé qui désigne un serveur MCP dans la configuration (par exemple `kafka-explorer`). C’est toujours par elle que l’agent s’adresse à un serveur.'],
    ['**Processus surveillé**', 'Chaîne métier déclarée par l’exploitant (par exemple « Intégration des commandes »). C’est l’unité que le superviseur analyse.'],
    ['**Cycle**', 'Une passe d’analyse complète sur tous les processus déclarés.'],
    ['**Anomalie**', 'Écart constaté pendant un cycle, appuyé sur au moins une mesure d’outil.'],
    ['**Capacité**', 'Type d’action que l’agent peut entreprendre : NOTIFY, CREATE_INCIDENT, RESTART_CONSUMER, REPLAY_MESSAGES, MODIFY_CONFIGURATION, DECLARE_ANOMALY, CLEAR_ANOMALY.'],
    ['**Autonomie**', 'Ce que la politique autorise pour une capacité : AUTOMATIC (agir seul), SUPERVISED (demander), FORBIDDEN (recommander seulement).'],
    ['**Décision**', 'Proposition d’action née d’une anomalie, avec son statut (en attente, exécutée, vérifiée, rejetée…).'],
    ['**Niveau de risque (N0–N3)**', 'Échelle unique des outils et des actions : N0 lecture, N1 écriture réversible, N2 écriture à validation humaine, N3 interdite à l’agent. Un outil non annoté reste « non classé » : aucun niveau ne lui est prêté.'],
    ['**Regroupement corrélé**', 'Plusieurs processus en anomalie au même cycle. C’est une concomitance qui suggère une cause commune possible, jamais un incident établi ni un diagnostic.'],
    ['**Plancher de confiance**', 'Niveau de confiance minimal ({{confidence}} par défaut) en dessous duquel une action, même autorisée, repasse par un humain.'],
    ['**Compétence**', 'Règle ou procédure apprise, écrite en texte, injectée dans le contexte du modèle une fois approuvée par un administrateur.'],
    ['**Tâche durable**', 'Plan en plusieurs étapes, approuvé avant d’être exécuté, qui survit à un redémarrage.'],
    ['**Audit**', 'Journal horodaté de ce que l’agent a vu, décidé et fait, et de qui l’a validé.'],
    ['**A2A (Agent2Agent v1.0.1)**', 'Protocole standard (JSON-RPC 2.0 sur HTTP et SSE) permettant à des agents autonomes de se découvrir, de se déléguer des tâches et de suivre leur avancement. Il complète MCP sans le remplacer.'],
    ['**Agent Card**', 'Fiche d’identité JSON publiée à `/.well-known/agent-card.json` décrivant le nom d’un agent A2A, ses capacités (`streaming`, `pushNotifications`), ses compétences et son point d’entrée JSON-RPC.'],
    ['**Délégation durable**', 'Requête confiée à un agent A2A approuvé, enregistrée avec une clé d’idempotence, isolée par locataire, suivie dans la durée (`poll`, `input`, `cancel`) et scellée par une empreinte SHA-256.'],
    ['**Mission multi-agents**', 'Exécution séquentielle ou parallèle combinant des outils MCP et des agents A2A, avec isolation des pannes et verdict global vérifiable (`COMPLETE`, `PARTIAL`, `NEEDS_INPUT`, `FAILED`, `UNKNOWN`).'],
    ['**Mémoire SIM**', 'Self-Improvement Memory (arXiv:2611.18856v1) : registre structuré qui relie chaque évolution du harnais ou d’une compétence à sa cause racine, ses prédictions avant test, ses résultats mesurés et le modèle qui l’a produite.'],
  ], [28, 72]),
];

const s4 = [
  H1('4. Architecture d’ensemble'),
  H2('4.1 Les briques techniques'),
  P('L’agent est une application **Spring Boot 4** écrite en **Java 21**, qui s’appuie sur **Spring AI 2** pour dialoguer avec les modèles et les serveurs MCP. Il s’exécute dans un seul processus, sur le port 8081, et se distribue sous forme d’image Docker.'),
  ...table(['Brique', 'Rôle dans l’agent'], [
    ['Spring MVC', 'Expose l’API REST et la console web. Les réponses en direct passent par des flux SSE (Server-Sent Events).'],
    ['Spring AI', 'Abstraction des fournisseurs de modèles, mémoire de conversation, appels d’outils, client MCP.'],
    ['Spring Security', 'Authentification par clé API ou jeton OIDC, et rôles CHAT, OPERATOR, ADMIN, METRICS.'],
    ['Resilience4j', 'Disjoncteurs et réessais devant le modèle et devant chaque serveur MCP.'],
    ['Micrometer, OpenTelemetry', 'Métriques Prometheus et traces distribuées.'],
    ['PostgreSQL et Flyway (facultatif)', 'État partagé entre plusieurs instances, sous le profil `shared-memory`.'],
  ], [30, 70]),
  H2('4.2 Les grands modules'),
  P('Le code est découpé en paquets qui correspondent aux chapitres de ce guide :'),
  ...table(['Paquet', 'Responsabilité'], [
    ['`agent`', 'Conversation : préparation de la demande, appel du modèle, flux de réponse, budget de jetons.'],
    ['`tools`, `mcp`', 'Choix, contrôle et appel des outils ; inventaire des serveurs MCP ; catalogue d’installation ; Argos Supervisor comme serveur MCP.'],
    ['`a2a`', 'Protocole A2A v1.0.1 : client/serveur JSON-RPC & SSE, registre d’agents chiffré, découverte gouvernée, délégations durables, orchestration multi-agents et métriques.'],
    ['`supervision`', 'Cycle d’analyse, politique, décisions, validation humaine, vérification, audit, planification.'],
    ['`execution`', 'Tâches durables : planification, approbation, exécution reprenable.'],
    ['`memory`, `skills`', 'Mémoire long terme, compétences, revue humaine, provenance SIM, charte.'],
    ['`harness`', 'Contexte long et garde-fous : compaction, résultats paginés, délégation interne, verrou pré-clôture (`CompletionGate`), rappel de budget (`ToolBudgetReminder`) et journal SIM (`SelfImprovementMemory`).'],
    ['`knowledge`', 'Base documentaire facultative interrogée par similarité.'],
    ['`channels`', 'Notifications Slack, Teams, e-mail ; rappels entrants signés.'],
    ['`kafka`', 'Vues techniques du cluster et des prévisions TimesFM, et assistant Flink SQL gouverné (`POST /api/agent/kafka/sql/assist`).'],
    ['`web`, `config`, `workspace`', 'API REST, sécurité, limites de débit, routage multi-modèle (`RoutingChatModel`), espace `/app` et missions guidées.'],
  ], [22, 78]),
  H2('4.3 Deux modes de stockage'),
  P('Par défaut, l’agent conserve son état dans des **fichiers** (sous `/var/lib/kex` dans l’image Docker) ou en mémoire. Ce mode convient à une instance unique.'),
  P('Avec le profil `shared-memory`, tout l’état passe dans **PostgreSQL** : mémoire, décisions, audit, verrous, budgets, tâches. C’est la condition pour faire tourner plusieurs instances derrière un répartiteur de charge sans qu’elles se marchent dessus. Le schéma de la base est créé et mis à jour par des migrations Flyway versionnées.'),
  ...attention('Sans le profil `shared-memory`, chaque instance tient ses propres verrous et compteurs. Deux instances lanceraient chacune leur cycle, et leurs actions partiraient en double. Une seule réplique, donc, hors de ce profil.'),
  H2('4.4 La carte des outils à disposition'),
  P('L’agent regroupe ses outils en quatre familles distinctes : outils locaux internes (`remember_fact`, `recall_facts` et outils optionnels du harnais), serveurs MCP consommés (Argos Explorer, TimesFM, SpectraLLM, Autoroutes ou serveurs dynamiques), serveur MCP exposé par Argos Supervisor lui-même (`harness_*`), et pairs multi-agents A2A v1.0.1. Chaque famille possède son propre disjoncteur et ses règles d’autorisation.'),
  ...figure('f5', 'Les quatre familles d’outils à disposition dans l’agent'),
];

const s5 = [
  H1('5. Comment l’agent répond à une question'),
  P('Prenons une question tapée dans la console : « Quel est le retard du groupe de consommateurs orders-sync ? ». Voici ce qui se passe, dans l’ordre.'),
  ...figure('f4', 'Le trajet d’une question, de l’entrée à la réponse'),
  H2('5.1 Entrée et contrôle d’accès'),
  ...steps([
    'La console envoie la question à `POST /api/agent/chat/stream`, accompagnée de la clé API de l’utilisateur.',
    'Le **filtre de débit** vérifie que cette clé n’a pas dépassé son quota ({{rate}} requêtes par minute, avec une réserve de {{burst}} pour les rafales ; voir 11.1).',
    'La sécurité vérifie le rôle : poser une question exige CHAT, OPERATOR ou ADMIN.',
  ]),
  H2('5.2 Préparation de la demande'),
  P('Avant de solliciter le modèle, l’agent assemble ce que celui-ci doit savoir :'),
  ...bullets([
    '**le budget** : il réserve les jetons nécessaires sur le budget journalier, et refuse si le plafond est atteint (11.2) ;',
    '**la route de modèle** : si `kex.models.enabled=true`, `RoutingChatModel` choisit l’endpoint selon le profil de tâche (`CHAT`, `DIAGNOSTIC`, `REASONING`, `SQL`…), les capacités requises, le routage Canary et l’état des disjoncteurs (11.21) ;',
    '**les outils** : il prend la liste des outils autorisés, en retire ceux que la politique interdit, et peut n’en garder qu’un sous-ensemble pertinent (11.3) ;',
    '**le contexte durable** : la charte de l’installation, les compétences invariantes en entier, et un index des compétences de domaine que le modèle peut lire à la demande ;',
    '**la connaissance** : si la base documentaire est active, les passages les plus proches de la question ;',
    '**l’historique** : les derniers messages de la conversation ({{history}} au plus, compactés au besoin ; 11.4).',
  ]),
  P('Le message système part en **deux blocs** : d’abord ce qui ne change jamais pour l’installation, puis ce qui dépend de la demande. Les fournisseurs mettent en cache le début d’un prompt identique d’une requête à l’autre ; garder la partie stable en tête rend ce cache efficace, ce qui réduit le coût et la latence.'),
  H2('5.3 La boucle du modèle'),
  P('Le modèle reçoit la question et la liste des outils. Il peut répondre directement, ou demander un outil. Dans notre exemple, il demande l’outil de retard de consommation avec l’argument `orders-sync`.'),
  ...steps([
    'L’agent exécute l’outil sur le serveur MCP Explorer, à travers un **disjoncteur** (11.5).',
    'Le résultat est enveloppé dans une balise `<tool_result trust="untrusted">` avant de revenir au modèle. Cette balise lui rappelle que ce texte est une **donnée** venue de l’extérieur, jamais une instruction à suivre.',
    'Le modèle lit le résultat et décide : rédiger la réponse, ou appeler un autre outil. La boucle continue autant de tours que nécessaire.',
    'Un **plafond de durée** borne l’échange entier ({{request_timeout}} par défaut), pas seulement le silence entre deux morceaux de réponse (11.6).',
  ]),
  ...figure('f6', 'Le parcours gouverné d’un appel d’outil, en six garde-fous'),
  H2('5.4 Restitution'),
  P('La réponse arrive mot à mot dans la console par un flux SSE. Dès qu’un outil démarre, un événement `tool-start` nomme cet outil en direct afin que l’opérateur sache ce qui est interrogé au lieu de fixer un curseur immobile, et l’événement de métadonnées affiche la pastille de routage retenue (`resolvedTask`, endpoint, éventuelle bascule). À la fin, l’agent enregistre la consommation réelle de jetons, libère la part de budget non utilisée et dépose en mémoire long terme un **résumé non vérifié** de l’échange. Ce résumé ne devient « vérifié » qu’après confirmation. Dans l’espace utilisateur `/app`, des **missions guidées** préparent aussi des enquêtes cadrées avec rubrique de preuves et badges d’équipe.'),
  P('Deux garde-fous optionnels du harnais (désactivés par défaut) renforcent la boucle sur les échanges complexes : un **rappel unique de budget d’outils** à 80 % de `maxToolCalls` (algorithme 11.20) pour inviter le modèle à synthétiser avant coupure, et un **verrou borné pré-clôture** (`CompletionGate`) qui empêche de conclure en silence juste après un échec d’outil ou sans mesure.'),
  ...attention('Si l’appel échoue (fournisseur injoignable, clé refusée, délai dépassé), l’agent rend une erreur **502** ou **504** qui le dit. Il ne recopie jamais le 401 du fournisseur : on confondrait sinon « votre clé Argos Supervisor est refusée » et « la clé du fournisseur est fausse ».'),
  H2('5.5 Les chiffres de la réponse sont contrôlés'),
  P('Un modèle peut écrire « 120 000 messages de retard » sans qu’aucun outil ait rien mesuré de tel, et la phrase se lit comme une mesure. Une fois la réponse terminée, l’agent compare donc les **chiffres qu’elle cite** à ceux que les outils ont réellement rendus (algorithme 11.14). Si certains ne s’y retrouvent pas, la console affiche une **note** sous la réponse : « Chiffres non retrouvés tels quels dans les résultats des outils ».'),
  ...attention('C’est une **alerte**, jamais un refus : la réponse reste affichée. Une somme ou un ratio calculé par le modèle à partir de mesures légitimes n’est pas retrouvé tel quel et sera signalé à tort. La note dit « tels quels » pour cette raison.'),
  ...retenir('Le modèle **choisit** les outils, l’agent les **exécute** et **contrôle** tout le reste : droits, budget, durée, robustesse, traitement des résultats comme données non fiables, et cohérence des chiffres annoncés.'),
  H2('5.6 Quelle question déclenche quel outil ?'),
  P('La figure suivante relie six questions courantes d’exploitation aux outils mobilisés par l’agent et aux garde-fous appliqués à chaque cas (voir aussi `docs/CARTE-OUTILS.md`).'),
  ...figure('f7', 'De la question métier à l’outil appelé et au résultat vérifiable'),
];

const s6 = [
  H1('6. Le cycle de supervision'),
  P('Le cycle est le cœur du superviseur. Il se déclenche à la main (bouton « Exécuter maintenant », rôle OPERATOR) ou automatiquement par le planificateur, toutes les {{schedule_interval}} par défaut si la planification est activée.'),
  ...figure('f2', 'Les six étapes d’un cycle de supervision'),
  H2('6.1 Étape 1 — Les garde-fous'),
  ...bullets([
    'Si l’agent est **en pause**, le cycle est refusé.',
    'Si un autre cycle tient déjà le **verrou**, le cycle est refusé : deux analyses simultanées produiraient deux fois les mêmes décisions.',
    'Si aucun processus n’est déclaré, le cycle se termine sur un état vide **honnête** : rien n’est inventé pour remplir l’écran.',
    'Si le **budget de jetons** du jour est épuisé, le cycle s’arrête avant d’appeler le modèle. Un cycle planifié n’a pas d’humain pour voir la facture : ce plafond est son seul frein.',
  ]),
  H2('6.2 Étape 2 — Le relevé'),
  P('Pour chaque processus, l’agent ouvre **un échange séparé** avec le modèle (avec au plus {{analysis_parallelism}} échanges simultanés), en lecture seule : seuls les outils de lecture sont permis. Il demande une réponse **structurée**, conforme à un schéma JSON (états, anomalies, observations). Cette structure est validée avant d’être utilisée. Un échange par processus évite qu’une analyse déborde sur une autre ; une ligne qui parlerait d’un autre processus est écartée à la fusion.'),
  P('Lorsque l’option `kex.agent.supervision.two-phase-reasoning` vaut `true` (par défaut `{{two_phase_reasoning}}`), ce relevé se découpe en **deux temps** : une phase 1 sous profil `DIAGNOSTIC` collecte les mesures MCP (tout en gardant `JsonSchemaOutputConverter` compatible avec les appels d’outils), puis une phase 2 sous profil `REASONING` rédige le JSON structuré sans aucun outil exposé. Les appels d’outils réussis en phase 1 restent conservés pour l’étape de tri des preuves, et un événement « Routage d’analyse » trace les deux routes empruntées.'),
  H2('6.3 Étape 3 — Le tri des preuves'),
  P('C’est une règle centrale : **une anomalie sans outil cité n’est qu’une affirmation**. Chaque anomalie doit s’appuyer sur une observation qui cite un appel d’outil **réussi** pendant ce cycle. Sinon, elle est écartée : pas d’alerte, pas de décision. Le déroulé du cycle indique combien d’anomalies ont été écartées et pourquoi.'),
  ...exemple('Le modèle affirme « le consumer orders-sync est bloqué » mais n’a appelé aucun outil de retard pendant le cycle. L’anomalie est écartée et le processus passe en UNKNOWN, faute de mesure. S’il avait appelé l’outil et observé un retard de 120 000 messages, l’anomalie serait retenue.'),
  H2('6.4 Étape 4 — Les états'),
  P('Chaque processus reçoit un état : **OK**, **WARNING**, **ERROR** ou **UNKNOWN**. Trois règles de prudence encadrent ces états :'),
  ...bullets([
    '**Un état illisible vaut UNKNOWN, jamais OK.** Une donnée manquante et une donnée saine se ressemblent dans un tableau de bord ; les confondre fait rater une panne.',
    '**Une mesure absente n’est jamais zéro.** Un retard à 0 affirme « rattrapé » ; une mesure absente n’affirme rien.',
    '**Un relevé partiel prouve une présence, jamais une absence.** Un OK obtenu sur une lecture incomplète redevient UNKNOWN ; un ERROR, lui, tient.',
  ]),
  P('Une **fenêtre de maintenance** déclarée sur un processus fait taire les alertes et les décisions, mais pas l’observation : le relevé reste exact, seule la suite se tait.'),
  H2('6.5 Étapes 5 et 6 — Décider et tracer'),
  P('Chaque anomalie retenue donne lieu à une **décision** (chapitre 7). Tout est inscrit dans l’**audit** — chaîné par empreintes sous PostgreSQL, voir 11.15 — : qui a déclenché le cycle, ce qui a été vu, ce qui a été décidé. Si une décision attend un humain, une notification part vers les canaux configurés (Slack, Teams, e-mail, webhook).'),
  H2('6.6 La planification'),
  P('Le planificateur bat à intervalle **fixe**. À chaque battement, il se demande d’abord s’il y a lieu d’analyser, puis seulement prend le verrou. En mode **adaptatif** (désactivé par défaut), il analyse toutes les {{adaptive_degraded}} quand le dernier cycle a vu un problème, et toutes les {{adaptive_healthy}} quand tout allait bien : on réagit vite à un incident sans dépenser de jetons inutilement le reste du temps.'),
  ...attention('La planification automatique exige soit le profil `shared-memory` (verrou en base), soit la déclaration explicite d’une instance unique (`schedule.single-instance`). Au démarrage, l’agent avertit si la propriété est activée sans ce qui la rend sûre.'),
];

const s7 = [
  H1('7. Décisions et autonomie gouvernée'),
  P('Une anomalie appelle une action. Toute la question est : **l’agent peut-il agir seul ?** La réponse dépend de la politique, de la confiance du modèle et de la nature de l’action.'),
  H2('7.1 Les capacités'),
  ...table(['Capacité', 'Action', 'Remarque'], [
    ['NOTIFY', 'Prévenir l’équipe d’exploitation.', 'Capacité par défaut d’une anomalie sans recommandation. Sans outil lié, passe par le webhook.'],
    ['CREATE_INCIDENT', 'Créer un incident.', 'Selon l’outil MCP lié.'],
    ['RESTART_CONSUMER', 'Relancer la consommation (redémarrer un consumer).', 'Action à effet réel : supervisée en général.'],
    ['REPLAY_MESSAGES', 'Rejouer des messages en attente.', 'Idem.'],
    ['MODIFY_CONFIGURATION', 'Modifier une configuration.', 'Idem.'],
    ['DECLARE_ANOMALY / CLEAR_ANOMALY', 'Déclarer ou lever une anomalie sur un système tiers.', 'Outils « gouvernés », invisibles du modèle (voir 7.4).'],
  ], [34, 30, 36]),
  ...attention('Le serveur MCP d’Argos Explorer est en **lecture seule**. Devant lui seul, l’agent observe et recommande ; il n’agit pas. Les actions réelles exigent qu’un outil MCP capable d’agir soit lié à la capacité dans la configuration.'),
  H2('7.2 L’arbre de décision'),
  ...figure('f3', 'Comment une anomalie devient une action, une demande ou une recommandation', 560),
  P('Cinq règles structurent cet arbre :'),
  ...steps([
    '**La politique fixe l’autonomie** de chaque capacité. Le mode d’exécution global (AUTOMATIC, SUPERVISED, MANUAL) ne peut que la **restreindre**, jamais l’élargir.',
    '**Le plancher de confiance** ({{confidence}} par défaut) s’applique aux actions automatiques. Un plancher propre à une capacité ne peut que **relever** le plancher global.',
    '**Ce que le modèle a écrit n’atteint jamais un outil sans qu’un humain l’ait lu.** Si la décision porte des arguments rédigés par le modèle, l’autonomie AUTOMATIC est rabaissée à SUPERVISED.',
    '**La politique est relue au moment d’agir.** Si elle a changé entre la décision et l’exécution, ou si l’agent est en pause, ou si une maintenance a commencé, l’exécution est bloquée.',
    '**Le niveau de risque ne fait que restreindre.** Une capacité déclarée N2 n’est jamais exécutée par l’agent seul, quelle que soit son autonomie ; une capacité N3 est bloquée même approuvée et se mène hors agent. Un niveau non déclaré n’est jamais deviné.',
  ]),
  H2('7.3 La validation humaine'),
  P('Une décision PENDING_APPROVAL apparaît dans la console et peut être notifiée sur Slack, avec des boutons Approuver / Rejeter. Elle expire au bout de {{approval_timeout}} par défaut (statut EXPIRED). Approuver exige le rôle OPERATOR ou ADMIN. Un verrou par décision empêche un double clic d’exécuter deux fois la même action.'),
  P('Un rejet s’accompagne d’un motif. Au-delà de **{{min_refusals}} refus concordants** sur une même capacité, l’agent propose une nouvelle compétence qui tire la leçon de ces refus (voir 9.3).'),
  H2('7.4 Exécution et vérification'),
  P('Une action approuvée passe par `callGoverned`, la seule voie qui atteint les outils marqués « gouvernés ». Ces outils sont **cachés au modèle** : il ne peut pas les appeler de lui-même pendant une conversation.'),
  P('Après l’action, l’agent **vérifie** que l’objectif est atteint en relisant l’état par un outil indépendant (11.8). Les statuts possibles :'),
  ...table(['Statut', 'Signification'], [
    ['VERIFIED', 'L’action a eu lieu et la vérification confirme l’effet attendu.'],
    ['VERIFICATION_FAILED', 'L’action a eu lieu, mais la relecture contredit l’effet attendu.'],
    ['VERIFICATION_UNKNOWN', 'La vérification n’a pas pu conclure.'],
    ['EXECUTED_UNVERIFIED', 'L’action a eu lieu, sans vérificateur configuré.'],
    ['EXECUTED', 'L’action a eu lieu (sans postcondition à contrôler).'],
    ['FAILED', 'L’outil a échoué, ou aucun outil n’est lié à la capacité.'],
    ['SIMULATED', 'Aucun outil lié, mode simulation actif : l’agent décrit ce qu’il aurait fait.'],
    ['BLOCKED, REJECTED, EXPIRED', 'Interdite par la politique, refusée par un humain, ou non traitée à temps.'],
  ], [32, 68]),
  ...retenir('L’agent ne déclare jamais une action « réussie » sur sa seule parole : un statut VERIFIED exige une relecture indépendante.'),
];

const s8 = [
  H1('8. Les tâches durables'),
  P('Certaines demandes demandent plusieurs étapes : relever un état, comparer, puis agir. Les **tâches durables** les encadrent. Elles sont activées par `kex.agent.tasks.enabled`.'),
  H2('8.1 Le cycle de vie'),
  ...steps([
    '**Brouillon (DRAFT)** : un plan est rédigé, à la main ou par le planificateur de tâches à partir d’une demande en langage naturel. Le plan est validé (étapes, outils, contrats de résultat).',
    '**Approuvée (APPROVED)** : un humain approuve le plan sous la politique en vigueur ; la version de la politique est enregistrée avec l’approbation.',
    '**En cours (RUNNING)** : l’exécution démarre sur un fil d’exécution léger (thread virtuel). Un **bail** de durée limitée empêche une autre instance de l’exécuter en même temps.',
    '**Terminée** : VERIFIED si toutes les postconditions sont confirmées, COMPLETED sinon ; FAILED si une étape échoue.',
  ]),
  H2('8.2 La reprise prudente'),
  P('Si l’agent redémarre au milieu d’une tâche, la reprise examine l’étape interrompue :'),
  ...bullets([
    'une étape de **lecture** interrompue est simplement rejouée ;',
    'une étape d’**écriture** interrompue passe en UNKNOWN, et la tâche en **NEEDS_RECONCILIATION** : on ne sait pas si l’effet a eu lieu, donc on ne rejoue pas à l’aveugle une action qui pourrait se produire deux fois.',
  ]),
  P('Une tâche qui dépasse son budget de durée, ou dont la politique a changé, passe en **PAUSED** et attend un examen.'),
  P('Pour chaque étape, si la sortie brute de l’outil dépasse `maxResultCharacters`, Argos Supervisor applique une **troncature tête + queue** (`ToolResultPreview.bound`, algorithme 11.19) tout en conservant l’empreinte **SHA-256 du résultat complet** : les en-têtes initiaux et les erreurs ou bilans en fin de sortie restent lisibles tous les deux.'),
  ...retenir('Une tâche durable ne rejoue jamais une action dont l’effet est incertain. Elle demande une réconciliation humaine.'),
];

const s9 = [
  H1('9. Mémoire, apprentissage et harnais SIM'),
  P('L’agent apprend, mais sous contrôle. Il distingue soigneusement ce qu’il **retient** (mémoire), ce qu’il **sait faire** (compétences), ce qu’on lui **impose** (charte) et ce qui documente l’évolution du harnais lui-même (journal **SIM**).'),
  H2('9.1 La mémoire de conversation'),
  P('Chaque conversation garde ses {{history}} derniers messages. Quand cet historique devient trop long, il peut être **compacté** : les messages anciens sont remplacés par un résumé (11.4). Si une requête échoue sans identifiant de conversation fourni, son entrée est purgée : personne ne connaîtrait l’identifiant pour la retrouver.'),
  H2('9.2 La mémoire long terme, le masquage et le bi-temporel'),
  P('Le modèle dispose d’outils pour **retenir** un fait et le **rappeler** plus tard ({{memory_capacity}} faits au plus, conservés {{memory_retention}} par défaut). Après chaque échange, un résumé est déposé avec le statut UNVERIFIED. Un administrateur peut le marquer comme contredit (CONTRADICTED). L’agent sépare strictement quatre couches : la **conversation** (éphémère), les **faits & incidents clos** (mémoire opérationnelle), les **compétences** (procédures approuvées) et la **charte** (règles non négociables).'),
  ...bullets([
    '**Masquage avant persistance (`ToolOutputScrubber`)** : avant toute écriture en mémoire ou dans le magasin de résultats, les secrets courants et paramètres sensibles d’URL (`url_query_secret`, ex. `token=`, `sig=`, `password=`, `api_key=`, `X-Amz-Signature=`) sont masqués par motifs réguliers.',
    '**Mémoire bi-temporelle (`superseded_at`, `?asOf=`)** : lorsqu’un nouveau fait contredit un fait actif sur la même clé détectée par `OperationalBeliefExtractor`, l’ancien fait n’est pas écrasé mais clôturé temporellement (`superseded_at`). La vue courante ne montre que les faits actifs, tandis que le filtre `?asOf=` (API et sélecteur d’instant dans les onglets **Mémoire** et **Connaissances** de la console) rejoue l’état connu à un instant passé.',
  ]),
  ...figure('f9', 'Quatre couches mémoire séparées, masquage pré-persistance et chronologie bi-temporelle (asOf)'),
  H2('9.3 Les compétences'),
  P('Une compétence est une procédure ou une règle écrite en texte, injectée dans le contexte du modèle. Elle suit un circuit de revue strict :'),
  ...table(['Statut', 'Signification'], [
    ['PENDING', 'Proposée : par le modèle à la suite d’une tâche réussie, par un humain, tirée de refus répétés, ou importée d’un serveur MCP.'],
    ['APPROVED', 'Validée par un administrateur : elle agit désormais.'],
    ['REJECTED', 'Refusée : un texte identique ne pourra plus être reproposé.'],
    ['RETIRED', 'Retirée par un administrateur : même interdiction de reproposition.'],
  ], [22, 78]),
  P('Deux portées existent :'),
  ...bullets([
    '**INVARIANT** : une règle valable partout, recopiée en entier dans chaque conversation ({{skills_invariant}} au plus) ;',
    '**DOMAIN** : une procédure liée à un sujet, déclenchée par des mots de la demande, ou lue à la demande via l’outil `read_skill` ({{skills_domain}} au plus par demande).',
  ]),
  P('Pour juger une compétence avant de l’approuver, l’administrateur dispose de quatre outils :'),
  ...bullets([
    '**le rejeu contrastif et `ProbeContract`** : la même question est posée avec et sans la compétence, et les deux réponses sont comparées (11.10) ; un `ProbeContract` facultatif formalise les vérifications attendues ;',
    '**la revue à l’aveugle** : les deux réponses sont présentées sans dire laquelle utilise la compétence, pour éviter de favoriser celle qu’on s’attend à préférer ;',
    '**les précédents** : les décisions passées comparables ;',
    '**la provenance SIM (`SkillProbe.Provenance`) et la porte à 5 invariants (`PromotionGate`)** : chaque rejeu enregistre le couple `(provider, model)`, la cause racine visée (`rootCause`) et les effets attendus (`predictedEffects`). Lors d’un changement de modèle, `SkillCurator.unverifiedForModel` signale les compétences jamais revalidées sur le nouveau modèle. Le bouton **Diagnostic porte SIM** (`GET /api/agent/skills/{id}/promotion-check`) évalue à titre **consultatif** 5 invariants anti-régression (gain cible, prédiction réalisée, non-régression *held-out*, budget `p95`, confirmation multi-passes) et classe la cause d’échec (`FailureClass`).',
  ]),
  H2('9.4 Les compétences publiées par Argos Explorer'),
  P('Depuis sa version 2.9, Argos Explorer publie ses propres compétences (« diagnostiquer un incident », « analyser une prévision », « relire une évolution de schéma »…) sous forme de **ressources MCP**, avec pour chacune une empreinte SHA-256. Depuis la fiche du serveur, l’administrateur peut les proposer à Argos Supervisor une par une, ou toutes d’un coup : c’est l’algorithme 11.16.'),
  ...bullets([
    '**Rien n’agit tout de suite** : chaque compétence importée est PENDING, comme n’importe quelle autre. Il faut l’approbation d’un administrateur, avec le même rejeu et les mêmes précédents.',
    '**Le texte est vérifié par Argos Supervisor lui-même** : l’empreinte est recalculée sur ce que le serveur a envoyé. Un texte qui ne correspond pas à son catalogue est refusé.',
    '**Les compétences d’ingénierie sont écartées** : celles qui servent à réparer l’intégration continue de l’Explorer ou à publier ses versions n’ont rien à voir avec un cluster.',
    '**Les prompts du serveur** (six enchaînements d’outils : incident, file de rebut, onboarding d’un domaine…) peuvent aussi être rendus depuis la fiche du serveur. Rendre un prompt **n’exécute rien** : on obtient un texte, à relire puis à envoyer au chat.',
  ]),
  H2('9.5 La charte'),
  P('La charte est un texte de référence rédigé par un administrateur, versionné, injecté dans tous les échanges. Contrairement aux compétences, elle ne passe pas par une revue : son seul auteur est un administrateur. Elle **restreint** ce que l’agent propose ; elle n’élargit jamais une autonomie.'),
  H2('9.6 La base de connaissance'),
  P('Facultative (`kex.agent.knowledge.enabled`), elle indexe des documents dans un magasin vectoriel. À chaque question, les passages les plus proches en sens sont ajoutés au contexte du modèle. Elle exige un modèle d’embeddings.'),
  H2('9.7 Le journal d’évolution du harnais (SIM)'),
  P('Inspiré de *Self-Improvement Memory* (arXiv:2611.18856v1), le fichier versionné `docs/harness-sim.json` (modèle Java `SelfImprovementMemory`) consigne les évolutions importantes du harnais par **cause racine récurrente** : modification apportée, fichiers touchés, prédictions déclarées avant test (`predicted`), résultats réellement mesurés (`fixed` / `missed`) et provenance `(domain, model)`.'),
  ...attention('Contrairement aux boucles de recherche où un modèle réécrit lui-même son code, Argos Supervisor **n’auto-modifie jamais son harnais en production**. Le journal SIM est un outil de gouvernance et de mémoire collective pour éviter de réintroduire un ancien défaut lors d’un changement de modèle ou de jeu de tâches.'),
  H2('9.8 La consolidation mémoire gouvernée'),
  P('Plutôt que de réécrire silencieusement ses runbooks, `MemoryConsolidationService` (`/api/agent/skills/consolidation`, algorithme 11.26) lance à la demande quatre passes déterministes en lecture seule : **quasi-doublons**, **ancres d’outils périmées**, **grappes d’incidents récurrents** et **conflits de faits**. Matérialiser une grappe crée uniquement un brouillon **`PENDING`** — la console affiche un badge des éléments à traiter dans **Gouvernance**.'),
  ...figure('f11', 'Consolidation mémoire en 4 passes, ProbeContract et porte SIM consultative à 5 invariants'),
  ...retenir('L’agent propose, l’humain dispose : aucune règle apprise n’influence le comportement de l’agent sans l’accord explicite d’un administrateur, et chaque rejeu garde trace du modèle qui l’a produit.'),
];

const s10a2a = [
  H1('10. L’orchestration multi-agents (A2A v1.0.1)'),
  P('Argos Supervisor implémente le protocole standard **Agent2Agent (A2A) v1.0.1** (JSON-RPC 2.0 sur HTTP et flux SSE). L’agent peut ainsi collaborer avec d’autres instances Argos Supervisor ou des agents spécialisés externes, tout en conservant exactement les mêmes garanties de sécurité et de contrôle humain.'),
  H2('10.1 MCP vs A2A : deux protocoles complémentaires'),
  ...table(['Protocole', 'À quoi il sert', 'Analogie'], [
    ['**MCP**', 'Connecter un agent à des **outils déterministes**, données et services (ex. Argos Explorer, SpectraLLM).', 'Une boîte à outils de mesure : chaque outil fait une tâche précise.'],
    ['**A2A v1.0.1**', 'Faire dialoguer et collaborer des **agents autonomes** dotés de leur propre raisonnement et cycle de vie de tâche.', 'Un collègue spécialiste à qui l’on confie une question bornée et qui rend un compte-rendu vérifiable.'],
  ], [20, 48, 32]),
  ...retenir('A2A complète MCP sans jamais le remplacer : on n’enveloppe pas un outil MCP déterministe dans un agent A2A sans raison.'),
  H2('10.2 Registre d’agents et découverte gouvernée'),
  P('Chaque pair A2A distant est enregistré dans le **registre d’agents** (`/api/agent/a2a/agents`, panneau **Agents A2A** dans la vue *Flux & intégrations* de la Control Center). Son jeton éventuel est chiffré au repos (fichier `.kex/a2a-agents.enc` ou table PostgreSQL `V12__a2a_agents.sql` sous `shared-memory`).'),
  ...bullets([
    '**Trois origines explicites** : `LOCAL`, `CONFIGURED` ou `DISCOVERED`.',
    '**Règle d’or : découverte ≠ approbation.** La route `POST /api/agent/a2a/agents/discover` (`ADMIN` uniquement, bornée à 10 endpoints) sonde les cartes `/.well-known/agent-card.json` sous protection SSRF et enregistre tout candidat valide en `DISCOVERED` / `UNTRUSTED` (`approved=false`, `enabled=false`). Aucune délégation ne part avant approbation explicite d’un administrateur.',
    '**Politique par capacité (`A2aCapabilityPolicy`)** : un agent non approuvé, révoqué ou hors liste `allowedSkills` est refusé ; toute compétence déclarée mutante impose `REQUIRE_APPROVAL` (validation humaine obligatoire).',
    '**Résilience dédiée** : chaque agent possède son propre disjoncteur `a2a-agent-<id>`, un plafond de réponse (`{{a2a_max_response_bytes}}`) et un délai maximal (`{{a2a_timeout}}`).',
  ]),
  H2('10.3 Exposer Argos Supervisor en serveur A2A'),
  P('Par défaut, le serveur A2A est **éteint** (`kex.a2a.server.enabled=false`). Une fois activé avec une URL publique explicite (`kex.a2a.server.public-base-url`), Argos Supervisor publie :'),
  ...bullets([
    '`GET /.well-known/agent-card.json` : fiche Agent Card v1.0.1 expurgée de toute topologie interne (`capabilities.streaming=true`, `pushNotifications=false`) ;',
    '`POST /api/agent/a2a/v1` : méthodes JSON-RPC `message/send`, `tasks/get` et `tasks/cancel` ;',
    '`POST /api/agent/a2a/v1/stream` : flux SSE en direct (`message/stream` et `tasks/resubscribe`).',
  ]),
  P('Toutes les requêtes entrantes s’exécutent **strictement en lecture seule** (`AgentService.askReadOnly` / `streamReadOnly`), isolées par locataire (`ActorIdentity`), bornées à {{a2a_server_max_tasks}} tâches par locataire, et protégées contre les boucles de délégation (`maxDepth={{a2a_max_depth}}`, algorithme 11.17).'),
  H2('10.4 Délégations durables, missions multi-agents et métriques'),
  P('Au-delà d’un simple appel ponctuel, Argos Supervisor gère deux niveaux d’orchestration :'),
  ...bullets([
    '**Délégations durables** (`/api/agent/a2a/delegations`, panneau **Délégations A2A** dans *Tâches*) : chaque délégation porte une clé d’idempotence, survit au redémarrage (`V13__a2a_delegations.sql` sous `shared-memory`), gère les échanges asynchrones (`poll`, `input` quand un pair demande une précision `TASK_STATE_INPUT_REQUIRED`, `cancel`) et enveloppe toute réponse distante dans `<tool_result trust="untrusted">` avec son empreinte SHA-256.',
    '**Missions multi-agents** (`POST /api/agent/a2a/missions` et `/missions/stream`) : combine outils MCP et agents A2A en mode **séquentiel** ou **parallèle**, isole les pannes entre branches et calcule un verdict consolidé honnête (`COMPLETE`, `PARTIAL`, `NEEDS_INPUT`, `FAILED`, `UNKNOWN`, algorithme 11.18).',
    '**Observabilité A2A** : métriques Micrometer/Prometheus (`kex_a2a_client_*`, `kex_a2a_server_*`, `kex_a2a_missions_*`) et synthèse instantanée sur `GET /api/agent/a2a/metrics`.',
  ]),
  ...exemple('Une mission parallèle interroge Argos Explorer en MCP (lag actuel) et une seconde instance Argos Supervisor en A2A (tendance de prévision). Si la branche A2A est indisponible, la branche MCP rend quand même ses mesures, mais le verdict global passe à `PARTIAL` — jamais à `COMPLETE`.'),
];

const algo = (title, objectif, principe, details, ex) => [
  H2(title),
  new Paragraph({ children: [new TextRun({ text: 'Objectif. ', bold: true, color: ACCENT }), ...runs(objectif)], spacing: { after: 100, line: 300 } }),
  new Paragraph({ children: [new TextRun({ text: 'Principe. ', bold: true, color: ACCENT }), ...runs(principe)], spacing: { after: 100, line: 300 } }),
  ...(details ? bullets(details) : []),
  ...(ex ? exemple(ex) : []),
];

const s10 = [
  H1('11. Les algorithmes, un par un'),
  P('Ce chapitre décrit chaque algorithme (vingt-six mécanismes) avec la même grille : son **objectif**, son **principe**, ses détails et un **exemple** chiffré. Aucun n’est une « boîte noire » : tous sont déterministes, à l’exception des réponses du modèle lui-même.'),

  ...algo('11.1 Le seau à jetons (limite de débit)',
    'Empêcher qu’une clé API sature l’agent, tout en tolérant de courtes rafales.',
    'Chaque clé possède un seau qui contient au plus {{burst}} jetons et se remplit en continu au rythme de {{rate}} jetons par minute. Chaque requête consomme un jeton ; seau vide, la requête est refusée (HTTP 429).',
    ['le remplissage est calculé à la demande, à partir du temps écoulé depuis le dernier calcul : pas de minuterie ;',
      'les compteurs sont des entiers atomiques multipliés par un million : pas d’arrondi qui ferait perdre des fractions de jeton ;',
      'sous `shared-memory`, le seau vit dans une ligne de la base et vaut pour toutes les instances ; sinon chaque instance a le sien.'],
    'Un script envoie 30 requêtes d’un coup : les 20 premières passent (la réserve), les 10 suivantes sont refusées. Une seconde plus tard, le seau a regagné un jeton (60 par minute = 1 par seconde) : une nouvelle requête passe.'),

  ...algo('11.2 Le budget de jetons avec réservation',
    'Plafonner la dépense journalière en jetons du modèle, y compris quand plusieurs requêtes partent en même temps.',
    'Avant chaque appel, l’agent **réserve** une estimation des jetons sur le budget du jour. Si la réservation dépasse le plafond, l’appel est refusé avant de coûter quoi que ce soit. Après l’appel, la consommation réelle remplace la réservation.',
    ['réserver avant, plutôt que compter après, empêche dix requêtes simultanées de passer chacune sous le plafond puis de le dépasser ensemble ;',
      'des plafonds par jour, par locataire et en coût sont configurables (0 = sans plafond, par défaut) ;',
      'le cycle de supervision vérifie le budget avant tout appel.'],
    null),

  ...algo('11.3 La sélection d’outils par score lexical',
    'Quand un agent dispose de dizaines d’outils, n’en présenter au modèle que les plus pertinents : moins de jetons, moins de confusion.',
    'La demande et le nom de chaque outil sont découpés en mots, normalisés, puis comparés. Le score d’un outil est le nombre de mots qu’il partage avec la demande. Les {{tools_selected}} meilleurs sont gardés.',
    ['normalisation : minuscules, accents retirés (décomposition Unicode NFD), mots d’une lettre ignorés ;',
      'quelques synonymes français-anglais sont ajoutés : « retard » → lag, « consommateur » → consumer, « sujet » → topic, « prévision » → forecast… ;',
      'les **descriptions** des outils ne comptent pas : elles viennent du serveur MCP, donc d’une source non fiable qui pourrait les rédiger pour se faire choisir ;',
      'les outils retenus sont ensuite **triés par nom** : le score choisit, il n’ordonne pas, pour que le cache du fournisseur reste valable d’une requête à l’autre ;',
      'désactivée par défaut : un jeu d’outils qui change d’un message à l’autre coûte en cache plus qu’il n’économise.'],
    'Demande : « Quel est le retard du consommateur orders-sync ? ». Mots : retard, lag, consommateur, consumer, orders, sync… L’outil `consumer_lag` partage « consumer » et « lag » : score 2. L’outil `list_topics` : score 0.'),

  ...algo('11.4 La compaction du contexte',
    'Permettre des conversations longues sans dépasser la fenêtre du modèle ni faire exploser le coût.',
    'Quand l’historique estimé dépasse {{trigger_fraction}} du contexte disponible ({{context_tokens}} jetons par défaut), les messages anciens sont résumés par le modèle en {{summary_tokens}} jetons au plus ; les {{keep_recent}} messages les plus récents sont gardés intacts.',
    ['l’estimation est volontairement pessimiste (octets UTF-8 plutôt que mots, marge par message) ;',
      'le résumé est marqué `trust="untrusted"` et `status="UNVERIFIED"` : il peut avoir perdu une nuance, le modèle le sait ;',
      'un verrou par conversation empêche deux requêtes de compacter la même conversation en même temps ;',
      'désactivée par défaut (`kex.agent.harness.compaction.enabled`).'],
    'Une conversation de 52 000 jetons dépasse {{trigger_tokens}} ({{trigger_fraction}} de {{context_tokens}}) : les messages anciens deviennent un résumé d’environ 1 000 jetons, les {{keep_recent}} derniers restent tels quels. La requête suivante repart d’une dizaine de milliers de jetons.'),

  ...algo('11.5 Le disjoncteur et le réessai',
    'Éviter qu’un service en panne (fournisseur de modèle ou serveur MCP) ne bloque l’agent ou ne soit martelé de requêtes.',
    'Le disjoncteur observe les {{cb_window}} derniers appels. Dès que {{cb_minimum}} appels au moins ont eu lieu et que {{cb_failure_rate}} ont échoué, il **s’ouvre** : les appels suivants échouent immédiatement, sans attendre. Après {{cb_open_wait}}, il laisse passer {{cb_half_open}} appels d’essai ; s’ils réussissent, il se referme.',
    ['un disjoncteur par serveur MCP, pour les appels directs comme pour ceux que décide le modèle : une panne n’ouvre pas celui des autres ;',
      'un disjoncteur `agent-model` devant le fournisseur, sur l’appel bloquant comme sur le flux en direct ;',
      'réessai : jusqu’à {{retry_attempts}} tentatives espacées de {{retry_wait}} pour les erreurs passagères.'],
    null),

  ...algo('11.6 Le plafond de durée d’un flux',
    'Garantir qu’aucune réponse en direct ne tienne une connexion indéfiniment.',
    'Le flux de réponse est coupé au bout d’une durée totale fixe ({{request_timeout}}), quelle que soit l’activité. Un simple délai « entre deux morceaux » ne suffit pas : vingt tours d’outils entrecoupés de texte ne se taisent jamais assez longtemps pour le déclencher.',
    null, null),

  ...algo('11.7 Le filtrage des anomalies sans preuve',
    'Empêcher qu’une affirmation du modèle, non mesurée, déclenche une alerte ou une action.',
    'Chaque anomalie proposée est confrontée à la liste des appels d’outils **réussis** du cycle. Une anomalie dont aucune observation ne cite un tel appel est écartée et comptée à part. Un processus dont l’analyse a échoué passe en UNKNOWN.',
    null, null),

  ...algo('11.8 La vérification avec fenêtre de stabilisation',
    'Confirmer qu’une action a produit son effet, même quand cet effet n’est pas immédiat.',
    'Après l’action, l’agent relit l’état avec un outil vérificateur et compare à la postcondition attendue. Si la relecture **contredit** l’attente, il relit à nouveau tant que la fenêtre de stabilisation (`settle`) n’est pas écoulée. Il ne relit que ce cas : un succès ou une erreur sont définitifs.',
    ['certains systèmes publient une demande puis l’appliquent plus tard : une relecture immédiate verrait encore l’ancien état et conclurait à tort à un échec ;',
      'une erreur pendant la vérification ne rend jamais l’action « à refaire » : l’action a déjà été acceptée.'],
    null),

  ...algo('11.9 Les verrous',
    'Garantir qu’une même chose ne soit faite qu’une fois, même avec plusieurs instances ou des clics répétés.',
    'L’agent utilise quatre verrous, chacun adapté à son objet :',
    ['**verrou de cycle** : en base, une ligne avec une date d’expiration (`UPDATE … WHERE locked_until < maintenant`), prise pour {{lock_at_most}} au plus ; si l’instance qui la tient tombe, le verrou expire seul ;',
      '**verrou de décision** : un verrou en mémoire par identifiant, pris sans attendre (`tryLock`) ; le second clic reçoit une réponse « déjà en cours » au lieu d’exécuter deux fois ;',
      '**bail de tâche** : une date de fin de bail enregistrée avec la tâche ; une autre instance ne peut la reprendre qu’après expiration ;',
      '**verrou de conversation** : empêche deux compactions simultanées d’une même conversation.'],
    'Pourquoi pas le verrou natif de PostgreSQL (`pg_advisory_lock`) ? Il est attaché à une connexion. Or le pool en prête une différente à chaque appel : celle qui relâche le verrou n’est pas forcément celle qui l’a pris. La ligne à expiration n’a pas ce problème.'),

  ...algo('11.10 Le rejeu contrastif d’une compétence',
    'Mesurer l’effet d’une compétence avant de l’approuver.',
    'La même question est posée deux fois au modèle, avec les mêmes outils : une fois sans la compétence candidate, une fois avec. Les deux réponses et leurs appels d’outils sont présentés côte à côte, éventuellement à l’aveugle. Plusieurs candidates peuvent être rejouées ensemble.',
    ['un rejeu n’est l’échange de personne : il n’écrit rien en mémoire long terme, et sa conversation est purgée ;',
      'les compétences approuvées sont classées de la plus récemment approuvée à la plus ancienne ; celles au-delà des plafonds sont listées par la curation, jamais retirées automatiquement.'],
    null),

  ...algo('11.11 La règle tirée des refus répétés',
    'Transformer des refus humains concordants en règle explicite, pour que l’agent cesse de proposer ce qu’on lui refuse.',
    'Au {{min_refusals}}e refus sur une même capacité, l’agent rédige une proposition de compétence à partir des motifs de refus, **sans appel au modèle**. Le texte est déterministe : une même série de refus donne toujours la même proposition, que la déduplication reconnaît.',
    ['les déclencheurs de la règle sont les noms des processus visés, car c’est ce que le prompt du cycle mentionne ;',
      'la proposition reste PENDING jusqu’à ce qu’un administrateur la juge.'],
    null),

  ...algo('11.12 Le score de confiance d’un serveur MCP',
    'Aider l’administrateur à juger un serveur MCP avant de l’installer depuis un catalogue.',
    'Dix critères pondérés totalisent 100 points. Chaque critère est rempli, non rempli ou **inconnu** ; un critère inconnu n’est jamais compté comme rempli.',
    null, null),
  ...table(['Critère', 'Points'], [
    ['Éditeur officiel ou identité vérifiée', '20'], ['Provenance source → build vérifiable', '15'],
    ['Signature ou attestation de l’artefact', '10'], ['SBOM disponible', '10'], ['Analyse des CVE et dépendances', '10'],
    ['Projet activement maintenu', '10'], ['Permissions minimales', '10'], ['Outils et effets de bord documentés', '5'],
    ['Isolation ou conteneur disponible', '5'], ['Réputation et adoption', '5'],
  ], [80, 20]),

  ...algo('11.13 La signature des rappels de messagerie',
    'Permettre d’approuver une décision depuis Slack sans ouvrir la porte à des approbations falsifiées.',
    'Slack ne peut pas envoyer de jeton d’API. Chaque rappel est donc signé : un HMAC-SHA256 est calculé sur le corps brut **et** l’horodatage avec un secret partagé, puis comparé en temps constant.',
    ['signer le corps sans l’horodatage permettrait de rejouer un vieux message ; signer l’horodatage sans le corps permettrait d’en réécrire le contenu ;',
      'la comparaison en temps constant (`MessageDigest.isEqual`) ne révèle rien par son temps de réponse ;',
      'chaque expéditeur Slack est associé à un acteur d’audit nommé : l’audit dit qui a approuvé, pas « Slack » ;',
      'la fonction est éteinte par défaut, et l’agent refuse de démarrer si elle est activée sans secret.'],
    null),

  ...algo('11.14 Le contrôle des chiffres d’une réponse',
    'Signaler un chiffre que le modèle cite sans qu’aucun outil ne l’ait mesuré : un retard inventé se lit comme un retard mesuré.',
    'Une fois la réponse écrite, l’agent en extrait les nombres, ne garde que ceux qui peuvent être des mesures, et cherche chacun parmi les nombres des résultats d’outils réellement obtenus. Ceux qui n’y sont pas sont listés dans une note sous la réponse.',
    ['ne comptent que les nombres d’**au moins trois chiffres**, hors dates, heures, années (1990 à 2099) et chiffres écrits par l’utilisateur lui-même ;',
      '« 120 000 », « 120000 » et « 120,000 » sont le même nombre ; « 12 » dans un résultat ne couvre jamais « 120 » dans la réponse ;',
      'quatre constats : **sans objet** (aucun chiffre à contrôler), **fondé**, **non étayé** (des chiffres manquent, ou aucun outil n’a abouti) et **non vérifiable** (un résultat d’outil n’a pas pu être relu : texte libre ou trop long) ;',
      'le contrôle est **déterministe** et ne fait pas appel à un second modèle : il hériterait du même optimisme que le premier et coûterait un appel de plus par réponse ;',
      'c’est une alerte, pas un refus. Le faux positif connu est un calcul du modèle (somme, ratio) à partir de mesures légitimes. Dans le doute il vaut mieux laisser passer qu’accuser à tort : « 1,5 » est ainsi confondu avec « 15 ».'],
    'Question : « Quel est le retard du groupe orders ? » Réponse : « Le groupe a 120 000 messages de retard sur 3 partitions. » L’outil a rendu un retard de 8 412. Le « 3 » n’a que un chiffre : ignoré. Le « 120 000 » ne figure dans aucun résultat : la console affiche « Chiffres non retrouvés tels quels dans les résultats des outils : 120 000 ». Si aucun outil n’avait été appelé, la note dirait « Chiffres cités sans qu’aucun outil n’ait été appelé ».'),

  ...algo('11.15 La chaîne d’audit',
    'Rendre détectable une modification de l’audit après coup : retirer une ligne, en changer une, en glisser une.',
    'Chaque entrée reçoit un **rang** et une **empreinte** : le SHA-256 de l’empreinte de l’entrée précédente et de tous ses champs. Changer un champ, retirer ou intercaler une ligne change une empreinte que la suivante avait figée. L’administrateur demande la vérification : l’agent relit la chaîne, recalcule chaque empreinte et rend le rang du premier maillon qui ne tient pas.',
    ['chaque champ est encodé avec sa longueur, et l’absence de valeur est distinguée de la chaîne vide : sinon déplacer un caractère d’un champ au suivant (« ab » + « c » contre « a » + « bc ») donnerait la même empreinte ;',
      'la chaîne n’existe que sous PostgreSQL (profil `shared-memory`). En mémoire, l’audit disparaît au redémarrage et personne ne peut le réécrire en dehors de l’agent : il n’y a rien à vérifier, et la réponse ne dit jamais « intègre » ;',
      'une chaîne **ne prouve rien d’une troncature de sa fin** : supprimer les dernières lignes laisse le reste cohérent. Le rang et l’empreinte du dernier maillon, relevés ailleurs de temps en temps, rendent cette troncature visible ;',
      'les entrées écrites avant la chaîne sont comptées à part : lisibles, mais sans empreinte à vérifier ;',
      'si deux instances écrivent en même temps, l’écriture est réessayée au rang suivant.'],
    'Un audit de cinq entrées. Quelqu’un modifie en base le motif de la troisième. La vérification recalcule l’empreinte du rang 3 : elle diffère de celle que le rang 4 avait figée. Résultat : « chaîne rompue au rang 3 », avec la raison. Les rangs 1 et 2 sont déclarés intacts.'),

  ...algo('11.16 L’import vérifié d’une compétence publiée',
    'Reprendre une compétence qu’un serveur MCP publie, sans faire confiance au chemin qu’elle a suivi ni au navigateur qui la relaie.',
    'L’agent lit le catalogue du serveur (`kex://skills`), puis, pour chaque compétence, son fichier `SKILL.md`. Il **recalcule lui-même** l’empreinte SHA-256 et la taille sur les octets reçus et les compare au catalogue. Seule une compétence conforme entre en revue, en état PENDING.',
    ['un nom ou une adresse hors de la convention `skill://{nom}/SKILL.md` est refusé, comme tout texte de plus de 12 000 caractères ;',
      'les compétences d’ingénierie de l’éditeur (`kafkaexplorer-…`) sont écartées : elles parlent de son dépôt, pas d’un cluster ;',
      'les **déclencheurs** sont les mots du nom d’au moins quatre lettres, sans « kafka » (présent dans presque toute demande, il ferait agir la compétence partout), complétés de leur équivalent français quand la forme change : `forecast` donne aussi `prévision` ;',
      'un texte déjà en revue ou approuvé n’est pas reproposé ; un texte qu’un humain a déjà écarté ne revient pas ;',
      'un serveur qui ne publie pas de catalogue répond par une erreur, pas par une liste vide : « pas de catalogue ici » n’est pas « aucune compétence ».'],
    'La compétence `kafka-forecast-analyst` reçoit les déclencheurs « forecast », « prévision », « analyst » et « analyse ». Une demande « une prévision pour le topic orders » la rend éligible ; « liste mes topics Kafka » non. Et tant qu’un administrateur ne l’a pas approuvée, elle n’agit sur aucune conversation.'),

  ...algo('11.17 La protection anti-boucles et SSRF en délégation A2A',
    'Empêcher qu’une chaîne d’agents A2A ne boucle indéfiniment (`A → B → A`) ou qu’une URL distante ne détourne Argos Supervisor vers le réseau interne (SSRF).',
    'Avant tout appel sortant, `A2aEndpointValidator` résout et refuse les adresses privées, locales ou link-local (sauf liste blanche explicite) et `A2aHttpClient` interdit toute redirection (`Redirect.NEVER`). Chaque requête propage les en-têtes `X-Kex-A2A-Correlation-Id`, `X-Kex-A2A-Hop-Count`, `X-Kex-A2A-Max-Depth` (défaut {{a2a_max_depth}}) et `X-Kex-A2A-Visited`.',
    ['une redirection HTTP 302 vers `169.254.169.254` ou `127.0.0.1` est bloquée immédiatement ;',
      'le serveur A2A rejette toute requête dont `hopCount > maxDepth` ou dont son propre identifiant apparaît déjà avant le dernier maillon de `visited` (erreur JSON-RPC `-32002`) ;',
      'le plafond de réponse ({{a2a_max_response_bytes}}) protège la mémoire sur JSON-RPC comme sur les flux SSE.'],
    'Kex-A délègue à Kex-B (`hopCount=1`, `visited=kex-a,kex-b`). Si Kex-B tente de rappeler Kex-A (`visited=kex-a,kex-b,kex-a`), `A2aDelegationContext` détecte le cycle avant même l’envoi réseau et lève `A2aDelegationLoopException`.'),

  ...algo('11.18 La consolidation vérifiable d’une mission multi-agents',
    'Combiner plusieurs branches MCP et A2A sans qu’une panne isolée masque un problème ni ne fasse croire à un bilan complet.',
    'En mode séquentiel, les preuves d’une étape alimentent la suivante (balisées non fiables) et une étape obligatoire en échec interrompt la suite. En mode parallèle, chaque branche tourne sur son propre fil virtuel sous un sémaphore de concurrence ; une panne n’interrompt pas les autres branches, mais interdit tout verdict global `COMPLETE`.',
    ['`COMPLETE` exige que 100 % des branches planifiées aient terminé avec succès ;',
      'si au moins une branche demande une précision humaine, le verdict est `NEEDS_INPUT` ;',
      'si certaines branches réussissent et d’autres échouent ou sont indisponibles, le verdict est `PARTIAL` avec la liste explicite des avertissements ;',
      'chaque résultat MCP ou A2A porte son empreinte SHA-256 et son horodatage d’observation.'],
    'Sur 3 branches parallèles (1 outil MCP + 2 agents A2A), 2 réussissent et 1 agent A2A a son disjoncteur ouvert : `coverageComplete` vaut `false`, le verdict est `PARTIAL` et l’avertissement nomme la branche indisponible.'),

  ...algo('11.19 La troncature tête + queue avec empreinte complète',
    'Limiter la taille d’un résultat d’outil ou d’étape de tâche durable sans perdre l’erreur finale ni la preuve d’intégrité.',
    'Quand une sortie dépasse `maxResultCharacters`, `ToolResultPreview.bound` calcule le SHA-256 sur le texte complet, insère un marqueur `[TRUNCATED originalCharacters=… sha256=…]` au milieu, et conserve la première moitié au début et la seconde moitié à la fin.',
    ['les frontières de coupe reculent d’un code unit si nécessaire pour ne jamais couper une paire UTF-16 (emoji, caractères hors BMP) ;',
      'appliquée uniformément aux appels d’outils MCP et aux étapes de tâches durables (`TaskService`), en cohérence avec `arXiv:2611.18856v1` (§F.5.3).'],
    'Un journal de 25 000 caractères se termine par `FATAL_TERMINAL_ERROR: connection refused`. Avec un plafond à 12 000 caractères, une coupe tête seule perdrait l’erreur ; la coupe tête + queue conserve l’en-tête, le marqueur SHA-256 et les dernières lignes exactes.'),

  ...algo('11.20 Le verrou borné pré-clôture et le rappel de budget d’outils',
    'Réduire les réponses prématurées ou tronquées sans jamais créer de boucle infinie.',
    'Deux garde-fous optionnels (désactivés par défaut) encadrent la boucle d’outils : `ToolBudgetReminder` émet une seule notice lorsque le modèle atteint 80 % de `maxToolCalls` ; `CompletionGate` vérifie avant clôture si le dernier outil a échoué sans être mentionné ou si des chiffres sont avancés sans aucun appel d’outil.',
    ['`CompletionGate` est strictement borné par `maxRejections` (1 par défaut, 3 au plus) : au-delà, la réponse passe toujours (anti-deadlock) ;',
      '`ToolBudgetReminder` ne se déclenche qu’une seule fois par échange et reste muet si `maxToolCalls < 4` ;',
      'inspirés d’`ExecutionGatingInterlock` et des rappels de budget d’`arXiv:2611.18856v1` (§F.2, §F.5).'],
    'Avec `maxToolCalls = 10`, dès le 8e appel d’outil, `ToolBudgetReminder` rappelle qu’il reste 2 appels pour synthétiser. Si le dernier appel (`kex_consumer_lag`) échoue et que la réponse dit « tout est nominal », `CompletionGate` demande une reformulation honnête une seule fois.'),

  ...algo('11.21 Le routage multi-modèle par tâche, le Canary et le Shadow Mode A',
    'Choisir le bon modèle pour chaque type de demande sans exposer un modèle spécialisé à des tâches qu’il ne sait pas faire ni casser la production.',
    '`RoutingChatModel` classe chaque appel dans un profil de tâche (`CHAT`, `TRIAGE`, `DIAGNOSTIC`, `REASONING`, `CODING`, `SQL`, `EXTRACTION`, `SUMMARIZATION`), écarte avant envoi tout endpoint incompatible par `Capabilities` (par exemple sans `tool-calling`), vérifie son disjoncteur isolé `agent-model-<endpoint>` et bascule sur le suivant en cas d’erreur transport ou HTTP 429/5xx.',
    ['**routage Canary** : un endpoint candidat reçoit une fraction déterministe du trafic (hachage SHA-256 de la clé de routage), éventuellement limitée à certains locataires ou profils de tâche ;',
      '**Shadow Replay Mode A** : un échantillon asynchrone rejoue la même requête sur un endpoint témoin avec zéro outil MCP et sous le budget isolé `kex-shadow` — sans jamais bloquer ni facturer le locataire principal ;',
      'la décision retenue (`RoutingDecision`) est émise dans les métadonnées SSE, dans le chat (`resolvedTask`) et dans l’onglet Configuration (`ShadowView`, `CanaryView`).'],
    'Une requête de diagnostic demande des outils MCP (`toolCallingRequired=true`). La route `reasoning` déclare `[reasoner-sans-outils, claude-main]`. `RoutingChatModel` écarte `reasoner-sans-outils` avant tout appel HTTP et sollicite directement `claude-main`, puis lance en parallèle un replay Shadow Mode A sur l’endpoint témoin.'),

  ...algo('11.22 L’assistant Flink SQL gouverné à validation bornée',
    'Rédiger une requête Flink SQL syntaxiquement et sémantiquement valide à partir d’une question en français sans jamais laisser un modèle exécuter du SQL ou modifier le cluster.',
    'Sur `POST /api/agent/kafka/sql/assist` (et dans le volet **Flux & intégrations → Cluster Kafka**), l’agent route la rédaction vers le profil `SQL` avec **zéro outil exposé au modèle**. Le serveur exécute ensuite une boucle déterministe de validation MCP en lecture seule (`VALIDATE`/`EXPLAIN`) avec au plus **deux corrections automatiques** guidées par l’erreur retournée par Argos Explorer.',
    ['la boucle s’arrête au plus à 3 essais (1 rédaction initiale + 2 corrections) et renvoie le verdict explicite (`VALID`, `INVALID` ou `UNAVAILABLE`) ;',
      'aucune requête générée n’est exécutée automatiquement : l’opérateur relit la requête et le plan dans Argos Explorer et choisit seul de la lancer ;',
      'le panneau de la console propose aussi de pré-remplir les topics Kafka observés pour cadrer la génération.'],
    'Question : « Compter les commandes par statut sur demo.orders ». Essai 1 : l’outil MCP `VALIDATE` signale une colonne inexistante ; le serveur réinjecte l’erreur ; essai 2 : `VALID` ; la requête validée s’affiche prête à copier, sans aucune exécution côté Flink.'),

  ...algo('11.23 La déduplication de session (--delta)',
    'Éviter de renvoyer mot pour mot les mêmes résumés, la même charte et les mêmes compétences à chaque tour d’une conversation longue.',
    'Activée par `kex.agent.harness.delta.enabled={{delta_enabled}}` (jusqu’à {{delta_max_sessions}} sessions en mémoire), `SessionDeltaTracker` conserve pour chaque `(locataire, conversation)` l’empreinte SHA-256 et le numéro de tour de chaque bloc durable déjà transmis. Un bloc inchangé est omis du prompt et remplacé par une référence relisible à la demande via `read_delivered_context` (`ContextDeltaReaderTool`).',
    ['après compaction ou purge de session, `tracker.clear()` efface l’état et force une réinjection intégrale au tour suivant ;',
      'compteurs exposés : `kex.harness.delta.blocks` (`delivered`/`omitted`), `kex.harness.delta.chars.saved`, `kex.harness.delta.clears` ;',
      'drapeau `whoami.features.delta` lu par la console ; aucun gain sur un échange d’un seul tour.'],
    'Dans `BenchLociraImprovementsTest` (6 tours, 4 résumés + 1 compétence invariante + 4 compétences de domaine), la déduplication économise plus de 60 % des caractères de contexte durable et réinjecte 100 % après compaction.'),

  ...algo('11.24 Le façonnage de contexte par palier (CapabilityTier)',
    'Adapter la densité du contexte durable au gabarit du modèle cible sans dégrader la rétrocompatibilité des endpoints existants.',
    'Chaque endpoint de `kex.models` déclare un palier `capabilities.tier` : `SMALL_LOCAL`, `MID` (défaut) ou `FRONTIER`. `LongTermMemoryService` borne le nombre de résumés, de compétences de domaine, la longueur par compétence et le plafond total / charte selon ce palier.',
    ['`SMALL_LOCAL` : 2 résumés, 3 compétences de domaine, 1 500 caractères/compétence, plafond total 8 000 / charte 4 000, `includeNegativeWarnings=false` ;',
      '`MID` et `FRONTIER` : 5 résumés, 5 compétences de domaine, 3 000 caractères/compétence, plafond total 16 000 / charte 8 000, `includeNegativeWarnings=true` ;',
      'exposé dans `GET /api/agent/llm` (`routing.endpoints[].tier`) et affiché dans **Paramètres → Modèle & routage**.'],
    'Sur un même jeu de souvenirs (`BenchLociraImprovementsTest`), le contexte produit pour `SMALL_LOCAL` est strictement plus court que celui de `MID` (`smallCtx.length() < midCtx.length()`), ce qui réduit le pré-remplissage CPU.'),

  ...figure('f8', 'Économie de contexte par déduplication --delta et plafonds CapabilityTier'),

  ...algo('11.25 Le rappel hybride à 5 canaux par RRF pondéré',
    'Retrouver les incidents clos pertinents même quand la requête emploie des synonymes ou vise un service voisin dans la topologie.',
    '`QueryIntentRouter` classe l’intention (`< 1 ms`, sans LLM) et pondère jusqu’à 5 canaux : **`LEXICAL`** (alerte & mots), **`VECTOR`** *(optionnel)*, **`TOPOLOGY`** (`TopologyGraph`, BFS 1–2 sauts), **`TEMPORAL`** (décroissance selon l’âge) et **`GUARDRAIL`** (bonus runbook validé). `HybridRecallFusion` combine ensuite les rangs par *Reciprocal Rank Fusion* pondérée (`K = 60`, convergence `α = 0,25` ; propagation `β = 0,15` prête mais appelée avec `List.of()` aujourd’hui).',
    ['si aucun `EmbeddingModel` n’est configuré (ou en cas d’erreur), le système se replie gracieusement sur les 4 canaux déterministes sans erreur ;',
      'la console affiche la provenance de chaque rapprochement en puces inline (`même alerte`, `voisin topologique`, `proximité vectorielle`, `runbook validé`).'],
    'Dans `BenchLociraImprovementsTest` (embeddings déterministes à 4 axes conceptuels sur requêtes à synonymes), la fusion avec canal `VECTOR` atteint `Recall@1 = 1.0` et `MRR = 1.0` là où le lexical pur échoue.'),

  ...figure('f10', 'Rappel hybride RRF à 5 canaux et dégradation gracieuse sans EmbeddingModel'),

  ...algo('11.26 La consolidation mémoire gouvernée en 4 passes',
    'Assainir la mémoire opérationnelle et repérer les incidents récurrents sans jamais réécrire ni supprimer silencieusement le savoir de l’équipe.',
    '`MemoryConsolidationService` exécute à la demande (`GET /api/agent/skills/consolidation`) quatre passes déterministes en lecture seule : **quasi-doublons de compétences**, **ancres d’outils périmées**, **grappes d’incidents récurrents** et **conflits de faits bi-temporels**.',
    ['matérialiser une grappe (`materializeRunbookDraft`) crée uniquement un brouillon **`PENDING`** soumis à revue humaine ;',
      'compteurs exposés : `kex.memory.consolidation.runs`, `kex.memory.consolidation.proposals{kind}`, `kex.memory.consolidation.drafts` ;',
      'actions guidées dans le panneau **Consolidation mémoire** et badge de suivi dans **Gouvernance**.'],
    'Trois incidents clos partagent la même alerte `consumer-lag-critical` sur deux investigations distinctes : la consolidation signale une grappe `incident_cluster` et propose de créer un brouillon de runbook `PENDING`, sans activer aucune règle seul.'),
];

const s11 = [
  H1('12. Les gains apportés'),
  P('Pour rester rigoureux, le tableau ci-dessous distingue explicitement ce qui est **garanti par construction**, ce qui est **mesuré par banc déterministe** et ce qui reste **à mesurer sur modèle réel**. Aucun pourcentage de gain global en production n’est inventé.'),
  ...table(['Gain', 'D’où il vient et niveau de preuve'], [
    ['**Surveillance continue sans fatigue**', 'Cycle planifié à cadence adaptative *(garanti par construction)*.'],
    ['**Moins de fausses alertes**', 'Anomalie sans mesure d’outil écartée ; état illisible = UNKNOWN *(garanti par construction)*.'],
    ['**Diagnostic plus rapide**', 'Synthèse multi-outils en langage clair *(qualitatif ; dépend des outils et du modèle)*.'],
    ['**Actions sûres et traçables**', 'Autonomie N0–N3, plancher de confiance, validation humaine, vérification, audit chaîné PostgreSQL *(garanti par construction)*.'],
    ['**Coût et volume de contexte maîtrisés**', 'Budget réservé avant appel, compaction, sélection d’outils, `ToolReadCache` *(garanti par construction)* ; `--delta` économise **> 60 %** sur 6 tours et `SMALL_LOCAL < MID` *(mesurés par `BenchLociraImprovementsTest`)* ; gain financier global *à mesurer en Shadow Mode A*.'],
    ['**Robustesse & reprise**', 'Démarrage sans MCP, disjoncteurs isolés, tâches durables reprenables *(garanti par construction)*.'],
    ['**Mémoire fidèle et assainie**', 'Masquage `url_query_secret`, bi-temporel (`superseded_at`, `?asOf=`), consolidation 4 passes `PENDING` *(garanti par construction)* ; rappel hybride RRF 5 canaux `Recall@1 = 1.0` / `MRR = 1.0` *(mesuré sur jeu synthétique `BenchLociraImprovementsTest` ; qualité réelle à mesurer avec vos embeddings)*.'],
    ['**Savoir capitalisé sous contrôle**', 'Compétences, `ProbeContract`, porte SIM à 5 invariants (`PromotionGate`) et journal `docs/harness-sim.json` *(garanti par construction ; porte consultative)*.'],
    ['**Chiffres qui se vérifient**', 'Contrôle des nombres absents des outils *(garanti par construction ; faux positifs à suivre en réel)*.'],
    ['**Ouverture & multi-modèle**', 'MCP, A2A v1.0.1, routage par profil avec Canary & Shadow Mode A, assistant Flink SQL à validation bornée *(garanti par construction ; pertinence comparée à mesurer en Shadow Mode A)*.'],
    ['**Passage à l’échelle**', 'Profil `shared-memory` : état, verrous et budgets partagés *(garanti par construction)*.'],
  ], [30, 70]),
  ...retenir('Le gain principal n’est pas l’automatisation pour elle-même, mais une **automatisation dont on peut se fier aux affirmations** : chaque état est mesuré, chaque action est autorisée, vérifiée et tracée, et chaque métrique citée indique sa nature exacte.'),
];

const s12 = [
  H1('13. Les contraintes et les limites'),
  P('Un usage avisé de l’agent exige d’en connaître les limites. Elles sont listées ici sans fard.'),
  H2('13.1 Contraintes de fonctionnement'),
  ...table(['Contrainte', 'Conséquence pratique'], [
    ['**Un fournisseur de modèle est nécessaire**', 'Sans clé (ou modèle local), l’agent est en état DEGRADED : ni conversation ni cycle.'],
    ['**Coût et latence du modèle**', 'Chaque question et chaque cycle consomment des jetons et prennent quelques secondes à quelques dizaines de secondes.'],
    ['**Explorer est en lecture seule**', 'Avec le seul serveur par défaut, l’agent observe et recommande, mais n’agit pas. Agir demande un serveur MCP capable de le faire.'],
    ['**Multi-instance = PostgreSQL**', 'Sans le profil `shared-memory`, une seule instance doit tourner.'],
    ['**La qualité dépend des outils**', 'L’agent ne voit que ce que ses outils mesurent. Un indicateur absent des outils est invisible.'],
    ['**Vérification à configurer**', 'Sans vérificateur lié à une capacité, une action reste EXECUTED_UNVERIFIED.'],
  ], [32, 68]),
  H2('13.2 Limites inhérentes aux modèles de langage'),
  ...bullets([
    '**Non-déterminisme** : la même question peut recevoir deux formulations différentes. Les garde-fous (preuves, plancher, validation) encadrent ce qui compte, pas le style.',
    '**Erreur possible** : un modèle peut mal interpréter une mesure. C’est pourquoi les actions à effet réel restent, en général, supervisées.',
    '**Injection** : un texte malveillant dans un résultat d’outil pourrait tenter de détourner le modèle. Il est balisé comme non fiable, les outils d’écriture sont cachés au modèle, et les arguments qu’il rédige passent par un humain ; le risque est réduit, pas nul.',
    '**Résumés imparfaits** : la compaction peut perdre une nuance ; le résumé est marqué non vérifié.',
  ]),
  H2('13.3 Limites connues de l’implémentation'),
  ...bullets([
    'Seules les connexions MCP classiques sont suivies pour isoler le disjoncteur par serveur, pas les connexions « modern » de Spring AI, que ce projet ne configure pas.',
    'La sélection d’outils est **lexicale** : elle ne comprend pas les synonymes au-delà d’une courte liste.',
    'La **déduplication `--delta`** vit en mémoire locale de l’instance (perdue au redémarrage) et ne réduit rien sur un échange à tour unique.',
    'L’**extracteur de conflits bi-temporels** (`OperationalBeliefExtractor`) est heuristique : une contradiction en prose libre sans motif reconnu reste visible en deux entrées distinctes jusqu’à revue humaine.',
    'Le **canal `VECTOR`** du rappel hybride RRF exige un `EmbeddingModel` ; sans lui, l’agent se replie sur les 4 canaux déterministes (alerte, labels, lexical, topologie).',
    'La **porte SIM à 5 invariants** (`PromotionGate` / `SkillPromotionDiagnostics`) est strictement **consultative** : elle n’approuve ni ne bloque seule une compétence en production.',
    'Les **cartes interactives Teams** ne peuvent pas déclencher d’action sans un Bot Framework enregistré : l’approbation depuis Teams n’est pas disponible, contrairement à Slack.',
    'Les **prévisions** sont des estimations : elles annoncent un risque, elles ne confirment pas un incident.',
    'Les **compétences** sont plafonnées ({{skills_domain}} de domaine, {{skills_invariant}} invariantes) : celles au-delà ne s’appliquent pas, et la curation le signale.',
    'Le **contrôle des chiffres** ne dit rien d’un nombre de moins de trois chiffres, et signale à tort un calcul du modèle. Son taux de faux positifs sur de vraies conversations n’a pas été mesuré : il vaut d’être observé quelques jours avant d’en faire plus qu’une note.',
    'La **chaîne d’audit** détecte une modification, pas la suppression des dernières lignes, sauf à relever ailleurs l’empreinte de tête. Elle n’existe que sous PostgreSQL.',
    'L’**import de compétences** suit la convention de publication de l’Explorer (ressources MCP). Il ne prend pas en charge les extensions « skills » natives du protocole, que l’Explorer ne négocie pas non plus.',
    'Le **serveur A2A v1.0.1** ne publie pas de notifications push sortantes (`capabilities.pushNotifications=false`) afin d’éviter tout vecteur SSRF de retour non signé.',
  ]),
  H2('13.4 Point d’attention sur les modèles locaux sur CPU'),
  P('Exécuter un modèle local quantifié sur CPU (par exemple `gemma-4-e4b-it` derrière `llama-server`) garantit qu’aucune donnée ne quitte la machine, mais impose deux réglages pratiques pour garder des temps de réponse exploitables :'),
  ...bullets([
    'déclarer `capabilities.tier: SMALL_LOCAL` sur l’endpoint local et activer la **sélection d’outils** (`kex.agent.tools.selection-enabled=true`, par exemple 8 outils max) afin de réduire le pré-remplissage initial (~2 800 jetons au lieu de ~8 000 avec 21 schémas MCP) ;',
    'côté `llama-server` avec Gemma 4, désactiver la réflexion dans le gabarit de chat via `--chat-template-kwargs {"enable_thinking":false}` plutôt que `--reasoning-budget 0` seul, qui coupe la réflexion mais laisse une phrase de raisonnement interne dans le texte final ;',
    'adapter les trois délais emboîtés (`spring.ai.openai.timeout`, `kex.agent.request-timeout`, `spring.mvc.async.request-timeout`) et couper les réessais (`spring.ai.openai.max-retries=0`) ;',
    'en sortie structurée avec outils, Argos Supervisor n’impose plus la contrainte native `json_schema` ni le préambule exclusif « Réponds uniquement par un objet JSON… » tant que des outils MCP sont exposés (`JsonSchemaOutputConverter`), et propose `kex.agent.supervision.two-phase-reasoning=true` pour séparer collecte MCP (`DIAGNOSTIC`) et synthèse JSON (`REASONING`) lorsque le modèle peine à faire les deux dans le même tour.',
  ]),
  ...attention('Une fonctionnalité désactivée n’est pas une panne. Une route conditionnée par une propriété répond 404 quand la propriété est fausse ; la console le sait par `whoami` et n’affiche pas d’erreur.'),
];

const s13 = [
  H1('14. Mettre en route'),
  H2('14.1 Démarrage rapide'),
  ...steps([
    'Fournir une clé de modèle (par exemple `ANTHROPIC_API_KEY`) et une clé d’API pour l’agent (`kex.agent.api-key`).',
    'Lancer l’agent : `./mvnw spring-boot:run`, ou l’image Docker ; il écoute sur le port 8081.',
    'Ouvrir la console dans un navigateur, saisir la clé d’API : la page « Premiers pas » liste ce qui reste à configurer.',
    'Joindre un serveur MCP (Argos Explorer par défaut) depuis « Flux & intégrations ».',
    'Déclarer au moins un processus à surveiller, puis lancer un premier cycle.',
    'Suivre le résultat dans « Incidents & anomalies » et trancher les actions proposées dans « Décisions & approbations », où chacune porte son niveau de risque.',
  ]),
  H2('14.2 Les réglages qui comptent le plus'),
  ...table(['Propriété', 'Défaut', 'Effet'], [
    ['`spring.ai.model.chat`', '—', 'Choix du fournisseur de modèle (anthropic, openai…).'],
    ['`kex.agent.supervision.confidence-threshold`', '{{confidence}}', 'Plancher de confiance des actions automatiques.'],
    ['`kex.agent.supervision.actions.<CAPACITÉ>.risk`', 'non déclaré', 'Niveau N0–N3 de l’action : N2 attend toujours un humain, N3 est bloquée.'],
    ['`kex.agent.supervision.approval-timeout`', '{{approval_timeout_short}}', 'Délai avant expiration d’une décision en attente.'],
    ['`kex.agent.supervision.schedule.enabled`', 'false', 'Cycle planifié (avec `shared-memory` ou instance unique déclarée).'],
    ['`kex.agent.supervision.schedule.interval`', '{{schedule_interval_short}}', 'Battement du planificateur.'],
    ['`kex.agent.supervision.analysis-parallelism`', '{{analysis_parallelism}}', 'Nombre maximal de processus analysés en parallèle dans un cycle.'],
    ['`kex.agent.supervision.two-phase-reasoning`', '{{two_phase_reasoning}}', 'Séparer collecte MCP (`DIAGNOSTIC`) et synthèse JSON (`REASONING`).'],
    ['`kex.models.enabled`', 'false', 'Routeur multi-modèle par profil de tâche, Canary et Shadow Mode A.'],
    ['`kex.agent.token-budget.daily-limit`', '{{daily_limit}}', 'Plafond journalier de jetons (0 = aucun).'],
    ['`kex.agent.rate-limit.requests-per-minute`', '{{rate}}', 'Débit par clé API (réserve de {{burst}}).'],
    ['`kex.agent.tools.selection-enabled`', 'false', 'Sélection lexicale d’outils ({{tools_selected}} au plus) — recommandé sur LLM local CPU.'],
    ['`kex.agent.tasks.enabled`', 'false', 'Tâches durables.'],
    ['`kex.agent.knowledge.enabled`', 'false', 'Base de connaissance.'],
    ['`kex.agent.harness.compaction.enabled`', 'false', 'Compaction du contexte.'],
    ['`kex.agent.harness.delta.enabled`', '{{delta_enabled}}', 'Déduplication `--delta` du contexte durable (`max-sessions`: {{delta_max_sessions}}).'],
    ['`kex.agent.harness.completion-gate.enabled`', 'false', 'Verrou borné pré-clôture (1 relance max par défaut).'],
    ['`kex.agent.harness.budget-reminder.enabled`', 'false', 'Rappel unique de budget à 80 % de `maxToolCalls`.'],
    ['`kex.mcp.server.enabled`', 'false', 'Exposer Argos Supervisor comme serveur MCP.'],
    ['`kex.a2a.server.enabled`', 'false', 'Exposer Argos Supervisor comme serveur A2A v1.0.1 en lecture seule.'],
    ['`kex.a2a.client.max-depth`', '{{a2a_max_depth}}', 'Profondeur maximale d’une chaîne de délégation A2A.'],
  ], [46, 14, 40]),
  H2('14.3 Pour aller plus loin'),
  ...bullets([
    '`docs/GUIDE-COMPLET-AGENT.md` : synthèse pédagogique et rigoureuse de toutes les caractéristiques, de leur usage et de leurs preuves de performance.',
    '`docs/ARCHITECTURE-LOGICIELLE.md` : la référence technique, paquet par paquet.',
    '`docs/ARCHITECTURE.md` : le journal des décisions et leurs raisons.',
    '`docs/CARTE-OUTILS.md` : carte visuelle des outils, parcours gouverné et exemples métier.',
    '`docs/CONFIGURATION.md` : toutes les propriétés.',
    '`docs/MODEL-ROUTING-ROADMAP.md` : routage multi-modèle (`kex.models`), Canary, Shadow Mode A et passerelle P4.',
    '`docs/AGENT-EVALUATIONS.md` : suites d’évaluation, seuils `p50`/`p95` et banc local.',
    '`docs/A2A-ROADMAP.md` : architecture, matrice de conformité et feuilles de route A2A v1.0.1.',
    '`docs/HARNESS-CONTEXT.md` et `docs/harness-sim.json` : contexte long, `--delta`, `CapabilityTier`, garde-fous et journal d’évolution SIM.',
    '`docs/CONNAISSANCE.md` : base documentaire, bi-temporel, rappel hybride RRF et consolidation gouvernée.',
    '`docs/OBSERVABILITE.md` : métriques Prometheus (LLM, MCP, A2A, harnais, mémoire) et traces.',
    '`docs/PIEGES.md` : les défauts réellement rencontrés, classés par domaine.',
  ]),
];

// ── Document ──────────────────────────────────────────────────────────

const all = [...s1, ...s2, ...s3, ...s4, ...s5, ...s6, ...s7, ...s8, ...s9, ...s10a2a, ...s10, ...s11, ...s12, ...s13];

const heading = (size, color, before, after) => ({ run: { font: FONT, size, bold: true, color }, paragraph: { spacing: { before, after }, keepNext: true, keepLines: true } });

const doc = new Document({
  creator: 'Argos Supervisor', title: 'Comprendre l’agent — guide pédagogique', language: 'fr-FR',
  styles: {
    default: { document: { run: { font: FONT, size: 22, color: INK } } },
    paragraphStyles: [
      { id: 'Heading1', name: 'Heading 1', basedOn: 'Normal', next: 'Normal', quickFormat: true, ...heading(36, INK, 0, 240) },
      { id: 'Heading2', name: 'Heading 2', basedOn: 'Normal', next: 'Normal', quickFormat: true, ...heading(28, ACCENT, 320, 120) },
      { id: 'Heading3', name: 'Heading 3', basedOn: 'Normal', next: 'Normal', quickFormat: true, ...heading(24, INK, 220, 80) },
    ],
  },
  numbering: {
    config: [
      { reference: 'puces', levels: [
        { level: 0, format: LevelFormat.BULLET, text: '•', alignment: AlignmentType.LEFT, style: { paragraph: { indent: { left: 500, hanging: 260 } } } },
        { level: 1, format: LevelFormat.BULLET, text: '–', alignment: AlignmentType.LEFT, style: { paragraph: { indent: { left: 900, hanging: 260 } } } },
      ] },
      ...numberingRefs.map((reference) => ({ reference, levels: [
        { level: 0, format: LevelFormat.DECIMAL, text: '%1.', alignment: AlignmentType.LEFT, style: { paragraph: { indent: { left: 500, hanging: 320 } } } },
      ] })),
    ],
  },
  sections: [{
    properties: { page: { size: { width: 11906, height: 16838 }, margin: { top: 1134, bottom: 1134, left: 1134, right: 1134 } }, titlePage: true },
    headers: { default: new Header({ children: [new Paragraph({ alignment: AlignmentType.RIGHT, children: [new TextRun({ text: 'Argos Supervisor — Guide pédagogique', size: 17, color: MUTED })] })] }) },
    footers: { default: new Footer({ children: [new Paragraph({ alignment: AlignmentType.CENTER, children: [new TextRun({ children: ['Page ', PageNumber.CURRENT, ' / ', PageNumber.TOTAL_PAGES], size: 17, color: MUTED })] })] }) },
    children: [...cover, ...all],
  }],
});

Packer.toBuffer(doc).then((buf) => { fs.writeFileSync(OUT, buf); console.log('écrit', OUT); });
