package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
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
        }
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
