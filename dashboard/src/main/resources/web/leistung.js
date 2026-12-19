// Leistung (2026-12-09): Tickwerte, Verlauf, Welten und Hotspots aus der Leistungsdatei des Plugins
// (DashboardPerformance → Leistung.java). Läuft nach app.js und nutzt dessen Helfer ($, el, api, aktion, frage, melde,
// zahl, zustand, wechsle) sowie zeigeSpieler aus leitstand.js. Alles vom Server geht per textContent in die Seite.
//
// Warum eigene Seite statt einer Kachel in der Übersicht: Die Übersicht zeigt den Rechner (CPU, RAM, Platte). Ob der
// Minecraft-Hauptthread mitkommt und WO es hakt, sieht man dort nicht – vorher nur im Spiel mit /bm leistung.
'use strict';

const lg = { timer: null, daten: null, kurve: 'mspt', punkte: null };

// Ampel je Wert: [gut bis, warn bis] – darüber schlecht. MSPT 50 ms ist das Tickbudget (20 TPS).
const LG_AMPEL = { mspt: [30, 45], p95: [45, 80], tps: [-19.5, -18] };

function lgStufe(wert, grenzen) {
  if (wert == null || wert < 0 && grenzen[0] >= 0) return '';
  return wert <= grenzen[0] ? 'gut' : wert <= grenzen[1] ? 'warn' : 'schlecht';
}

function lgSetze(id, text, stufe) {
  $(id).textContent = text;
  const k = $(id).closest('.lg-kachel');
  if (k) { k.classList.remove('gut', 'warn', 'schlecht'); if (stufe) k.classList.add(stufe); }
}

async function ladeLeistung() {
  let d;
  try { d = await api('leistung'); } catch (e) { return; }
  lg.daten = d;
  if (!d.vorhanden) {
    $('lg-stand').textContent = d.fehler ? 'Datei unlesbar: ' + d.fehler : 'Noch keine Leistungsdatei – Plugin ab 2026-12-09 nötig.';
    return;
  }
  const a = d.aktuell;
  const t = a.tick || {};
  $('lg-stand').textContent = d.veraltet ? '⚠ seit ' + d.alter_s + ' s keine neuen Werte – Server aus oder hängt'
    : 'vor ' + d.alter_s + ' s · Server läuft seit ' + dauer(a.laufzeit_s || 0);
  $('lg-stand').classList.toggle('warn-text', !!d.veraltet);
  lgSetze('lg-tps', t.ticks ? zahl(t.tps, 1) : '–', t.ticks ? lgStufe(-t.tps, LG_AMPEL.tps) : '');
  $('lg-tps-hinweis').textContent = t.pausen ? t.pausen + ' Pausen ohne Spieler' : t.ticks ? t.ticks + ' Ticks gemessen' : '';
  lgSetze('lg-mspt', t.mspt >= 0 ? zahl(t.mspt, 1) + ' ms' : '–', lgStufe(t.mspt, LG_AMPEL.mspt));
  lgSetze('lg-p95', t.mspt_p95 >= 0 ? zahl(t.mspt_p95, 0) + ' ms' : '–', lgStufe(t.mspt_p95, LG_AMPEL.p95));
  $('lg-max').textContent = t.mspt_max >= 0 ? 'längster ' + zahl(t.mspt_max, 0) + ' ms' : '';
  lgSetze('lg-lücken', String(t['lücken_100'] ?? '–'), t['lücken_1000'] ? 'schlecht' : t['lücken_100'] ? 'warn' : 'gut');
  $('lg-lücken-1s').textContent = (t['lücken_1000'] ? t['lücken_1000'] + ' über 1 s · ' : '') + 'längste Lücke ' + zahl(t.abstand_max || 0, 0) + ' ms';
  const h = a.heap || {};
  const hp = h.max_mb ? h.belegt_mb / h.max_mb : 0;
  lgSetze('lg-heap', zahl(h.belegt_mb / 1024, 1) + ' / ' + zahl(h.max_mb / 1024, 1) + ' GB', hp < 0.75 ? 'gut' : hp < 0.9 ? 'warn' : 'schlecht');
  $('lg-gc').textContent = t.gc_anzahl >= 0 ? 'GC letzte Minute: ' + t.gc_anzahl + '× · ' + t.gc_ms + ' ms' : '';
  const welten = a.welten || [];
  const objekte = welten.reduce((s, w) => s + w.objekte, 0);
  const chunks = welten.reduce((s, w) => s + w.chunks, 0);
  lgSetze('lg-objekte', objekte.toLocaleString('de-DE'), '');
  $('lg-chunks').textContent = chunks.toLocaleString('de-DE') + ' Chunks geladen · ' + (a.threads || 0) + ' Threads';
  zeichneLgWelten(welten, objekte);
  zeichneLgHotspots(a);
  zeichneLgTypen(a.typen || []);
  zeichneLgKurve();
  zeichneLgVorgenerierung(a.vorgenerierung, welten);
  zeichneLgSchlange(d.warteschlange);
  zeichneLgPings(a.verbindungen || []);
  zeichneLgHinweise(d.hinweise || []);
  zeichneLgAuswertung(d.auswertung || {});
}

