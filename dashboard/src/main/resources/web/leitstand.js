// Leitstand (Neubau 2026-12-09): Weltkarte mit Ebenen, Markern, Menü und Seitenleiste. Läuft nach app.js und nutzt
// dessen Helfer ($, el, api, aktion, melde, zeit, zahl, zustand, wechsle). Alles vom Server geht per textContent in die
// Seite (siehe Kopf von app.js).
//
// Vorher (bis 2026-12-08, Nutzer: „hakelig“): Jede Mausbewegung zeichnete sofort neu, Verfolgen sprang alle 3 s,
// Zoomen ohne Übergang und ohne Knöpfe, kein Touch, kein Menü, und die rechte Spalte war ein wachsender Kartenstapel,
// in dem das Bauformular den Live-Feed nach unten schob. Jetzt: höchstens ein Bild je Frame (planeKarte), weiche Übergänge
// (animiere), Zwei-Finger-Zoom, Rechtsklick/Langdruck-Menü, Hinweis beim Überfahren, Seitenleiste mit Reitern.
'use strict';

// Vanilla-Kartenfarben (Grundfarbe 1–61, RGB) und Helligkeitsstufen wie im Spiel (180/220/255/135 von 255).
const KARTENFARBEN = [null, [127, 178, 56], [247, 233, 163], [199, 199, 199], [255, 0, 0], [160, 160, 255], [167, 167, 167],
  [0, 124, 0], [255, 255, 255], [164, 168, 184], [151, 109, 77], [112, 112, 112], [64, 64, 255], [143, 119, 72],
  [255, 252, 245], [216, 127, 51], [178, 76, 216], [102, 153, 216], [229, 229, 51], [127, 204, 25], [242, 127, 165],
  [76, 76, 76], [153, 153, 153], [76, 127, 153], [127, 63, 178], [51, 76, 178], [102, 76, 51], [102, 127, 51],
  [153, 51, 51], [25, 25, 25], [250, 238, 77], [92, 219, 213], [74, 128, 255], [0, 217, 58], [129, 86, 49],
  [112, 2, 0], [209, 177, 161], [159, 82, 36], [149, 87, 108], [112, 108, 138], [186, 133, 36], [103, 117, 53],
  [160, 77, 78], [57, 41, 35], [135, 107, 98], [87, 92, 92], [122, 73, 88], [76, 62, 92], [76, 50, 35], [76, 82, 42],
  [142, 60, 46], [37, 22, 16], [189, 48, 49], [148, 63, 97], [92, 25, 29], [22, 126, 134], [58, 142, 140],
  [86, 44, 62], [20, 180, 133], [100, 100, 100], [216, 175, 147], [127, 167, 150]];
const HELLIGKEIT = [180, 220, 255, 135];
// 1/1024 statt 1/32 (2026-12-18, Nutzer: „soweit raus zoomen, dass ich die gesamte Minecraft-Karte sehe“). Unter
// REGION_AB zeichnet die Seite nur noch die Gesamtübersicht (karte/gesamt) statt einzelner Regionen.
const ZOOM_MIN = 1 / 1024;
const REGION_AB = 1 / 16;
const ZOOM_MAX = 8;
const ANSICHT = 'leitstand.ansicht';

const karte = {
  welt: '', regionen: new Set(), bilder: new Map(), laden: new Set(), x: 0, z: 0, zoom: 0.5, gesamt: null,
  gesamtLädt: false,
  spieler: [], timer: null, folgen: '', spur: null, spurZeit: 0,
  bm: null, platzieren: false, ziel: null, hitze: null, hitzeZeit: 0,
  ebenen: { spieler: true, vera: true, bauten: true, spur: true, hitze: false, gitter: false, last: false, vorab: true },
  last: null, lastZeit: 0,
  marker: [], hover: null, zeiger: new Map(), geste: null, anim: null, geplant: false, maus: null,
  langdruck: null, reiter: 'spieler', markierung: null,
};

// ---------------------------------------------------------------- Ansicht merken

function speichereAnsicht() {
  clearTimeout(speichereAnsicht.t);
  speichereAnsicht.t = setTimeout(() => {
    try {
      localStorage.setItem(ANSICHT, JSON.stringify({ welt: karte.welt, x: Math.round(karte.x), z: Math.round(karte.z),
        zoom: karte.zoom, ebenen: karte.ebenen, reiter: karte.reiter }));
    } catch (e) { /* privater Modus: dann eben nicht merken */ }
  }, 400);
}

function geladeneAnsicht() {
  try { return JSON.parse(localStorage.getItem(ANSICHT) || 'null'); } catch (e) { return null; }
}

// ---------------------------------------------------------------- Regionen

// Farbtabelle für alle 256 Palettenbytes, einmal gerechnet (2026-12-13). Vorher rechnete regionBild je Punkt drei
// Multiplikationen und vier Einzelzugriffe – bei 16 384 Punkten je Region und 50 Regionen beim Herauszoomen ruckelte
// das Laden spürbar. Jetzt ein Zugriff je Punkt über eine 32-Bit-Sicht auf die Pixel. Byte-Reihenfolge der Plattform
// beachtet (fast immer Little Endian, dann liegt RGBA als ABGR im Wort).
const KARTEN_LUT = (() => {
  const t = new Uint32Array(256);
  const le = new Uint8Array(new Uint32Array([1]).buffer)[0] === 1;
  for (let v = 0; v < 256; v++) {
    const f = KARTENFARBEN[v >> 2];
    if (!f) continue;
    const h = HELLIGKEIT[v & 3];
    const [r, g, b] = f.map((x) => Math.floor(x * h / 255));
    t[v] = (le ? ((255 << 24) | (b << 16) | (g << 8) | r) : ((r << 24) | (g << 16) | (b << 8) | 255)) >>> 0;
  }
  return t;
})();

function regionBild(bytes) {
  const c = document.createElement('canvas');
  c.width = 128;
  c.height = 128;
  const ctx = c.getContext('2d');
  const img = ctx.createImageData(128, 128);
  const px = new Uint32Array(img.data.buffer);
  for (let i = 0; i < bytes.length; i++) px[i] = KARTEN_LUT[bytes[i]];
  ctx.putImageData(img, 0, 0);
  return c;
}

async function ladeKarteWelten() {
  let d;
  try { d = await api('karte/welten'); } catch (e) { return; }
  const sel = $('karte-welt');
  if (!sel.options.length) {
    sel.replaceChildren(...d.welten.map((w) => el('option', { value: w, text: w })));
    const a = geladeneAnsicht();
    if (a && d.welten.includes(a.welt)) {
      sel.value = a.welt;
      karte.x = a.x;
      karte.z = a.z;
      karte.zoom = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, a.zoom || 0.5));
    } else if (d.welten.includes('world')) {
      sel.value = 'world';
    }
  }
  if (!sel.value) { zeigeInfo('Für keine Welt gibt es Kartendaten (Minikarte des Plugins).'); return; }
  await wähleWelt(sel.value);
}

async function wähleWelt(welt) {
  if (!welt) return;
  karte.welt = welt;
  karte.bilder.clear();
  karte.regionen.clear();
  karte.hitze = null;
  karte.gesamt = null;
  ladeGesamt();
  try {
    const d = await api('karte/regionen?welt=' + encodeURIComponent(welt));
    for (const [x, z] of d.regionen) karte.regionen.add(x + ',' + z);
  } catch (e) { melde(e.message, true); }
  speichereAnsicht();
  ladeHitze();
  planeKarte();
}

/**
 * Gesamtübersicht der Welt (2026-12-18): je Region ein Kleinbild (1 Punkt = 32 Blöcke, bei sehr vielen Regionen
 * gröber). Antwort: int32 Anzahl, int32 p, dann je Region int32 rx, int32 rz und p × p Palettenbytes – Gegenstück
 * Weltkarte.overview. Die Seite fasst je 16 × 16 Regionen zu einer Großkachel (Canvas) zusammen: wenige drawImage-
 * Aufrufe je Bild statt über tausend.
 */
async function ladeGesamt() {
  if (karte.gesamtLädt || !karte.welt) return;
  karte.gesamtLädt = true;
  const welt = karte.welt;
  try {
    const r = await fetch('/api/karte/gesamt?welt=' + encodeURIComponent(welt), { credentials: 'same-origin' });
    if (!r.ok || welt !== karte.welt) return;
    const buf = await r.arrayBuffer();
    const dv = new DataView(buf);
    const n = dv.getInt32(0);
    const p = dv.getInt32(4);
    const kacheln = new Map();
    const regionen = [];
    let o = 8;
    for (let i = 0; i < n; i++) {
      const rx = dv.getInt32(o);
      const rz = dv.getInt32(o + 4);
      o += 8;
      const gx = Math.floor(rx / 16);
      const gz = Math.floor(rz / 16);
      const k = gx + ',' + gz;
      let t = kacheln.get(k);
      if (!t) {
        const c = document.createElement('canvas');
        c.width = 16 * p;
        c.height = 16 * p;
        t = { gx, gz, c, ctx: c.getContext('2d'), img: null };
        t.img = t.ctx.createImageData(c.width, c.height);
        kacheln.set(k, t);
      }
      const px = new Uint32Array(t.img.data.buffer);
      const ox = (rx - gx * 16) * p;
      const oz = (rz - gz * 16) * p;
      for (let z = 0; z < p; z++) for (let x = 0; x < p; x++) px[(oz + z) * 16 * p + ox + x] = KARTEN_LUT[dv.getUint8(o + z * p + x)];
      o += p * p;
      regionen.push([rx, rz]);
    }
    for (const t of kacheln.values()) { t.ctx.putImageData(t.img, 0, 0); t.img = null; t.ctx = null; }
    karte.gesamt = { welt, p, kacheln, haupt: hauptgebiet(regionen), anzahl: n, zeit: Date.now() };
  } catch (e) {
    /* Übersicht ist nur Beiwerk: ohne sie bleiben die einzelnen Regionen */
  } finally {
    karte.gesamtLädt = false;
    planeKarte();
  }
}

/**
 * Größtes zusammenhängendes Gebiet (Regionen mit höchstens einer Region Lücke). Auf dev01 lagen 2026-12-18 17
 * Regionen am Weltrand, 30 Mio. Blöcke vom Spawn – „Ganze Karte“ über alles hätte zwei Punkte gezeigt.
 */
