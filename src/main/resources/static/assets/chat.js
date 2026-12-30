// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Conversation directe avec l'agent : le chemin manuel, quand la supervision ne suffit pas à
// comprendre ce qui se passe.

import {
  confirmAction,
  $, ago, api, busy, credentials, dismissDrawer, el, empty, failure, featureApi, featureEnabled, headers, onCredentialChange,
  openDrawer, registerDrawer, report, toast,
  params, setDrawerParam, setParams,
} from './core.js';
import { wireProcessWizard } from './process-creation.js';
// EventSource est inutilisable ici : /chat/stream est un POST porteur d'un bearer. Un seul
// découpeur SSE pour toute la console : une seconde copie gardait l'espace qui suit `data:`,
// que la norme retire et que Spring Framework 7.1 émet désormais.
import { events as serverSentEvents, progressText } from './user-stream.js';
import { copyText, renderMarkdown } from './markdown-view.js';
import { foldSurfaces, keepSurfaceOpen, renderSurfaceEvent } from './a2ui-renderer.js';
import { replaceSurface } from './a2ui-model.js';
import { linkFigures } from './answer-figures.js';
import { offerFollowUp } from './answer-actions.js';
import { answerWithViews, exportedAnswer } from './answer-export.js';
import { offerFeedback } from './answer-feedback.js';
import { offerOpinion } from './answer-opinion.js';
import { usageLabels } from './answer-usage.js';
import { offerPendingDecisions } from './answer-decisions.js';
import { turnsBefore } from './conversation-branch.js';
import { groupedCalls, toolPhrase } from './tool-phrases.js';

const CONVERSATION_STORAGE = 'kex.agent.conversation';

// Le serveur ne garde ni la liste des conversations ni leur transcription — seule sa mémoire de
// modèle (ChatMemory) persiste, sans dimension par principal. Reprendre un échange passé n'a donc
// de sens que pour la transcription déjà vue dans ce navigateur : `localStorage`, jamais une source
// de vérité, seulement un moyen de la réafficher telle quelle.
const HISTORY_INDEX = 'kex.agent.conversations';
const TRANSCRIPT_PREFIX = 'kex.agent.conversation.';
const CONTEXT_CONVERSATIONS = 'kex.agent.context-conversations';
const MAX_HISTORY = 20;
const MAX_TURNS_STORED = 40;

// Les questions que pose un exploitant, pas seulement la mise en route : seules les amorces de
// création de processus étaient proposées, et elles restaient affichées après le premier échange.
const OPS_STARTERS = [
  {
    label: 'Point de situation',
    prompt: 'Fais le point : quelles alertes sont actives, depuis quand, sur quels processus, et par quoi commencer ? Appuie-toi sur le dernier relevé de supervision et donne son heure.',
  },
  {
    label: 'Lag d’un groupe',
    prompt: 'Quel est le lag du consumer group [groupe] ? Dis s’il rattrape ou prend du retard, avec la mesure et l’outil qui la fournit.',
  },
  {
    label: 'Rejets et DLQ',
    prompt: 'Y a-t-il des messages rejetés ou en DLQ sur la dernière heure ? Donne leur part par rapport au topic source et les causes les plus fréquentes.',
  },
  {
    label: 'Topics actifs',
    prompt: 'Quels topics ont le plus d’activité sur la dernière heure, et lesquels n’en ont aucune ?',
  },
  {
    label: 'Services joignables',
    prompt: 'Quels serveurs MCP sont joignables en ce moment, et quels outils exposent-ils ?',
  },
];

const PROCESS_STARTERS = [
  {
    label: 'Définir un processus',
    prompt: 'Aide-moi à définir un nouveau processus d’intégration à surveiller. Pose-moi les questions nécessaires sur son objectif, ses étapes, ses sources et destinations, et les preuves disponibles avant de proposer sa déclaration dans kex.agent.supervision.processes.',
  },
  {
    label: 'Suivre un flux Kafka',
    prompt: 'Prépare une entrée YAML sous kex.agent.supervision.processes pour un flux Kafka allant de [topic source] à [topic destination], consommé par [consumer group]. Propose id, name, description et hint fondés sur ces informations. Signale ce qu’il faut encore vérifier.',
  },
  {
    label: 'Suivre plusieurs étapes',
    prompt: 'Aide-moi à décrire un processus d’intégration en plusieurs étapes : [étapes et topics dans l’ordre]. Identifie les preuves à contrôler à chaque étape, puis propose les champs id, name, description et hint de son entrée YAML sous kex.agent.supervision.processes.',
  },
  {
    label: 'Surveiller les échecs',
    prompt: 'Prépare une entrée YAML sous kex.agent.supervision.processes pour [flux métier] avec sa DLQ [topic DLQ] et son consumer group [groupe]. Décris comment détecter un retard ou des échecs et propose id, name, description et hint sans supposer de seuils non fournis.',
  },
];

let conversationId = null;
let inFlight = null;
let contextInFlight = null;
let unauthorized = () => {};
let contextualPayload = '';
let contextualTitle = '';
let activeContextId = null;
let contextualConversationId = null;
let workspaceTransfer = null;
const isolatedConversationIds = new Set();

// Une demande transférée conserve le stockage isolé de l'espace utilisateur. Elle ne doit pas
// entrer dans l'ancien historique global de la console, lisible sous un autre compte.
function workspaceRequest(update) {
  if (!workspaceTransfer) return null;
  const key = `kex.agent.user.requests.${encodeURIComponent(workspaceTransfer.identity)}`;
  try {
    const rows = JSON.parse(sessionStorage.getItem(key) || '[]');
    const row = rows.find(r => r.id === workspaceTransfer.requestId);
    if (row && update) { update(row); sessionStorage.setItem(key, JSON.stringify(rows)); }
    return row;
  } catch { return null; }
}

onCredentialChange(() => {
  if (!workspaceTransfer) return;
  inFlight?.abort();
  workspaceTransfer = null;
  conversationId = null;
  $('#transcript')?.replaceChildren();
  if ($('#conversation-id')) Object.assign($('#conversation-id'), { textContent: '', hidden: true });
});

try {
  conversationId = sessionStorage.getItem(CONVERSATION_STORAGE);
} catch {
  /* sans stockage, la conversation reste valide pour la durée de la page */
}

function setConversation(id) {
  conversationId = id || null;
  // Sans conversation, un tiret seul flottait dans l'en-tête : l'identifiant n'apparaît qu'une fois tiré.
  // Un UUID entier ne se lit pas et pousse les boutons : son début suffit à le reconnaître, le
  // reste est au survol et à la copie.
  const label = id && id.length > 13 ? `${id.slice(0, 8)}…` : id || '';
  Object.assign($('#conversation-id'), { textContent: label, title: id ? `Conversation ${id}` : '', hidden: !id });
  $('#conversation-id').dataset.id = id || '';
  $('#clear-conversation').disabled = !id;
  if (workspaceTransfer) return;
  try {
    if (id) sessionStorage.setItem(CONVERSATION_STORAGE, id);
    else sessionStorage.removeItem(CONVERSATION_STORAGE);
  } catch {
    /* idem */
  }
}

function readIndex() {
  try {
    return JSON.parse(localStorage.getItem(HISTORY_INDEX) || '[]');
  } catch {
    return [];
  }
}

function writeIndex(list) {
  try {
    localStorage.setItem(HISTORY_INDEX, JSON.stringify(list.slice(0, MAX_HISTORY)));
  } catch {
    /* navigation privée ou quota dépassé : l'historique reste valide pour la session en cours */
  }
}

function touchIndex(id, label) {
  if (!id) return;
  if (isolatedConversationIds.has(id) && workspaceTransfer?.conversationId !== id) return;
  if (workspaceTransfer?.conversationId === id) {
    workspaceRequest(row => { row.updatedAt = new Date().toISOString(); });
    return;
  }
  const list = readIndex();
  const existing = list.find((entry) => entry.id === id);
  const remaining = list.filter((entry) => entry.id !== id);
  // Le libellé se fixe au premier message et ne bouge plus : le faire suivre le dernier message
  // rendrait une entrée méconnaissable d'un envoi à l'autre dans la liste.
  remaining.unshift({ id, label: existing?.label || label || 'Conversation', updatedAt: new Date().toISOString() });
  writeIndex(remaining);
}

