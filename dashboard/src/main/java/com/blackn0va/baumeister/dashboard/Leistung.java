package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Leistung aus Sicht des Plugins (2026-12-09): plugins/Baumeister/dashboard-leistung.json, die das Plugin alle 5 s
 * schreibt (DashboardPerformance) – Tickwerte der letzten Minute, Heap, je Welt Chunks/Objekte/Spieler, die Chunks
 * mit den meisten Objekten. Dazu ein Verlauf der letzten Stunde, den das Dashboard selbst mitschreibt (poll alle 5 s,
 * nur im Speicher: nach einem Neustart des Dashboards beginnt er leer – der Tagesverlauf steht in Metriken).
 *
 * Vorher kannte das Dashboard nur die TPS über RCON. Ob ein Lag von zu vielen Objekten an einer Stelle kommt (Farm,
 * liegengebliebene Gegenstände nach einem Bau) oder vom Weltbau, sah man nur im Spiel mit /bm leistung.
 *
 * Eingriff: Gegenstände (nur minecraft:item) in einem Hotspot-Chunk entfernen, über RCON mit festem Befehl. Welt und
 * Dimension kommen aus der Datei des Plugins und werden trotzdem geprüft, ebenso die Chunk-Zahlen – ein freier Text
 * käme nie in die Konsole (OWASP A03, wie BaumeisterLink).
 *
 * Threads: poll() im Takt des Dashboards, status()/clearItems() aus HTTP-Threads – alles über this synchronisiert.
 * Fehler: unlesbare Datei = „vorhanden: false“ mit Grund; Eingriffe werfen Dashboard.UserError.
 */
final class Leistung {

    static final String FILE = "plugins/Baumeister/dashboard-leistung.json";
    static final int MAX_FILE = 64 * 1024;
    /** 720 Proben à 5 s = 1 h. */
    static final int HISTORY = 720;
    /** Älter als das: Plugin schreibt nicht mehr (Server aus oder hängt). */
    static final long STALE_S = 20;
    static final Pattern WORLD = BaumeisterLink.WORLD;
    static final Pattern DIMENSION = Pattern.compile("[a-z0-9_.-]{1,64}:[a-z0-9_./-]{1,64}");
    static final int MAX_CHUNK = 1_875_000;
    private static final Logger LOG = Logger.getLogger("dashboard");

    private final Path file;
    private final Clock clock;
    private final BaumeisterLink.Console console;
    private final ArrayDeque<double[]> history = new ArrayDeque<>();
    private Map<String, Object> current;
    private String error = "";
    private long lastStamp = -1;

    Leistung(Path minecraftDir, Clock clock, BaumeisterLink.Console console) {
        this.file = minecraftDir.resolve(FILE);
        this.clock = clock;
        this.console = console;
    }

    /** Datei lesen; neue Probe in den Verlauf, wenn das Plugin seit dem letzten Mal geschrieben hat. */
    synchronized void poll() {
        Map<String, Object> m;
        try {
            m = read();
        } catch (IOException e) {
            error = e.getMessage();
            current = null;
            return;
        }
        error = "";
        current = m;
        if (m == null) {
            return;
        }
        long stamp = num(m.get("zeit_ms"), -1);
        if (stamp <= lastStamp) {
            return;
        }
        lastStamp = stamp;
        history.addLast(sample(m));
        while (history.size() > HISTORY) {
            history.removeFirst();
        }
    }