function hauptgebiet(regionen) {
  const frei = new Set(regionen.map(([x, z]) => x + ',' + z));
  let best = null;
  for (const [sx, sz] of regionen) {
    if (!frei.has(sx + ',' + sz)) continue;
    frei.delete(sx + ',' + sz);
    const g = { minX: sx, maxX: sx, minZ: sz, maxZ: sz, n: 0 };
    const offen = [[sx, sz]];
    while (offen.length) {
      const [x, z] = offen.pop();
      g.n++;
      g.minX = Math.min(g.minX, x); g.maxX = Math.max(g.maxX, x);
      g.minZ = Math.min(g.minZ, z); g.maxZ = Math.max(g.maxZ, z);
      for (let dx = -2; dx <= 2; dx++) for (let dz = -2; dz <= 2; dz++) {
        const k = (x + dx) + ',' + (z + dz);
        if (frei.has(k)) { frei.delete(k); offen.push([x + dx, z + dz]); }
      }
    }
    if (!best || g.n > best.n) best = g;
  }
  return best;
}

/** Hauptgebiet der Welt ins Bild holen. */
function zeigeGanzeKarte() {
  const g = karte.gesamt;
  if (!g || g.welt !== karte.welt) { ladeGesamt().then(() => karte.gesamt && karte.gesamt.haupt && zeigeGanzeKarte()); return; }
  if (!g.haupt) { zeigeInfo('Für diese Welt gibt es noch keine Kartendaten.'); return; }
  const r = $('karte').getBoundingClientRect();
  const h = g.haupt;
  const breite = (h.maxX - h.minX + 1) * 512;
  const höhe = (h.maxZ - h.minZ + 1) * 512;
  animiere(h.minX * 512 + breite / 2, h.minZ * 512 + höhe / 2, Math.min(r.width / breite, r.height / höhe) * 0.92, 420);
}

async function ladeRegion(rx, rz) {
  const k = rx + ',' + rz;
  if (karte.laden.has(k) || karte.laden.size >= 8) return;
  karte.laden.add(k);
  const welt = karte.welt;
  try {
    const r = await fetch('/api/karte/region?welt=' + encodeURIComponent(welt) + '&x=' + rx + '&z=' + rz, { credentials: 'same-origin' });
    if (welt !== karte.welt) return; // inzwischen andere Welt gewählt
    if (r.ok) karte.bilder.set(k, regionBild(new Uint8Array(await r.arrayBuffer())));
    else karte.regionen.delete(k);
  } catch (e) {
    karte.regionen.delete(k);
  } finally {
    karte.laden.delete(k);
    planeKarte();
  }
}

// ---------------------------------------------------------------- Koordinaten

function karteGröße() {
  const c = $('karte');
  const r = c.getBoundingClientRect();
  const dpr = window.devicePixelRatio || 1;
  if (c.width !== Math.round(r.width * dpr) || c.height !== Math.round(r.height * dpr)) {
    c.width = Math.round(r.width * dpr);
    c.height = Math.round(r.height * dpr);
  }
  return { c, r, dpr, w: c.width, h: c.height };
}

/** Bildschirmpunkt (client) → Weltkoordinaten. */
function weltPunkt(cx, cy) {
  const r = $('karte').getBoundingClientRect();
  return { x: karte.x + (cx - r.left - r.width / 2) / karte.zoom, z: karte.z + (cy - r.top - r.height / 2) / karte.zoom };
}

// ---------------------------------------------------------------- Zeichnen

/** Höchstens ein Bild je Frame – vorher zeichnete jede Mausbewegung sofort neu. */
function planeKarte() {
  if (karte.geplant) return;
  karte.geplant = true;
  requestAnimationFrame(() => { karte.geplant = false; zeichneKarte(); });
}

