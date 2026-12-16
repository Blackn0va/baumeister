// Server-Dashboard – Seite ohne Rahmenwerk. Alles, was vom Server kommt (Spielernamen, Logzeilen, Paketnamen), geht
// ausschließlich über textContent in die Seite, nie über innerHTML: Ein Spieler namens „<img onerror=…>“ oder eine
// präparierte Chatzeile im Log wäre sonst Skript im angemeldeten Dashboard (OWASP A03, ASVS V5.3.3). Die CSP
// (script-src 'self') ist die zweite Schranke, nicht die erste.
'use strict';

const zustand = {
  csrf: '',
  reiter: 'übersicht',
  logVersatz: -1,
  logZeilen: [],
  verlauf: [],
  verlaufPos: -1,
  timer: null,
  logTimer: null,
  letzteÜbersicht: null,
};

const $ = (id) => document.getElementById(id);

function el(tag, attrs, ...kinder) {
  const e = document.createElement(tag);
  if (attrs) {
    for (const [k, v] of Object.entries(attrs)) {
      if (k === 'class') e.className = v;
      else if (k === 'text') e.textContent = v;
      else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
      else e.setAttribute(k, v);
    }
    // Barrierefreiheit (2026-12-13): Knöpfe mit nur einem Zeichen (◎, ✕, ✎, +) lasen Bildschirmleser als „Kreis“
    // oder gar nicht vor. Hat so ein Knopf einen title, wird der auch sein Name.
    if (attrs.title && !attrs['aria-label'] && typeof attrs.text === 'string' && attrs.text.trim().length <= 2
      && !/[A-Za-z0-9ÄÖÜäöü]/.test(attrs.text)) e.setAttribute('aria-label', attrs.title);
  }
  for (const k of kinder) {
    if (k == null) continue;
    e.append(k instanceof Node ? k : document.createTextNode(String(k)));
  }
  return e;
}

// ---------------------------------------------------------------- Netz

class Fehler extends Error {
  constructor(status, text) { super(text); this.status = status; }
}

// Ladeanzeige (2026-12-13): ein schmaler Balken oben, sobald eine Anfrage länger als 400 ms dauert. Vorher sah man
// bei langsamen Antworten (Speicher messen, CoreProtect, Claude) nichts und klickte doppelt. Schnelle Abfragen des
// Takts blitzen dank der Verzögerung nicht.
let laufend = 0;
let ladeTimer = null;
function ladeStart() {
  laufend++;
  if (!ladeTimer) ladeTimer = setTimeout(() => document.body.classList.add('lädt'), 400);
}
function ladeEnde() {
  laufend = Math.max(0, laufend - 1);
  if (!laufend) { clearTimeout(ladeTimer); ladeTimer = null; document.body.classList.remove('lädt'); }
}

/**
 * Verständliche Meldung je HTTP-Status (2026-12-13). Der Server liefert meist einen eigenen Satz – dann bleibt der.
 * Ohne Satz (Proxy, abgestürzter Dienst, kaputtes JSON) stand vorher nur „Fehler 502“.
 */
function fehlerText(status, text) {
  if (text && !/^Fehler \d+$/.test(text) && text !== 'Antwort unlesbar.') return text;
  return { 0: 'Dashboard nicht erreichbar – Netz oder Dienst prüfen.', 400: 'Eingabe ungültig.', 403: 'Nicht erlaubt – Seite neu laden.',
    404: 'Nicht gefunden.', 413: 'Zu groß.', 429: 'Zu viele Versuche – kurz warten.', 500: 'Fehler im Dashboard – Einzelheiten im Journal.',
    502: 'Ein Dienst hinter dem Dashboard antwortet nicht.', 503: 'Gerade nicht verfügbar – gleich noch einmal.',
    504: 'Zeitüberschreitung – der Dienst braucht zu lange.' }[status] || ('Fehler ' + status);
}

async function api(pfad, felder, wiederholt) {
  const opt = { credentials: 'same-origin', headers: {} };
  if (felder) {
    opt.method = 'POST';
    opt.headers['Content-Type'] = 'application/x-www-form-urlencoded';
    opt.headers['X-CSRF-Token'] = zustand.csrf;
    opt.body = new URLSearchParams(felder).toString();
  }
  let antwort;
  let daten = {};
  ladeStart();
  try {
    try {
      antwort = await fetch('/api/' + pfad, opt);
    } catch (e) {
      verbindung('fehler');
      throw new Fehler(0, fehlerText(0));
    }
    verbindung('ok');
    try { daten = await antwort.json(); } catch (e) { daten = { ok: false, fehler: 'Antwort unlesbar.' }; }
  } finally {
    ladeEnde();
  }
  if (antwort.status === 401 && pfad !== 'anmelden') {
    zeigeAnmeldung();
    throw new Fehler(401, 'Nicht angemeldet.');
  }
  // 428 = heikle Aktion ohne frische Bestätigung: einmal Passwort/Schlüssel abfragen und die Anfrage wiederholen.
  if (antwort.status === 428 && !wiederholt) {
    if (await bestätige()) return api(pfad, felder, true);
    throw new Fehler(428, 'Nicht bestätigt – Aktion abgebrochen.');
  }
  if (!antwort.ok || daten.ok === false) {
    throw new Fehler(antwort.status, fehlerText(antwort.status, daten.fehler));
  }
  return daten;
}

function verbindung(art) {
  const p = $('verbindung');
  p.className = 'punkt ' + art;
}

let meldungTimer = null;
function melde(text, fehler) {
  const m = $('meldung');
  m.textContent = text;
  m.className = 'meldung' + (fehler ? ' fehler' : '');
  // Fehler als alert: Bildschirmleser unterbrechen dafür, gewöhnliche Meldungen warten (status).
  m.setAttribute('role', fehler ? 'alert' : 'status');
  m.hidden = false;
  clearTimeout(meldungTimer);
  meldungTimer = setTimeout(() => { m.hidden = true; }, fehler ? 9000 : 5000);
}

async function aktion(knopf, fn) {
  if (knopf) knopf.disabled = true;
  try {
    const r = await fn();
    if (r && typeof r === 'string') melde(r);
    return r;
  } catch (e) {
    if (e.status !== 401) melde(e.message, true);
    return null;
  } finally {
    if (knopf) knopf.disabled = false;
  }
}

function frage(titel, text, ja) {
  return new Promise((fertig) => {
    const d = $('frage');
    $('frage-titel').textContent = titel;
    $('frage-text').textContent = text;
    $('frage-ja').textContent = ja || 'Ja';
    d.returnValue = '';
    d.addEventListener('close', () => fertig(d.returnValue === 'ja'), { once: true });
    d.showModal();
  });
}

// ---------------------------------------------------------------- Anmeldung

function zeigeAnmeldung() {
  stoppeTakt();
  $('app').hidden = true;
  $('anmeldung').hidden = false;
  $('passwort').value = '';
  $('passwort').focus();
}

async function zeigeApp() {
  $('anmeldung').hidden = true;
  $('app').hidden = false;
  wechsle(location.hash.slice(1) ? decodeURIComponent(location.hash.slice(1)) : 'übersicht');
  starteTakt();
  starteLive();
}

$('anmeldeformular').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  if (!$('passwort').value) { $('anmeldefehler').textContent = 'Passwort eingeben.'; return; }
  const knopf = ev.submitter;
  knopf.disabled = true;
  $('anmeldefehler').textContent = '';
  try {
    const r = await api('anmelden', { passwort: $('passwort').value, merken: $('merken').checked ? 'ja' : 'nein' });
    zustand.csrf = r.csrf;
    $('passwort').value = '';
    zeigeApp();
  } catch (e) {
    $('anmeldefehler').textContent = e.message;
  } finally {
    knopf.disabled = false;
  }
});

$('abmelden').addEventListener('click', async () => {
  try { await api('abmelden', {}); } catch (e) { /* Sitzung ist ohnehin weg */ }
  zustand.csrf = '';
  zeigeAnmeldung();
});

// ---------------------------------------------------------------- Reiter

// Drei Bereiche (Wunsch 2026-12-06: „das eine ist System, das andere Minecraft, dann MCP“), je mit eigenen Seiten.
// Die Seiten behalten ihre alten Namen, damit Lesezeichen wie #konsole weiter funktionieren.
const BEREICHE = {
  system: [['übersicht', 'Übersicht'], ['bilanz', 'Wochenbilanz'], ['server', 'Dienste & Updates'], ['speicher', 'Speicher'], ['automatik', 'Automatik'], ['test', 'Sicherheit'], ['logbuch', 'Logbuch']],
  minecraft: [['leitstand', 'Leitstand'], ['leistung', 'Leistung'], ['schutz', 'Schutz'], ['spielerbuch', 'Spielerbuch'], ['minecraft', 'Server & Spieler'], ['konsole', 'Konsole'], ['fehlerbild', 'Fehlerbild'],
    ['eigenschaften', 'server.properties'], ['plugin', 'Plugin'], ['plugins', 'Plugins'], ['mods', 'Mods'], ['knoten', 'Knoten']],
  werkstatt: [['notizen', 'Notizen'], ['aufgaben', 'Aufgaben'], ['ablage', 'Ablage'], ['downloads', 'Downloads'],
    ['erreichbarkeit', 'Erreichbarkeit']],
  mcp: [['mcp', 'MCP-Zugänge'], ['ki', 'KI'], ['ausbau', 'Ausbau'], ['api', 'API-Tester']],
  konto: [['konto', 'Konto']],
};
const zuletzt = { system: 'übersicht', minecraft: 'leitstand', werkstatt: 'notizen', mcp: 'mcp', konto: 'konto' };

function bereichVon(seite) {
  return Object.keys(BEREICHE).find((g) => BEREICHE[g].some(([s]) => s === seite)) || 'system';
}

for (const b of document.querySelectorAll('[data-gruppe]')) {
  b.addEventListener('click', () => wechsle(zuletzt[b.dataset.gruppe]));
}
$('konto-knopf').addEventListener('click', () => wechsle('konto'));

function wechsle(name) {
  if (!document.querySelector('[data-seite="' + CSS.escape(name) + '"]')) name = 'übersicht';
  zustand.reiter = name;
  history.replaceState(null, '', '#' + encodeURIComponent(name));
  const gruppe = bereichVon(name);
  zuletzt[gruppe] = name;
  for (const b of document.querySelectorAll('[data-gruppe]')) {
    b.classList.toggle('aktiv', b.dataset.gruppe === gruppe);
    b.setAttribute('aria-selected', String(b.dataset.gruppe === gruppe));
    b.tabIndex = b.dataset.gruppe === gruppe ? 0 : -1;
  }
  $('konto-knopf').classList.toggle('aktiv', gruppe === 'konto');
  const unter = $('unterreiter');
  unter.replaceChildren(...BEREICHE[gruppe].map(([seite, text]) => el('button', {
    role: 'tab', class: seite === name ? 'aktiv' : '', text, onclick: () => wechsle(seite),
    'aria-selected': String(seite === name), tabindex: seite === name ? '0' : '-1', 'aria-controls': 'inhalt',
  })));
  const aktiv = unter.querySelector('.aktiv');
  if (aktiv && aktiv.scrollIntoView && unter.scrollWidth > unter.clientWidth) aktiv.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  unter.hidden = BEREICHE[gruppe].length < 2;
  for (const s of document.querySelectorAll('[data-seite]')) s.hidden = s.dataset.seite !== name;
  if (name === 'konsole') { starteLog(); $('befehl').focus(); } else { stoppeLog(); }
  // Seltener Takt auf anderen Seiten (starteTakt): beim Wechsel auf eine Statusseite sofort frische Werte statt bis zu 15 s alter.
  if (STATUS_SEITEN.has(name) && zustand.csrf) ladeÜbersicht();
  if (name === 'minecraft') ladeSicherungen();
  if (name === 'server') { ladePakete(false); if (!$('journal').textContent) ladeJournal(); }
  if (name === 'plugin' && !einstellung.einträge.length) ladeEinstellungen();
  if (name === 'mods') ladeMods();
  if (name === 'knoten') ladeKnoten();
  if (name === 'ki') { ladeKi(); ladeClaudeBaumeister(); }
  if (name === 'konto' || name === 'mcp') ladeKonto();
  if (name === 'konto') ladeSicherheit();
  if (name === 'mcp') ladeMcpHilfe();
  if (name === 'leitstand') starteLeitstand();
  if (name === 'leistung') starteLeistung();
  if (name === 'schutz') ladeSchutz();
  if (name === 'ausbau') starteAusbau();
  if (name === 'downloads') starteDownloads();
  if (name === 'spielerbuch') ladeSpielerbuch();
  if (name === 'automatik') ladeAutomatik();
  if (name === 'plugins') ladePlugins();
  if (name === 'übersicht') { ladeVerlauf(); ladeAktivität(); ladeHeute(); }
  if (name === 'speicher') ladeSpeicher(false);
  if (name === 'bilanz') ladeBilanz();
  if (name === 'eigenschaften') ladeEigenschaften();
  if (name === 'fehlerbild') ladeFehlerbild();
  if (name === 'notizen') ladeNotizen();
  if (name === 'aufgaben') ladeAufgaben();
  if (name === 'ablage') ladeAblage();
  if (name === 'erreichbarkeit') ladeErreichbarkeit();
  if (name === 'logbuch') ladeLogbuch();
}

// ---------------------------------------------------------------- Tastatur (2026-12-13)

