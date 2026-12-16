// Ausbau per Cloud-Agent (2026-12-13): Wunsch eintippen → Claude-Agent in Anthropics Cloud setzt ihn im Repo um,
// baut, testet und öffnet einen Pull Request; gemergt und eingespielt wird von Hand. Kosten aus dem Claude-Guthaben,
// je Lauf mit harter Obergrenze. Nutzt die Helfer aus app.js ($, el, api, aktion, frage, melde, zeit, zahl, zustand).
// Alles vom Server geht per textContent in die Seite; Links nur zu github.com (geprüft unten).
'use strict';

const ab = { timer: null, läufe: [], filter: 'alle', aktiv: false };

const AB_STATUS = { startet: 'startet', running: 'arbeitet', rescheduling: 'startet neu', idle: 'wartet', terminated: 'beendet', fehler: 'Fehler' };
const AB_STOPP = { end_turn: 'fertig', budget_reached: 'Obergrenze erreicht', retries_exhausted: 'abgebrochen (Fehler)', requires_action: 'wartet auf Antwort' };

async function ladeAusbau() {
  let d;
  try { d = await api('ausbau'); } catch (e) {
    $('ab-stand').textContent = e.message;
    $('ab-form').querySelector('button[type=submit]').disabled = true;
    return;
  }
  const aus = d.fehlt || '';
  $('ab-stand').textContent = aus ? 'aus – ' + aus : 'bereit';
  $('ab-stand').classList.toggle('warn-text', !!aus);
  const läufe = d['läufe'] || [];
  const aktiv = läufe.some((l) => !l.fertig);
  $('ab-form').querySelector('button[type=submit]').disabled = !!aus || aktiv;
  $('ab-aktiv-hinweis').hidden = !aktiv;
  ab.läufe = läufe;
  // Takt anpassen: Läuft ein Agent, alle 10 s (Nachrichten kommen live), sonst alle 30 s – vorher immer 10 s,
  // auch wenn seit Tagen nichts lief; jede Abfrage geht bis zur Claude-Anbindung.
  if (ab.aktiv !== aktiv) { ab.aktiv = aktiv; if (zustand.reiter === 'ausbau') planeAusbau(); }
  zeigeLäufe();
}

const AB_FILTER = {
  alle: () => true,
  'läuft': (l) => !l.fertig,
  pr: (l) => !!githubLink(l.pr),
  ohne: (l) => l.fertig && !githubLink(l.pr),
};
function zeigeLäufe() {
  const liste = ab.läufe.filter(AB_FILTER[ab.filter] || AB_FILTER.alle);
  $('ab-läufe').replaceChildren(...liste.map(laufKarte));
  const kosten = ab.läufe.reduce((s, l) => s + (l.kosten_cent || 0), 0) / 100;
  $('ab-filter-info').textContent = ab.läufe.length ? liste.length + ' von ' + ab.läufe.length + ' Läufen · zusammen ' + zahl(kosten, 2) + ' USD' : '';
  if (!liste.length) $('ab-läufe').append(el('p', { class: 'neben', text: ab.läufe.length ? 'Kein Lauf in diesem Filter.' : 'Noch kein Ausbau – oben einen Wunsch beschreiben.' }));
}
for (const b of document.querySelectorAll('[data-ab-filter]')) {
  b.addEventListener('click', () => {
    ab.filter = b.dataset.abFilter;
    for (const x of document.querySelectorAll('[data-ab-filter]')) { x.classList.toggle('aktiv', x === b); x.setAttribute('aria-pressed', String(x === b)); }
    zeigeLäufe();
  });
}

// Zeichenzähler und Vorlagen (2026-12-13): Die Grenzen (10–4000) prüft der Server – hier sieht man sie vorher.
function abZähler() {
  const n = $('ab-wunsch').value.trim().length;
  $('ab-zähler').textContent = n.toLocaleString('de-DE') + ' / 4000 Zeichen' + (n > 0 && n < 10 ? ' – noch etwas genauer bitte' : '');
  $('ab-zähler').classList.toggle('warn-text', n > 0 && n < 10);
}
$('ab-wunsch').addEventListener('input', abZähler);
for (const b of document.querySelectorAll('[data-ab-vorlage]')) {
  b.addEventListener('click', () => {
    const w = $('ab-wunsch');
    if (w.value.trim()) w.value = w.value.trimEnd() + '\n\n';
    w.value += b.dataset.abVorlage;
    w.focus();
    abZähler();
  });
}