// Supprimée pendant sa réponse, une conversation voit encore revenir la fin de son flux : l'écrire
// referait exister dans ce navigateur ce que la personne vient d'effacer.
const purged = new Set();

function removeFromIndex(id) {
  purged.add(id);
  writeIndex(readIndex().filter((entry) => entry.id !== id));
  const contexts = readContextConversations();
  Object.entries(contexts).forEach(([contextId, conversation]) => {
    if (conversation === id) delete contexts[contextId];
  });
  writeContextConversations(contexts);
  if (contextualConversationId === id) contextualConversationId = null;
  try {
    localStorage.removeItem(TRANSCRIPT_PREFIX + id);
  } catch {
    /* idem */
  }
}

function readContextConversations() {
  try {
    return JSON.parse(sessionStorage.getItem(CONTEXT_CONVERSATIONS) || '{}');
  } catch {
    return {};
  }
}

function writeContextConversations(contexts) {
  try {
    sessionStorage.setItem(CONTEXT_CONVERSATIONS, JSON.stringify(contexts));
  } catch {
    /* sans stockage, l'isolation reste valable tant que la page n'est pas rechargée */
  }
}

function rememberContextConversation(contextId, id) {
  if (!contextId || !id) return;
  const contexts = readContextConversations();
  contexts[contextId] = id;
  writeContextConversations(contexts);
}

function readTranscript(id) {
  if (workspaceTransfer?.conversationId === id) return workspaceRequest()?.turns || workspaceTransfer.turns;
  if (isolatedConversationIds.has(id)) return [];
  try {
    return JSON.parse(localStorage.getItem(TRANSCRIPT_PREFIX + id) || '[]');
  } catch {
    return [];
  }
}

function appendTranscript(id, turn) {
  if (!id || purged.has(id)) return;
  if (isolatedConversationIds.has(id) && workspaceTransfer?.conversationId !== id) return;
  if (workspaceTransfer?.conversationId === id) {
    workspaceRequest(row => {
      row.turns = [...row.turns, turn].slice(-MAX_TURNS_STORED);
      row.updatedAt = new Date().toISOString();
      row.status = turn.role === 'agent' ? 'PARTIAL' : 'RUNNING';
    });
    return;
  }
  const turns = readTranscript(id);
  turns.push(turn);
  try {
    localStorage.setItem(TRANSCRIPT_PREFIX + id, JSON.stringify(turns.slice(-MAX_TURNS_STORED)));
  } catch {
    /* idem */
  }
}

/** Le composer grandit avec son contenu, jusqu'à `max-height` (`console.css`) puis défile. */
function resizeComposer(field) {
  field.style.height = 'auto';
  field.style.height = `${field.scrollHeight}px`;
}

/** À cette distance du bas ou moins, on considère que l'utilisateur suit le flux en direct. */
function nearBottom(container, threshold = 56) {
  return container.scrollHeight - container.scrollTop - container.clientHeight <= threshold;
}

function updateBubble(bubble, role, text) {
  if (role === 'error') {
    bubble.textContent = text || '';
  } else {
    bubble.replaceChildren(renderMarkdown(text || ''));
  }
}

function addTurn(role, text) {
  const turn = el('li', `turn ${role}`);
  turn.append(el('span', 'who', role === 'user' ? 'vous' : role === 'error' ? 'erreur' : 'agent'));
  const bubble = el('div', 'bubble');
  updateBubble(bubble, role, text);
  turn.append(bubble);
  $('#transcript').append(turn);
  if (role === 'user') {
    offerBranch(turn, text);
    offerEdit(turn, text);
  }
  keepQuestion();
  return { turn, bubble };
}

/**
 * Reprendre sa dernière question pour la corriger. Elle repart comme un nouveau message : l'échange
 * d'avant reste à l'écran et dans la mémoire de l'agent, qui sait ainsi ce qui a été corrigé.
 */
function offerEdit(turn, text) {
  $('#transcript').querySelectorAll('.turn-edit').forEach((node) => node.remove());
  const edit = el('button', 'ghost compact turn-edit', 'Modifier la question');
  edit.type = 'button';
  edit.title = 'La remet dans le champ de saisie ; l’échange déjà fait est conservé';
  edit.addEventListener('click', () => {
    if (composerFree(text)) placeQuestion(text);
  });
  questionActions(turn).prepend(edit);
}

/** Un message commencé ne se remplace pas en silence. */
function composerFree(text) {
  const field = $('#prompt');
  if (!field.value.trim() || field.value.trim() === text.trim()) return true;
  toast('Envoyez ou effacez d’abord le message en cours de saisie', 'error');
  field.focus();
  return false;
}

function placeQuestion(text) {
  const field = $('#prompt');
  field.value = text;
  resizeComposer(field);
  field.focus();
  field.setSelectionRange(field.value.length, field.value.length);
}

function questionActions(turn) {
  let bar = turn.querySelector('.turn-question');
  if (!bar) {
    bar = el('div', 'turn-question');
    turn.append(bar);
  }
  return bar;
}

const questions = new WeakMap();

/**
 * Repartir d'une question antérieure : l'agent garde ce qui la précède et oublie le reste. C'est une
 * nouvelle conversation, l'ancienne reste entière : se tromper de question ne perd rien.
 */
function offerBranch(turn, text) {
  questions.set(turn, text);
  const branch = el('button', 'ghost compact turn-branch', 'Reprendre d’ici');
  branch.type = 'button';
  branch.title = 'Nouvelle conversation où l’agent ne se souvient que de ce qui précède ; celle-ci est conservée';
  branch.addEventListener('click', () => {
    if (!conversationId) toast('Aucune réponse à reprendre pour l’instant', 'error');
    else if (composerFree(text)) busy(branch, () => branchFrom(turn, text));
  });
  questionActions(turn).append(branch);
}

async function branchFrom(turn, text) {
  const origin = conversationId;
  const shown = shownConversation;
  const same = [...$('#transcript').querySelectorAll('.turn.user')].filter((node) => questions.get(node) === text);
  // Comptée depuis la fin : le début d'une conversation longue n'est plus ni à l'écran ni en mémoire.
  const occurrence = same.length - same.indexOf(turn);
  let created;
  try {
    created = await api(`/api/agent/conversations/${encodeURIComponent(origin)}/branch`,
      { method: 'POST', body: { question: text, occurrence } });
  } catch (error) {
    report(error);
    return;
  }
  if (shown !== shownConversation) return;
  const kept = turnsBefore(readTranscript(origin), text, occurrence);
  const label = readIndex().find((entry) => entry.id === origin)?.label || text.slice(0, 48);
  newConversation();
  setConversation(created.conversationId);
  rewriteTranscript(created.conversationId, kept);
  touchIndex(created.conversationId, `${label.replace(/ \(reprise\)$/, '')} (reprise)`);
  replay(created.conversationId);
  placeQuestion(text);
  toast('Conversation reprise avant cette question ; l’ancienne reste dans « Conversations »');
}

// ── Où regarde la page ───────────────────────────────────────────────────
//
// Au bureau, c'est `main` qui défile et non la transcription : écrire `transcript.scrollTop` n'y
// faisait rien, et la deuxième réponse restait sous l'écran. `scrollIntoView` vaut pour les deux mises
// en page. La question envoyée monte en haut et y reste pendant que la réponse s'écrit dessous : on
// lit depuis le début, au lieu d'être tiré vers la fin.
let followed = null;

function followQuestion(turn) {
  followed = { turn, top: turn.getBoundingClientRect().top };
  keepQuestion();
}

/** Ne ramène la question en haut que si personne n'a fait défiler depuis la dernière fois. */
function keepQuestion() {
  if (!followed) return;
  if (!followed.turn.isConnected || Math.abs(followed.turn.getBoundingClientRect().top - followed.top) > 4) {
    followed = null;
    return;
  }
  reveal(followed.turn);
  followed.top = followed.turn.getBoundingClientRect().top;
}

const reveal = (turn) => turn?.scrollIntoView({ block: 'start', inline: 'nearest' });

