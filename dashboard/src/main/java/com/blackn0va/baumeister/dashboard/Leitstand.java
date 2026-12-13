package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Leitstand (2026-12-06): Weltkarte, Live-Ereignisse und Verlauf zusammen, plus Spielerpositionen.
 *
 * Positionen kommen über RCON („data get entity &lt;name&gt; Pos“ und „… Dimension“, Vanilla-Befehle) für die
 * Spieler, die gerade online sind – je Spieler zwei Befehle, höchstens alle 3 s, und nur wenn jemand die Karte offen
 * hat (Abfrage aus der Seite). Ohne Spieler kein einziger Befehl.
 *
 * Threads: von HTTP-Threads und dem Takt; Zwischenspeicher synchronized. Fehler: RCON-Ausfall = leere Liste.
 */
final class Leitstand {

    private static final Logger LOG = Logger.getLogger("dashboard");

    private final Dashboard dash;
    private final Clock clock;
    final Weltkarte karte;
    final Ereignisse ereignisse;
    final Metriken metriken;
    final Spielerbuch buch;
    final Spuren spuren;
    /** Tagesstände für Wochenwerte (2026-12-13); null in Tests und altem Aufbau – dann ohne Wochenwerte. */
    final Spielerstand stand;
    private List<Object> positions = List.of();
    private long positionsUntil;

    Leitstand(Dashboard dash, Clock clock, Weltkarte karte, Ereignisse ereignisse, Metriken metriken,
            Spielerbuch buch, Spuren spuren) {
        this(dash, clock, karte, ereignisse, metriken, buch, spuren, null);
    }

    Leitstand(Dashboard dash, Clock clock, Weltkarte karte, Ereignisse ereignisse, Metriken metriken,
            Spielerbuch buch, Spuren spuren, Spielerstand stand) {
        this.stand = stand;
        this.dash = dash;
        this.spuren = spuren;
        this.clock = clock;
        this.karte = karte;
        this.ereignisse = ereignisse;
        this.metriken = metriken;
        this.buch = buch;
    }

    synchronized List<Object> positions() {
        long now = clock.millis();
        if (now < positionsUntil) {
            return positions;
        }
        positionsUntil = now + 3000;
        List<Object> out = new ArrayList<>();
        Object names = dash.minecraftNow().get("spieler");
        if (names instanceof List<?> list) {
            for (Object o : list) {
                String name = String.valueOf(o);
                if (!Dashboard.PLAYER.matcher(name).matches()) {
                    continue;
                }
                try {
                    double[] pos = Weltkarte.parsePos(dash.rconCommand("data get entity " + name + " Pos"));
                    if (pos == null) {
                        continue;
                    }
                    String world = Weltkarte.parseDimension(dash.rconCommand("data get entity " + name
                            + " Dimension"), Weltkarte.mainWorld(dash.minecraftDir()));
                    out.add(Weltkarte.player(name, pos, world));
                } catch (Dashboard.UserError e) {
                    LOG.fine("dashboard | position_nicht_lesbar | spieler=" + name);
                }
            }
        }
        positions = out;
        return out;
    }

    /** Tagesbericht als Markdown (siehe Tagesbericht). */
    String bericht(java.time.LocalDate tag) {
        return Tagesbericht.build(tag, java.time.ZoneId.systemDefault(), metriken.query(clock.millis(), 2 * 1440),
                ereignisse.since(0, Ereignisse.KEEP), buch.all(), dash.overview());
    }

    /**
     * Wochenbilanz (siehe Wochenbilanz). Ohne lesbare Statusdatei des Plugins fehlen nur die Bauten – die übrige
     * Bilanz soll nicht an einem abgeschalteten Plugin hängen.
     */
    Map<String, Object> wochenbilanz() {
        long now = clock.millis();
        List<?> chronik = List.of();
        try {
            if (dash.baumeister().status().get("chronik") instanceof List<?> l) {
                chronik = l;
            }
        } catch (IOException e) {
            LOG.fine("dashboard | wochenbilanz_ohne_chronik | grund=" + e.getMessage());
        }
        List<Map<String, Object>> alle = buch.all();
        return Wochenbilanz.build(now, java.time.ZoneId.systemDefault(),
                metriken.since(now - (Wochenbilanz.TAGE + 1) * 86_400_000L), alle, chronik,
                ereignisse.since(0, Ereignisse.KEEP), woche(alle));
    }

    /** Wochenwerte aller Spieler aus den Tagesständen; null ohne Stände. */
    Map<String, Object> woche(List<Map<String, Object>> alle) {
        return stand == null ? null : stand.zeitraum(heute(), alle, Wochenbilanz.TAGE);
    }

    /** Wochenwerte eines Spielers fürs Profil; null ohne Stände oder unbekannte Kennung. */
    Map<String, Object> spielerWoche(String uuid) {
        if (stand == null) {
            return null;
        }
        return buch.all().stream().filter(p -> uuid != null && uuid.equals(p.get("uuid"))).findFirst()
                .map(p -> stand.spieler(heute(), p, Wochenbilanz.TAGE)).orElse(null);
    }

    private java.time.LocalDate heute() {
        return java.time.Instant.ofEpochMilli(clock.millis()).atZone(java.time.ZoneId.systemDefault()).toLocalDate();
    }

    /** Einmal am Tag den Stand des Spielerbuchs merken (aus dem Minutentakt; liest das Buch nur, wenn nötig). */
    void merkeStand() {
        if (stand == null || !stand.braucht(heute())) {
            return;
        }
        try {
            stand.merke(heute(), buch.all());
        } catch (IOException e) {
            LOG.warning("dashboard | spielerstand_speichern_fehler | grund=" + e.getMessage());
        }
    }

    /** Einmal je Minute aus dem Takt: Rechner- und Minecraft-Werte in den Verlauf. */
    void sampleMinute() {
        Map<String, Object> host = dash.stats().snapshot();
        Map<String, Object> mc = dash.minecraftNow();
        double cpu = ((Number) host.get("cpu_prozent")).doubleValue();
        long total = ((Number) host.get("ram_gesamt")).longValue();
        long avail = ((Number) host.get("ram_verfügbar")).longValue();
        double ram = total > 0 && avail >= 0 ? 100.0 * (total - avail) / total : -1;
        double players = mc.get("online") instanceof Number n ? n.doubleValue() : -1;
        double tps = mc.get("tps") instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Number n
                ? n.doubleValue() : -1;
        metriken.record(new Metriken.Point(clock.millis(), cpu, ram, players, tps));
        merkeStand();
    }

    /**
     * Alle 15 s aus dem Takt: Positionen in die Spur. Ohne Spieler online kein einziger RCON-Befehl (positions()
     * fragt nur Namen ab, die der Statusping liefert), mit Spielern zwei Befehle je Spieler – derselbe Zwischenspeicher
     * wie die Karte, eine offene Karte kostet also nichts extra.
     */
    void sampleTrail() {
        Object online = dash.minecraftNow().get("online");
        if (online instanceof Number n && n.intValue() > 0) {
            spuren.record(clock.millis(), positions());
        }
    }

    void saveMetrics() {
        try {
            metriken.save();
        } catch (IOException e) {
            LOG.warning("dashboard | metriken_speichern_fehler | grund=" + e.getMessage());
        }
        try {
            spuren.save();
        } catch (IOException e) {
            LOG.warning("dashboard | spuren_speichern_fehler | grund=" + e.getMessage());
        }
    }
}