function githubLink(url) {
  // Nur Pull Requests auf github.com – die Adresse kommt von der Anbindung, trotzdem kein beliebiges href.
  return /^https:\/\/github\.com\/[\w.-]+\/[\w.-]+\/pull\/\d+$/.test(url || '') ? url : null;
}

// Anzeigenamen; die erlaubte Liste selbst prüfen Dashboard (KiLink) und Anbindung (Ausbau).
const AB_MODELL = { 'claude-fable-5-2': 'Fable 5.2', 'claude-opus-5-5': 'Opus 5.5', 'claude-sonnet-5-5': 'Sonnet 5.5' };
const AB_AUFWAND = { high: 'hoch', xhigh: 'sehr hoch', max: 'maximal' };

function laufKarte(l) {
  const kosten = (l.kosten_cent || 0) / 100;
  const status = l.fertig ? (l.status === 'fehler' ? 'Fehler' : AB_STOPP[l.stopp] || AB_STATUS[l.status] || l.status) : AB_STATUS[l.status] || l.status;
  const pr = githubLink(l.pr);
  const nachrichten = l.nachrichten || [];
  const kopf = el('div', { class: 'ab-kopf' },
    el('span', { class: 'ab-chip ' + (l.fertig ? (pr ? 'gut' : l.status === 'fehler' ? 'schlecht' : 'leise') : 'läuft'), text: status }),
    el('strong', { text: l.wunsch.split('\n')[0].slice(0, 120) }),
    el('small', { class: 'neben', text: zeit(l.start_ms) + ' · ' + zahl(kosten, 2) + ' / ' + l.obergrenze_usd + ' USD'
      + (l.modell ? ' · ' + (AB_MODELL[l.modell] || l.modell) + (l.aufwand ? ' (' + (AB_AUFWAND[l.aufwand] || l.aufwand) + ')' : '') : '') }));
  const teile = [kopf];
  if (pr) teile.push(el('a', { class: 'ab-pr', href: pr, target: '_blank', rel: 'noopener noreferrer', text: l.gemergt ? '→ Pull Request (gemergt)' : '→ Pull Request ansehen' }));
  // Mergen direkt hier (2026-12-13): die Anbindung prüft offen, eigener Zweig, mergebar und alle Prüfungen grün.
  if (pr && !l.gemergt && !l.geschlossen) {
    teile.push(el('div', { class: 'zeile' }, el('button', { class: 'primär klein', text: 'Mergen', onclick: async (e) => {
      if (!await frage('Pull Request mergen?', 'Erst wenn GitHub alle Prüfungen grün meldet und es keinen Konflikt gibt. Danach baut GitHub neu – in ein, zwei Minuten kannst du unten einspielen.', 'Mergen')) return;
      aktion(e.target, async () => { const r = await api('ausbau/mergen', { id: l.id }); setTimeout(() => { ladeAusbau(); }, 3000); return r.antwort; });
    } })));
  }
  if (l.geschlossen && !l.gemergt) teile.push(el('p', { class: 'neben', text: 'Pull Request ohne Merge geschlossen.' }));
  if (l.gemergt) teile.push(el('p', { class: 'neben', text: '✓ gemergt' + (typeof l.gemergt === 'string' && /^[0-9a-f]{7,}$/.test(l.gemergt) ? ' als ' + l.gemergt.slice(0, 7) : '') }));
  if (l.ergebnis) teile.push(el('p', { class: 'neben', text: l.ergebnis }));
  if (l.warnung) teile.push(el('p', { class: 'warn-text', text: '⚠ ' + l.warnung }));
  if (l.fehler) teile.push(el('p', { class: 'warn-text', text: l.fehler }));
  if (nachrichten.length) {
    const det = el('details', { class: 'ab-nachrichten' }, el('summary', { text: 'Nachrichten des Agenten (' + nachrichten.length + ')' }),
      ...nachrichten.map((n) => el('pre', { class: 'ab-text', text: n })));
    if (l.fertig) det.open = true;
    teile.push(det);
  }
  if (!l.fertig) {
    teile.push(el('div', { class: 'zeile' }, el('button', { class: 'klein gefahr', text: 'Anhalten', onclick: (e) => aktion(e.target, async () => {
      const r = await api('ausbau/stopp', { id: l.id }); setTimeout(ladeAusbau, 3000); return r.antwort;
    }) })));
  }
  teile.push(el('small', { class: 'neben', text: 'Zweig ' + l.zweig + (l.session ? ' · Session ' + l.session : '') }));
  return el('article', { class: 'karte ab-lauf' }, ...teile);
}

