package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Grief-Wache (2026-12-09): wer wie viel abgebaut, gesetzt und aus Kisten genommen hat – aus der Datei, die das Plugin
 * auf /bm protokoll schreibt (BlockLogReport, CoreProtect nur lesend) – und Zurücksetzen über CoreProtect.
 *
 * Warum: Seit dem 2026-12-08 ist der Server aus dem Internet erreichbar, die Whitelist ist aus. Wer etwas zerstört,
 * ließ sich bisher nur im Spiel mit /co inspect oder /co lookup finden; zurücksetzen ging nur mit /co rollback im Spiel.
 *
 * Eingriffe nur mit festen Befehlen: „bm protokoll &lt;stunden&gt;“ und „co rollback|restore u:&lt;name&gt; t:&lt;h&gt;h
 * r:#global“. Name und Stunden werden geprüft (Name wie Minecraft, Stunden 1–720) – kein freier Text an die Konsole
 * (OWASP A03). Zurücksetzen verlangt im WebServer eine frische Bestätigung (needsConfirmation), weil es die Welt ändert.
 *
 * Threads: zustandslos. Fehler: Dashboard.UserError mit deutschem Text; unlesbare Datei = „vorhanden: false“.
 */
final class Schutz {

    static final String FILE = "plugins/Baumeister/dashboard-protokoll.json";
    static final int MAX_FILE = 512 * 1024;
    static final int MAX_HOURS = 720;
    private static final Logger LOG = Logger.getLogger("dashboard");

    private final Path file;
    private final Clock clock;
    private final BaumeisterLink.Console console;

    Schutz(Path minecraftDir, Clock clock, BaumeisterLink.Console console) {
        this.file = minecraftDir.resolve(FILE);
        this.clock = clock;
        this.console = console;
    }