function zeichneKarte() {
  if (zustand.reiter !== 'leitstand') return;
  const { c, dpr, w, h } = karteGröße();
  const ctx = c.getContext('2d');
  ctx.fillStyle = '#0b0a10';
  ctx.fillRect(0, 0, w, h);
  ctx.imageSmoothingEnabled = karte.zoom < 1;
  const s = karte.zoom * dpr;
  const links = karte.x - w / 2 / s;
  const oben = karte.z - h / 2 / s;
  const bx = (x) => (x - links) * s;
  const bz = (z) => (z - oben) * s;
  const g = karte.gesamt && karte.gesamt.welt === karte.welt ? karte.gesamt : null;
  if (g) {
    // Erst die Übersicht als Grund, darüber (nah genug) die scharfen Regionen – so ist beim Herauszoomen und
    // Verschieben sofort Gelände da statt dunkler Kacheln, die erst laden.
    const groß = 16 * 512;
    for (let gx = Math.floor(links / groß); gx <= Math.floor((links + w / s) / groß); gx++) {
      for (let gz = Math.floor(oben / groß); gz <= Math.floor((oben + h / s) / groß); gz++) {
        const t = g.kacheln.get(gx + ',' + gz);
        if (t) ctx.drawImage(t.c, bx(gx * groß), bz(gz * groß), groß * s, groß * s);
      }
    }
  }
  const fern = karte.zoom < REGION_AB;
  if (fern && (!g || Date.now() - g.zeit > 120000)) ladeGesamt();  // weit draußen: Übersicht alle 2 min auffrischen
  if (!fern) for (let rx = Math.floor(links / 512); rx <= Math.floor((links + w / s) / 512); rx++) {
    for (let rz = Math.floor(oben / 512); rz <= Math.floor((oben + h / s) / 512); rz++) {
      const k = rx + ',' + rz;
      if (!karte.regionen.has(k)) continue;
      const bild = karte.bilder.get(k);
      if (bild) ctx.drawImage(bild, bx(rx * 512), bz(rz * 512), 512 * s, 512 * s);
      else {
        if (!g) {
          ctx.fillStyle = '#16141f';
          ctx.fillRect(bx(rx * 512), bz(rz * 512), 512 * s, 512 * s);
        }
        ladeRegion(rx, rz);
      }
    }
  }
  if (karte.ebenen.gitter) zeichneGitter(ctx, links, oben, s, w, h, dpr);
  if (karte.ebenen.hitze && karte.hitze && karte.hitze.welt === karte.welt) {
    const f = karte.hitze.feld;
    const max = karte.hitze.max;
    for (const [cx, cz, n] of karte.hitze.felder) {
      const t = Math.sqrt(n / max);
      ctx.fillStyle = 'rgba(' + Math.round(139 + 112 * t) + ',' + Math.round(92 + 99 * t * t) + ',' + Math.round(246 - 210 * t) + ',' + (0.25 + 0.55 * t).toFixed(2) + ')';
      ctx.fillRect(bx(cx * f), bz(cz * f), Math.max(1, f * s), Math.max(1, f * s));
    }
  }
  // Spur des verfolgten Spielers: ältere Punkte blasser, Lücken über 2 min unterbrechen die Linie.
  if (karte.ebenen.spur && karte.spur && karte.spur.punkte.length > 1) {
    const pkt = karte.spur.punkte;
    const t0 = pkt[0][0];
    const dt = Math.max(1, pkt[pkt.length - 1][0] - t0);
    ctx.lineWidth = 3 * dpr;
    ctx.lineCap = 'round';
    for (let i = 1; i < pkt.length; i++) {
      const a = pkt[i - 1];
      const b = pkt[i];
      if (a[1] !== karte.welt || b[1] !== karte.welt || b[0] - a[0] > 120000) continue;
      ctx.strokeStyle = 'rgba(139,92,246,' + (0.25 + 0.75 * (b[0] - t0) / dt).toFixed(2) + ')';
      ctx.beginPath();
      ctx.moveTo(bx(a[2]), bz(a[4]));
      ctx.lineTo(bx(b[2]), bz(b[4]));
      ctx.stroke();
    }
  }
  // Ebene „Last“ (2026-12-09), seit 2026-12-17 auch „Vorab“: Bereich der laufenden Vorgenerierung mit Fortschritt.
  const vg = (karte.ebenen.last || karte.ebenen.vorab) && karte.last && karte.last.vorgenerierung;
  if (vg && vg.welt === karte.welt) {
    const r = vg['radius_blöcke'];
    ctx.strokeStyle = 'rgba(96,165,250,0.85)';
    ctx.lineWidth = 2 * dpr;
    ctx.setLineDash([8 * dpr, 6 * dpr]);
    ctx.strokeRect(bx(vg.mitte_x - r), bz(vg.mitte_z - r), 2 * r * s, 2 * r * s);
    ctx.setLineDash([]);
    ctx.font = '600 ' + (12 * dpr) + 'px system-ui, sans-serif';
    ctx.textBaseline = 'middle';
    etikett(ctx, 'Vorgenerierung ' + Math.round(vg.fertig / Math.max(1, vg.gesamt) * 100) + ' %' + (vg['läuft'] ? '' : ' (aus)'),
      bx(vg.mitte_x - r) - 11 * dpr, bz(vg.mitte_z - r) + 12 * dpr, dpr, '#93c5fd');
  }
  zeichneVorab(ctx, bx, bz, s, dpr);
  // Marker sammeln (für Treffer beim Überfahren/Klicken), dann zeichnen.
  const m = [];
  if (karte.ebenen.last && karte.last) {
    for (const h of karte.last.hotspots || []) {
      if (h.welt === karte.welt) m.push({ art: 'hotspot', x: h.cx * 16 + 8, z: h.cz * 16 + 8, d: h });
    }
  }
  const bm = karte.bm;
  if (karte.ebenen.bauten && bm) {
    for (const c2 of bm.chronik || []) {
      if (c2.welt === karte.welt && c2.x != null) m.push({ art: 'chronik', x: c2.x, z: c2.z, d: c2 });
    }
    if (bm.bau && bm.bau.welt === karte.welt) m.push({ art: 'bau', x: bm.bau.x, z: bm.bau.z, d: bm.bau });
  }
  if (karte.ebenen.vera && bm) {
    for (const v of bm.vera || []) if (v.welt === karte.welt && v.x != null) m.push({ art: 'vera', x: v.x, z: v.z, d: v });
  }
  if (karte.ebenen.spieler) for (const p of karte.spieler) if (p.welt === karte.welt) m.push({ art: 'spieler', x: p.x, z: p.z, d: p });
  ctx.font = '600 ' + (12 * dpr) + 'px system-ui, sans-serif';
  ctx.textBaseline = 'middle';
  for (const k of m) {
    k.px = bx(k.x) / dpr;
    k.pz = bz(k.z) / dpr;
    const px = bx(k.x);
    const pz = bz(k.z);
    const hov = karte.hover === k.d;
    if (k.art === 'hotspot') {
      // Fläche wächst mit der Wurzel der Anzahl: 300 Objekte sind nicht dreißigmal so groß wie 10.
      const r = (6 + Math.sqrt(k.d.anzahl) * 1.2) * dpr * (hov ? 1.15 : 1);
      const rot = k.d.anzahl >= 200;
      ctx.fillStyle = rot ? 'rgba(248,113,113,0.28)' : 'rgba(251,146,60,0.25)';
      ctx.strokeStyle = rot ? '#f87171' : '#fb923c';
      ctx.lineWidth = 2 * dpr;
      ctx.beginPath();
      ctx.arc(px, pz, r, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();
      if (hov || rot) etikett(ctx, String(k.d.anzahl), px + r - 8 * dpr, pz, dpr, rot ? '#fecaca' : '#fed7aa');
      continue;
    }
    if (k.art === 'chronik') {
      const ok = k.d.ergebnis === 'gebaut';
      ctx.fillStyle = ok ? 'rgba(251,191,36,0.8)' : 'rgba(248,113,113,0.8)';
      const g = (hov ? 5 : 3.5) * dpr;
      ctx.fillRect(px - g, pz - g, 2 * g, 2 * g);
    } else if (k.art === 'bau') {
      const t = (performance.now() / 600) % 1;
      ctx.strokeStyle = 'rgba(251,191,36,' + (1 - t).toFixed(2) + ')';
      ctx.lineWidth = 2 * dpr;
      ctx.strokeRect(px - (8 + 10 * t) * dpr, pz - (8 + 10 * t) * dpr, (16 + 20 * t) * dpr, (16 + 20 * t) * dpr);
      ctx.fillStyle = '#fbbf24';
      ctx.fillRect(px - 6 * dpr, pz - 6 * dpr, 12 * dpr, 12 * dpr);
      etikett(ctx, 'Baustelle ' + Math.round(100 * k.d.gesetzt / Math.max(1, k.d.gesamt)) + ' %', px, pz, dpr, '#fbbf24');
    } else if (k.art === 'vera') {
      const r = (hov ? 9 : 7) * dpr;
      ctx.fillStyle = '#f472b6';
      ctx.strokeStyle = '#fff';
      ctx.lineWidth = 2 * dpr;
      ctx.beginPath();
      ctx.moveTo(px, pz - r - dpr);
      ctx.lineTo(px + r, pz);
      ctx.lineTo(px, pz + r + dpr);
      ctx.lineTo(px - r, pz);
      ctx.closePath();
      ctx.fill();
      ctx.stroke();
      etikett(ctx, k.d.name, px, pz, dpr, '#fbcfe8');
    } else {
      const verfolgt = karte.folgen === k.d.name;
      if (verfolgt) {
        ctx.strokeStyle = 'rgba(139,92,246,0.5)';
        ctx.lineWidth = 6 * dpr;
        ctx.beginPath();
        ctx.arc(px, pz, 12 * dpr, 0, Math.PI * 2);
        ctx.stroke();
      }
      ctx.fillStyle = '#8b5cf6';
      ctx.strokeStyle = '#fff';
      ctx.lineWidth = 2 * dpr;
      ctx.beginPath();
      ctx.arc(px, pz, (hov ? 8 : 6) * dpr, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();
      etikett(ctx, k.d.name, px, pz, dpr, '#fff');
    }
  }
  karte.marker = m;
  // Markierter Chunk (Hotspot aus der Leistungsseite, 2026-12-09): Umriss des ganzen Chunks, bis man sie wegklickt.
  if (karte.markierung && karte.markierung.welt === karte.welt) {
    const mk = karte.markierung;
    ctx.strokeStyle = '#fb923c';
    ctx.lineWidth = 2 * dpr;
    ctx.setLineDash([6 * dpr, 4 * dpr]);
    ctx.strokeRect(bx(mk.cx * 16), bz(mk.cz * 16), Math.max(8 * dpr, 16 * s), Math.max(8 * dpr, 16 * s));
    ctx.setLineDash([]);
    etikett(ctx, mk.text, bx(mk.cx * 16 + 16), bz(mk.cz * 16), dpr, '#fdba74');
  }
  if (karte.ziel && karte.ziel.welt === karte.welt) {
    const px = bx(karte.ziel.x);
    const pz = bz(karte.ziel.z);
    ctx.strokeStyle = '#4ade80';
    ctx.lineWidth = 2 * dpr;
    ctx.beginPath();
    ctx.arc(px, pz, 11 * dpr, 0, Math.PI * 2);
    ctx.moveTo(px - 16 * dpr, pz);
    ctx.lineTo(px + 16 * dpr, pz);
    ctx.moveTo(px, pz - 16 * dpr);
    ctx.lineTo(px, pz + 16 * dpr);
    ctx.stroke();
  }
  // Messlinie (2026-12-13): vom gesetzten Punkt bis zum Zeiger, mit Länge in Blöcken.
  if (karte.messen && karte.messen.welt === karte.welt && karte.maus) {
    const a = karte.messen;
    const b = karte.maus;
    ctx.strokeStyle = '#38bdf8';
    ctx.lineWidth = 2 * dpr;
    ctx.setLineDash([6 * dpr, 4 * dpr]);
    ctx.beginPath();
    ctx.moveTo(bx(a.x), bz(a.z));
    ctx.lineTo(bx(b.x), bz(b.z));
    ctx.stroke();
    ctx.setLineDash([]);
    ctx.fillStyle = '#38bdf8';
    ctx.beginPath();
    ctx.arc(bx(a.x), bz(a.z), 4 * dpr, 0, Math.PI * 2);
    ctx.fill();
    etikett(ctx, Math.round(Math.hypot(b.x - a.x, b.z - a.z)).toLocaleString('de-DE') + ' Blöcke', bx(b.x), bz(b.z), dpr, '#bae6fd');
  }
  zeigeMassstab();
  // Die Baustelle pulsiert – dafür weiterzeichnen, solange eine sichtbar ist.
  if (m.some((k) => k.art === 'bau')) setTimeout(planeKarte, 60);
}

/**
 * Vorab-Gebiete (2026-12-17, Nutzerwunsch „auf der Karte sehen und bestimmen, welcher Ort vorab gebaut wird“):
 * Warteschlange gepunktet in Bernstein, der Entwurf aus dem Vorab-Feld grün gefüllt. Einträge ohne Mitte laufen um den
 * Spawn der Welt – den kennt die Karte nicht, deshalb stehen sie nur in der Liste.
 */
function zeichneVorab(ctx, bx, bz, s, dpr) {
  ctx.font = '600 ' + (12 * dpr) + 'px system-ui, sans-serif';
  ctx.textBaseline = 'middle';
  if (karte.ebenen.vorab && karte.schlange) {
    karte.schlange['einträge'].forEach((j, i) => {
      if (j.welt !== karte.welt || j.x === undefined) return;
      ctx.strokeStyle = 'rgba(251,191,36,0.85)';
      ctx.lineWidth = 2 * dpr;
      ctx.setLineDash([3 * dpr, 5 * dpr]);
      ctx.strokeRect(bx(j.x - j.radius), bz(j.z - j.radius), 2 * j.radius * s, 2 * j.radius * s);
      ctx.setLineDash([]);
      etikett(ctx, 'Warteschlange Nr. ' + (i + 1) + (karte.schlange.angehalten ? ' (angehalten)' : ''),
        bx(j.x - j.radius) - 11 * dpr, bz(j.z - j.radius) + 12 * dpr, dpr, '#fcd34d');
    });
  }
  const e = karte.vorab;
  // Gebaute Städte (2026-12-19), solange das Vorab-Feld in der Stadtwelt offen ist: Man sieht, woran die Fläche
  // anschließt. Die erkannte Stadt kräftig, die übrigen blass.
  const städte = karte.bm && karte.bm.stadt && karte.bm.stadt['städte'];
  if (e && e.welt === karte.welt && karte.welt === 'stadtwelt' && Array.isArray(städte)) {
    const treffer = e.anschluss && e.anschluss.gefunden ? e.anschluss.ort : null;
    for (const c of städte) {
      if (c.welt !== karte.welt) continue;
      const an = c.ort === treffer;
      ctx.strokeStyle = an ? 'rgba(196,181,253,0.95)' : 'rgba(139,92,246,0.45)';
      ctx.lineWidth = (an ? 2 : 1) * dpr;
      ctx.setLineDash([6 * dpr, 4 * dpr]);
      ctx.beginPath();
      let lx;
      let lz;
      if (c.anschluss) {
        const h = c.anschluss.halb;
        lx = c.x + c.anschluss.x - h;
        lz = c.z + c.anschluss.z - h;
        ctx.rect(bx(lx), bz(lz), 2 * h * s, 2 * h * s);
      } else {
        ctx.arc(bx(c.x), bz(c.z), c.radius * s, 0, Math.PI * 2);
        lx = c.x - c.radius * Math.SQRT1_2;
        lz = c.z - c.radius * Math.SQRT1_2;
      }
      ctx.stroke();
      ctx.setLineDash([]);
      if (an || c.radius * s > 40 * dpr) etikett(ctx, c.ort, bx(lx) - 11 * dpr, bz(lz), dpr, an ? '#ddd6fe' : '#a78bfa');
    }
  }
  if (e && e.welt === karte.welt && e.x !== undefined) {
    const r = e.radius;
    ctx.fillStyle = 'rgba(74,222,128,0.12)';
    ctx.fillRect(bx(e.x - r), bz(e.z - r), 2 * r * s, 2 * r * s);
    ctx.strokeStyle = '#4ade80';
    ctx.lineWidth = 2 * dpr;
    ctx.strokeRect(bx(e.x - r), bz(e.z - r), 2 * r * s, 2 * r * s);
    etikett(ctx, 'Neu: Radius ' + r.toLocaleString('de-DE'), bx(e.x - r) - 11 * dpr, bz(e.z - r) + 12 * dpr, dpr, '#86efac');
  }
}

/** Vorab-Feld öffnen (Kontextmenü, Klick im Wählmodus oder „Auf der Karte wählen“ in Leistung). */
function öffneVorab(x, z) {
  const radius = karte.vorab ? karte.vorab.radius : 1000;
  karte.vorab = { welt: karte.welt, x, z, radius, wählen: false };
  $('karte').classList.remove('platzieren');
  $('kv-radius').value = radius;
  zeigeVorabText();
  $('karte-vorab').hidden = false;
  ladeLast(true);
  planeKarte();
}

function zeigeVorabText() {
  const e = karte.vorab;
  if (!e) return;
  const n = (2 * Math.ceil(e.radius / 16) + 1) ** 2;
  $('kv-ort').textContent = e.x === undefined ? e.welt + ' · Mitte: auf die Karte klicken'
    : e.welt + ' · Mitte x ' + e.x + ' · z ' + e.z;
  $('kv-schätzung').textContent = n.toLocaleString('de-DE') + ' Chunks · ' + (2 * e.radius).toLocaleString('de-DE') + ' × '
    + (2 * e.radius).toLocaleString('de-DE') + ' Blöcke';
  for (const id of ['kv-einreihen', 'kv-start']) $(id).disabled = e.x === undefined;
  // Stadtwelt (2026-12-17): flach – dort will man die echte Stadt, nicht nur Boden (Nutzer: „alles nur grüne Fläche“).
  $('kv-stadt').hidden = e.welt !== 'stadtwelt';
  if (e.welt === 'stadtwelt') prüfeAnschluss();
  zeigeStadtKnopf();
}

/** Radius des Stadtbaus: wie die Route leistung/stadt (30–5 000 m). */
function stadtRadius(e) {
  return Math.max(30, Math.min(5000, e.radius));
}

let anschlussTakt = null;
let anschlussNr = 0;

/**
 * Anschluss (2026-12-19, Nutzer: „es muss hier automatisch erkannt werden in der stadtwelt, was anschließt, das muss ja
 * die korrekte karte sein, maßstabgetreu“): Woran schließt die gewählte Fläche an? Der Server rechnet es aus den gebauten
 * Städten (StadtAnschluss, dieselbe Regel wie das Plugin). Entprellt, weil Radiusfeld und Klicks schnell hintereinander
 * kommen; eine spätere Anfrage gewinnt immer, damit nie die Antwort für die vorige Stelle stehen bleibt.
 */
function prüfeAnschluss() {
  const e = karte.vorab;
  clearTimeout(anschlussTakt);
  if (!e || e.x === undefined) return;
  const r = stadtRadius(e);
  const schlüssel = e.x + '/' + e.z + '/' + r;
  if (e.anschluss && e.anschluss.schlüssel === schlüssel) return;
  e.anschluss = { schlüssel, lädt: true };
  const nr = ++anschlussNr;
  anschlussTakt = setTimeout(async () => {
    let a;
    try {
      a = await api('leistung/stadt-anschluss?x=' + e.x + '&z=' + e.z + '&radius=' + r);
    } catch (err) {
      a = { fehler: err.message };
    }
    if (nr !== anschlussNr || karte.vorab !== e) return;
    e.anschluss = { ...a, schlüssel };
    zeigeStadtKnopf();
    planeKarte();
  }, 250);
}

/** „48,7630° N“ – nur zum Lesen. */
function grad(v, plus, minus) {
  return Math.abs(v).toLocaleString('de-DE', { minimumFractionDigits: 4, maximumFractionDigits: 4 }) + '° '
    + (v >= 0 ? plus : minus);
}

/**
 * Text und Knopf im Stadt-Teil: mit Ortsnamen wie bisher (dieser Ort mit seiner Mitte hierher), ohne Namen der Anschluss,
 * wenn einer erkannt ist; sonst bleibt der Name Pflicht (2026-12-18: ohne Anschluss lag die Stelle in der Wildnis).
 */
function zeigeStadtKnopf() {
  const e = karte.vorab;
  if (!e || e.welt !== 'stadtwelt') return;
  const ort = $('kv-stadtname').value.trim();
  const a = e.x === undefined ? null : e.anschluss;
  const seite = (2 * stadtRadius(e)).toLocaleString('de-DE');
  let text;
  if (e.x === undefined) text = 'Mitte auf die Karte klicken – dann zeige ich, woran die Fläche anschließt.';
  else if (!a || a['lädt']) text = 'Prüfe, woran die Fläche anschließt …';
  else if (a.fehler) text = 'Anschluss unbekannt: ' + a.fehler;
  else if (a.gefunden) {
    text = 'Schließt an ' + a.ort + ' an' + (a['lücke_m'] > 0 ? ' (Lücke ' + a['lücke_m'].toLocaleString('de-DE') + ' m)' : '')
      + ', Richtung ' + a.richtung + '. Gebaut wird die echte Umgebung – dieselbe Karte, maßstabgetreu 1:1, Mitte '
      + grad(a.lat, 'N', 'S') + ', ' + grad(a.lon, 'O', 'W') + '.';
  } else {
    text = (a['städte'] ? 'Hier schließt keine gebaute Stadt an (bis ' + (a['max_lücke_m'] / 1000).toLocaleString('de-DE')
      + ' km).' : 'In der Stadtwelt steht noch keine Stadt.') + ' Bitte eine Stadt eintragen.';
  }
  $('kv-anschluss').textContent = text;
  const anschluss = !ort && a && a.gefunden;
  $('kv-stadtname-titel').textContent = a && a.gefunden ? 'Oder andere Stadt hierher setzen (optional)' : 'Welche Stadt?';
  $('kv-stadt-bauen').disabled = e.x === undefined || (!ort && !anschluss);
  $('kv-stadt-bauen').textContent = ort ? ort + ' hier bauen (Radius ' + stadtRadius(e).toLocaleString('de-DE') + ' m)'
    : anschluss ? 'Anschluss an ' + a.ort + ' bauen (' + seite + ' × ' + seite + ' m)'
      : 'Erst Stadt eintragen (Radius ' + stadtRadius(e).toLocaleString('de-DE') + ' m)';
}

function schließeVorab() {
  karte.vorab = null;
  $('karte-vorab').hidden = true;
  $('karte').classList.remove('platzieren');
  planeKarte();
}

/** Aus der Leistungsseite: Leitstand mit der Welt öffnen; der nächste Klick auf die Karte setzt die Mitte. */
async function vorabAufKarte(welt, radius, mit) {
  wechsle('leitstand');
  if ($('karte-welt').options.length === 0) await ladeKarteWelten();  // Leitstand noch nie offen: Welten erst laden
  const opt = $('karte-welt').querySelector('option[value="' + CSS.escape(welt) + '"]');
  if (!opt) {
    zeigeInfo('Für „' + welt + '“ gibt es noch keine Kartendaten – die Karte entsteht erst, wenn dort Chunks erzeugt sind. '
      + 'Ohne Karte bitte Mitte und Radius im Formular eintragen.');
    return;
  }
  if (welt !== karte.welt) { $('karte-welt').value = welt; wähleWelt(welt); }
  karte.vorab = { welt, radius: Math.max(16, Math.min(10000, radius)), wählen: true };
  $('kv-radius').value = karte.vorab.radius;
  $('kv-mit').checked = mit;
  zeigeVorabText();
  $('karte-vorab').hidden = false;
  $('karte').classList.add('platzieren');
  zeigeInfo('Klick auf die Karte setzt die Mitte des Gebiets.');
  ladeLast(true);
  planeKarte();
}

(() => {
  $('kv-radius').addEventListener('input', () => {
    if (!karte.vorab) return;
    const r = Number($('kv-radius').value);
    if (!(r >= 16 && r <= 10000)) return;
    karte.vorab.radius = Math.round(r);
    zeigeVorabText();
    planeKarte();
  });
  $('kv-abbrechen').addEventListener('click', () => schließeVorab());
  $('kv-stadtname').addEventListener('input', () => zeigeStadtKnopf());
  $('kv-stadt-bauen').addEventListener('click', async (ev) => {
    const e = karte.vorab;
    if (!e || e.x === undefined) return;
    const r = stadtRadius(e);
    // Ortsname (2026-12-18): Ohne ihn baut der Server, was an dieser Stelle der Erde steht – meist Wildnis oder Meer.
    // Ausnahme seit 2026-12-19: Die Fläche schließt an eine gebaute Stadt an – dann deren echte Umgebung.
    const ort = $('kv-stadtname').value.trim();
    const a = e.anschluss;
    if (!ort && !(a && a.gefunden)) return;
    const seite = (2 * r).toLocaleString('de-DE');
    if (ort && !await frage(ort + ' hier bauen?', 'Stadtwelt x ' + e.x + ' · z ' + e.z + ', Radius ' + r.toLocaleString('de-DE')
      + ' m. ' + ort + ' wird aus OpenStreetMap geladen und mit seiner Mitte hierher gebaut. Alles auf der Fläche wird '
      + 'überbaut. Rückgängig mit /bm rückgängig. Den Fortschritt zeigt die Chronik.', 'Bauen')) return;
    if (!ort && !await frage('Anschluss an ' + a.ort + ' bauen?', 'Stadtwelt x ' + e.x + ' · z ' + e.z + ', ' + seite
      + ' × ' + seite + ' m. Gebaut wird, was an ' + a.ort + ' wirklich anschließt – dieselbe Karte, maßstabgetreu 1:1, '
      + 'Mitte ' + grad(a.lat, 'N', 'S') + ', ' + grad(a.lon, 'O', 'W') + '. Der Baumeister arbeitet in ganzen Etappen von '
      + '256 m; was davon schon steht, entsteht blockgleich neu. Alles auf der Fläche wird überbaut. Rückgängig mit /bm rückgängig. '
      + 'Den Fortschritt zeigt „Vera & Bau“.', 'Bauen')) return;
    aktion(ev.target, async () => {
      const res = await api('leistung/stadt', { x: String(e.x), z: String(e.z), radius: String(r), ort });
      zeigeReiter('bau');
      ladeBaumeister();
      schließeVorab();
      return res.antwort;
    });
  });
  $('karte-vorab').addEventListener('submit', async (ev) => {
    ev.preventDefault();
    const e = karte.vorab;
    if (!e || e.x === undefined) return;
    const teile = { welt: e.welt, radius: String(e.radius), x: String(e.x), z: String(e.z),
      mitspielern: $('kv-mit').checked ? 'ja' : 'nein' };
    const jetzt = ev.submitter && ev.submitter.id === 'kv-start';
    if (jetzt && !await frage('Jetzt vorab erzeugen?', e.welt + ', Radius ' + e.radius.toLocaleString('de-DE') + ' Blöcke um '
      + e.x + ' / ' + e.z + '. Ein laufender Lauf wird ersetzt.', 'Starten')) return;
    aktion(ev.submitter, async () => {
      const r = jetzt ? await api('leistung/vorgenerieren', { aktion: 'start', ...teile })
        : await api('leistung/warteschlange', { aktion: 'hinzu', ...teile });
      schließeVorab();
      setTimeout(() => ladeLast(true), jetzt ? 5500 : 500);
      return r.antwort;
    });
  });
})();

function etikett(ctx, text, px, pz, dpr, farbe) {
  const x = px + 11 * dpr;
  const w = ctx.measureText(text).width + 8 * dpr;
  ctx.fillStyle = 'rgba(11,10,16,0.72)';
  ctx.fillRect(x - 4 * dpr, pz - 9 * dpr, w, 18 * dpr);
  ctx.fillStyle = farbe;
  ctx.fillText(text, x, pz);
}

function zeichneGitter(ctx, links, oben, s, w, h, dpr) {
  // Regionen (512) immer, Chunks (16) erst nah genug – sonst ein grauer Teppich.
  for (const [schritt, farbe] of [[16, 'rgba(255,255,255,0.06)'], [512, 'rgba(139,92,246,0.35)']]) {
    if (schritt * s < 12 * dpr) continue;
    ctx.strokeStyle = farbe;
    ctx.lineWidth = dpr;
    ctx.beginPath();
    for (let x = Math.ceil(links / schritt) * schritt; (x - links) * s < w; x += schritt) {
      ctx.moveTo((x - links) * s, 0);
      ctx.lineTo((x - links) * s, h);
    }
    for (let z = Math.ceil(oben / schritt) * schritt; (z - oben) * s < h; z += schritt) {
      ctx.moveTo(0, (z - oben) * s);
      ctx.lineTo(w, (z - oben) * s);
    }
    ctx.stroke();
  }
}

/** Maßstab unten links: runde Blockzahl, die etwa 80 px breit ist. */
function zeigeMassstab() {
  const ziel = 80 / karte.zoom;
  const stufen = [1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000, 50000, 100000, 200000, 500000];
  const b = stufen.find((x) => x >= ziel) || 500000;
  $('karte-massstab-balken').style.width = Math.round(b * karte.zoom) + 'px';
  $('karte-massstab').textContent = b.toLocaleString('de-DE') + ' Blöcke';
}

// ---------------------------------------------------------------- Bewegen: weich und gebündelt

/** Weich zu Mitte/Zoom; fest = Weltpunkt, der unter dem Bildschirmpunkt bleiben soll (Zoomen zur Maus). */
function animiere(zx, zz, zzoom, dauer, fest) {
  const start = performance.now();
  const von = { x: karte.x, z: karte.z, zoom: karte.zoom };
  const zoomZiel = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, zzoom));
  karte.anim = { start, dauer };
  const schritt = (jetzt) => {
    if (!karte.anim || karte.anim.start !== start) return; // abgelöst
    const t = Math.min(1, (jetzt - start) / dauer);
    const e = 1 - Math.pow(1 - t, 3);
    // Zoom logarithmisch überblenden: Hinein und heraus fühlen sich gleich schnell an.
    karte.zoom = Math.exp(Math.log(von.zoom) + (Math.log(zoomZiel) - Math.log(von.zoom)) * e);
    if (fest) {
      karte.x = fest.wx - fest.dx / karte.zoom;
      karte.z = fest.wz - fest.dz / karte.zoom;
    } else {
      karte.x = von.x + (zx - von.x) * e;
      karte.z = von.z + (zz - von.z) * e;
    }
    zeichneKarte();
    if (t < 1) requestAnimationFrame(schritt);
    else { karte.anim = null; speichereAnsicht(); }
  };
  requestAnimationFrame(schritt);
}

