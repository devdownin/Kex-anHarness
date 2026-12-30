// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

/**
 * Les tours affichés avant une question, comptée depuis la fin comme le fait le serveur. Un essai en
 * échec est à l'écran sans être dans la transcription : à défaut du rang demandé, la plus ancienne vaut.
 */
export function turnsBefore(turns, question, occurrence = 1) {
  let cut = -1;
  let seen = 0;
  for (let index = turns.length - 1; index >= 0 && seen < occurrence; index--) {
    if (turns[index].role === 'user' && turns[index].text === question) {
      cut = index;
      seen++;
    }
  }
  return cut < 0 ? [] : turns.slice(0, cut);
}
