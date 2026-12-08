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
}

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
        el('button', { class: 'klein leise', text: '◎ Karte', title: 'Im Leitstand zeigen', onclick: () => {
          wechsle('leitstand');
          karte.markierung = { welt: h.welt, cx: h.cx, cz: h.cz, text: h.anzahl + ' Objekte · meist ' + h.art.replace(/_/g, ' ') };
          setTimeout(() => zeigeSpieler({ name: 'Chunk ' + h.cx + '/' + h.cz, welt: h.welt, x, y: 64, z }, true), 300);
        } }),
        el('button', { class: 'klein', text: 'Gegenstände weg', onclick: async (e) => {
          if (!await frage('Gegenstände entfernen?', 'Alle herumliegenden Gegenstände in ' + h.welt + ', Chunk ' + h.cx + ' / ' + h.cz
            + ' (Blöcke ' + h.cx * 16 + '…' + (h.cx * 16 + 15) + ' / ' + h.cz * 16 + '…' + (h.cz * 16 + 15) + ') werden gelöscht. Tiere, Bewohner und Kisteninhalte bleiben.', 'Entfernen')) return;
          aktion(e.target, async () => { const r = await api('leistung/gegenstände', { welt: h.welt, cx: h.cx, cz: h.cz }); setTimeout(ladeLeistung, 5500); return r.antwort; });
        } })));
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