/** Le bouton n'existe que quand le dernier tour est hors de l'écran : sinon il n'a rien à montrer. */
function wireLatest() {
  const jump = $('#latest-answer');
  const transcript = $('#transcript');
  const seen = new IntersectionObserver((entries) => {
    jump.hidden = entries.at(-1).isIntersecting;
    // La marge du bas est la place de la saisie, qui recouvre la fin de la page.
  }, { rootMargin: '0px 0px -110px 0px' });
  new MutationObserver(() => {
    seen.disconnect();
    if (transcript.lastElementChild) seen.observe(transcript.lastElementChild);
    else jump.hidden = true;
  }).observe(transcript, { childList: true });
  if (transcript.lastElementChild) seen.observe(transcript.lastElementChild);
  jump.addEventListener('click', () => {
    followed = null;
    reveal(transcript.lastElementChild);
    $('#prompt').focus({ preventScroll: true });
  });
}

// Changer de conversation pendant une réponse : ce qui revient ensuite appartient à l'ancienne et ne
// s'écrit plus à l'écran.
let shownConversation = 0;

function emptyConversation() {
  shownConversation++;
  inFlight?.abort();
  followed = null;
  setConversation(null);
  $('#transcript').replaceChildren();
  renderToolLog([]);
}

/** Repartir d'une page blanche sans rien supprimer : l'échange quitté reste dans « Conversations ». */
function newConversation() {
  emptyConversation();
  // Une demande venue de l'espace utilisateur garde son propre stockage ; la suite n'en fait plus partie.
  if (workspaceTransfer) {
    workspaceTransfer = null;
    setConversation(null);
  }
  $('#prompt').focus();
}

const confirmPurge = (label) => confirmAction({
  title: 'Supprimer la conversation',
  lines: [['Conversation', label || 'Conversation en cours'],
    ['Effet', 'Les messages et la mémoire de cet échange sont effacés. Rien ne permet de les retrouver.']],
  accept: 'Supprimer la conversation',
});

// ── Questions de relance ─────────────────────────────────────────────────
//
// Débrayables à deux niveaux : `kex.agent.suggestions.enabled` côté serveur (la route et l'interrupteur
// disparaissent alors) et l'interrupteur « Suggestions » ici, retenu par navigateur. Éteint, aucun appel
// n'est fait : chaque suggestion coûte un appel au modèle, compté dans le budget de jetons.
const SUGGESTIONS_KEY = 'kex.agent.chat.suggestions';

function suggestionsWanted() {
  try {
    return localStorage.getItem(SUGGESTIONS_KEY) !== 'off';
  } catch {
    return true;
  }
}

function clearSuggestions() {
  document.querySelectorAll('#transcript .turn-suggestions').forEach((node) => node.remove());
}

/**
 * Sous la réponse, de une à trois questions proposées. Un clic place la question dans le champ de
 * saisie et rend la main : c'est la personne qui l'envoie, ou la modifie avant. Ce que le modèle a
 * écrit ne part jamais tout seul vers l'agent et ses outils.
 */
async function offerSuggestions(turn, question, answer) {
  const toggle = $('#suggestions-mode');
  if (!toggle || toggle.closest('[hidden]') || !toggle.checked) return;
  const requestCredential = credentials.get();
  let result;
  try {
    result = await featureApi('suggestions', '/api/agent/chat/suggestions', {
      method: 'POST', body: { question, answer: answer.slice(0, 20_000) },
    });
  } catch {
    // Une suggestion n'est jamais la réponse : son absence ne mérite pas une alerte.
    return;
  }
  // Pendant l'attente, l'accès a pu changer, une autre question partir, ou l'interrupteur s'éteindre.
  if (requestCredential !== credentials.get() || !turn.isConnected || !toggle.checked
      || turn !== $('#transcript').lastElementChild) return;
  const items = (Array.isArray(result?.suggestions) ? result.suggestions : [])
    .filter((text) => typeof text === 'string' && text.trim()).slice(0, 3);
  if (!items.length) return;
  const box = el('div', 'turn-suggestions');
  box.setAttribute('role', 'group');
  box.setAttribute('aria-label', 'Questions suggérées');
  box.append(el('span', 'turn-suggestions-label', 'Pour aller plus loin'));
  for (const text of items) {
    const button = el('button', 'suggestion-chip', text);
    button.type = 'button';
    button.title = 'Placer cette question dans le champ de saisie — rien n’est envoyé';
    button.addEventListener('click', () => {
      const field = $('#prompt');
      field.value = text;
      placedSuggestion = text;
      resizeComposer(field);
      field.focus();
    });
    box.append(button);
  }
  turn.append(box);
  keepQuestion();
}

// La dernière suggestion placée dans le champ. Envoyée telle quelle, elle est signalée au serveur
// (kex.agent.suggestions.used) : seule la console sait qu'une question vient d'une puce, et sans ce
// signal rien ne dirait si l'appel au modèle qui les produit en vaut la peine. Retouchée, elle
// devient la question de la personne et n'est pas comptée.
let placedSuggestion = null;

function reportUsedSuggestion(message) {
  const used = placedSuggestion !== null && message === placedSuggestion.trim();
  placedSuggestion = null;
  if (!used) return;
  featureApi('suggestions', '/api/agent/chat/suggestions/used', { method: 'POST' }).catch(() => {});
}

function wireSuggestionsToggle() {
  const toggle = $('#suggestions-mode');
  if (!toggle) return;
  toggle.checked = suggestionsWanted();
  toggle.addEventListener('change', () => {
    try {
      localStorage.setItem(SUGGESTIONS_KEY, toggle.checked ? 'on' : 'off');
    } catch {
      // Stockage indisponible : le choix vaut pour cette page.
    }
    if (!toggle.checked) clearSuggestions();
  });
  onCredentialChange(() => refreshSuggestionsSwitch());
}

/**
 * Éteintes sur le serveur : l'interrupteur ne s'affiche pas, plutôt que de promettre ce qui n'existe pas.
 * Lu à l'ouverture de la vue et à chaque changement d'accès, jamais au chargement du module : sans
 * accès, la lecture de whoami ouvrirait la demande d'identifiants avant que la personne n'ait rien fait.
 */
async function refreshSuggestionsSwitch() {
  const holder = $('#suggestions-switch');
  if (!holder || !credentials.get()) return;
  holder.hidden = !(await featureEnabled('suggestions'));
}

const MAIN_COMPOSER = { form: '#composer', field: '#prompt', send: '#send' };
const CONTEXT_COMPOSER = { form: '#context-chat-form', field: '#context-chat-prompt', send: '#context-chat-send' };

/**
 * Une panne du fournisseur ou un disjoncteur ouvert sont passagers : sans bouton, il fallait
 * recopier le message à la main. Le bouton remet le message dans le champ et le renvoie.
 */
function offerRetry(turn, message, composer = MAIN_COMPOSER) {
  if (!message || turn.querySelector('.turn-retry')) return;
  const retry = el('button', 'ghost turn-retry', 'Réessayer');
  retry.type = 'button';
  retry.addEventListener('click', () => {
    const field = $(composer.field);
    if ($(composer.send).disabled) return;
    field.value = message;
    resizeComposer(field);
    retry.remove();
    $(composer.form).requestSubmit();
  });
  turn.append(retry);
}

function addContextTurn(role, text) {
  const turn = el('li', `turn ${role}`);
  turn.append(el('span', 'who', role === 'user' ? 'vous' : role === 'error' ? 'erreur' : 'agent'));
  const bubble = el('div', 'bubble');
  updateBubble(bubble, role, text);
  turn.append(bubble);
  const transcript = $('#context-chat-transcript');
  transcript.append(turn);
  transcript.scrollTop = transcript.scrollHeight;
  return turn;
}

function renderSentContext(turn, saved) {
  if (!saved.context) return;
  const detail = el('details', 'sent-context');
  detail.append(el('summary', null, saved.contextTitle || 'Contexte transmis'),
    el('pre', 'dump', saved.context));
  turn.append(detail);
}

function replayContext(id) {
  $('#context-chat-transcript').replaceChildren();
  if (!id) return;
  readTranscript(id).forEach((saved) => {
    const turn = addContextTurn(saved.role, saved.text);
    if (saved.role === 'agent') {
      renderToolChips(turn, saved.tools || []);
      if (Array.isArray(saved.surfaces)) {
        saved.surfaces.forEach((surface) => renderSurface(turn, surface, { conversationId: () => id }));
      }
      renderSources(turn, saved.sources);
      renderFinishReason(turn, saved.finishReason);
      renderEvidence(turn, saved.evidence);
      renderUsage(turn, saved.usage, saved.routing);
      renderRouting(turn, saved.routing);
      finishAnswer(turn, saved.text, id, saved);
    }
  });
}

