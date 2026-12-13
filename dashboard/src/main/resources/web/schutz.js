// Grief-Wache (2026-12-09): CoreProtect-Auswertung je Spieler (Plugin: BlockLogReport → Schutz.java), Zurücksetzen
// und Wiederherstellen. Nutzt die Helfer aus app.js ($, el, api, aktion, frage, melde, zeit, zustand, wechsle) und
// zeigeSpieler/karte aus leitstand.js. Alles vom Server geht per textContent in die Seite.
'use strict';

const sz = { daten: null, warte: null };

async function ladeSchutz() {
  let d;
  try { d = await api('schutz'); } catch (e) { return; }
  sz.daten = d;
  zeichneSchutz();
}

function zeichneSchutz() {
  const d = sz.daten;
  const box = $('sz-liste');
  if (!d || !d.vorhanden) {
    $('sz-stand').textContent = 'noch nicht ausgewertet';
    box.replaceChildren(el('p', { class: 'neben', text: 'Zeitraum wählen und „Auswerten“ drücken.' }));
    return;
  }
  if (d.fehler) {
    $('sz-stand').textContent = 'Fehler';
    box.replaceChildren(el('p', { class: 'warn-text', text: 'Auswertung fehlgeschlagen: ' + d.fehler }));
    return;
  }
  const nurAuffällig = $('sz-zeigen').value === 'auffällig';
  const liste = (d.spieler || []).filter((p) => (!$('sz-filter').value || p.name.toLowerCase().includes($('sz-filter').value.toLowerCase()))
    && (!nurAuffällig || p.stufe === 'verdächtig' || p.stufe === 'beobachten'));
  $('sz-stand').textContent = 'letzte ' + d.stunden + ' h · ausgewertet ' + zeit(d.zeit_ms) + ' in ' + d.dauer_ms + ' ms · ' + (d.spieler || []).length + ' Spieler';
  zeichneSzZusammenfassung(d);
  const max = Math.max(1, ...liste.map((p) => p.abgebaut + p.gesetzt));
  box.replaceChildren(...liste.map((p) => spielerKarte(p, d.stunden, max)));
  if (!liste.length) box.append(el('p', { class: 'neben', text: nurAuffällig && (d.spieler || []).length ? 'Niemand auffällig – gut so.' : 'Keine Änderungen durch Spieler in diesem Zeitraum.' }));
}

// Einschätzung (2026-12-13): Stufen und Gründe rechnet der Server (Schutz.bewerten) mit denselben Regeln wie der
// Grief-Alarm. Die Seite zählt nur zusammen und färbt.
const SZ_STUFE = { 'verdächtig': ['schlecht', 'verdächtig'], beobachten: ['warn', 'beobachten'], 'unauffällig': ['gut', 'unauffällig'], vertraut: ['leise', 'vertraut'] };

function zeichneSzZusammenfassung(d) {
  const z = d.zusammenfassung || {};
  const box = $('sz-zusammenfassung');
  const teile = Object.entries(SZ_STUFE).filter(([k]) => z[k]).map(([k, [art, wort]]) => el('span', { class: 'sz-chip ' + art }, el('b', { text: String(z[k]) }), ' ' + wort));
  box.replaceChildren(...teile);
  if (d.grenze_je_stunde) box.append(el('small', { class: 'neben', text: 'Verdächtig ab ' + d.grenze_je_stunde.toLocaleString('de-DE') + ' abgebauten Blöcken je Stunde (Grenze des Grief-Alarms, einstellbar unter Automatik).' }));
  zeichneSzVerlauf(d.verlauf || []);
}