/** Zoom um Faktor; mit Bildschirmpunkt bleibt die Stelle unter dem Zeiger stehen. */
function zoomUm(faktor, cx, cy) {
  const r = $('karte').getBoundingClientRect();
  const px = cx == null ? r.left + r.width / 2 : cx;
  const py = cy == null ? r.top + r.height / 2 : cy;
  const wp = weltPunkt(px, py);
  const ziel = (karte.anim && karte.anim.ziel) || karte.zoom;
  const neu = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, ziel * faktor));
  animiere(0, 0, neu, 180, { wx: wp.x, wz: wp.z, dx: px - r.left - r.width / 2, dz: py - r.top - r.height / 2 });
  karte.anim.ziel = neu;
}

function fliegeZu(x, z, zoom) {
  animiere(x, z, zoom == null ? karte.zoom : zoom, 420);
}

// ---------------------------------------------------------------- Verfolgen, Info

function zeigeInfo(text) {
  const i = $('karte-info');
  i.textContent = text;
  i.hidden = !text;
  clearTimeout(zeigeInfo.t);
  if (text) zeigeInfo.t = setTimeout(() => { i.hidden = true; }, 5000);
}

function setzeFolgen(name) {
  karte.folgen = name || '';
  $('karte-folgen').hidden = !karte.folgen;
  $('karte-folgen-text').textContent = karte.folgen ? 'Verfolge ' + karte.folgen : '';
  if (!karte.folgen) karte.spur = null;
  zeigeOnline(zustand.letzteÜbersicht && zustand.letzteÜbersicht.minecraft);
  planeKarte();
}