// ---------------------------------------------------------------- Einschätzung (2026-12-13)

const LG_SYMBOL = { schlecht: '⛔', warn: '⚠', info: 'ℹ', gut: '✓' };

/** Hinweise des Servers (Leistung.hinweise) mit Knopf für die vorgeschlagene Aktion. */
function zeichneLgHinweise(liste) {
  $('lg-hinweise').replaceChildren(...liste.map((h) => {
    const a = h.aktion;
    let knopf = null;
    if (a && a.art === 'seite') knopf = el('button', { class: 'klein', text: a.text, onclick: () => wechsle(a.seite) });
    if (a && a.art === 'karte') knopf = el('button', { class: 'klein', text: '◎ ' + a.text, onclick: () => lgZeigeChunk(a.welt, a.cx, a.cz, h.titel) });
    if (a && a.art === 'gegenstände') knopf = el('button', { class: 'klein primär', text: a.text, onclick: (e) => lgGegenständeWeg(e.target, a.welt, a.cx, a.cz) });
    return el('li', { class: 'hinweis-eintrag ' + h.stufe },
      el('span', { class: 'hinweis-symbol', 'aria-hidden': 'true', text: LG_SYMBOL[h.stufe] || '·' }),
      el('div', null, el('strong', { text: h.titel }), el('p', { class: 'neben', text: h.text }), knopf));
  }));
}

function zeichneLgAuswertung(a) {
  if (!a.minuten) { $('lg-auswertung').textContent = ''; return; }
  const teile = ['Letzte ' + a.minuten + ' min: Ø ' + zahl(a.mspt_mittel, 1) + ' ms je Tick'];
  if (a.mspt_spitze > 0) teile.push('längster Tick ' + zahl(a.mspt_spitze, 0) + ' ms um ' + new Date(a.spitze_ms).toLocaleTimeString('de-DE', { hour: '2-digit', minute: '2-digit' }));
  if (a.tps_min >= 0) teile.push('tiefste TPS ' + zahl(a.tps_min, 1));
  if (a.heap_mb_je_h) teile.push('Heap ' + (a.heap_mb_je_h > 0 ? '+' : '') + a.heap_mb_je_h + ' MB je Stunde');
  $('lg-auswertung').textContent = teile.join(' · ');
}

function lgZeigeChunk(welt, cx, cz, text) {
  wechsle('leitstand');
  karte.markierung = { welt, cx, cz, text };
  setTimeout(() => zeigeSpieler({ name: 'Chunk ' + cx + '/' + cz, welt, x: cx * 16 + 8, y: 64, z: cz * 16 + 8 }, true), 300);
}

