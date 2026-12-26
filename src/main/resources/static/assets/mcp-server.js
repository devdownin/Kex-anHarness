// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

import { $, credentials, el, empty, freshnessTag, openDrawer, registerDrawer, report, setDrawerParam, toast } from './core.js';

const ENDPOINT = '/api/agent/mcp-server';
const PROTOCOL = '2025-06-18';
let id = 0;
let session = null;
let catalog = { tools: [], resources: [], templates: [], prompts: [] };
let observedSessions = [];

async function rpc(method, params = {}) {
  const headers = {
    'Content-Type': 'application/json',
    'Accept': 'application/json, text/event-stream',
    'MCP-Protocol-Version': PROTOCOL,
  };
  const token = credentials.get();
  if (token) headers.Authorization = `Bearer ${token}`;
  if (session) headers['Mcp-Session-Id'] = session;
  const response = await fetch(ENDPOINT, {
    method: 'POST', headers,
    body: JSON.stringify({ jsonrpc: '2.0', id: ++id, method, params }),
  });
  session = response.headers.get('Mcp-Session-Id') || session;
  if (!response.ok) {
    const error = new Error(`MCP HTTP ${response.status}`);
    error.status = response.status;
    throw error;
  }
  const payload = await response.json();
  if (payload.error) {
    const error = new Error(payload.error.message || 'Erreur MCP');
    error.rpc = payload;
    error.status = response.status;
    throw error;
  }
  return { result: payload.result, envelope: payload, status: response.status };
}

async function initialize() {
  return (await rpc('initialize', {
    protocolVersion: PROTOCOL, capabilities: {},
    clientInfo: { name: 'kex-control-center', version: '1' },
  })).result;
}

function setStatus(ok, label, state = ok ? 'ok' : 'error') {
  const node = $('#mcp-server-status');
  node.dataset.state = state;
  node.querySelector('.status-mark').textContent = state === 'ok' ? '●' : state === 'off' ? '○' : '×';
  $('#mcp-server-status-label').textContent = label;
}

function showDisabled(disabled) {
  $('#mcp-server-disabled').hidden = !disabled;
  $('#mcp-server-body').hidden = disabled;
}

function card(item, kind) {
  const node = el('article', 'mcp-catalog-card');
  const title = el('strong', 'mcp-catalog-name', item.name || item.uri || item.uriTemplate || 'Sans nom');
  const labels = { tools: 'LECTURE SEULE', resources: 'RESSOURCE', templates: 'MODÈLE', prompts: 'PROMPT' };
  const badge = el('span', 'chip', labels[kind] || kind.toUpperCase());
  const head = el('div', 'mcp-catalog-head'); head.append(title, badge);
  node.append(head);
  if (item.description) node.append(el('p', 'hint', item.description));
  const schema = item.inputSchema || item.outputSchema;
  if (schema) {
    const details = document.createElement('details');
    details.innerHTML = '<summary>Contrat JSON</summary>';
    const pre = document.createElement('pre'); pre.textContent = JSON.stringify(schema, null, 2);
    details.append(pre); node.append(details);
  }
  return node;
}

function renderCatalog(kind = $('#mcp-catalog-kind').value) {
  const host = $('#mcp-catalog-list');
  host.replaceChildren(...(catalog[kind] || []).map((item) => card(item, kind)));
}

function templateArguments(item) {
  return [...(item?.uriTemplate?.matchAll(/\{([^}]+)\}/g) || [])].map((match) => match[1]);
}

function selectedCatalogItem() {
  const op = $('#mcp-playground-operation').value;
  const target = $('#mcp-playground-target').value;
  const items = op === 'tool' ? catalog.tools : op === 'resource' ? catalog.resources
    : op === 'template' ? catalog.templates : catalog.prompts;
  return items.find((entry) => (entry.name || entry.uri || entry.uriTemplate) === target);
}

function renderTemplateFields() {
  const host = $('#mcp-template-fields');
  if (!host) return;
  const op = $('#mcp-playground-operation').value;
  const item = selectedCatalogItem();
  const names = op === 'template' ? templateArguments(item) : [];
  host.hidden = names.length === 0;
  host.replaceChildren(...names.map((name) => {
    const label = document.createElement('label');
    label.textContent = name;
    const input = document.createElement('input');
    input.name = name; input.required = true; input.placeholder = name;
    label.append(input); return label;
  }));
}

