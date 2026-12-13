// Wochenbilanz (2026-12-13): die letzten 7 Tage mit Auszeichnungen (Server: Wochenbilanz.java). Nutzt die Helfer aus
// app.js ($, el, api, aktion, melde, wechsle, zahl, zeigeProfil). Alles vom Server – Spielernamen vor allem – geht
// per textContent in die Seite; Balkenhöhen setzt das Skript über element.style (CSSOM), das erlaubt die CSP
// (style-src 'self') im Gegensatz zu style-Attributen im HTML.
'use strict';

const bz = { daten: null };

async function ladeBilanz() {
  let d;
  try { d = await api('wochenbilanz'); } catch (e) { return; }
  bz.daten = d;
  zeichneBilanz();
}

function bilanzWann(ms) {
  if (!ms) return '–';
  return new Date(ms).toLocaleString('de-DE', { weekday: 'short', day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' });
}

function bilanzDatum(iso) {
  // „2026-12-07“ → „07.12.“ ohne Date-Umweg: new Date('JJJJ-MM-TT') wäre UTC und könnte einen Tag verrutschen.
  const t = String(iso).split('-');
  return t.length === 3 ? t[2] + '.' + t[1] + '.' : String(iso);
}

function zeichneBilanz() {
  const d = bz.daten;
  if (!d) return;
  $('bz-zeitraum').textContent = bilanzDatum(d.von) + ' bis ' + bilanzDatum(d.bis) + ' · ' + zahl(d.gemessen_min / 60, 0) + ' h gemessen';
  const kachel = (id, wert, text, art) => {
    $(id).textContent = wert;
    $(id).className = art || '';
    $(id + '-text').textContent = text;
  };
  kachel('bz-stunden', zahl(d.spielerstunden, 1), d.minuten_mit_spielern ? 'an ' + zahl(d.minuten_mit_spielern / 60, 1) + ' h war jemand da' : 'niemand online');
  kachel('bz-spitze', String(d.spitze), d.spitze ? bilanzWann(d.spitze_ms) : '–');
  kachel('bz-aktiv', String(d.aktive_anzahl), d.neue_spieler.length ? 'davon neu: ' + d.neue_spieler.join(', ') : 'Spieler mit Besuch');
  kachel('bz-antwort', d.antwort_prozent < 0 ? '–' : zahl(d.antwort_prozent, 1) + ' %', 'der gemessenen Minuten',
    d.antwort_prozent < 0 ? '' : d.antwort_prozent >= 99 ? 'gut' : d.antwort_prozent < 95 ? 'schlecht' : '');
  kachel('bz-tps', d.tps_mit_spielern < 0 ? '–' : zahl(d.tps_mit_spielern, 1), d.schlechteste_stunde.tps != null
    ? 'tiefste Stunde ' + zahl(d.schlechteste_stunde.tps, 1) + ' (' + bilanzWann(d.schlechteste_stunde.zeit_ms) + ')' : 'mit Spielern online',
    d.tps_mit_spielern < 0 ? '' : d.tps_mit_spielern >= 19 ? 'gut' : d.tps_mit_spielern < 15 ? 'schlecht' : '');
  const bau = d.bauten || {};
  kachel('bz-bauten', String(bau.anzahl || 0), (bau['blöcke'] || 0).toLocaleString('de-DE') + ' Blöcke' + (bau.mit_claude ? ', ' + bau.mit_claude + ' mit Claude' : '')
    + (bau['fleißigster'] ? ' · meist ' + bau['fleißigster'] : ''));

  // Tage als Säulen: Höhe = Spielerstunden, Zahl darüber, Wochentag darunter.
  const max = Math.max(0.1, ...d.tage.map((t) => t.spielerstunden));
  $('bz-tage').replaceChildren(...d.tage.map((t) => {
    const säule = el('i', { class: t.datum === d.lebhaftester_tag ? 'spitze' : '' });
    säule.style.height = Math.max(2, t.spielerstunden / max * 100).toFixed(1) + '%';
    const titel = t.datum + ': ' + zahl(t.spielerstunden, 1) + ' Spielerstunden, höchstens ' + t.spitze + ' gleichzeitig'
      + (t.tps_mittel >= 0 ? ', TPS ' + zahl(t.tps_mittel, 1) : '') + (t.gemessen_min ? '' : ' (keine Messung)');
    return el('div', { class: 'bz-tag' + (t.gemessen_min ? '' : ' leer'), title: titel },
      el('small', { text: t.spielerstunden ? zahl(t.spielerstunden, 1) : '' }),
      el('div', { class: 'bz-säule' }, säule),
      el('span', { text: t.wochentag }), el('small', { class: 'neben', text: bilanzDatum(t.datum) }));
  }));

  const preise = d.auszeichnungen || [];
  $('bz-preise').replaceChildren(...preise.map((p) => el('div', { class: 'bz-preis ' + p.art },
    el('span', { class: 'bz-symbol', text: p.symbol }),
    el('span', {}, el('strong', { text: p.titel }), el('small', { class: 'neben', text: p.text })))));
  if (!preise.length) $('bz-preise').append(el('p', { class: 'neben', text: 'Diese Woche noch keine – vielleicht ja morgen.' }));

  // Woche aus den Tagesständen (2026-12-13): Spielzeit dieser Woche statt „gesamt“, Ranglisten, Vergleich zur Vorwoche.
  const wo = d.woche || {};
  $('bz-spieler-info').textContent = wo.vorhanden ? 'nach Spielzeit dieser Woche' : 'nach Spielzeit gesamt';
  $('bz-rl-seit').textContent = wo.vorhanden ? 'seit ' + bilanzDatum(wo.seit) + (wo['vollständig'] ? '' : ' (noch keine volle Woche)') : '';
  zeichneRanglisten($('bz-ranglisten'), wo.vorhanden ? wo.ranglisten : {}, 'Ab morgen: Das Dashboard merkt sich einmal am Tag den Stand jedes Spielers und zeigt dann, wer diese Woche am meisten gespielt, abgebaut und erkundet hat.');
  if (wo.vorhanden && wo.summe) {
    let t = 'laut Spielstatistik ' + zahl(wo.summe.spielzeit_s / 3600, 1) + ' h';
    if (wo.vorher_spielzeit_s != null && wo.vorher_spielzeit_s > 0) {
      const p = Math.round((wo.summe.spielzeit_s - wo.vorher_spielzeit_s) / wo.vorher_spielzeit_s * 100);
      t += ' · Vorwoche ' + zahl(wo.vorher_spielzeit_s / 3600, 1) + ' h (' + (p > 0 ? '+' : '') + p + ' %)';
    }
    $('bz-stunden-text').textContent += ' · ' + t;
  }
  const spieler = d.aktive_spieler || [];
  $('bz-spieler').replaceChildren(...spieler.map((p, i) => el('li', {},
    el('span', { class: 'bz-platz', text: String(i + 1) }),
    el('span', { class: 'ls-wer' }, el('strong', { text: p.name }), el('small', { class: 'neben', text: 'zuletzt ' + bilanzWann(p.zuletzt_ms)
      + (p.woche_s != null ? ' · diese Woche ' + dauerLang(p.woche_s) : '') + ' · gesamt ' + dauerLang(p.spielzeit_s) })),
    p.uuid ? el('span', { class: 'ls-tun' }, el('button', { class: 'klein leise', text: 'Profil', onclick: () => { wechsle('spielerbuch'); zeigeProfil(p.uuid); } })) : null)));
  if (!spieler.length) $('bz-spieler').append(el('li', { class: 'neben', text: 'Diese Woche war niemand da.' }));

  const tipps = [];
  if (d.ruhigste_stunde >= 0) {
    tipps.push(el('li', {}, el('strong', { text: 'Ruhigste Stunde: ' + String(d.ruhigste_stunde).padStart(2, '0') + ':00 Uhr' }),
      el('small', { class: 'neben', text: ' – dort stört ein täglicher Neustart am wenigsten. ' }),
      el('button', { class: 'klein leise', text: 'Zur Automatik', onclick: () => wechsle('automatik') })));
  }
  if (d['längste_stille'] && d['längste_stille'].minuten) {
    tipps.push(el('li', {}, el('strong', { text: 'Längste Zeit ohne Antwort: ' + d['längste_stille'].minuten + ' min' }),
      el('small', { class: 'neben', text: ' ab ' + bilanzWann(d['längste_stille'].ab_ms) + ' – geplanter Neustart oder Absturz? ' }),
      el('button', { class: 'klein leise', text: 'Fehlerbild', onclick: () => wechsle('fehlerbild') })));
  }
  if (d.schlechteste_stunde.tps != null && d.schlechteste_stunde.tps < 18) {
    tipps.push(el('li', {}, el('strong', { text: 'Ruckeln am ' + bilanzWann(d.schlechteste_stunde.zeit_ms) }),
      el('small', { class: 'neben', text: ' – ' + zahl(d.schlechteste_stunde.tps, 1) + ' TPS im Mittel dieser Stunde. ' }),
      el('button', { class: 'klein leise', text: 'Leistung', onclick: () => wechsle('leistung') })));
  }
  if (d.ram_spitze >= 90) {
    tipps.push(el('li', {}, el('strong', { text: 'Arbeitsspeicher bis ' + zahl(d.ram_spitze, 0) + ' %' }),
      el('small', { class: 'neben', text: ' – knapp; Sichtweite oder Spielerzahl prüfen.' })));
  }
  $('bz-tipps').replaceChildren(...tipps);
  if (!tipps.length) $('bz-tipps').append(el('li', { class: 'neben', text: 'Nichts Auffälliges – eine ruhige, runde Woche.' }));
}

$('bz-neu').addEventListener('click', (ev) => aktion(ev.target, async () => { await ladeBilanz(); return 'Neu berechnet.'; }));
$('bz-notiz').addEventListener('click', (ev) => aktion(ev.target, async () => {
  const r = await api('wochenbilanz/notiz', {});
  return 'Als Notiz gespeichert: ' + (r.projekt || 'dev01') + ' / ' + (r.name || 'Wochenbilanz');
}));
