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
import java.util.regex.Pattern;

/**
 * Baumeister und Vera aus Sicht des Plugins (2026-12-08, Wunsch: „sehen, wo gerade Vera steht, sie steuern und sagen,
 * dass sie dort etwas bauen soll“).
 *
 * Lesen: plugins/Baumeister/dashboard-status.json, die das Plugin alle 5 s schreibt (DashboardStatus) – Vera je
 * Besitzer, laufender Bau, Claude-Stand. Keine RCON-Abfrage, nichts im Server-Log.
 * Steuern: über RCON mit festen Befehlen des Plugins (/bm vera …, /bm bauenbei …). Jeder Wert aus der Anfrage wird
 * vorher geprüft (Name, Welt, Zahlen, Richtung, Text ohne Zeilenumbruch und ohne führendes „/“) – sonst könnte ein Text
 * wie „x\nop jemand“ einen zweiten Befehl in die Konsole schieben (OWASP A03).
 *
 * Threads: zustandslos. Fehler: Dashboard.UserError mit deutschem Text.
 */
final class BaumeisterLink {

    static final String FILE = "plugins/Baumeister/dashboard-status.json";
    static final int MAX_FILE = 256 * 1024;
    static final Pattern WORLD = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    static final List<String> VERA_ACTIONS = List.of("komm", "warte", "folge", "sag", "geh");
    static final int MAX_ORDER = 300;
    private static final Logger LOG = Logger.getLogger("dashboard");

    interface Console {
        String run(String command) throws Dashboard.UserError;
    }

    private final Path file;
    private final Clock clock;
    private final Console console;

    BaumeisterLink(Path minecraftDir, Clock clock, Console console) {
        this.file = minecraftDir.resolve(FILE);
        this.clock = clock;
        this.console = console;
    }

    /** Inhalt der Statusdatei plus Alter; ohne Datei {"vorhanden": false}. */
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
            throw new IOException("Statusdatei des Plugins zu groß");
        }
        Json.Value v;
        try {
            v = Json.parse(new String(raw, StandardCharsets.UTF_8), 8);
        } catch (Json.JsonException e) {
            throw new IOException("Statusdatei des Plugins unlesbar");
        }
        if (!(v instanceof Json.Obj o)) {
            throw new IOException("Statusdatei des Plugins unlesbar");
        }
        out.put("vorhanden", true);
        o.fields().forEach((k, x) -> out.put(k, KiLink.plain(x)));
        // Geschrieben wird nur bei Änderung – das Alter der Datei sagt also nicht, ob der Server läuft. Die Seite zeigt
        // es trotzdem (Datei älter als der letzte Serverstart = Plugin ohne Statusdatei).
        long written = Files.getLastModifiedTime(file).toMillis();
        out.put("alter_s", Math.max(0, (clock.millis() - written) / 1000));
        return out;
    }

    /** Vera steuern: komm, warte, folge, sag &lt;text&gt;, geh &lt;welt x y z&gt;. */
    String vera(String player, String action, String text, String world, String x, String y, String z, String by)
            throws Dashboard.UserError {
        String p = requirePlayer(player);
        String a = action == null ? "" : action.strip().toLowerCase(java.util.Locale.ROOT);
        if (!VERA_ACTIONS.contains(a)) {
            throw new Dashboard.UserError(400, "Unbekannte Vera-Aktion.");
        }
        String command = "bm vera " + p + " " + a;
        if (a.equals("sag")) {
            command += " " + requireText(text, 200);
        } else if (a.equals("geh")) {
            command += " " + place(world, x, y, z);
        }
        LOG.info("dashboard | vera | von=" + by + " spieler=" + p + " aktion=" + a);
        return console.run(command);
    }

    /**
     * Bauauftrag an einem Ort: mit Vera eines Spielers (Auftrag läuft in dessen Namen) oder – ohne Spieler – über den
     * Baumeister selbst (/bm bauenbei, Konsole).
     */
    String build(String player, String world, String x, String y, String z, String facing, String order, String by)
            throws Dashboard.UserError {
        String f = facing == null ? "" : facing.strip().toLowerCase(java.util.Locale.ROOT);
        if (!List.of("n", "o", "s", "w").contains(f)) {
            throw new Dashboard.UserError(400, "Richtung n, o, s oder w.");
        }
        String where = place(world, x, y, z);
        String text = requireText(order, MAX_ORDER);
        boolean withVera = player != null && !player.isBlank();
        String command = withVera ? "bm vera " + requirePlayer(player) + " bau " + where + " " + f + " " + text
                : "bm bauenbei " + where + " " + f + " " + text;
        LOG.info("dashboard | bauauftrag | von=" + by + " mit_vera=" + withVera + " ort=" + where);
        return console.run(command);
    }

    private static String requirePlayer(String player) throws Dashboard.UserError {
        String p = player == null ? "" : player.strip();
        if (!Dashboard.PLAYER.matcher(p).matches()) {
            throw new Dashboard.UserError(400, "Ungültiger Spielername.");
        }
        return p;
    }

    /** „welt x y z“ für den Befehl; y darf „boden“ sein (oberster Block). Rein, testbar. */
    static String place(String world, String x, String y, String z) throws Dashboard.UserError {
        String w = world == null ? "" : world.strip();
        if (!WORLD.matcher(w).matches()) {
            throw new Dashboard.UserError(400, "Ungültiger Weltname.");
        }
        long xx = coordinate(x, 30_000_000);
        long zz = coordinate(z, 30_000_000);
        String yy = y == null || y.isBlank() || y.strip().equalsIgnoreCase("boden") ? "boden"
                : Long.toString(Math.max(-64, Math.min(320, coordinate(y, 1_000_000))));
        return w + " " + xx + " " + yy + " " + zz;
    }

    private static long coordinate(String s, long limit) throws Dashboard.UserError {
        try {
            long v = Long.parseLong(s == null ? "" : s.strip());
            if (Math.abs(v) > limit) {
                throw new Dashboard.UserError(400, "Koordinate außerhalb der Welt.");
            }
            return v;
        } catch (NumberFormatException e) {
            throw new Dashboard.UserError(400, "Koordinaten als ganze Zahlen.");
        }
    }

    /**
     * Text für einen Konsolenbefehl: eine Zeile, keine Steuerzeichen, kein führendes „/“, Länge begrenzt. Rein,
     * testbar.
     */
    static String requireText(String text, int max) throws Dashboard.UserError {
        String t = text == null ? "" : text.strip();
        if (t.isEmpty()) {
            throw new Dashboard.UserError(400, "Text fehlt.");
        }
        if (t.codePoints().anyMatch(c -> c < 0x20 || c == 0x7f)) {
            throw new Dashboard.UserError(400, "Eine Zeile, ohne Steuerzeichen.");
        }
        if (t.startsWith("/")) {
            throw new Dashboard.UserError(400, "Text darf nicht mit / beginnen.");
        }
        if (t.codePointCount(0, t.length()) > max) {
            throw new Dashboard.UserError(400, "Höchstens " + max + " Zeichen.");
        }
        return t;
    }
}