async function lgGegenständeWeg(knopf, welt, cx, cz) {
  if (!await frage('Gegenstände entfernen?', 'Alle herumliegenden Gegenstände in ' + welt + ', Chunk ' + cx + ' / ' + cz
    + ' (Blöcke ' + cx * 16 + '…' + (cx * 16 + 15) + ' / ' + cz * 16 + '…' + (cz * 16 + 15) + ') werden gelöscht. Tiere, Bewohner und Kisteninhalte bleiben.', 'Entfernen')) return;
  aktion(knopf, async () => { const r = await api('leistung/gegenstände', { welt, cx, cz }); setTimeout(ladeLeistung, 5500); return r.antwort; });
}

// Ping (2026-12-09): Ampel gut ≤ 80 ms, mittel ≤ 200 ms, darüber schlecht (Stufe kommt vom Plugin).
function zeichneLgPings(liste) {
  $('lg-pings').replaceChildren(...liste.map((p) => el('li', null,
    el('span', { class: 'lg-zahl ' + (p.stufe === 'gut' ? 'gut' : p.stufe === 'mittel' ? 'warn' : p.stufe === 'schlecht' ? 'schlecht' : ''),
      text: p.ping_ms >= 0 ? p.ping_ms + ' ms' : '–' }),
    el('span', { class: 'ls-wer' }, el('strong', { text: p.name }), el('small', { class: 'neben', text: p.welt })))));
  if (!liste.length) $('lg-pings').append(el('li', { class: 'neben', text: 'Niemand online.' }));
}

// ---------------------------------------------------------------- Vorgenerierung

const LG_WARTET = { spieler: 'wartet, bis niemand online ist', last: 'wartet auf ruhigen Takt', speicher: 'wartet auf Speicher',
  welt_fehlt: 'Welt nicht geladen', kein_async: 'aus – Server kann nicht im Hintergrund erzeugen', angehalten: 'angehalten', fehler: 'abgebrochen (Log)' };

function zeichneLgVorgenerierung(v, welten) {
  const sel = $('lg-vg-welt');
  const namen = welten.map((w) => w.name);
  if (sel.options.length !== namen.length || [...sel.options].some((o, i) => o.value !== namen[i])) {
    const alt = sel.value;
    sel.replaceChildren(...namen.map((n) => el('option', { value: n, text: n })));
    sel.value = namen.includes(alt) ? alt : namen.includes('world') ? 'world' : namen[0] || '';
  }
  $('lg-vg-lauf').hidden = !v;
  if (!v) { $('lg-vg-stand').textContent = 'kein Lauf'; return; }
  const p = v.gesamt ? v.fertig / v.gesamt * 100 : 0;
  const fertig = !v['läuft'] && v.fertig >= v.gesamt;
  $('lg-vg-titel').textContent = v.welt + ' · Mitte ' + v.mitte_x + ' / ' + v.mitte_z + ' · Radius ' + v['radius_blöcke'].toLocaleString('de-DE') + ' Blöcke';
  $('lg-vg-prozent').textContent = zahl(p, 1) + ' %';
  $('lg-vg-balken').style.width = Math.min(100, p).toFixed(2) + '%';
  $('lg-vg-balken').parentElement.classList.toggle('läuft', !!v['läuft'] && !v.wartet);
  const rest = v.rest_s > 0 ? ' · noch ~' + dauer(v.rest_s) : '';
  $('lg-vg-zahlen').textContent = v.fertig.toLocaleString('de-DE') + ' / ' + v.gesamt.toLocaleString('de-DE') + ' Chunks · neu '
    + v.erzeugt.toLocaleString('de-DE') + ' · schon da ' + v['übersprungen'].toLocaleString('de-DE') + (v.fehler ? ' · Fehler ' + v.fehler : '')
    + (v['läuft'] && v.je_sekunde > 0 ? ' · ' + zahl(v.je_sekunde, 1) + ' Chunks/s' + rest : '');
  $('lg-vg-stand').textContent = fertig ? '✓ fertig' : v['läuft'] ? (v.wartet ? LG_WARTET[v.wartet] || v.wartet : 'läuft') : (LG_WARTET[v.wartet] || 'angehalten');
  $('lg-vg-stopp').hidden = !v['läuft'];
  $('lg-vg-weiter').hidden = v['läuft'] || fertig;
}