/** Karte auf einen Ort stellen (Spieler, Vera, Bau); wechselt die Welt, wenn nötig. */
function zeigeSpieler(p, zoomen) {
  const opt = $('karte-welt').querySelector('option[value="' + CSS.escape(p.welt) + '"]');
  if (!opt) {
    zeigeInfo(p.name + ' ist in „' + p.welt + '“ – für diese Welt gibt es keine Kartendaten.');
    return;
  }
  if (p.welt !== karte.welt) {
    $('karte-welt').value = p.welt;
    wähleWelt(p.welt);
    karte.x = p.x;
    karte.z = p.z;
    if (zoomen) karte.zoom = Math.max(karte.zoom, 1);
    planeKarte();
    return;
  }
  fliegeZu(p.x, p.z, zoomen ? Math.max(karte.zoom, 1) : karte.zoom);
}

// ---------------------------------------------------------------- Treffer, Hinweis, Menü

function trefferBei(cx, cy) {
  const r = $('karte').getBoundingClientRect();
  const x = cx - r.left;
  const y = cy - r.top;
  let best = null;
  let bestD = 14 * 14;
  // Von oben nach unten: Spieler liegen zuletzt gezeichnet und gewinnen bei Gleichstand.
  for (let i = karte.marker.length - 1; i >= 0; i--) {
    const k = karte.marker[i];
    const d = (k.px - x) ** 2 + (k.pz - y) ** 2;
    if (d < bestD) { bestD = d; best = k; }
  }
  return best;
}

/** Koordinaten unter dem Zeiger samt Chunk und Region (für /tp, Regionsdateien) und Abstand beim Messen. */
function koordText(wp) {
  const x = Math.round(wp.x);
  const z = Math.round(wp.z);
  let t = 'x ' + x + ' · z ' + z + ' · Chunk ' + (x >> 4) + ' / ' + (z >> 4) + ' · Region ' + (x >> 9) + ' / ' + (z >> 9);
  if (karte.messen && karte.messen.welt === karte.welt) t += ' · ↔ ' + Math.round(Math.hypot(wp.x - karte.messen.x, wp.z - karte.messen.z)).toLocaleString('de-DE') + ' Blöcke';
  return t;
}

/** Heatmap-Feld unter dem Zeiger als Pseudo-Marker für den Hinweis; null ohne Ebene oder ohne Bewegung dort. */
function hitzeTreffer(wp) {
  const h = karte.hitze;
  if (!karte.ebenen.hitze || !h || h.welt !== karte.welt || !h.index) return null;
  const fx = Math.floor(wp.x / h.feld);
  const fz = Math.floor(wp.z / h.feld);
  const n = h.index.get(fx + ',' + fz);
  return n ? { art: 'hitze', d: { n, feld: h.feld, x: fx * h.feld, z: fz * h.feld } } : null;
}

function tippText(k) {
  const d = k.d;
  if (k.art === 'hitze') return 'Bewegung: ' + d.n.toLocaleString('de-DE') + ' Positionen in 24 h · Feld ' + d.x + ' / ' + d.z + ' (' + d.feld + ' × ' + d.feld + ' Blöcke)';
  if (k.art === 'spieler') return d.name + ' · ' + d.welt + ' ' + d.x + ' / ' + d.y + ' / ' + d.z + (karte.folgen === d.name ? ' · wird verfolgt' : ' · Klick: verfolgen');
  if (k.art === 'vera') return d.name + ' (Begleiterin von ' + d.besitzer + ') · ' + d.tut;
  if (k.art === 'hotspot') return d.anzahl + ' Objekte in Chunk ' + d.cx + ' / ' + d.cz + ' · meist ' + d.art.replace(/_/g, ' ') + ' (' + d.art_anzahl + ') · Klick: Leistung';
  if (k.art === 'bau') return 'Baustelle von ' + d.besitzer + ' · ' + d.gesetzt.toLocaleString('de-DE') + ' / ' + d.gesamt.toLocaleString('de-DE') + ' Blöcke';
  return (d.auftrag || '–') + ' · ' + d.besitzer + ' · ' + d.ergebnis + (d['blöcke'] ? ' · ' + d['blöcke'].toLocaleString('de-DE') + ' Blöcke' : '') + (d.rechner ? ' · ' + d.rechner : '') + ' · ' + zeit(d.zeit_ms);
}

