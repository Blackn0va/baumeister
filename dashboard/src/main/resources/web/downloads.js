// Link-Downloader (2026-12-14): Adresse eintragen → yt-dlp lädt auf dev01 (Video, Stream, eingebettetes Video) →
// Datei hier herunterladen. Läuft als eigene, abgeschottete Einheit (siehe Downloads.java und den Helfer).
// Nutzt die Helfer aus app.js ($, el, api, aktion, frage, melde, zeit, zahl, bytes, zustand).
// Alles vom Server geht per textContent in die Seite; die Quelladresse wird nur angezeigt, nie als Link gesetzt.
'use strict';

const dl = { timer: null, läuft: false };
const DL_ZUSTAND = { 'läuft': 'lädt', fertig: 'fertig', fehler: 'Fehler', beendet: 'beendet (angehalten oder Zeitgrenze)' };

async function ladeDownloads() {
  let d;
  try { d = await api('downloads'); } catch (e) { $('dl-stand').textContent = e.message; return; }
  $('dl-stand').textContent = bytes(d.belegt) + ' von ' + bytes(d.grenze) + ' belegt · ' + bytes(d.frei) + ' frei auf dev01';
  const auf = $('dl-aufbewahren');
  if (document.activeElement !== auf) {
    // Werte außerhalb der Auswahl (per Hand gesetzt) als eigene Option zeigen, statt still „7“ anzuzeigen.
    const v = String(d.aufbewahren_tage);
    if (![...auf.options].some((o) => o.value === v)) auf.append(el('option', { value: v, text: v + ' Tagen' }));
    auf.value = v;
  }
  const liste = $('dl-liste');
  liste.replaceChildren();
  dl.läuft = d.aufträge.some((a) => a.zustand === 'läuft');
  if (!d.aufträge.length) {
    liste.append(el('p', { class: 'neben', text: 'Noch nichts geladen.' }));
  }
  for (const a of d.aufträge) liste.append(auftragKarte(a));
  planeDownloads();
}

function auftragKarte(a) {
  const chip = el('span', { class: 'ab-chip ' + (a.zustand === 'fertig' ? 'gut' : a.zustand === 'fehler' ? 'schlecht' : a.zustand === 'läuft' ? 'läuft' : 'leise'), text: DL_ZUSTAND[a.zustand] || a.zustand });
  const kopf = el('div', { class: 'ab-kopf' }, chip, el('strong', { class: 'dl-url', text: a.url }),
    el('small', { class: 'neben', text: zeit(a.start_ms) + ' · ' + ({ beste: 'beste Qualität', 1080: 'bis 1080p', 720: 'bis 720p', audio: 'nur Ton (mp3)' }[a.art] || a.art) + (a.untertitel ? ' · Untertitel' : '') + (a.live ? ' · von Anfang' : '') + ' · ' + bytes(a.bytes) }));
  const teile = [kopf];
  if (a.zustand === 'läuft') {
    const p = typeof a.prozent === 'number' ? a.prozent : null;
    const balken = el('progress', { max: '100', 'aria-label': 'Fortschritt' });
    if (p !== null) balken.value = p;
    teile.push(el('div', { class: 'zeile' }, balken, el('small', { class: 'neben', text: (p !== null ? zahl(p, 1) + ' %' : 'startet …') + (a.tempo ? ' · ' + a.tempo : '') + (a.rest ? ' · noch ' + a.rest : '') })));
  }
  if (a.fehler || a.meldung) teile.push(el('p', { class: 'warn-text', text: a.fehler || a.meldung }));
  else if (a.zustand !== 'fertig' && a.zeile) teile.push(el('small', { class: 'neben dl-zeile', text: a.zeile }));
  for (const f of a.dateien) {
    const link = el('a', { href: '/api/downloads/datei?id=' + encodeURIComponent(a.id) + '&name=' + encodeURIComponent(f.name), download: f.name, text: '⬇ ' + f.name });
    teile.push(el('div', { class: 'zeile dl-datei' }, link, el('small', { class: 'neben', text: bytes(f.bytes) })));
  }
  const knöpfe = el('div', { class: 'zeile' });
  if (a.zustand === 'läuft') {
    knöpfe.append(el('button', { class: 'klein gefahr', text: 'Anhalten', onclick: (e) => aktion(e.target, async () => {
      const r = await api('downloads/stopp', { id: a.id }); setTimeout(ladeDownloads, 1500); return r.antwort;
    }) }));
  } else {
    knöpfe.append(el('button', { class: 'klein leise', text: 'Löschen', onclick: async (e) => {
      if (!await frage('Download löschen?', 'Die geladenen Dateien (' + bytes(a.bytes) + ') werden auf dev01 gelöscht.', 'Löschen')) return;
      aktion(e.target, async () => { const r = await api('downloads/löschen', { id: a.id }); ladeDownloads(); return r.antwort; });
    } }));
  }
  teile.push(knöpfe);
  return el('article', { class: 'karte ab-lauf' }, ...teile);
}

$('dl-form').addEventListener('submit', (ev) => {
  ev.preventDefault();
  const url = $('dl-url').value.trim();
  if (!/^https?:\/\/\S+$/i.test(url)) { melde('Bitte eine Adresse mit http:// oder https:// eintragen.', true); return; }
  aktion(ev.submitter, async () => {
    await api('downloads/start', { url, art: $('dl-art').value, minuten: $('dl-minuten').value,
      untertitel: $('dl-untertitel').checked ? '1' : '0', live: $('dl-live').checked ? '1' : '0' });
    $('dl-url').value = '';
    setTimeout(ladeDownloads, 1500);
    return 'Download gestartet.';
  });
});

$('dl-aufbewahren').addEventListener('change', (e) => {
  aktion(e.target, async () => (await api('downloads/aufbewahren', { tage: e.target.value })).antwort);
});

$('dl-aufräumen').addEventListener('click', async (e) => {
  if (!await frage('Alle fertigen Downloads löschen?', 'Löscht auf dev01 jeden Download, der nicht gerade läuft – auch angehaltene und fehlgeschlagene. Das lässt sich nicht rückgängig machen.', 'Löschen')) return;
  aktion(e.target, async () => {
    const r = await api('downloads/aufräumen', {});
    ladeDownloads();
    return r.gelöscht ? r.gelöscht + ' gelöscht, ' + bytes(r.bytes) + ' frei.' : 'Nichts zu löschen.';
  });
});

$('dl-werkzeug').addEventListener('click', async (e) => {
  if (!await frage('yt-dlp und deno aktualisieren?', 'Holt die neuesten Fassungen von GitHub. yt-dlp wird nur getauscht, wenn die Signatur der Entwickler und die Prüfsumme stimmen, deno nur bei passender Prüfsumme laut GitHub. Hilft, wenn eine Seite plötzlich nicht mehr lädt.', 'Aktualisieren')) return;
  aktion(e.target, async () => (await api('downloads/werkzeug', {})).antwort);
});

function planeDownloads() {
  clearInterval(dl.timer);
  dl.timer = setInterval(() => {
    if (zustand.reiter !== 'downloads') { clearInterval(dl.timer); dl.timer = null; return; }
    if (!document.hidden) ladeDownloads();
  }, dl.läuft ? 3000 : 20000);
}

function starteDownloads() {
  ladeDownloads();
}