// Reiterleisten mit Pfeiltasten (WAI-ARIA Tabs): Links/Rechts wandern und öffnen, Pos1/Ende springen. Vorher musste
// man sich mit Tab durch bis zu zwölf Unterreiter hangeln.
document.addEventListener('keydown', (ev) => {
  const leiste = ev.target.closest && ev.target.closest('[role="tablist"]');
  if (!leiste || !['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(ev.key)) return;
  const reiter = [...leiste.querySelectorAll('[role="tab"]')].filter((x) => !x.hidden);
  const i = reiter.indexOf(ev.target);
  if (i < 0) return;
  ev.preventDefault();
  const j = ev.key === 'Home' ? 0 : ev.key === 'End' ? reiter.length - 1 : (i + (ev.key === 'ArrowRight' ? 1 : -1) + reiter.length) % reiter.length;
  reiter[j].click();
  const neu = [...leiste.querySelectorAll('[role="tab"]')].filter((x) => !x.hidden)[j];
  if (neu) neu.focus();
});

function inEingabe(t) {
  return t && (t.isContentEditable || ['INPUT', 'TEXTAREA', 'SELECT'].includes(t.tagName));
}

// Kurzbefehle: ? zeigt die Hilfe, Alt+1…4 wechselt den Bereich. Nicht in Eingabefeldern, nicht über Dialogen.
document.addEventListener('keydown', (ev) => {
  if ($('app').hidden || document.querySelector('dialog[open]')) return;
  if (ev.key === '?' && !inEingabe(ev.target)) { ev.preventDefault(); $('hilfe').showModal(); return; }
  if (ev.altKey && !ev.ctrlKey && /^[1-4]$/.test(ev.key)) {
    ev.preventDefault();
    const g = ['system', 'minecraft', 'werkstatt', 'mcp'][Number(ev.key) - 1];
    wechsle(zuletzt[g]);
    const t = document.querySelector('[data-gruppe="' + g + '"]');
    if (t) t.focus();
  }
});
$('hilfe-zu').addEventListener('click', () => $('hilfe').close());
$('hilfe-knopf').addEventListener('click', () => $('hilfe').showModal());

// ---------------------------------------------------------------- Takt

// Seiten, die Zustand aus /api/status zeigen (Rechner, Dienste, Minecraft, Spieler online). Vorher fragte jeder offene
// Tab alle 5 s nach – auch auf Notizen oder Konto, wo nur die Planleiste davon lebt. Jede Abfrage startet auf dem
// Celeron systemctl und fragt RCON und den Statusping. Jetzt: 5 s nur hier und solange ein Neustart angesetzt ist
// (Countdown), sonst 15 s. Wer eine Seite ergänzt, die Statuswerte zeigt, trägt sie hier ein.
const STATUS_SEITEN = new Set(['übersicht', 'minecraft', 'server', 'leitstand']);
let taktZähler = 0;

function starteTakt() {
  stoppeTakt();
  ladeÜbersicht();
  zustand.timer = setInterval(() => {
    if (document.hidden) return;
    taktZähler++;
    if (STATUS_SEITEN.has(zustand.reiter) || !$('planleiste').hidden || taktZähler % 3 === 0) ladeÜbersicht();
    // Ampeln und Vergleich ändern sich langsam: auf der Übersicht jede Minute statt nur beim Seitenwechsel.
    if (zustand.reiter === 'übersicht' && taktZähler % 12 === 0) ladeHeute();
  }, 5000);
}

function stoppeTakt() {
  clearInterval(zustand.timer);
  stoppeLog();
}

document.addEventListener('visibilitychange', () => { if (!document.hidden && !$('app').hidden) ladeÜbersicht(); });

async function ladeÜbersicht() {
  let d;
  try { d = await api('status'); } catch (e) { return; }
  zustand.letzteÜbersicht = d;
  zeigeRechner(d.rechner, d.neustart_nötig);
  zeigeMinecraft(d.minecraft, d.dienste);
  zeigeOnline(d.minecraft);
  zeigeDienste(d.dienste, d.relay);
  zeigePlan(d.plan);
  zeigeWartung(d.wartung);
}

// ---------------------------------------------------------------- Anzeige

function bytes(n) {
  if (n == null || n < 0) return '–';
  const e = ['B', 'KB', 'MB', 'GB', 'TB'];
  let i = 0;
  let v = n;
  while (v >= 1024 && i < e.length - 1) { v /= 1024; i++; }
  return v.toLocaleString('de-DE', { maximumFractionDigits: v < 10 && i > 0 ? 1 : 0 }) + ' ' + e[i];
}

function dauer(s) {
  if (s == null || s < 0) return '–';
  const t = Math.floor(s / 86400);
  const h = Math.floor((s % 86400) / 3600);
  const m = Math.floor((s % 3600) / 60);
  if (t > 0) return t + ' T ' + h + ' h';
  if (h > 0) return h + ' h ' + m + ' min';
  return m + ' min';
}

function zahl(v, stellen) {
  if (v == null || v < 0) return '–';
  return Number(v).toLocaleString('de-DE', { minimumFractionDigits: stellen, maximumFractionDigits: stellen });
}

function zeit(ms) {
  if (!ms) return '–';
  return new Date(ms).toLocaleString('de-DE', { dateStyle: 'short', timeStyle: 'medium' });
}

function kurve(svg, werte, max) {
  svg.replaceChildren();
  const pkt = werte.filter((v) => v != null && v >= 0);
  if (pkt.length < 2) return;
  const n = werte.length;
  let pfad = '';
  werte.forEach((v, i) => {
    const x = (i / (n - 1)) * 300;
    const y = 58 - (Math.max(0, Math.min(max, v < 0 ? 0 : v)) / max) * 56;
    pfad += (i === 0 ? 'M' : 'L') + x.toFixed(1) + ' ' + y.toFixed(1) + ' ';
  });
  const ns = 'http://www.w3.org/2000/svg';
  const fläche = document.createElementNS(ns, 'path');
  fläche.setAttribute('d', pfad + 'L300 60 L0 60 Z');
  fläche.setAttribute('class', 'fläche');
  const linie = document.createElementNS(ns, 'path');
  linie.setAttribute('d', pfad);
  linie.setAttribute('class', 'linie');
  svg.append(fläche, linie);
}

function zeigeRechner(r, neustartNötig) {
  $('cpu').textContent = zahl(r.cpu_prozent, 0);
  const ramProzent = r.ram_gesamt > 0 ? 100 * (r.ram_gesamt - r['ram_verfügbar']) / r.ram_gesamt : -1;
  $('ram').textContent = zahl(ramProzent, 0);
  $('ram-text').textContent = bytes(r.ram_gesamt - r['ram_verfügbar']) + ' von ' + bytes(r.ram_gesamt)
    + ' · Swap ' + bytes(r.swap_gesamt - r.swap_frei) + ' von ' + bytes(r.swap_gesamt);
  $('last').textContent = 'Last ' + (r.last || []).map((v) => zahl(v, 2)).join(' · ') + ' bei ' + r.kerne + ' Kernen';
  const v = r.verlauf || [];
  kurve($('cpu-kurve'), v.map((p) => p[1]), 100);
  kurve($('ram-kurve'), v.map((p) => p[2]), 100);
  $('rechnername').textContent = r.rechnername || '–';
  $('titel').textContent = r.rechnername ? 'Server-Dashboard · ' + r.rechnername : 'Server-Dashboard';
  document.title = (r.rechnername || 'Server') + ' – Dashboard';
  $('system').textContent = r.system || '–';
  $('kernel').textContent = r.kernel || '–';
  $('laufzeit').textContent = dauer(r.laufzeit_s);
  $('netz').textContent = '↓ ' + bytes(r.netz_rx_s) + '/s · ↑ ' + bytes(r.netz_tx_s) + '/s';
  const t = (r.temperaturen || []).map((x) => x.name + ' ' + zahl(x.grad, 0) + ' °C');
  $('temperatur').textContent = t.length ? t.join(' · ') : '–';
  $('neustart-nötig').hidden = !neustartNötig;
  const p = $('platten');
  p.replaceChildren();
  for (const d of r.platten || []) {
    const belegt = d.gesamt - d.frei;
    const prozent = d.gesamt > 0 ? (100 * belegt) / d.gesamt : 0;
    p.append(el('div', { class: 'zeile' }, el('strong', { text: d.pfad }),
      el('span', { class: 'neben', text: bytes(d.frei) + ' frei von ' + bytes(d.gesamt) })));
    const b = el('div', { class: 'balken' + (prozent > 90 ? ' fehler' : prozent > 75 ? ' warn' : '') });
    const füllung = el('div');
    füllung.style.width = prozent.toFixed(1) + '%';
    b.append(füllung);
    p.append(b);
  }
}

function dienst(dienste, id) {
  return (dienste || []).find((d) => d.Id === id) || {};
}

function zeigeMinecraft(mc, dienste) {
  const unit = dienst(dienste, 'minecraft.service');
  const status = $('mc-status');
  let art = 'fehler';
  let text = 'aus';
  if (mc.erreichbar) { art = 'ok'; text = 'online'; } else if (unit.ActiveState === 'active') {
    art = 'warn'; text = 'startet …';
  } else if (unit.ActiveState === 'activating' || unit.ActiveState === 'deactivating') {
    art = 'warn'; text = unit.ActiveState === 'activating' ? 'startet …' : 'stoppt …';
  }
  status.textContent = text;
  status.className = 'marke-status ' + art;
  $('mc-spieler').textContent = mc.erreichbar ? mc.online : '–';
  $('mc-max').textContent = mc.erreichbar ? ' / ' + mc.max : '';
  const tps = mc.tps && mc.tps.length ? 'TPS ' + mc.tps.map((v) => zahl(v, 1)).join(' · ') : '';
  $('mc-tps').textContent = [mc.fassung, tps, mc.erreichbar ? mc.antwort_ms + ' ms' : ''].filter(Boolean).join(' · ');
  const namen = $('mc-namen');
  namen.replaceChildren(...(mc.spieler || []).map((n) => el('li', { text: n })));

  // Minecraft-Reiter
  const tb = $('spielertabelle');
  tb.replaceChildren();
  for (const n of mc.spieler || []) {
    tb.append(el('tr', null,
      el('td', { text: n }),
      el('td', { class: 'rechts' },
        el('button', { class: 'klein', text: 'Kick', onclick: (e) => spieler(e.target, 'kick', n) }),
        el('button', { class: 'klein', text: 'OP', onclick: (e) => spieler(e.target, 'op', n) }),
        el('button', { class: 'klein', text: 'De-OP', onclick: (e) => spieler(e.target, 'deop', n) }),
        el('button', { class: 'klein gefahr', text: 'Bann', onclick: (e) => spieler(e.target, 'ban', n) }))));
  }
  $('spieler-leer').hidden = (mc.spieler || []).length > 0;
  $('mc-start').disabled = unit.ActiveState === 'active' || unit.ActiveState === 'activating';
  const hinweis = $('konsole-hinweis');
  if (!mc.rcon) {
    hinweis.textContent = 'RCON ist nicht eingerichtet: Das Log läuft mit, Befehle gehen erst nach dem Einrichten.';
    hinweis.hidden = false;
  } else if (mc.rcon_ok === false) {
    hinweis.textContent = 'RCON antwortet nicht: ' + (mc.rcon_grund || '') + ' (wirkt nach dem nächsten Neustart des Servers).';
    hinweis.hidden = false;
  } else {
    hinweis.hidden = true;
  }
  const timer = dienst(dienste, 'minecraft-backup.timer');
  const next = Number(String(timer.NextElapseUSecRealtime || '').replace('@', '')) * 1000;
  $('sicherung-zeitplan').textContent = next > 0 ? 'Nächste automatische Sicherung: ' + zeit(next) : '';
}

function zustandText(d) {
  if (!d.ActiveState) return 'unbekannt';
  return d.ActiveState + (d.SubState && d.SubState !== d.ActiveState ? ' (' + d.SubState + ')' : '');
}

function zustandArt(d) {
  if (d.ActiveState === 'active') return 'ok';
  if (d.ActiveState === 'failed') return 'fehler';
  if (d.ActiveState === 'activating' || d.ActiveState === 'deactivating' || d.ActiveState === 'reloading') return 'warn';
  return '';
}

function seit(d) {
  const s = Number(String(d.ActiveEnterTimestamp || '').replace('@', ''));
  return s > 0 ? zeit(s * 1000) : '–';
}

function zeigeDienste(dienste, relay) {
  const kurz = $('dienste-kurz');
  kurz.replaceChildren();
  const tb = $('diensttabelle');
  tb.replaceChildren();
  const auswahl = $('journal-dienst');
  const gewählt = auswahl.value;
  if (!auswahl.options.length) {
    for (const d of dienste || []) auswahl.append(el('option', { value: d.Id, text: d.Id }));
    auswahl.append(el('option', { value: 'baumeister-dashboard-pakete.service', text: 'Updates (apt)' }));
    if (gewählt) auswahl.value = gewählt;
  }
  for (const d of dienste || []) {
    kurz.append(el('li', null, el('span', { class: 'punkt ' + zustandArt(d) }), d.Id.replace(/\.service$/, ''),
      el('span', { class: 'zustand', text: zustandText(d) })));
    const aktionen = el('td', { class: 'rechts' });
    aktionen.append(el('button', { class: 'klein leise', text: 'Protokoll', onclick: () => {
      $('journal-dienst').value = d.Id; ladeJournal(); $('journal').scrollIntoView({ behavior: 'smooth' });
    } }));
    if (d.Id === 'baumeister-relay.service') {
      aktionen.append(el('button', { class: 'klein warnung', text: 'Neu starten', onclick: async (e) => {
        if (await frage('Relay neu starten?', 'Verbundene Baumeister-Apps verlieren kurz die Verbindung und melden sich neu an.')) {
          aktion(e.target, async () => (await api('dienst', { dienst: 'baumeister-relay', aktion: 'restart' })).antwort || 'Relay neu gestartet.');
        }
      } }));
    }
    const speicher = Number(d.MemoryCurrent);
    tb.append(el('tr', null,
      el('td', null, el('strong', { text: d.Id }), el('div', { class: 'neben', text: d.Description || '' })),
      el('td', null, el('span', { class: 'punkt ' + zustandArt(d) }), ' ', zustandText(d)),
      el('td', { text: seit(d) }),
      el('td', { text: speicher > 0 && speicher < 1e15 ? bytes(speicher) : '–' }),
      el('td', { text: d.NRestarts || '0' }),
      aktionen));
  }
  const app = relay && relay.app;
  $('relay').textContent = relay && relay.fehler ? 'Relay: ' + relay.fehler
    : 'Relay: ' + (app && app !== '-' ? 'App „' + app + '“ verbunden' : 'keine App verbunden');
}

function zeigePlan(plan) {
  const leiste = $('planleiste');
  if (plan && plan.art) {
    leiste.hidden = false;
    $('plantext').textContent = plan.text + ' in ' + plan.rest_s + ' s (angesetzt von ' + plan.von + ').';
  } else {
    leiste.hidden = true;
  }
}

$('planabbrechen').addEventListener('click', (e) => aktion(e.target, async () => {
  await api('plan/abbrechen', {});
  ladeÜbersicht();
  return 'Abgebrochen.';
}));

// ---------------------------------------------------------------- Minecraft-Aktionen

async function plane(knopf, ziel, art, vorlauf, titel, text) {
  if (!await frage(titel, text, 'Ja, ' + (art === 'stopp' ? 'stoppen' : 'neu starten'))) return;
  await aktion(knopf, async () => {
    await api('plan', { ziel, aktion: art, vorlauf });
    ladeÜbersicht();
    return Number(vorlauf) > 0 ? 'Geplant – wird im Spiel angesagt.' : 'Ausgelöst.';
  });
}

$('mc-neustart').addEventListener('click', (e) => {
  const v = $('mc-vorlauf').value;
  plane(e.target, 'minecraft', 'neustart', v, 'Minecraft-Server neu starten?',
    'Alle Spieler werden getrennt. Der Start dauert etwa eine Minute.');
});
$('mc-stopp').addEventListener('click', (e) => {
  const v = $('mc-vorlauf').value;
  plane(e.target, 'minecraft', 'stopp', v, 'Minecraft-Server stoppen?',
    'Der Server bleibt aus, bis ihn jemand wieder startet.');
});
$('mc-start').addEventListener('click', (e) => aktion(e.target, async () => {
  await api('dienst', { dienst: 'minecraft', aktion: 'start' });
  ladeÜbersicht();
  return 'Start ausgelöst.';
}));
$('rechner-neustart').addEventListener('click', (e) => {
  plane(e.target, 'rechner', 'neustart', $('rechner-vorlauf').value, 'Ganzen Server neu starten?',
    'Minecraft, Relay und Dashboard sind für ein bis zwei Minuten weg. Das Dashboard meldet sich danach von selbst wieder.');
});

async function spieler(knopf, art, name) {
  if ((art === 'ban' || art === 'op') && !await frage(art === 'ban' ? name + ' bannen?' : name + ' zum Operator machen?',
    art === 'ban' ? 'Der Spieler kommt nicht mehr auf den Server, bis der Bann aufgehoben wird.'
      : 'Operatoren dürfen alle Befehle ausführen.')) return;
  await aktion(knopf, async () => {
    const r = await api('spieler', { aktion: art, name });
    ladeÜbersicht();
    return r.antwort || 'Erledigt.';
  });
}

$('spielerformular').addEventListener('submit', (ev) => {
  ev.preventDefault();
  spieler(ev.submitter, $('spieleraktion').value, $('spielername').value.trim());
});

$('nachrichtformular').addEventListener('submit', (ev) => {
  ev.preventDefault();
  aktion(ev.submitter, async () => {
    await api('nachricht', { text: $('nachricht').value });
    $('nachricht').value = '';
    return 'Gesendet.';
  });
});

async function ladeSicherungen() {
  let d;
  try { d = await api('sicherungen'); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  const tb = $('sicherungstabelle');
  tb.replaceChildren();
  const liste = (d.sicherungen || []).slice().sort((a, b) => b.zeit_s - a.zeit_s);
  for (const s of liste) {
    tb.append(el('tr', null, el('td', { text: s.name }), el('td', { text: bytes(s.bytes) }),
      el('td', { text: zeit(s.zeit_s * 1000) })));
  }
  if (!liste.length) tb.append(el('tr', null, el('td', { colspan: '3', class: 'neben', text: 'Keine Sicherungen gefunden.' })));
}

$('sicherung-jetzt').addEventListener('click', (e) => aktion(e.target, async () => {
  const r = await api('sicherung', {});
  setTimeout(ladeSicherungen, 15000);
  return r.antwort;
}));

// ---------------------------------------------------------------- Konsole

function starteLog() {
  stoppeLog();
  holeLog();
  zustand.logTimer = setInterval(() => { if (!document.hidden) holeLog(); }, 2000);
}

function stoppeLog() {
  clearInterval(zustand.logTimer);
  zustand.logTimer = null;
}

async function holeLog() {
  let d;
  try { d = await api('log?ab=' + zustand.logVersatz); } catch (e) { return; }
  if (d.neu) zustand.logZeilen = [];
  zustand.logVersatz = d.versatz;
  for (const z of d.zeilen) zustand.logZeilen.push({ text: z, art: logArt(z) });
  if (zustand.logZeilen.length > 2000) zustand.logZeilen.splice(0, zustand.logZeilen.length - 2000);
  if (d.neu || d.zeilen.length) zeichneLog();
}

function logArt(z) {
  if (/\/(ERROR|FATAL)\]/.test(z)) return 'e';
  if (/\/WARN\]/.test(z)) return 'w';
  return '';
}

function zeichneLog() {
  const pre = $('log');
  const filter = $('logfilter').value.toLowerCase();
  const frag = document.createDocumentFragment();
  for (const z of zustand.logZeilen) {
    if (filter && !z.text.toLowerCase().includes(filter)) continue;
    frag.append(el('span', { class: z.art, text: z.text + '\n' }));
  }
  pre.replaceChildren(frag);
  if ($('autoscroll').checked) pre.scrollTop = pre.scrollHeight;
}

$('logfilter').addEventListener('input', zeichneLog);

$('konsolenformular').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  const eingabe = $('befehl');
  const befehl = eingabe.value.trim();
  if (!befehl) return;
  zustand.verlauf.push(befehl);
  if (zustand.verlauf.length > 100) zustand.verlauf.shift();
  zustand.verlaufPos = zustand.verlauf.length;
  eingabe.value = '';
  zustand.logZeilen.push({ text: '> ' + befehl, art: 'ich' });
  try {
    const r = await api('konsole', { befehl });
    zustand.logZeilen.push({ text: r.antwort ? r.antwort : '(keine Antwort)', art: 'antwort' });
  } catch (e) {
    zustand.logZeilen.push({ text: e.message, art: 'e' });
  }
  zeichneLog();
});

$('befehl').addEventListener('keydown', (ev) => {
  if (ev.key !== 'ArrowUp' && ev.key !== 'ArrowDown') return;
  ev.preventDefault();
  const v = zustand.verlauf;
  if (!v.length) return;
  zustand.verlaufPos = Math.max(0, Math.min(v.length, zustand.verlaufPos + (ev.key === 'ArrowUp' ? -1 : 1)));
  $('befehl').value = v[zustand.verlaufPos] || '';
});

// ---------------------------------------------------------------- Server

async function ladeJournal() {
  const dienstName = $('journal-dienst').value;
  if (!dienstName) return;
  await aktion($('journal-laden'), async () => {
    const d = await api('journal?dienst=' + encodeURIComponent(dienstName) + '&zeilen=' + $('journal-zeilen').value);
    const pre = $('journal');
    pre.replaceChildren(...d.zeilen.map((z) => el('span', { class: /error|fehler|failed/i.test(z) ? 'e' : '', text: z + '\n' })));
    pre.scrollTop = pre.scrollHeight;
    $('journal-titel').textContent = dienstName;
  });
}

$('journal-laden').addEventListener('click', ladeJournal);

async function ladePakete(neu) {
  let d;
  try { d = neu ? await api('pakete', { aktion: 'neu-lesen' }) : await api('pakete'); } catch (e) {
    if (e.status !== 401) melde(e.message, true);
    return;
  }
  const tb = $('pakettabelle');
  tb.replaceChildren();
  for (const p of d.pakete || []) {
    tb.append(el('tr', null, el('td', { text: p.name }), el('td', { text: p.alt }), el('td', { text: p.neu })));
  }
  const n = (d.pakete || []).length;
  const job = d.auftrag || {};
  let text = n === 0 ? 'Alles aktuell (laut letzter Paketliste).' : n + ' Pakete können aktualisiert werden.';
  if (job.ActiveState === 'active' || job.ActiveState === 'activating') text += ' Ein Update-Auftrag läuft gerade.';
  else if (job.Result && job.Result !== 'success' && job.ActiveState === 'failed') text += ' Letzter Auftrag gescheitert – siehe Protokoll.';
  $('pakete-stand').textContent = text + ' Stand ' + zeit(d.stand_ms) + '.';
}

$('pakete-neu').addEventListener('click', () => ladePakete(true));
$('pakete-aktualisieren').addEventListener('click', (e) => aktion(e.target, async () => {
  const r = await api('pakete', { aktion: 'aktualisieren' });
  setTimeout(() => ladePakete(true), 20000);
  return r.antwort || 'Paketlisten werden geholt.';
}));
$('pakete-einspielen').addEventListener('click', async (e) => {
  if (!await frage('Updates einspielen?', 'apt-get upgrade läuft im Hintergrund (ohne Paketentfernungen). '
    + 'Den Fortschritt zeigt „Protokoll“. Ein Kernel-Update wirkt erst nach einem Neustart.', 'Einspielen')) return;
  aktion(e.target, async () => {
    const r = await api('pakete', { aktion: 'einspielen' });
    return r.antwort || 'Updates laufen.';
  });
});
$('pakete-protokoll').addEventListener('click', () => {
  $('journal-dienst').value = 'baumeister-dashboard-pakete.service';
  ladeJournal();
  $('journal').scrollIntoView({ behavior: 'smooth' });
});

// ---------------------------------------------------------------- Konto

$('passwortformular').addEventListener('submit', (ev) => {
  ev.preventDefault();
  if ($('pw-neu').value !== $('pw-neu2').value) { melde('Die beiden neuen Passwörter sind verschieden.', true); return; }
  aktion(ev.submitter, async () => {
    await api('passwort', { alt: $('pw-alt').value, neu: $('pw-neu').value });
    for (const id of ['pw-alt', 'pw-neu', 'pw-neu2']) $(id).value = '';
    return 'Passwort geändert.';
  });
});

// ---------------------------------------------------------------- Plugin

for (const b of document.querySelectorAll('[data-plugin]')) {
  b.addEventListener('click', async () => {
    if (b.dataset.plugin.startsWith('stadtleben') && !await frage('Stadtleben umschalten?',
      'Schaltet die Dorfbewohner des Plugins ' + (b.dataset.plugin.endsWith('an') ? 'ein.' : 'aus.'))) return;
    await aktion(b, async () => {
      const r = await api('plugin/aktion', { aktion: b.dataset.plugin });
      const pre = $('plugin-antwort');
      pre.hidden = false;
      pre.textContent = r.antwort || '(keine Antwort)';
      return null;
    });
  });
}

const einstellung = { stand: '', einträge: [], geändert: new Map() };