function zeigeTipp(k, cx, cy) {
  const t = $('karte-tipp');
  if (!k) { t.hidden = true; return; }
  const r = $('karte').getBoundingClientRect();
  t.textContent = tippText(k);
  t.hidden = false;
  const x = Math.min(cx - r.left + 14, r.width - t.offsetWidth - 8);
  const y = Math.max(8, cy - r.top - t.offsetHeight - 10);
  t.style.left = x + 'px';
  t.style.top = y + 'px';
}

function schließeMenü() {
  $('karte-menu').hidden = true;
}

/** Kontextmenü an einem Kartenpunkt: bauen, Vera holen, zentrieren, Koordinaten kopieren. */
function öffneMenü(cx, cy) {
  const wp = weltPunkt(cx, cy);
  const x = Math.round(wp.x);
  const z = Math.round(wp.z);
  const m = $('karte-menu');
  const vera = ((karte.bm && karte.bm.vera) || []).filter((v) => v.online);
  const einträge = [
    el('div', { class: 'ls-menu-kopf', text: karte.welt + ' · x ' + x + ' · z ' + z }),
    el('button', { role: 'menuitem', text: '🏗 Hier bauen lassen …', onclick: () => { schließeMenü(); setzeZiel(x, z); } }),
    ...vera.map((v) => el('button', { role: 'menuitem', text: '💗 ' + v.name + ' (' + v.besitzer + ') hierher schicken', onclick: () => {
      schließeMenü();
      aktion(null, async () => { const r = await api('baumeister/vera', { spieler: v.besitzer, aktion: 'geh', welt: karte.welt, x, y: 'boden', z }); setTimeout(ladeBaumeister, 800); return r.antwort; });
    } })),
    el('button', { role: 'menuitem', text: '▦ Hier vorab erzeugen …', onclick: () => { schließeMenü(); öffneVorab(x, z); } }),
    el('button', { role: 'menuitem', text: '◎ Hier zentrieren', onclick: () => { schließeMenü(); setzeFolgen(''); fliegeZu(x, z); } }),
    karte.messen
      ? el('button', { role: 'menuitem', text: '📏 Messen beenden', onclick: () => { schließeMenü(); karte.messen = null; planeKarte(); } })
      : el('button', { role: 'menuitem', text: '📏 Entfernung von hier messen', onclick: () => {
        schließeMenü();
        karte.messen = { welt: karte.welt, x, z };
        zeigeInfo('Messen: Zeiger bewegen – die Linie zeigt die Entfernung. Esc oder Menü beendet.');
        planeKarte();
      } }),
    el('button', { role: 'menuitem', text: '⧉ Koordinaten kopieren', onclick: async () => {
      schließeMenü();
      try { await navigator.clipboard.writeText(x + ' ~ ' + z); melde('Kopiert: ' + x + ' ~ ' + z); } catch (e) { melde(x + ' ~ ' + z); }
    } }),
  ];
  m.replaceChildren(...einträge);
  m.hidden = false;
  const r = $('karte').getBoundingClientRect();
  m.style.left = Math.min(cx - r.left, r.width - m.offsetWidth - 8) + 'px';
  m.style.top = Math.min(cy - r.top, r.height - m.offsetHeight - 8) + 'px';
  m.querySelector('button').focus();
}

/** Ort für den Bauauftrag setzen und das Formular im Reiter „Vera & Bau“ öffnen. */
function setzeZiel(x, z) {
  karte.ziel = { welt: karte.welt, x, z };
  karte.platzieren = false;
  $('karte').classList.remove('platzieren');
  $('bm-platzieren').textContent = 'Anderen Ort wählen …';
  $('bm-ort').textContent = 'Ort: ' + karte.welt + ' · x ' + x + ' · z ' + z + ' (Höhe: oberster Block)';
  $('bm-auftrag').hidden = false;
  zeigeReiter('bau');
  $('bm-text').focus();
  planeKarte();
}

// ---------------------------------------------------------------- Zeiger, Rad, Tastatur

(() => {
  const c = $('karte');
  c.addEventListener('pointerdown', (e) => {
    schließeMenü();
    // Fängt der Browser den Zeiger nicht ein (bereits beendet, synthetisch), geht Ziehen trotzdem – nur nicht
    // über den Kartenrand hinaus.
    try { c.setPointerCapture(e.pointerId); } catch (err) { /* siehe oben: bewusst ohne Einfangen weiter */ }
    karte.zeiger.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (karte.zeiger.size === 2) {
      // Zwei Finger: Zoom um die Mitte zwischen ihnen (Handy, Tablet).
      const [a, b] = [...karte.zeiger.values()];
      karte.geste = { art: 'pinch', abstand: Math.hypot(a.x - b.x, a.y - b.y), zoom: karte.zoom,
        mitte: weltPunkt((a.x + b.x) / 2, (a.y + b.y) / 2) };
      clearTimeout(karte.langdruck);
      return;
    }
    karte.anim = null;
    karte.geste = { art: 'ziehen', x: e.clientX, y: e.clientY, kx: karte.x, kz: karte.z, bewegt: false };
    if (e.pointerType !== 'mouse') {
      karte.langdruck = setTimeout(() => { if (karte.geste && !karte.geste.bewegt) { karte.geste = null; öffneMenü(e.clientX, e.clientY); } }, 550);
    }
  });
  c.addEventListener('pointermove', (e) => {
    const wp = weltPunkt(e.clientX, e.clientY);
    karte.maus = { x: wp.x, z: wp.z };
    $('karte-koord').textContent = koordText(wp);
    if (karte.messen) planeKarte();
    if (karte.zeiger.has(e.pointerId)) karte.zeiger.set(e.pointerId, { x: e.clientX, y: e.clientY });
    const g = karte.geste;
    if (g && g.art === 'pinch' && karte.zeiger.size === 2) {
      const [a, b] = [...karte.zeiger.values()];
      const r = c.getBoundingClientRect();
      karte.zoom = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, g.zoom * Math.hypot(a.x - b.x, a.y - b.y) / Math.max(1, g.abstand)));
      karte.x = g.mitte.x - ((a.x + b.x) / 2 - r.left - r.width / 2) / karte.zoom;
      karte.z = g.mitte.z - ((a.y + b.y) / 2 - r.top - r.height / 2) / karte.zoom;
      planeKarte();
      return;
    }
    if (g && g.art === 'ziehen') {
      if (Math.abs(e.clientX - g.x) + Math.abs(e.clientY - g.y) > 4) {
        g.bewegt = true;
        clearTimeout(karte.langdruck);
        if (karte.folgen) setzeFolgen(''); // Wer selbst schiebt, will nicht mehr verfolgen.
      }
      karte.x = g.kx - (e.clientX - g.x) / karte.zoom;
      karte.z = g.kz - (e.clientY - g.y) / karte.zoom;
      $('karte-tipp').hidden = true;
      planeKarte();
      return;
    }
    // Nur überfahren: Hinweis zum Marker darunter – ohne Marker, aber mit Heatmap: wie viel Bewegung hier war.
    const k = trefferBei(e.clientX, e.clientY);
    const d = k ? k.d : null;
    c.style.cursor = karte.platzieren || karte.messen || karte.vorab ? 'crosshair' : k ? 'pointer' : 'grab';
    if (d !== karte.hover) { karte.hover = d; planeKarte(); }
    zeigeTipp(k || hitzeTreffer(wp), e.clientX, e.clientY);
  });
  const ende = (e) => {
    clearTimeout(karte.langdruck);
    karte.zeiger.delete(e.pointerId);
    const g = karte.geste;
    if (g && g.art === 'pinch') { if (karte.zeiger.size === 0) { karte.geste = null; speichereAnsicht(); } return; }
    karte.geste = null;
    if (!g || g.art !== 'ziehen') return;
    if (g.bewegt) { speichereAnsicht(); return; }
    if (e.type === 'pointercancel' || e.button === 2) return;
    // Klick ohne Ziehen
    if (karte.platzieren) {
      const wp = weltPunkt(e.clientX, e.clientY);
      setzeZiel(Math.round(wp.x), Math.round(wp.z));
      return;
    }
    // Vorab-Feld offen: Klick setzt (oder verschiebt) die Mitte des Gebiets.
    if (karte.vorab && karte.vorab.welt === karte.welt) {
      const wp = weltPunkt(e.clientX, e.clientY);
      öffneVorab(Math.round(wp.x), Math.round(wp.z));
      return;
    }
    const k = trefferBei(e.clientX, e.clientY);
    if (!k) return;
    if (k.art === 'spieler') {
      setzeFolgen(karte.folgen === k.d.name ? '' : k.d.name);
      if (karte.folgen) { ladeSpur(karte.folgen); zeigeSpieler(k.d, true); }
    } else if (k.art === 'vera') {
      zeigeReiter('bau');
    } else if (k.art === 'hotspot') {
      wechsle('leistung');
    } else {
      fliegeZu(k.x, k.z, Math.max(karte.zoom, 1.5));
      if (k.art === 'chronik') zeigeReiter('chronik');
    }
  };
  c.addEventListener('pointerup', ende);
  c.addEventListener('pointercancel', ende);
  c.addEventListener('pointerleave', () => { $('karte-tipp').hidden = true; if (karte.hover) { karte.hover = null; planeKarte(); } });
  c.addEventListener('wheel', (e) => {
    e.preventDefault();
    // Trackpads liefern viele kleine Schritte – Faktor aus deltaY statt fester Stufe.
    const f = Math.exp(-Math.max(-300, Math.min(300, e.deltaY)) * (e.deltaMode === 1 ? 0.05 : 0.0022));
    zoomUm(f, e.clientX, e.clientY);
  }, { passive: false });
  c.addEventListener('dblclick', (e) => zoomUm(2, e.clientX, e.clientY));
  c.addEventListener('contextmenu', (e) => { e.preventDefault(); öffneMenü(e.clientX, e.clientY); });
  c.addEventListener('keydown', (e) => {
    const schritt = 120 / karte.zoom;
    const tasten = {
      ArrowLeft: () => fliegeZu(karte.x - schritt, karte.z), ArrowRight: () => fliegeZu(karte.x + schritt, karte.z),
      ArrowUp: () => fliegeZu(karte.x, karte.z - schritt), ArrowDown: () => fliegeZu(karte.x, karte.z + schritt),
      '+': () => zoomUm(1.6), '=': () => zoomUm(1.6), '-': () => zoomUm(1 / 1.6), '0': () => fliegeZu(0, 0),
      w: () => zeigeGanzeKarte(), W: () => zeigeGanzeKarte(),
      f: () => vollbild(), F: () => vollbild(), g: () => schalteEbene('gitter'), h: () => schalteEbene('hitze'),
      // Menü ohne Maus (2026-12-13): bauen, Vera schicken, messen gingen vorher nur per Rechtsklick oder Langdruck.
      m: () => { const r = c.getBoundingClientRect(); öffneMenü(r.left + r.width / 2, r.top + r.height / 2); },
    };
    if (tasten[e.key]) { e.preventDefault(); setzeFolgen(''); tasten[e.key](); }
  });
  document.addEventListener('keydown', (e) => {
    if (e.key !== 'Escape') return;
    if (!$('karte-menu').hidden) { schließeMenü(); return; }
    if (karte.vorab && zustand.reiter === 'leitstand') { schließeVorab(); return; }
    if (karte.messen && zustand.reiter === 'leitstand') { karte.messen = null; planeKarte(); return; }
    if (karte.markierung && zustand.reiter === 'leitstand') { karte.markierung = null; planeKarte(); return; }
    if (karte.platzieren) { karte.platzieren = false; $('karte').classList.remove('platzieren'); $('bm-platzieren').textContent = 'Bauauftrag: Ort auf der Karte wählen …'; return; }
    if ($('leitstand').classList.contains('vollbild')) vollbild();
  });
  document.addEventListener('pointerdown', (e) => { if (!e.target.closest('#karte-menu') && e.target !== c) schließeMenü(); });
  new ResizeObserver(() => planeKarte()).observe(c);
  $('karte-welt').addEventListener('change', () => { setzeFolgen(''); wähleWelt($('karte-welt').value); });
  $('karte-mitte').addEventListener('click', () => { setzeFolgen(''); fliegeZu(0, 0); });
  $('karte-plus').addEventListener('click', () => zoomUm(1.6));
  $('karte-minus').addEventListener('click', () => zoomUm(1 / 1.6));
  $('karte-vollbild').addEventListener('click', () => vollbild());
  $('karte-ganz').addEventListener('click', () => { setzeFolgen(''); zeigeGanzeKarte(); });
  $('karte-folgen-aus').addEventListener('click', () => setzeFolgen(''));
  for (const cb of document.querySelectorAll('[data-ebene]')) {
    cb.addEventListener('change', () => { karte.ebenen[cb.dataset.ebene] = cb.checked; if (cb.dataset.ebene === 'hitze') ladeHitze(); if (cb.dataset.ebene === 'last' || cb.dataset.ebene === 'vorab') ladeLast(true); speichereAnsicht(); planeKarte(); });
  }
  for (const b of document.querySelectorAll('[data-ls-reiter]')) b.addEventListener('click', () => zeigeReiter(b.dataset.lsReiter));
})();