    Map<String, Object> status() throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            out.put("vorhanden", false);
            return out;
        }
        byte[] raw;
        try (InputStream in = Files.newInputStream(file)) {
            raw = in.readNBytes(MAX_FILE + 1);
        }
        if (raw.length > MAX_FILE) {
            throw new IOException("Protokolldatei des Plugins zu groß");
        }
        Json.Value v;
        try {
            v = Json.parse(new String(raw, StandardCharsets.UTF_8), 8);
        } catch (Json.JsonException e) {
            throw new IOException("Protokolldatei des Plugins unlesbar");
        }
        if (!(v instanceof Json.Obj o)) {
            throw new IOException("Protokolldatei des Plugins unlesbar");
        }
        out.put("vorhanden", true);
        o.fields().forEach((k, x) -> out.put(k, KiLink.plain(x)));
        if (out.get("zeit_ms") instanceof Number n) {
            out.put("alter_s", Math.max(0, (clock.millis() - n.longValue()) / 1000));
            merke(out);
        }
        return out;
    }

    // ---------------------------------------------------------------- Verlauf und Einschätzung (2026-12-13)

    /** Höchstens so viele Auswertungen im Verlauf (Grief-Alarm alle 15 min → gut zwei Tage). */
    static final int VERLAUF = 200;
    private final java.util.ArrayDeque<Map<String, Object>> verlauf = new java.util.ArrayDeque<>();

    /**
     * Jede neue Auswertung (neue zeit_ms) als Punkt merken: Summe abgebaut/gesetzt, Spieler, wer am meisten. Vorher
     * zeigte die Seite nur die letzte Auswertung – ob 3 000 abgebaute Blöcke viel sind oder an diesem Server normal,
     * sah man nicht. Die Automatik wertet alle 15 Minuten die letzte Stunde aus, daraus entsteht von selbst eine Kurve.
     * Nur im Speicher wie der Leistungsverlauf: nach einem Neustart des Dashboards beginnt er leer.
     */
    private synchronized void merke(Map<String, Object> report) {
        long z = ((Number) report.get("zeit_ms")).longValue();
        if (!verlauf.isEmpty() && ((Number) verlauf.getLast().get("zeit_ms")).longValue() >= z) {
            return;
        }
        long ab = 0;
        long ge = 0;
        int n = 0;
        String top = "";
        long topAb = -1;
        if (report.get("spieler") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> p) {
                    long a = p.get("abgebaut") instanceof Number x ? x.longValue() : 0;
                    ab += a;
                    ge += p.get("gesetzt") instanceof Number x ? x.longValue() : 0;
                    n++;
                    if (a > topAb) {
                        topAb = a;
                        top = String.valueOf(p.get("name"));
                    }
                }
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("zeit_ms", z);
        m.put("stunden", report.get("stunden") instanceof Number h ? h.longValue() : 0L);
        m.put("abgebaut", ab);
        m.put("gesetzt", ge);
        m.put("spieler", n);
        m.put("meiste", top);
        m.put("meiste_abgebaut", Math.max(0, topAb));
        verlauf.addLast(m);
        while (verlauf.size() > VERLAUF) {
            verlauf.removeFirst();
        }
    }

    synchronized List<Map<String, Object>> verlauf() {
        return new java.util.ArrayList<>(verlauf);
    }

    /**
     * Letzte Auswertung mit Einstufung je Spieler und Verlauf – für die Seite und das MCP-Werkzeug schutz_einstufung
     * (2026-12-16). Grenze und Ausnahmen aus der Automatik, Ops vom Server: dieselben Regeln wie der Grief-Alarm.
     * Vorher stand das nur im WebServer; Claude bekam über MCP die Rohzahlen und hätte sich die Regeln selbst
     * zusammenreimen müssen – mit der Gefahr, dass Seite und Claude verschieden urteilen.
     */
    Map<String, Object> einstufung(Map<String, Object> automatik, java.util.Set<String> ops) throws IOException {
        long grenze = automatik.get("grief_grenze") instanceof Number n ? n.longValue() : 500;
        java.util.Set<String> vertraut = new java.util.HashSet<>(ops);
        if (automatik.get("grief_ausnahmen") instanceof List<?> l) {
            l.forEach(o -> vertraut.add(String.valueOf(o)));
        }
        Map<String, Object> out = bewerten(status(), grenze, vertraut);
        out.put("verlauf", verlauf());
        return out;
    }

    /**
     * Einschätzung je Spieler für die Seite: stufe (verdächtig, beobachten, unauffällig, vertraut), Abbau je Stunde,
     * Gründe in ganzen Sätzen und ein Vorschlag, was zu tun ist; Spieler nach Stufe sortiert, dazu eine Zusammenfassung.
     *
     * Vorher standen nur Rohzahlen da („abgebaut 5 200“) – ob das Grief ist oder ein fleißiger Bergmann, musste man aus
     * dem Bauch entscheiden. Die Regeln sind bewusst einfach und nachrechenbar: „verdächtig“ ab derselben Grenze wie
     * der Grief-Alarm (Blöcke je Stunde, umgerechnet auf den Zeitraum), „beobachten“, wer weit mehr abbaut als setzt
     * oder viel aus Kisten nimmt. Ops und Ausnahmen der Automatik sind „vertraut“ – wie beim Alarm.
     * Rein, testbar; ändert die übergebene Auswertung nicht.
     */
    static Map<String, Object> bewerten(Map<String, Object> report, long grenzeJeStunde, java.util.Set<String> vertraut) {
        Map<String, Object> out = new LinkedHashMap<>(report);
        if (!(report.get("spieler") instanceof List<?> l)) {
            return out;
        }
        long stunden = Math.max(1, report.get("stunden") instanceof Number h ? h.longValue() : 1);
        java.util.Set<String> v = new java.util.HashSet<>();
        vertraut.forEach(x -> v.add(x.toLowerCase(java.util.Locale.ROOT)));
        List<Map<String, Object>> spieler = new java.util.ArrayList<>();
        Map<String, Integer> zähler = new LinkedHashMap<>();
        for (String s : List.of("verdächtig", "beobachten", "unauffällig", "vertraut")) {
            zähler.put(s, 0);
        }
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> raw)) {
                continue;
            }
            Map<String, Object> p = new LinkedHashMap<>();
            raw.forEach((k, x) -> p.put(String.valueOf(k), x));
            String name = String.valueOf(p.get("name"));
            long ab = p.get("abgebaut") instanceof Number x ? x.longValue() : 0;
            long ge = p.get("gesetzt") instanceof Number x ? x.longValue() : 0;
            long kiste = p.get("genommen") instanceof Number x ? x.longValue() : 0;
            double jeStunde = (double) ab / stunden;
            List<String> gründe = new java.util.ArrayList<>();
            String stufe;
            String vorschlag = "";
            if (v.contains(name.toLowerCase(java.util.Locale.ROOT))) {
                stufe = "vertraut";
                gründe.add("Op oder Ausnahme in der Automatik – zählt nicht als Verdacht.");
            } else {
                if (jeStunde >= grenzeJeStunde) {
                    gründe.add("Baut im Schnitt " + Math.round(jeStunde) + " Blöcke je Stunde ab – Grenze des "
                            + "Grief-Alarms: " + grenzeJeStunde + ".");
                }
                if (ab >= 200 && ab >= 5 * Math.max(1, ge)) {
                    gründe.add(ge == 0 ? "Hat " + ab + " Blöcke abgebaut und nichts gesetzt."
                            : "Baut " + Math.round((double) ab / Math.max(1, ge)) + "-mal so viel ab, wie er setzt.");
                }
                if (kiste >= 200) {
                    gründe.add("Hat " + kiste + " Gegenstände aus Kisten genommen.");
                }
                if (jeStunde >= grenzeJeStunde) {
                    stufe = "verdächtig";
                    vorschlag = "Orte im Leitstand ansehen. Sind fremde Bauten betroffen: Änderungen der letzten "
                            + stunden + " h zurücksetzen und den Spieler kicken oder bannen.";
                } else if (!gründe.isEmpty()) {
                    stufe = "beobachten";
                    vorschlag = "Orte ansehen – Bergbau in der Wildnis ist normal, an Bauten anderer nicht. In einer "
                            + "Stunde erneut auswerten.";
                } else {
                    stufe = "unauffällig";
                }
            }
            zähler.merge(stufe, 1, Integer::sum);
            p.put("stufe", stufe);
            p.put("je_stunde", Math.round(jeStunde));
            p.put("gründe", gründe);
            p.put("vorschlag", vorschlag);
            spieler.add(p);
        }
        List<String> rang = List.of("verdächtig", "beobachten", "unauffällig", "vertraut");
        spieler.sort(java.util.Comparator.comparingInt((Map<String, Object> p) -> rang.indexOf(p.get("stufe")))
                .thenComparing(p -> -(p.get("abgebaut") instanceof Number x ? x.longValue() : 0)));
        out.put("spieler", spieler);
        out.put("zusammenfassung", zähler);
        out.put("grenze_je_stunde", grenzeJeStunde);
        return out;
    }

    /** Auswertung beim Plugin anstoßen; das Ergebnis kommt nach etwa einer Sekunde in die Datei. */
    String evaluate(String hours, String by) throws Dashboard.UserError {
        long h = hours(hours);
        LOG.info("dashboard | protokoll | von=" + by + " stunden=" + h);
        return console.run("bm protokoll " + h);
    }

    /** CoreProtect: Änderungen eines Spielers zurücksetzen (rollback) oder wiederherstellen (restore). */
    String revert(String action, String player, String hours, String by) throws Dashboard.UserError {
        String a = action == null ? "" : action.strip();
        if (!a.equals("rollback") && !a.equals("restore")) {
            throw new Dashboard.UserError(400, "Unbekannte Aktion.");
        }
        String p = player == null ? "" : player.strip();
        if (!Dashboard.PLAYER.matcher(p).matches()) {
            throw new Dashboard.UserError(400, "Ungültiger Spielername.");
        }
        long h = hours(hours);
        String command = command(a, p, h);
        LOG.warning("dashboard | coreprotect_" + a + " | von=" + by + " spieler=" + p + " stunden=" + h);
        String answer = console.run(command);
        return answer == null || answer.isBlank() ? "CoreProtect arbeitet – „Neu auswerten“ zeigt das Ergebnis." : answer;
    }

    /** Fester Befehl. Rein, testbar. */
    static String command(String action, String player, long hours) {
        return "co " + action + " u:" + player + " t:" + hours + "h r:#global";
    }

    static long hours(String v) throws Dashboard.UserError {
        try {
            long n = Long.parseLong(v == null ? "" : v.strip());
            if (n >= 1 && n <= MAX_HOURS) {
                return n;
            }
        } catch (NumberFormatException e) {
            // fällt unten in die Meldung
        }
        throw new Dashboard.UserError(400, "Zeitraum 1 bis " + MAX_HOURS + " Stunden.");
    }
}