/** Ouvre l'assistant à côté du contexte opérationnel, sans changer de route. */
export function openContextual({ title = 'Interroger l’agent', context = '', contextId = null } = {}) {
  contextualPayload = context.trim();
  contextualTitle = title;
  activeContextId = contextId || `${title}\n${contextualPayload}`;
  contextualConversationId = readContextConversations()[activeContextId] || null;
  $('#context-chat-title').textContent = title;
  $('#context-chat-payload').textContent = contextualPayload || 'Aucun contexte structuré.';
  replayContext(contextualConversationId);
  $('#context-chat').hidden = false;
  document.documentElement.dataset.contextChat = 'open';
  $('#context-chat-prompt').focus();
}

function closeContextual() {
  $('#context-chat').hidden = true;
  delete document.documentElement.dataset.contextChat;
}

/**
 * Même flux que la Conversation. L'appel bloquant d'avant laissait le panneau muet jusqu'à la fin :
 * ni outil en cours, ni arrêt possible, pendant l'incident où l'attente coûte le plus.
 */
async function sendContextual(question) {
  const contextId = activeContextId;
  const context = contextualPayload;
  const title = contextualTitle;
  const ownConversationId = contextualConversationId;
  const message = [context, `Question de l’opérateur : ${question}`].filter(Boolean).join('\n\n');
  let answered = ownConversationId;
  let live = null;
  // Avant le premier octet, le serveur peut encore ouvrir une connexion MCP : l'attente se voit déjà.
  const waiting = el('li', 'hint context-waiting', 'L’agent prépare sa réponse…');
  waiting.setAttribute('role', 'status');
  $('#context-chat-transcript').append(waiting);
  try {
    await sendStreaming(message, {
      conversation: () => ownConversationId,
      transcript: () => $('#context-chat-transcript'),
      agentTurn: () => {
        waiting.remove();
        const turn = addContextTurn('agent', '');
        // Une autre fiche ouverte pendant l'attente : la réponse s'enregistre sans s'afficher chez elle.
        if (activeContextId !== contextId) turn.remove();
        live = turn;
        return { turn, bubble: turn.querySelector('.bubble') };
      },
      hold: (controller) => { contextInFlight = controller; },
      started: (id) => {
        answered = id;
        if (activeContextId === contextId) contextualConversationId = id;
        rememberContextConversation(contextId, id);
        appendTranscript(id, { role: 'user', text: question, context, contextTitle: title });
        touchIndex(id, question.slice(0, 48));
      },
      toolLog: () => {},
      retry: (turn) => offerRetry(turn, question, CONTEXT_COMPOSER),
    });
  } finally {
    waiting.remove();
    // Panneau refermé puis rouvert pendant la réponse : le tour en cours a quitté l'écran, on le relit.
    if (answered && live && !live.isConnected && activeContextId === contextId) replayContext(answered);
    // La conversation complète reste la continuité de ce panneau : en l'ouvrant ensuite, les tours
    // effectués ici ne disparaissent pas. Un échange en cours dans la Conversation garde la sienne.
    if (answered && activeContextId === contextId && !inFlight) {
      setConversation(answered);
      replay(answered);
    }
  }
}

function renderToolChips(turn, calls, running = [], progress = new Map()) {
  if (!calls.length && !running.length) {
    turn.querySelector('.tool-chips')?.remove();
    return;
  }
  let chips = turn.querySelector('.tool-chips');
  if (!chips) {
    chips = el('div', 'chips tool-chips');
    turn.append(chips);
  }
  const doneChips = groupedCalls(calls).map(({ label, failed, count }) => {
    const chip = el('span', failed ? 'chip failed' : 'chip');
    chip.append(el('span', null, `${label}${count > 1 ? ` × ${count}` : ''}${failed ? ' : échec' : ''}`));
    return chip;
  });
  const liveChips = running.map((tool) => {
    const chip = el('span', 'chip running');
    chip.setAttribute('role', 'status');
    const step = el('span', null, progress.get(tool) || 'en cours…');
    // Le nom de l'outil s'annonce une fois ; chaque étape relue à voix haute couvrirait la réponse.
    step.setAttribute('aria-live', 'off');
    chip.append(el('span', null, toolPhrase(tool)), step);
    chip.dataset.tool = tool;
    return chip;
  });
  chips.replaceChildren(...doneChips, ...liveChips);
  if (!calls.length) return;
  const details = technicalDetails(turn);
  const list = el('ul', 'tool-log tool-calls');
  list.append(...calls.map(toolLine));
  details.querySelector('.tool-calls')?.remove();
  details.querySelector('summary').after(list);
}

function toolLine(call) {
  const line = el('li');
  line.append(el('span', call.failed ? 'ko' : null, call.tool), el('span', 'dur', `${call.durationMillis} ms`));
  return line;
}

/** Noms d'outils, durées, jetons et modèle : utiles à qui dépanne l'agent, pas à qui lit la réponse. */
function technicalDetails(turn) {
  let details = turn.querySelector('.turn-tech');
  if (!details) {
    details = el('details', 'turn-tech');
    details.append(el('summary', null, 'Détails techniques'));
    turn.append(details);
  }
  return details;
}

/**
 * Les fins normales restent muettes ; le plafond de jetons atteint, ou un motif que la console ne
 * connaît pas, se voient. Sans ce repère, une réponse coupée en plein milieu s'affiche exactement
 * comme une réponse complète — et le vocabulaire varie d'un fournisseur à l'autre, si bien qu'un
 * motif inconnu vaut un doute affiché, jamais un silence.
 */
const NORMAL_ENDINGS = new Set(['end_turn', 'stop', 'stop_sequence', 'tool_use', 'tool_calls']);
const TRUNCATED = new Set(['max_tokens', 'length']);

function renderSources(turn, sources) {
  if (!sources?.length) return;
  const details = el('details', 'tool-log');
  details.append(el('summary', null, `Sources documentaires (${sources.length})`));
  sources.forEach((source) => {
    details.append(el('p', 'muted', `[source:${source.id}] ${source.source} · ${source.observedAt}`));
    details.append(el('pre', 'dump muted', source.excerpt));
  });
  turn.append(details);
}

function renderFinishReason(turn, finishReason) {
  const reason = (finishReason || '').toLowerCase();
  if (!reason || NORMAL_ENDINGS.has(reason)) return;
  turn.querySelector('.finish-note')?.remove();
  const note = el('div', 'chips finish-note');
  note.append(el('span', 'chip failed', TRUNCATED.has(reason)
    ? `réponse coupée au plafond de jetons (${finishReason})`
    : `fin inhabituelle (${finishReason})`));
  turn.append(note);
}

/** Affiche les jetons consommés quand le fournisseur les renvoie — jamais 0 par défaut. */
function renderUsage(turn, usage, routing) {
  const labels = usageLabels(usage, routing?.maxContextTokens);
  if (!labels.length) return;
  turn.querySelectorAll('.usage-chip').forEach((chip) => chip.remove());
  labels.forEach(({ text, title, alert }) => {
    const chip = el('span', alert ? 'chip failed usage-chip' : 'chip usage-chip', text);
    chip.title = title;
    technicalDetails(turn).append(chip);
  });
}

/** Affiche discrètement le profil, l'endpoint et le modèle retenus par le routeur pour ce tour. */
function renderRouting(turn, routing) {
  if (!routing || !routing.endpoint) return;
  turn.querySelector('.routing-chip')?.remove();
  const label = [routing.resolvedTask, routing.endpoint, routing.model].filter(Boolean).join(' · ')
    + (routing.fallbackUsed ? ' (bascule)' : '');
  const chip = el('span', 'chip routing-chip', label);
  chip.title = routing.reason || `Profil ${routing.resolvedTask || ''}`;
  technicalDetails(turn).append(chip);
}

function ensureTurnActions(turn) {
  let bar = turn.querySelector('.turn-actions');
  if (!bar) {
    bar = el('div', 'turn-actions');
    turn.append(bar);
  }
  return bar;
}