function lgVgSchätzung() {
  const r = Number($('lg-vg-radius').value) || 0;
  const c = Math.ceil(r / 16);
  const n = (2 * c + 1) ** 2;
  $('lg-vg-schätzung').textContent = r >= 16 ? n.toLocaleString('de-DE') + ' Chunks' : '';
}
$('lg-vg-radius').addEventListener('input', lgVgSchätzung);
lgVgSchätzung();

$('lg-vg-form').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  for (const f of ['lg-vg-radius', 'lg-vg-x', 'lg-vg-z']) if (!$(f).checkValidity()) { $(f).reportValidity(); return; }
  const r = Number($('lg-vg-radius').value);
  const n = (2 * Math.ceil(r / 16) + 1) ** 2;
  const teile = { welt: $('lg-vg-welt').value, radius: String(r), x: $('lg-vg-x').value, z: $('lg-vg-z').value,
    mitspielern: $('lg-vg-mit').checked ? 'ja' : 'nein' };
  if (ev.submitter && ev.submitter.id === 'lg-vg-einreihen') {
    aktion(ev.submitter, async () => {
      const res = await api('leistung/warteschlange', { aktion: 'hinzu', ...teile });
      setTimeout(ladeLeistung, 500);
      return res.antwort;
    });
    return;
  }
  if (!await frage('Welt vorab erzeugen?', $('lg-vg-welt').value + ', Radius ' + r.toLocaleString('de-DE') + ' Blöcke = ' + n.toLocaleString('de-DE')
    + ' Chunks. ' + ($('lg-vg-mit').checked ? 'Läuft auch, wenn jemand spielt.' : 'Läuft nur, solange niemand online ist.') + ' Ein laufender Vorgang wird ersetzt.', 'Starten')) return;
  aktion(ev.submitter, async () => {
    const res = await api('leistung/vorgenerieren', { aktion: 'start', ...teile });
    setTimeout(ladeLeistung, 5500);
    return res.antwort;
  });
});
for (const [id, a] of [['lg-vg-stopp', 'stopp'], ['lg-vg-weiter', 'weiter']]) {
  $(id).addEventListener('click', (e) => aktion(e.target, async () => { const r = await api('leistung/vorgenerieren', { aktion: a }); setTimeout(ladeLeistung, 1500); return r.antwort; }));
}

