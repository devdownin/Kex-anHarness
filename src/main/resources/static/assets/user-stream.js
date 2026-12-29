// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

/** SSE POST : supporte UTF-8 fractionné, CRLF, données multilignes et libère le lecteur. */
export async function* events(response) {
  if (!response.body) throw new Error('Le serveur n’a pas fourni de flux.');
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  function parse(block) {
    let name = 'message';
    const data = [];
    for (const line of block.split('\n')) {
      if (line.startsWith('event:')) name = line.slice(6).trim();
      if (line.startsWith('data:')) data.push(line.slice(5).replace(/^ /, ''));
    }
    return data.length ? { name, data: data.join('\n') } : null;
  }
  try {
    for (;;) {
      const { value, done } = await reader.read();
      buffer += done ? decoder.decode() : decoder.decode(value, { stream: true });
      // Une fin CR peut être suivie de LF dans le prochain fragment.
      buffer = buffer.replace(/\r\n/g, '\n');
      let boundary;
      while ((boundary = buffer.indexOf('\n\n')) !== -1) {
        const event = parse(buffer.slice(0, boundary));
        buffer = buffer.slice(boundary + 2);
        if (event) yield event;
      }
      if (done) break;
    }
  } finally {
    await reader.cancel().catch(() => {});
    reader.releaseLock();
  }
}

/**
 * L'avancement annoncé par un outil (`tool-progress`) : « 3 sur 12 · Analyse des dépendances ». Vide quand
 * il ne dit rien de lisible ; un total absent ne donne pas de pourcentage inventé.
 */
export function progressText(update) {
  const parts = [];
  const finite = (value) => typeof value === 'number' && Number.isFinite(value);
  const count = (value) => value.toLocaleString('fr-FR', { maximumFractionDigits: 1 });
  if (finite(update?.progress) && finite(update.total) && update.total > 0) {
    // Une fraction de 1 est un pourcentage pour le serveur : « 0,4 sur 1 » ne se lit pas.
    parts.push(update.total === 1 ? `${Math.round(Math.min(1, Math.max(0, update.progress)) * 100)} %`
      : `${count(update.progress)} sur ${count(update.total)}`);
  }
  if (typeof update?.message === 'string' && update.message.trim()) parts.push(update.message.trim());
  return parts.join(' · ');
}
