// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Les phrases qu'Argos Explorer rend en anglais, dites en français. Fonctions pures, testées sous Node.
// Une phrase n'est traduite que si elle correspond en entier à un modèle connu : une traduction à moitié,
// ou devinée, changerait le sens d'une mesure. Le reste s'affiche tel quel, et l'original reste au survol.

const VERDICTS = {
  CAUGHT_UP: 'À JOUR', BEHIND: 'EN RETARD', STALLED: 'BLOQUÉ', PARTIAL: 'PARTIEL', AHEAD: 'EN AVANCE',
  UNKNOWN: 'INCONNU', HEALTHY: 'SAIN', DEGRADED: 'DÉGRADÉ', UNAVAILABLE: 'INJOIGNABLE',
  ERROR: 'EN ERREUR', WARNING: 'À SURVEILLER', SUCCEEDED: 'RÉUSSI', FAILED: 'EN ÉCHEC',
};

export const verdictInFrench = (code) => (Object.hasOwn(VERDICTS, code) ? VERDICTS[code] : code);

const N = String.raw`(\d+(?:\.\d+)?)`;
const decimal = (number) => number.replace('.', ',');

/** Modèle, puis phrase. Les nombres passent par `decimal`, les noms tels quels. */
const PHRASES = [
  // Retard d'un groupe (ConsumerLagMcpTools)
  [/^(\d+) record\(s\) waiting and no member is assigned to this topic\. Nothing will drain them until a consumer joins the group\.$/,
    (n) => `${n} messages attendent et aucun membre n’est assigné à ce topic. Rien ne les traitera tant qu’un consommateur ne rejoint pas le groupe.`],
  [/^(\d+) record\(s\) waiting and members are assigned; ordinary on a live topic — compare the age over two calls to tell draining from stuck$/,
    (n) => `${n} messages attendent et des membres sont assignés : habituel sur un topic actif. Comparer l’âge entre deux relevés dit si le groupe avance.`],
  [/^committed at the end of every partition of this topic$/, () => 'Toutes les partitions de ce topic sont lues jusqu’au bout.'],
  [/^never committed on (\d+) partition\(s\), whose backlog is counted by nothing here — the (\d+) reported is a floor$/,
    (n, floor) => `Rien n’a jamais été validé sur ${n} partition(s), dont le retard n’est pas compté : les ${floor} annoncés sont un minimum.`],
  [/^a committed offset lies past the end of its partition: an offset reset to a future position, or a topic recreated under the same name$/,
    () => 'Un offset validé dépasse la fin de sa partition : offset déplacé trop loin, ou topic recréé sous le même nom.'],
  [/^the group could not be read, so nothing here is a measurement$/, () => 'Le groupe n’a pas pu être lu : rien ici n’est une mesure.'],
  // Rattrapage et avancement (ConsumerImpactMcpTools)
  [new RegExp(`^consumption \\(${N} msg/s\\) does not exceed production \\(${N} msg/s\\)$`),
    (out, into) => `La consommation (${decimal(out)} msg/s) ne dépasse pas la production (${decimal(into)} msg/s).`],
  [new RegExp(`^consumption \\(${N} msg/s\\) does not exceed production \\(${N} msg/s\\); the backlog of (\\d+) will not shrink at these rates$`),
    (out, into, n) => `La consommation (${decimal(out)} msg/s) ne dépasse pas la production (${decimal(into)} msg/s) : à ce rythme, le retard de ${n} ne baissera pas.`],
  [new RegExp(`^at a net ${N} msg/s the backlog of (\\d+) is absorbed in about (\\d+) s, if both rates hold$`),
    (net, n, seconds) => `Au rythme net de ${decimal(net)} msg/s, le retard de ${n} est absorbé en ${seconds} s environ, si les deux débits se maintiennent.`],
  [/^the group has committed at the end of every partition$/, () => 'Le groupe a lu toutes les partitions jusqu’au bout.'],
  [/^nothing to catch up: the backlog is zero$/, () => 'Rien à rattraper : le retard est nul.'],
  [/^the rates cover (\d+) s, less than half the (\d+) minute\(s\) asked: no earlier reading was held$/,
    (seconds, minutes) => `Les débits portent sur ${seconds} s, moins de la moitié des ${minutes} min demandées : aucun relevé plus ancien n’était gardé.`],
  [/^no earlier complete reading of this group within the last (\d+) minute\(s\); this call's reading is kept, so a later call can measure the rates$/,
    (minutes) => `Aucun relevé complet de ce groupe dans les ${minutes} dernières minutes. Celui-ci est gardé : un prochain appel pourra mesurer les débits.`],
  [/^an offset moved backwards since the reference reading \(an offset reset or a recreated topic\), so no rate can be drawn from it$/,
    () => 'Un offset a reculé depuis le relevé de référence (réinitialisation ou topic recréé) : aucun débit ne peut en être tiré.'],
  [/^(\d+) partition\(s\) committed (\d+) record\(s\) further since the reference reading$/,
    (n, count) => `${n} partition(s) ont avancé de ${count} messages depuis le relevé de référence.`],
  [/^(\d+) partition\(s\) committed at least (\d+) record\(s\) further since the reference reading$/,
    (n, count) => `${n} partition(s) ont avancé d’au moins ${count} messages depuis le relevé de référence.`],
  [/^no partition advanced while (\d+) partition\(s\) have records waiting$/,
    (n) => `Aucune partition n’a avancé alors que ${n} partition(s) ont des messages en attente.`],
  [/^no partition advanced, and none had anything to consume$/, () => 'Aucune partition n’a avancé, et aucune n’avait de message à lire.'],
  // Santé du cluster (ClusterHealthMcpTools)
  [/^(\d+) broker\(s\) answering( \(none expected was declared\))?, a controller, and no partition offline, under-replicated or below min ISR in (\d+) topic\(s\)$/,
    (n, undeclared, topics) => `${n} broker(s) répondent${undeclared ? ' (nombre attendu non déclaré)' : ''}, un contrôleur est présent, et aucune partition n’est hors ligne, sous-répliquée ou sous le minimum d’ISR dans ${topics} topic(s).`],
  [/^nothing wrong in the (\d+) topic\(s\) examined, but (\d+) were not reached$/,
    (n, missed) => `Rien d’anormal dans les ${n} topic(s) examinés, mais ${missed} n’ont pas été lus.`],
  // Santé d'un processus (OperationalMcpTools)
  [/^a consumer is behind or rebalancing while the process remains observable$/,
    () => 'Un consommateur est en retard ou en rééquilibrage ; le processus reste observable.'],
  [/^at least one required activity or consumer measurement is incomplete$/, () => 'Au moins une mesure d’activité ou de consommateur est incomplète.'],
  [/^(\d+) of (\d+) process topic\(s\) produced no offsets in the measured window$/,
    (n, total) => `${n} des ${total} topics du processus n’ont rien reçu sur la période mesurée.`],
  [/^every measured topic was active and no requested consumer had an unhealthy verdict$/,
    () => 'Chaque topic mesuré était actif et aucun consommateur demandé n’est en mauvais état.'],
  [/^Produced offsets and adjacent-stage drops are correlated activity, not proof of records lost; lag, latency and application errors require other measurements\.$/,
    () => 'Les messages produits et les écarts entre étapes sont une corrélation, pas la preuve de messages perdus. Le retard, la latence et les erreurs applicatives demandent d’autres mesures.'],
  [/^(shared persistent snapshot|single-process snapshot, lost on restart); rates are offset\/commit deltas, not application throughput$/,
    (kept) => `${kept.startsWith('shared') ? 'Relevés partagés et conservés' : 'Relevés gardés en mémoire, perdus au redémarrage d’Explorer'}. Les débits viennent des écarts d’offsets, pas du débit applicatif.`],
  [/^no record timestamp was observed for this topic$/, () => 'Aucun horodatage de message n’a été observé sur ce topic.'],
  // Changements récents, garde-fous, rejets, prévisions
  [/^\[([^\]]+)\] not watched by this server since the instant asked; a change before their first reading cannot be seen$/,
    (topics) => `${topics} : pas encore surveillés à l’instant demandé. Un changement antérieur à leur premier relevé ne peut pas être vu.`],
  [/^(\S+) was clamped from (\d+) to the server ceiling of (\d+)$/, (what, asked, applied) => `${what} : ${asked} demandé, ramené au plafond du serveur, ${applied}.`],
  [/^(\S+) was clamped from (\d+) to (\d+)$/, (what, asked, applied) => `${what} : ${asked} demandé, ramené à ${applied}.`],
  [/^arrival counts are produced offsets, not a count of pending records$/, () => 'les arrivées comptent les messages produits, pas ceux en attente'],
  [/^signatures, keys and partitions describe only the recent record sample$/,
    () => 'signatures, clés et partitions ne décrivent que l’échantillon récent'],
  [/^source not supplied; failure share cannot be measured$/, () => 'source non fournie, part des échecs non mesurable'],
  [/^topic activity coverage is incomplete$/, () => 'le relevé d’activité du topic est incomplet'],
  [/^Conservative bound crosses the threshold$/, () => 'La borne prudente franchit le seuil.'],
  [/^Conservative bound stays within the threshold$/, () => 'La borne prudente reste sous le seuil.'],
  [/^No threshold policy is configured$/, () => 'Aucun seuil n’est configuré.'],
];

