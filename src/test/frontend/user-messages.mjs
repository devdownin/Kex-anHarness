// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';

// Ces deux textes s'affichent avant toute connexion : un nom de propriété n'y aide personne, et il
// renseigne qui n'a pas la clé. La clé de stockage garde son nom dans le code, elle ne s'affiche pas.
const technical = /kex\.agent|sessionStorage|localStorage|KEX_[A-Z]/;

const core = await readFile('src/main/resources/static/assets/core.js', 'utf8');
const fallback = core.match(/const FALLBACK = \{([\s\S]*?)\n\};/);
assert.ok(fallback, 'les messages de repli par statut sont introuvables dans core.js');
assert.match(fallback[1], /503:/);
assert.doesNotMatch(fallback[1], technical, 'un message de repli nomme une propriété ou un stockage');

const html = await readFile('src/main/resources/static/index.html', 'utf8');
const dialog = html.match(/<dialog id="credentials">([\s\S]*?)<\/dialog>/);
assert.ok(dialog, 'le dialogue de connexion est introuvable dans index.html');
assert.doesNotMatch(dialog[1], technical, 'le dialogue de connexion nomme une propriété ou un stockage');

console.log('✓ messages : ni propriété ni stockage dans les replis HTTP et le dialogue de connexion');