/** Säulen je Auswertung der letzten Stunde (Automatik alle 15 min); längere Zeiträume sind nicht vergleichbar. */
function zeichneSzVerlauf(verlauf) {
  const svg = $('sz-verlauf');
  const ns = 'http://www.w3.org/2000/svg';
  const mk = (tag, attrs) => { const n = document.createElementNS(ns, tag); for (const k in attrs) n.setAttribute(k, attrs[k]); return n; };
  svg.replaceChildren();
  const v = verlauf.filter((x) => x.stunden === 1).slice(-96);
  // Leertext als Absatz, nicht im SVG: preserveAspectRatio="none" zöge Schrift in die Breite.
  svg.hidden = !v.length;
  if (!v.length) {
    $('sz-verlauf-text').textContent = 'Noch keine Auswertungen der letzten Stunde – sie entstehen, sobald jemand online ist.';
    return;
  }
  const max = Math.max(1, ...v.map((x) => x.abgebaut));
  const grenze = (sz.daten && sz.daten.grenze_je_stunde) || 0;
  const w = 600 / Math.max(v.length, 12);
  v.forEach((x, i) => {
    const hh = Math.max(1, x.abgebaut / Math.max(max, grenze) * 110);
    const r = mk('rect', { x: (i * w + 1).toFixed(1), y: (118 - hh).toFixed(1), width: Math.max(1, w - 2).toFixed(1), height: hh.toFixed(1),
      class: 'sz-säule' + (grenze && x.meiste_abgebaut >= grenze ? ' hoch' : '') });
    const t = mk('title', {});
    t.textContent = zeit(x.zeit_ms) + ': ' + x.abgebaut.toLocaleString('de-DE') + ' abgebaut, ' + x.gesetzt.toLocaleString('de-DE') + ' gesetzt, ' + x.spieler + ' Spieler'
      + (x.meiste ? ' · am meisten ' + x.meiste + ' (' + x.meiste_abgebaut.toLocaleString('de-DE') + ')' : '');
    r.append(t);
    svg.append(r);
  });
  if (grenze && grenze <= Math.max(max, grenze)) {
    const y = 118 - grenze / Math.max(max, grenze) * 110;
    svg.append(mk('line', { x1: 0, x2: 600, y1: y, y2: y, class: 'lg-budget' }));
  }
  const spitze = v.reduce((a, b) => (b.abgebaut > a.abgebaut ? b : a));
  $('sz-verlauf-text').textContent = v.length + ' Auswertungen seit ' + zeit(v[0].zeit_ms) + ' · meiste: ' + spitze.abgebaut.toLocaleString('de-DE')
    + ' Blöcke am ' + zeit(spitze.zeit_ms) + (spitze.meiste ? ' (vor allem ' + spitze.meiste + ')' : '') + ' · gestrichelt: Grenze je Spieler';
}