// Warteschlange (2026-12-17): Das Dashboard startet den nächsten Eintrag, sobald der laufende Lauf fertig ist.
const LG_SCHLANGE = {
  bereit: 'startet gleich', startet: 'wird gestartet …', wartet_auf_lauf: 'wartet auf den laufenden Lauf',
  angehalten: 'angehalten – erst „Weiter“ drücken oder den Lauf ersetzen', stand_unbekannt: 'Plugin-Stand unbekannt – startet nichts',
  pausiert: 'Automatik aus (Vorgabe) – die Warteschlange startet nichts von selbst',
};
function zeichneLgSchlange(s) {
  const e = (s && s['einträge']) || [];
  $('lg-vg-schlange').hidden = e.length === 0 && !(s && s.fehler) && !(s && s.angehalten);
  const p = $('lg-vg-pause');
  p.textContent = s && s.angehalten ? 'Automatik an' : 'Automatik aus';
  p.classList.toggle('primär', !!(s && s.angehalten));
  p.dataset.aktion = s && s.angehalten ? 'fortsetzen' : 'anhalten';
  $('lg-vg-schlange-stand').textContent = (LG_SCHLANGE[s && s.zustand] || '') + (s && s.fehler ? ' · ' + s.fehler : '');
  $('lg-vg-liste').replaceChildren(...e.map((j) => {
    const n = (2 * Math.ceil(j.radius / 16) + 1) ** 2;
    const weg = el('button', { class: 'klein', text: '✕', title: 'Aus der Warteschlange nehmen', 'aria-label': 'Eintrag entfernen' });
    weg.addEventListener('click', () => aktion(weg, async () => {
      const r = await api('leistung/warteschlange', { aktion: 'entfernen', id: j.id });
      setTimeout(ladeLeistung, 300);
      return r.antwort;
    }));
    return el('li', { class: 'zeile' },
      el('span', null, el('strong', { text: j.welt }), ' · Radius ' + j.radius.toLocaleString('de-DE') + ' Blöcke'
        + (j.x !== undefined ? ' · Mitte ' + j.x + ' / ' + j.z : ' · Spawn') + (j.mit_spielern ? ' · auch mit Spielern' : ''),
        ' ', el('small', { class: 'neben', text: n.toLocaleString('de-DE') + ' Chunks' })), weg);
  }));
}
$('lg-vg-pause').addEventListener('click', (ev) => aktion(ev.target, async () => {
  const r = await api('leistung/warteschlange', { aktion: ev.target.dataset.aktion || 'anhalten' });
  setTimeout(ladeLeistung, 300);
  return r.antwort;
}));
// Auf der Karte wählen (2026-12-17): Leitstand öffnen, gewählte Welt zeigen, nächster Klick setzt die Mitte.
$('lg-vg-karte').addEventListener('click', () => {
  vorabAufKarte($('lg-vg-welt').value, Number($('lg-vg-radius').value) || 1000, $('lg-vg-mit').checked);
});
$('lg-vg-leeren').addEventListener('click', async (ev) => {
  if (!await frage('Warteschlange leeren?', 'Alle eingereihten Läufe werden entfernt. Der laufende Lauf bleibt.', 'Leeren')) return;
  aktion(ev.target, async () => { const r = await api('leistung/warteschlange', { aktion: 'leeren' }); setTimeout(ladeLeistung, 300); return r.antwort; });
});

function lgBalken(box, zeilen) {
  const max = Math.max(1, ...zeilen.map((z) => z.wert));
  box.replaceChildren(...zeilen.map((z) => {
    const f = el('div');
    f.style.width = Math.max(0.5, z.wert / max * 100).toFixed(1) + '%';
    return el('div', { class: 'belegung' },
      el('div', { class: 'belegung-kopf' }, el('span', null, el('strong', { text: z.name }), ' ', el('small', { class: 'neben', text: z.neben || '' })),
        el('span', { text: z.wert.toLocaleString('de-DE') })),
      el('div', { class: 'balken' }, f));
  }));
  if (!zeilen.length) box.append(el('p', { class: 'neben', text: 'Keine Daten.' }));
}

function zeichneLgWelten(welten) {
  lgBalken($('lg-welten'), [...welten].sort((a, b) => b.objekte - a.objekte).map((w) => ({
    name: w.name, wert: w.objekte, neben: w.chunks.toLocaleString('de-DE') + ' Chunks' + (w.spieler ? ' · ' + w.spieler + ' Spieler' : ''),
  })));
}

function zeichneLgTypen(typen) {
  lgBalken($('lg-typen'), typen.map(([name, n]) => ({ name: name.replace(/_/g, ' '), wert: n })));
}