async function ladeEinstellungen() {
  let d;
  try { d = await api('plugin/einstellungen'); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  einstellung.stand = d.stand;
  einstellung.einträge = d['einträge'];
  einstellung.geändert.clear();
  const bereich = $('einstellung-bereich');
  const alt = bereich.value;
  const bereiche = [...new Set(einstellung.einträge.map((e) => e.pfad.split('.')[0]))];
  bereich.replaceChildren(el('option', { value: '', text: 'alle Bereiche' }),
    ...bereiche.map((b) => el('option', { value: b, text: b })));
  bereich.value = bereiche.includes(alt) ? alt : '';
  zeichneEinstellungen();
}

function zeichneEinstellungen() {
  const box = $('einstellungen');
  const filter = $('einstellung-filter').value.toLowerCase();
  const bereich = $('einstellung-bereich').value;
  box.replaceChildren();
  let gezeigt = 0;
  for (const e of einstellung.einträge) {
    if (bereich && !e.pfad.startsWith(bereich + '.') && e.pfad !== bereich) continue;
    if (filter && !e.pfad.toLowerCase().includes(filter) && !e.hilfe.toLowerCase().includes(filter)) continue;
    if (++gezeigt > 300) break;
    let feld;
    const wert = einstellung.geändert.has(e.pfad) ? einstellung.geändert.get(e.pfad) : e.wert;
    if (e.typ === 'bool') {
      feld = el('select', null, el('option', { value: 'true', text: 'an (true)' }),
        el('option', { value: 'false', text: 'aus (false)' }));
      feld.value = wert;
    } else {
      feld = el('input', { value: wert, inputmode: e.typ === 'ganz' || e.typ === 'komma' ? 'decimal' : 'text' });
    }
    feld.addEventListener('change', () => {
      if (feld.value === e.wert) einstellung.geändert.delete(e.pfad); else einstellung.geändert.set(e.pfad, feld.value);
      zeile.classList.toggle('geändert', einstellung.geändert.has(e.pfad));
      zeigeÄnderungen();
    });
    const zeile = el('div', { class: 'einstellung' + (einstellung.geändert.has(e.pfad) ? ' geändert' : '') },
      el('div', null, el('code', { text: e.pfad }), el('small', { class: 'neben', text: '  ' + e.typ }),
        e.hilfe ? el('p', { class: 'neben', text: e.hilfe }) : null),
      feld);
    box.append(zeile);
  }
  if (!gezeigt) box.append(el('p', { class: 'neben', text: 'Nichts gefunden.' }));
  zeigeÄnderungen();
}

function zeigeÄnderungen() {
  const n = einstellung.geändert.size;
  $('einstellung-geändert').textContent = n ? n + ' geändert' : '';
  $('einstellung-speichern').disabled = n === 0;
}

$('einstellung-filter').addEventListener('input', zeichneEinstellungen);
$('einstellung-bereich').addEventListener('change', zeichneEinstellungen);
$('einstellung-speichern').addEventListener('click', async (ev) => {
  const liste = [...einstellung.geändert].map(([k, v]) => k + ' = ' + v).join('\n');
  if (!await frage('Einstellungen speichern?', liste + '\n\nconfig.yml wird gesichert, ersetzt und neu geladen. '
    + 'Lehnt das Plugin die Datei ab, kommt die alte zurück.', 'Speichern')) return;
  const felder = { stand: einstellung.stand };
  for (const [k, v] of einstellung.geändert) felder['w.' + k] = v;
  await aktion(ev.target, async () => {
    const r = await api('plugin/einstellungen', felder);
    const pre = $('plugin-antwort');
    pre.hidden = false;
    pre.textContent = r.antwort || 'Gespeichert.';
    await ladeEinstellungen();
    return 'Gespeichert und neu geladen.';
  });
});

// ---------------------------------------------------------------- Mods

async function ladeMods() {
  let d;
  try { d = await api('mods'); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  $('mods-kopf').textContent = d.kopf || 'Keine Modliste im Ordner plugins/Baumeister/modpaket/.';
  $('modtabelle').replaceChildren(...(d.mods || []).map((m) => el('tr', null,
    el('td', { text: m.datei }), el('td', { text: m.quelle }), el('td', { text: m.fassung }))));
  $('moddateien').replaceChildren(...(d.dateien || []).sort((a, b) => b.zeit_s - a.zeit_s).map((f) => el('tr', null,
    el('td', { text: f.name }), el('td', { text: bytes(f.bytes) }), el('td', { text: zeit(f.zeit_s * 1000) }))));
  const dl = d.download || {};
  $('mods-download').textContent = (dl.an ? 'Freigegeben' : 'Gesperrt') + ' – ' + (dl.https ? 'https' : 'http') + '://'
    + (dl.adresse || '?') + ':' + dl.port + '. Spieler holen sich ihren Link im Spiel mit /mods.';
  $('mods-an').disabled = !!dl.an;
  $('mods-aus').disabled = !dl.an;
}

async function setzeEinstellung(knopf, pfad, wert, titel) {
  if (!await frage(titel, pfad + ' = ' + wert, 'Ja')) return;
  await aktion(knopf, async () => {
    const d = await api('plugin/einstellungen');
    const r = await api('plugin/einstellungen', { stand: d.stand, ['w.' + pfad]: wert });
    ladeMods();
    return r.antwort ? 'Gespeichert. ' + r.antwort.split('\n')[0] : 'Gespeichert.';
  });
}

$('mods-an').addEventListener('click', (e) => setzeEinstellung(e.target, 'mods.download.an', 'true', 'Mod-Download freigeben?'));
$('mods-aus').addEventListener('click', (e) => setzeEinstellung(e.target, 'mods.download.an', 'false', 'Mod-Download sperren?'));
$('modlinkformular').addEventListener('submit', (ev) => {
  ev.preventDefault();
  aktion(ev.submitter, async () => {
    const r = await api('mods/link', { name: $('modlink-name').value.trim() });
    const pre = $('modlink');
    pre.hidden = false;
    pre.textContent = r.antwort;
    return null;
  });
});

// ---------------------------------------------------------------- Knoten

async function ladeKnoten() {
  let d;
  try { d = await api('knoten'); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  const s = d.summe || {};
  $('kn-rechner').textContent = s.rechner;
  $('kn-text').textContent = s.knoten + ' davon Mitspieler-Knoten, ' + s.laufend + ' Aufträge laufen gerade';
  $('kn-leistung').textContent = zahl(s.leistung_tps, 1);
  $('kn-plätze').textContent = s['plätze'] + ' Plätze gleichzeitig';
  $('kn-verbunden').replaceChildren(...(d.verbunden || []).map((c) => el('tr', null,
    el('td', { text: c.app }), el('td', { text: c.klasse === 'knoten' ? 'Mitspieler-Knoten' : 'eigene App' }),
    el('td', { text: c.geraet || '–' }), // umlaut-ok: Feldname der Relay-Statusdatei el('td', { text: (c.laufend || 0) + ' / ' + (c.max || 0) }),
    el('td', { text: c.erledigt || '0' }), el('td', { text: (c.leistung_tps || '–') + ' T/s' }),
    el('td', { text: c.seit ? zeit(Date.parse(c.seit)) : '–' }))));
  if (!(d.verbunden || []).length) $('kn-verbunden').append(el('tr', null, el('td', { colspan: '7', class: 'neben', text: 'Kein Rechner verbunden.' })));
  const knopf = (text, art, name, klasse) => el('button', { class: 'klein ' + klasse, text, onclick: async (e) => {
    if (!await frage('Knoten „' + name + '“ ' + text.toLowerCase() + '?', art === 'entziehen'
      ? 'Der PC rechnet nicht mehr mit; sein Fingerabdruck landet wieder bei den Anmeldungen.'
      : 'Der PC rechnet ab jetzt Baupläne von Spielern ohne Admin-Recht mit.')) return;
    aktion(e.target, async () => { const r = await api('knoten', { aktion: art, name }); ladeKnoten(); return r.antwort || 'Erledigt.'; });
  } });
  $('kn-frei').replaceChildren(...(d.freigegeben || []).map((n) => el('li', null, el('span', { class: 'punkt ok' }), n,
    el('span', { class: 'zustand' }, knopf('Entziehen', 'entziehen', n, 'gefahr')))));
  if (!(d.freigegeben || []).length) $('kn-frei').append(el('li', { class: 'neben', text: 'Keine.' }));
  $('kn-anmeldungen').replaceChildren(...(d.anmeldungen || []).map((n) => el('li', null, el('span', { class: 'punkt warn' }), n,
    el('span', { class: 'zustand' }, knopf('Freigeben', 'freigeben', n, 'ok')))));
  if (!(d.anmeldungen || []).length) $('kn-anmeldungen').append(el('li', { class: 'neben', text: 'Keine offenen Anmeldungen.' }));
  $('kn-statistik').replaceChildren(...(d.statistik || []).map((s2) => el('tr', null,
    el('td', { text: s2.name }), el('td', { text: s2.fertig }), el('td', { text: s2.nachgebessert }),
    el('td', { text: s2.verworfen }), el('td', { text: s2.token }),
    el('td', { text: Number(s2.millis) > 0 ? zahl(1000 * Number(s2.token) / Number(s2.millis), 1) : '–' }),
    el('td', { text: s2.serie }))));
}

// ---------------------------------------------------------------- KI

// Gespräch überlebt Seitenwechsel und Neuladen im selben Tab (sessionStorage, 2026-12-13) – vorher war es nach einem
// versehentlichen F5 weg, samt der Kosten, die es gekostet hat. Nur im Tab, nie auf dem Server.
const KI_SPEICHER = 'ki.verlauf';
const ki = { verlauf: (() => { try { return JSON.parse(sessionStorage.getItem(KI_SPEICHER) || '[]'); } catch (e) { return []; } })() };
function merkeKi() { try { sessionStorage.setItem(KI_SPEICHER, JSON.stringify(ki.verlauf.slice(-60))); } catch (e) { /* voll oder privat: dann eben nicht */ } }

async function ladeKi() {
  let d;
  try { d = await api('ki'); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  const c = d.claude || {};
  const st = c.stand || {};
  if (!c.eingerichtet) {
    $('ki-stand').textContent = 'Claude-Anbindung ist auf dem Server nicht eingerichtet (claude-anbindung/einrichten.sh).';
  } else if (!c.erreichbar) {
    $('ki-stand').textContent = c.grund || 'Claude-Anbindung antwortet nicht.';
  } else {
    $('ki-verbraucht').textContent = zahl(st.ausgegeben_eur, 2) + ' €';
    $('ki-limit').textContent = ' von ' + zahl(st.limit_eur, 0) + ' € im ' + st.monat;
    const p = st.limit_eur > 0 ? Math.min(100, 100 * st.ausgegeben_eur / st.limit_eur) : 0;
    $('ki-balken').style.width = p.toFixed(1) + '%';
    $('ki-balken').parentElement.className = 'balken' + (p > 90 ? ' fehler' : p > 70 ? ' warn' : '');
    $('ki-stand').textContent = (st['schlüssel'] ? 'Schlüssel hinterlegt' : 'Kein Schlüssel hinterlegt') + ' · '
      + st.anfragen + ' Anfragen diesen Monat · Kurs 1 USD = ' + zahl(st.kurs_usd_eur, 2) + ' €';
    zeichneTage(st.tage_eur || {});
  }
  const k = d.knoten || {};
  $('ki-ziel').options[1].textContent = 'Eigene Rechner (' + (k.rechner || 0) + ' verbunden, ' + zahl(k.leistung_tps, 1) + ' T/s)';
}

function zeichneKi() {
  const box = $('ki-verlauf');
  box.replaceChildren(...ki.verlauf.map((t) => el('div', { class: 'ki-nachricht ' + t.rolle },
    el('div', { class: 'ki-wer' }, t.rolle === 'user' ? 'Du' : (t.wer || 'KI'),
      t.rolle === 'assistant' ? el('button', { class: 'klein leise ki-kopieren', text: 'Kopieren', 'aria-label': 'Antwort kopieren', onclick: async () => {
        try { await navigator.clipboard.writeText(t.text); melde('Antwort kopiert.'); } catch (e) { melde('Kopieren nicht erlaubt – Text markieren und Strg+C.', true); }
      } }) : null),
    el('div', { class: 'ki-text', text: t.text }))));
  if (!ki.verlauf.length) box.append(el('p', { class: 'neben ki-leer', text: 'Noch keine Frage. Tipp: Enter sendet, Umschalt+Enter macht eine neue Zeile; das Gespräch bleibt in diesem Tab erhalten.' }));
  box.scrollTop = box.scrollHeight;
  $('ki-notiz').disabled = !ki.verlauf.length;
  merkeKi();
}
zeichneKi();
$('ki-frage').addEventListener('keydown', (ev) => {
  if (ev.key === 'Enter' && !ev.shiftKey && !ev.isComposing) { ev.preventDefault(); $('kiformular').requestSubmit(); }
});
$('ki-frage').addEventListener('input', () => {
  const n = $('ki-frage').value.length;
  $('ki-zähler').textContent = n > 500 ? n.toLocaleString('de-DE') + ' / 20.000 Zeichen' : '';
});
$('ki-notiz').addEventListener('click', (e) => aktion(e.target, async () => {
  const jetzt = new Date();
  const name = 'KI-Gespräch ' + jetzt.toISOString().slice(0, 10) + ' ' + String(jetzt.getHours()).padStart(2, '0') + '-' + String(jetzt.getMinutes()).padStart(2, '0');
  const text = '# ' + name + '\n\n' + ki.verlauf.map((t) => '## ' + (t.rolle === 'user' ? 'Frage' : 'Antwort' + (t.wer ? ' (' + t.wer + ')' : '')) + '\n\n' + t.text).join('\n\n') + '\n';
  await api('werkstatt/notiz', { projekt: 'dev01', name, text });
  return 'Als Notiz gespeichert: dev01 / ' + name;
}));

$('ki-ziel').addEventListener('change', () => {
  $('ki-modell').hidden = $('ki-ziel').value !== 'claude';
  $('ki-aufwand').hidden = $('ki-ziel').value !== 'claude';
});
$('ki-neu').addEventListener('click', () => { ki.verlauf = []; zeichneKi(); });
$('kiformular').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  const frageText = $('ki-frage').value.trim();
  if (!frageText) return;
  ki.verlauf.push({ rolle: 'user', text: frageText });
  $('ki-frage').value = '';
  zeichneKi();
  const knopf = ev.submitter;
  knopf.disabled = true;
  knopf.textContent = 'denkt …';
  try {
    const r = await api('ki/frage', {
      ziel: $('ki-ziel').value, modell: $('ki-modell').value, aufwand: $('ki-aufwand').value,
      verlauf: JSON.stringify(ki.verlauf.map((t) => ({ rolle: t.rolle, text: t.text }))),
    });
    const wer = r.modell + (r.kosten_eur != null ? ' · ' + zahl(r.kosten_eur, 4) + ' €' : '')
      + (r.rechner ? ' · ' + r.rechner : '') + (r.stopp && r.stopp !== 'end_turn' ? ' · ' + r.stopp : '');
    ki.verlauf.push({ rolle: 'assistant', text: r.text || '(leer)', wer });
    ladeKi();
  } catch (e) {
    ki.verlauf.pop();
    $('ki-frage').value = frageText;
    if (e.status !== 401) melde(e.message, true);
  } finally {
    knopf.disabled = false;
    knopf.textContent = 'Senden';
    zeichneKi();
  }
});
$('ki-schlüssel-formular').addEventListener('submit', (ev) => {
  ev.preventDefault();
  aktion(ev.submitter, async () => {
    const r = await api('ki/schlüssel', { 'schlüssel': $('ki-schlüssel').value });
    $('ki-schlüssel').value = '';
    setTimeout(ladeKi, 4000);
    return r.antwort;
  });
});
$('ki-schlüssel-weg').addEventListener('click', async (e) => {
  if (!await frage('API-Schlüssel entfernen?', 'Danach geht keine Anfrage mehr an die Claude API.')) return;
  aktion(e.target, async () => { const r = await api('ki/schlüssel', { 'schlüssel': '' }); setTimeout(ladeKi, 4000); return r.antwort; });
});

// ---------------------------------------------------------------- Konto: Geräte, MCP, Test-Center, API-Tester

async function ladeKonto() {
  let d;
  try { d = await api('konto'); } catch (e) { return; }
  const eintrag = (t, art) => el('li', null, el('span', { class: 'punkt ok' }), t.name + (t.umfang ? ' – ' + t.umfang : ''),
    el('span', { class: 'zustand' }, 'zuletzt ' + zeit(t.benutzt_ms) + ' ',
      el('button', { class: 'klein gefahr', text: 'Entfernen', onclick: (e) => aktion(e.target, async () => {
        await api('konto/' + art + '-entfernen', { kennung: t.kennung }); ladeKonto(); return 'Entfernt.';
      }) })));
  $('geräte').replaceChildren(...(d['geräte'] || []).map((t) => eintrag(t, 'gerät')));
  if (!(d['geräte'] || []).length) $('geräte').append(el('li', { class: 'neben', text: 'Keine gemerkten Geräte.' }));
  $('mcp-liste').replaceChildren(...(d.mcp || []).map((t) => eintrag(t, 'mcp')));
}

function mcpBefehle(zeichen) {
  const z = zeichen || '<zeichen>';
  const url = location.origin + '/mcp';
  return {
    code: 'claude mcp add --transport http dev01 ' + url + ' --header "Authorization: Bearer ' + z + '"\n\n'
      + '# Eigenes Zertifikat: einmal laden und Node vertrauen lassen (PowerShell):\n'
      + 'curl.exe -k -o $env:USERPROFILE\\dev01.pem ' + location.origin + '/zertifikat.pem\n'
      + '[Environment]::SetEnvironmentVariable("NODE_EXTRA_CA_CERTS", "$env:USERPROFILE\\dev01.pem", "User")',
    desktop: JSON.stringify({ mcpServers: { dev01: { command: 'npx', args: ['-y', 'mcp-remote', url, '--header',
      'Authorization: Bearer ' + z], env: { NODE_EXTRA_CA_CERTS: 'C:\\Users\\<du>\\dev01.pem' } } } }, null, 2),
  };
}

async function ladeMcpHilfe() {
  const b = mcpBefehle(null);
  $('mcp-hilfe-code').textContent = b.code;
  $('mcp-hilfe-desktop').textContent = b.desktop;
  let d;
  let p = { aufrufe: [], statistik: { je_werkzeug: [] } };
  try { d = await api('mcp/werkzeuge'); } catch (e) { return; }
  try { p = await api('mcp/protokoll'); } catch (e) { /* ohne Protokoll bleibt die Werkzeugliste */ }
  const zahl = new Map(p.statistik.je_werkzeug.map((s) => [s.werkzeug, s.aufrufe]));
  const art = { L: 'liest', N: 'Netz', S: 'schreibt', D: 'ändert/zerstört' };
  $('mcp-anzahl').textContent = d.werkzeuge.length + ' Stück';
  $('mcp-werkzeuge').replaceChildren(...d.werkzeuge.map((t) => el('tr', null, el('td', { text: t.titel }),
    el('td', null, el('code', { text: t.name })), el('td', { text: t.stufe }),
    el('td', null, el('span', { class: 'projekt-marke ' + (t.art === 'D' ? 'fehler' : t.art === 'S' ? 'warn' : ''), text: art[t.art] })),
    el('td', { class: 'rechts', text: String(zahl.get(t.name) || 0) }))));
  zeigeMcpAufrufe(p);
}

// Aufrufprotokoll (2026-12-16): was Claude über MCP getan hat – Zeit, Zugang, Werkzeug, Dauer, Ergebnis. Fehlertexte
// kommen vom Server und gehen nur per textContent in die Seite.
function zeigeMcpAufrufe(p) {
  const s = p.statistik || {};
  $('mcp-aufrufe-summe').textContent = (s.aufrufe || 0) + ' seit ' + zeit(s.seit_ms) + ', davon ' + (s.fehler || 0)
    + ' mit Fehler · schreibend höchstens ' + (s.schreiben_je_minute || 0) + ' je Minute und Zugang';
  $('mcp-aufrufe').replaceChildren(...p.aufrufe.map((a) => el('tr', null, el('td', { text: zeit(a.zeit_ms) }),
    el('td', { text: a.zugang }), el('td', null, el('code', { text: a.werkzeug })), el('td', { text: a.stufe }),
    el('td', { class: 'rechts', text: a.ms + ' ms' }),
    el('td', null, el('span', { class: 'marke-status ' + (a.ok ? 'ok' : 'fehler'), text: a.ok ? 'ok' : a.fehler || 'Fehler' })))));
  if (!p.aufrufe.length) $('mcp-aufrufe').append(el('tr', null, el('td', { class: 'neben', text: 'Noch keine Aufrufe seit dem Start.' })));
}

$('mcp-aufrufe-neu').addEventListener('click', (e) => aktion(e.target, async () => {
  zeigeMcpAufrufe(await api('mcp/protokoll'));
  return null;
}));

$('mcpformular').addEventListener('submit', (ev) => {
  ev.preventDefault();
  aktion(ev.submitter, async () => {
    const r = await api('konto/mcp-neu', { name: $('mcp-name').value.trim(), umfang: $('mcp-umfang').value });
    const pre = $('mcp-neu');
    pre.hidden = false;
    const b = mcpBefehle(r.zeichen);
    pre.textContent = 'Zeichen (wird nur jetzt angezeigt):\n' + r.zeichen + '\n\nClaude Code:\n' + b.code
      + '\n\nClaude Desktop (claude_desktop_config.json):\n' + b.desktop;
    $('mcp-name').value = '';
    ladeKonto();
    return null;
  });
});

function zeigeTests(liste) {
  $('testtabelle').replaceChildren(...liste.map((t) => el('tr', null, el('td', { text: t.name }),
    el('td', null, el('span', { class: 'marke-status ' + (t.ok ? 'ok' : 'fehler'), text: t.ok ? 'bestanden' : 'nicht bestanden' })),
    el('td', { text: t.detail + (t.bytes != null ? ' · ' + bytes(t.bytes) + ' · vor ' + dauer(t.alter_s) : '') }))));
}

$('test-sicherheit').addEventListener('click', (e) => aktion(e.target, async () => {
  const r = await api('test/sicherheit');
  const liste = r['prüfungen'];
  // Prüfungen im Browser: Kopfzeilen der Seite, so wie der Browser sie wirklich bekommt.
  const seite = await fetch('/', { credentials: 'same-origin', cache: 'no-store' });
  const csp = seite.headers.get('content-security-policy') || '';
  liste.push({ name: 'CSP ohne unsafe-inline', ok: csp.includes("script-src 'self'") && !csp.includes('unsafe'), detail: csp });
  liste.push({ name: 'Einbetten verboten', ok: seite.headers.get('x-frame-options') === 'DENY', detail: 'X-Frame-Options ' + seite.headers.get('x-frame-options') });
  liste.push({ name: 'HTTPS im Browser', ok: location.protocol === 'https:', detail: location.origin });
  liste.push({ name: 'Cookie für Skripte unsichtbar', ok: !document.cookie.includes('bmd'), detail: 'HttpOnly' });
  const ohne = await fetch('/api/plugin/aktion', { method: 'POST', credentials: 'same-origin',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body: 'aktion=status' });
  liste.push({ name: 'Änderung ohne CSRF-Zeichen abgelehnt', ok: ohne.status === 403, detail: 'Status ' + ohne.status });
  zeigeTests(liste);
  return null;
}));
$('test-datenbanken').addEventListener('click', (e) => aktion(e.target, async () => {
  const r = await api('test/datenbanken');
  zeigeTests(r.datenbanken.length ? r.datenbanken : [{ name: 'Datenbanken', ok: true, detail: 'keine Datenbankdateien gefunden' }]);
  return null;
}));
$('apiformular').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  const pfad = $('api-pfad').value.trim().replace(/^\/?(api\/)?/, '');
  const post = $('api-methode').value === 'POST';
  const t0 = performance.now();
  const opt = { credentials: 'same-origin', headers: {} };
  if (post) {
    opt.method = 'POST';
    opt.headers['Content-Type'] = 'application/x-www-form-urlencoded';
    opt.headers['X-CSRF-Token'] = zustand.csrf;
    opt.body = $('api-felder').value;
  }
  try {
    const r = await fetch('/api/' + pfad, opt);
    const text = await r.text();
    let schön = text;
    try { schön = JSON.stringify(JSON.parse(text), null, 2); } catch (e) { /* kein JSON */ }
    const köpfe = [...r.headers].map(([k, v]) => k + ': ' + v).join('\n');
    $('api-antwort').textContent = r.status + ' ' + r.statusText + ' · ' + Math.round(performance.now() - t0) + ' ms\n'
      + köpfe + '\n\n' + schön;
  } catch (e) {
    $('api-antwort').textContent = 'Fehler: ' + e.message;
  }
});

// ---------------------------------------------------------------- Werkstatt: Notizen