function schemaInput(name, schema, required) {
  const label = document.createElement('label');
  label.className = 'mcp-schema-field';
  const title = document.createElement('span');
  title.textContent = required ? name + ' *' : name;
  label.append(title);

  let input;
  if (Array.isArray(schema.enum)) {
    input = document.createElement('select');
    if (!required) {
      const empty = document.createElement('option');
      empty.value = ''; empty.textContent = 'Non renseigné';
      input.append(empty);
    }
    schema.enum.forEach((value) => {
      const option = document.createElement('option');
      option.value = String(value); option.textContent = String(value);
      input.append(option);
    });
  } else if (schema.type === 'boolean') {
    input = document.createElement('select');
    const empty = document.createElement('option');
    empty.value = ''; empty.textContent = required ? 'Choisir…' : 'Non renseigné';
    input.append(empty);
    [['true', 'Oui'], ['false', 'Non']].forEach(([value, text]) => {
      const option = document.createElement('option'); option.value = value; option.textContent = text; input.append(option);
    });
  } else if (['object', 'array'].includes(schema.type)) {
    input = document.createElement('textarea');
    input.rows = 4;
    input.spellcheck = false;
    input.placeholder = schema.type === 'array' ? '[]' : '{}';
  } else {
    input = document.createElement('input');
    input.type = ['integer', 'number'].includes(schema.type) ? 'number' : 'text';
    if (schema.type === 'integer') input.step = '1';
    if (schema.minimum != null) input.min = String(schema.minimum);
    if (schema.maximum != null) input.max = String(schema.maximum);
  }
  input.dataset.schemaName = name;
  input.dataset.schemaType = schema.type || 'string';
  input.required = required;
  if (schema.description) {
    input.setAttribute('aria-describedby', 'mcp-schema-help-' + name);
    const help = document.createElement('small');
    help.id = 'mcp-schema-help-' + name; help.className = 'hint'; help.textContent = schema.description;
    label.append(input, help);
  } else label.append(input);
  return label;
}

function renderSchemaFields() {
  const host = $('#mcp-schema-fields');
  if (!host) return;
  const op = $('#mcp-playground-operation').value;
  const item = selectedCatalogItem();
  const schema = op === 'tool' ? item?.inputSchema : null;
  const properties = schema?.properties || {};
  const required = new Set(schema?.required || []);
  const fields = Object.entries(properties).map(([name, definition]) =>
    schemaInput(name, definition || {}, required.has(name)));
  host.hidden = fields.length === 0;
  host.replaceChildren(...fields);
}

function renderPlaygroundFields() {
  renderTemplateFields();
  renderSchemaFields();
}

function schemaArguments() {
  const values = {};
  document.querySelectorAll('#mcp-schema-fields [data-schema-name]').forEach((input) => {
    if (input.value === '') return;
    const type = input.dataset.schemaType;
    let value = input.value;
    if (type === 'boolean') value = value === 'true';
    else if (type === 'integer') value = Number.parseInt(value, 10);
    else if (type === 'number') value = Number.parseFloat(value);
    else if (type === 'object' || type === 'array') value = JSON.parse(value);
    values[input.dataset.schemaName] = value;
  });
  return values;
}

function playgroundTargets() {
  const op = $('#mcp-playground-operation').value;
  const target = $('#mcp-playground-target');
  const items = op === 'tool' ? catalog.tools : op === 'resource' ? catalog.resources : op === 'template' ? catalog.templates : catalog.prompts;
  target.replaceChildren(...items.map((item) => {
    const option = document.createElement('option');
    option.value = item.name || item.uri || item.uriTemplate;
    option.textContent = item.name || item.uri || item.uriTemplate;
    return option;
  }));
  renderPlaygroundFields();
}

