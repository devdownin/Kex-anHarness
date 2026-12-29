// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Espaces plateforme : connexions MCP/Kafka, connaissance et santé système. Elle existe pour que le tableau de
// bord métier n'en soit pas saturé — les signaux bruts sont au second niveau, jamais au premier.

import {
  $, ago, api, busy, circuitLabel, circuitStateTag, confirmAction, definition, el, empty, exampleFromSchema, freshnessTag,
  dismissDrawer, openDrawer, params, registerDrawer, render, report, schemaErrors, setDrawerParam, setParams, stamp, stateTag, toast,
} from './core.js';
import * as a2a from './a2a.js';
import * as kafka from './kafka.js';
import * as knowledge from './knowledge.js';
import * as memory from './memory.js';
import * as operationalMemory from './operational-memory.js';
import * as summaries from './summaries.js';
import { redact } from './user-results.js';
// UX MCP transversale (point d'entrée, wizard, fraîcheur et garde-fous d'exécution). Le garde-fou
// d'abord : il enveloppe `replaceWith` avant que les enrichissements ne s'en servent.
import './mcp-ux-guard.js';
import './mcp-ux.js';
import { serviceAvailability, expectedResult, discoveryFailure, discoveryState, exampleArguments, parameterRows, servicePrompt, toolEffects, outageText } from './mcp-services.js';

// Cache du dernier relevé : la recherche filtre dessus plutôt que de refaire un appel réseau par
// caractère saisi — l'endpoint n'a pas de paramètre de recherche et n'a pas à en gagner un pour ça.
let lastServers = [];
let lastServersAt = null;
let lastMetrics = [];
let runtimeServers = new Map();
let editingConnection = null;
let rotatingConnection = null;
let installTarget = null;
let catalogInstallTarget = null;

// Miroir du libellé français porté par McpTrustCriterion côté serveur (voir sa javadoc) : le JSON
// ne rend que le nom de la constante, comme les autres énumérations d'état de cette console —
// c'est stateTag/LABELS, dans core.js, qui pose déjà cette même règle pour AgentState et consorts.
const CRITERIA_LABELS = {
  OFFICIAL_PUBLISHER: 'Éditeur officiel / identité vérifiée',
  VERIFIABLE_PROVENANCE: 'Provenance source → build vérifiable',
  ARTIFACT_SIGNATURE: "Signature / attestation de l'artefact",
  SBOM_AVAILABLE: 'SBOM disponible',
  DEPENDENCY_CVE_SCAN: 'Analyse CVE / dépendances',
  ACTIVELY_MAINTAINED: 'Projet activement maintenu',
  MINIMAL_PERMISSIONS: 'Permissions minimales',
  DOCUMENTED_TOOLS: 'Outils et effets de bord documentés',
  CONTAINER_ISOLATION: 'Isolation / conteneur disponible',
  ADOPTION_REPUTATION: 'Réputation / adoption',
};

const CRITERION_STATE_LABELS = { MET: 'Validé', NOT_MET: 'Non validé', UNKNOWN: 'Non mesuré' };

export async function servers() {
  // Un panneau d'invocation ouvert porte un résultat en train d'être lu — celui du sondage de fond
  // comme celui d'un clic sur Rafraîchir : le reconstruire depuis zéro le perdrait sans qu'aucune
  // donnée nouvelle ne le justifie. Il reprend au prochain appel une fois le panneau refermé.
  if ($('#servers').querySelector('.invoke')) return;
  await render($('#servers'), async () => {
    const [connected, metrics, runtime, storage] = await Promise.all([
      api('/api/agent/mcp/servers'),
      // Un serveur MCP jamais appelé n'a simplement pas encore de métrique : ce n'est pas une panne.
      api('/api/agent/mcp/metrics').catch(() => []),
      api('/api/agent/mcp/runtime-servers').catch(() => []),
      api('/api/agent/mcp/storage').catch(() => null),
    ]);
    runtimeServers = new Map(runtime.map((server) => [server.connection, server]));
    const seen = new Set(connected.map((server) => server.connection));
    lastServers = connected.concat(runtime.filter((server) => !seen.has(server.connection)).map((server) => ({
      connection: server.connection, initialized: false, tools: [], disabled: !server.enabled,
    })));
    lastMetrics = metrics;
    lastServersAt = new Date().toISOString();
    renderStorageStatus(storage);
    renderMcpCockpit();
    return lastServers;
  }, renderServers);
}

function connectionState(server) {
  const managed = runtimeServers.get(server.connection);
  if (managed && !managed.enabled) return { state: 'UNKNOWN', label: 'Désactivée' };
  if (server.circuitBreakerState === 'OPEN' || server.circuitBreakerState === 'FORCED_OPEN') {
    return { state: 'ERROR', label: 'Indisponible' };
  }
  if (server.outage) return { state: 'ERROR', label: 'Indisponible' };
  if (!server.initialized || server.circuitBreakerState === 'HALF_OPEN') {
    return { state: 'WARNING', label: server.initialized ? 'Dégradée' : 'Non initialisée' };
  }
  return { state: 'OK', label: 'Opérationnelle' };
}

function connectionMetrics(connection) {
  const metrics = lastMetrics.filter((item) => item.connection === connection);
  return {
    calls: metrics.reduce((sum, item) => sum + Number(item.callCount || 0), 0),
    p95: metrics.map((item) => item.p95DurationMs ?? item.p95LatencyMs).filter((value) => value != null)
      .reduce((max, value) => Math.max(max, Number(value)), 0),
    last: metrics.map((item) => item.lastCallAt || item.lastActivityAt).filter(Boolean)
      .sort().at(-1) || null,
  };
}

function renderMcpCockpit() {
  const host = $('#mcp-connection-cockpit');
  if (!host) return;
  // Sans connexion, la liste en dessous porte le seul état vide : deux encadrés empilés disaient la
  // même chose, chacun avec son bouton, sous un « Ajouter un serveur » qui faisait déjà le geste.
  if (!lastServers.length) {
    host.replaceChildren();
    return;
  }
  const states = lastServers.map((server) => connectionState(server));
  const ok = states.filter((item) => item.state === 'OK').length;
  const degraded = states.filter((item) => item.state !== 'OK').length;
  const summary = el('div', 'mcp-cockpit-summary');
  summary.append(el('strong', null, `${lastServers.length} connexion${lastServers.length > 1 ? 's' : ''}`),
    stateTag(ok === lastServers.length ? 'OK' : 'WARNING', `${ok} OK`));
  if (degraded) summary.append(stateTag('WARNING', `${degraded} à vérifier`));
  if (lastServersAt) summary.append(freshnessTag(lastServersAt, 'Relevé', 45_000));

  const table = el('table', 'grid mcp-cockpit-table');
  const head = el('thead'); const row = el('tr');
  ['Connexion', 'État', 'Sessions', 'Appels', 'p95', 'Dernière activité', ''].forEach((label) => row.append(el('th', null, label)));
  head.append(row); table.append(head);
  const body = el('tbody');
  lastServers.forEach((server) => {
    const line = el('tr');
    const state = connectionState(server);
    const metrics = connectionMetrics(server.connection);
    line.append(el('td', 'strong', server.connection), el('td', null));
    line.cells[1].append(stateTag(state.state, state.label));
    line.append(el('td', 'muted', '—'));
    line.append(el('td', 'mono', String(metrics.calls)));
    line.append(el('td', 'mono', metrics.p95 ? `${Math.round(metrics.p95)} ms` : '—'));
    const activity = el('td', 'muted', metrics.last ? (ago(metrics.last) || stamp(metrics.last)) : '—');
    line.append(activity);
    const action = el('td'); const details = el('button', 'ghost compact', 'Détails');
    details.type = 'button'; details.addEventListener('click', () => openServerDrawer(server));
    action.append(details); line.append(action); body.append(line);
  });
  table.append(body);
  const scroll = el('div', 'scroll-x'); scroll.append(table);
  host.replaceChildren(summary, scroll);
}

function renderServers(list) {
  const query = (params().get('q') || '').trim().toLowerCase();
  const filtered = query ? list.filter((server) => matchesQuery(server, query)) : list;
  // Rien à chercher tant qu'aucun serveur n'existe ; une recherche en cours reste visible pour être effacée.
  const search = $('#tools-search');
  if (search) search.hidden = !list.length && !query;
  if (!filtered.length) {
    if (query) return empty('Aucun serveur ni outil ne correspond à la recherche.');
    const guide = empty('Aucun serveur MCP connecté.',
      'Sans outil, l’agent ne peut qu’observer ce qu’on lui raconte : un serveur MCP lui donne de quoi lire et agir.',
      { label: 'Ajouter un serveur', onClick: () => openEditor() });
    guide.classList.add('empty-guide');
    return guide;
  }
  const wrap = el('div', 'stack');
  if (lastServersAt) wrap.append(freshnessTag(lastServersAt, 'Connexions vérifiées', 45_000));
  const grid = el('div', 'servers-grid');
  filtered.forEach((server) => grid.append(card(server)));
  wrap.append(grid);
  return wrap;
}