function zeichneLgHotspots(a) {
  const liste = a.hotspots || [];
  $('lg-scan').textContent = a.scan_ms >= 0 ? (a.objekte_gesamt || 0).toLocaleString('de-DE') + ' Objekte gezählt in ' + zahl(a.scan_ms, 1) + ' ms (alle 30 s)' : '';
  $('lg-hotspots').replaceChildren(...liste.map((h) => {
    const x = h.cx * 16 + 8;
    const z = h.cz * 16 + 8;
    const viele = h.anzahl >= 200 ? 'schlecht' : h.anzahl >= 60 ? 'warn' : 'gut';
    return el('li', null,
      el('span', { class: 'lg-zahl ' + viele, text: String(h.anzahl) }),
      el('span', { class: 'ls-wer' }, el('strong', { text: h.welt + ' · Chunk ' + h.cx + ' / ' + h.cz }),
        el('small', { class: 'neben', text: 'meist ' + h.art.replace(/_/g, ' ') + ' (' + h.art_anzahl + ') · Mitte ' + x + ' / ' + z })),
      el('span', { class: 'ls-tun' },
        el('button', { class: 'klein leise', text: '◎ Karte', title: 'Im Leitstand zeigen', 'aria-label': 'Chunk ' + h.cx + ' / ' + h.cz + ' im Leitstand zeigen',
          onclick: () => lgZeigeChunk(h.welt, h.cx, h.cz, h.anzahl + ' Objekte · meist ' + h.art.replace(/_/g, ' ')) }),
        el('button', { class: 'klein', text: 'Gegenstände weg', onclick: (e) => lgGegenständeWeg(e.target, h.welt, h.cx, h.cz) })));
  }));
  if (!liste.length) $('lg-hotspots').append(el('li', { class: 'neben', text: a.scan_ms >= 0 ? 'Keine Objekte in geladenen Chunks.' : 'Erste Zählung läuft …' }));
}

// ---------------------------------------------------------------- Diagramm

const LG_KURVEN = {
  mspt: { feld: 2, max: (w) => Math.max(60, ...w), einheit: 'ms', stellen: 1, budget: 50, zweit: 3, name: 'Rechenzeit Ø', zweitName: 'längster Tick' },
  tps: { feld: 1, max: () => 20, einheit: 'TPS', stellen: 1, budget: 19.5, name: 'TPS' },
  heap: { feld: 4, max: (w) => Math.max(1024, ...w) * 1.05, einheit: 'MB', stellen: 0, name: 'Heap belegt' },
  objekte: { feld: 5, max: (w) => Math.max(10, ...w) * 1.1, einheit: '', stellen: 0, zweit: 6, name: 'Objekte', zweitName: 'Chunks' },
};