async function executePlayground(event) {
  event.preventDefault();
  const result = $('#mcp-playground-result');
  result.textContent = 'Exécution…';
  try {
    let args = JSON.parse($('#mcp-playground-arguments').value || '{}');
    if ($('#mcp-playground-operation').value === 'tool') {
      args = { ...args, ...schemaArguments() };
    }
    if ($('#mcp-playground-operation').value === 'template') {
      args = Object.fromEntries([...document.querySelectorAll('#mcp-template-fields input')].map((input) => [input.name, input.value]));
    }
    const op = $('#mcp-playground-operation').value;
    const target = $('#mcp-playground-target').value;
    let payload;
    if (op === 'tool') payload = await rpc('tools/call', { name: target, arguments: args });
    else if (op === 'resource') payload = await rpc('resources/read', { uri: target });
    else if (op === 'template') {
      const template = catalog.templates.find((item) => (item.name || item.uriTemplate) === target);
      let uri = template?.uriTemplate || target;
      for (const [key, value] of Object.entries(args)) uri = uri.replaceAll(`{${key}}`, encodeURIComponent(value));
      if (/\{[^}]+\}/.test(uri)) throw new Error('Renseignez tous les paramètres du template');
      payload = await rpc('resources/read', { uri });
    } else payload = await rpc('prompts/get', { name: target, arguments: args });
    const value = payload.result || {};
    $('#mcp-playground-structured').textContent = JSON.stringify(value.structuredContent ?? value, null, 2);
    $('#mcp-playground-text').textContent = (value.content || []).filter((item) => item.type === 'text').map((item) => item.text).join('\n') || '—';
    result.textContent = JSON.stringify(payload.envelope, null, 2);
  } catch (error) {
    $('#mcp-playground-structured').textContent = '—';
    $('#mcp-playground-text').textContent = error.message;
    result.textContent = JSON.stringify(error.rpc || { error: error.message, httpStatus: error.status }, null, 2);
    report(error);
  }
}

function openSessionDetails(item, updateUrl = true) {
  if (updateUrl) setDrawerParam('session', item.id);
  const list = el('dl', 'definition-list');
  const add = (label, value) => {
    const dt = document.createElement('dt'); dt.textContent = label;
    const dd = document.createElement('dd'); dd.textContent = value ?? '—';
    list.append(dt, dd);
  };
  add('Client', `${item.name}/${item.version}`);
  add('État', item.state === 'IDLE' ? 'Inactif' : 'Actif');
  add('Protocole', item.protocol);
  add('Créée le', item.createdAt ? new Date(item.createdAt).toLocaleString() : '—');
  add('Dernière activité', item.lastActivityAt ? new Date(item.lastActivityAt).toLocaleString() : '—');
  add('Appels', String(item.callCount ?? 0));
  add('Identifiant de session', item.id);
  const wrap = el('div', 'stack');
  const actions = el('div', 'context-actions context-actions-standard');
  const ask = el('button', 'primary', 'Interroger l’agent');
  ask.type = 'button';
  ask.addEventListener('click', () => dispatchEvent(new CustomEvent('kex:context-chat', { detail: {
    contextId: `mcp-session:${item.id}`,
    title: `Session MCP · ${item.name}/${item.version}`,
    context: `Client : ${item.name}/${item.version}\nÉtat : ${item.state}\nProtocole : ${item.protocol || '—'}\nAppels : ${item.callCount ?? 0}`,
  } })));
  const audit = el('button', 'ghost', 'Voir l’audit');
  audit.type = 'button';
  audit.addEventListener('click', () => { location.hash = `#/audit?q=${encodeURIComponent(item.id)}`; });
  const copy = el('button', 'ghost', 'Copier le lien');
  copy.type = 'button';
  copy.addEventListener('click', async () => {
    try { await navigator.clipboard.writeText(location.href); toast('Lien copié'); }
    catch { toast('Copie indisponible dans ce navigateur', 'error'); }
  });
  actions.append(ask, audit, copy);
  wrap.append(actions, list);
  openDrawer('Session MCP', wrap);
}