const notiz = { projekt: '', name: '', original: '', alle: [] };

async function ladeNotizen() {
  let d;
  try { d = await api('werkstatt/notizen'); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  notiz.alle = d.notizen;
  // Projektfilter (2026-12-13): Bei vielen Projekten war die Liste ein Durcheinander nach Änderungszeit.
  const sel = $('notiz-projekt-filter');
  const projekte = [...new Set(d.notizen.map((n) => n.projekt))].sort();
  const alt = sel.value;
  sel.replaceChildren(el('option', { value: '', text: 'alle Projekte' }), ...projekte.map((x) => el('option', { value: x, text: x })));
  sel.value = projekte.includes(alt) ? alt : '';
  if ($('notiz-suche').value.trim().length >= 2) { sucheNotizen(); return; }
  zeigeNotizListe(d.notizen.filter((n) => !sel.value || n.projekt === sel.value)
    .map((n) => ({ projekt: n.projekt, name: n.name, unter: bytes(n.bytes) + ' · ' + zeit(n['geändert_ms']) })));
}

function zeigeNotizListe(liste) {
  const ul = $('notiz-liste');
  // Tastatur (2026-12-13): Einträge sind jetzt Knöpfe – vorher nur per Maus wählbar.
  ul.replaceChildren(...liste.map((n) => el('li', {
    class: n.projekt === notiz.projekt && n.name === notiz.name ? 'gewählt' : '',
  }, el('button', { class: 'notiz-eintrag', 'aria-current': n.projekt === notiz.projekt && n.name === notiz.name ? 'true' : 'false',
    onclick: () => öffneNotiz(n.projekt, n.name) },
  el('span', { class: 'projekt-marke', text: n.projekt }), ' ', n.name, el('span', { class: 'zustand', text: n.unter || '' })))));
  if (!liste.length) ul.append(el('li', { class: 'neben', text: $('notiz-suche').value.trim() ? 'Keine Notiz enthält alle Wörter.' : 'Noch keine Notizen – unten eine anlegen.' }));
}

// Markdown-Vorschau ohne innerHTML (2026-12-13): Überschriften, Listen, Zitate, Codeblöcke, `Code` und **fett** als
// DOM-Knoten mit textContent. Links bleiben Text – eine Notiz kann von Claude über MCP kommen, ein href wäre ein Weg
// für javascript:-Adressen. Vorher gab es nur das Eingabefeld; lange Notizen waren schwer zu lesen.
function inlineMarkdown(text) {
  const frag = document.createDocumentFragment();
  const teile = text.split(/(`[^`]+`|\*\*[^*]+\*\*)/);
  for (const t of teile) {
    if (!t) continue;
    if (t.startsWith('`') && t.endsWith('`') && t.length > 2) frag.append(el('code', { text: t.slice(1, -1) }));
    else if (t.startsWith('**') && t.endsWith('**') && t.length > 4) frag.append(el('strong', { text: t.slice(2, -2) }));
    else frag.append(t);
  }
  return frag;
}
function markdownAnsicht(text) {
  const frag = document.createDocumentFragment();
  const zeilen = text.split('\n');
  let liste = null;
  let code = null;
  for (const z of zeilen) {
    if (z.trim().startsWith('```')) {
      if (code) { frag.append(code); code = null; } else { liste = null; code = el('pre', { class: 'log kurz' }); }
      continue;
    }
    if (code) { code.append(z + '\n'); continue; }
    const h = /^(#{1,4})\s+(.*)$/.exec(z);
    const li = /^\s*(?:[-*]|\d+\.)\s+(.*)$/.exec(z);
    if (h) { liste = null; frag.append(el('h' + Math.min(6, h[1].length + 2), null, inlineMarkdown(h[2]))); continue; }
    if (li) {
      if (!liste) { liste = el('ul'); frag.append(liste); }
      liste.append(el('li', null, inlineMarkdown(li[1].replace(/^\[( |x)\]\s*/i, (m, x) => (x.trim() ? '☑ ' : '☐ ')))));
      continue;
    }
    liste = null;
    if (z.startsWith('>')) { frag.append(el('blockquote', null, inlineMarkdown(z.replace(/^>\s?/, '')))); continue; }
    if (z.trim()) frag.append(el('p', null, inlineMarkdown(z)));
  }
  if (code) frag.append(code);
  return frag;
}
function zeigeVorschau(an) {
  $('notiz-vorschau').setAttribute('aria-pressed', String(an));
  $('notiz-vorschau').textContent = an ? 'Bearbeiten' : 'Vorschau';
  $('notiz-ansicht').hidden = !an;
  $('notiz-text').hidden = an;
  if (an) $('notiz-ansicht').replaceChildren(markdownAnsicht($('notiz-text').value));
}
$('notiz-vorschau').addEventListener('click', () => zeigeVorschau($('notiz-ansicht').hidden));
$('notiz-projekt-filter').addEventListener('change', ladeNotizen);
// Ungespeicherte Notiz: beim Schließen oder Neuladen des Tabs nachfragen (der Browser zeigt seinen eigenen Text).
window.addEventListener('beforeunload', (ev) => {
  if (notiz.name && !$('notiz-text').disabled && $('notiz-text').value !== notiz.original) { ev.preventDefault(); ev.returnValue = ''; }
});

async function öffneNotiz(projekt, name) {
  if (notiz.name && $('notiz-text').value !== notiz.original
    && !await frage('Ungespeicherte Änderung verwerfen?', notiz.projekt + '/' + notiz.name, 'Verwerfen')) return;
  try {
    const d = await api('werkstatt/notiz?projekt=' + encodeURIComponent(projekt) + '&name=' + encodeURIComponent(name));
    setzeNotiz(projekt, name, d.text);
  } catch (e) { melde(e.message, true); }
}

function setzeNotiz(projekt, name, text) {
  Object.assign(notiz, { projekt, name, original: text });
  $('notiz-titel').textContent = projekt + ' / ' + name;
  $('notiz-text').value = text;
  $('notiz-text').disabled = false;
  $('notiz-löschen').disabled = false;
  $('notiz-vorschau').disabled = false;
  $('notiz-speichern').disabled = true;
  $('notiz-status').textContent = text.length.toLocaleString('de-DE') + ' Zeichen';
  zeigeVorschau(false);
  ladeNotizen();
}

$('notiz-text').addEventListener('input', () => {
  const geändert = $('notiz-text').value !== notiz.original;
  $('notiz-speichern').disabled = !geändert;
  $('notiz-status').textContent = $('notiz-text').value.length.toLocaleString('de-DE') + ' Zeichen' + (geändert ? ' · ungespeichert' : '');
});
$('notiz-text').addEventListener('keydown', (ev) => {
  if ((ev.ctrlKey || ev.metaKey) && ev.key === 's') { ev.preventDefault(); $('notiz-speichern').click(); }
});
$('notiz-speichern').addEventListener('click', (ev) => aktion(ev.target, async () => {
  await api('werkstatt/notiz', { projekt: notiz.projekt, name: notiz.name, text: $('notiz-text').value });
  notiz.original = $('notiz-text').value;
  $('notiz-speichern').disabled = true;
  $('notiz-status').textContent = 'gespeichert ' + new Date().toLocaleTimeString('de-DE', { hour: '2-digit', minute: '2-digit' });
  ladeNotizen();
  return 'Gespeichert.';
}));
$('notiz-löschen').addEventListener('click', async (ev) => {
  if (!await frage('Notiz löschen?', notiz.projekt + '/' + notiz.name + '\n\nSie bleibt als Sicherung auf dem Server.')) return;
  aktion(ev.target, async () => {
    await api('werkstatt/notiz-löschen', { projekt: notiz.projekt, name: notiz.name });
    Object.assign(notiz, { projekt: '', name: '', original: '' });
    $('notiz-text').value = '';
    $('notiz-text').disabled = true;
    $('notiz-vorschau').disabled = true;
    zeigeVorschau(false);
    $('notiz-status').textContent = '';
    $('notiz-titel').textContent = 'Keine Notiz gewählt';
    ladeNotizen();
    return 'Gelöscht.';
  });
});
$('notiz-neu-formular').addEventListener('submit', (ev) => {
  ev.preventDefault();
  aktion(ev.submitter, async () => {
    const projekt = $('notiz-neu-projekt').value.trim();
    const name = $('notiz-neu-name').value.trim();
    await api('werkstatt/notiz', { projekt, name, text: '# ' + name + '\n\n' });
    $('notiz-neu-name').value = '';
    await öffneNotiz(projekt, name);
    return null;
  });
});
let suchTimer = null;
async function sucheNotizen() {
  const q = $('notiz-suche').value.trim();
  if (q.length < 2) { ladeNotizen(); return; }
  try {
    const d = await api('werkstatt/suche?q=' + encodeURIComponent(q) + '&projekt=' + encodeURIComponent($('notiz-projekt-filter').value));
    zeigeNotizListe(d.treffer.map((t) => ({ projekt: t.projekt, name: t.name, unter: 'Z. ' + t.zeile + ': ' + t.text + (t.treffer > 1 ? ' (' + t.treffer + ' Treffer)' : '') })));
  } catch (e) { melde(e.message, true); }
}
$('notiz-suche').addEventListener('input', () => {
  clearTimeout(suchTimer);
  suchTimer = setTimeout(sucheNotizen, 300);
});

// ---------------------------------------------------------------- Werkstatt: Aufgaben

async function ladeAufgaben() {
  let d;
  try { d = await api('werkstatt/aufgaben'); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  const filter = $('aufgabe-filter');
  const gewählt = filter.value;
  const projekte = [...new Set(d.aufgaben.map((a) => a.projekt))].sort();
  filter.replaceChildren(el('option', { value: '', text: 'alle Projekte' }), ...projekte.map((p) => el('option', { value: p, text: p })));
  filter.value = projekte.includes(gewählt) ? gewählt : '';
  aufgaben.alle = d.aufgaben;
  zeigeAufgaben();
}

// Suche, Ansicht und Fälligkeit (2026-12-13): Bei vielen Aufgaben fand man nichts, und „bis Freitag“ stand
// höchstens im Text. Gefiltert wird im Browser – die Liste ist ohnehin vollständig geladen.
const aufgaben = { alle: [], bearbeiten: null };
function zeigeAufgaben() {
  const filter = $('aufgabe-filter').value;
  const q = $('aufgabe-suche').value.toLowerCase().trim();
  const ansicht = $('aufgabe-ansicht').value;
  const rang = { hoch: 0, normal: 1, niedrig: 2 };
  const liste = aufgaben.alle.filter((a) => (!filter || a.projekt === filter)
      && (!q || (a.titel + ' ' + (a.text || '') + ' #' + a.id).toLowerCase().includes(q))
      && (ansicht !== 'hoch' || a.prio === 'hoch') && (ansicht !== 'überfällig' || a['überfällig']))
    .sort((a, b) => (b['überfällig'] - a['überfällig']) || rang[a.prio] - rang[b.prio] || b['geändert_ms'] - a['geändert_ms']);
  for (const st of ['offen', 'läuft', 'erledigt']) {
    const teil = liste.filter((a) => a.status === st);
    $('anz-' + st).textContent = teil.length;
    $('spalte-' + st).replaceChildren(...teil.map(aufgabenKarte));
    if (!teil.length) $('spalte-' + st).append(el('p', { class: 'neben', text: st === 'erledigt' ? 'Noch nichts erledigt.' : 'Nichts hier.' }));
  }
  const über = aufgaben.alle.filter((a) => a['überfällig']).length;
  $('aufgabe-info').textContent = liste.length + ' von ' + aufgaben.alle.length + ' Aufgaben' + (über ? ' · ' + über + ' überfällig' : '');
}

function fälligText(a) {
  if (!a['fällig']) return '';
  const [y, m, d] = a['fällig'].split('-');
  return (a['überfällig'] ? '⚠ überfällig seit ' : 'fällig ') + d + '.' + m + '.' + (y !== String(new Date().getFullYear()) ? y : '');
}

function aufgabenKarte(a) {
  if (aufgaben.bearbeiten === a.id) return aufgabenEditor(a);
  const weiter = { offen: ['läuft', 'Starten'], 'läuft': ['erledigt', 'Erledigt'], erledigt: ['offen', 'Wieder öffnen'] }[a.status];
  return el('div', { class: 'aufgabe prio-' + a.prio + (a['überfällig'] ? ' überfällig' : '') },
    el('div', { class: 'zeile' }, el('span', { class: 'projekt-marke', text: a.projekt }), el('strong', { text: a.titel })),
    a.text ? el('p', { class: 'neben', text: a.text }) : null,
    a['fällig'] ? el('small', { class: a['überfällig'] ? 'fällig schlecht' : 'fällig', text: fälligText(a) }) : null,
    el('div', { class: 'zeile' },
      el('small', { class: 'neben', text: '#' + a.id + ' · ' + a.prio + ' · ' + zeit(a['geändert_ms']) }),
      el('button', { class: 'klein', text: weiter[1], onclick: (e) => aktion(e.target, async () => {
        await api('werkstatt/aufgabe-ändern', { id: a.id, status: weiter[0] }); ladeAufgaben(); return null;
      }) }),
      el('button', { class: 'klein leise', text: '✎', title: 'Bearbeiten', 'aria-label': 'Aufgabe ' + a.titel + ' bearbeiten', onclick: () => {
        aufgaben.bearbeiten = a.id; zeigeAufgaben();
        const t = document.querySelector('.aufgabe-editor input'); if (t) t.focus();
      } }),
      el('button', { class: 'klein gefahr', text: '✕', title: 'Löschen', 'aria-label': 'Aufgabe ' + a.titel + ' löschen', onclick: async (e) => {
        if (!await frage('Aufgabe löschen?', a.titel)) return;
        aktion(e.target, async () => { await api('werkstatt/aufgabe-löschen', { id: a.id }); ladeAufgaben(); return null; });
      } })));
}

/** Bearbeiten direkt in der Karte statt prompt(): Titel, Text, Priorität, Fälligkeit; Esc bricht ab. */
function aufgabenEditor(a) {
  const titel = el('input', { value: a.titel, maxlength: '200', 'aria-label': 'Titel', required: 'required' });
  const text = el('textarea', { rows: '3', maxlength: '20000', 'aria-label': 'Beschreibung' });
  text.value = a.text || '';
  const prio = el('select', { 'aria-label': 'Priorität' }, ...['hoch', 'normal', 'niedrig'].map((x) => el('option', { value: x, text: x })));
  prio.value = a.prio;
  const fällig = el('input', { type: 'date', value: a['fällig'] || '', 'aria-label': 'Fällig am' });
  const form = el('form', { class: 'aufgabe aufgabe-editor stapel' }, titel, text, el('div', { class: 'zeile' }, prio, fällig),
    el('div', { class: 'zeile' }, el('button', { type: 'submit', class: 'klein primär', text: 'Speichern' }),
      el('button', { type: 'button', class: 'klein leise', text: 'Abbrechen', onclick: () => { aufgaben.bearbeiten = null; zeigeAufgaben(); } })));
  form.addEventListener('keydown', (ev) => { if (ev.key === 'Escape') { aufgaben.bearbeiten = null; zeigeAufgaben(); } });
  form.addEventListener('submit', (ev) => {
    ev.preventDefault();
    aktion(ev.submitter, async () => {
      await api('werkstatt/aufgabe-ändern', { id: a.id, titel: titel.value.trim(), text: text.value, prio: prio.value, 'fällig': fällig.value });
      aufgaben.bearbeiten = null;
      ladeAufgaben();
      return 'Gespeichert.';
    });
  });
  return form;
}

$('aufgabe-filter').addEventListener('change', zeigeAufgaben);
$('aufgabe-suche').addEventListener('input', zeigeAufgaben);
$('aufgabe-ansicht').addEventListener('change', zeigeAufgaben);
$('aufgabe-formular').addEventListener('submit', (ev) => {
  ev.preventDefault();
  aktion(ev.submitter, async () => {
    await api('werkstatt/aufgabe', { projekt: $('aufgabe-projekt').value.trim(), titel: $('aufgabe-titel').value.trim(),
      prio: $('aufgabe-prio').value, 'fällig': $('aufgabe-fällig').value });
    $('aufgabe-titel').value = '';
    $('aufgabe-fällig').value = '';
    ladeAufgaben();
    return null;
  });
});

// ---------------------------------------------------------------- Werkstatt: Ablage

async function ladeAblage() {
  let d;
  try { d = await api('ablage'); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  const b = d.belegung;
  $('ablage-belegung').textContent = b.anzahl + ' Dateien · ' + bytes(b.belegt) + ' von ' + bytes(b.grenze)
    + ' · je Datei bis ' + bytes(b.je_datei);
  $('ablage-tabelle').replaceChildren(...d.dateien.map((f) => el('tr', null,
    el('td', null, el('span', { class: 'projekt-marke', text: f.projekt })), el('td', { text: f.name }),
    el('td', { text: f.version }), el('td', { text: bytes(f.bytes) }), el('td', { text: zeit(f.zeit_ms) }),
    el('td', null, el('code', { class: 'hash', text: f.sha256.slice(0, 16) + '…', title: f.sha256 })),
    el('td', { class: 'rechts' },
      el('button', { class: 'klein', text: 'Laden', onclick: (e) => aktion(e.target, async () => {
        const r = await api('ablage/link', { id: f.id }); location.href = r.url; return null;
      }) }),
      el('button', { class: 'klein leise', text: 'Link', onclick: (e) => aktion(e.target, async () => {
        const r = await api('ablage/link', { id: f.id });
        const url = location.origin + r.url;
        try { await navigator.clipboard.writeText(url); return 'Link kopiert (1 h gültig).'; } catch (x) { prompt('Link (1 h gültig)', url); return null; }
      }) }),
      el('button', { class: 'klein gefahr', text: '✕', onclick: async (e) => {
        if (!await frage('Datei löschen?', f.projekt + ' / ' + f.name + ' ' + f.version)) return;
        aktion(e.target, async () => { await api('ablage/löschen', { id: f.id }); ladeAblage(); return 'Gelöscht.'; });
      } })))));
  if (!d.dateien.length) $('ablage-tabelle').append(el('tr', null, el('td', { colspan: '7', class: 'neben', text: 'Noch leer – oben eine Datei hochladen.' })));
  filtereAblage();
}

// Suche in der Ablage (2026-12-13): blendet Zeilen aus, statt neu zu laden – die Liste ist vollständig da.
function filtereAblage() {
  const q = $('ablage-suche').value.toLowerCase().trim();
  for (const tr of $('ablage-tabelle').children) {
    if (tr.children.length > 1) tr.hidden = !!q && !tr.textContent.toLowerCase().includes(q);
  }
}
$('ablage-suche').addEventListener('input', filtereAblage);

$('ablage-formular').addEventListener('submit', (ev) => {
  ev.preventDefault();
  const datei = $('ablage-datei').files[0];
  if (!datei) return;
  aktion(ev.submitter, async () => {
    const r = await api('ablage/vorbereiten', { projekt: $('ablage-projekt').value.trim(), name: datei.name,
      version: $('ablage-version').value.trim(), notiz: $('ablage-notiz').value });
    await new Promise((fertig, fehler) => {
      const xhr = new XMLHttpRequest();
      xhr.open('PUT', r.url);
      xhr.upload.onprogress = (p) => { if (p.lengthComputable) $('ablage-fortschritt').textContent = 'Hochladen … ' + Math.round(100 * p.loaded / p.total) + ' %'; };
      xhr.onload = () => {
        let a = {};
        try { a = JSON.parse(xhr.responseText); } catch (x) { a = {}; }
        if (xhr.status === 200) { $('ablage-fortschritt').textContent = 'Fertig: ' + a.name + ' · SHA-256 ' + a.sha256; fertig(); } else { fehler(new Error(a.fehler || 'Fehler ' + xhr.status)); }
      };
      xhr.onerror = () => fehler(new Error('Verbindung abgebrochen.'));
      xhr.send(datei);
    });
    $('ablage-datei').value = '';
    ladeAblage();
    return 'Hochgeladen.';
  });
});

// ---------------------------------------------------------------- Werkstatt: Erreichbarkeit

async function ladeErreichbarkeit() {
  let d;
  try { d = await api('erreichbarkeit'); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  $('ziel-tabelle').replaceChildren(...d.ziele.map((z) => {
    const l = z.letztes;
    const verlauf = el('span', { class: 'verlauf' }, ...z.verlauf.slice(-24).map((v) => el('i', { class: v.ok ? 'ok' : 'fehler', title: zeit(v.zeit_ms) + ' ' + (v.status || v.fehler || '') })));
    return el('tr', null,
      el('td', null, el('strong', { text: z.name }), el('div', { class: 'neben', text: z.url + ' · alle ' + z.minuten + ' min' })),
      el('td', null, el('span', { class: 'marke-status ' + (!l ? '' : l.ok ? 'ok' : 'fehler'), text: !l ? 'wartet' : l.ok ? 'erreichbar' : 'gestört' })),
      el('td', { text: !l ? '–' : l.status ? l.status + ' · ' + l.ms + ' ms' : (l.fehler || '') }),
      el('td', { text: l && l.tls_tage != null ? (l.tls_tage < 0 ? '–' : l.tls_tage + ' Tage') : '–', class: l && l.tls_tage != null && l.tls_tage >= 0 && l.tls_tage < 14 ? 'warn-text' : '' }),
      el('td', null, verlauf),
      el('td', { class: 'rechts' },
        el('button', { class: 'klein', text: 'Jetzt', onclick: (e) => aktion(e.target, async () => { await api('erreichbarkeit/jetzt', { name: z.name }); setTimeout(ladeErreichbarkeit, 4000); return null; }) }),
        el('button', { class: 'klein gefahr', text: '✕', onclick: async (e) => {
          if (!await frage('Ziel entfernen?', z.name)) return;
          aktion(e.target, async () => { await api('erreichbarkeit/löschen', { name: z.name }); ladeErreichbarkeit(); return null; });
        } })));
  }));
  if (!d.ziele.length) $('ziel-tabelle').append(el('tr', null, el('td', { colspan: '6', class: 'neben', text: 'Noch keine Ziele.' })));
}

$('ziel-formular').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  const url = $('ziel-url').value.trim();
  if (/streamwizard\.de/i.test(url) && !await frage('streamwizard.de prüfen?', 'Ein Abruf je Abstand von dev01 aus. '
    + 'Steht dev01 nicht in fail2ban-ignoreip, kann eine Störung dort die eigene IP sperren.', 'Trotzdem eintragen')) return;
  aktion(ev.submitter, async () => {
    await api('erreichbarkeit', { name: $('ziel-name').value.trim(), url, minuten: $('ziel-minuten').value });
    $('ziel-name').value = '';
    $('ziel-url').value = '';
    setTimeout(ladeErreichbarkeit, 3000);
    ladeErreichbarkeit();
    return null;
  });
});

// Leitstand (Karte, Vera, Bau, Chronik): siehe leitstand.js.

// ---------------------------------------------------------------- Live-Ereignisse und Hinweise

const live = { ab: -1, liste: [], timer: null };
const SYMBOL = { ausbau: '🛠', neu: '🆕', betreten: '→', verlassen: '←', chat: '💬', start: '▶', stopp: '■', fehler: '⚠', last: '⏱', aktion: '⚙' };

async function holeEreignisse() {
  let d;
  try { d = await api('ereignisse?ab=' + Math.max(0, live.ab)); } catch (e) { return; }
  const neu = d.ereignisse;
  const erstes = live.ab < 0;
  live.ab = d.letzte;
  if (!neu.length) return;
  live.liste.push(...neu);
  if (live.liste.length > 300) live.liste.splice(0, live.liste.length - 300);
  if (!erstes) for (const e of neu) if (e.art !== 'aktion') hinweis(e);
  zeichneFeed(erstes ? null : neu);
}

// Filter für den Live-Feed. Vorher sprang die Liste bei jedem Abruf ans Ende, auch wenn man gerade weiter oben
// las. Jetzt bleibt sie stehen, solange man hochgescrollt hat, und ein Knopf „n neu“ holt einen zurück.
const FEED_FILTER = {
  alle: () => true,
  chat: (e) => e.art === 'chat',
  spieler: (e) => e.art === 'betreten' || e.art === 'verlassen' || e.art === 'neu',
  probleme: (e) => e.stufe === 'fehler' || e.stufe === 'warnung',
  aktion: (e) => e.art === 'aktion' || e.art === 'start' || e.art === 'stopp' || e.art === 'ausbau',
};
live.filter = 'alle';
live.ungelesen = 0;

function zeichneFeed(neu) {
  const box = $('ls-feed');
  if (!box) return;
  const unten = box.scrollHeight - box.scrollTop - box.clientHeight < 40;
  const passt = FEED_FILTER[live.filter] || FEED_FILTER.alle;
  const zeilen = live.liste.filter(passt).slice(-200);
  box.replaceChildren(...zeilen.map((e) => el('div', { class: 'feed-zeile ' + e.stufe },
    el('span', { class: 'feed-zeit', text: new Date(e.zeit_ms).toLocaleTimeString('de-DE') }),
    el('span', { class: 'feed-symbol', text: SYMBOL[e.art] || '·' }), el('span', { text: e.text }))));
  if (!zeilen.length) box.append(el('div', { class: 'neben', text: 'Noch nichts in diesem Filter.' }));
  const sichtbar = typeof karte !== 'undefined' && karte.reiter === 'live' && zustand.reiter === 'leitstand';
  if (neu && !sichtbar) {
    live.ungelesen += neu.filter(passt).length;
    $('ls-zahl-live').textContent = live.ungelesen ? String(Math.min(99, live.ungelesen)) : '';
  }
  if (unten || !neu) {
    box.scrollTop = box.scrollHeight;
    $('ls-feed-neu').hidden = true;
  } else if (neu.some(passt)) {
    $('ls-feed-neu').hidden = false;
  }
}

for (const b of document.querySelectorAll('[data-feed]')) {
  b.addEventListener('click', () => {
    live.filter = b.dataset.feed;
    for (const x of document.querySelectorAll('[data-feed]')) x.classList.toggle('aktiv', x === b);
    zeichneFeed();
  });
}
$('ls-feed').addEventListener('scroll', () => {
  const box = $('ls-feed');
  if (box.scrollHeight - box.scrollTop - box.clientHeight < 40) $('ls-feed-neu').hidden = true;
});
$('ls-feed-neu').addEventListener('click', () => { const box = $('ls-feed'); box.scrollTo({ top: box.scrollHeight, behavior: 'smooth' }); $('ls-feed-neu').hidden = true; });

function hinweis(e) {
  let stapel = $('hinweise');
  if (!stapel) { stapel = el('div', { id: 'hinweise', class: 'hinweise' }); document.body.append(stapel); }
  const t = el('div', { class: 'hinweis-karte ' + e.stufe }, el('span', { class: 'feed-symbol', text: SYMBOL[e.art] || '·' }), el('span', { text: e.text }));
  stapel.append(t);
  setTimeout(() => t.classList.add('weg'), 6000);
  setTimeout(() => t.remove(), 6600);
  while (stapel.children.length > 4) stapel.firstChild.remove();
}

/**
 * Ereignisse alle 2,5 s im Leitstand (Live-Reiter), sonst alle 7,5 s (2026-12-13). Vorher fragte jeder offene Tab auf
 * jeder Seite alle 2,5 s nach – für Hinweise unten rechts reicht ein Drittel davon.
 */
function starteLive() {
  clearInterval(live.timer);
  holeEreignisse();
  let n = 0;
  live.timer = setInterval(() => {
    n++;
    if (document.hidden || $('app').hidden) return;
    if (zustand.reiter === 'leitstand' || n % 3 === 0) holeEreignisse();
  }, 2500);
}

// ---------------------------------------------------------------- Verlauf (Übersicht)

let verlaufMinuten = 1440;

function linie(svg, punkte, idx, max, farbe) {
  svg.replaceChildren();
  const pkt = punkte.filter((p) => p[idx] >= 0);
  if (pkt.length < 2) return;
  const t0 = punkte[0][0];
  const t1 = punkte[punkte.length - 1][0];
  const oben = max || Math.max(1, ...pkt.map((p) => p[idx]));
  let d = '';
  pkt.forEach((p, i) => {
    const x = ((p[0] - t0) / Math.max(1, t1 - t0)) * 600;
    const y = 78 - (Math.min(oben, p[idx]) / oben) * 74;
    d += (i ? 'L' : 'M') + x.toFixed(1) + ' ' + y.toFixed(1) + ' ';
  });
  const ns = 'http://www.w3.org/2000/svg';
  const f = document.createElementNS(ns, 'path');
  f.setAttribute('d', d + 'L600 80 L0 80 Z');
  f.setAttribute('class', 'fläche');
  const l = document.createElementNS(ns, 'path');
  l.setAttribute('d', d);
  l.setAttribute('class', 'linie');
  if (farbe) l.style.stroke = farbe;
  svg.append(f, l);
}

async function ladeVerlauf() {
  let d;
  try { d = await api('metriken?minuten=' + verlaufMinuten); } catch (e) { return; }
  const p = d.punkte;
  linie($('vl-cpu'), p, 1, 100);
  linie($('vl-ram'), p, 2, 100);
  linie($('vl-spieler'), p, 3, 0, '#4ade80');
  linie($('vl-tps'), p, 4, 20, '#fbbf24');
  const spitze = Math.max(0, ...p.map((x) => x[3]));
  $('vl-info').textContent = p.length ? p.length + ' Punkte seit ' + zeit(p[0][0]) + ' · höchstens ' + spitze + ' Spieler gleichzeitig'
    : 'Noch keine Werte – der Verlauf sammelt jede Minute einen Punkt.';
}

for (const b of document.querySelectorAll('[data-minuten]')) {
  b.addEventListener('click', () => {
    verlaufMinuten = Number(b.dataset.minuten);
    for (const x of document.querySelectorAll('[data-minuten]')) x.classList.toggle('aktiv', x === b);
    ladeVerlauf();
  });
}

// ---------------------------------------------------------------- Befehlspalette (Strg+K)

function paletteEinträge() {
  const e = [];
  for (const [g, seiten] of Object.entries(BEREICHE)) {
    for (const [seite, text] of seiten) e.push({ text: text, unter: g, tun: () => wechsle(seite) });
  }
  const mc = (zustand.letzteÜbersicht && zustand.letzteÜbersicht.minecraft) || {};
  for (const p of buch.spieler) e.push({ text: p.name + ' – Profil', unter: 'Spielerbuch', tun: () => { wechsle('spielerbuch'); zeigeProfil(p.uuid); } });
  for (const n of mc.spieler || []) {
    e.push({ text: n + ' auf der Karte zeigen', unter: 'Spieler', tun: () => { wechsle('leitstand'); setTimeout(() => { const p = karte.spieler.find((x) => x.name === n); if (p) { setzeFolgen(n); zeigeSpieler(p, true); } }, 600); } });
  }
  e.push({ text: 'Konsole öffnen und Befehl eingeben', unter: 'Minecraft', tun: () => wechsle('konsole') });
  e.push({ text: 'Neue Notiz', unter: 'Werkstatt', tun: () => { wechsle('notizen'); $('notiz-neu-name').focus(); } });
  e.push({ text: 'Neue Aufgabe', unter: 'Werkstatt', tun: () => { wechsle('aufgaben'); $('aufgabe-titel').focus(); } });
  e.push({ text: 'Datei in die Ablage hochladen', unter: 'Werkstatt', tun: () => { wechsle('ablage'); $('ablage-datei').click(); } });
  e.push({ text: 'Claude fragen', unter: 'KI', tun: () => { wechsle('ki'); $('ki-frage').focus(); } });
  e.push({ text: 'Tagesbericht ansehen', unter: 'System', tun: () => wechsle('automatik') });
  e.push({ text: 'Wochenbilanz mit Auszeichnungen', unter: 'System', tun: () => wechsle('bilanz') });
  e.push({ text: 'Sicherheit prüfen', unter: 'System', tun: () => { wechsle('test'); $('test-sicherheit').click(); } });
  e.push({ text: 'Logbuch: wer hat was getan?', unter: 'System', tun: () => { wechsle('logbuch'); $('lb-suche').focus(); } });
  e.push({ text: 'Logbuch: nur Abgelehntes und Fehler', unter: 'System', tun: () => { wechsle('logbuch'); $('lb-auffällig').checked = true; ladeLogbuch(); } });
  const wt = (zustand.letzteÜbersicht && zustand.letzteÜbersicht.wartung) || {};
  e.push({ text: wt.an ? 'Wartungsmodus beenden' : 'Wartungsmodus einschalten (Server für Spieler schließen)', unter: 'Minecraft',
    tun: () => { wechsle('minecraft'); (wt.an ? $('wt-aus') : $('wt-grund')).focus(); } });
  return e;
}

function öffnePalette() {
  let d = $('palette');
  if (!d) {
    d = el('dialog', { id: 'palette', class: 'palette' });
    const eingabe = el('input', { id: 'palette-eingabe', placeholder: 'Wohin oder was tun? …', autocomplete: 'off' });
    const liste = el('ul', { id: 'palette-liste' });
    d.append(eingabe, liste);
    document.body.append(d);
    let auswahl = 0;
    const zeige = () => {
      const q = eingabe.value.toLowerCase().trim();
      const treffer = paletteEinträge().filter((x) => !q || (x.text + ' ' + x.unter).toLowerCase().includes(q)).slice(0, 12);
      auswahl = Math.min(auswahl, Math.max(0, treffer.length - 1));
      liste.replaceChildren(...treffer.map((x, i) => el('li', { class: i === auswahl ? 'aktiv' : '', onclick: () => { d.close(); x.tun(); } },
        el('span', { text: x.text }), el('small', { class: 'neben', text: x.unter }))));
      return treffer;
    };
    eingabe.addEventListener('input', () => { auswahl = 0; zeige(); });
    eingabe.addEventListener('keydown', (ev) => {
      const t = zeige();
      if (ev.key === 'ArrowDown') { auswahl = Math.min(t.length - 1, auswahl + 1); zeige(); ev.preventDefault(); }
      if (ev.key === 'ArrowUp') { auswahl = Math.max(0, auswahl - 1); zeige(); ev.preventDefault(); }
      if (ev.key === 'Enter' && t[auswahl]) { d.close(); t[auswahl].tun(); }
    });
    d.addEventListener('click', (ev) => { if (ev.target === d) d.close(); });
  }
  $('palette-eingabe').value = '';
  d.showModal();
  $('palette-eingabe').dispatchEvent(new Event('input'));
  $('palette-eingabe').focus();
}

document.addEventListener('keydown', (ev) => {
  if ((ev.ctrlKey || ev.metaKey) && ev.key.toLowerCase() === 'k' && !$('app').hidden) { ev.preventDefault(); öffnePalette(); }
});

// ---------------------------------------------------------------- Spielerbuch

const buch = { spieler: [], online: [] };

function farbeVon(uuid) {
  let h = 0;
  for (const c of uuid) h = (h * 31 + c.charCodeAt(0)) >>> 0;
  return 'hsl(' + (h % 360) + ' 55% 45%)';
}

function spielerBild(p, gross) {
  const b = el('div', { class: 'spieler-bild' + (gross ? ' gross' : ''), text: (p.name || '?').replace(/^\./, '').slice(0, 2).toUpperCase() });
  b.style.background = farbeVon(p.uuid);
  return b;
}

function dauerLang(s) {
  if (!s) return '0 min';
  const t = Math.floor(s / 86400);
  const h = Math.floor((s % 86400) / 3600);
  const m = Math.floor((s % 3600) / 60);
  return (t ? t + ' T ' : '') + (h ? h + ' h ' : '') + (t ? '' : m + ' min');
}

function vorWann(ms) {
  if (!ms) return '–';
  const s = (Date.now() - ms) / 1000;
  if (s < 3600) return 'vor ' + Math.max(1, Math.round(s / 60)) + ' min';
  if (s < 86400) return 'vor ' + Math.round(s / 3600) + ' h';
  return 'vor ' + Math.round(s / 86400) + ' Tagen';
}

async function ladeSpielerbuch() {
  let d;
  try { d = await api('spielerbuch'); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  buch.spieler = d.spieler;
  buch.online = d.online || [];
  zeichneSpielerbuch();
  ladeRanglisten();
}

// Ranglisten (2026-12-13): „für immer“ aus dem Spielerbuch, „diese Woche“ aus den Tagesständen (Spielerstand.java).
// Vorher gab es nur die sortierte Kartenliste – wer in welcher Disziplin vorn liegt, sah man nur einzeln.
const RL_NAMEN = { spielzeit_s: 'Spielzeit', abgebaut: 'Abgebaut', strecke_km: 'Strecke', mob_kills: 'Monster besiegt',
  hergestellt: 'Hergestellt', fortschritte: 'Fortschritte', tode: 'Tode' };
function rlWert(k, v) {
  if (k === 'spielzeit_s') return dauerLang(v);
  if (k === 'strecke_km') return zahl(v, 1) + ' km';
  return Number(v).toLocaleString('de-DE');
}
function zeichneRanglisten(box, listen, leerText) {
  const karten = Object.entries(listen || {}).filter(([, l]) => l.length).map(([k, l]) => el('div', { class: 'rl-liste' },
    el('h3', { text: RL_NAMEN[k] || k }),
    el('ol', null, ...l.map((x) => el('li', null, el('button', { class: 'leise rl-name', text: x.name, title: 'Profil öffnen',
      onclick: () => { if (x.uuid) { if (zustand.reiter !== 'spielerbuch') wechsle('spielerbuch'); zeigeProfil(x.uuid); } } }),
    el('span', { class: 'neben', text: rlWert(k, x.wert) }))))));
  box.replaceChildren(...karten);
  if (!karten.length) box.append(el('p', { class: 'neben', text: leerText }));
}
buch.rl = 'gesamt';
async function ladeRanglisten() {
  let d;
  try { d = await api('spielerbuch/ranglisten'); } catch (e) { return; }
  buch.ranglisten = d;
  zeigeRanglisten();
}
function zeigeRanglisten() {
  const d = buch.ranglisten;
  if (!d) return;
  const woche = buch.rl === 'woche';
  $('buch-rl-info').textContent = woche ? (d.woche_seit ? 'seit ' + bilanzDatum(d.woche_seit) : '') : 'seit dem ersten Besuch';
  zeichneRanglisten($('buch-ranglisten'), woche ? d.woche : d.gesamt, woche
    ? 'Noch keine Wochenwerte – das Dashboard merkt sich einmal am Tag den Stand und vergleicht ab dem zweiten Tag.'
    : 'Noch keine Spieler im Buch.');
}
for (const b of document.querySelectorAll('[data-rl]')) {
  b.addEventListener('click', () => {
    buch.rl = b.dataset.rl;
    for (const x of document.querySelectorAll('[data-rl]')) { x.classList.toggle('aktiv', x === b); x.setAttribute('aria-pressed', String(x === b)); }
    zeigeRanglisten();
  });
}

function zeichneSpielerbuch() {
  const q = $('buch-suche').value.toLowerCase().trim();
  const nach = $('buch-sortierung').value;
  const zr = $('buch-zeitraum').value;
  const wocheAb = Date.now() - 7 * 86400000;
  const liste = buch.spieler.filter((p) => (!q || p.name.toLowerCase().includes(q))
      && (zr !== 'online' || buch.online.includes(p.name)) && (zr !== 'woche' || buch.online.includes(p.name) || p.zuletzt_ms >= wocheAb))
    .sort((a, b) => (b[nach] || 0) - (a[nach] || 0));
  $('buch-anzahl').textContent = buch.spieler.length + ' Spieler · ' + buch.online.length + ' online' + (liste.length !== buch.spieler.length ? ' · ' + liste.length + ' gezeigt' : '');
  const max = Math.max(1, ...liste.map((p) => p[nach] || 0));
  $('buch-raster').replaceChildren(...liste.map((p, i) => {
    const on = buch.online.includes(p.name);
    const wert = { spielzeit_s: dauerLang(p.spielzeit_s), zuletzt_ms: on ? 'jetzt online' : vorWann(p.zuletzt_ms),
      abgebaut: p.abgebaut.toLocaleString('de-DE') + ' Blöcke', strecke_km: zahl(p.strecke_km, 1) + ' km',
      mob_kills: p.mob_kills.toLocaleString('de-DE') + ' Monster', tode: p.tode + ' Tode', fortschritte: p.fortschritte + ' Fortschritte' }[nach];
    const balken = el('div', { class: 'balken' });
    const füllung = el('div');
    füllung.style.width = (nach === 'zuletzt_ms' ? 100 : 100 * (p[nach] || 0) / max).toFixed(1) + '%';
    balken.append(füllung);
    // Tastatur (2026-12-13): Karten waren nur per Maus zu öffnen – jetzt fokussierbar, Enter/Leertaste öffnet.
    return el('article', { class: 'karte spieler-karte' + (on ? ' online' : ''), tabindex: '0', role: 'button',
      'aria-label': p.name + ' – Profil öffnen', onclick: () => zeigeProfil(p.uuid),
      onkeydown: (ev) => { if (ev.key === 'Enter' || ev.key === ' ') { ev.preventDefault(); zeigeProfil(p.uuid); } } },
      el('div', { class: 'zeile' }, el('span', { class: 'rang', text: '#' + (i + 1) }), spielerBild(p),
        el('div', null, el('strong', { text: p.name }), el('div', { class: 'neben', text: on ? '● online' : vorWann(p.zuletzt_ms) }))),
      el('div', { class: 'großwert klein-wert', text: wert }), balken,
      el('div', { class: 'neben', text: dauerLang(p.spielzeit_s) + ' · ' + p.tode + ' Tode · ' + zahl(p.strecke_km, 0) + ' km' }));
  }));
  if (!liste.length) $('buch-raster').append(el('p', { class: 'neben leer-hinweis', text: buch.spieler.length ? 'Niemand passt zu Suche und Auswahl.' : 'Noch keine Spieler – das Buch liest world/players/stats des Servers.' }));
}

$('buch-suche').addEventListener('input', zeichneSpielerbuch);
$('buch-sortierung').addEventListener('change', zeichneSpielerbuch);
$('buch-zeitraum').addEventListener('change', zeichneSpielerbuch);

async function zeigeProfil(uuid) {
  let p;
  try { p = await api('spielerbuch/profil?uuid=' + encodeURIComponent(uuid)); } catch (e) { melde(e.message, true); return; }
  $('profil-bild').replaceWith(Object.assign(spielerBild(p, true), { id: 'profil-bild' }));
  $('profil-name').textContent = p.name;
  const on = buch.online.includes(p.name);
  $('profil-marken').replaceChildren(...[on ? ['online', 'ok'] : null, p.op ? ['OP', 'warn'] : null,
    p.whitelist ? ['Whitelist', ''] : null, p['gebannt'] ? ['gebannt', 'fehler'] : null].filter(Boolean)
    .map(([t, k]) => el('span', { class: 'projekt-marke ' + k, text: t })));
  // Einordnung (2026-12-13, Spielerbuch.einordnung): Platz je Kategorie, Raten je Stunde gegen den Server-Median,
  // Spielertyp. Vorher Summen ohne Maßstab – „12 000 abgebaut“ sagt nichts, „Platz 2 von 14“ schon.
  const ein = p.einordnung || {};
  const rang = (k) => (ein['ränge'] && ein['ränge'][k] ? 'Platz ' + ein['ränge'][k].platz + ' von ' + ein['ränge'][k].von : '');
  const typ = ein.typ || {};
  $('profil-typ').replaceChildren(...(typ.name ? [el('span', { class: 'projekt-marke', text: typ.name }), ' ' + typ.text
    + (ein.kills_je_tod >= 0 ? ' · ' + zahl(ein.kills_je_tod, 1) + ' Monster je Tod' : '')] : []));
  const js = ein.je_stunde || {};
  const med = ein.median_je_stunde || {};
  const jeH = (k, einheit) => (js[k] != null ? zahl(js[k], k === 'strecke_km' ? 1 : 0) + einheit + ' je Stunde' + (med[k] ? ' (Server: ' + zahl(med[k], k === 'strecke_km' ? 1 : 0) + ')' : '') : '');
  const werte = [['Spielzeit', dauerLang(p.spielzeit_s), rang('spielzeit_s')], ['Zuletzt', on ? 'jetzt' : (p.zuletzt_ms ? zeit(p.zuletzt_ms) : '–'), ''],
    ['Tode', p.tode, rang('tode')], ['Monster besiegt', p.mob_kills, [rang('mob_kills'), jeH('mob_kills', '')].filter(Boolean).join(' · ')],
    ['Spieler besiegt', p.spieler_kills, ''],
    ['Strecke', zahl(p.strecke_km, 1) + ' km', [rang('strecke_km'), jeH('strecke_km', ' km')].filter(Boolean).join(' · ')],
    ['Abgebaut', p.abgebaut.toLocaleString('de-DE'), [rang('abgebaut'), jeH('abgebaut', '')].filter(Boolean).join(' · ')],
    ['Hergestellt', p.hergestellt.toLocaleString('de-DE'), rang('hergestellt')], ['Sprünge', (p['sprünge'] || 0).toLocaleString('de-DE'), ''],
    ['Fortschritte', p.fortschritte, rang('fortschritte')], ['Geld', p.geld != null ? p.geld.toLocaleString('de-DE') : '–', ''],
    ['Letzter Ort', p.ort ? p.ort.welt + ' ' + p.ort.x + ' / ' + p.ort.z : '–', '']];
  $('profil-werte').replaceChildren(...werte.map(([k, v, unter]) => el('div', { class: 'profil-wert' }, el('small', { class: 'neben', text: k }),
    el('strong', { text: String(v) }), unter ? el('small', { class: 'neben', text: unter }) : null)));
  const w = p.woche;
  $('profil-woche').hidden = !w;
  if (w) {
    $('profil-woche').replaceChildren(el('h3', { text: 'Letzte 7 Tage' + (w.seit ? ' (seit ' + bilanzDatum(w.seit) + ')' : '') }),
      el('div', { class: 'zeile' }, ...[['spielzeit_s', 'gespielt'], ['abgebaut', 'abgebaut'], ['strecke_km', 'gelaufen'], ['mob_kills', 'Monster'], ['tode', 'Tode'], ['fortschritte', 'Fortschritte']]
        .map(([k, t]) => el('span', { class: 'profil-woche-wert' }, el('b', { text: rlWert(k, w[k] || 0) }), ' ' + t))));
  }
  const auswahl = $('profil-vergleich');
  auswahl.replaceChildren(el('option', { value: '', text: '– Spieler wählen –' }),
    ...buch.spieler.filter((x) => x.uuid !== p.uuid).map((x) => el('option', { value: x.uuid, text: x.name })));
  auswahl.dataset.uuid = p.uuid;
  $('profil-vergleich-tabelle').hidden = true;
  const akt = (text, art, klasse) => el('button', { class: 'klein ' + (klasse || ''), text, onclick: (e) => spieler(e.target, art, p.name) });
  $('profil-aktionen').replaceChildren(...[
    el('button', { class: 'klein primär', text: 'Auf der Karte', onclick: () => {
      $('profil').close();
      wechsle('leitstand');
      setTimeout(() => {
        const live = karte.spieler.find((x) => x.name === p.name);
        if (live) { setzeFolgen(p.name); zeigeSpieler(live, true); return; }
        if (!p.ort) { melde('Kein bekannter Ort.', true); return; }
        zeigeSpieler({ name: p.name, welt: p.ort.welt, x: p.ort.x, y: p.ort.y, z: p.ort.z }, true);
      }, 700);
    } }),
    on ? akt('Kicken', 'kick') : null, p.op ? akt('OP entziehen', 'deop') : akt('OP geben', 'op'),
    p.whitelist ? akt('Von der Whitelist', 'whitelist-remove') : akt('Auf die Whitelist', 'whitelist-add'),
    p['gebannt'] ? akt('Bann aufheben', 'pardon', 'ok') : akt('Bannen', 'ban', 'gefahr')].filter(Boolean));
  const liste = (titel, einträge) => el('div', { class: 'profil-liste' }, el('h2', { text: titel }),
    ...(einträge || []).map(([n, v]) => el('div', { class: 'zeile' }, el('span', { text: n.replace(/_/g, ' ') }), el('span', { class: 'neben', text: Number(v).toLocaleString('de-DE') }))));
  $('profil-listen').replaceChildren(liste('Meist abgebaut', p.abgebaut_top), liste('Besiegt', p['getötet_top']),
    liste('Gestorben durch', p['getötet_von']), liste('Hergestellt', p.hergestellt_top));
  $('profil').showModal();
}

$('profil-zu').addEventListener('click', () => $('profil').close());
// Vergleich zweier Spieler (2026-12-13): Server rechnet, wer je Kategorie vorn liegt (bei Toden: weniger).
$('profil-vergleich').addEventListener('change', async (ev) => {
  const b = ev.target.value;
  const t = $('profil-vergleich-tabelle');
  if (!b) { t.hidden = true; return; }
  let d;
  try { d = await api('spielerbuch/vergleich?a=' + encodeURIComponent(ev.target.dataset.uuid) + '&b=' + encodeURIComponent(b)); } catch (e) { melde(e.message, true); return; }
  $('pv-a').textContent = d.a.name;
  $('pv-b').textContent = d.b.name;
  const typ = (x) => (x.einordnung && x.einordnung.typ ? x.einordnung.typ.name : '–');
  $('pv-zeilen').replaceChildren(el('tr', null, el('td', { text: 'Spielertyp' }), el('td', { class: 'rechts', text: typ(d.a) }), el('td', { class: 'rechts', text: typ(d.b) })),
    ...d.kategorien.map((k) => el('tr', null, el('td', { text: k.name }),
      el('td', { class: 'rechts' + (k.vorn === 'a' ? ' vorn' : ''), text: rlWert(k['schlüssel'], k.a) + (k.vorn === 'a' ? ' ★' : '') }),
      el('td', { class: 'rechts' + (k.vorn === 'b' ? ' vorn' : ''), text: rlWert(k['schlüssel'], k.b) + (k.vorn === 'b' ? ' ★' : '') }))));
  t.hidden = false;
});
$('profil').addEventListener('click', (ev) => { if (ev.target === $('profil')) $('profil').close(); });

// ---------------------------------------------------------------- Automatik

async function ladeAutomatik() {
  let d;
  try { d = await api('automatik'); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  $('auto-neustart-an').checked = d.neustart_an;
  $('auto-neustart-zeit').value = d.neustart_zeit;
  $('auto-neustart-vorlauf').value = String(d.neustart_vorlauf_s);
  $('auto-bericht-an').checked = d.bericht_an;
  $('auto-bericht-zeit').value = d.bericht_zeit;
  $('auto-alarme-an').checked = d.alarme_an;
  $('auto-tps').value = d.tps_unter;
  $('auto-platte').value = d['platte_über'];
  $('auto-ram').value = d['ram_über'];
  $('auto-mspt').value = d['mspt_über'];
  $('auto-sicherung').value = d.sicherung_max_h;
  $('auto-grief-an').checked = d.grief_an;
  $('auto-grief-grenze').value = d.grief_grenze;
  $('auto-grief-takt').value = d.grief_takt_min;
  $('auto-grief-frei').value = (d.grief_ausnahmen || []).join(', ');
  $('auto-webhook-art').value = d.webhook_art;
  $('auto-webhook-url').value = d.webhook_url;
  zeigeAutomatikÜberblick(d);
  zeigeZeitplan(d.zeitplan || []);
  ladeBericht();
  ladeAlarmverlauf();
}

// Überblick (2026-12-13): was gerade los ist und was als Nächstes passiert – vorher stand nur „Aktiv: platte:/srv“ als
// roher Schlüssel unter dem Formular, ob der Neustart heute schon lief, sah man nicht.
function wannText(ms) {
  if (!ms || ms < 0) return ['aus', ''];
  const d = new Date(ms);
  const heute = new Date();
  const morgen = new Date(heute.getTime() + 86400000);
  const tag = d.toDateString() === heute.toDateString() ? 'heute' : d.toDateString() === morgen.toDateString() ? 'morgen' : d.toLocaleDateString('de-DE');
  return [d.toLocaleTimeString('de-DE', { hour: '2-digit', minute: '2-digit' }) + ' Uhr', tag];
}
function zustellText(z) {
  if (!z || !z.zeit_ms) return '';
  return (z.ok ? '✓ zugestellt' : '✗ nicht zugestellt') + (z.test ? ' (Test)' : '') + ' · ' + vorWann(z.zeit_ms)
    + (z.ok ? ' · HTTP ' + z.status : ' · ' + (z.fehler || 'HTTP ' + z.status));
}
function zeigeAutomatikÜberblick(d) {
  const namen = d.alarme_namen || [];
  $('ao-alarme').textContent = d.alarme_an ? String(namen.length) : 'aus';
  $('ao-alarme').className = !d.alarme_an ? 'warn-text' : namen.length ? 'schlecht' : 'gut';
  $('ao-alarme-text').textContent = !d.alarme_an ? 'Alarme sind abgeschaltet' : namen.length ? namen.join(', ') : 'alles ruhig';
  const [nz, nt] = wannText(d['nächster_neustart_ms']);
  $('ao-neustart').textContent = nz;
  $('ao-neustart-text').textContent = d.neustart_an ? nt + ' · Vorlauf ' + Math.round(d.neustart_vorlauf_s / 60) + ' min mit Ansage' : 'täglicher Neustart ist aus';
  const [bz2, bt] = wannText(d['nächster_bericht_ms']);
  $('ao-bericht').textContent = bz2;
  $('ao-bericht-text').textContent = d.bericht_an ? bt + ' · als Notiz „dev01 / Bericht …“' : 'Tagesbericht ist aus';
  const z = d.webhook_zuletzt || {};
  const eingetragen = !!d.webhook_url;
  $('ao-webhook').textContent = !eingetragen ? 'aus' : !z.zeit_ms ? d.webhook_art : z.ok ? '✓ ' + d.webhook_art : '✗ ' + d.webhook_art;
  $('ao-webhook').className = !eingetragen ? '' : !z.zeit_ms ? '' : z.ok ? 'gut' : 'schlecht';
  $('ao-webhook-text').textContent = !eingetragen ? 'keine Adresse eingetragen' : z.zeit_ms ? zustellText(z) : 'noch nichts gesendet – Testmeldung probieren';
  $('auto-webhook-stand').textContent = eingetragen ? (z.zeit_ms ? 'Zuletzt: ' + zustellText(z) : '') : '';
}

// Alarmverlauf (2026-12-13, Alarmverlauf.java): Eintreten und Erholung mit Dauer, über Neustarts erhalten.
const av = { einträge: [], statistik: [] };
async function ladeAlarmverlauf() {
  let d;
  try { d = await api('automatik/verlauf?anzahl=200'); } catch (e) { return; }
  av.einträge = d['einträge'] || [];
  av.statistik = d.statistik || [];
  zeigeAlarmverlauf();
}
function zeigeAlarmverlauf() {
  const f = $('av-filter').value;
  const namen = [...new Set(av.einträge.map((e) => e.name))].sort();
  const sel = $('av-filter');
  if (sel.options.length !== namen.length + 2) {
    sel.replaceChildren(el('option', { value: '', text: 'alle' }), el('option', { value: 'offen', text: 'nur offene' }),
      ...namen.map((n) => el('option', { value: 'n:' + n, text: n })));
    sel.value = [...sel.options].some((o) => o.value === f) ? f : '';
  }
  const liste = av.einträge.filter((e) => !sel.value || (sel.value === 'offen' ? e.offen_s != null : e.name === sel.value.slice(2)));
  $('av-liste').replaceChildren(...liste.map((e) => el('tr', null,
    el('td', { text: zeit(e.zeit_ms) }),
    el('td', null, el('span', { class: 'marke-status ' + (e.an ? 'fehler' : 'ok'), text: e.an ? '⚠ ' : '✓ ' }), e.name),
    el('td', { text: e.text }),
    el('td', { text: e.offen_s != null ? 'seit ' + dauer(e.offen_s) : e.dauer_s != null ? dauer(e.dauer_s) : '–' }))));
  if (!liste.length) $('av-liste').append(el('tr', null, el('td', { colspan: '4', class: 'neben', text: av.einträge.length ? 'Nichts in diesem Filter.' : 'Noch kein Alarm aufgezeichnet – gut so.' })));
  $('av-statistik').textContent = av.statistik.length ? 'Letzte 7 Tage: ' + av.statistik.map((s) => s.name + ' ' + s.anzahl + '×'
    + (s.dauer_s ? ' (' + dauer(s.dauer_s) + ')' : '')).join(' · ') : '';
}
$('av-filter').addEventListener('change', zeigeAlarmverlauf);

function zeigeZeitplan(liste) {
  const tb = $('zp-liste');
  tb.replaceChildren();
  if (!liste.length) {
    tb.append(el('tr', null, el('td', { colspan: '6', class: 'neben', text: 'Noch kein Eintrag.' })));
    return;
  }
  for (const e of liste) {
    const wann = e.modus === 'täglich' ? 'täglich ' + e.zeit : 'alle ' + e.alle_min + ' min';
    const an = el('input', { type: 'checkbox', title: 'an/aus', onchange: (ev) => aktion(null, async () => {
      await api('automatik/zeitplan', { nr: String(e.nr), an: ev.target.checked ? 'ja' : 'nein' });
      return ev.target.checked ? 'Eingeschaltet.' : 'Ausgeschaltet.';
    }) });
    an.checked = e.an;
    tb.append(el('tr', { class: e.an ? '' : 'aus' },
      el('td', null, an, ' ', String(e.nr)),
      el('td', null, el('span', { class: 'zp-art', text: e.art === 'befehl' ? 'Befehl' : 'Ansage' }), ' ',
        el('code', { text: (e.art === 'befehl' ? '/' : '') + e.text })),
      el('td', { text: wann + (e.nur_mit_spielern ? ' · nur mit Spielern' : '') }),
      el('td', { text: String(e['läufe'] || 0) }),
      el('td', { text: e['läufe'] ? zeit(e.zuletzt) : '–' }),
      el('td', null,
        el('button', { class: 'klein leise', text: 'Jetzt', title: 'sofort ausführen', onclick: (ev) => aktion(ev.target, async () => {
          const r = await api('automatik/zeitplan-jetzt', { nr: String(e.nr) });
          ladeAutomatik();
          return r.antwort ? 'Ausgeführt: ' + r.antwort.trim() : 'Ausgeführt.';
        }) }),
        el('button', { class: 'klein leise', text: 'Entfernen', onclick: (ev) => aktion(ev.target, async () => {
          if (!confirm('Eintrag ' + e.nr + ' entfernen?')) return '';
          await api('automatik/zeitplan-entfernen', { nr: String(e.nr) });
          ladeAutomatik();
          return 'Entfernt.';
        }) }))));
  }
}

function zeitplanModus() {
  const täglich = $('zp-modus').value === 'täglich';
  $('zp-zeit').hidden = !täglich;
  $('zp-alle').hidden = täglich;
  $('zp-min').hidden = täglich;
  $('zp-text').placeholder = $('zp-art').value === 'befehl' ? 'Befehl ohne /, z. B. weather clear' : 'Text der Ansage';
}
$('zp-modus').addEventListener('change', zeitplanModus);
$('zp-art').addEventListener('change', zeitplanModus);
$('zp-form').addEventListener('submit', (ev) => {
  ev.preventDefault();
  aktion(ev.submitter, async () => {
    await api('automatik/zeitplan', { art: $('zp-art').value, modus: $('zp-modus').value, alle_min: $('zp-alle').value,
      zeit: $('zp-zeit').value, text: $('zp-text').value, nur_mit_spielern: $('zp-spieler').checked ? 'ja' : 'nein' });
    $('zp-text').value = '';
    ladeAutomatik();
    return 'Eintrag angelegt.';
  });
});

async function ladeBericht() {
  try { $('bericht-text').textContent = (await api('bericht')).text; } catch (e) { /* Leitstand fehlt */ }
}

function speichereAutomatik(ev, felder) {
  ev.preventDefault();
  aktion(ev.submitter, async () => { await api('automatik', felder()); ladeAutomatik(); return 'Gespeichert.'; });
}

$('auto-neustart').addEventListener('submit', (ev) => speichereAutomatik(ev, () => ({ neustart_an: $('auto-neustart-an').checked ? 'ja' : 'nein',
  neustart_zeit: $('auto-neustart-zeit').value, neustart_vorlauf_s: $('auto-neustart-vorlauf').value })));
$('auto-bericht').addEventListener('submit', (ev) => speichereAutomatik(ev, () => ({ bericht_an: $('auto-bericht-an').checked ? 'ja' : 'nein',
  bericht_zeit: $('auto-bericht-zeit').value })));
$('auto-alarme').addEventListener('submit', (ev) => speichereAutomatik(ev, () => ({ alarme_an: $('auto-alarme-an').checked ? 'ja' : 'nein',
  tps_unter: $('auto-tps').value, 'platte_über': $('auto-platte').value, 'ram_über': $('auto-ram').value,
  'mspt_über': $('auto-mspt').value, sicherung_max_h: $('auto-sicherung').value, grief_an: $('auto-grief-an').checked ? 'ja' : 'nein', grief_grenze: $('auto-grief-grenze').value, grief_takt_min: $('auto-grief-takt').value,
  grief_ausnahmen: $('auto-grief-frei').value })));
$('auto-webhook').addEventListener('submit', (ev) => speichereAutomatik(ev, () => ({ webhook_art: $('auto-webhook-art').value,
  webhook_url: $('auto-webhook-url').value })));
// Testmeldung wartet auf die Antwort des Dienstes (Automatik.testeWebhook) und zeigt sie neben dem Knopf.
$('auto-test').addEventListener('click', async (e) => {
  const knopf = e.target;
  knopf.disabled = true;
  $('auto-webhook-stand').textContent = 'Sende Testmeldung …';
  try {
    const r = await api('automatik/test', {});
    $('auto-webhook-stand').textContent = r.antwort;
    melde(r.antwort, !(r.zustellung && r.zustellung.ok));
    ladeAutomatik();
  } catch (x) {
    $('auto-webhook-stand').textContent = x.message;
    if (x.status !== 401) melde(x.message, true);
  } finally {
    knopf.disabled = false;
  }
});
$('bericht-jetzt').addEventListener('click', (e) => aktion(e.target, async () => { await api('bericht', {}); ladeBericht(); return 'Bericht als Notiz gespeichert.'; }));
$('bericht-neu').addEventListener('click', ladeBericht);

// ---------------------------------------------------------------- Plugins

async function ladePlugins() {
  let d;
  let ab;
  try { [d, ab] = await Promise.all([api('plugins'), api('ablage')]); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  $('plugin-anzahl').textContent = d.plugins.length + ' Dateien';
  $('plugin-tabelle').replaceChildren(...d.plugins.map((p) => el('tr', null,
    el('td', null, el('strong', { text: p.name || '?' }), el('div', { class: 'neben', text: p.description || p.fehler || '' })),
    el('td', { text: p.version || '–' }), el('td', null, el('code', { text: p.datei })), el('td', { text: bytes(p.bytes) }),
    el('td', { text: zeit(p.zeit_ms) }),
    el('td', null, el('span', { class: 'marke-status ' + (p.aktiv === true ? 'ok' : p.aktiv === false ? 'fehler' : ''),
      text: p.aktiv === true ? 'geladen' : p.aktiv === false ? 'nicht geladen' : '–' })),
    el('td', { class: 'rechts' }, el('button', { class: 'klein leise', text: 'Vorige Fassung', onclick: async (e) => {
      if (!await frage('Vorige Fassung von ' + p.datei + '?', 'Die zuletzt gesicherte Fassung kommt zurück (die aktuelle wird gesichert). Danach Neustart in 1 min mit Ansage.', 'Zurückholen')) return;
      aktion(e.target, async () => { const r = await api('plugins/zurück', { datei: p.datei, vorlauf: 60 }); ladePlugins(); ladeÜbersicht(); return r.antwort; });
    } })))));
  const jars = ab.dateien.filter((f) => f.name.toLowerCase().endsWith('.jar'));
  $('plugin-ablage').replaceChildren(...jars.map((f) => el('option', { value: f.id, text: f.name + ' · ' + f.version + ' · ' + f.projekt + ' · ' + zeit(f.zeit_ms) })));
  $('plugin-ablage-hinweis').textContent = jars.length ? '' : 'Noch kein JAR in der Ablage – unter Werkstatt → Ablage hochladen.';
}

$('plugin-formular').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  const id = $('plugin-ablage').value;
  if (!id) return;
  const text = $('plugin-ablage').selectedOptions[0].textContent;
  const v = Number($('plugin-vorlauf').value);
  if (!await frage('Plugin einspielen?', text + '\n\n' + (v < 0 ? 'Ohne Neustart – wirkt beim nächsten.' : 'Danach Neustart in ' + v + ' s mit Ansage.'), 'Einspielen')) return;
  aktion(ev.submitter, async () => { const r = await api('plugins/einspielen', { id, vorlauf: v }); ladePlugins(); ladeÜbersicht(); return r.antwort; });
});

// ---------------------------------------------------------------- Claude für den Baumeister (KI-Seite, 2026-12-08)

const CL_FELDER = { 'cl-modus': 'claude.modus', 'cl-vera': 'claude.vera', 'cl-modell': 'claude.modell', 'cl-aufwand': 'claude.aufwand',
  'cl-schritte': 'claude.max-schritte', 'cl-bloecke': 'claude.max-blöcke', 'cl-ausdehnung': 'claude.max-ausdehnung', 'cl-tokens': 'claude.max-tokens' };
const cl = { stand: '', werte: {} };

async function ladeClaudeBaumeister() {
  let d;
  let bm;
  try { [d, bm] = await Promise.all([api('plugin/einstellungen'), api('baumeister').catch(() => null)]); } catch (e) { return; }
  cl.stand = d.stand;
  cl.werte = {};
  for (const e of d['einträge']) if (e.pfad.startsWith('claude.')) cl.werte[e.pfad] = e.wert;
  const fehlt = !('claude.modus' in cl.werte);
  for (const [id, pfad] of Object.entries(CL_FELDER)) {
    const f = $(id);
    f.disabled = fehlt;
    if (fehlt) continue;
    if (f.type === 'checkbox') f.checked = cl.werte[pfad] === 'true'; else f.value = cl.werte[pfad];
  }
  $('cl-speichern').disabled = fehlt;
  const c = bm && bm.claude;
  $('cl-stand').textContent = fehlt ? 'In config.yml des Plugins fehlt der Abschnitt claude (Plugin ab 2026-12-08).'
    : c ? 'Seit dem letzten Serverstart: ' + c['aufträge'] + ' Aufträge an Claude, ' + zahl(c.kosten_eur, 2) + ' €'
      + (c.zuletzt_ok_ms ? ' · zuletzt ' + zeit(c.zuletzt_ok_ms) : '') + (c.letzter_fehler ? ' · letzter Fehler: ' + c.letzter_fehler : '') : '';
}

$('cl-speichern').addEventListener('click', async (ev) => {
  const felder = { stand: cl.stand };
  let n = 0;
  for (const [id, pfad] of Object.entries(CL_FELDER)) {
    const f = $(id);
    // Vorher (2026-12-08) gingen min/max der Zahlenfelder nie in die Prüfung ein – so kam claude.max-tokens = 320000
    // in die config, und das Plugin warnte bei jedem Start („liegt außerhalb 1000–64000“). Jetzt wird vorher geprüft.
    if (!f.checkValidity()) { f.reportValidity(); melde(f.labels[0] ? f.labels[0].textContent + ': ' + f.validationMessage : f.validationMessage, true); return; }
    const v = f.type === 'checkbox' ? (f.checked ? 'true' : 'false') : String(f.value).trim();
    if (v !== cl.werte[pfad]) { felder['w.' + pfad] = v; n++; }
  }
  if (!n) { melde('Keine Änderung.'); return; }
  if (felder['w.claude.modus'] && felder['w.claude.modus'] !== 'aus' && !await frage('Claude für den Baumeister einschalten?',
    'Baupläne' + ($('cl-vera').checked ? ' und Vera' : '') + ' laufen dann ' + (felder['w.claude.modus'] === 'immer' ? 'immer' : 'ohne lokales Modell') + ' über die Claude API und kosten aus dem Monatsbudget.', 'Einschalten')) return;
  aktion(ev.target, async () => { const r = await api('plugin/einstellungen', felder); await ladeClaudeBaumeister(); return r.antwort || 'Gespeichert.'; });
});

// ---------------------------------------------------------------- Claude je Tag (KI-Seite)

// Säulen je Tag des Monats (UTC-Tage der Anbindung). Ohne Tage (Anbindung vor 2026-12-08): nichts zeichnen.
function zeichneTage(tage) {
  const svg = $('ki-tage');
  svg.replaceChildren();
  const ns = 'http://www.w3.org/2000/svg';
  const liste = Object.entries(tage);
  if (!liste.length) { $('ki-tage-text').textContent = ''; return; }
  const max = Math.max(0.01, ...liste.map(([, v]) => v));
  const w = 310 / 31;
  for (const [tag, v] of liste) {
    const i = Number(tag.slice(8, 10)) - 1;
    const h = Math.max(1, (v / max) * 60);
    const r = document.createElementNS(ns, 'rect');
    r.setAttribute('x', (i * w + 1).toFixed(1));
    r.setAttribute('y', (66 - h).toFixed(1));
    r.setAttribute('width', (w - 2).toFixed(1));
    r.setAttribute('height', h.toFixed(1));
    r.setAttribute('class', 'tag-säule');
    const t = document.createElementNS(ns, 'title');
    t.textContent = tag + ': ' + zahl(v, 2) + ' €';
    r.append(t);
    svg.append(r);
  }
  const [teuer, eur] = liste.reduce((a, b) => (b[1] > a[1] ? b : a));
  $('ki-tage-text').textContent = 'Je Tag: teuerster ' + teuer.slice(8, 10) + '.' + teuer.slice(5, 7) + '. mit ' + zahl(eur, 2) + ' €';
}

// ---------------------------------------------------------------- Heute (Übersicht)

async function ladeHeute() {
  let d;
  try { d = await api('heute'); } catch (e) { return; }
  const v = d.verlauf || {};
  const namen = d.spieler_heute || [];
  $('heute-zeit').textContent = new Date().toLocaleDateString('de-DE', { weekday: 'long', day: 'numeric', month: 'long' });
  $('heute-spieler').textContent = namen.length;
  $('heute-spieler-text').textContent = (namen.length ? namen.slice(0, 4).join(', ') + (namen.length > 4 ? ' …' : '') + ' · ' : '')
    + 'Spitze ' + (v.spitze_spieler ?? '–') + ' · ' + Math.round((v.minuten_mit_spielern || 0) / 6) / 10 + ' h belebt';
  const b = d.bauten || {};
  $('heute-bauten').textContent = b.anzahl ?? '–';
  $('heute-bauten-text').textContent = b.anzahl ? (b['blöcke'] || 0).toLocaleString('de-DE') + ' Blöcke' + (b.mit_claude ? ' · ' + b.mit_claude + ' mit Claude' : '') : 'noch nichts gebaut';
  const m = d.claude_monat || {};
  $('heute-claude').textContent = m.ausgegeben_eur != null ? zahl(m.ausgegeben_eur, 2) + ' €' : '–';
  $('heute-claude-text').textContent = (m.limit_eur ? 'von ' + zahl(m.limit_eur, 0) + ' € · ' : '') + 'Modus ' + (d.claude_modus || 'aus');
  const a = d.aussen || {};
  $('heute-aussen').textContent = a.ok ? '✓ ja' : '✗ nein';
  $('heute-aussen').className = a.ok ? 'gut' : 'schlecht';
  $('heute-aussen-text').textContent = a.ok ? (a.name ? a.name : 'öffentliche Adresse') + (a.antwort ? ' · ' + a.antwort : '') : (a.grund || '');
  const al = d.alarme || [];
  $('heute-alarme').textContent = al.length;
  $('heute-alarme').className = al.length ? 'schlecht' : 'gut';
  $('heute-alarme-text').textContent = al.length ? al.slice(0, 3).join(', ') : 'alles ruhig';
  const lg = d.leistung || {};
  const t = lg.tick || {};
  const vg = lg.vorgenerierung;
  $('heute-takt').textContent = lg.veraltet || !t.ticks ? '–' : zahl(t.tps, 1) + ' TPS';
  $('heute-takt').className = lg.veraltet || !t.ticks ? '' : t.tps >= 19.5 && t.mspt < 30 ? 'gut' : t.tps >= 18 ? 'warn-text' : 'schlecht';
  $('heute-takt-text').textContent = (t.mspt >= 0 ? 'Ø ' + zahl(t.mspt, 1) + ' ms je Tick' : (lg.veraltet ? 'Plugin schreibt nicht' : ''))
    + (vg && vg['läuft'] ? ' · Vorgenerierung ' + zahl(vg.fertig / vg.gesamt * 100, 0) + ' %' : '');
  if (d.alarme_namen && d.alarme_namen.length) $('heute-alarme-text').textContent = d.alarme_namen.slice(0, 3).join(', ');
  zeigeAmpeln(d.ampeln || [], d.gesamt || {});
  zeigeVergleich(d.vergleich);
}

// Ampeln (2026-12-13): eine Gesamtampel und je Bereich ein Chip, der zur passenden Seite führt. Stufen und Texte
// rechnet der Server (Ampel.java, mit den Schwellen der Automatik) – die Seite färbt nur.
const AMPEL_WORT = { gut: 'gut', warn: 'beobachten', schlecht: 'handeln', grau: 'keine Daten' };
function zeigeAmpeln(signale, gesamt) {
  const band = $('heute-ampel');
  band.className = 'ampel-band ' + (gesamt.stufe || 'grau');
  $('heute-gesamt').textContent = gesamt.text || '–';
  const schlimm = signale.filter((x) => x.stufe === 'schlecht' || x.stufe === 'warn');
  $('heute-gesamt-text').textContent = schlimm.length ? schlimm.map((x) => x.bereich + ': ' + x.text).join(' · ') : '';
  $('heute-signale').replaceChildren(...signale.map((x) => el('button', {
    class: 'ampel-chip ' + x.stufe, role: 'listitem', title: x.bereich + ' – ' + AMPEL_WORT[x.stufe] + ': ' + x.text,
    'aria-label': x.bereich + ', ' + AMPEL_WORT[x.stufe] + ': ' + x.text, onclick: () => wechsle(x.seite),
  }, el('i', { 'aria-hidden': 'true' }), el('span', { text: x.bereich }), el('small', { text: x.text }))));
}

// Vergleich heute / gestern / Vorwoche bis zur selben Uhrzeit (Metriken.vergleich). Pfeil und Farbe aus der Richtung
// des Servers; „besser“ hängt von der Kennzahl ab (mehr Spieler gut, mehr CPU nicht).
const VERGLEICH = [
  ['spielerstunden', 'Spielerstunden', 1, '', true],
  ['spitze_spieler', 'Höchstens gleichzeitig', 0, '', true],
  ['tps_mittel', 'TPS im Mittel', 1, '', true],
  ['antwort_prozent', 'Server antwortete', 1, ' %', true],
  ['cpu_mittel', 'Prozessor im Mittel', 0, ' %', false],
];
function trendZelle(wert, tr, stellen, einheit, mehrIstGut) {
  const td = el('td', { class: 'rechts' }, wert < 0 ? '–' : zahl(wert, stellen) + einheit);
  if (tr) {
    const pfeil = tr.richtung === 'hoch' ? '▲' : tr.richtung === 'runter' ? '▼' : '＝';
    const gut = tr.richtung === 'gleich' ? '' : (tr.richtung === 'hoch') === mehrIstGut ? 'gut' : 'schlecht';
    // Vorzeichen selbst setzen: zahl() zeigt negative Werte als „–“ (dort heißt -1 „fehlt“).
    const mitVz = (v, st) => (v > 0 ? '+' : v < 0 ? '−' : '±') + zahl(Math.abs(v), st);
    const text = tr.richtung === 'gleich' ? 'gleich' : mitVz(tr.differenz, stellen) + einheit
      + (tr.prozent != null && einheit !== ' %' ? ' (' + mitVz(tr.prozent, 0) + ' %)' : '');
    td.append(el('small', { class: 'trend ' + gut, text: ' ' + pfeil + ' ' + text }));
  }
  return td;
}
function zeigeVergleich(v) {
  const tb = $('heute-vergleich');
  if (!v) { tb.replaceChildren(el('tr', null, el('td', { colspan: '4', class: 'neben', text: 'Noch kein Verlauf.' }))); return; }
  tb.replaceChildren(...VERGLEICH.map(([k, name, stellen, einheit, mehr]) => {
    const t = (v.trend || {})[k] || {};
    return el('tr', null, el('td', { text: name }),
      el('td', { class: 'rechts' }, el('strong', { text: v.heute[k] < 0 ? '–' : zahl(v.heute[k], stellen) + einheit })),
      trendZelle(v.gestern[k], t.gestern, stellen, einheit, mehr), trendZelle(v.vorwoche[k], t.vorwoche, stellen, einheit, mehr));
  }));
  if (v.vorwoche.gemessen_min < 30) tb.append(el('tr', null, el('td', { colspan: '4', class: 'neben', text: 'Für die Vorwoche fehlen Messwerte – der Verlauf reicht 8 Tage zurück, sobald das Dashboard so lange läuft.' })));
}
$('heute-takt-k').addEventListener('click', () => wechsle('leistung'));

// ---------------------------------------------------------------- Welt steuern (Server & Spieler)

for (const b of document.querySelectorAll('[data-zeit]')) {
  b.addEventListener('click', () => aktion(b, async () => (await api('welt/zeit', { zeit: b.dataset.zeit })).antwort || 'Zeit gesetzt.'));
}
for (const b of document.querySelectorAll('[data-wetter]')) {
  b.addEventListener('click', () => aktion(b, async () => (await api('welt/wetter', { wetter: b.dataset.wetter })).antwort || 'Wetter gesetzt.'));
}
$('regeln-laden').addEventListener('click', (ev) => aktion(ev.target, async () => {
  const d = await api('welt/regeln');
  const box = $('regeln');
  box.hidden = false;
  box.replaceChildren(...d.regeln.map((r) => {
    let feld;
    if (r.typ === 'bool') {
      feld = el('select', null, el('option', { value: 'true', text: 'an' }), el('option', { value: 'false', text: 'aus' }));
    } else {
      feld = el('input', { type: 'number', min: String(r.min), max: String(r.max), class: 'zahl' });
    }
    feld.value = r.wert;
    feld.addEventListener('change', () => aktion(feld, async () => {
      const a = await api('welt/regel', { regel: r.name, wert: feld.value });
      r.wert = feld.value;
      return a.antwort || 'Gesetzt.';
    }));
    return el('div', { class: 'einstellung' }, el('div', null, el('code', { text: r.name }), el('p', { class: 'neben', text: r.text })), feld);
  }));
  $('regeln-laden').textContent = 'Neu laden';
  return d.regeln.length + ' Spielregeln';
}));

// ---------------------------------------------------------------- Aktivität (Übersicht)

const WOCHENTAGE = ['Mo', 'Di', 'Mi', 'Do', 'Fr', 'Sa', 'So'];

// Heatmap Wochentag × Stunde aus dem 7-Tage-Verlauf. Farbe = Spieler im Mittel (relativ zur vollsten Stunde), leer =
// nicht gemessen (Dashboard lief nicht). Gezeichnet aus div-Zellen statt Canvas: Tooltip (title) und Tastatur gratis.
async function ladeAktivität() {
  let d;
  try { d = await api('aktivität'); } catch (e) { return; }
  const box = $('aktivität');
  const zellen = new Map(d.zellen.map((z) => [(z[0] - 1) * 24 + z[1], z]));
  const max = Math.max(0.01, ...d.zellen.map((z) => z[4]));
  const kinder = [el('span', { class: 'hm-ecke' })];
  for (let h = 0; h < 24; h++) kinder.push(el('span', { class: 'hm-kopf', text: h % 3 === 0 ? String(h) : '' }));
  let ruhig = null;
  for (let t = 0; t < 7; t++) {
    kinder.push(el('span', { class: 'hm-tag', text: WOCHENTAGE[t] }));
    for (let h = 0; h < 24; h++) {
      const z = zellen.get(t * 24 + h);
      if (!z) { kinder.push(el('span', { class: 'hm-zelle leer', title: WOCHENTAGE[t] + ' ' + h + ' Uhr: nicht gemessen' })); continue; }
      const stufe = z[4] <= 0 ? 0 : Math.min(5, 1 + Math.floor((z[4] / max) * 4.999));
      kinder.push(el('span', { class: 'hm-zelle s' + stufe,
        title: WOCHENTAGE[t] + ' ' + h + '–' + (h + 1) + ' Uhr: ' + zahl(z[4], 1) + ' Spieler im Mittel, Spitze ' + z[5]
          + ', ' + z[3] + ' von ' + z[2] + ' min mit Spielern' + (z[6] >= 0 ? ', TPS ' + zahl(z[6], 1) : '') }));
      if (z[2] >= 50 && (!ruhig || z[4] < ruhig[4] || (z[4] === ruhig[4] && z[3] < ruhig[3]))) ruhig = z;
    }
  }
  box.replaceChildren(...kinder);
  const teile = [];
  if (d.voll.length) teile.push('Am vollsten: ' + WOCHENTAGE[d.voll[0] - 1] + ' ' + d.voll[1] + ' Uhr');
  if (ruhig) teile.push('ruhigste gemessene Stunde: ' + WOCHENTAGE[ruhig[0] - 1] + ' ' + ruhig[1] + ' Uhr (gut für Neustarts)');
  teile.push(Math.round(d.minuten / 60) + ' h gemessen, Zeitzone ' + d.zeitzone);
  $('aktivität-info').textContent = teile.join(' · ');
}

// ---------------------------------------------------------------- Speicher

// Breite über CSSOM (style.width), nicht als style-Attribut: Die CSP ohne 'unsafe-inline' verwirft Attribute.
function balken(box, liste, gesamt) {
  box.replaceChildren(...liste.map((b) => {
    const füllung = el('div');
    füllung.style.width = Math.max(0.5, (b.bytes / Math.max(1, gesamt)) * 100).toFixed(1) + '%';
    return el('div', { class: 'belegung' },
      el('div', { class: 'belegung-kopf' }, el('span', null, el('strong', { text: b.name }), ' ', el('small', { class: 'neben', text: b.art + ' · ' + (b.dateien === 1 ? '1 Datei' : b.dateien.toLocaleString('de-DE') + ' Dateien') })),
        el('span', { text: bytes(b.bytes) })),
      el('div', { class: 'balken' }, füllung));
  }));
  if (!liste.length) box.append(el('p', { class: 'neben', text: 'Keine Daten.' }));
}

async function ladeSpeicher(neu) {
  let d;
  try { d = await api('speicher' + (neu ? '?neu=ja' : '')); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  $('speicher-summe').textContent = bytes(d.gesamt);
  $('speicher-platte').textContent = d.platte.frei != null
    ? 'im Ordner ' + d.ordner + ' · Platte: ' + bytes(d.platte.frei) + ' frei von ' + bytes(d.platte.gesamt) : '';
  $('speicher-stand').textContent = 'gemessen ' + zeit(d.stand_ms) + ' in ' + d.dauer_ms + ' ms'
    + (d.unlesbar ? ' · ' + d.unlesbar + ' Dateien nicht lesbar' : '');
  balken($('speicher-balken'), d.bereiche, d.gesamt);
  const welt = d.welten.reduce((s, w) => s + w.bytes, 0);
  balken($('speicher-welten'), d.welten, welt);
  $('speicher-dateien').replaceChildren(...d['größte'].map((f) => el('tr', null,
    el('td', null, el('code', { text: f.pfad })), el('td', { text: bytes(f.bytes) }), el('td', { text: zeit(f.zeit_ms) }))));
  for (const [art, a] of Object.entries(d['aufräumbar'])) {
    $('aufräumen-' + art).textContent = 'Älter als ' + a.tage + ' Tage: ' + a.anzahl + (art === 'logs' ? ' Dateien' : ' Ordner')
      + ', ' + bytes(a.bytes) + '.';
  }
}

$('speicher-neu').addEventListener('click', (e) => aktion(e.target, () => ladeSpeicher(true)));
for (const b of document.querySelectorAll('[data-aufräumen]')) {
  b.addEventListener('click', async () => {
    const art = b.dataset['aufräumen'];
    const tage = $('aufräumen-' + art + '-tage').value;
    const was = art === 'logs' ? 'gepackte Logs und absturz-*.log' : 'Plugin-Sicherungen (die neueste bleibt)';
    if (!await frage('Endgültig löschen?', was + ', älter als ' + tage + ' Tage. Das lässt sich nicht rückgängig machen.', 'Löschen')) return;
    aktion(b, async () => { const r = await api('speicher/aufräumen', { art, tage }); ladeSpeicher(true); return r.antwort; });
  });
}

// ---------------------------------------------------------------- server.properties

const eig = { stand: '', einträge: [], geändert: new Map() };

async function ladeEigenschaften() {
  let d;
  try { d = await api('eigenschaften'); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  eig.stand = d.stand;
  eig.einträge = d['einträge'];
  eig.geändert.clear();
  zeichneEigenschaften();
}

function zeichneEigenschaften() {
  const box = $('eigenschaften');
  const filter = $('eig-filter').value.toLowerCase();
  const alle = $('eig-alle').checked;
  box.replaceChildren();
  const liste = [...eig.einträge].sort((a, b) => (b['änderbar'] - a['änderbar']));
  for (const e of liste) {
    const k = e['schlüssel'];
    if (!alle && !e['änderbar']) continue;
    if (filter && !k.toLowerCase().includes(filter) && !(e.hilfe || '').toLowerCase().includes(filter)) continue;
    const wert = eig.geändert.has(k) ? eig.geändert.get(k) : e.wert;
    let feld;
    if (!e['änderbar']) {
      feld = el('code', { class: 'neben', text: e.verborgen ? '(verborgen)' : (e.wert || '–') });
    } else if (e.typ === 'bool' || e.typ === 'wahl') {
      feld = el('select', null, ...e.optionen.map((o) => el('option', { value: o, text: e.typ === 'bool' ? (o === 'true' ? 'an (true)' : 'aus (false)') : o })));
      feld.value = wert;
    } else {
      feld = el('input', { value: wert, inputmode: e.typ === 'ganz' ? 'numeric' : 'text' });
      if (e.typ === 'text') feld.classList.add('breit');
    }
    const zeile = el('div', { class: 'einstellung' + (eig.geändert.has(k) ? ' geändert' : '') },
      el('div', null, el('code', { text: k }),
        e['änderbar'] && e.typ === 'ganz' ? el('small', { class: 'neben', text: '  ' + e.min + ' – ' + e.max }) : null,
        e.hilfe ? el('p', { class: 'neben', text: e.hilfe }) : null),
      feld);
    if (e['änderbar']) {
      feld.addEventListener('change', () => {
        if (feld.value === e.wert) eig.geändert.delete(k); else eig.geändert.set(k, feld.value);
        zeile.classList.toggle('geändert', eig.geändert.has(k));
        zeigeEigÄnderungen();
      });
    }
    box.append(zeile);
  }
  if (!box.children.length) box.append(el('p', { class: 'neben', text: 'Nichts gefunden.' }));
  zeigeEigÄnderungen();
}

function zeigeEigÄnderungen() {
  const n = eig.geändert.size;
  $('eig-geändert').textContent = n ? n + ' geändert' : '';
  $('eig-speichern').disabled = n === 0;
}

$('eig-filter').addEventListener('input', zeichneEigenschaften);
$('eig-alle').addEventListener('change', zeichneEigenschaften);
$('eig-speichern').addEventListener('click', async (ev) => {
  const liste = [...eig.geändert].map(([k, v]) => k + ' = ' + v).join('\n');
  if (!await frage('server.properties speichern?', liste + '\n\nDie alte Fassung wird gesichert. Minecraft übernimmt die Werte erst beim nächsten Neustart.', 'Speichern')) return;
  const felder = { stand: eig.stand };
  for (const [k, v] of eig.geändert) felder['w.' + k] = v;
  await aktion(ev.target, async () => { const r = await api('eigenschaften', felder); await ladeEigenschaften(); return r.antwort; });
});
$('eig-neustart').addEventListener('click', async (ev) => {
  if (!await frage('Minecraft neu starten?', 'Neustart in 5 Minuten mit Ansage im Spiel (abbrechbar).', 'Planen')) return;
  aktion(ev.target, async () => { await api('plan', { ziel: 'minecraft', aktion: 'neustart', vorlauf: 300 }); ladeÜbersicht(); return 'Neustart geplant – wird im Spiel angesagt.'; });
});

// ---------------------------------------------------------------- Fehlerbild

async function ladeFehlerbild() {
  const tage = $('fb-tage').value;
  let log;
  let ab;
  try { [log, ab] = await Promise.all([api('fehlerbild/log?tage=' + tage), api('fehlerbild/abstürze')]); } catch (e) { if (e.status !== 401) melde(e.message, true); return; }
  $('fb-info').textContent = log.meldungen + ' Meldungen in ' + log.muster_gesamt + ' Mustern · ' + log.quellen.join(', ')
    + (log['übersprungen'] ? ' · ' + log['übersprungen'] + ' Dateien übersprungen' : '')
    + (log.quittiert ? ' · ' + log.quittiert + ' quittiert' + ($('fb-alle').checked ? '' : ' (ausgeblendet)') : '');
  const zeigen = log.muster.filter((m) => $('fb-alle').checked || !m.quittiert);
  $('fb-muster').replaceChildren(...zeigen.map((m) => el('tr', { class: m.quittiert ? 'quittiert' : '' },
    el('td', { class: 'rechts' }, el('strong', { text: m.anzahl.toLocaleString('de-DE') })),
    el('td', null, el('span', { class: 'marke-status ' + (m.stufe === 'WARN' ? 'warn' : 'fehler'), text: m.stufe })),
    el('td', null, el('div', { text: m.beispiel }), el('small', { class: 'neben', text: m.quelle + (m.anzahl > 1 ? ' · Muster: ' + m.muster : '') + (m.bekannt ? ' · ' + m.bekannt : '') })),
    el('td', { class: 'neben', text: m.letztes + (m.anzahl > 1 ? ' (seit ' + m.erstes + ')' : '')
      + (m.quittiert_am && !m.quittiert ? ' · nach Quittung (' + m.quittiert_am + ') wieder aufgetreten' : '') }),
    // Bekannt und gewollt (Fehlerbild.BEKANNT): kein Knopf, nur der Grund – zurücknehmen hieße die Entscheidung ändern.
    m.bekannt ? el('td', { class: 'rechts' }, el('small', { class: 'neben', text: 'bekannt', title: m.bekannt })) :
    el('td', { class: 'rechts' }, el('button', { class: 'klein leise', text: m.quittiert ? 'Zurücknehmen' : 'Quittieren',
      onclick: (e) => aktion(e.target, async () => {
        await api('fehlerbild/quittieren', { 'schlüssel': m['schlüssel'], muster: m.muster, an: m.quittiert ? 'nein' : 'ja' });
        ladeFehlerbild();
        return m.quittiert ? 'Quittung zurückgenommen.' : 'Quittiert – erscheint erst wieder, wenn es erneut auftritt.';
      }) })))));
  if (!zeigen.length) $('fb-muster').append(el('tr', null, el('td', { colspan: 4, class: 'neben', text: 'Keine Warnungen oder Fehler im Zeitraum.' })));
  $('fb-abstürze-anzahl').textContent = ab.berichte.length === 1 ? '1 Bericht' : ab.berichte.length + ' Berichte';
  $('fb-abstürze').replaceChildren(...ab.berichte.map((b) => el('tr', null,
    el('td', { text: b.zeit || zeit(b.zeit_ms) }), el('td', { text: b.beschreibung || '–' }),
    el('td', null, el('code', { text: b.ausnahme || '–' })),
    el('td', { class: 'rechts' }, el('button', { class: 'klein leise', text: 'Lesen', onclick: (e) => aktion(e.target, async () => {
      const r = await api('fehlerbild/absturz?name=' + encodeURIComponent(b.name));
      const pre = $('fb-bericht');
      pre.hidden = false;
      pre.textContent = r.text;
      pre.scrollIntoView({ block: 'nearest' });
    }) })))));
}

$('fb-tage').addEventListener('change', ladeFehlerbild);
$('fb-alle').addEventListener('change', ladeFehlerbild);
$('fb-laden').addEventListener('click', (e) => aktion(e.target, ladeFehlerbild));

// ---------------------------------------------------------------- Sicherheitsschlüssel (WebAuthn, 2026-12-08)

// Binärwerte reisen als Base64url (Server) und als ArrayBuffer (Browser-API).
function b64uZuPuffer(s) {
  const b = atob(s.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((s.length + 3) % 4));
  return Uint8Array.from(b, (c) => c.charCodeAt(0)).buffer;
}
function pufferZuB64u(buf) {
  let s = '';
  for (const x of new Uint8Array(buf)) s += String.fromCharCode(x);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

// WebAuthn geht nur über den Namen (keine IP) und nur, wenn der Browser dem Zertifikat vertraut. Statt eines
// rätselhaften Browserfehlers sagt die Seite, was zu tun ist.
function fidoProblem(name) {
  if (!name) return 'Sicherheitsschlüssel sind auf dem Server nicht eingerichtet (fido.name).';
  if (!window.PublicKeyCredential) return 'Dieser Browser kann keine Sicherheitsschlüssel (WebAuthn).';
  if (location.hostname !== name) return 'Sicherheitsschlüssel gehen nur über ' + location.protocol + '//' + name + (location.port ? ':' + location.port : '') + '/ – nicht über die IP-Adresse.';
  if (!window.isSecureContext) return 'Der Browser vertraut dem Zertifikat nicht – erst das Zertifikat installieren (Konto → Sicherheitsschlüssel).';
  return '';
}

function holeOptionen(o) {
  return {
    challenge: b64uZuPuffer(o.challenge), rpId: o.rpId, timeout: o.timeout, userVerification: o.userVerification,
    hints: o.hints,
    allowCredentials: o.allowCredentials.map((c) => ({ type: c.type, id: b64uZuPuffer(c.id), ...(c.transports ? { transports: c.transports } : {}) })),
  };
}

function assertionFelder(c) {
  return {
    id: pufferZuB64u(c.rawId), clientData: pufferZuB64u(c.response.clientDataJSON),
    authData: pufferZuB64u(c.response.authenticatorData), signatur: pufferZuB64u(c.response.signature),
  };
}

function schlüsselFehler(e) {
  // Grund des Browsers mit anzeigen: „Abgebrochen“ allein verdeckte am 2026-12-08, dass Keeper die Anfrage abfing.
  if (e && e.name === 'NotAllowedError') return 'Abgebrochen, Zeit abgelaufen oder kein passender Schlüssel (' + (e.message || e.name) + '). Bei Keeper & Co.: „Sicherheitsschlüssel/anderes Gerät“ wählen.';
  if (e && e.name === 'SecurityError') return 'Der Browser lehnt ab (Name oder Zertifikat) – Hinweis unter Konto beachten.';
  if (e && e.name === 'InvalidStateError') return 'Dieser Schlüssel ist schon registriert.';
  return e && e.message ? e.message : String(e);
}

function richteAnmeldungEin(s) {
  const problem = fidoProblem(s.fido_name);
  $('anmelden-schlüssel').hidden = !s['schlüssel'];
  $('anmelde-passwort').hidden = !!s.nur_schlüssel;
  $('anmelden-knopf').hidden = !!s.nur_schlüssel;
  const h = $('anmelde-hinweis');
  h.hidden = !(s['schlüssel'] && problem);
  h.replaceChildren();
  if (s['schlüssel'] && problem) {
    h.append(problem + ' ');
    if (s.fido_name && location.hostname !== s.fido_name) {
      const ziel = location.protocol + '//' + s.fido_name + (location.port ? ':' + location.port : '') + '/';
      h.append(el('a', { href: ziel, text: 'Zu ' + ziel }));
    }
  }
}

$('anmelden-schlüssel').addEventListener('click', async (ev) => {
  const knopf = ev.target;
  knopf.disabled = true;
  $('anmeldefehler').textContent = '';
  try {
    const p = fidoProblem((zustand.fido || {}).fido_name);
    if (p) throw new Error(p);
    const start = await api('fido/anmelden-start', {});
    const c = await navigator.credentials.get({ publicKey: holeOptionen(start.optionen) });
    const r = await api('fido/anmelden', { ...assertionFelder(c), merken: $('merken').checked ? 'ja' : 'nein' });
    zustand.csrf = r.csrf;
    zeigeApp();
  } catch (e) {
    $('anmeldefehler').textContent = e instanceof Fehler ? e.message : schlüsselFehler(e);
  } finally {
    knopf.disabled = false;
  }
});

// Bestätigung für heikle Aktionen: Schlüssel (wenn registriert und möglich) oder Passwort. Liefert true/false.
let bestätigungLäuft = null;
function bestätige() {
  if (bestätigungLäuft) return bestätigungLäuft;
  bestätigungLäuft = new Promise((fertig) => {
    const d = $('bestätigung');
    const s = zustand.fido || {};
    const mitSchlüssel = s['schlüssel'] && !fidoProblem(s.fido_name);
    $('bestätigen-schlüssel').hidden = !mitSchlüssel;
    $('bestätigen-pw').hidden = !!s.nur_schlüssel;
    $('bestätigen-ok').hidden = !!s.nur_schlüssel;
    $('bestätigen-fehler').textContent = s.nur_schlüssel && !mitSchlüssel ? fidoProblem(s.fido_name) : '';
    $('bestätigen-passwort').value = '';
    let ergebnis = false;
    const ende = () => { d.removeEventListener('close', ende); bestätigungLäuft = null; fertig(ergebnis); };
    d.addEventListener('close', ende);
    $('bestätigung-formular').onsubmit = async (ev) => {
      if (ev.submitter && ev.submitter.value === 'nein') return;
      ev.preventDefault();
      try {
        await api('bestätigen', { passwort: $('bestätigen-passwort').value }, true);
        ergebnis = true;
        d.close();
      } catch (e) { $('bestätigen-fehler').textContent = e.message; }
    };
    $('bestätigen-schlüssel').onclick = async () => {
      try {
        const start = await api('fido/bestätigen-start', {}, true);
        const c = await navigator.credentials.get({ publicKey: holeOptionen(start.optionen) });
        await api('fido/bestätigen', assertionFelder(c), true);
        ergebnis = true;
        d.close();
      } catch (e) { $('bestätigen-fehler').textContent = e instanceof Fehler ? e.message : schlüsselFehler(e); }
    };
    d.showModal();
    if (mitSchlüssel) $('bestätigen-schlüssel').focus(); else $('bestätigen-passwort').focus();
  });
  return bestätigungLäuft;
}

async function ladeSicherheit() {
  let d;
  try { d = await api('sicherheit'); } catch (e) { return; }
  const f = d.fido;
  zustand.fido = { ...(zustand.fido || {}), 'schlüssel': f['schlüssel'].length > 0, nur_schlüssel: f.nur_schlüssel, fido_name: f.name };
  const problem = fidoProblem(f.name);
  const hinweis = $('fido-hinweis');
  hinweis.hidden = !problem;
  hinweis.replaceChildren();
  if (problem) {
    hinweis.append(problem);
    if (f.verfügbar) {
      hinweis.append(el('br'), 'Einmalig auf diesem PC in PowerShell (Windows fragt einmal nach; gilt für Chrome und Edge), danach ', el('a', { href: f.adresse + '/', text: f.adresse }), ' öffnen:',
        el('pre', { class: 'log kurz', text: 'curl.exe -k -o $env:TEMP\\dev01.pem ' + f.adresse + '/zertifikat.pem\n'
          + 'Import-Certificate -FilePath $env:TEMP\\dev01.pem -CertStoreLocation Cert:\\CurrentUser\\Root' }));
    }
  }
  $('fido-formular').hidden = !!problem;
  $('fido-liste').replaceChildren(...f['schlüssel'].map((k) => el('li', null, el('span', { class: 'punkt ok' }),
    el('strong', { text: k.name }), ' ', el('small', { class: 'neben', text: k.algorithmus + ((k.wege || []).length ? ' · ' + k.wege.join('/') : ' · Weg unbekannt (evtl. Passwortmanager)') + ' · seit ' + zeit(k.erstellt_ms) + ' · zuletzt ' + (k.zuletzt_ms ? zeit(k.zuletzt_ms) : 'nie') }),
    el('span', { class: 'zustand' }, el('button', { class: 'klein gefahr', text: 'Entfernen', onclick: async (e) => {
      if (!await frage('Schlüssel „' + k.name + '“ entfernen?', 'Mit ihm kann man sich danach nicht mehr anmelden.', 'Entfernen')) return;
      aktion(e.target, async () => { await api('fido/entfernen', { id: k.id }); ladeSicherheit(); return 'Entfernt.'; });
    } })))));
  if (!f['schlüssel'].length) $('fido-liste').append(el('li', { class: 'neben', text: 'Noch kein Schlüssel registriert.' }));
  $('fido-nur').checked = f.nur_schlüssel;
  $('fido-nur').disabled = !f['schlüssel'].length;
  $('sitzungen').replaceChildren(...d.sitzungen.map((s) => el('tr', null,
    el('td', { text: s.adresse + (s.diese ? ' (diese)' : '') }), el('td', { text: s.art }), el('td', { text: zeit(s.seit_ms) }),
    el('td', { text: zeit(s.aktiv_ms) }),
    el('td', { class: 'rechts' }, s.diese ? null : el('button', { class: 'klein gefahr', text: 'Beenden', onclick: (e) => aktion(e.target, async () => {
      await api('sitzungen/beenden', { kennung: s.kennung }); ladeSicherheit(); return 'Sitzung beendet.';
    }) })))));
  const a = d.anmeldungen;
  $('anm-info').textContent = a['fehlversuche_24h'] ? a['fehlversuche_24h'] + ' Fehlversuche in 24 h' : 'keine Fehlversuche in 24 h';
  $('anmeldungen').replaceChildren(...a['einträge'].map((x) => el('tr', null,
    el('td', { text: zeit(x.zeit_ms) }), el('td', { text: x.adresse }), el('td', { text: x.art }),
    el('td', null, el('span', { class: 'marke-status ' + (x.ok ? 'ok' : 'fehler'), text: x.ok ? 'ok' : 'abgelehnt' }),
      x.grund ? el('small', { class: 'neben', text: ' ' + x.grund }) : null))));
}

$('fido-formular').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  const name = $('fido-name').value.trim();
  if (!name) { melde('Bitte einen Namen für den Schlüssel eingeben.', true); return; }
  aktion(ev.submitter, async () => {
    const start = await api('fido/registrieren-start', {});
    const o = start.optionen;
    let c;
    try {
      c = await navigator.credentials.create({ publicKey: {
        challenge: b64uZuPuffer(o.challenge), rp: o.rp, timeout: o.timeout, attestation: o.attestation,
        user: { id: b64uZuPuffer(o.user.id), name: o.user.name, displayName: o.user.displayName },
        pubKeyCredParams: o.pubKeyCredParams, authenticatorSelection: o.authenticatorSelection, hints: o.hints,
        excludeCredentials: o.excludeCredentials.map((x) => ({ type: x.type, id: b64uZuPuffer(x.id) })),
      } });
    } catch (e) { throw new Error(schlüsselFehler(e)); }
    await api('fido/registrieren', { name, id: pufferZuB64u(c.rawId), clientData: pufferZuB64u(c.response.clientDataJSON),
      attestation: pufferZuB64u(c.response.attestationObject),
      wege: (c.response.getTransports ? c.response.getTransports() : []).join(',') });
    $('fido-name').value = '';
    ladeSicherheit();
    return 'Schlüssel registriert.';
  });
});

$('fido-nur').addEventListener('change', async (ev) => {
  const an = ev.target.checked;
  if (an && !await frage('Nur noch mit Schlüssel anmelden?', 'Passwort-Anmeldung und alle gemerkten Geräte werden gesperrt. Ohne Schlüssel hilft dann nur root auf dem Server (fido.json löschen). Mindestens zwei Schlüssel registrieren!', 'Sperren')) { ev.target.checked = false; return; }
  aktion(ev.target, async () => { await api('fido/nur-schlüssel', { an: an ? 'ja' : 'nein' }); ladeSicherheit(); return an ? 'Nur noch mit Schlüssel.' : 'Passwort wieder erlaubt.'; })
    .then(() => ladeSicherheit());
});

$('palette-knopf').addEventListener('click', öffnePalette);

// ---------------------------------------------------------------- Start

(async () => {
  try {
    const s = await api('sitzung');
    zustand.fido = s;
    richteAnmeldungEin(s);
    if (s.angemeldet) { zustand.csrf = s.csrf; zeigeApp(); return; }
    // Gemerktes Gerät: ohne Passwort hinein (das Cookie ist HttpOnly, also einfach versuchen).
    try {
      const g = await api('gerät', {});
      zustand.csrf = g.csrf;
      zeigeApp();
    } catch (e) {
      zeigeAnmeldung();
    }
  } catch (e) {
    zeigeAnmeldung();
    $('anmeldefehler').textContent = e.message;
  }
})();
