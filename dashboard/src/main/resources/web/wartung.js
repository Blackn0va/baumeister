// Wartungsmodus (2026-12-16): Server für Spieler schließen, ohne ihn zu stoppen (Server: Wartung.java, Plugin:
// MaintenanceService). Nutzt die Helfer aus app.js ($, el, api, aktion, frage, zeit, ladeÜbersicht). Grund und Namen
// kommen vom Server und gehen per textContent in die Seite.
'use strict';

function wartungSeit(ms) {
  if (!ms) return '';
  const min = Math.max(0, Math.floor((Date.now() - ms) / 60000));
  return min < 1 ? 'seit eben' : min < 60 ? 'seit ' + min + ' min' : min < 2880 ? 'seit ' + Math.floor(min / 60) + ' h ' + (min % 60) + ' min'
    : 'seit ' + Math.floor(min / 1440) + ' Tagen';
}

// Aus /api/status (jeder Takt, jede Seite): Leiste oben auf allen Seiten und die Karte unter „Server & Spieler“.
// Die Leiste ist der Grund für den Umweg über die Übersicht – ein geschlossener Server soll nicht vergessen werden.
function zeigeWartung(w) {
  w = w || {};
  const an = w['unterstützt'] && w.an;
  $('wartungsleiste').hidden = !an;
  if (an) {
    $('wartungstext').textContent = 'Wartungsmodus ' + wartungSeit(w.seit_ms) + ': ' + (w.grund || 'Wartungsarbeiten')
      + ' – Spieler können nicht beitreten' + (w.abgewiesen ? ' (' + w.abgewiesen + ' abgewiesen)' : '') + '.';
  }
  $('wt-hinweis').hidden = !!w['unterstützt'];
  $('wt-hinweis').textContent = w['unterstützt'] ? '' : (w.hinweis || 'Wartungsmodus nicht verfügbar.');
  for (const id of ['wt-grund', 'wt-an', 'wt-name', 'wt-erlauben-knopf']) $(id).disabled = !w['unterstützt'];
  $('wt-stand').textContent = !w['unterstützt'] ? '–' : an
    ? 'An ' + wartungSeit(w.seit_ms) + (w.von ? ', eingeschaltet von ' + w.von : '') + ' – ' + (w.grund || '')
      + ' · ' + (w.abgewiesen || 0) + ' Verbindungen abgewiesen'
    : 'Aus – Spieler können beitreten.';
  $('wt-stand').className = an ? 'hinweis' : 'neben';
  $('wt-an').textContent = an ? 'Grund ändern' : 'Wartung einschalten';
  $('wt-aus').hidden = !an;
  const liste = w.erlaubt || [];
  $('wt-erlaubt').replaceChildren(...liste.map((n) => el('li', null, n + ' ',
    el('button', { class: 'klein leise', text: '✕', title: n + ' von der Liste nehmen', onclick: (ev) => wartung(ev.target, { aktion: 'verbieten', name: n }) }))));
  if (w['unterstützt'] && !liste.length) $('wt-erlaubt').append(el('li', { class: 'neben', text: 'nur Operatoren' }));
}

async function wartung(knopf, felder) {
  await aktion(knopf, async () => {
    const r = await api('wartung', felder);
    ladeÜbersicht();
    // Das Plugin schreibt seinen Stand alle 5 s in die Statusdatei – danach noch einmal nachsehen.
    setTimeout(ladeÜbersicht, 6000);
    return r.antwort || 'Erledigt.';
  });
}

$('wt-formular').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  const läuft = !$('wt-aus').hidden;
  if (!läuft && !await frage('Wartungsmodus einschalten?', 'Alle Spieler ohne Zugang werden sofort getrennt, neue Verbindungen '
    + 'abgewiesen – auch nach einem Neustart, bis du die Wartung beendest.', 'Ja, einschalten')) return;
  await wartung(ev.submitter, { aktion: 'an', grund: $('wt-grund').value.trim() });
});
$('wt-aus').addEventListener('click', (ev) => wartung(ev.target, { aktion: 'aus' }));
$('wartung-beenden').addEventListener('click', (ev) => wartung(ev.target, { aktion: 'aus' }));
$('wt-erlauben').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  await wartung(ev.submitter, { aktion: 'erlauben', name: $('wt-name').value.trim() });
  $('wt-name').value = '';
});