$('ab-form').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  const wunsch = $('ab-wunsch').value.trim();
  const usd = $('ab-obergrenze').value;
  const modell = $('ab-modell').value;
  const aufwand = $('ab-aufwand').value;
  if (wunsch.length < 10) { melde('Bitte den Wunsch etwas genauer beschreiben (mindestens 10 Zeichen).', true); return; }
  if (!await frage('Ausbau starten?', 'Ein Claude-Agent setzt den Wunsch in der Cloud um, baut, testet und öffnet einen Pull Request auf GitHub. '
    + 'Modell: ' + AB_MODELL[modell] + ', Denken ' + AB_AUFWAND[aufwand] + '. Stärkere Modelle und mehr Denken verbrauchen die Obergrenze schneller. '
    + 'Kosten: höchstens ' + usd + ' US-Dollar aus dem Claude-Guthaben (vorher im Monatsbudget reserviert). Auf dev01 kommt nichts, bevor du den Pull Request mergst.', 'Starten')) return;
  aktion(ev.submitter, async () => {
    await api('ausbau/start', { wunsch, obergrenze: usd, modell, aufwand });
    $('ab-wunsch').value = '';
    abZähler();
    await ladeAusbau();
    return 'Ausbau gestartet – der Agent arbeitet (meist 10–40 Minuten).';
  });
});

$('ab-zeichen-form').addEventListener('submit', (ev) => {
  ev.preventDefault();
  const zeichen = $('ab-zeichen').value.trim();
  if (!zeichen) { melde('Zeichen eintragen.', true); return; }
  aktion(ev.submitter, async () => {
    const r = await api('ausbau/zeichen', { zeichen });
    $('ab-zeichen').value = '';
    setTimeout(ladeAusbau, 4000);
    return r.antwort;
  });
});
$('ab-zeichen-weg').addEventListener('click', async (e) => {
  if (!await frage('GitHub-Zeichen entfernen?', 'Danach kann kein Ausbau mehr starten, bis wieder eines hinterlegt ist.', 'Entfernen')) return;
  aktion(e.target, async () => { const r = await api('ausbau/zeichen', { zeichen: '' }); setTimeout(ladeAusbau, 4000); return r.antwort; });
});

// ---------------------------------------------------------------- Fassung einspielen (2026-12-13)

ab.fassung = null;

async function ladeFassung() {
  let f;
  try { f = await api('ausbau/fassung'); } catch (e) { $('ab-fassung-stand').textContent = e.message; $('ab-einspielen').disabled = true; return; }
  ab.fassung = f;
  $('ab-laufend').textContent = f.laufend_commit ? f.laufend_commit.slice(0, 7) : (f.laufend ? 'von Hand eingespielt (' + f.laufend.slice(0, 7) + '…)' : '–');
  if (!f.vorhanden) {
    $('ab-neu').textContent = '–';
    $('ab-neu-text').textContent = 'noch kein grüner Lauf auf main';
    $('ab-einspielen').disabled = true;
    return;
  }
  const aktuell = f.laufend_commit && f.laufend_commit === f.commit;
  $('ab-neu').textContent = f.commit.slice(0, 7);
  $('ab-neu-text').textContent = f.nachricht + ' · ' + new Date(f.zeit).toLocaleString('de-DE') + (f.main !== f.commit ? ' · main ist schon weiter (Lauf noch nicht fertig?)' : '');
  $('ab-fassung-stand').textContent = aktuell ? '✓ aktuell' : 'neue Fassung verfügbar';
  $('ab-einspielen').disabled = !!aktuell;
}