/**
 * Ce qu'une réponse complète offre : ses gestes, et ses chiffres reliés aux vues qui les affichent.
 *
 * @param {object} saved le tour tel qu'il est (ou sera) dans la transcription : `answerId`, `tools`,
 *        `routing`, `voted`
 */
function finishAnswer(turn, text, id = conversationId, saved = {}) {
  if (!text?.trim()) return;
  linkFigures(turn.querySelector('.bubble'), turn.querySelector('.turn-surfaces'));
  // Après un échec réessayé, le tour d'avant est l'erreur : la question est le dernier message envoyé.
  let asked = turn.previousElementSibling;
  while (asked && !asked.matches('.turn.user')) asked = asked.previousElementSibling;
  const question = asked?.querySelector('.bubble')?.textContent || 'question non retrouvée';
  const bar = ensureTurnActions(turn);
  turn.querySelector('.turn-tech')?.after(bar);
  renderCopyAction(turn, bar, question, text, (saved.tools || []).map((call) => call.tool));
  // Une réponse d'avant cette version n'a pas d'identifiant : son avis ne pourrait pas être retenu.
  if (saved.answerId) {
    offerFeedback(bar, { voted: saved.voted, endpoint: saved.routing?.endpoint ?? null,
      onVoted: () => updateAnswer(id, saved.answerId, { voted: true }) });
  }
  offerOpinion(turn, bar, { question, answer: text, saved,
    onOpinion: (opinion) => updateAnswer(id, saved.answerId, { opinion }) });
  offerFollowUp(bar, question, text, id);
  checkDecisions(turn, `${question}\n${text}`);
}

let lastFinished = null;

/** Rejouer vingt tours ne lit les décisions qu'une fois, pour le dernier. */
async function checkDecisions(turn, exchange) {
  lastFinished = turn;
  await Promise.resolve();
  if (lastFinished === turn) offerPendingDecisions(turn, exchange);
}

/** Copie et fichier emportent la réponse et ses vues, lues au moment du clic : une vue a pu être rafraîchie. */
function renderCopyAction(turn, bar, question, text, tools) {
  if (turn.querySelector('.turn-copy')) return;
  const views = () => turn.querySelector('.turn-surfaces');
  const button = el('button', 'ghost compact turn-copy', 'Copier la réponse');
  button.type = 'button';
  button.addEventListener('click', async () => {
    const ok = await copyText(answerWithViews(text, views()));
    button.textContent = ok ? 'Copié' : 'Copie impossible';
    setTimeout(() => { button.textContent = 'Copier la réponse'; }, 1600);
  });
  const download = el('button', 'ghost compact turn-export', 'Exporter (.md)');
  download.type = 'button';
  download.addEventListener('click', () => {
    const url = URL.createObjectURL(new Blob([exportedAnswer(question, text, views(), tools)],
      { type: 'text/markdown;charset=utf-8' }));
    const link = document.createElement('a');
    link.href = url;
    link.download = 'reponse-argos.md';
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  });
  bar.append(button, download);
}

/**
 * Les chiffres de la réponse ne se retrouvent pas tous dans ce que les outils ont rendu. Une note, pas
 * un blocage : une somme calculée par le modèle n'est pas retrouvée telle quelle. Le texte vient du
 * serveur, qui sait distinguer « aucun outil appelé » de « un résultat illisible ».
 */
function renderEvidence(turn, evidence) {
  if (!evidence?.message) return;
  if (evidence.status !== 'UNSUPPORTED' && evidence.status !== 'UNVERIFIABLE') return;
  turn.querySelector('.evidence-note')?.remove();
  const note = el('div', 'chips evidence-note');
  note.append(el('span', evidence.status === 'UNSUPPORTED' ? 'chip failed' : 'chip', `⚠ ${evidence.message}`));
  note.title = 'Contrôle automatique : une mesure citée sans outil derrière n\u2019est qu\u2019une affirmation.';
  turn.append(note);
}

/** Dernière panne affichée : la redire sous chaque réponse la ferait cesser d'être lue. */
let shownOutage = { conversation: null, key: '' };

/**
 * Les serveurs MCP dont les outils manquaient à cette réponse. Dit une fois, puis de nouveau seulement
 * quand la liste ou la cause change ; une réponse sans panne remet le compteur à zéro.
 */
function renderUnavailable(turn, servers, conversation) {
  const key = (servers || []).map((server) => `${server.connection}|${server.reason}`).join('\n');
  const known = shownOutage.conversation === conversation && shownOutage.key === key;
  shownOutage = { conversation, key };
  if (!key || known) return;
  const note = el('div', 'chips outage-note');
  servers.forEach((server) => note.append(el('span', 'chip failed', `${server.connection} indisponible : ${server.reason}`)));
  note.title = 'Les outils de ce serveur manquaient à cette réponse.';
  turn.append(note);
}

// ── Vues A2UI ────────────────────────────────────────────────────────────
//
// Une vue arrive par l'événement `surface`, juste après l'outil dont elle met le résultat en forme
// (kex.ui.a2ui.enabled côté serveur). Elle se place sous la bulle, dans l'ordre des outils, et
// n'en remplace pas le texte : copie, mémoire et contrôle des chiffres portent toujours sur lui.

/** Au-delà, la vue s'affiche mais n'est pas retenue dans la transcription locale (quota du navigateur). */
const MAX_STORED_SURFACE_CHARACTERS = 200_000;

/**
 * @param {object} [live] la conversation de la vue : `conversationId()` la nomme au moment du clic,
 *        `surfaces` est la liste du tour en cours, que le flux n'a pas encore écrite.
 */
function renderSurface(turn, surface, live = {}) {
  let box = turn.querySelector('.turn-surfaces');
  if (!box) {
    box = el('div', 'turn-surfaces');
    turn.querySelector('.bubble').after(box);
  }
  const node = surfaceNode(surface, live);
  if (node) box.append(node);
  foldSurfaces(box);
}

function surfaceNode(surface, live) {
  let node = null;
  const onAction = (message) => runSurfaceAction(node, surface, message, live);
  const rendered = renderSurfaceEvent(surface, { onAction });
  node = rendered.node;
  if (node) {
    // Une vue en partie illisible le dit : un composant manquant ne doit pas passer pour une absence.
    const { errors } = rendered;
    if (errors.length) node.append(el('p', 'hint', `Vue partielle : ${errors.length} élément(s) non affiché(s) — ${errors[0].message}.`));
    return node;
  }
  if (!rendered.errors.length) return null;
  return el('p', 'hint', `Vue de ${surface?.tool || 'l’outil'} illisible : ${rendered.errors[0].message}.`);
}

/**
 * Un bouton de vue : le serveur relance l'appel qu'il a retenu et rend une vue neuve, qui prend la
 * place de l'ancienne à l'écran et dans la transcription. Un refus (vue expirée, outil plus en
 * lecture seule) s'affiche sous la vue, qui reste telle qu'elle était.
 */
async function runSurfaceAction(node, surface, message, live) {
  node?.querySelector('.a2ui-action-error')?.remove();
  let next;
  try {
    next = await api('/api/agent/ui/actions', { method: 'POST', body: message });
  } catch (error) {
    node?.append(el('p', 'banner a2ui-action-error', `Action impossible : ${error.message}`));
    return;
  }
  keepSurfaceOpen(next.surfaceId);
  const fresh = surfaceNode(next, live);
  const box = node?.closest('.turn-surfaces');
  if (node && fresh) node.replaceWith(fresh);
  if (box) {
    foldSurfaces(box);
    linkFigures(box.closest('.turn')?.querySelector('.bubble'), box);
  }
  const pending = live.surfaces;
  const index = Array.isArray(pending) ? pending.indexOf(surface) : -1;
  if (index >= 0) pending[index] = next;
  replaceStoredSurface(live.conversationId?.(), surface.surfaceId, next);
}

function replaceStoredSurface(id, previousId, next) {
  if (!id || JSON.stringify(next).length > MAX_STORED_SURFACE_CHARACTERS) return;
  if (isolatedConversationIds.has(id) && workspaceTransfer?.conversationId !== id) return;
  const updated = replaceSurface(readTranscript(id), previousId, next);
  if (updated) rewriteTranscript(id, updated);
}

