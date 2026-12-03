// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Mémoire sémantique en lecture : les services déclarés et leurs dépendances directes. Chaque élément
// dit d'où il vient — déclaré par l'exploitant, observé sur le broker, ou les deux — parce qu'un
// consommateur déclaré que le broker ne voit pas est une information, pas une erreur à lisser.

import { $, api, el, empty, errorState, featureEnabled, openDrawer, registerDrawer, render, setDrawerParam, unavailableFeature } from './core.js';

const BASE = '/api/agent/topology';

const ORIGINS = {
  declared: 'Déclaré',
  observed: 'Observé',
  'declared+observed': 'Déclaré et observé',
};

/** Pastille d'origine : déclarée, observée ou les deux. Une origine inconnue est montrée brute. */
export function originTag(origin) {
  const tag = el('span', 'origin-tag', ORIGINS[origin] || origin || 'origine inconnue');
  tag.dataset.origin = origin || 'unknown';
  return tag;
}

/**
 * La topologie ou {@code { disabled: true }} : un moteur éteint n'est pas une topologie vide. Sur un
 * serveur qui ne déclare pas ses fonctions, un 404 sur la vue d'ensemble se lit « éteint » ; sur un
 * service, il veut dire « non déclaré » et remonte à l'appelant.
 */
export async function load(path = '') {
  if (!(await featureEnabled('topology'))) return { disabled: true };
  try {
    return await api(BASE + path);
  } catch (error) {
    if (error.status === 404 && !path) return { disabled: true };
    throw error;
  }
}

export function disabledState() {
  return unavailableFeature('Topologie non déclarée.',
    'Les applications et leurs dépendances n’ont pas été décrites à l’agent : il ne les invente pas.',
    'kex.agent.investigation.enabled vaut false : services, dépendances et producteurs ne sont connus que '
    + 'par kex.agent.investigation.topology.services.');
}

function list(items, emptyLabel) {
  if (!items?.length) return el('span', 'muted', emptyLabel);
  return el('span', 'mono', items.join(', '));
}

function row(label, value) {
  const line = el('div', 'definition-row');
  line.append(el('span', 'label', label), value);
  return line;
}

export async function services() {
  await render($('#topology-services'), () => load(), (data) => {
    if (data.disabled) return disabledState();
    if (!data.services?.length) {
      return empty('Aucun service déclaré.',
        'La liste vient de kex.agent.investigation.topology.services : vide, elle ne dit pas qu’il n’y a aucun service, '
        + 'seulement qu’aucun n’a été déclaré.');
    }
    const table = el('table', 'grid');
    const head = el('tr');
    ['Service', 'Équipe', 'Produit', 'Consomme', 'Dépend de', 'Origine'].forEach((label) => head.append(el('th', null, label)));
    const thead = el('thead');
    thead.append(head);
    const body = el('tbody');
    for (const service of data.services) {
      const line = el('tr');
      const name = el('td', 'strong');
      const open = el('button', 'ghost mono', service.service);
      open.type = 'button';
      open.setAttribute('aria-label', `Dépendances du service ${service.service}`);
      open.addEventListener('click', () => openService(service.service, true));
      name.append(open);
      const origin = el('td');
      origin.append(originTag(service.origin));
      const cells = [service.owner, service.produces, service.consumes, service.depends_on].map((value) => {
        const cell = el('td');
        cell.append(Array.isArray(value) ? list(value, '—') : el('span', value ? null : 'muted', value || 'non déclarée'));
        return cell;
      });
      line.append(name, ...cells, origin);
      body.append(line);
    }
    table.append(thead, body);
    const wrap = el('div');
    wrap.append(el('p', 'hint', `${data.services.length} service(s) déclaré(s), ${data.topics?.length || 0} topic(s) cité(s). `
      + 'Vue déclarée seule : le broker n’est interrogé qu’à l’ouverture d’un topic.'));
    const scroll = el('div', 'scroll-x');
    scroll.append(table);
    wrap.append(scroll);
    return wrap;
  });
}

export async function openService(name, updateUrl = false) {
  if (updateUrl) setDrawerParam('service', name);
  openDrawer(name, el('p', 'state loading', 'Lecture de la topologie…'));
  try {
    const data = await load(`/services/${encodeURIComponent(name)}`);
    openDrawer(name, data.disabled ? disabledState() : servicePanel(data));
  } catch (error) {
    if (error.status === 404) {
      openDrawer(name, empty('Service non déclaré.', 'Absent de kex.agent.investigation.topology.services.'));
      return;
    }
    openDrawer(name, errorState(error, () => openService(name)));
  }
}

function servicePanel(data) {
  const wrap = el('div', 'topology-service');
  const head = el('div', 'definition-row');
  head.append(el('span', 'label', 'Origine'), originTag(data.origin));
  wrap.append(head);
  wrap.append(row('Équipe', el('span', data.owner ? null : 'muted', data.owner || 'non déclarée')));
  wrap.append(row('Produit', list(data.produces, 'aucun topic déclaré')));
  wrap.append(row('Consomme', list(data.consumes, 'aucun topic déclaré')));
  wrap.append(row('Groupes', list(data.consumer_groups, 'aucun groupe déclaré')));
  wrap.append(row('Dépend de', list(data.depends_on, 'aucune dépendance déclarée')));
  const neighbours = el('section', 'topology-neighbours');
  neighbours.append(el('h3', null, 'Voisins directs'));
  neighbours.append(el('p', 'hint', 'Tout nœud relié dans un sens ou dans l’autre : c’est ce voisinage qui rattache '
    + 'une alerte à une investigation ouverte.'));
  neighbours.append(list(data.neighbours, 'aucun'));
  wrap.append(neighbours);
  return wrap;
}

registerDrawer('service', openService);