function matchesQuery(server, query) {
  if (server.connection.toLowerCase().includes(query)) return true;
  if (server.serverName?.toLowerCase().includes(query)) return true;
  return (server.tools || []).some((tool) => tool.name.toLowerCase().includes(query));
}

function metricFor(connection, tool) {
  return lastMetrics.find((candidate) => candidate.connection === connection && candidate.tool === tool);
}

function card(server) {
  const node = el('article', 'server');
  const managed = runtimeServers.get(server.connection);
  if (managed && !managed.enabled) node.classList.add('disabled');
  const head = el('header');
  // Le serveur s'adresse par clé de connexion : le nom qu'il annonce n'existe qu'après le handshake.
  head.append(el('h3', null, server.connection));
  // Une panne dont la cause est connue n'est pas un état inconnu : la fiche la dit au lieu de « Jamais joint ».
  const outage = managed && !managed.enabled ? '' : outageText(server);
  head.append(stateTag(managed && !managed.enabled ? 'UNKNOWN' : (outage ? 'ERROR' : (server.initialized ? 'OK' : 'UNKNOWN')),
    managed && !managed.enabled ? 'Désactivé' : (outage ? 'Indisponible' : (server.initialized ? 'Connecté' : 'Jamais joint'))));
  // Propre à cette connexion pour l'appel direct ; le chemin piloté par le modèle reste sur un
  // disjoncteur partagé entre serveurs, voir McpServerInfo.circuitBreakerState.
  if (server.circuitBreakerState) {
    head.append(circuitStateTag(server.circuitBreakerState, `Appels directs : ${circuitLabel(server.circuitBreakerState)}`));
  }
  node.append(head);

  const meta = [server.serverName, server.version, server.protocolVersion].filter(Boolean).join(' · ');
  if (outage) node.append(el('p', 'mcp-outage', outage));
  if (meta || !outage) node.append(el('p', 'muted', meta || 'Aucun handshake abouti pour l’instant'));

  if (managed) {
    const flags = el('div', 'server-flags');
    flags.append(el('span', 'badge', managed.transport));
    if (managed.protocol === 'MODERN') flags.append(el('span', 'badge', 'MCP 2026-07-28'));
    if (managed.hasBearerToken) flags.append(el('span', 'badge', 'Bearer chiffré'));
    if (managed.allowedTools?.length) flags.append(el('span', 'badge', `${managed.allowedTools.length} permission(s)`));
    const mappings = Object.keys(managed.capabilityMappings || {}).length;
    if (mappings) flags.append(el('span', 'badge', `${mappings} capacité(s)`));
    node.append(flags);
  } else {
    const flags = el('div', 'server-flags');
    flags.append(el('span', 'badge', 'Déclarée dans la configuration'));
    node.append(flags);
  }

  const tools = server.tools || [];
  if (tools.length) {
    const list = el('ul', 'tool-list');
    tools.forEach((tool) => {
      const item = el('li');
      const button = el('button');
      button.type = 'button';
      button.append(el('span', 'name', tool.name));
      if (tool.description) button.append(el('span', 'desc', tool.description));
      const metric = metricFor(server.connection, tool.name);
      if (metric) {
        const label = metric.averageDurationMs == null
          ? `${metric.callCount} appel(s)`
          : `${metric.callCount} appel(s) · ${Math.round(metric.averageDurationMs)} ms en moyenne`;
        button.append(el('span', 'muted', label));
      }
      button.addEventListener('click', () => invoke(null, server.connection, tool));
      item.append(button);
      list.append(item);
    });
    node.append(list);
  } else {
    node.append(empty('Aucun outil exposé.'));
  }

  const actions = el('div', 'server-actions');
  const details = el('button', 'ghost', 'Détails');
  details.type = 'button';
  details.setAttribute('aria-label', `Détails du serveur ${server.connection}`);
  details.addEventListener('click', () => openServerDrawer(server));
  actions.append(details);
  const resources = el('button', 'ghost', 'Ressources');
  resources.type = 'button';
  resources.disabled = Boolean(managed && !managed.enabled);
  // Répété une fois par serveur : sans libellé, un lecteur d'écran n'entend qu'« Ressources ».
  resources.setAttribute('aria-label', `Ressources de ${server.connection}`);
  resources.addEventListener('click', () => listResources(node, server.connection));
  actions.append(resources);
  // Lire et diagnostiquer valent pour toute connexion ; seules celles de la console s'y modifient.
  const refresh = el('button', 'ghost', 'Actualiser les outils');
  refresh.type = 'button';
  refresh.addEventListener('click', () => busy(refresh, async () => {
    try {
      const diagnostics = await api(`/api/agent/mcp/servers/${encodeURIComponent(server.connection)}/refresh`,
        { method: 'POST' });
      showDiagnostics(node, diagnostics);
      toast(`Catalogue « ${server.connection} » rafraîchi.`);
      await servers();
    } catch (error) { report(error); }
  }));
  const diagnostic = el('button', 'ghost', 'Diagnostic');
  diagnostic.type = 'button';
  diagnostic.addEventListener('click', async () => {
    try {
      showDiagnostics(node, await api(`/api/agent/mcp/servers/${encodeURIComponent(server.connection)}/diagnostics`));
    } catch (error) { report(error); }
  });
  actions.append(refresh, diagnostic);
  if (managed) {
    const toggle = el('button', 'ghost', managed.enabled ? 'Désactiver' : 'Activer');
    toggle.type = 'button';
    toggle.addEventListener('click', () => busy(toggle, async () => {
      try {
        await api(`/api/agent/mcp/servers/${encodeURIComponent(server.connection)}/enabled?enabled=${!managed.enabled}`,
          { method: 'POST' });
        toast(`Serveur MCP « ${server.connection} » ${managed.enabled ? 'désactivé' : 'activé'}.`);
        await servers();
      } catch (error) { report(error); }
    }));
    const edit = el('button', 'ghost', 'Modifier');
    edit.type = 'button';
    edit.addEventListener('click', () => openEditor(managed));
    const rotate = el('button', 'ghost', 'Secret');
    rotate.type = 'button';
    rotate.addEventListener('click', () => openSecretRotation(server.connection));
    actions.append(toggle, edit, rotate);
    const remove = el('button', 'ghost danger', 'Retirer');
    remove.type = 'button';
    remove.setAttribute('aria-label', `Retirer le serveur ${server.connection}`);
    remove.addEventListener('click', async () => {
      const confirmed = await confirmAction({
        title: 'Retirer ce serveur MCP ?',
        accept: 'Retirer le serveur',
        lines: [['Connexion', server.connection], ['Effet', 'Ses outils ne seront plus disponibles pour l’agent.']],
      });
      if (!confirmed) return;
      try {
        await api(`/api/agent/mcp/servers/${encodeURIComponent(server.connection)}`, { method: 'DELETE' });
        toast(`Serveur MCP « ${server.connection} » retiré.`);
        await servers();
      } catch (error) { report(error); }
    });
    actions.append(remove);
  }
  node.append(actions);
  if (supportsMcpSkills(server)) node.append(mcpSkillsSection(server, managed));
  return node;
}


function isKafkaExplorer(server) {
  const identity = `${server.connection || ''} ${server.serverName || ''}`.toLowerCase();
  return identity.includes('kafka') || (server.tools || []).some((tool) => tool.name?.startsWith('kex_'));
}

function isMyArchitec(server) {
  const identity = `${server.connection || ''} ${server.serverName || ''}`.toLowerCase();
  return identity.includes('myarchitec')
    || (server.tools || []).some((tool) => tool.name === 'bootstrap_audit' || tool.name === 'discover_topology');
}

function supportsMcpSkills(server) {
  return isKafkaExplorer(server)
    || isMyArchitec(server)
    || (server.resources || []).some((item) => item.uri === 'kex://skills');
}

function mcpSkillsLabels(server) {
  if (isKafkaExplorer(server)) {
    return {
      heading: 'Compétences Argos Explorer',
      importAll: 'Proposer toutes les compétences Kafka',
      chip: 'Kafka',
    };
  }
  if (isMyArchitec(server)) {
    return {
      heading: 'Compétences Argos Architect',
      importAll: 'Proposer toutes les compétences Argos Architect',
      chip: 'Argos Architect',
    };
  }
  return {
    heading: 'Compétences Agent Skills (MCP)',
    importAll: 'Proposer toutes les compétences',
    chip: 'Skill',
  };
}