function schalteEbene(n) {
  karte.ebenen[n] = !karte.ebenen[n];
  const cb = document.querySelector('[data-ebene="' + n + '"]');
  if (cb) cb.checked = karte.ebenen[n];
  if (n === 'hitze') ladeHitze();
  speichereAnsicht();
  planeKarte();
}

/** Vollbild als eigene Ebene der Seite (kein Fullscreen-API: das bräuchte eine Geste und sperrt die Meldungen aus). */
function vollbild() {
  const l = $('leitstand');
  l.classList.toggle('vollbild');
  $('karte-tipp').hidden = true;
  $('karte-vollbild').textContent = l.classList.contains('vollbild') ? '✕' : '⛶';
  planeKarte();
}

function zeigeReiter(n) {
  karte.reiter = n;
  for (const b of document.querySelectorAll('[data-ls-reiter]')) {
    b.classList.toggle('aktiv', b.dataset.lsReiter === n);
    b.setAttribute('aria-selected', String(b.dataset.lsReiter === n));
    b.tabIndex = b.dataset.lsReiter === n ? 0 : -1;
  }
  for (const p of document.querySelectorAll('[data-ls-panel]')) p.hidden = p.dataset.lsPanel !== n;
  if (n === 'live') { live.ungelesen = 0; $('ls-zahl-live').textContent = ''; zeichneFeed(); }
  speichereAnsicht();
}

// ---------------------------------------------------------------- Daten

async function ladeHitze() {
  if (!karte.ebenen.hitze || !karte.welt) return;
  if (karte.hitze && karte.hitze.welt === karte.welt && Date.now() - karte.hitzeZeit < 60000) return;
  try {
    const d = await api('karte/heatmap?welt=' + encodeURIComponent(karte.welt) + '&stunden=24');
    // Höchstwert und Nachschlagetabelle einmal beim Laden statt in jedem Bild (vorher Math.max über alle Felder
    // je Frame – beim Ziehen 60-mal je Sekunde). Die Tabelle braucht der Hinweis beim Überfahren.
    karte.hitze = { ...d, welt: karte.welt, max: d.felder.reduce((m, x) => Math.max(m, x[2]), 1),
      index: new Map(d.felder.map(([cx, cz, n]) => [cx + ',' + cz, n])) };
    karte.hitzeZeit = Date.now();
    planeKarte();
  } catch (e) { karte.hitze = null; }
}

async function ladeBaumeister() {
  ladeHitze();
  try { karte.bm = await api('baumeister'); } catch (e) { karte.bm = null; }
  zeigeBaumeister();
  planeKarte();
}

async function ladeSpur(name) {
  karte.spurZeit = Date.now();
  try {
    karte.spur = await api('karte/spur?name=' + encodeURIComponent(name) + '&stunden=2');
    planeKarte();
  } catch (e) { karte.spur = null; }
}

/**
 * Hotspots, Vorgenerierung und Warteschlange für die Ebenen „Last“ und „Vorab“ – höchstens alle 15 s (das Plugin zählt
 * alle 30 s); sofort mit sofort=true (nach Einreihen, beim Öffnen des Vorab-Felds).
 */
async function ladeLast(sofort) {
  const nötig = karte.ebenen.last || karte.ebenen.vorab || karte.vorab;
  if (!nötig || (!sofort && Date.now() - karte.lastZeit < 15000)) return;
  karte.lastZeit = Date.now();
  try {
    const d = await api('leistung');
    karte.last = d.aktuell || null;
    karte.schlange = d.warteschlange || null;
    planeKarte();
  } catch (e) { karte.last = null; karte.schlange = null; }
}

/**
 * Alle 3 s, solange der Leitstand offen ist. Sparsamer seit 2026-12-13: Vorher fragte jeder Takt Spielerpositionen
 * (zwei RCON-Befehle je Spieler) und die Statusdatei des Plugins ab – auch nachts ohne einen einzigen Spieler. Jetzt:
 * Positionen nur mit Spielern online (sonst jeden 5. Takt, damit ein Neuer bald erscheint), Baumeister jeden 3. Takt,
 * außer eine Baustelle läuft (dann sieht man den Fortschritt flüssig).
 */
async function ladeSpielerPositionen() {
  karte.takt = (karte.takt || 0) + 1;
  if (karte.takt % 3 === 1 || (karte.bm && (karte.bm.bau || (karte.bm.stadt && (karte.bm.stadt['läuft'] || karte.bm.stadt['lädt']))))) ladeBaumeister();
  ladeLast();
  const mc = zustand.letzteÜbersicht && zustand.letzteÜbersicht.minecraft;
  if (mc && mc.erreichbar !== undefined && !mc.online && !karte.folgen && karte.takt % 5 !== 1) {
    if (karte.spieler.length) { karte.spieler = []; planeKarte(); }
    return;
  }
  try {
    const d = await api('karte/spieler');
    karte.spieler = d.spieler;
    if (karte.folgen) {
      const p = karte.spieler.find((x) => x.name === karte.folgen);
      if (p) zeigeSpieler(p, false); else zeigeInfo(karte.folgen + ' ist nicht online.');
      // Spur alle 15 s – so oft kommt auf dem Server ein neuer Punkt dazu.
      if (!karte.spur || karte.spur.name !== karte.folgen || Date.now() - karte.spurZeit > 15000) ladeSpur(karte.folgen);
    }
    planeKarte();
    zeigeOnline(zustand.letzteÜbersicht && zustand.letzteÜbersicht.minecraft);
  } catch (e) { /* kein RCON oder niemand online */ }
}

function starteLeitstand() {
  const a = geladeneAnsicht();
  if (a && a.ebenen) {
    Object.assign(karte.ebenen, a.ebenen);
    for (const cb of document.querySelectorAll('[data-ebene]')) cb.checked = !!karte.ebenen[cb.dataset.ebene];
  }
  zeigeReiter(a && a.reiter ? a.reiter : karte.reiter);
  karte.takt = 0;
  // Handy: Ebenen eingeklappt, sonst verdecken sie ein Drittel der Karte (2026-12-13).
  $('karte-ebenen-wahl').open = !window.matchMedia('(max-width: 600px)').matches;
  ladeKarteWelten();
  ladeSpielerPositionen();
  zeichneFeed();
  clearInterval(karte.timer);
  karte.timer = setInterval(() => { if (!document.hidden && zustand.reiter === 'leitstand') ladeSpielerPositionen(); }, 3000);
  setTimeout(() => $('karte').focus({ preventScroll: true }), 50);
}

// ---------------------------------------------------------------- Seitenleiste: Spieler