/** Constats de cluster que l'outil joint par « ; » : traduits ensemble, ou pas du tout. */
const CLUSTER_PARTS = [
  [/^(\d+) partition\(s\) offline, without a leader$/, (n) => `${n} partition(s) hors ligne, sans leader`],
  [/^no controller$/, () => 'aucun contrôleur'],
  [/^no broker answering$/, () => 'aucun broker ne répond'],
  [/^(\d+) partition\(s\) under-replicated$/, (n) => `${n} partition(s) sous-répliquées`],
  [/^(\d+) partition\(s\) below min\.insync\.replicas$/, (n) => `${n} partition(s) sous min.insync.replicas`],
  [/^(\d+) broker\(s\) answering of (\d+) expected$/, (n, total) => `${n} broker(s) répondent sur ${total} attendus`],
];

function match(text, table) {
  for (const [pattern, say] of table) {
    const found = pattern.exec(text);
    if (found) return say(...found.slice(1));
  }
  return null;
}

function joined(text, separator, table) {
  const parts = text.split(separator).map((part) => match(part, table));
  return parts.every(Boolean) ? parts.join(' ; ') : null;
}

/** La phrase en français, ou `null` quand aucun modèle ne la reconnaît en entier. */
export function phraseInFrench(text) {
  if (typeof text !== 'string' || !text) return null;
  const whole = match(text, PHRASES) ?? joined(text, '; ', CLUSTER_PARTS);
  if (whole) return whole;
  const consumer = /^(\S+) on (\S+) is ([A-Z_]+): (.+)$/.exec(text);
  if (consumer) {
    const diagnosis = phraseInFrench(consumer[4]);
    return diagnosis && `${consumer[1]} sur ${consumer[2]}, ${verdictInFrench(consumer[3])} : ${diagnosis}`;
  }
  const caveats = /^(Réserves de l'outil : )(.+)\.$/.exec(text);
  const said = caveats && joined(caveats[2], ' ; ', PHRASES);
  return said ? `${caveats[1]}${said}.` : null;
}