function mcpSkillsSection(server, managed) {
  const labels = mcpSkillsLabels(server);
  const section = el('section', 'mcp-kafka-skills stack');
  section.append(el('h4', null, labels.heading));
  section.append(el('p', 'hint', 'Skills versionnés publiés par le serveur MCP. Leur lecture ne les active pas : Argos Supervisor vérifie l’empreinte SHA-256 de chacune, puis la soumet à la revue humaine.'));
  const discover = el('button', 'ghost', 'Découvrir les compétences');
  discover.type = 'button';
  discover.disabled = Boolean(managed && !managed.enabled) || !server.initialized;
  const status = el('p', 'hint');
  status.setAttribute('role', 'status');
  const list = el('div', 'stack');
  discover.addEventListener('click', () => busy(discover, async () => {
    discover.disabled = true;
    status.textContent = 'Lecture du catalogue kex://skills…';
    list.replaceChildren();
    try {
      const base = `/api/agent/mcp/servers/${encodeURIComponent(server.connection)}`;
      const resources = await api(`${base}/resources`);
      const catalogueResource = (resources || []).find((item) => item.uri === 'kex://skills');
      if (!catalogueResource) {
        status.textContent = 'Ce serveur ne publie pas de catalogue Agent Skills (kex://skills).';
        return;
      }
      const contents = await api(`${base}/resource?uri=${encodeURIComponent(catalogueResource.uri)}`);
      const textContent = (contents || []).find((item) => typeof item.text === 'string')?.text;
      if (!textContent) throw new Error('Le serveur n’a retourné aucun manifeste texte.');
      const entries = JSON.parse(textContent);
      if (!Array.isArray(entries)) throw new Error('Le manifeste kex://skills n’est pas une liste valide.');
      if (!entries.length) {
        status.textContent = 'Le catalogue est valide mais ne contient aucune compétence.';
        return;
      }
      status.textContent = `${entries.length} compétence(s) publiées. Choisissez celles à examiner ou à proposer à Kex.`;
      entries.forEach((entry) => list.append(mcpSkillEntry(base, server.connection, entry, labels.chip)));
      list.prepend(importAllButton(server.connection, list, labels.importAll));
    } catch (error) {
      status.textContent = `Découverte impossible : ${error.message}`;
      report(error);
    } finally {
      discover.disabled = Boolean(managed && !managed.enabled) || !server.initialized;
    }
  }));
  section.append(discover, status, list);
  return section;
}

const IMPORT_OUTCOMES = {
  PROPOSED: 'Proposée : en attente de revue',
  KNOWN: 'Déjà en revue ou approuvée',
  JUDGED: 'Déjà écartée par un humain',
  SKIPPED: 'Écartée',
  REFUSED: 'Refusée',
};

function importOutcomeLabel(outcome) {
  if (!outcome) return 'Aucune réponse pour cette compétence.';
  return `${IMPORT_OUTCOMES[outcome.status] || outcome.status} · ${outcome.detail || ''}`.replace(/ · $/, '');
}

// Toutes les compétences du catalogue en une fois : chacune garde son constat, et rien n'agit avant
// l'approbation d'un humain dans la file de revue.
function importAllButton(connection, list, label = 'Proposer toutes les compétences') {
  const button = el('button', 'primary', label);
  button.type = 'button';
  const summary = el('p', 'hint');
  summary.setAttribute('role', 'status');
  button.addEventListener('click', () => busy(button, async () => {
    try {
      const imported = await api(`/api/agent/skills/import/${encodeURIComponent(connection)}`, { method: 'POST' });
      const outcomes = imported?.outcomes || [];
      outcomes.forEach((outcome) => {
        const card = [...list.querySelectorAll('[data-skill-name]')].find((node) => node.dataset.skillName === outcome.name);
        const status = card?.querySelector('[data-skill-status]');
        if (status) status.textContent = importOutcomeLabel(outcome);
      });
      const proposed = outcomes.filter((outcome) => outcome.status === 'PROPOSED').length;
      summary.textContent = `${proposed} proposée(s) sur ${outcomes.length} ; la revue se fait dans Compétences.`;
      if (proposed) toast(`${proposed} compétence(s) proposée(s) à la revue Kex.`);
    } catch (error) {
      report(error);
    }
  }));
  const host = el('div', 'stack');
  host.append(button, summary);
  return host;
}

function mcpSkillEntry(base, connection, entry, chipLabel = 'Skill') {
  const frontmatter = entry.frontmatter || {};
  const name = frontmatter.name || 'Compétence sans nom';
  const description = frontmatter.description || 'Description non fournie.';
  const manifestFile = entry.resources?.find((file) => file.uri && file.digest);
  const card = el('article', 'mcp-skill-entry stack');
  card.dataset.skillName = name;
  const head = el('div', 'row-between');
  head.append(el('strong', null, name), el('span', 'chip', name.startsWith('kafkaexplorer-') ? 'Engineering' : chipLabel));
  card.append(head, el('p', 'hint', description));
  if (!manifestFile) {
    card.append(el('p', 'state error', 'Manifeste incomplet : URI ou empreinte SHA-256 absente.'));
    return card;
  }
  card.append(definition('Ressource', el('code', null, manifestFile.uri)),
    definition('SHA-256 publié', el('code', null, manifestFile.digest)),
    definition('Taille annoncée', el('span', null, `${manifestFile.size ?? '—'} octets`)));
  const preview = el('details', 'advanced');
  preview.append(el('summary', null, 'Prévisualiser le SKILL.md'));
  const content = el('pre', 'dump', 'Le contenu sera chargé à la demande. Argos Supervisor vérifie son empreinte au moment de la proposition.');
  preview.append(content);
  const actions = el('div', 'row');
  const load = el('button', 'ghost', 'Lire le SKILL.md');
  load.type = 'button';
  const propose = el('button', 'primary', 'Proposer à Argos Supervisor');
  propose.type = 'button';
  propose.disabled = name.startsWith('kafkaexplorer-');
  load.addEventListener('click', () => busy(load, async () => {
    content.textContent = 'Chargement…';
    try {
      const result = await api(`${base}/resource?uri=${encodeURIComponent(manifestFile.uri)}`);
      const markdown = (result || []).find((item) => typeof item.text === 'string')?.text;
      if (typeof markdown !== 'string') throw new Error('Le serveur n’a pas renvoyé le SKILL.md en texte.');
      content.textContent = markdown;
      preview.open = true;
    } catch (error) {
      content.textContent = `Lecture impossible : ${error.message}`;
      report(error);
    }
  }));
  // L'empreinte se vérifie côté serveur, sur les octets qu'il a lui-même reçus : la vérification du
  // navigateur n'était qu'une affirmation postée avec le texte, et Web Crypto manque hors HTTPS.
  // busy() rend le bouton à la fin : le verrou d'une compétence déjà traitée se pose après lui.
  let settled = false;
  propose.addEventListener('click', () => busy(propose, async () => {
    try {
      const imported = await api(`/api/agent/skills/import/${encodeURIComponent(connection)}?name=${encodeURIComponent(name)}`,
        { method: 'POST' });
      const outcome = (imported?.outcomes || []).find((item) => item.name === name);
      statusSkill.textContent = importOutcomeLabel(outcome);
      settled = Boolean(outcome && outcome.status !== 'REFUSED');
      if (outcome?.status === 'PROPOSED') toast(`Compétence « ${name} » proposée à la revue Kex.`);
    } catch (error) {
      report(error);
    }
  }).then(() => { if (settled) propose.disabled = true; }));
  const statusSkill = el('p', 'hint');
  statusSkill.dataset.skillStatus = '';
  actions.append(load, propose);
  card.append(preview, actions, statusSkill);
  return card;
}


function platformContextActions(title, context, auditQuery) {
  const actions = el('div', 'context-actions context-actions-standard');
  const ask = el('button', 'primary', 'Interroger l’agent');
  ask.type = 'button';
  ask.addEventListener('click', () => {
    dispatchEvent(new CustomEvent('kex:context-chat', { detail: {
      contextId: `mcp:${auditQuery || title}`, title, context,
    } }));
  });
  const audit = el('button', 'ghost', 'Voir l’audit');
  audit.type = 'button';
  audit.addEventListener('click', () => {
    location.hash = `#/audit?q=${encodeURIComponent(auditQuery || title)}`;
  });
  const copy = el('button', 'ghost', 'Copier le lien');
  copy.type = 'button';
  copy.addEventListener('click', async () => {
    try { await navigator.clipboard.writeText(location.href); toast('Lien copié'); }
    catch { toast('Copie indisponible dans ce navigateur', 'error'); }
  });
  actions.append(ask, audit, copy);
  return actions;
}

function openToolDrawer(server, tool) {
  setDrawerParam('mcp', server.connection);
  const metric = metricFor(server.connection, tool.name);
  const context = [
    `Connexion MCP : ${server.connection}`,
    `Outil : ${tool.name}`,
    `Description : ${tool.description || '—'}`,
    `Appels : ${metric?.callCount ?? 0}`,
    `Latence moyenne : ${metric?.averageDurationMs == null ? '—' : `${Math.round(metric.averageDurationMs)} ms`}`,
  ].join('\n');
  const body = el('div', 'stack');
  body.append(platformContextActions(`Outil MCP · ${tool.name}`, context, tool.name));
  body.append(
    definition('Connexion', el('span', null, server.connection)),
    definition('Outil', el('code', null, tool.name)),
    definition('Description', el('span', null, tool.description || '—')),
    definition('Appels', el('span', null, String(metric?.callCount ?? 0))),
    definition('Latence moyenne', el('span', null,
      metric?.averageDurationMs == null ? '—' : `${Math.round(metric.averageDurationMs)} ms`)),
  );
  body.append(serviceDetails(server, tool));
  openDrawer(`Outil MCP · ${tool.name}`, body);
}

