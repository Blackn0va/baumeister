// Logbuch (2026-12-16): wer hat wann was am Server getan (Server: Logbuch.java). Nutzt die Helfer aus app.js
// ($, el, api, aktion, zeit, bytes). Alles vom Server – Namen, Befehle, Meldungen – geht per textContent in die
// Seite: Im Logbuch stehen Konsolenbefehle und Spielernamen, also Text, den andere bestimmen.
'use strict';

const LB_WEG = { web: 'Dashboard', mcp: 'MCP', automatik: 'Automatik', system: 'System' };
const LB_ERGEBNIS = { ok: ['ok', 'ok'], abgelehnt: ['abgelehnt', 'warn'], 'störung': ['Störung', 'fehler'], fehler: ['Fehler', 'fehler'] };
let lbTimer = null;

async function ladeLogbuch() {
  const q = new URLSearchParams({ anzahl: '200' });
  const suche = $('lb-suche').value.trim();
  if (suche) q.set('suche', suche);
  if ($('lb-weg').value) q.set('weg', $('lb-weg').value);
  if ($('lb-auffällig').checked) q.set('auffällig', 'ja');
  let d;
  try { d = await api('logbuch?' + q.toString()); } catch (e) { return; }
  zeigeLogbuch(d);
}

function zeigeLogbuch(d) {
  const s = d.stand || {};
  $('lb-stand').textContent = (s.gesamt || 0).toLocaleString('de-DE') + ' Einträge'
    + (s['auffällig_24h'] ? ' · ' + s['auffällig_24h'] + ' abgelehnt oder gescheitert in 24 h' : '');
  // Zwei Dinge gehören über die Tabelle, nicht in eine Fußnote: Die Datei wurde verändert, oder sie lässt sich
  // nicht schreiben – dann stimmt das Logbuch nicht mehr mit dem überein, was geschehen ist.
  const warnung = [s.lade_befund ? 'Beim Start aufgefallen: ' + s.lade_befund : '',
    s.schreibfehler ? 'Das Logbuch lässt sich nicht schreiben (' + s.schreibfehler + ') – neue Einträge stehen nur im Speicher.' : '']
    .filter(Boolean).join(' · ');
  $('lb-warnung').textContent = warnung;
  $('lb-warnung').hidden = !warnung;
  const tb = $('lb-tabelle');
  tb.replaceChildren(...(d['einträge'] || []).map((e) => {
    const [wort, art] = LB_ERGEBNIS[e.ergebnis] || [e.ergebnis, 'fehler'];
    return el('tr', null,
      el('td', { text: zeit(e.zeit_ms) }),
      el('td', null, el('code', { text: e.aktion }), e.details ? el('small', { class: 'lb-details', text: e.details }) : null),
      el('td', null, el('span', { class: 'marke-status ' + art, text: wort }),
        e.gespeichert === false ? el('small', { class: 'lb-details', text: 'nicht gespeichert' }) : null,
        e.meldung ? el('small', { class: 'lb-details', text: e.meldung }) : null),
      el('td', { text: e.wer }),
      el('td', null, el('span', { class: 'projekt-marke', text: LB_WEG[e.weg] || e.weg })));
  }));
  if (!(d['einträge'] || []).length) {
    tb.append(el('tr', null, el('td', { colspan: '5', class: 'neben', text: s.gesamt ? 'Nichts gefunden.' : 'Noch keine Einträge.' })));
  }
  const gezeigt = (d['einträge'] || []).length;
  $('lb-fuß').textContent = (d.treffer > gezeigt ? gezeigt + ' von ' + d.treffer + ' Treffern · ' : '')
    + 'durchsucht werden die letzten ' + (s.im_speicher || 0).toLocaleString('de-DE') + ' Einträge'
    + (s['älteste_ms'] ? ' (seit ' + zeit(s['älteste_ms']) + ')' : '') + ' · Datei ' + bytes(s.datei_bytes || 0)
    + ' · Kettenkopf Nr. ' + (s.kopf_nr || 0) + ' · ' + (s.kopf_hash || '');
}

function zeigeKette(k) {
  const p = $('lb-kette');
  p.hidden = false;
  p.className = k.ok ? 'neben lb-kette-ok' : 'hinweis';
  p.textContent = k.ok
    ? 'Kette lückenlos: ' + k['einträge'].toLocaleString('de-DE') + ' Einträge in ' + k.dateien + (k.dateien === 1 ? ' Datei' : ' Dateien')
      + (k.erste_nr > 1 ? ' (ab Nr. ' + k.erste_nr + ', Älteres ist aufgeräumt)' : '') + ', Kopf Nr. ' + k.kopf_nr + ' · ' + k.kopf_hash
      + '. Gegenprobe außerhalb des Dashboards: journalctl -u baumeister-dashboard -g logbuch_anker'
    : 'Kette unterbrochen – ' + k.grund + '. Die Datei wurde verändert oder beschädigt; was davor steht, ist geprüft.';
}

$('lb-prüfen').addEventListener('click', (ev) => aktion(ev.target, async () => {
  zeigeKette((await api('logbuch/prüfen')).kette);
  return null;
}));
$('lb-neu').addEventListener('click', (ev) => aktion(ev.target, async () => { await ladeLogbuch(); return null; }));
$('lb-suche').addEventListener('input', () => {
  // Erst suchen, wenn kurz nicht getippt wird – jede Taste wäre sonst eine Anfrage.
  clearTimeout(lbTimer);
  lbTimer = setTimeout(ladeLogbuch, 300);
});
$('lb-weg').addEventListener('change', ladeLogbuch);
$('lb-auffällig').addEventListener('change', ladeLogbuch);