export async function view() {
  try {
    const init = await initialize();
    showDisabled(false);
    const [tools, resources, templates, prompts] = await Promise.all([
      rpc('tools/list'), rpc('resources/list'), rpc('resources/templates/list'), rpc('prompts/list'),
    ]);
    catalog = {
      tools: tools.result.tools || [], resources: resources.result.resources || [],
      templates: templates.result.resourceTemplates || [], prompts: prompts.result.prompts || [],
    };
    $('#mcp-tools-count').textContent = catalog.tools.length;
    $('#mcp-resources-count').textContent = catalog.resources.length;
    $('#mcp-templates-count').textContent = catalog.templates.length;
    $('#mcp-prompts-count').textContent = catalog.prompts.length;
    $('#mcp-server-protocol').textContent = init.protocolVersion || PROTOCOL;
    $('#mcp-server-version').textContent = `Argos Supervisor MCP ${init.serverInfo?.version || '—'}`;
    try {
      const headers = { 'X-Kex-Mcp-View': 'summary' };
      const token = credentials.get(); if (token) headers.Authorization = `Bearer ${token}`;
      const summary = await fetch(ENDPOINT, { headers }).then((response) => response.ok ? response.json() : null);
      if (summary) {
        $('#mcp-active-sessions').textContent = summary.activeSessions ?? '0';
        const healthLabels = { UP: 'Opérationnel', DEGRADED: 'Dégradé', DOWN: 'Indisponible' };
        $('#mcp-health-state').textContent = healthLabels[summary.state] || summary.state || '—';
        const host = $('#mcp-session-list');
        const sessions = summary.sessions || [];
        observedSessions = sessions;
        if (!sessions.length) {
          host.replaceChildren(empty('Aucun client MCP connecté.',
            'Le serveur Argos Supervisor est disponible mais aucune session cliente n’est actuellement observée.',
            { label: 'Inspecter le catalogue', onClick: () => document.querySelector('[data-mcp-tab="catalog"]')?.click() }));
        } else {
          const table = el('table', 'mcp-session-table');
          const head = document.createElement('thead');
          const header = document.createElement('tr');
          ['Client', 'État', 'Activité', 'Appels', 'Protocole', ''].forEach((label) => header.append(el('th', null, label)));
          head.append(header);
          const body = document.createElement('tbody');
          sessions.forEach((item) => {
            const row = document.createElement('tr');
            row.className = 'clickable-row';
            row.tabIndex = 0;
            row.setAttribute('aria-label', `Détails de la session ${item.name}/${item.version}`);
            row.addEventListener('click', () => openSessionDetails(item));
            row.addEventListener('keydown', (event) => {
              if (event.key === 'Enter' || event.key === ' ') {
                event.preventDefault();
                openSessionDetails(item);
              }
            });
            const client = el('td', null, `${item.name}/${item.version}`);
            const state = el('td', null, item.state === 'IDLE' ? '○ Inactif' : '● Actif');
            state.dataset.state = item.state === 'IDLE' ? 'idle' : 'active';
            const activity = el('td', 'muted', new Date(item.lastActivityAt).toLocaleString());
            const calls = el('td', 'technical-id', String(item.callCount ?? 0));
            const protocol = el('td', 'technical-id', item.protocol || '—');
            const actionCell = document.createElement('td');
            const details = el('button', 'ghost compact', 'Détails');
            details.type = 'button';
            details.addEventListener('click', (event) => {
              event.stopPropagation();
              openSessionDetails(item);
            });
            actionCell.append(details);
            row.append(client, state, activity, calls, protocol, actionCell);
            body.append(row);
          });
          table.append(head, body);
          host.replaceChildren(table);
        }
        $('#mcp-server-freshness')?.replaceChildren(
          freshnessTag(new Date().toISOString(), 'Serveur vérifié', 45_000));
      }
    } catch (error) { report(error); }
    setStatus(true, 'Opérationnel · lecture seule');
    renderCatalog();
    playgroundTargets();
  } catch (error) {
    // La route n'existe que sous `kex.mcp.server.enabled` : 404 veut dire « éteint », pas « en panne ».
    if (error.status === 404) {
      setStatus(false, 'Désactivé', 'off');
      showDisabled(true);
      return;
    }
    showDisabled(false);
    setStatus(false, 'Indisponible');
    report(error);
  }
}

export function bind() {
  registerDrawer('session', (id) => {
    const item = observedSessions.find((session) => session.id === id);
    if (item) openSessionDetails(item, false);
  });
  document.querySelectorAll('[data-mcp-tab]').forEach((button) => button.addEventListener('click', () => {
    document.querySelectorAll('[data-mcp-tab]').forEach((item) => item.classList.toggle('active', item === button));
    document.querySelectorAll('[data-mcp-panel]').forEach((panel) => {
      panel.hidden = panel.dataset.mcpPanel !== button.dataset.mcpTab;
    });
  }));
  $('#mcp-catalog-kind')?.addEventListener('change', () => renderCatalog());
  $('#mcp-playground-operation')?.addEventListener('change', playgroundTargets);
  $('#mcp-playground-target')?.addEventListener('change', renderPlaygroundFields);
  $('#mcp-playground-form')?.addEventListener('submit', executePlayground);
  $('#mcp-playground-copy')?.addEventListener('click', async () => {
    await navigator.clipboard.writeText($('#mcp-playground-result').textContent);
  });
}