function serviceDetails(server, tool) {
  const managed = runtimeServers.get(server.connection);
  const card = el('article', 'mcp-service-card stack');
  card.append(el('h4', null, tool.name), definition('Objectif',
    el('span', null, tool.description || 'Objectif non fourni par le serveur.')));
  const availability = serviceAvailability(server, managed);
  card.append(definition('Disponibilité', stateTag(availability.state, availability.label)), el('p', 'hint', availability.detail));
  if (server.retrievedAt) card.append(definition('Informations récupérées le', el('span', null, stamp(server.retrievedAt))));

  const permissions = el('div', 'stack');
  permissions.append(el('p', null, 'Service autorisé par les filtres Argos Supervisor.'),
    el('p', 'muted', managed && !managed.enabled
      ? 'Connexion désactivée : ce service est indisponible pour l’agent.'
      : 'Connexion active : les règles Argos Supervisor restent appliquées lors de l’exécution.'));
  if (managed?.allowedTools?.length) permissions.append(el('p', 'muted',
    `Accès limité à ${managed.allowedTools.length} service(s) dans la configuration.`));
  card.append(definition('Permissions', permissions));
  const effects = el('ul');
  toolEffects(tool).forEach(label => effects.append(el('li', null, label)));
  card.append(definition('Effets de bord', effects), el('p', 'hint',
    'Les déclarations du serveur ne remplacent pas les règles de permission et de validation Argos Supervisor.'));
  card.append(el('h5', null, 'Paramètres'));
  const rows = parameterRows(tool.inputSchema);
  if (rows.length) {
    const table = el('table', 'grid'); const head = el('tr');
    ['Paramètre', 'Obligation', 'Type', 'Description'].forEach(label => head.append(el('th', null, label)));
    const thead = el('thead'); thead.append(head); table.append(thead);
    const tbody = el('tbody');
    rows.forEach(row => {
      const line = el('tr');
      line.append(el('td', 'mono', row.name), el('td', null, row.required ? 'Requis' : 'Facultatif'),
        el('td', null, row.type), el('td', null, row.description + (row.choices ? ` · Valeurs : ${row.choices}` : '')));
      tbody.append(line);
    });
    table.append(tbody); const scroll = el('div', 'scroll-x'); scroll.append(table); card.append(scroll);
  } else card.append(el('p', 'muted', 'Aucun paramètre simple décrit. Consultez le contrat pour les contraintes éventuelles.'));
  card.append(el('h5', null, 'Exemple de paramètres à adapter'),
    el('pre', 'dump', JSON.stringify(redact(exampleArguments(tool.inputSchema)), null, 2)));

  card.append(el('h5', null, 'Exemple d’appel MCP — à adapter, non exécuté'), el('pre', 'dump', JSON.stringify(redact({ name: tool.name, arguments: exampleArguments(tool.inputSchema) }), null, 2)));
  const expected = expectedResult(tool); const outcome = el('section', 'mcp-expected-result stack');
  outcome.append(el('h5', null, 'Résultat attendu'), el('p', null, expected.description));
  if (expected.fields.length) {
    const list = el('ul'); expected.fields.forEach(field => list.append(el('li', null, `${field.name} · ${field.type} · ${field.required ? 'Requis' : 'Facultatif'} · ${field.description}`))); outcome.append(list);
  }
  if (expected.declared) outcome.append(el('p', 'hint', 'Exemple de structure proposé à partir du contrat, à adapter. Ce n’est pas un résultat observé.'), el('pre', 'dump', JSON.stringify(redact(expected.example), null, 2)));
  card.append(outcome);
  const contract = el('details', 'advanced');
  contract.append(el('summary', null, 'Contrat complet fourni par le serveur'),
    el('pre', 'dump', JSON.stringify(redact({ inputSchema: tool.inputSchema || {}, outputSchema: tool.outputSchema ?? null }), null, 2)));
  card.append(contract);
  const use = el('button', 'primary', 'Utiliser ce service'); use.type = 'button';
  use.addEventListener('click', () => {
    dismissDrawer();
    location.hash = `#/chat?serviceDraft=1&draft=${encodeURIComponent(servicePrompt(server, tool))}`;
  });
  card.append(use, el('p', 'hint', 'Prépare un prompt à relire et compléter dans le chat. Aucun appel n’est lancé.'));
  return card;
}

function openServerDrawer(server, updateUrl = true, inspected = false, refresh = false) {
  const managed = runtimeServers.get(server.connection);
  if (updateUrl) setDrawerParam('mcp', server.connection);
  const state = managed && !managed.enabled ? 'UNKNOWN' : (server.initialized ? 'OK' : 'UNKNOWN');
  const body = el('div', 'stack');
  const discovery = el('div', 'mcp-discovery-state');
  const phase = inspected ? 'ready' : 'loading';
  const status = discoveryState(server, phase);
  discovery.append(stateTag(status.state, status.label));
  body.append(discovery);
  if (server.retrievedAt) {
    const retrieved = el('time', null, stamp(server.retrievedAt)); retrieved.dateTime = server.retrievedAt;
    body.append(definition('Catalogue récupéré le', retrieved));
  }
  if (server.refreshError) body.append(el('p', 'hint', server.refreshError));
  const outage = managed && !managed.enabled ? '' : outageText(server);
  if (outage) {
    body.append(el('p', 'mcp-outage', outage));
    if (server.outage.since) body.append(definition('En panne depuis', el('span', null, stamp(server.outage.since))));
  }
  const update = el('button', 'ghost', 'Actualiser le catalogue'); update.type = 'button';
  update.dataset.catalogRefresh = '';
  update.disabled = !inspected;
  update.addEventListener('click', () => openServerDrawer(server, false, false, true));
  body.append(update);
  const context = [
    `Connexion MCP : ${server.connection}`,
    `Serveur : ${server.serverName || 'Non annoncé'}`,
    `Version : ${server.version || '—'}`,
    `Protocole : ${server.protocolVersion || '—'}`,
    `Transport : ${managed?.transport || '—'}`,
    `Outils : ${server.tools?.length || 0}`,
  ].join('\n');
  body.append(platformContextActions(`Serveur MCP · ${server.connection}`, context, server.connection));
  body.append(
    definition('État', stateTag(state,
      managed && !managed.enabled ? 'Connexion désactivée' : (managed?.enabled ? 'Connexion activée' : (server.initialized ? 'Connexion active' : 'Connexion non établie')))),
    definition('Connexion', el('code', 'technical-id', server.connection)),
    definition('Serveur', el('span', null, server.serverName || 'Non annoncé')),
    definition('Version', el('span', null, server.version || '—')),
    definition('Protocole', el('span', null, server.protocolVersion || '—')),
    definition('Transport', el('span', null, managed?.transport || '—')),
    definition('Outils', el('span', null, String(server.tools?.length || 0))),
  );
  if (server.circuitBreakerState) {
    body.append(definition('Appels directs', circuitStateTag(server.circuitBreakerState)));
  }

  const tools = server.tools || [];
  body.append(el('h3', 'drawer-sub', 'Outils exposés'));
  if (!tools.length) {
    // Une connexion en panne n'a rien pu déclarer : dire « aucun outil exposé » accuserait le serveur.
    const placeholder = outage && inspected
      ? empty('Outils inconnus', 'La liste se remplira dès que la connexion sera rétablie.')
      : empty(!inspected ? 'Récupération des services…'
      : server.reportedToolCount > 0 ? 'Aucun outil autorisé' : 'Aucun outil exposé',
      !inspected ? 'Chargement des services du serveur…'
        : server.reportedToolCount > 0 ? 'Les permissions Argos Supervisor excluent les services déclarés par ce serveur.'
          : 'Ce serveur ne déclare aucun service dans son catalogue d’outils.');
    placeholder.dataset.mcpPreviewPlaceholder = '';
    body.append(placeholder);
  } else {
    const list = el('div', 'drawer-tool-list');
    tools.forEach((tool) => {
      list.append(serviceDetails(server, tool));
    });
    body.append(list);
  }
  if (inspected || server.retrievedAt) {
    appendCatalogSection(body, 'Ressources', server.resources, server.supportedCapabilities?.includes('resources'), 'resources');
    appendCatalogSection(body, 'Modèles de ressources', server.resourceTemplates, server.supportedCapabilities?.includes('resources'), 'templates');
    appendCatalogSection(body, 'Prompts du serveur', server.prompts, server.supportedCapabilities?.includes('prompts'), 'prompts', server.connection);
  }

  const actions = el('div', 'row-end');
  const diagnostic = el('button', 'ghost', 'Diagnostic');
  diagnostic.type = 'button';
  diagnostic.addEventListener('click', async () => {
    try {
      const diagnostics = await api(`/api/agent/mcp/servers/${encodeURIComponent(server.connection)}/diagnostics`);
      const panel = el('div', 'stack');
      panel.append(el('p', 'muted',
        `${diagnostics.connected ? 'Connecté' : 'Hors ligne'} · ${diagnostics.toolCount} outil(s)`));
      if (server.outage) panel.append(el('p', 'mcp-outage', outageText(server)));
      if (diagnostics.toolDiff) panel.append(renderToolDiff(diagnostics.toolDiff));
      openDrawer(`Diagnostic · ${server.connection}`, panel);
    } catch (error) { report(error); }
  });
  if (managed) {
    const edit = el('button', 'ghost', 'Modifier');
    edit.type = 'button';
    edit.addEventListener('click', () => openEditor(managed));
    actions.append(edit);
  } else {
    body.append(el('p', 'hint',
      'Connexion déclarée dans la configuration de l’agent : son adresse, son jeton et ses permissions se modifient là.'));
  }
  actions.append(diagnostic);
  body.append(actions);
  openDrawer(`Serveur MCP · ${server.connection}`, body);
  // La liste ne contient aucun client actif pour les connexions installées désactivées.
  // Inspecter à la sélection, sans les activer ni contacter tous les serveurs au sondage.
  if (!inspected) {
    api(`/api/agent/mcp/servers/${encodeURIComponent(server.connection)}/preview${refresh ? '?refresh=true' : ''}`)
      .then((details) => {
        if (body.isConnected && !$('#drawer').hidden) openServerDrawer(details, false, true);
      })
      .catch(error => {
        if (!body.isConnected || $('#drawer').hidden) return;
        body.querySelector('[data-mcp-preview-placeholder]')?.remove();
        const failed = discoveryState(server, 'error');
        discovery.replaceChildren(stateTag(failed.state, failed.label));
        body.querySelector('[data-catalog-refresh]')?.removeAttribute('disabled');
        const issue = discoveryFailure(error.status);
        body.append(empty(issue.title, issue.detail, issue.retry ? { label: 'Réessayer', onClick: () => openServerDrawer(server, false, false, true) } : undefined));
      });
  }
}