function zeichneLgKurve() {
  const svg = $('lg-kurve');
  const ns = 'http://www.w3.org/2000/svg';
  const mk = (tag, attrs) => { const n = document.createElementNS(ns, tag); for (const k in attrs) n.setAttribute(k, attrs[k]); return n; };
  svg.replaceChildren();
  const d = lg.daten;
  const v = (d && d.verlauf) || [];
  const k = LG_KURVEN[lg.kurve];
  if (v.length < 2) {
    const t = mk('text', { x: 300, y: 90, 'text-anchor': 'middle', class: 'lg-leer' });
    t.textContent = 'Verlauf sammelt sich – alle 5 s ein Punkt.';
    svg.append(t);
    return;
  }
  const W = 600;
  const H = 160;
  const t0 = v[0][0];
  const t1 = v[v.length - 1][0];
  const werte = v.map((p) => p[k.feld]).filter((x) => x >= 0);
  const zweit = k.zweit != null ? v.map((p) => p[k.zweit]).filter((x) => x >= 0) : [];
  const max = k.max(lg.kurve === 'mspt' ? werte.concat(zweit.map((x) => Math.min(x, 250))) : werte.concat(zweit));
  const px = (t) => (t - t0) / Math.max(1, t1 - t0) * W;
  const py = (y) => H - Math.max(0, Math.min(max, y)) / max * (H - 8) + 2;
  // Gitter: vier Linien mit Wert.
  for (let i = 1; i <= 4; i++) {
    const y = max * i / 4;
    svg.append(mk('line', { x1: 0, x2: W, y1: py(y), y2: py(y), class: 'lg-gitter' }));
    const t = mk('text', { x: 4, y: py(y) - 3, class: 'lg-achse' });
    t.textContent = zahl(y, 0) + (k.einheit ? ' ' + k.einheit : '');
    svg.append(t);
  }
  const pfad = (feld) => {
    let s = '';
    let lücke = true;
    v.forEach((p, i) => {
      // Mehr als 30 s ohne Probe (Server aus): Linie unterbrechen statt quer durchzuziehen.
      if (i > 0 && p[0] - v[i - 1][0] > 30000) lücke = true;
      if (p[feld] < 0) { lücke = true; return; }
      s += (lücke ? 'M' : 'L') + px(p[0]).toFixed(1) + ' ' + py(p[feld]).toFixed(1) + ' ';
      lücke = false;
    });
    return s;
  };
  if (k.zweit != null) svg.append(mk('path', { d: pfad(k.zweit), class: 'lg-zweit' }));
  const haupt = pfad(k.feld);
  svg.append(mk('path', { d: haupt + 'L' + px(t1).toFixed(1) + ' ' + H + ' L0 ' + H + ' Z', class: 'lg-fläche' }));
  svg.append(mk('path', { d: haupt, class: 'lg-linie' }));
  if (k.budget != null && k.budget <= max) svg.append(mk('line', { x1: 0, x2: W, y1: py(k.budget), y2: py(k.budget), class: 'lg-budget' }));
  const mark = mk('line', { x1: 0, x2: 0, y1: 0, y2: H, class: 'lg-mark', visibility: 'hidden' });
  svg.append(mark);
  lg.punkte = { v, px, k, mark };
}

(() => {
  const svg = $('lg-kurve');
  svg.addEventListener('pointermove', (e) => {
    const p = lg.punkte;
    if (!p || !p.v.length) return;
    const r = svg.getBoundingClientRect();
    const t = p.v[0][0] + (e.clientX - r.left) / r.width * (p.v[p.v.length - 1][0] - p.v[0][0]);
    let best = p.v[0];
    for (const q of p.v) if (Math.abs(q[0] - t) < Math.abs(best[0] - t)) best = q;
    const k = p.k;
    p.mark.setAttribute('x1', p.px(best[0]));
    p.mark.setAttribute('x2', p.px(best[0]));
    p.mark.setAttribute('visibility', 'visible');
    const tipp = $('lg-zeiger');
    tipp.textContent = new Date(best[0]).toLocaleTimeString('de-DE') + ' · ' + k.name + ' ' + zahl(best[k.feld], k.stellen) + (k.einheit ? ' ' + k.einheit : '')
      + (k.zweit != null ? ' · ' + k.zweitName + ' ' + zahl(best[k.zweit], k.stellen) + (k.einheit ? ' ' + k.einheit : '') : '');
    tipp.hidden = false;
    const x = (p.px(best[0]) / 600) * r.width;
    tipp.style.left = Math.max(4, Math.min(r.width - tipp.offsetWidth - 4, x + 10)) + 'px';
    tipp.style.top = '6px';
  });
  svg.addEventListener('pointerleave', () => { $('lg-zeiger').hidden = true; if (lg.punkte) lg.punkte.mark.setAttribute('visibility', 'hidden'); });
  for (const b of document.querySelectorAll('[data-lg-kurve]')) {
    b.addEventListener('click', () => {
      lg.kurve = b.dataset.lgKurve;
      for (const x of document.querySelectorAll('[data-lg-kurve]')) x.classList.toggle('aktiv', x === b);
      zeichneLgKurve();
    });
  }
})();

function starteLeistung() {
  ladeLeistung();
  clearInterval(lg.timer);
  lg.timer = setInterval(() => {
    if (zustand.reiter !== 'leistung') { clearInterval(lg.timer); lg.timer = null; return; }
    if (!document.hidden) ladeLeistung();
  }, 5000);
}