function spielerKarte(p, stunden, max) {
  const zahl2 = (n) => n.toLocaleString('de-DE');
  const balken = el('div', { class: 'sz-balken' });
  const ab = el('i', { class: 'ab' });
  const ge = el('i', { class: 'ge' });
  ab.style.width = (p.abgebaut / max * 100).toFixed(1) + '%';
  ge.style.width = (p.gesetzt / max * 100).toFixed(1) + '%';
  balken.append(ab, ge);
  const zeilen = [['abgebaut', p.abgebaut], ['gesetzt', p.gesetzt], ['benutzt', p.benutzt], ['aus Kisten', p.genommen], ['in Kisten', p.hineingelegt], ['getötet', p['getötet']]]
    .filter(([, n]) => n > 0).map(([t, n]) => el('span', { class: 'sz-wert' }, el('b', { text: zahl2(n) }), ' ' + t));
  const orte = (p.orte || []).map((o) => el('button', { class: 'klein leise', title: 'Im Leitstand zeigen', text: '◎ ' + o.welt + ' ' + o.x + ' / ' + o.z + ' · ' + zahl2(o.anzahl), onclick: () => {
    wechsle('leitstand');
    karte.markierung = { welt: o.welt, cx: o.x >> 4, cz: o.z >> 4, text: p.name + ': ' + zahl2(o.anzahl) + ' Änderungen' };
    setTimeout(() => zeigeSpieler({ name: p.name, welt: o.welt, x: o.x, y: 64, z: o.z }, true), 300);
  } }));
  const zurück = (art) => async (e) => {
    const wort = art === 'rollback' ? 'zurücksetzen' : 'wiederherstellen';
    if (!await frage('Änderungen von ' + p.name + ' ' + wort + '?', art === 'rollback'
      ? 'CoreProtect setzt ALLE Block- und Kistenänderungen von ' + p.name + ' aus den letzten ' + stunden + ' Stunden in allen Welten zurück. Rückgängig machen geht mit „Wiederherstellen“.'
      : 'CoreProtect stellt die zuvor zurückgesetzten Änderungen von ' + p.name + ' aus den letzten ' + stunden + ' Stunden wieder her.', art === 'rollback' ? 'Zurücksetzen' : 'Wiederherstellen')) return;
    aktion(e.target, async () => {
      const r = await api('schutz/zurücksetzen', { aktion: art, spieler: p.name, stunden: String(stunden) });
      // CoreProtect antwortet über RCON nicht mit dem Ergebnis – nach ein paar Sekunden neu auswerten.
      clearTimeout(sz.warte);
      sz.warte = setTimeout(() => werteAus(String(stunden)), 6000);
      return r.antwort;
    });
  };
  const [art, wort] = SZ_STUFE[p.stufe] || ['leise', ''];
  const gründe = p['gründe'] || [];
  return el('article', { class: 'karte sz-karte ' + art },
    el('div', { class: 'sz-kopf' },
      el('span', { class: 'ls-avatar', text: p.name.replace(/^\./, '').slice(0, 1).toUpperCase() }),
      el('span', { class: 'ls-wer' }, el('strong', null, p.name, wort ? el('span', { class: 'sz-chip ' + art, text: wort }) : null),
        el('small', { class: 'neben', text: 'zuletzt ' + zeit(p.zuletzt_ms) + (p.je_stunde != null ? ' · ≈ ' + p.je_stunde.toLocaleString('de-DE') + ' abgebaut je Stunde' : '') })),
      el('span', { class: 'ls-tun' },
        el('button', { class: 'klein gefahr', text: 'Zurücksetzen', onclick: zurück('rollback') }),
        el('button', { class: 'klein leise', text: 'Wiederherstellen', onclick: zurück('restore') }),
        // Kicken/Bannen über die vorhandene Spieler-Aktion (app.js spieler(): Bann fragt nach).
        el('button', { class: 'klein leise', text: 'Kicken', title: 'Vom Server werfen (kann gleich wieder rein)', onclick: (e) => spieler(e.target, 'kick', p.name) }),
        el('button', { class: 'klein leise', text: 'Bannen', title: 'Dauerhaft aussperren (aufheben unter Server & Spieler: pardon)', onclick: (e) => spieler(e.target, 'ban', p.name) }))),
    balken,
    el('div', { class: 'sz-werte' }, ...zeilen),
    gründe.length ? el('ul', { class: 'sz-gründe' }, ...gründe.map((g) => el('li', { text: g }))) : null,
    p.vorschlag ? el('p', { class: 'sz-vorschlag' }, el('strong', { text: 'Vorschlag: ' }), p.vorschlag) : null,
    orte.length ? el('div', { class: 'sz-orte' }, el('small', { class: 'neben', text: 'Meiste Änderungen:' }), ...orte) : null);
}

async function werteAus(stunden) {
  const vorher = sz.daten && sz.daten.zeit_ms;
  try { await api('schutz/auswerten', { stunden }); } catch (e) { melde(e.message, true); return; }
  // Das Plugin rechnet im Hintergrund (7 Tage ≈ 0,5 s auf dev01) – bis zu 15 s auf die neue Datei warten.
  for (let i = 0; i < 30; i++) {
    await new Promise((r) => setTimeout(r, 500));
    let d;
    try { d = await api('schutz'); } catch (e) { continue; }
    if (d.vorhanden && d.zeit_ms !== vorher) { sz.daten = d; zeichneSchutz(); return; }
  }
  melde('Keine neue Auswertung – läuft der Server?', true);
}

$('sz-form').addEventListener('submit', (ev) => {
  ev.preventDefault();
  aktion(ev.submitter, async () => { await werteAus($('sz-stunden').value); return null; });
});
$('sz-filter').addEventListener('input', zeichneSchutz);
$('sz-zeigen').addEventListener('change', zeichneSchutz);