// Un prompt rendu est un texte, pas une exécution : il se relit, se copie, et part dans le chat comme
// toute demande — chaque outil qu'il cite reste soumis à la politique des outils.
function promptRenderer(connection, prompt) {
  const form = el('form', 'stack');
  const inputs = (prompt.arguments || []).map((arg) => {
    const input = el('input');
    input.name = arg.name;
    input.required = Boolean(arg.required);
    input.placeholder = arg.description || arg.name;
    input.setAttribute('aria-label', arg.name);
    form.append(input);
    return input;
  });
  const render = el('button', 'ghost', 'Rendre le prompt');
  render.type = 'submit';
  const output = el('pre', 'dump');
  output.hidden = true;
  const copy = el('button', 'ghost', 'Copier');
  copy.type = 'button';
  copy.hidden = true;
  copy.addEventListener('click', async () => {
    try { await navigator.clipboard.writeText(output.textContent); toast('Prompt copié'); } catch (error) { report(error); }
  });
  form.addEventListener('submit', (event) => {
    event.preventDefault();
    busy(render, async () => {
      try {
        const body = Object.fromEntries(inputs.filter((input) => input.value.trim()).map((input) => [input.name, input.value.trim()]));
        const rendering = await api(`/api/agent/mcp/servers/${encodeURIComponent(connection)}/prompts/${encodeURIComponent(prompt.name)}`,
          { method: 'POST', body });
        output.textContent = (rendering.messages || []).map((message) => message.text).join('\n\n');
        output.hidden = false;
        copy.hidden = false;
      } catch (error) {
        report(error);
      }
    });
  });
  form.append(render, output, copy);
  return form;
}

function appendCatalogSection(body, title, rows = [], supported = false, kind, connection) {
  const section = el('section', 'stack mcp-catalog-section'); section.dataset.catalogKind = kind;
  section.append(el('h3', 'drawer-sub', `${title} · ${rows.length}`));
  if (!supported) section.append(el('p', 'muted', 'Cette capacité n’est pas proposée par le serveur.'));
  else if (!rows.length) section.append(el('p', 'muted', 'Aucune entrée exposée dans cette catégorie.'));
  else rows.forEach(item => {
    const card = el('article', 'mcp-service-card stack');
    card.append(el('h4', null, item.name || item.uri || item.uriTemplate),
      el('p', null, item.description || 'Description non fournie par le serveur.'));
    if (item.uri || item.uriTemplate) card.append(definition(kind === 'templates' ? 'Modèle d’URI' : 'URI',
      el('code', null, item.uri || item.uriTemplate)));
    if (item.mimeType) card.append(definition('Type de contenu', el('span', null, item.mimeType)));
    if (item.size != null) card.append(definition('Taille annoncée', el('span', null, `${item.size} octet(s)`)));
    if (kind === 'prompts') {
      const args = el('ul');
      (item.arguments || []).forEach(arg => args.append(el('li', null,
        `${arg.name} · ${arg.required ? 'Requis' : 'Facultatif'} · ${arg.description || 'Description non fournie'}`)));
      card.append(el('h5', null, 'Arguments du prompt'),
        item.arguments?.length ? args : el('p', 'muted', 'Aucun argument déclaré.'));
      if (connection) card.append(promptRenderer(connection, item));
    }
    section.append(card);
  });
  section.append(el('p', 'hint', kind === 'prompts'
    ? 'Rendre un prompt n’exécute rien : le serveur renvoie des consignes, à relire avant de les envoyer au chat.'
    : 'Métadonnées uniquement ; aucun contenu de ressource n’est lu.'));
  body.append(section);
}


function renderStorageStatus(storage) {
  const host = $('#mcp-storage-status');
  if (!storage) {
    host.textContent = 'État du stockage indisponible.';
    return;
  }
  host.textContent = storage.encryptedPersistence
    ? `Persistance chiffrée active · ${storage.configuredServers} serveur(s) administré(s)`
    : 'Mode mémoire : définissez KEX_MCP_STORAGE_KEY pour conserver les serveurs et secrets après redémarrage.';
}

/**
 * Deux points d'accès distants choisis par l'équipe, pas un relevé tiers : contrairement à
 * discover() ci-dessous, cette liste est statique côté serveur (McpRecommendedCatalog.ENTRIES) et
 * se charge donc avec le reste de la vue, sans bouton dédié ni appel réseau externe à chaque passage.
 */
export async function catalog() {
  await render($('#mcp-catalog'), () => api('/api/agent/mcp/catalog'), renderCatalog);
}

function renderCatalog(entries) {
  if (!entries.length) return empty('Aucune entrée dans le catalogue recommandé.');
  const grid = el('div', 'cards');
  entries.forEach((entry) => grid.append(catalogEntryCard(entry)));
  return grid;
}

function catalogEntryCard(entry) {
  const card = el('div', 'card');
  const header = el('header');
  header.append(el('h3', null, entry.name));
  if (entry.requiresToken) header.append(el('span', 'badge', 'Jeton requis'));
  card.append(header);
  if (entry.description) card.append(el('p', null, entry.description));
  card.append(el('p', 'muted', `${entry.url}${entry.endpoint}`));
  card.append(el('p', 'hint', `${entry.allowedTools.length} outil(s) autorisé(s)`));
  if (entry.documentation) {
    const link = el('a', null, 'Documentation');
    link.href = entry.documentation;
    link.target = '_blank';
    link.rel = 'noopener';
    card.append(link);
  }
  const actions = el('div', 'card-actions');
  const install = el('button', 'ghost', 'Installer');
  install.type = 'button';
  install.setAttribute('aria-label', `Installer ${entry.name}`);
  install.addEventListener('click', () => openInstallCatalogDialog(entry));
  actions.append(install);
  card.append(actions);
  return card;
}

function openInstallCatalogDialog(entry) {
  catalogInstallTarget = entry.id;
  $('#install-catalog-label').textContent =
    `${entry.name} — la connexion est créée désactivée, à activer ensuite dans « Connexions MCP » `
      + 'une fois vérifiée.';
  $('#install-catalog-form').reset();
  $('#install-catalog-connection').value = entry.id;
  // Refusé côté serveur dans les deux sens : un jeton manquant sur une entrée qui l'exige, ou un
  // jeton fourni sur une entrée publique qui n'en accepte aucun (McpRecommendedCatalog.install).
  $('#install-catalog-token-field').hidden = !entry.requiresToken;
  $('#install-catalog-token').required = entry.requiresToken;
  $('#install-catalog').showModal();
  $('#install-catalog-connection').focus();
}

/**
 * Interrogée à la demande, jamais au sondage de fond : chaque appel contacte un service tiers
 * (Docker Hub ou le registre officiel MCP) — voir le hint du panneau dans index.html.
 */
export async function discover() {
  await render($('#mcp-discovery'), () => api('/api/agent/mcp/catalog/discover'), renderDiscovery);
}

function renderDiscovery(sources) {
  if (!sources.length) return empty('Aucune source de découverte configurée.');
  const container = el('div', 'stack');
  sources.forEach((source) => container.append(sourceSection(source)));
  return container;
}

function sourceSection(source) {
  const section = el('div');
  section.append(el('h3', null, source.label));
  if (!source.enabled) {
    section.append(empty(`${source.label} est désactivée.`,
      'kex.mcp.catalog.sources.* reste éteint par défaut, comme chaque extension réseau de l’agent.'));
    return section;
  }
  if (source.error) {
    section.append(empty(`${source.label} est injoignable.`, source.error));
    return section;
  }
  if (!source.candidates.length) {
    section.append(empty('Aucun candidat renvoyé par cette source.'));
    return section;
  }
  const grid = el('div', 'cards');
  source.candidates.forEach((entry) => grid.append(candidateCard(source.sourceId, entry)));
  section.append(grid);
  return section;
}