$('ab-einspielen').addEventListener('click', async (e) => {
  const f = ab.fassung;
  if (!f || !f.vorhanden) return;
  if (!await frage('Dashboard ' + f.commit.slice(0, 7) + ' einspielen?', '„' + f.nachricht + '“ – das Dashboard startet danach neu und ist ein paar Sekunden weg. Die jetzige Fassung bleibt als Vorfassung liegen.', 'Einspielen')) return;
  aktion(e.target, async () => {
    const r = await api('ausbau/einspielen', { artefakt: String(f.artefakt) });
    setTimeout(() => location.reload(), 12000);
    return r.antwort + ' – Seite lädt in 12 s neu.';
  });
});
$('ab-zurück').addEventListener('click', async (e) => {
  if (!await frage('Vorige Fassung zurückholen?', 'Das Dashboard startet danach mit der Fassung von vor dem letzten Einspielen neu.', 'Zurückholen')) return;
  aktion(e.target, async () => {
    const r = await api('ausbau/zurück', {});
    setTimeout(() => location.reload(), 12000);
    return r.antwort + ' – Seite lädt in 12 s neu.';
  });
});

// ---------------------------------------------------------------- Plugin einspielen (2026-12-13)

ab.pfassung = null;

async function ladePluginFassung() {
  let f;
  try { f = await api('ausbau/plugin-fassung'); } catch (e) { $('ab-pfassung-stand').textContent = e.message; $('ab-peinspielen').disabled = true; return; }
  ab.pfassung = f;
  $('ab-plaufend').textContent = f.laufend_commit ? f.laufend_commit.slice(0, 7) + ' · ' + (f.laufend_datei || '') : (f.laufend ? (f.laufend_datei || 'Plugin') + ' (von Hand, ' + f.laufend.slice(0, 7) + '…)' : '–');
  if (!f.vorhanden) {
    $('ab-pneu').textContent = '–';
    $('ab-pneu-text').textContent = 'noch kein grüner Plugin-Lauf auf main';
    $('ab-peinspielen').disabled = true;
    return;
  }
  const aktuell = f.laufend_commit && f.laufend_commit === f.commit;
  $('ab-pneu').textContent = f.commit.slice(0, 7);
  $('ab-pneu-text').textContent = f.nachricht + ' · ' + new Date(f.zeit).toLocaleString('de-DE');
  $('ab-pfassung-stand').textContent = aktuell ? '✓ aktuell' : 'neue Fassung verfügbar';
  $('ab-peinspielen').disabled = !!aktuell;
}

$('ab-peinspielen').addEventListener('click', async (e) => {
  const f = ab.pfassung;
  if (!f || !f.vorhanden) return;
  const vorlauf = $('ab-pvorlauf').value;
  const wann = vorlauf === '-1' ? 'Es wirkt beim nächsten Neustart von Minecraft.' : 'Minecraft startet in ' + vorlauf + ' s neu, die Spieler bekommen eine Ansage.';
  if (!await frage('Plugin ' + f.commit.slice(0, 7) + ' einspielen?', '„' + f.nachricht + '“ – ' + wann + ' Die alte Fassung bleibt in der Plugin-Sicherung.', 'Einspielen')) return;
  aktion(e.target, async () => {
    const r = await api('ausbau/plugin-einspielen', { artefakt: String(f.artefakt), vorlauf });
    setTimeout(ladePluginFassung, 3000);
    return r.antwort;
  });
});

function planeAusbau() {
  clearInterval(ab.timer);
  ab.timer = setInterval(() => {
    if (zustand.reiter !== 'ausbau') { clearInterval(ab.timer); ab.timer = null; return; }
    if (!document.hidden) ladeAusbau();
  }, ab.aktiv ? 10000 : 30000);
}

function starteAusbau() {
  ladeAusbau();
  ladeFassung();
  ladePluginFassung();
  planeAusbau();
}