/** L'avis donné ou reçu se retient avec la réponse : rejouée, elle ne le redemande pas. */
function updateAnswer(id, answerId, change) {
  const turns = readTranscript(id);
  if (!id || !answerId || !turns.some((turn) => turn.answerId === answerId)) return;
  rewriteTranscript(id, turns.map((turn) => (turn.answerId === answerId ? { ...turn, ...change } : turn)));
}

function rewriteTranscript(id, updated) {
  if (workspaceTransfer?.conversationId === id) {
    workspaceRequest((row) => {
      row.turns = updated;
      row.updatedAt = new Date().toISOString();
    });
    return;
  }
  try {
    localStorage.setItem(TRANSCRIPT_PREFIX + id, JSON.stringify(updated));
  } catch {
    /* quota : l'écran est à jour, la version d'avant sera rejouée */
  }
}

function storableSurfaces(surfaces) {
  if (!surfaces.length) return undefined;
  return JSON.stringify(surfaces).length <= MAX_STORED_SURFACE_CHARACTERS ? surfaces : undefined;
}

function renderToolLog(calls) {
  $('#tool-log').replaceChildren(...calls.map(toolLine));
  $('#tool-log-empty').hidden = calls.length > 0;
}

/** Ce que le flux touche hors de lui-même, pour la Conversation ; le panneau contextuel fournit le sien. */
const mainSurface = (message) => ({
  conversation: () => conversationId,
  settle: keepQuestion,
  agentTurn: () => addTurn('agent', ''),
  hold: (controller) => { inFlight = controller; },
  started: (id) => {
    setConversation(id);
    appendTranscript(id, { role: 'user', text: message });
    touchIndex(id, message.slice(0, 48));
  },
  toolLog: renderToolLog,
  retry: (turn) => offerRetry(turn, message),
});