function zeigeOnline(mc) {
  if (!$('ls-spieler')) return;
  const namen = (mc && mc.spieler) || [];
  $('ls-online').textContent = mc && mc.erreichbar ? mc.online + ' / ' + mc.max : 'Server aus';
  $('ls-zahl-spieler').textContent = namen.length || '';
  $('ls-spieler').replaceChildren(...namen.map((n) => {
    const p = karte.spieler.find((x) => x.name === n);
    const verfolgt = karte.folgen === n;
    return el('li', { class: verfolgt ? 'gewählt' : '' },
      el('span', { class: 'ls-avatar', text: n.replace(/^\./, '').slice(0, 1).toUpperCase() }),
      el('span', { class: 'ls-wer' }, el('strong', { text: n }), el('small', { class: 'neben', text: p ? p.welt + ' · ' + p.x + ' / ' + p.y + ' / ' + p.z : 'Position unbekannt' })),
      el('span', { class: 'ls-tun' },
        el('button', { class: 'klein' + (verfolgt ? ' primär' : ''), text: verfolgt ? 'Verfolgt' : 'Verfolgen', onclick: () => {
          setzeFolgen(verfolgt ? '' : n);
          if (!verfolgt && p) { ladeSpur(n); zeigeSpieler(p, true); }
        } }),
        p ? el('button', { class: 'klein leise', text: '◎', title: 'Auf der Karte zeigen', onclick: () => zeigeSpieler(p, true) }) : null));
  }));
  if (!namen.length) $('ls-spieler').append(el('li', { class: 'neben', text: 'Niemand online.' }));
}

// ---------------------------------------------------------------- Seitenleiste: Vera & Bau, Chronik

const VORSCHLÄGE = ['eine riesige gotische Kathedrale mit zwei Türmen', 'eine mittelalterliche Burg mit Graben und Zugbrücke',
  'ein moderner Wolkenkratzer aus Glas', 'ein japanischer Tempel mit Garten', 'ein Leuchtturm an der Küste'];

function zeigeBaumeister() {
  const bm = karte.bm;
  const liste = $('bm-vera');
  if (!bm || !bm.vorhanden) {
    $('bm-info').textContent = '';
    liste.replaceChildren(el('li', { class: 'neben', text: 'Noch keine Daten vom Plugin.' }));
    $('bm-bau-box').hidden = true;
    return;
  }
  const c = bm.claude || {};
  $('bm-info').textContent = (bm.denkt ? '🧠 denkt nach · ' : '') + 'Claude: ' + (c.modus || 'aus');
  const vera = bm.vera || [];
  $('ls-zahl-bau').textContent = (bm.bau ? '●' : '') + (vera.length ? ' ' + vera.length : '');
  liste.replaceChildren(...vera.map((v) => el('li', null,
    el('span', { class: 'ls-avatar vera', text: 'V' }),
    el('span', { class: 'ls-wer' }, el('strong', { text: v.name + ' · ' + v.besitzer }),
      el('small', { class: 'neben', text: v.tut + (v.x != null ? ' · ' + v.welt + ' ' + Math.round(v.x) + ' / ' + Math.round(v.y) + ' / ' + Math.round(v.z) : '') })),
    el('span', { class: 'ls-tun' },
      el('button', { class: 'klein leise', text: '◎', title: 'Auf der Karte zeigen', onclick: () => { if (v.x != null) zeigeSpieler({ name: v.name, welt: v.welt, x: Math.round(v.x), y: Math.round(v.y), z: Math.round(v.z) }, true); } }),
      ...[['komm', 'Holen'], ['warte', 'Warten'], ['folge', 'Folgen']].map(([a, txt]) => el('button', { class: 'klein', text: txt, onclick: (e) => aktion(e.target, async () => {
        const r = await api('baumeister/vera', { spieler: v.besitzer, aktion: a }); setTimeout(ladeBaumeister, 800); return r.antwort;
      }) })),
      el('button', { class: 'klein', text: 'Sagen …', onclick: (e) => {
        const li = e.target.closest('li');
        if (li.querySelector('form')) return;
        const f = el('form', { class: 'zeile ls-sagen' }, el('input', { maxlength: '200', placeholder: 'Was soll ' + v.name + ' sagen?' }), el('button', { type: 'submit', class: 'klein', text: 'Senden' }));
        f.addEventListener('submit', (ev) => { ev.preventDefault(); const text = f.querySelector('input').value.trim(); if (!text) return;
          aktion(ev.submitter, async () => { const r = await api('baumeister/vera', { spieler: v.besitzer, aktion: 'sag', text }); f.remove(); return r.antwort; }); });
        li.append(f);
        f.querySelector('input').focus();
      } })))));
  if (!vera.length) liste.append(el('li', { class: 'neben', text: 'Vera ist gerade bei niemandem (im Spiel: /bm begleiter).' }));
  const bau = bm.bau;
  $('bm-bau-box').hidden = !bau;
  if (bau) {
    const p = Math.round(100 * bau.gesetzt / Math.max(1, bau.gesamt));
    $('bm-bau').textContent = '🏗 ' + bau.besitzer + ' baut: ' + bau.gesetzt.toLocaleString('de-DE') + ' / ' + bau.gesamt.toLocaleString('de-DE') + ' Blöcke (' + p + ' %)';
    $('bm-bau-balken').style.width = p + '%';
  }
  // Stadtbau (2026-12-18): Fortschritt und letztes Ergebnis. Vorher kam „dort steht nichts“ nur über RCON zurück,
  // als die Antwort ans Dashboard schon vorbei war – nach „Echte Stadt hier bauen“ schien einfach nichts zu passieren.
  const st = bm.stadt;
  const frisch = st && st.meldung && Date.now() - st['meldung_ms'] < 3600000;
  // „Stadt wächst“ (2026-12-19): Zustand der Automatik, damit man sieht, warum gerade nichts gebaut wird.
  const wachsen = st && st.wachsen ? ' · Stadt wächst: ' + (st.wachsen.an ? st.wachsen.zustand : 'aus') : '';
  $('bm-stadt').hidden = !(st && (st['läuft'] || st['lädt'] || frisch || st.wachsen));
  if (st && st['läuft']) $('bm-stadt').textContent = '🏙 ' + st.text + wachsen;
  else if (st && st['lädt']) $('bm-stadt').textContent = '🏙 ' + (st.meldung || 'Lade Kartendaten …') + wachsen;
  else if (frisch) $('bm-stadt').textContent = '🏙 ' + st.meldung + ' (' + zeit(st['meldung_ms']) + ')' + wachsen;
  else if (st && st.wachsen) $('bm-stadt').textContent = '🏙' + wachsen.slice(2);
  const chronik = bm.chronik || [];
  $('ls-zahl-chronik').textContent = chronik.length || '';
  $('bm-chronik-anzahl').textContent = chronik.length ? chronik.length + ' Aufträge' : 'noch leer';
  $('bm-chronik').replaceChildren(...chronik.slice(0, 30).map((c2) => el('li', { title: c2.auftrag },
    el('span', { class: 'punkt ' + (c2.ergebnis === 'gebaut' ? 'ok' : String(c2.ergebnis).startsWith('abgebrochen') ? 'warn' : 'fehler') }),
    el('span', { class: 'ls-wer' }, el('strong', { text: c2.auftrag || '–' }),
      el('small', { class: 'neben', text: c2.besitzer + ' · ' + zeit(c2.zeit_ms) + ' · ' + c2.ergebnis + (c2['blöcke'] ? ' · ' + c2['blöcke'].toLocaleString('de-DE') + ' Blöcke' : '') + (c2.rechner ? ' · ' + c2.rechner : '') })),
    c2.x != null ? el('span', { class: 'ls-tun' }, el('button', { class: 'klein leise', text: '◎', title: 'Auf der Karte zeigen', onclick: () => zeigeSpieler({ name: c2.besitzer, welt: c2.welt, x: c2.x, y: c2.y, z: c2.z }, true) })) : null)));
  if (!chronik.length) $('bm-chronik').append(el('li', { class: 'neben', text: 'Noch keine Aufträge.' }));
  const wer = $('bm-wer');
  const alt = wer.value;
  wer.replaceChildren(el('option', { value: '', text: 'Baumeister (ohne Spieler)' }),
    ...vera.filter((v) => v.online).map((v) => el('option', { value: v.besitzer, text: v.name + ' von ' + v.besitzer })));
  if ([...wer.options].some((o) => o.value === alt)) wer.value = alt;
}

$('bm-vorschläge').replaceChildren(...VORSCHLÄGE.map((v) => el('button', { type: 'button', class: 'klein leise', text: v, onclick: () => { $('bm-text').value = v; $('bm-text').focus(); } })));

$('bm-platzieren').addEventListener('click', () => {
  karte.platzieren = !karte.platzieren;
  $('bm-platzieren').textContent = karte.platzieren ? 'Jetzt auf die Karte klicken … (Esc bricht ab)' : 'Bauauftrag: Ort auf der Karte wählen …';
  $('karte').classList.toggle('platzieren', karte.platzieren);
  if (karte.platzieren) $('karte').focus();
});
$('bm-abbrechen').addEventListener('click', () => { karte.ziel = null; $('bm-auftrag').hidden = true; $('bm-platzieren').textContent = 'Bauauftrag: Ort auf der Karte wählen …'; planeKarte(); });
$('bm-auftrag').addEventListener('submit', (ev) => {
  ev.preventDefault();
  const z = karte.ziel;
  const auftrag = $('bm-text').value.trim();
  if (!z || !auftrag) { melde('Ort auf der Karte wählen und Auftrag eingeben.', true); return; }
  aktion(ev.submitter, async () => {
    const r = await api('baumeister/bauen', { spieler: $('bm-wer').value, welt: z.welt, x: z.x, y: 'boden', z: z.z, richtung: $('bm-richtung').value, auftrag });
    $('bm-text').value = '';
    $('bm-auftrag').hidden = true;
    $('bm-platzieren').textContent = 'Bauauftrag: Ort auf der Karte wählen …';
    karte.ziel = null;
    setTimeout(ladeBaumeister, 1500);
    return r.antwort || 'Auftrag erteilt.';
  });
});

$('ls-chat').addEventListener('submit', (ev) => {
  ev.preventDefault();
  const text = $('ls-chat-text').value.trim();
  if (!text) return;
  aktion(ev.submitter, async () => { await api('nachricht', { text }); $('ls-chat-text').value = ''; return null; });
});