    /** Eine Verlaufsprobe: Zeit, TPS, MSPT, MSPT max, Heap MB, Objekte, Chunks, längster Abstand. Rein, testbar. */
    static double[] sample(Map<String, Object> m) {
        Map<?, ?> t = m.get("tick") instanceof Map<?, ?> x ? x : Map.of();
        Map<?, ?> h = m.get("heap") instanceof Map<?, ?> x ? x : Map.of();
        double objects = 0;
        double chunks = 0;
        if (m.get("welten") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> w) {
                    objects += num(w.get("objekte"), 0);
                    chunks += num(w.get("chunks"), 0);
                }
            }
        }
        return new double[] {num(m.get("zeit_ms"), 0), dbl(t.get("tps")), dbl(t.get("mspt")), dbl(t.get("mspt_max")),
                num(h.get("belegt_mb"), 0), objects, chunks, dbl(t.get("abstand_max"))};
    }

    synchronized Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("vorhanden", current != null);
        if (!error.isEmpty()) {
            out.put("fehler", error);
        }
        if (current != null) {
            long age = Math.max(0, (clock.millis() - num(current.get("zeit_ms"), 0)) / 1000);
            out.put("alter_s", age);
            out.put("veraltet", age > STALE_S);
            out.put("aktuell", current);
        }
        // Als Listen: Json.write kennt keine Arrays primitiver Typen (gemessen 2026-12-09: HTTP 500 „double[]“).
        List<List<Double>> v = new ArrayList<>(history.size());
        for (double[] d : history) {
            List<Double> row = new ArrayList<>(d.length);
            for (double x : d) {
                row.add(x);
            }
            v.add(row);
        }
        out.put("verlauf", v);
        out.put("verlauf_felder", List.of("zeit_ms", "tps", "mspt", "mspt_max", "heap_mb", "objekte", "chunks",
                "abstand_max"));
        out.put("auswertung", auswertung(v));
        out.put("hinweise", hinweise(out));
        return out;
    }

    // ---------------------------------------------------------------- Einschätzung (2026-12-13)

    /** Ab so vielen Objekten in einem Chunk lohnt ein Blick – dieselbe Grenze färbt die Hotspots rot. */
    static final int HOTSPOT_VIELE = 200;
    /** Geladene Chunks je Spieler, ab denen die Sichtweite verdächtig groß ist (Sichtweite 10 ≈ 441 Chunks). */
    static final int CHUNKS_JE_SPIELER = 800;

    /**
     * Verlauf der letzten Stunde in Zahlen: MSPT-Mittel und Spitze (mit Zeitpunkt), tiefste TPS, Heap-Änderung je
     * Stunde (lineare Steigung – wächst sie stetig, ist das ein Hinweis auf ein Leck), Minuten im Verlauf. Vorher nur als
     * Kurve – „war das eben schlimm?“ musste man mit dem Zeiger ablesen. Rein, testbar.
     */
    static Map<String, Object> auswertung(List<List<Double>> v) {
        Map<String, Object> m = new LinkedHashMap<>();
        double sum = 0;
        int n = 0;
        double peak = -1;
        double peakAt = 0;
        double tpsMin = -1;
        double sx = 0;
        double sy = 0;
        double sxx = 0;
        double sxy = 0;
        int hn = 0;
        double t0 = v.isEmpty() ? 0 : v.get(0).get(0);
        for (List<Double> p : v) {
            double mspt = p.get(2);
            if (mspt >= 0) {
                sum += mspt;
                n++;
            }
            double max = p.get(3) >= 0 ? p.get(3) : mspt;
            if (max > peak) {
                peak = max;
                peakAt = p.get(0);
            }
            if (p.get(1) >= 0 && (tpsMin < 0 || p.get(1) < tpsMin)) {
                tpsMin = p.get(1);
            }
            if (p.get(4) > 0) {
                double x = (p.get(0) - t0) / 3_600_000.0;
                sx += x;
                sy += p.get(4);
                sxx += x * x;
                sxy += x * p.get(4);
                hn++;
            }
        }
        double den = hn * sxx - sx * sx;
        long minuten = v.size() < 2 ? 0 : Math.round((v.get(v.size() - 1).get(0) - t0) / 60_000.0);
        m.put("minuten", minuten);
        m.put("mspt_mittel", n == 0 ? -1 : Math.round(sum / n * 10) / 10.0);
        m.put("mspt_spitze", Math.round(peak * 10) / 10.0);
        m.put("spitze_ms", (long) peakAt);
        m.put("tps_min", tpsMin);
        // Steigung erst ab 10 Minuten Verlauf: Davor schwankt der Heap nur mit der Speicherbereinigung.
        m.put("heap_mb_je_h", hn < 2 || den == 0 || minuten < 10 ? 0L : Math.round((hn * sxy - sx * sy) / den));
        m.put("mspt_letzte_10min", fenster(v, 600_000, true));
        m.put("mspt_davor", fenster(v, 600_000, false));
        return m;
    }

    /** MSPT-Mittel der letzten {@code ms} (oder davor); -1 ohne Werte. */
    private static double fenster(List<List<Double>> v, long ms, boolean last) {
        if (v.isEmpty()) {
            return -1;
        }
        double cut = v.get(v.size() - 1).get(0) - ms;
        double sum = 0;
        int n = 0;
        for (List<Double> p : v) {
            if ((p.get(0) > cut) == last && p.get(2) >= 0) {
                sum += p.get(2);
                n++;
            }
        }
        return n == 0 ? -1 : Math.round(sum / n * 10) / 10.0;
    }

    /**
     * Konkrete Hinweise aus Momentaufnahme und Verlauf: je Eintrag stufe (schlecht/warn/info/gut), titel, text und
     * optional eine Aktion für die Seite (gegenstände = Items im Chunk entfernen, karte = Chunk zeigen, seite = andere
     * Seite öffnen). Vorher zeigte die Seite Zahlen mit Ampel; was man tun soll, stand nirgends – „TPS 16“ führte zur
     * Frage „und jetzt?“. Reihenfolge: schlimmstes zuerst. Rein, testbar.
     */
    static List<Map<String, Object>> hinweise(Map<String, Object> status) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!Boolean.TRUE.equals(status.get("vorhanden")) || !(status.get("aktuell") instanceof Map<?, ?> akt)) {
            out.add(hinweis("info", "Keine Leistungsdaten", "Das Plugin schreibt (noch) keine Leistungsdatei – Plugin ab "
                    + "2026-12-09 nötig, und der Server muss laufen.", seite("minecraft", "Server & Spieler")));
            return out;
        }
        if (Boolean.TRUE.equals(status.get("veraltet"))) {
            out.add(hinweis("schlecht", "Keine frischen Werte", "Seit " + status.get("alter_s") + " s schreibt das "
                    + "Plugin nicht mehr – der Server ist aus oder hängt. Im Fehlerbild nach „Can't keep up“ oder einem "
                    + "Absturz suchen.", seite("fehlerbild", "Fehlerbild")));
            return out;
        }
        Map<?, ?> t = akt.get("tick") instanceof Map<?, ?> x ? x : Map.of();
        double tps = dbl(t.get("tps"));
        double mspt = dbl(t.get("mspt"));
        double p95 = dbl(t.get("mspt_p95"));
        Map<?, ?> top = akt.get("hotspots") instanceof List<?> hs && !hs.isEmpty() && hs.get(0) instanceof Map<?, ?> h
                ? h : null;
        boolean langsam = tps >= 0 && tps < 18 || mspt > 45;
        if (langsam) {
            String text = "Der Hauptthread braucht im Mittel " + fmt(mspt) + " ms je Tick (Budget 50 ms), " + fmt(tps)
                    + " TPS.";
            Map<String, Object> aktion = null;
            if (top != null && num(top.get("anzahl"), 0) >= HOTSPOT_VIELE) {
                text += " Verdächtig: " + chunkText(top) + ".";
                aktion = hotspotAktion(top);
            } else {
                text += " Kein auffälliger Chunk – Weltgenerierung, Redstone oder ein Plugin. Im Spiel /bm leistung "
                        + "oder einen Profiler (spark) laufen lassen.";
            }
            out.add(hinweis("schlecht", "Server kommt nicht hinterher", text, aktion));
        }
        if (top != null && num(top.get("anzahl"), 0) >= HOTSPOT_VIELE && !langsam) {
            out.add(hinweis("warn", "Viele Objekte an einer Stelle", chunkText(top) + ". Noch läuft der Takt rund, "
                    + "aber das wächst meist weiter.", hotspotAktion(top)));
        }
        if (!langsam && p95 > 50) {
            out.add(hinweis("warn", "Einzelne lange Ticks", "Im Mittel " + fmt(mspt) + " ms, aber 5 % der Ticks "
                    + "brauchen über " + fmt(p95) + " ms – Spieler spüren das als kurzes Stocken. Häufig: neue Chunks "
                    + "beim Erkunden; „Welt vorab erzeugen“ hilft.", null));
        }
        long hänger = num(t.get("lücken_1000"), 0);
        if (hänger > 0) {
            out.add(hinweis("warn", hänger == 1 ? "Ein Hänger über 1 s" : hänger + " Hänger über 1 s", "In der letzten "
                    + "Minute stand der Server mindestens einmal über eine Sekunde still. Das Fehlerbild zeigt, ob "
                    + "„Can't keep up“ oder eine Ausnahme dazu passt.", seite("fehlerbild", "Fehlerbild")));
        }
        Map<?, ?> heap = akt.get("heap") instanceof Map<?, ?> x ? x : Map.of();
        double used = num(heap.get("belegt_mb"), 0);
        double max = num(heap.get("max_mb"), 0);
        Map<?, ?> aus = status.get("auswertung") instanceof Map<?, ?> a ? a : Map.of();
        long wachstum = num(aus.get("heap_mb_je_h"), 0);
        if (max > 0 && used / max >= 0.9) {
            out.add(hinweis("schlecht", "Heap fast voll", Math.round(100 * used / max) + " % von " + Math.round(max)
                    + " MB belegt. Mehr Speicher geben (-Xmx im Startskript) oder Sichtweite und Objekte senken."
                    + (wachstum > 200 ? " Er wächst stetig um etwa " + wachstum + " MB je Stunde – ein Leck in einem "
                    + "Plugin ist möglich." : ""), null));
        } else if (max > 0 && used / max >= 0.8 && wachstum > 200) {
            out.add(hinweis("warn", "Heap wächst", Math.round(100 * used / max) + " % belegt und etwa " + wachstum
                    + " MB mehr je Stunde. Bleibt das so, wird es eng.", null));
        }
        long gcMs = num(t.get("gc_ms"), 0);
        if (gcMs > 2000) {
            out.add(hinweis("warn", "Speicherbereinigung bremst", gcMs + " ms Speicherbereinigung in der letzten "
                    + "Minute. Meist hilft mehr Heap oder G1 mit den Aikar-Flags.", null));
        }
        double letzte = dbl(aus.get("mspt_letzte_10min"));
        double davor = dbl(aus.get("mspt_davor"));
        if (!langsam && letzte > 25 && davor > 0 && letzte > davor * 1.5) {
            out.add(hinweis("warn", "Rechenzeit steigt", "Die letzten 10 Minuten im Mittel " + fmt(letzte) + " ms je "
                    + "Tick, davor " + fmt(davor) + " ms. Was hat sich geändert – neuer Bau, Farm, Spieler?", null));
        }
        int spieler = 0;
        long chunks = 0;
        if (akt.get("welten") instanceof List<?> ws) {
            for (Object o : ws) {
                if (o instanceof Map<?, ?> w) {
                    spieler += (int) num(w.get("spieler"), 0);
                    chunks += num(w.get("chunks"), 0);
                }
            }
        }
        if (spieler > 0 && chunks > (long) CHUNKS_JE_SPIELER * spieler) {
            out.add(hinweis("info", "Viele Chunks je Spieler", chunks + " Chunks für " + spieler + " Spieler geladen ("
                    + chunks / spieler + " je Spieler). Eine kleinere Sichtweite (view-distance) entlastet spürbar.",
                    seite("eigenschaften", "server.properties")));
        }
        if (akt.get("verbindungen") instanceof List<?> vs) {
            for (Object o : vs) {
                if (o instanceof Map<?, ?> c && "schlecht".equals(c.get("stufe"))) {
                    out.add(hinweis("info", "Langsame Leitung: " + c.get("name"), "Ping " + c.get("ping_ms") + " ms – "
                            + "ruckelt es bei " + c.get("name") + ", liegt es an der Verbindung, nicht am Server.",
                            null));
                }
            }
        }
        if (out.isEmpty()) {
            out.add(hinweis("gut", "Alles rund", "Takt, Speicher und Objekte im grünen Bereich – nichts zu tun.", null));
        }
        return out;
    }

    private static String chunkText(Map<?, ?> h) {
        return num(h.get("anzahl"), 0) + " Objekte in " + h.get("welt") + ", Chunk " + h.get("cx") + " / " + h.get("cz")
                + ", meist " + String.valueOf(h.get("art")).replace('_', ' ') + " (" + h.get("art_anzahl") + ")";
    }

    /** Herumliegende Gegenstände kann das Dashboard entfernen; Tiere und Bewohner nicht – die zeigt es auf der Karte. */
    private static Map<String, Object> hotspotAktion(Map<?, ?> h) {
        Map<String, Object> a = new LinkedHashMap<>();
        boolean items = "item".equals(h.get("art"));
        a.put("art", items ? "gegenstände" : "karte");
        a.put("text", items ? "Gegenstände in diesem Chunk entfernen" : "Chunk im Leitstand zeigen");
        a.put("welt", h.get("welt"));
        a.put("cx", h.get("cx"));
        a.put("cz", h.get("cz"));
        return a;
    }

    private static Map<String, Object> seite(String seite, String text) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("art", "seite");
        a.put("seite", seite);
        a.put("text", "Zu " + text);
        return a;
    }

    private static Map<String, Object> hinweis(String stufe, String titel, String text, Map<String, Object> aktion) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("stufe", stufe);
        m.put("titel", titel);
        m.put("text", text);
        if (aktion != null) {
            m.put("aktion", aktion);
        }
        return m;
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.GERMANY, "%.1f", v);
    }

    /**
     * Welt vorab erzeugen (Plugin: WorldPregen, /bm vorgenerieren). aktion: start, stopp, weiter. Bei start Welt und
     * Radius (Blöcke, 16–10 000), Mitte optional (sonst Weltspawn), mitSpielern = auch laufen, wenn jemand online ist.
     */
    String pregen(String action, String world, String radius, String x, String z, boolean withPlayers, String by)
            throws Dashboard.UserError {
        String a = action == null ? "" : action.strip();
        String command = switch (a) {
            case "stopp" -> "bm vorgenerieren stopp";
            case "weiter" -> "bm vorgenerieren weiter";
            case "start" -> startCommand(world, radius, x, z, withPlayers);
            default -> throw new Dashboard.UserError(400, "Unbekannte Aktion.");
        };
        LOG.info("dashboard | vorgenerierung | von=" + by + " befehl=" + command);
        return console.run(command);
    }

    /**
     * Echte Stadt an einer Stelle der Stadtwelt bauen (2026-12-17): Vorab erzeugen ergibt dort nur flachen Boden – die
     * Stadtwelt ist absichtlich flach, Städte kommen aus OpenStreetMap über /bm stadt; kein LLM nötig. Mit Ortsnamen
     * setzt das Plugin diesen Ort mit seiner Mitte hierher, ohne Namen baut es die echte Umgebung der Stadt, an die die
     * Fläche anschließt (2026-12-19, StadtAnschluss).
     */
    String city(String x, String z, String radius, String place, List<StadtAnschluss.Stadt> cities, String by)
            throws Dashboard.UserError {
        String command = cityCommand(x, z, radius, place, cities);
        LOG.info("dashboard | stadt | von=" + by + " befehl=" + command);
        return console.run(command);
    }

    /** cities: gebaute Städte aus der Statusdatei des Plugins (StadtAnschluss.städte) – nur für den Weg ohne Namen. */
    static String cityCommand(String x, String z, String radius, String place, List<StadtAnschluss.Stadt> cities)
            throws Dashboard.UserError {
        String p = place == null ? "" : place.strip().replaceAll(" {2,}", " ");
        long xs = number(x, -29_000_000, 29_000_000, "Ungültige Stelle.");
        long zs = number(z, -29_000_000, 29_000_000, "Ungültige Stelle.");
        long r = number(radius, 30, 5_000, "Radius 30 bis 5 000 m.");
        String at = "bm stadt hier " + xs + " " + zs + " " + r;
        if (p.isEmpty()) {
            // Ohne Namen seit 2026-12-19 wieder erlaubt – aber nur als Anschluss an eine gebaute Stadt (StadtAnschluss,
            // im Plugin CityNeighbour): Dann baut das Plugin die echte Umgebung dieser Stadt, maßstabgetreu. Ohne
            // Anschluss nähme es die Projektion der Erdwelt, und dort lag die Stelle zweimal in der Wildnis von
            // Manitoba (2026-12-18) – gebaut wurde nichts. Deshalb dann weiter: Ortsname Pflicht.
            if (StadtAnschluss.finde(cities, xs, zs, r).isEmpty()) {
                throw new Dashboard.UserError(400, "Welche Stadt? Hier schließt keine gebaute Stadt an (bis "
                        + StadtAnschluss.MAX_LÜCKE / 1000 + " km) – bitte einen Ortsnamen angeben.");
            }
            return at;
        }
        // Ortsname seit 2026-12-18 („die Stadt wird nicht gebaut, nur grüne Fläche“: die Stelle lag in der Wildnis).
        // Er geht als Teil eines Konsolenbefehls hinaus – deshalb nur Buchstaben, Ziffern, Leerzeichen und . , ' ( ) -,
        // kein Zeilenumbruch, kein „;“ oder „/“. Wer das lockert, lässt über das Ortsfeld beliebige Befehle zu
        // (OWASP A03 Injection).
        if (!CITY_NAME.matcher(p).matches()) {
            throw new Dashboard.UserError(400, "Ortsname: nur Buchstaben, Ziffern, Leerzeichen und . , ' ( ) -, "
                    + "höchstens 100 Zeichen.");
        }
        return at + " " + p;
    }

    private static final Pattern CITY_NAME = Pattern.compile("[\\p{L}\\p{M}\\p{N}][\\p{L}\\p{M}\\p{N} .,'()-]{0,99}");

    /**
     * Startbefehl aus geprüften Teilen. Eigene Methode seit der Warteschlange (2026-12-17): Sie prüft beim Einreihen
     * mit denselben Regeln wie der Sofortstart, damit nie ein Befehl in der Datei steht, den der Knopf abgelehnt hätte.
     */
    static String startCommand(String world, String radius, String x, String z, boolean withPlayers)
            throws Dashboard.UserError {
        String w = world == null ? "" : world.strip();
        if (!WORLD.matcher(w).matches()) {
            throw new Dashboard.UserError(400, "Ungültiger Weltname.");
        }
        long r = number(radius, 16, 10_000, "Radius 16 bis 10 000 Blöcke.");
        String at = "";
        boolean hasX = x != null && !x.isBlank();
        boolean hasZ = z != null && !z.isBlank();
        if (hasX != hasZ) {
            throw new Dashboard.UserError(400, "Mitte mit x und z angeben – oder beide leer (Weltspawn).");
        }
        if (hasX) {
            at = " " + number(x, -29_000_000, 29_000_000, "Ungültige Mitte.") + " "
                    + number(z, -29_000_000, 29_000_000, "Ungültige Mitte.");
        }
        return "bm vorgenerieren " + w + " " + r + at + (withPlayers ? " mitspielern" : "");
    }

    /**
     * Stand der Vorgenerierung für die Warteschlange. Leer = unbekannt (Plugin-Datei fehlt, ist kaputt oder älter als
     * {@link #STALE_S} s) – dann darf nichts gestartet werden, sonst ersetzt ein blind gestarteter Lauf womöglich einen
     * laufenden. Leere Map = Plugin meldet keinen Lauf.
     */
    synchronized java.util.Optional<Map<String, Object>> pregenRun() {
        if (current == null || clock.millis() - num(current.get("zeit_ms"), 0) > STALE_S * 1000) {
            return java.util.Optional.empty();
        }
        Object v = current.get("vorgenerierung");
        if (v == null) {
            return java.util.Optional.of(Map.of());
        }
        if (!(v instanceof Map<?, ?> m)) {
            return java.util.Optional.empty();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        m.forEach((k, val) -> out.put(String.valueOf(k), val));
        return java.util.Optional.of(out);
    }

    private static long number(String v, long min, long max, String message) throws Dashboard.UserError {
        try {
            long n = Long.parseLong(v == null ? "" : v.strip());
            if (n >= min && n <= max) {
                return n;
            }
        } catch (NumberFormatException e) {
            // fällt unten in die Meldung
        }
        throw new Dashboard.UserError(400, message);
    }

    /** Gegenstände in einem Chunk entfernen (nur minecraft:item). */
    String clearItems(String world, String cx, String cz, String by) throws Dashboard.UserError {
        String w = world == null ? "" : world.strip();
        if (!WORLD.matcher(w).matches()) {
            throw new Dashboard.UserError(400, "Ungültiger Weltname.");
        }
        long x = chunk(cx);
        long z = chunk(cz);
        String dim = dimension(w);
        String command = command(dim, x, z);
        LOG.info("dashboard | gegenstände_entfernen | von=" + by + " welt=" + w + " chunk=" + x + "," + z);
        String answer = console.run(command);
        return answer == null || answer.isBlank() ? "Keine Gegenstände in Chunk " + x + " / " + z + "." : answer;
    }

    /**
     * Der feste Befehl; ganzer Chunk, ganze Höhe. Rein, testbar. „minecraft:kill“ mit Namensraum: EssentialsX
     * überschreibt „kill“ (gemessen 2026-12-09 auf dev01: „Fehler: Spieler nicht gefunden.“ statt „No entity was
     * found“). Wer den Namensraum streicht, löscht nie etwas.
     */
    static String command(String dimension, long cx, long cz) throws Dashboard.UserError {
        if (!DIMENSION.matcher(dimension).matches()) {
            throw new Dashboard.UserError(400, "Ungültige Dimension.");
        }
        return "execute in " + dimension + " run minecraft:kill @e[type=minecraft:item,x=" + cx * 16 + ",y=-64,z=" + cz * 16
                + ",dx=15,dy=383,dz=15]";
    }

    private synchronized String dimension(String world) throws Dashboard.UserError {
        if (current != null && current.get("welten") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m && world.equals(m.get("name")) && m.get("schlüssel") instanceof String s) {
                    return s;
                }
            }
        }
        throw new Dashboard.UserError(404, "Welt „" + world + "“ ist gerade nicht geladen.");
    }

    static long chunk(String v) throws Dashboard.UserError {
        try {
            long n = Long.parseLong(v == null ? "" : v.strip());
            if (Math.abs(n) <= MAX_CHUNK) {
                return n;
            }
        } catch (NumberFormatException e) {
            // fällt unten in die Meldung
        }
        throw new Dashboard.UserError(400, "Ungültige Chunk-Koordinate.");
    }

    private Map<String, Object> read() throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        byte[] raw;
        try (InputStream in = Files.newInputStream(file)) {
            raw = in.readNBytes(MAX_FILE + 1);
        }
        if (raw.length > MAX_FILE) {
            throw new IOException("Leistungsdatei des Plugins zu groß");
        }
        Json.Value v;
        try {
            v = Json.parse(new String(raw, StandardCharsets.UTF_8), 8);
        } catch (Json.JsonException e) {
            throw new IOException("Leistungsdatei des Plugins unlesbar");
        }
        if (!(v instanceof Json.Obj o)) {
            throw new IOException("Leistungsdatei des Plugins unlesbar");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        o.fields().forEach((k, x) -> out.put(k, KiLink.plain(x)));
        return out;
    }

    private static long num(Object o, long fallback) {
        return o instanceof Number n ? n.longValue() : fallback;
    }

    private static double dbl(Object o) {
        return o instanceof Number n ? n.doubleValue() : -1;
    }
}
