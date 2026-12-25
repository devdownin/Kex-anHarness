// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Le système de surfaces, vérifié là où il casse sans bruit : en sombre, sur téléphone, avec le
// mouvement réduit, sans verre. Une comparaison de pixels dériverait au moindre anti-crénelage ;
// ce sont les invariants qui se testent ici — qui est flouté, qui ne l'est pas, ce qui reste
// lisible — et les captures partent en artefact pour l'œil, pas pour une assertion.
//
//   PLAYWRIGHT_MODULE=… KEX_SCREENSHOT_DIR=/tmp/captures node src/test/browser/surfaces.mjs
//   KEX_BROWSER=webkit …   le même parcours sous WebKit, le moteur de Safari : -webkit-backdrop-filter
//                          et les replis n'y passent pas par le même code que sous Chromium.
import assert from 'node:assert/strict';
import { mkdir } from 'node:fs/promises';

const playwright = await import(process.env.PLAYWRIGHT_MODULE ?? 'playwright');
const ENGINE = process.env.KEX_BROWSER ?? 'chromium';
if (!['chromium', 'webkit', 'firefox'].includes(ENGINE)) throw new Error(`KEX_BROWSER inconnu : ${ENGINE}`);
const BASE = process.env.KEX_AGENT_URL ?? 'http://localhost:8081';
const TOKEN = process.env.KEX_AGENT_API_KEY ?? 'ci-secret';
const SHOTS = process.env.KEX_SCREENSHOT_DIR;
if (SHOTS) await mkdir(SHOTS, { recursive: true });

const desktop = { width: 1440, height: 900 };
const wide = { width: 1600, height: 1000 };
const phone = { width: 390, height: 844 };

const browser = await playwright[ENGINE].launch();
console.log(`Moteur : ${ENGINE}`);
const failures = [];

async function open(viewport, view, options = {}) {
  const context = await browser.newContext({ viewport, ...options });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  await page.goto(`${BASE}/#/${view}`, { waitUntil: 'domcontentloaded' });
  await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
  await page.waitForSelector(`#view-${view}:not([hidden])`);
  return { context, page };
}

async function check(name, run) {
  try {
    // Un contrôle figé échoue au lieu de tenir le job jusqu'à son délai global.
    await Promise.race([run(), new Promise((_, reject) => setTimeout(() => reject(new Error('délai de 60 s dépassé')), 60000))]);
    console.log(`  ✓ ${name}`);
  } catch (error) {
    failures.push(name);
    console.log(`  ✗ ${name}\n      ${error.message.split('\n')[0]}`);
  }
}

// Une vue entre en remontant de 6 px : mesurée pendant ce mouvement, la synthèse et les indicateurs
// semblaient décalés de 3 px. On attend les animations finies ; une pulsation infinie (cycle en
// cours) ne se termine jamais, elle n'est donc pas attendue.
// Seules les animations d'éléments affichés comptent : sous WebKit, celle d'un élément masqué
// (`display: none`, une vue cachée) reste en attente et sa promesse ne se résout jamais — le passage
// WebKit s'est figé là. Un plafond de 3 s borne de toute façon l'attente.
const settled = (page) => page.evaluate(() => Promise.race([
  Promise.all(document.getAnimations()
    .filter((animation) => animation.effect?.getComputedTiming().iterations !== Infinity)
    .filter((animation) => animation.effect?.target?.checkVisibility?.() ?? true)
    .map((animation) => animation.finished.catch(() => {}))),
  new Promise((resolve) => setTimeout(resolve, 3000)),
]));

const style = (locator, property) => locator.evaluate((node, key) => getComputedStyle(node)[key], property);
const alpha = (color) => {
  const match = color.match(/rgba?\(([^)]+)\)/);
  if (!match) return 1;
  const parts = match[1].split(/[\s,/]+/).filter(Boolean);
  return parts.length === 4 ? Number(parts[3]) : 1;
};

