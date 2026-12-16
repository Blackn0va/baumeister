package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Wartungsmodus des Baumeister-Plugins aus Sicht des Dashboards (2026-12-16): Server für Spieler schließen, ohne ihn
 * zu stoppen – für Updates, eine Wiederherstellung, Umbauten an der Welt.
 *
 * Lesen: der Teil „wartung“ der Statusdatei des Plugins (BaumeisterLink, alle 5 s geschrieben, hier 3 s gemerkt, weil
 * die Übersicht ihn bei jedem Takt jeder offenen Seite mitliefert). Fehlt der Teil, kennt das Plugin auf dem Server
 * den Wartungsmodus noch nicht – dann wird nichts geschickt, statt dass „bm wartung …“ dort die Hilfe auslöst.
 * Schalten: über RCON mit den festen Befehlen „bm wartung an|aus|erlauben|verbieten“. Der Grund ist der einzige freie
 * Text: eine Zeile, ohne Steuer- und Farbzeichen, ohne führendes „/“, höchstens {@link #MAX_GRUND} Zeichen – sonst
 * schöbe „x\nop jemand“ einen zweiten Befehl in die Konsole (OWASP A03); das Plugin säubert ihn noch einmal.
 *
 * Bewusst keine „heikle Aktion“ (WebServer.needsConfirmation): wirkt sofort, ist mit einem Klick zurückgenommen und
 * steht im Logbuch – wie Kick und Stopp, die auch frei sind.
 *
 * Threads: von HTTP-Threads; der Zwischenspeicher ist synchronized. Fehler: Dashboard.UserError mit deutschem Text.
 */
final class Wartung {

    static final int MAX_GRUND = 80;
    private static final Logger LOG = Logger.getLogger("dashboard");

    /** Statusdatei des Plugins (BaumeisterLink.status). */
    interface Quelle {
        Map<String, Object> status() throws IOException;
    }

    interface Console {
        String run(String command) throws Dashboard.UserError;
    }

    private final Console console;
    private final Dashboard.Cache<Map<String, Object>> stand;

    Wartung(Quelle quelle, Clock clock, Console console) {
        this.console = console;
        this.stand = new Dashboard.Cache<>(clock, Duration.ofSeconds(3), () -> lies(quelle));
    }

    /**
     * Stand für die Seite: unterstützt (kennt das Plugin den Wartungsmodus?), an, grund, seit_ms, von, erlaubt,
     * abgewiesen. Nie eine Ausnahme – ohne lesbare Datei „nicht unterstützt“ mit Hinweis.
     */
    Map<String, Object> status() {
        return stand.get();
    }

    /** Aus der Statusdatei, jedes Feld mit Typ und Grenze geprüft: Die Datei schreibt ein anderer Dienst. */
    static Map<String, Object> lies(Quelle quelle) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> s;
        try {
            s = quelle.status();
        } catch (IOException e) {
            out.put("unterstützt", false);
            out.put("hinweis", e.getMessage() == null ? "Statusdatei des Plugins nicht lesbar." : e.getMessage());
            return out;
        }
        if (!(s.get("wartung") instanceof Map<?, ?> w)) {
            out.put("unterstützt", false);
            out.put("hinweis", Boolean.TRUE.equals(s.get("vorhanden"))
                    ? "Das Baumeister-Plugin auf dem Server kennt den Wartungsmodus noch nicht – erst die neue Fassung "
                            + "einspielen (MCP & KI → Ausbau)."
                    : "Das Baumeister-Plugin schreibt keine Statusdatei – läuft der Minecraft-Server?");
            return out;
        }
        out.put("unterstützt", true);
        out.put("an", Boolean.TRUE.equals(w.get("an")));
        out.put("grund", w.get("grund") instanceof String g ? Logbuch.sauber(g, 120) : "");
        out.put("seit_ms", w.get("seit_ms") instanceof Number n ? Math.max(0, n.longValue()) : 0L);
        out.put("von", w.get("von") instanceof String v ? Logbuch.sauber(v, 40) : "");
        List<String> erlaubt = new ArrayList<>();
        if (w.get("erlaubt") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof String name && Dashboard.PLAYER.matcher(name).matches() && erlaubt.size() < 50) {
                    erlaubt.add(name);
                }
            }
        }
        out.put("erlaubt", erlaubt);
        out.put("abgewiesen", w.get("abgewiesen") instanceof Number n ? Math.max(0, n.longValue()) : 0L);
        return out;
    }

    /** an [grund] · aus · erlauben &lt;name&gt; · verbieten &lt;name&gt;. Antwort des Plugins als Text. */
    String set(String aktion, String grund, String name, String by) throws Dashboard.UserError {
        String a = aktion == null ? "" : aktion.strip();
        String command = switch (a) {
            case "an" -> "bm wartung an" + grund(grund);
            case "aus" -> "bm wartung aus";
            case "erlauben", "verbieten" -> {
                String n = name == null ? "" : name.strip();
                if (!Dashboard.PLAYER.matcher(n).matches()) {
                    throw new Dashboard.UserError(400, "Ungültiger Spielername.");
                }
                yield "bm wartung " + a + " " + n;
            }
            default -> throw new Dashboard.UserError(400, "Aktion: an, aus, erlauben oder verbieten.");
        };
        Map<String, Object> s = status();
        if (!Boolean.TRUE.equals(s.get("unterstützt"))) {
            throw new Dashboard.UserError(409, String.valueOf(s.get("hinweis")));
        }
        LOG.info("dashboard | wartung | von=" + by + " aktion=" + a);
        try {
            return console.run(command).strip();
        } finally {
            stand.invalidate();
        }
    }

    /** „ <grund>“ für den Befehl oder leer (dann nimmt das Plugin „Wartungsarbeiten“). Rein, testbar. */
    static String grund(String grund) throws Dashboard.UserError {
        String g = grund == null ? "" : Rcon.stripColors(grund).strip();
        return g.isEmpty() ? "" : " " + BaumeisterLink.requireText(g, MAX_GRUND);
    }
}