function candidateCard(sourceId, entry) {
  const { candidate, score } = entry;
  const card = el('div', 'card');
  if (!score.eligible) card.dataset.state = 'ERROR';
  const header = el('header');
  header.append(el('h3', null, candidate.title || candidate.name));
  header.append(el('span', 'time', `${score.total}/100`));
  card.append(header);
  if (candidate.description) card.append(el('p', null, candidate.description));
  if (!score.eligible) {
    card.append(el('p', 'hint danger', `Disqualifié : ${score.disqualifiers.join(' ; ')}`));
  }
  const details = document.createElement('details');
  const summary = document.createElement('summary');
  summary.textContent = 'Détail de la note';
  details.append(summary);
  const list = el('ul');
  score.criteria.forEach((result) => list.append(el('li', null,
    `${CRITERIA_LABELS[result.criterion] || result.criterion} — `
      + `${CRITERION_STATE_LABELS[result.state] || result.state} (${result.awardedPoints} pt) : ${result.reason}`)));
  details.append(list);
  card.append(details);
  const actions = el('div', 'card-actions');
  const install = el('button', 'ghost', 'Installer');
  install.type = 'button';
  install.setAttribute('aria-label', `Installer ${candidate.title || candidate.name}`);
  install.disabled = !score.eligible;
  if (!score.eligible) install.title = 'Candidat disqualifié : voir le détail de la note ci-dessus.';
  install.addEventListener('click', () => openInstallDialog(sourceId, candidate));
  actions.append(install);
  card.append(actions);
  return card;
}

function openInstallDialog(sourceId, candidate) {
  installTarget = { sourceId, candidateId: candidate.id };
  $('#install-discovered-label').textContent =
    `${candidate.title || candidate.name} (${sourceId}) — la connexion est créée désactivée, `
      + "à activer ensuite dans « Connexions MCP » une fois vérifiée.";
  $('#install-discovered-form').reset();
  $('#install-discovered-connection').value = candidate.name.replace(/[^a-zA-Z0-9._-]/g, '-').slice(0, 64);
  $('#install-discovered').showModal();
  $('#install-discovered-connection').focus();
}

function showDiagnostics(host, diagnostics) {
  host.querySelector('.mcp-diagnostics')?.remove();
  const panel = el('section', 'mcp-diagnostics');
  const head = el('header');
  head.append(el('h4', null, `Diagnostic · ${diagnostics.transport || 'connexion déclarée'}`), closeButton(panel));
  panel.append(head);
  const summary = el('p', 'muted', `${diagnostics.connected ? 'Connecté' : 'Hors ligne'} · ${diagnostics.toolCount} outil(s)`);
  panel.append(summary);
  if (diagnostics.toolDiff) panel.append(renderToolDiff(diagnostics.toolDiff));
  if (diagnostics.conflicts?.length) {
    const title = el('strong', null, 'Conflits détectés');
    const conflicts = el('ul');
    diagnostics.conflicts.forEach((conflict) => conflicts.append(el('li', null, conflict)));
    panel.append(title, conflicts);
  }
  if (diagnostics.healthHistory?.length) {
    const history = el('div');
    diagnostics.healthHistory.slice(0, 8).forEach((sample) => {
      const line = el('div', 'mcp-health-line');
      line.append(stateTag(sample.healthy ? 'OK' : 'ERROR', sample.healthy ? 'OK' : 'Échec'),
        el('time', 'muted', new Date(sample.checkedAt).toLocaleString('fr-FR')),
        el('span', null, `${sample.latencyMillis ?? '—'} ms · ${sample.message}`));
      history.append(line);
    });
    panel.append(el('strong', null, 'Historique de santé'), history);
  }
  host.append(panel);
}

function renderToolDiff(diff) {
  const section = el('section', 'mcp-tool-diff');
  const title = el('div', 'mcp-diff-title');
  title.append(el('strong', null, 'Diff du catalogue'));
  if (diff.comparedAt) title.append(el('time', 'muted', new Date(diff.comparedAt).toLocaleString('fr-FR')));
  section.append(title);
  const hasChanges = (diff.added?.length || 0) + (diff.removed?.length || 0)
    + (diff.schemaChanged?.length || 0) > 0;
  if (!hasChanges) {
    section.append(el('p', 'hint', 'Aucun changement depuis le rafraîchissement précédent.'));
    return section;
  }
  const groups = [
    ['Ajoutés', diff.added || [], 'added'],
    ['Supprimés', diff.removed || [], 'removed'],
    ['Schéma modifié', diff.schemaChanged || [], 'changed'],
  ];
  groups.filter(([, names]) => names.length).forEach(([label, names, kind]) => {
    const row = el('div', `mcp-diff-group ${kind}`);
    row.append(el('span', 'mcp-diff-label', `${label} · ${names.length}`));
    const chips = el('div', 'chips');
    names.forEach((name) => chips.append(el('code', 'chip', name)));
    row.append(chips);
    section.append(row);
  });
  return section;
}

/**
 * Le sondage de fond laisse désormais un panneau ouvert tranquille (voir `servers()`) : sans ce
 * bouton, la seule façon de le refermer serait d'en rouvrir un autre, ce qui suspendrait le
 * rafraîchissement de la grille jusque-là sans le moindre signe visible de pourquoi.
 */
function closeButton(panel) {
  const close = el('button', 'ghost', 'Fermer');
  close.type = 'button';
  close.addEventListener('click', () => panel.remove());
  return close;
}

function invoke(_host, connection, tool, updateUrl = true) {
  if (updateUrl) setDrawerParam('outil', `${connection}::${tool.name}`);
  const panel = el('section', 'invoke drawer-invoke');
  panel.append(el('p', 'muted', `Connexion · ${connection}`));

  // Le schéma vient du serveur, jamais réinterprété : il dit ce que l'outil attend, pas ce qu'on
  // devine en tapant "{}" et en lisant l'erreur qui revient.
  if (tool.inputSchema && Object.keys(tool.inputSchema).length) {
    const schema = document.createElement('details');
    schema.className = 'advanced';
    schema.append(el('summary', null, 'Contrat d’entrée'));
    schema.append(el('pre', 'dump muted schema-hint', JSON.stringify(tool.inputSchema, null, 2)));
    panel.append(schema);
  }

  const argsLabel = el('label', null, 'Arguments JSON');
  const args = el('textarea');
  args.rows = 6;
  args.spellcheck = false;
  const properties = tool.inputSchema?.properties || {};
  args.value = Object.keys(properties).length
    ? JSON.stringify(exampleFromSchema(tool.inputSchema), null, 2)
    : '{}';
  argsLabel.append(args);

  const output = el('pre', 'dump result', 'Aucune invocation exécutée.');
  const run = el('button', 'primary', 'Invoquer');
  run.type = 'button';
  run.addEventListener('click', () => {
    let parsed;
    try {
      parsed = JSON.parse(args.value || '{}');
    } catch {
      output.textContent = 'Arguments JSON invalides.';
      return;
    }
    if (tool.inputSchema) {
      const errors = schemaErrors(parsed, tool.inputSchema, 'arguments');
      if (errors.length) {
        output.textContent = `Arguments invalides :\n- ${errors.join('\n- ')}`;
        return;
      }
    }
    output.textContent = '…';
    busy(run, async () => {
      try {
        const result = await api(
          `/api/agent/mcp/servers/${encodeURIComponent(connection)}/tools/${encodeURIComponent(tool.name)}`,
          { method: 'POST', body: { arguments: parsed } });
        output.textContent = JSON.stringify(result, null, 2);
      } catch (error) {
        output.textContent = error.message;
        report(error);
      }
    });
  });

  const row = el('div', 'row-end');
  row.append(run);
  panel.append(argsLabel, row, el('h3', 'drawer-sub', 'Résultat'), output);
  openDrawer(`Outil MCP · ${tool.name}`, panel);
  args.focus();
}

async function listResources(host, connection) {
  host.querySelector('.invoke')?.remove();
  const panel = el('section', 'invoke');
  const head = el('header');
  head.append(el('h4', null, 'Ressources'), closeButton(panel));
  panel.append(head);
  const output = el('pre', 'dump', '…');
  panel.append(output);
  host.append(panel);
  try {
    const resources = await api(`/api/agent/mcp/servers/${encodeURIComponent(connection)}/resources`);
    if (!resources.length) {
      output.textContent = 'Aucune ressource exposée.';
      return;
    }
    output.textContent = '—';
    const list = el('ul', 'tool-list');
    resources.forEach((resource) => {
      const button = el('button');
      button.type = 'button';
      button.append(el('span', 'name', resource.name || resource.uri));
      button.append(el('span', 'desc', resource.mimeType || resource.uri));
      button.addEventListener('click', async () => {
        output.textContent = '…';
        try {
          const content = await api(`/api/agent/mcp/servers/${encodeURIComponent(connection)}`
            + `/resource?uri=${encodeURIComponent(resource.uri)}`);
          output.textContent = JSON.stringify(content, null, 2);
        } catch (error) {
          output.textContent = error.message;
        }
      });
      const item = el('li');
      item.append(button);
      list.append(item);
    });
    panel.insertBefore(list, output);
  } catch (error) {
    output.textContent = error.message;
  }
}