try {
  for (const colorScheme of ['light', 'dark']) {
    await check(`${colorScheme} : rail et barre du haut en verre, panneaux de lecture sans flou`, async () => {
      const { context, page } = await open(desktop, 'overview', { colorScheme });
      for (const selector of ['.rail', '.topbar']) {
        assert.match(await style(page.locator(selector), 'backdropFilter'), /blur\(/, `${selector} sans flou`);
      }
      // Des dizaines de panneaux floutés coûteraient cher au GPU pour un gain nul : on y lit.
      const blurred = await page.$$eval('.panel', (nodes) => nodes.filter((node) =>
        getComputedStyle(node).backdropFilter.includes('blur')).length);
      assert.equal(blurred, 0, `${blurred} panneau(x) de lecture flouté(s)`);
      if (SHOTS) await page.screenshot({ path: `${SHOTS}/${ENGINE}-${colorScheme}-desktop-overview.png` });
      await context.close();
    });

    await check(`${colorScheme} : un menu ouvert depuis la barre se lit par son opacité`, async () => {
      // Le flou d'un menu posé dans la barre (déjà floutée) ne voit que la barre : sans opacité
      // suffisante, le contenu de la page se lirait net à travers lui.
      const { context, page } = await open(desktop, 'overview', { colorScheme });
      await page.locator('.action-menu > summary').first().click();
      const popover = page.locator('.action-menu-popover').first();
      await popover.waitFor();
      const opacity = alpha(await style(popover, 'backgroundColor'));
      assert.ok(opacity >= 0.9, `menu à ${opacity} d'opacité`);
      if (SHOTS) await page.screenshot({ path: `${SHOTS}/${ENGINE}-${colorScheme}-desktop-menu.png` });
      await context.close();
    });

    await check(`${colorScheme} : téléphone sans défilement horizontal, navigation flottante en bas`, async () => {
      const { context, page } = await open(phone, 'overview', { colorScheme, isMobile: true, hasTouch: true });
      const overflow = await page.evaluate(() => document.documentElement.scrollWidth - innerWidth);
      assert.ok(overflow <= 0, `la page déborde de ${overflow} px`);
      const rail = await page.locator('.rail').boundingBox();
      assert.ok(rail.x > 0 && rail.x + rail.width < phone.width, 'la navigation touche les bords de l’écran');
      assert.ok(parseFloat(await style(page.locator('.rail'), 'borderTopLeftRadius')) >= 16, 'navigation sans arrondi');
      if (SHOTS) await page.screenshot({ path: `${SHOTS}/${ENGINE}-${colorScheme}-phone-overview.png` });
      await context.close();
    });
  }

  await check('grand écran : la synthèse tient en un bandeau, au-dessus de quatre indicateurs sur une rangée', async () => {
    const { context, page } = await open(wide, 'overview');
    await page.locator('#kpis .kpi').first().waitFor();
    await settled(page);
    const [hero, kpis] = await Promise.all([page.locator('.overview-hero').boundingBox(), page.locator('#kpis').boundingBox()]);
    assert.ok(hero.y + hero.height <= kpis.y, 'synthèse et indicateurs se chevauchent');
    assert.ok(hero.height <= 90, `bandeau de ${Math.round(hero.height)} px`);
    const tops = await page.$$eval('#kpis .kpi', (cards) => cards.map((card) => Math.round(card.getBoundingClientRect().top)));
    assert.equal(new Set(tops).size, 1, `indicateurs sur plusieurs rangées : ${tops.join(', ')}`);
    if (SHOTS) await page.screenshot({ path: `${SHOTS}/${ENGINE}-light-wide-overview.png` });
    await context.close();
  });

  await check('« Personnaliser » passe au-dessus des blocs : aucun de ses boutons n’est recouvert', async () => {
    // L'animation d'entrée laisse un transform, donc un contexte d'empilement, sur chaque bloc : les
    // indicateurs recouvraient le panneau, et un clic sur ses flèches tombait sur un indicateur.
    for (const viewport of [desktop, wide]) {
      const { context, page } = await open(viewport, 'overview');
      await page.locator('#kpis .kpi').first().waitFor();
      await page.locator('#dashboard-customizer summary').click();
      await settled(page);
      // Chaque bouton est d'abord amené à l'écran, comme le ferait l'opérateur : hors de vue n'est pas
      // recouvert, et sous WebKit le panneau ouvert sous « Premiers pas » dépassait le bas de l'écran.
      const covered = await page.$$eval('#dashboard-customizer-panel button', (buttons) => buttons.filter((button) => {
        button.scrollIntoView({ block: 'nearest' });
        const box = button.getBoundingClientRect();
        return !button.contains(document.elementFromPoint(box.x + box.width / 2, box.y + box.height / 2));
      }).map((button) => button.getAttribute('aria-label')));
      assert.deepEqual(covered, [], `${viewport.width} px : ${covered.length} bouton(s) recouvert(s), dont ${covered[0]}`);
      await context.close();
    }
  });

  await check('grand écran : « Pleine largeur » rend toute la rangée au bloc, et le choix tient au rechargement', async () => {
    const { context, page } = await open(wide, 'overview');
    await page.locator('#kpis .kpi').first().waitFor();
    await page.locator('#dashboard-customizer summary').click();
    const toggle = page.getByRole('button', { name: 'Pleine largeur pour Carte des flux' });
    await toggle.click();
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.waitForSelector('#view-overview:not([hidden])');
    await page.locator('#kpis .kpi').first().waitFor();
    await settled(page);
    const [flows, risks, kpis] = await Promise.all(['[data-dashboard-block="flows"]', '[data-dashboard-block="forecasts"]', '#kpis']
      .map((selector) => page.locator(selector).boundingBox()));
    assert.ok(risks.y >= flows.y + flows.height, 'les risques restent à côté de la carte des flux');
    assert.ok(flows.width > kpis.width * 0.95, `carte de ${flows.width} px, rangée de ${kpis.width} px`);
    await context.close();
  });

  await check('écran moyen : les blocs gardent une pleine ligne', async () => {
    const { context, page } = await open({ width: 1280, height: 900 }, 'overview');
    await page.locator('#kpis .kpi').first().waitFor();
    await settled(page);
    const [flows, risks] = await Promise.all(['flows', 'forecasts'].map((id) => page.locator(`[data-dashboard-block="${id}"]`).boundingBox()));
    assert.ok(risks.y >= flows.y + flows.height, 'grille à colonnes sur un écran trop étroit pour elle');
    await context.close();
  });

  await check('mouvement réduit : ni transition de survol, ni animation d’entrée', async () => {
    const { context, page } = await open(desktop, 'overview', { reducedMotion: 'reduce' });
    const duration = parseFloat(await style(page.locator('#open-notifications'), 'transitionDuration'));
    assert.ok(duration < 0.001, `transition de ${duration} s`);
    await page.evaluate(() => document.querySelector('#credentials').showModal());
    const animation = parseFloat(await style(page.locator('#credentials'), 'animationDuration'));
    assert.ok(animation < 0.001, `dialogue animé sur ${animation} s`);
    await context.close();
  });

  await check('contraste renforcé : les matériaux redeviennent opaques', async () => {
    const { context, page } = await open(desktop, 'overview', { contrast: 'more' });
    assert.equal(alpha(await style(page.locator('.rail'), 'backgroundColor')), 1, 'rail encore translucide');
    await context.close();
  });

  await check('étiquettes d’état et raccourci : 4,5:1 au moins, en clair et en sombre', async () => {
    // Le contraste se calcule sur le fond opaque de l'étiquette ; pour le raccourci, sur la barre
    // posée sur le fond de page, sans compter le flou qui ne fait qu'atténuer ce qu'il y a dessous.
    for (const colorScheme of ['light', 'dark']) {
      const { context, page } = await open(desktop, 'overview', { colorScheme });
      const ratios = await page.evaluate(() => {
        const rgba = (c) => { const p = c.match(/[\d.]+/g).map(Number); return [p[0], p[1], p[2], p[3] ?? 1]; };
        const lum = ([r, g, b]) => [r, g, b].map((v) => { v /= 255; return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4; })
          .reduce((sum, v, i) => sum + v * [0.2126, 0.7152, 0.0722][i], 0);
        const over = (top, under) => [0, 1, 2].map((i) => top[i] * top[3] + under[i] * (1 - top[3])).concat(1);
        const ratio = (a, b) => { const [x, y] = [lum(a), lum(b)].sort((m, n) => n - m); return (x + 0.05) / (y + 0.05); };
        const out = {};
        for (const state of ['OK', 'WARNING', 'ERROR', 'PENDING']) {
          const tag = Object.assign(document.createElement('span'), { className: 'state-tag', textContent: state });
          tag.dataset.state = state;
          document.querySelector('#main').append(tag);
          const s = getComputedStyle(tag);
          out[state] = ratio(rgba(s.color), rgba(s.backgroundColor));
          tag.remove();
        }
        const kbd = document.querySelector('.command-trigger kbd');
        // Le fond de page est un dégradé : sa couleur de départ, --bg, sert de sol.
        const bg = getComputedStyle(document.documentElement).getPropertyValue('--bg').trim().slice(1);
        let ground = [0, 2, 4].map((i) => parseInt(bg.slice(i, i + 2), 16)).concat(1);
        for (const node of [document.querySelector('.topbar'), kbd.parentElement, kbd]) ground = over(rgba(getComputedStyle(node).backgroundColor), ground);
        out.kbd = ratio(rgba(getComputedStyle(kbd).color), ground);
        return out;
      });
      for (const [what, value] of Object.entries(ratios)) assert.ok(value >= 4.5, `${colorScheme} ${what} à ${value.toFixed(2)}:1`);
      await context.close();
    }
  });

  await check('dialogue : plan le plus proche, voile léger', async () => {
    const { context, page } = await open(desktop, 'overview', { colorScheme: 'dark' });
    await page.evaluate(() => document.querySelector('#credentials').showModal());
    const dialog = page.locator('#credentials');
    // Le plan le plus proche reste le plus arrondi, sans valeur figée : la passe de sobriété a
    // réduit toute l'échelle des rayons, et c'est l'ordre entre plans qui porte le sens.
    const panelRadius = await page.evaluate(() => parseFloat(getComputedStyle(document.documentElement).getPropertyValue('--radius-panel')));
    const dialogRadius = parseFloat(await style(dialog, 'borderTopLeftRadius'));
    assert.ok(dialogRadius > panelRadius, `dialogue à ${dialogRadius}px, pas plus arrondi qu'un panneau (${panelRadius}px)`);
    assert.match(await style(dialog, 'backdropFilter'), /blur\(/);
    // Le voile assombrit sans effacer : l'écran recule, il ne disparaît pas.
    const scrim = await dialog.evaluate((node) => getComputedStyle(node, '::backdrop').backgroundColor);
    assert.ok(alpha(scrim) <= 0.5, `voile à ${alpha(scrim)} d'opacité`);
    await page.waitForTimeout(300);
    if (SHOTS) await page.screenshot({ path: `${SHOTS}/${ENGINE}-dark-desktop-dialog.png` });
    await context.close();
  });

  await check('espace utilisateur : même fond et même en-tête flottant, en clair et en sombre, avec thème synchronisé', async () => {
    for (const colorScheme of ['light', 'dark']) {
      const context = await browser.newContext({ viewport: desktop, colorScheme });
      const page = await context.newPage();
      await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
      await page.goto(`${BASE}/app`, { waitUntil: 'domcontentloaded' });
      const header = page.locator('.app-header');
      assert.match(await style(header, 'backdropFilter'), /blur\(/, `${colorScheme} : en-tête sans verre`);
      assert.ok((await header.boundingBox()).x > 0, `${colorScheme} : en-tête collé au bord`);
      if (SHOTS) await page.screenshot({ path: `${SHOTS}/${ENGINE}-${colorScheme}-desktop-app.png` });
      if (colorScheme === 'light') {
        await page.locator('#theme-toggle').click();
        assert.equal(await page.evaluate(() => localStorage.getItem('kex.agent.theme')), 'light');
        await page.locator('#theme-toggle').click();
        assert.equal(await page.evaluate(() => localStorage.getItem('kex.agent.theme')), 'dark');
        assert.equal(await page.evaluate(() => document.documentElement.dataset.theme), 'dark');
        await page.goto(`${BASE}/#/overview`, { waitUntil: 'domcontentloaded' });
        assert.equal(await page.evaluate(() => document.documentElement.dataset.theme), 'dark',
          'le thème choisi dans /app doit s’appliquer dans la console');
      }
      await context.close();
    }
  });
} finally {
  await browser.close();
}

if (failures.length) {
  console.log(`\n${failures.length} échec(s) :`);
  failures.forEach((name) => console.log(`  ✗ ${name}`));
  process.exit(1);
}
console.log('\nSystème de surfaces vérifié.');