// `crypto.randomUUID` n'existe pas en HTTP hors de localhost ; l'identifiant ne sert qu'à ce navigateur.
const newAnswerId = () => `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;

async function sendStreaming(message, surface = mainSurface(message)) {
  const requestCredential = credentials.get();
  const controller = new AbortController();
  surface.hold(controller);
  let response;
  try {
    response = await fetch('/api/agent/chat/stream', {
      method: 'POST',
      headers: headers({ 'Content-Type': 'application/json', Accept: 'text/event-stream' }),
      body: JSON.stringify({ conversationId: surface.conversation(), message }),
      signal: controller.signal,
    });
    if (response.status === 401) unauthorized();
    if (!response.ok) throw await failure(response);
  } catch (error) {
    surface.hold(null);
    throw error;
  }

  const { turn, bubble } = surface.agentTurn();
  bubble.classList.add('caret');
  const calls = [];
  const runningTools = [];
  const progress = new Map();
  // Capturé plutôt que relu sur `conversationId` au moment de persister : reprendre une autre
  // conversation pendant que ce flux tourne encore réassigne la variable partagée, et le flux
  // interrompu ne doit pas écrire son tour incomplet dans la conversation qui vient de le remplacer.
  let ownConversationId = null;
  let accumulatedText = '';
  let sources = [];
  const surfaces = [];
  let evidence = null;
  let unavailable = [];
  let finishReason = null;
  let usage = null;
  let routing = null;
  const answerId = newAnswerId();
  let completed = false;
  let failed = false;
  let pendingFrame = 0;

  // Regroupe les rendus Markdown au rythme d'affichage (~60 ips) pour éviter de détruire le DOM à
  // chaque jeton sur un flux rapide ; vidé de façon synchrone avant toute fin ou erreur.
  const flushRender = () => {
    if (pendingFrame) {
      cancelAnimationFrame(pendingFrame);
      pendingFrame = 0;
    }
    if (surface.settle) {
      updateBubble(bubble, 'agent', accumulatedText);
      surface.settle();
      return;
    }
    // Le panneau contextuel, lui, défile seul : on y suit la fin tant qu'on y est.
    const transcript = surface.transcript();
    const stick = nearBottom(transcript);
    updateBubble(bubble, 'agent', accumulatedText);
    if (stick) transcript.scrollTop = transcript.scrollHeight;
  };
  const scheduleRender = () => {
    if (pendingFrame) return;
    pendingFrame = requestAnimationFrame(() => {
      pendingFrame = 0;
      flushRender();
    });
  };

  try {
    for await (const event of serverSentEvents(response)) {
      if (requestCredential !== credentials.get()) throw new DOMException('Accès modifié', 'AbortError');
      if (event.name === 'conversation') {
        ownConversationId = event.data;
        surface.started(ownConversationId);
      } else if (event.name === 'token') {
        accumulatedText += event.data;
        scheduleRender();
      } else if (event.name === 'sources') {
        sources = JSON.parse(event.data);
        renderSources(turn, sources);
      } else if (event.name === 'unavailable') {
        unavailable = JSON.parse(event.data);
        renderUnavailable(turn, unavailable, ownConversationId);
      } else if (event.name === 'evidence') {
        evidence = JSON.parse(event.data);
        renderEvidence(turn, evidence);
      } else if (event.name === 'metadata') {
        const meta = JSON.parse(event.data);
        finishReason = meta?.finishReason || null;
        usage = meta?.usage || null;
        routing = meta?.routing || null;
        renderFinishReason(turn, finishReason);
        renderUsage(turn, usage, routing);
        renderRouting(turn, routing);
      } else if (event.name === 'tool-start') {
        const started = JSON.parse(event.data)?.tool;
        if (started && !runningTools.includes(started)) {
          runningTools.push(started);
          renderToolChips(turn, calls, runningTools, progress);
        }
      } else if (event.name === 'tool-progress') {
        const update = JSON.parse(event.data);
        const label = progressText(update);
        if (label && runningTools.includes(update.tool)) {
          progress.set(update.tool, label);
          // Seul le texte change : redessiner la puce la ferait réannoncer à chaque étape.
          const chip = [...turn.querySelectorAll('.chip.running')].find((node) => node.dataset.tool === update.tool);
          if (chip) chip.lastElementChild.textContent = label;
        }
      } else if (event.name === 'surface') {
        const view = JSON.parse(event.data);
        surfaces.push(view);
        renderSurface(turn, view, { conversationId: () => ownConversationId, surfaces });
        surface.settle?.();
      } else if (event.name === 'tool') {
        const call = JSON.parse(event.data);
        const index = runningTools.indexOf(call.tool);
        if (index >= 0) runningTools.splice(index, 1);
        progress.delete(call.tool);
        calls.push(call);
        renderToolChips(turn, calls, runningTools, progress);
        surface.toolLog(calls);
      } else if (event.name === 'done') {
        flushRender();
        if (!unavailable.length) renderUnavailable(turn, unavailable, ownConversationId);
        completed = true;
      } else if (event.name === 'error') {
        failed = true;
        if (accumulatedText.trim()) {
          // Conserve le Markdown déjà reçu en forme plutôt que de l'écraser en texte brut.
          flushRender();
          const note = el('p', 'turn-error-note', event.data);
          turn.append(note);
        } else {
          turn.classList.add('error');
          accumulatedText = event.data;
          updateBubble(bubble, 'error', accumulatedText);
        }
        surface.retry(turn);
      }
    }
  } finally {
    if (pendingFrame) flushRender();
    if (runningTools.length) {
      runningTools.length = 0;
      renderToolChips(turn, calls, runningTools, progress);
    }
    bubble.classList.remove('caret');
    if (completed && !failed && accumulatedText.trim()) {
      finishAnswer(turn, accumulatedText, ownConversationId, { answerId, tools: calls, routing });
      if (TRUNCATED.has((finishReason || '').toLowerCase())) {
        surface.retry(turn);
      }
    }
    surface.settle?.();
    if (ownConversationId) {
      appendTranscript(ownConversationId, {
        role: 'agent',
        answerId,
        text: accumulatedText,
        tools: calls,
        sources,
        surfaces: storableSurfaces(surfaces),
        evidence,
        unavailable,
        finishReason,
        usage,
        routing,
      });
    }
    surface.hold(null);
  }
  // Une réponse confirmée de bout en bout et non tronquée : une relance sur une réponse coupée
  // partirait d'un texte que l'agent n'a pas fini d'écrire.
  const truncated = TRUNCATED.has((finishReason || '').toLowerCase());
  return completed && !failed && !truncated && accumulatedText.trim() ? { turn, text: accumulatedText } : null;
}

async function sendBlocking(message) {
  const requestCredential = credentials.get();
  const shown = shownConversation;
  const answer = await api('/api/agent/chat', { method: 'POST', body: { conversationId, message } });
  if (requestCredential !== credentials.get()) return;
  // L'appel bloquant ne s'arrête pas : une conversation quittée entre-temps reçoit quand même sa
  // réponse, dans l'historique et non sur la page blanche qui l'a remplacée.
  const left = shown !== shownConversation;
  if (!left) setConversation(answer.conversationId);
  appendTranscript(answer.conversationId, { role: 'user', text: message });
  touchIndex(answer.conversationId, message.slice(0, 48));
  const { turn } = addTurn('agent', answer.content);
  if (left) turn.remove();
  renderToolChips(turn, answer.tools || []);
  const surfaces = Array.isArray(answer.surfaces) ? [...answer.surfaces] : [];
  const conversation = answer.conversationId;
  surfaces.forEach((surface) => renderSurface(turn, surface, { conversationId: () => conversation, surfaces }));
  renderSources(turn, answer.sources);
  renderFinishReason(turn, answer.finishReason);
  renderEvidence(turn, answer.evidence);
  renderUnavailable(turn, answer.unavailableServers, conversation);
  renderUsage(turn, answer.usage, answer.routing);
  renderRouting(turn, answer.routing);
  const answerId = newAnswerId();
  finishAnswer(turn, answer.content, conversation, { answerId, tools: answer.tools, routing: answer.routing });
  if (!left) renderToolLog(answer.tools || []);
  keepQuestion();
  appendTranscript(answer.conversationId, {
    role: 'agent',
    answerId,
    text: answer.content,
    tools: answer.tools,
    sources: answer.sources,
    surfaces: storableSurfaces(surfaces),
    evidence: answer.evidence,
    unavailable: answer.unavailableServers,
    finishReason: answer.finishReason,
    usage: answer.usage,
    routing: answer.routing,
  });
  const truncated = TRUNCATED.has((answer.finishReason || '').toLowerCase());
  if (truncated) offerRetry(turn, message);
  return !left && !truncated && answer.content?.trim() ? { turn, text: answer.content } : null;
}

/** Redessine une conversation déjà connue depuis sa transcription locale, sans appel réseau. */
function replay(id) {
  shownConversation++;
  $('#transcript').replaceChildren();
  shownOutage = { conversation: null, key: '' };
  let lastTools = [];
  readTranscript(id).forEach((saved) => {
    const { turn } = addTurn(saved.role, saved.text);
    if (saved.role === 'user') {
      renderSentContext(turn, saved);
      // Partie avec un contexte joint, la question en mémoire n'est pas le texte affiché ici.
      if (saved.context || saved.contextTitle) turn.querySelector('.turn-branch')?.remove();
    }
    if (saved.role === 'agent') {
      if (saved.tools?.length) {
        renderToolChips(turn, saved.tools);
        lastTools = saved.tools;
      }
      if (Array.isArray(saved.surfaces)) {
        saved.surfaces.forEach((surface) => renderSurface(turn, surface, { conversationId: () => id }));
      }
      if (saved.sources?.length) renderSources(turn, saved.sources);
      if (saved.finishReason) renderFinishReason(turn, saved.finishReason);
      if (saved.evidence) renderEvidence(turn, saved.evidence);
      renderUnavailable(turn, saved.unavailable, id);
      if (saved.usage) renderUsage(turn, saved.usage, saved.routing);
      if (saved.routing) renderRouting(turn, saved.routing);
      finishAnswer(turn, saved.text, id, saved);
    }
  });
  renderToolLog(lastTools);
  // Reprendre, c'est relire le dernier échange depuis sa question.
  followed = null;
  reveal([...$('#transcript').querySelectorAll('.turn.user')].at(-1));
}

function historyRow(entry) {
  const card = el('article', 'card');
  const head = el('header');
  head.append(el('h3', null, entry.label || 'Conversation'));
  if (entry.id === conversationId) head.append(el('span', 'muted', 'en cours'));
  card.dataset.conversation = entry.id;
  card.append(head);
  card.append(el('p', 'muted', `${ago(entry.updatedAt) || '—'} · ${entry.id}`));

  const actions = el('div', 'row-end');
  const remove = el('button', 'ghost danger', 'Supprimer');
  remove.type = 'button';
  remove.setAttribute('aria-label', `Supprimer : ${entry.label}`);
  remove.addEventListener('click', () => busy(remove, async () => {
    if (!await confirmPurge(entry.label)) return;
    try {
      await api(`/api/agent/conversations/${encodeURIComponent(entry.id)}`, { method: 'DELETE' });
    } catch (error) {
      // Une conversation déjà purgée côté serveur (expiration, redémarrage) n'empêche pas de
      // nettoyer la trace locale : seul un échec réseau mérite d'être signalé ici.
      if (error.status !== 404) report(error);
    }
    removeFromIndex(entry.id);
    if (entry.id === conversationId) emptyConversation();
    openHistory();
  }));
  const resume = el('button', 'primary', 'Reprendre');
  resume.type = 'button';
  resume.setAttribute('aria-label', `Reprendre : ${entry.label}`);
  resume.addEventListener('click', () => {
    inFlight?.abort();
    setConversation(entry.id);
    replay(entry.id);
    dismissDrawer();
  });
  const rename = el('button', 'ghost', 'Renommer');
  rename.type = 'button';
  rename.setAttribute('aria-label', `Renommer : ${entry.label}`);
  rename.addEventListener('click', () => {
    head.replaceWith(renameForm(entry));
    rename.disabled = true;
    card.querySelector('input').select();
  });
  actions.append(remove, rename, resume);
  card.append(actions);
  return card;
}

/** Le nom reste dans ce navigateur, comme la liste : le serveur ne connaît pas les conversations. */
function renameForm(entry) {
  const form = el('form', 'conversation-rename');
  const field = el('input');
  field.type = 'text';
  field.maxLength = 80;
  field.required = true;
  field.value = entry.label || '';
  field.setAttribute('aria-label', 'Nouveau nom de la conversation');
  const save = el('button', 'primary', 'Enregistrer');
  save.type = 'submit';
  form.append(field, save);
  form.addEventListener('submit', (event) => {
    event.preventDefault();
    const label = field.value.trim();
    if (!label) return;
    // Relue ici : une réponse arrivée entre-temps a pu réécrire la liste.
    writeIndex(readIndex().map((row) => (row.id === entry.id ? { ...row, label } : row)));
    openHistory();
  });
  field.addEventListener('keydown', (event) => {
    if (event.key !== 'Escape') return;
    event.preventDefault();
    event.stopPropagation();
    openHistory();
  });
  return form;
}

/** Accents et casse ignorés ; le texte des échanges compte autant que le nom. */
function historySearch(list, cards) {
  const fold = (text) => String(text ?? '').normalize('NFD').replace(/\p{M}/gu, '').toLowerCase();
  const texts = new Map(list.map((entry) =>
    [entry.id, fold([entry.label, ...readTranscript(entry.id).map((turn) => turn.text)].join('\n'))]));
  const field = el('input');
  field.type = 'search';
  field.id = 'conversation-search';
  field.placeholder = 'Rechercher dans les conversations';
  field.setAttribute('aria-label', field.placeholder);
  const count = el('p', 'hint');
  count.setAttribute('role', 'status');
  field.addEventListener('input', () => {
    const words = fold(field.value).split(/\s+/).filter(Boolean);
    let shown = 0;
    for (const card of cards.children) {
      const found = words.every((word) => texts.get(card.dataset.conversation).includes(word));
      card.hidden = !found;
      if (found) shown += 1;
    }
    count.textContent = !words.length ? '' : shown ? `${shown} conversation${shown > 1 ? 's' : ''} sur ${list.length}`
      : 'Aucune conversation ne contient ces mots.';
  });
  return [field, count];
}

function openHistory() {
  setDrawerParam('historique', '1');
  const list = readIndex();
  const body = el('div');
  if (!list.length) {
    body.append(empty('Aucune conversation récente.', 'Elle apparaît ici après le premier message envoyé.'));
  } else {
    const cards = el('div', 'cards wide');
    list.forEach((entry) => cards.append(historyRow(entry)));
    body.append(...historySearch(list, cards), cards);
  }
  openDrawer('Conversations récentes', body);
}

/** Reprend un diagnostic contextuel préparé depuis une alerte ou un processus. */
export async function prefill() {
  refreshSuggestionsSwitch();
  const transferred = params().get('userConversation');
  if (transferred) {
    // Le transfert reste local à l'onglet et doit appartenir au compte actuellement authentifié.
    // Une URL seule ne permet jamais d'importer la transcription d'un autre utilisateur.
    try {
      const saved = JSON.parse(sessionStorage.getItem('kex.agent.user.handoff') || 'null');
      const ownCredential = credentials.get();
      const me = await api('/api/agent/whoami');
      if (saved?.conversationId === transferred
          && ownCredential === credentials.get()
          && saved.identity === JSON.stringify([me.tenant, me.name]) && Array.isArray(saved.turns)) {
        inFlight?.abort();
        workspaceTransfer = saved;
        isolatedConversationIds.add(transferred);
        setConversation(transferred);
        touchIndex(transferred, saved.title);
        replay(transferred);
      }
      sessionStorage.removeItem('kex.agent.user.handoff');
    } catch (error) { report(error); }
    setParams({ userConversation: null }, true);
  }
  if (params().get('creation') === 'process') {
    setParams({ creation: null }, true);
    $('#start-process-wizard').click();
  }
  const draft = params().get('draft');
  if (!draft) return;
  const field = $('#prompt');
  const serviceDraft = params().get('serviceDraft') === '1';
  if (!field.value || serviceDraft) {
    field.value = serviceDraft && field.value.trim() ? `${field.value.trimEnd()}\n\n${draft}` : draft;
    // Posé par script, donc sans l'événement `input` qui grandit d'habitude le composer : sans cet
    // appel, un brouillon de plusieurs lignes reste coincé dans une zone d'une seule ligne tant que
    // l'opérateur n'a pas lui-même tapé un caractère.
    resizeComposer(field);
  }
  setParams({ draft: null, serviceDraft: null });
  field.focus();
}

export function wire(onUnauthorized) {
  unauthorized = onUnauthorized;
  setConversation(conversationId);
  wireProcessWizard();
  const starter = ({ label, prompt }) => {
    const button = el('button', 'ghost', label);
    button.type = 'button';
    button.addEventListener('click', () => {
      const field = $('#prompt');
      field.value = field.value.trim() ? `${field.value.trimEnd()}\n\n${prompt}` : prompt;
      resizeComposer(field);
      field.focus();
      // Le premier crochet est ce qu'il reste à compléter : le sélectionner évite de le chercher.
      const hole = field.value.lastIndexOf('[');
      const end = hole >= 0 ? field.value.indexOf(']', hole) + 1 : 0;
      if (hole >= 0 && end > hole) field.setSelectionRange(hole, end);
      else field.setSelectionRange(field.value.length, field.value.length);
    });
    return button;
  };
  $('#chat-ops-starters').replaceChildren(...OPS_STARTERS.map(starter));
  $('#chat-process-starters').replaceChildren(...PROCESS_STARTERS.map(starter));
  registerDrawer('historique', openHistory);
  addEventListener('kex:context-chat', (event) => openContextual(event.detail));
  $('#context-chat-close').addEventListener('click', closeContextual);
  $('#context-chat-full').addEventListener('click', () => {
    if (contextualConversationId) {
      setConversation(contextualConversationId);
      replay(contextualConversationId);
    }
    closeContextual();
  });
  addEventListener('keydown', (event) => {
    if (event.key === 'Escape' && !$('#context-chat').hidden) closeContextual();
  });
  $('#context-chat-form').addEventListener('submit', async (event) => {
    event.preventDefault();
    const field = $('#context-chat-prompt');
    const question = field.value.trim();
    if (!question) return;
    addContextTurn('user', question);
    field.value = '';
    const send = $('#context-chat-send');
    const contextId = activeContextId;
    send.disabled = true;
    $('#context-chat-abort').hidden = false;
    try {
      await sendContextual(question);
    } catch (error) {
      if (activeContextId !== contextId) report(error);
      else if (error.name === 'AbortError') addContextTurn('error', 'Réponse arrêtée.');
      else {
        offerRetry(addContextTurn('error', error.message), question, CONTEXT_COMPOSER);
        report(error);
      }
    } finally {
      send.disabled = false;
      $('#context-chat-abort').hidden = true;
      field.focus();
    }
  });

  $('#context-chat-abort').addEventListener('click', () => contextInFlight?.abort());
  $('#context-chat-prompt').addEventListener('keydown', (event) => {
    // Même geste que dans la Conversation ; isComposing laisse finir une saisie par méthode d'entrée.
    if (event.key !== 'Enter' || event.shiftKey || event.isComposing) return;
    event.preventDefault();
    if (!$('#context-chat-send').disabled) $('#context-chat-form').requestSubmit();
  });

  $('#composer').addEventListener('submit', async (event) => {
    event.preventDefault();
    const field = $('#prompt');
    const message = field.value.trim();
    if (!message) return;

    clearSuggestions();
    reportUsedSuggestion(message);
    followQuestion(addTurn('user', message).turn);
    field.value = '';
    resizeComposer(field);
    renderToolLog([]);

    const streaming = $('#stream-mode').checked;
    $('#send').disabled = true;
    $('#abort').hidden = !streaming;
    let answered = null;
    const shown = shownConversation;
    try {
      answered = await (streaming ? sendStreaming(message) : sendBlocking(message));
    } catch (error) {
      // Conversation quittée pendant la réponse : son arrêt ne concerne pas celle qui est à l'écran.
      if (shown !== shownConversation) { if (error.name !== 'AbortError') report(error); }
      else if (error.name === 'AbortError') addTurn('error', 'Flux interrompu.');
      else {
        offerRetry(addTurn('error', error.message).turn, message);
        report(error);
      }
    } finally {
      $('#send').disabled = false;
      $('#abort').hidden = true;
      field.focus({ preventScroll: true });
    }
    // Après la main rendue : les suggestions arrivent quand elles arrivent, sans bloquer l'envoi suivant.
    if (answered) offerSuggestions(answered.turn, message, answered.text);
  });
  wireSuggestionsToggle();

  const options = $('#chat-options');
  document.addEventListener('pointerdown', (event) => {
    if (options.open && !options.contains(event.target)) options.open = false;
  });
  options.addEventListener('keydown', (event) => {
    if (event.key !== 'Escape' || !options.open) return;
    event.preventDefault();
    options.open = false;
    options.querySelector('summary').focus();
  });

  $('#abort').addEventListener('click', () => inFlight?.abort());

  $('#prompt').addEventListener('input', (event) => resizeComposer(event.target));

  $('#prompt').addEventListener('keydown', (event) => {
    if (event.key === 'Enter' && !event.shiftKey) {
      event.preventDefault();
      $('#composer').requestSubmit();
    }
  });

  $('#clear-conversation').addEventListener('click', async () => {
    const id = conversationId;
    if (!id || !await confirmPurge(readIndex().find((entry) => entry.id === id)?.label)) return;
    try {
      await api(`/api/agent/conversations/${encodeURIComponent(id)}`, { method: 'DELETE' });
      removeFromIndex(id);
      if (id === conversationId) emptyConversation();
    } catch (error) {
      report(error);
    }
  });

  $('#open-history').addEventListener('click', openHistory);
  $('#new-conversation').addEventListener('click', newConversation);
  wireLatest();

  // Lien profond depuis Argos Explorer / la suite (#/chat?q=...) : pré-remplit le champ
  // sans jamais envoyer automatiquement, l'opérateur garde la main sur la requête.
  const applyPromptFromHash = () => {
    const raw = location.hash || '';
    const idx = raw.indexOf('?');
    if (idx === -1 || !raw.startsWith('#/chat')) return;
    const q = new URLSearchParams(raw.slice(idx + 1)).get('q');
    const field = $('#prompt');
    if (q && field && !field.value.trim()) {
      field.value = q;
      resizeComposer(field);
    }
  };
  applyPromptFromHash();
  addEventListener('hashchange', applyPromptFromHash);
}