/**
 * `absentIsZero` : Micrometer ne crée un compteur qu'à son premier incrément. Pour un compteur, un
 * 404 veut donc dire « rien compté depuis le démarrage », un vrai zéro ; toute autre erreur reste
 * une mesure absente, qui n'est jamais zéro.
 */
async function metric(name, { tag, absentIsZero = false } = {}) {
  try {
    const query = tag ? `?tag=${encodeURIComponent(tag)}` : '';
    const body = await api(`/actuator/metrics/${encodeURIComponent(name)}${query}`);
    const measurement = body.measurements?.find((m) => m.statistic === 'VALUE' || m.statistic === 'COUNT');
    return measurement ? measurement.value : null;
  } catch (error) {
    return absentIsZero && error.status === 404 ? 0 : null;
  }
}

function tile(label, value, detail) {
  const node = el('div', 'tile');
  node.append(el('div', 'label', label), el('div', 'value', value));
  if (detail) node.append(el('div', 'hint', detail));
  return node;
}

const HEALTH = {
  UP: ['OK', 'En service'], DOWN: ['ERROR', 'Hors service'],
  OUT_OF_SERVICE: ['ERROR', 'Retiré du service'], UNKNOWN: ['UNKNOWN', 'État inconnu'],
};
const HEALTH_GROUPS = { liveness: 'vivacité', readiness: 'disponibilité' };

export async function health() {
  const tiles = $('#metric-tiles');
  const dump = $('#health-dump');
  const summary = $('#health-summary');
  try {
    const status = await fetch('/actuator/health').then((response) => response.json());
    dump.textContent = JSON.stringify(status, null, 2);
    // `"status": "UP"` en JSON brut demandait de savoir lire un endpoint Actuator ; la phrase dit la
    // même chose, la réponse reste dépliable pour qui la cherche.
    summary.replaceChildren(stateTag(HEALTH[status?.status]?.[0] || 'UNKNOWN', HEALTH[status?.status]?.[1] || `État ${status?.status ?? 'inconnu'}`),
      el('span', 'hint', Array.isArray(status?.groups) && status.groups.length
        ? ` Sondes publiées : ${status.groups.map((group) => HEALTH_GROUPS[group] || group).join(', ')}.` : ''));
  } catch (error) {
    dump.textContent = error.message;
    summary.replaceChildren(stateTag('UNKNOWN', 'Santé illisible'), el('span', 'hint', ` ${error.message}`));
  }

  const [tokens, requests, memory] = await Promise.all([
    // Spring AI incrémente trois compteurs par appel — input, output et total : sans le filtre,
    // l'endpoint les additionne et la tuile affichait le double des jetons réellement consommés.
    metric('gen_ai.client.token.usage', { tag: 'gen_ai.token.type:total', absentIsZero: true }),
    metric('http.server.requests'),
    metric('jvm.memory.used'),
  ]);
  // « — » ne distinguait pas « aucun échange » de « mesure indisponible » : un zéro mesuré s'écrit
  // zéro, une mesure absente se dit absente.
  const format = (value) => (value == null ? 'non mesuré' : Math.round(value).toLocaleString('fr-FR'));
  tiles.replaceChildren(
    tile('Jetons consommés', format(tokens), tokens == null ? null : 'depuis le démarrage'),
    tile('Requêtes HTTP', format(requests)),
    tile('Mémoire JVM', memory == null ? 'non mesuré' : `${Math.round(memory / 1048576)} Mio`),
  );

  try {
    const info = await api('/actuator/info');
    if (info?.build) tiles.append(tile('Version', info.build.version));
  } catch {
    /* /actuator/info exige le jeton : son absence ne casse pas la vue */
  }
  const fresh = $('#system-freshness');
  if (fresh) fresh.replaceChildren(freshnessTag(new Date().toISOString(), 'Mesures vérifiées', 45_000));
}

export async function integrationsView() {
  // Une source de découverte n'est appelée qu'au clic sur son propre bouton : l'ouverture de
  // l'espace Intégrations reste locale et déterministe.
  if (!$('#mcp-discovery').firstChild) {
    $('#mcp-discovery').append(empty('Aucune source interrogée pour l’instant.',
      'Interroger les sources contacte un service tiers : ce n’est jamais automatique.'));
  }
  await Promise.all([servers(), catalog(), kafka.topics(), kafka.flowMapView('#flow-map'),
    kafka.clusterHealthBand('#kafka-cluster'), kafka.sqlPanel(), a2a.agents()]);
}

export async function knowledgeView() {
  operationalMemory.similarPanel();
  await Promise.all([operationalMemory.view(), knowledge.panel(), memory.list(), summaries.list()]);
}

export async function systemView() {
  await Promise.all([health(), a2a.metrics()]);
}

// Conservé pour les appels internes ou signets anciens qui rafraîchissaient l'ancien écran Technique.
export async function view() {
  await Promise.all([integrationsView(), knowledgeView(), systemView()]);
}

/**
 * Un seul bouton pour la vue entière, comme partout ailleurs (Décisions, Audit, Configuration) :
 * cette vue en portait un par panneau, soit trois pour un même geste, au-dessus d'un sondage de
 * fond qui les rafraîchit déjà tous les uns après les autres.
 */
export function wire() {
  registerDrawer('mcp', async (connection) => {
    if (!lastServers.length) await servers();
    const server = lastServers.find((item) => item.connection === connection);
    if (server) openServerDrawer(server, false);
  });
  registerDrawer('outil', async (reference) => {
    if (!lastServers.length) await servers();
    const separator = reference.indexOf('::');
    if (separator < 0) return;
    const connection = reference.slice(0, separator);
    const name = reference.slice(separator + 2);
    const server = lastServers.find((item) => item.connection === connection);
    const tool = server?.tools?.find((item) => item.name === name);
    if (tool) invoke(null, connection, tool, false);
  });

  $('#refresh-tools').addEventListener('click', view);
  $('#tools-search').addEventListener('input', (event) => {
    // L'onglet est posé avec la recherche : sans lui, l'effacer ramènerait aux flux.
    setParams({ q: event.target.value.trim(), onglet: 'mcp' });
    // Filtre sur le relevé déjà en cache : pas d'appel réseau par caractère saisi.
    $('#servers').replaceChildren(renderServers(lastServers));
  });

  const dialog = $('#add-mcp-server');
  $('#open-add-mcp').addEventListener('click', () => openEditor());
  $('#cancel-add-mcp').addEventListener('click', () => dialog.close());
  $('#mcp-transport').addEventListener('change', syncTransportFields);
  $('#mcp-template').addEventListener('change', applyTemplate);
  $('#test-mcp').addEventListener('click', () => testForm());
  $('#add-mcp-form').addEventListener('submit', (event) => {
    event.preventDefault();
    const submit = $('#submit-add-mcp');
    busy(submit, async () => {
      try {
        const body = formRegistration();
        const test = await api('/api/agent/mcp/servers/test', { method: 'POST', body });
        renderTest(test);
        if (!test.success) throw new Error(test.message || 'Le test de connexion a échoué.');
        const endpoint = editingConnection
          ? `/api/agent/mcp/servers/${encodeURIComponent(editingConnection)}`
          : '/api/agent/mcp/servers';
        await api(endpoint, { method: editingConnection ? 'PUT' : 'POST', body });
        const name = $('#mcp-connection').value.trim();
        dialog.close();
        toast(`Serveur MCP « ${name} » ${editingConnection ? 'modifié' : 'ajouté'}.`);
        await servers();
      } catch (error) { report(error); }
    });
  });

  $('#export-mcp').addEventListener('click', async () => {
    try {
      const bundle = await api('/api/agent/mcp/configuration');
      const link = document.createElement('a');
      link.href = URL.createObjectURL(new Blob([JSON.stringify(bundle, null, 2)], { type: 'application/json' }));
      link.download = `kex-mcp-${new Date().toISOString().slice(0, 10)}.json`;
      link.click();
      URL.revokeObjectURL(link.href);
      toast('Configuration MCP exportée sans secrets.');
    } catch (error) { report(error); }
  });
  $('#import-mcp').addEventListener('click', () => $('#mcp-import-file').click());
  $('#mcp-import-file').addEventListener('change', async (event) => {
    const [file] = event.target.files;
    if (!file) return;
    try {
      const bundle = JSON.parse(await file.text());
      await api('/api/agent/mcp/configuration', { method: 'POST', body: bundle });
      toast('Configurations importées désactivées. Renseignez leurs secrets avant activation.');
      await servers();
    } catch (error) { report(error); }
    event.target.value = '';
  });

  const rotate = $('#rotate-mcp-secret');
  $('#cancel-rotate-mcp').addEventListener('click', () => rotate.close());
  $('#rotate-mcp-form').addEventListener('submit', (event) => {
    event.preventDefault();
    const submit = $('#submit-rotate-mcp');
    busy(submit, async () => {
      try {
        await api(`/api/agent/mcp/servers/${encodeURIComponent(rotatingConnection)}/secret`, {
          method: 'PATCH', body: { bearerToken: $('#rotate-mcp-token').value },
        });
        rotate.close();
        toast(`Secret de « ${rotatingConnection} » remplacé après test.`);
        await servers();
      } catch (error) { report(error); }
    });
  });

  const installCatalog = $('#install-catalog');
  $('#cancel-install-catalog').addEventListener('click', () => installCatalog.close());
  $('#install-catalog-form').addEventListener('submit', (event) => {
    event.preventDefault();
    const submit = $('#submit-install-catalog');
    busy(submit, async () => {
      try {
        const connection = $('#install-catalog-connection').value.trim();
        const bearerToken = $('#install-catalog-token-field').hidden
          ? undefined : ($('#install-catalog-token').value || undefined);
        await api(`/api/agent/mcp/catalog/${encodeURIComponent(catalogInstallTarget)}/install`,
          { method: 'POST', body: { connection, bearerToken } });
        installCatalog.close();
        toast(`Serveur MCP « ${connection} » installé depuis le catalogue, désactivé.`);
        await servers();
      } catch (error) { report(error); }
    });
  });

  $('#discover-mcp').addEventListener('click', () => busy($('#discover-mcp'), discover));

  const install = $('#install-discovered');
  $('#cancel-install-discovered').addEventListener('click', () => install.close());
  $('#install-discovered-form').addEventListener('submit', (event) => {
    event.preventDefault();
    const submit = $('#submit-install-discovered');
    busy(submit, async () => {
      try {
        const { sourceId, candidateId } = installTarget;
        const connection = $('#install-discovered-connection').value.trim();
        const bearerToken = $('#install-discovered-token').value || undefined;
        await api(`/api/agent/mcp/catalog/discover/${encodeURIComponent(sourceId)}/`
          + `${encodeURIComponent(candidateId)}/install`, { method: 'POST', body: { connection, bearerToken } });
        install.close();
        toast(`Serveur MCP « ${connection} » installé depuis ${sourceId}, désactivé.`);
        await servers();
      } catch (error) { report(error); }
    });
  });
}

