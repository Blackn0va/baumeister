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
  const liste = (d.spieler || []).filter((p) => !$('sz-filter').value || p.name.toLowerCase().includes($('sz-filter').value.toLowerCase()));
  $('sz-stand').textContent = 'letzte ' + d.stunden + ' h · ausgewertet ' + zeit(d.zeit_ms) + ' in ' + d.dauer_ms + ' ms · ' + (d.spieler || []).length + ' Spieler';
  const max = Math.max(1, ...liste.map((p) => p.abgebaut + p.gesetzt));
  box.replaceChildren(...liste.map((p) => spielerKarte(p, d.stunden, max)));
  if (!liste.length) box.append(el('p', { class: 'neben', text: 'Keine Änderungen durch Spieler in diesem Zeitraum.' }));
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
  return el('article', { class: 'karte sz-karte' },
    el('div', { class: 'sz-kopf' },
      el('span', { class: 'ls-avatar', text: p.name.replace(/^\./, '').slice(0, 1).toUpperCase() }),
      el('span', { class: 'ls-wer' }, el('strong', { text: p.name }), el('small', { class: 'neben', text: 'zuletzt ' + zeit(p.zuletzt_ms) })),
      el('span', { class: 'ls-tun' },
        el('button', { class: 'klein gefahr', text: 'Zurücksetzen', onclick: zurück('rollback') }),
        el('button', { class: 'klein leise', text: 'Wiederherstellen', onclick: zurück('restore') }),
        // Kicken/Bannen über die vorhandene Spieler-Aktion (app.js spieler(): Bann fragt nach).
        el('button', { class: 'klein leise', text: 'Kicken', title: 'Vom Server werfen (kann gleich wieder rein)', onclick: (e) => spieler(e.target, 'kick', p.name) }),
        el('button', { class: 'klein leise', text: 'Bannen', title: 'Dauerhaft aussperren (aufheben unter Server & Spieler: pardon)', onclick: (e) => spieler(e.target, 'ban', p.name) }))),
    balken,
    el('div', { class: 'sz-werte' }, ...zeilen),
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