function parseObject(id, label) {
  try {
    const value = JSON.parse($(id).value || '{}');
    if (!value || Array.isArray(value) || typeof value !== 'object') throw new Error();
    return value;
  } catch {
    throw new Error(`${label} doit être un objet JSON.`);
  }
}

function formRegistration() {
  const transport = $('#mcp-transport').value;
  return {
    connection: $('#mcp-connection').value.trim(),
    transport,
    url: transport === 'HTTP' ? $('#mcp-url').value.trim() : null,
    endpoint: transport === 'HTTP' ? ($('#mcp-endpoint').value.trim() || '/mcp') : null,
    bearerToken: $('#mcp-token').value || null,
    protocol: transport === 'HTTP' ? $('#mcp-protocol').value : 'LEGACY',
    headers: transport === 'HTTP' ? parseObject('#mcp-headers', 'Les en-têtes') : {},
    command: transport === 'STDIO' ? $('#mcp-command').value.trim() : null,
    args: transport === 'STDIO' ? $('#mcp-args').value.split('\n').map((value) => value.trim()).filter(Boolean) : [],
    environment: transport === 'STDIO' ? parseObject('#mcp-environment', 'L’environnement') : {},
    enabled: $('#mcp-enabled').checked,
    allowedTools: $('#mcp-allowed-tools').value.split(',').map((value) => value.trim()).filter(Boolean),
    capabilityMappings: parseObject('#mcp-capabilities', 'Les capacités'),
  };
}

function syncTransportFields() {
  const http = $('#mcp-transport').value === 'HTTP';
  $('#mcp-http-fields').hidden = !http;
  $('#mcp-stdio-fields').hidden = http;
  $('#mcp-url').required = http;
  $('#mcp-command').required = !http;
}

function applyTemplate() {
  const template = $('#mcp-template').value;
  const presets = {
    github: { transport: 'HTTP', connection: 'github', url: 'https://api.githubcopilot.com', endpoint: '/mcp' },
    filesystem: { transport: 'STDIO', connection: 'filesystem', command: 'npx', args: '-y\n@modelcontextprotocol/server-filesystem\n/data' },
    postgres: { transport: 'STDIO', connection: 'postgres', command: 'npx', args: '-y\n@modelcontextprotocol/server-postgres', environment: '{\n  "DATABASE_URL": "postgresql://…"\n}' },
  };
  const preset = presets[template];
  if (!preset) return;
  $('#mcp-transport').value = preset.transport;
  $('#mcp-connection').value = preset.connection;
  $('#mcp-url').value = preset.url || '';
  $('#mcp-endpoint').value = preset.endpoint || '/mcp';
  $('#mcp-command').value = preset.command || '';
  $('#mcp-args').value = preset.args || '';
  $('#mcp-environment').value = preset.environment || '{}';
  syncTransportFields();
}

function openEditor(server = null) {
  editingConnection = server?.connection || null;
  const form = $('#add-mcp-form');
  form.reset();
  $('#mcp-endpoint').value = '/mcp';
  $('#mcp-headers').value = '{}';
  $('#mcp-environment').value = '{}';
  $('#mcp-capabilities').value = '{}';
  $('#mcp-enabled').checked = true;
  $('#mcp-test-status').className = 'state unknown';
  $('#mcp-test-status').textContent = 'Non testé';
  $('#mcp-test-result').textContent = 'Renseignez la connexion puis lancez le test.';
  $('#mcp-dialog-title').textContent = server ? `Modifier ${server.connection}` : 'Ajouter un serveur MCP';
  $('#submit-add-mcp').textContent = server ? 'Enregistrer' : 'Ajouter';
  $('#mcp-connection').readOnly = Boolean(server);
  if (server) {
    $('#mcp-connection').value = server.connection;
    $('#mcp-transport').value = server.transport;
    $('#mcp-url').value = server.url || '';
    $('#mcp-endpoint').value = server.endpoint || '/mcp';
    $('#mcp-protocol').value = server.protocol || 'LEGACY';
    $('#mcp-command').value = server.command || '';
    $('#mcp-args').value = (server.args || []).join('\n');
    $('#mcp-enabled').checked = server.enabled;
    $('#mcp-allowed-tools').value = (server.allowedTools || []).join(', ');
    $('#mcp-capabilities').value = JSON.stringify(server.capabilityMappings || {}, null, 2);
    $('#mcp-headers').value = JSON.stringify(Object.fromEntries((server.headerNames || []).map((key) => [key, ''])), null, 2);
    $('#mcp-environment').value = JSON.stringify(Object.fromEntries((server.environmentNames || []).map((key) => [key, ''])), null, 2);
  }
  syncTransportFields();
  $('#add-mcp-server').showModal();
  $('#mcp-connection').focus();
}

async function testForm() {
  const button = $('#test-mcp');
  await busy(button, async () => {
    try {
      renderTest(await api('/api/agent/mcp/servers/test', { method: 'POST', body: formRegistration() }));
    } catch (error) {
      renderTest({ success: false, message: error.message });
    }
  });
}

function renderTest(result) {
  const status = $('#mcp-test-status');
  status.className = `state ${result.success ? 'ok' : 'error'}`;
  status.textContent = result.success ? 'Test réussi' : 'Échec du test';
  $('#mcp-test-result').textContent = result.success
    ? `${result.serverName || 'Serveur MCP'} · ${result.protocolVersion || 'protocole négocié'} · ${result.latencyMillis} ms\n${(result.tools || []).join('\n') || 'Aucun outil exposé'}`
    : (result.message || 'Connexion impossible');
}

function openSecretRotation(connection) {
  rotatingConnection = connection;
  $('#rotate-mcp-label').textContent = `La nouvelle valeur sera testée sur « ${connection} » avant de remplacer l’ancienne.`;
  $('#rotate-mcp-form').reset();
  $('#rotate-mcp-secret').showModal();
  $('#rotate-mcp-token').focus();
}

/** Remet le champ en accord avec l'adresse, comme les recherches de Processus et Audit. */
const INTEGRATION_TABS = ['flux', 'mcp', 'a2a'];

/**
 * L'onglet vit dans l'adresse : un lien partagé le rouvre. Une recherche (`q`) ne porte que sur les
 * connexions MCP ; les liens qui la posent, plus anciens que les onglets, y mènent donc toujours.
 */
function showIntegrationsTab() {
  const query = params();
  const asked = query.get('onglet');
  const tab = INTEGRATION_TABS.includes(asked) ? asked : query.get('q') ? 'mcp' : 'flux';
  document.querySelectorAll('[data-integrations-section]').forEach((section) => {
    section.hidden = section.dataset.integrationsSection !== tab;
  });
  document.querySelectorAll('[data-integrations-tab]').forEach((link) => {
    if (link.dataset.integrationsTab === tab) link.setAttribute('aria-current', 'page');
    else link.removeAttribute('aria-current');
  });
}

export function syncFilters() {
  const query = params().get('q') || '';
  if ($('#tools-search').value !== query) $('#tools-search').value = query;
  showIntegrationsTab();
}
