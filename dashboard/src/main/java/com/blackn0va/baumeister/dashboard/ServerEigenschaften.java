package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * server.properties im Dashboard (2026-12-08): MOTD, Spielerzahl, Schwierigkeit, Sichtweite, Whitelist … ohne SSH.
 *
 * Bewusst eine feste Liste änderbarer Schlüssel mit Typ und Grenzen, kein freier Editor. Was die Liste nicht kennt,
 * bleibt unberührt – insbesondere RCON, Ports, online-mode und die Management-Schnittstelle: Wer RCON aus dem Dashboard
 * abschalten oder das RCON-Passwort lesen könnte, sperrt das Dashboard aus bzw. gibt den Schlüssel zur Konsole heraus.
 * Der Helfer prüft das unabhängig noch einmal (die geschützten Zeilen müssen alt und neu gleich sein, fail-closed).
 *
 * Geheimnisse werden nie ausgeliefert: Schlüssel mit password/secret/token/key im Namen erscheinen ohne Wert
 * (gemessen auf dev01: rcon.password, management-server-secret, management-server-tls-keystore-password).
 *
 * Schreiben wie bei config.yml über den Helfer als Nutzlast („eigenschaften schreiben &lt;bytes&gt;“), nicht über eine
 * Datei im Zustandsordner (Symlink-Falle, siehe PluginAdmin). Minecraft liest server.properties nur beim Start –
 * die Antwort sagt das, den Neustart plant der Nutzer selbst.
 *
 * Threads: zustandslos. Fehler: Dashboard.UserError mit deutschem Text, IOException für Lesestörungen.
 */
final class ServerEigenschaften {

    static final int MAX_BYTES = 64 * 1024;
    static final Pattern GEHEIM = Pattern.compile("(?i).*(password|secret|token|key).*");
    private static final Logger LOG = Logger.getLogger("dashboard");

    /** typ: text, bool, ganz (min..max), wahl (optionen). */
    record Feld(String typ, long min, long max, List<String> optionen, String hilfe) {
        static Feld bool(String hilfe) {
            return new Feld("bool", 0, 0, List.of("true", "false"), hilfe);
        }

        static Feld ganz(long min, long max, String hilfe) {
            return new Feld("ganz", min, max, List.of(), hilfe);
        }

        static Feld wahl(String hilfe, String... optionen) {
            return new Feld("wahl", 0, 0, List.of(optionen), hilfe);
        }
    }

    static final Map<String, Feld> FELDER = felder();

    private static Map<String, Feld> felder() {
        Map<String, Feld> m = new LinkedHashMap<>();
        m.put("motd", new Feld("text", 0, 300, List.of(), "Text in der Serverliste. § für Farben, \\n für die zweite Zeile."));
        m.put("max-players", Feld.ganz(1, 1000, "Höchstzahl gleichzeitiger Spieler."));
        m.put("difficulty", Feld.wahl("Schwierigkeit.", "peaceful", "easy", "normal", "hard"));
        m.put("gamemode", Feld.wahl("Spielmodus für neue Spieler.", "survival", "creative", "adventure", "spectator"));
        m.put("force-gamemode", Feld.bool("Spielmodus bei jedem Betreten erzwingen."));
        m.put("pvp", Feld.bool("Spieler können einander schaden."));
        m.put("allow-flight", Feld.bool("Fliegen erlauben (sonst kickt der Server Flieger; für Mods mit Flug an)."));
        m.put("allow-nether", Feld.bool("Nether erlauben."));
        m.put("white-list", Feld.bool("Nur Spieler auf der Whitelist dürfen hinein."));
        m.put("enforce-whitelist", Feld.bool("Beim Neuladen der Whitelist Spieler ohne Eintrag hinauswerfen."));
        m.put("view-distance", Feld.ganz(2, 32, "Sichtweite in Chunks – kostet Speicher und Bandbreite."));
        m.put("simulation-distance", Feld.ganz(2, 32, "Chunks um Spieler, in denen die Welt tickt – kostet Rechenzeit."));
        m.put("spawn-protection", Feld.ganz(0, 10_000, "Radius um den Spawn, in dem nur OPs bauen (0 = aus)."));
        m.put("player-idle-timeout", Feld.ganz(0, 10_080, "Untätige Spieler nach so vielen Minuten kicken (0 = nie)."));
        m.put("pause-when-empty-seconds", Feld.ganz(-1, 86_400,
                "Ohne Spieler nach so vielen Sekunden pausieren (-1 = nie; Automatik und Bauaufträge laufen dann nicht)."));
        m.put("enable-command-block", Feld.bool("Befehlsblöcke erlauben."));
        m.put("spawn-monsters", Feld.bool("Monster erscheinen."));
        m.put("spawn-animals", Feld.bool("Tiere erscheinen."));
        m.put("spawn-npcs", Feld.bool("Dorfbewohner erscheinen."));
        m.put("generate-structures", Feld.bool("Strukturen erzeugen (nur neue Chunks)."));
        m.put("hide-online-players", Feld.bool("Spielerliste in der Serverliste verbergen."));
        m.put("entity-broadcast-range-percentage", Feld.ganz(10, 1000, "Sichtweite für Wesen in Prozent."));
        m.put("log-ips", Feld.bool("IP-Adressen beim Betreten ins Server-Log schreiben (Datenschutz: aus)."));
        m.put("sync-chunk-writes", Feld.bool("Chunks synchron schreiben (sicherer bei Stromausfall, langsamer)."));
        return java.util.Collections.unmodifiableMap(m);
    }

    private final Path file;
    private final Commands.Privileged helper;

    ServerEigenschaften(Path minecraftDir, Commands.Privileged helper) {
        this.file = minecraftDir.resolve("server.properties");
        this.helper = helper;
    }

    /** level-name aus server.properties (Vorgabe „world“). Für Speicher und Weltkarte. */
    static String levelName(Path serverProperties) {
        try {
            for (String line : Files.readAllLines(serverProperties, StandardCharsets.UTF_8)) {
                if (line.startsWith("level-name=")) {
                    String v = line.substring("level-name=".length()).strip();
                    return v.isEmpty() ? "world" : v;
                }
            }
        } catch (IOException e) {
            LOG.fine("dashboard | server_properties_nicht_lesbar");
        }
        return "world";
    }

    Map<String, Object> read() throws IOException {
        byte[] raw = Files.readAllBytes(file);
        List<Object> entries = new ArrayList<>();
        Map<String, String> values = parse(PluginAdmin.lines(raw));
        for (Map.Entry<String, String> e : values.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("schlüssel", e.getKey());
            boolean secret = GEHEIM.matcher(e.getKey()).matches();
            m.put("wert", secret ? "" : e.getValue());
            m.put("verborgen", secret);
            Feld f = FELDER.get(e.getKey());
            m.put("änderbar", f != null);
            if (f != null) {
                m.put("typ", f.typ());
                m.put("hilfe", f.hilfe());
                m.put("optionen", f.optionen());
                m.put("min", f.min());
                m.put("max", f.max());
            }
            entries.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("stand", PluginAdmin.sha256(raw));
        out.put("einträge", entries);
        return out;
    }

    /** Schlüssel → Rohwert in Dateireihenfolge; Kommentare und Leerzeilen fallen weg. */
    static Map<String, String> parse(List<String> lines) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String line : lines) {
            String l = line.stripLeading();
            int eq = l.indexOf('=');
            if (l.isEmpty() || l.startsWith("#") || l.startsWith("!") || eq <= 0) {
                continue;
            }
            // \r am Ende abschneiden: Eine unter Windows bearbeitete Datei (CRLF) zeigte sonst „easy\r“, und keine
            // Auswahl passte (lokal gesehen 2026-12-08).
            String v = l.substring(eq + 1);
            m.putIfAbsent(l.substring(0, eq).strip(), v.endsWith("\r") ? v.substring(0, v.length() - 1) : v);
        }
        return m;
    }

    /** Wert prüfen; liefert die Schreibform oder wirft mit deutschem Grund. Paketprivat für Tests. */
    static String check(String key, String value) throws Dashboard.UserError {
        Feld f = FELDER.get(key);
        if (f == null) {
            throw new Dashboard.UserError(400, "„" + key + "“ ist im Dashboard nicht änderbar.");
        }
        String v = value == null ? "" : value.strip();
        switch (f.typ()) {
            case "bool", "wahl" -> {
                if (!f.optionen().contains(v)) {
                    throw new Dashboard.UserError(400, key + ": erlaubt sind " + String.join(", ", f.optionen()) + ".");
                }
            }
            case "ganz" -> {
                long n;
                try {
                    n = Long.parseLong(v);
                } catch (NumberFormatException e) {
                    throw new Dashboard.UserError(400, key + ": ganze Zahl erwartet.");
                }
                if (n < f.min() || n > f.max()) {
                    throw new Dashboard.UserError(400, key + ": " + f.min() + " bis " + f.max() + ".");
                }
                v = Long.toString(n);
            }
            default -> {
                // Text (MOTD): eine Zeile, keine Steuerzeichen, kein Backslash am Ende – der verlängerte in
                // Properties die Zeile um die nächste, und der nächste Schlüssel wäre Teil der MOTD.
                v = value == null ? "" : value;
                if (v.codePointCount(0, v.length()) > f.max()) {
                    throw new Dashboard.UserError(400, key + ": höchstens " + f.max() + " Zeichen.");
                }
                if (v.codePoints().anyMatch(c -> c < 0x20 || c == 0x7f)) {
                    throw new Dashboard.UserError(400, key + ": keine Zeilenumbrüche oder Steuerzeichen (\\n schreiben).");
                }
                int trailing = 0;
                for (int i = v.length() - 1; i >= 0 && v.charAt(i) == '\\'; i--) {
                    trailing++;
                }
                if (trailing % 2 == 1) {
                    throw new Dashboard.UserError(400, key + ": darf nicht mit einem einzelnen \\ enden.");
                }
            }
        }
        return v;
    }

    /** Neue Zeilen: geänderte Werte ersetzt, unbekannte Schlüssel angehängt, alles andere byte-gleich. */
    static List<String> apply(List<String> lines, Map<String, String> checked) {
        List<String> out = new ArrayList<>(lines);
        Map<String, String> rest = new LinkedHashMap<>(checked);
        for (int i = 0; i < out.size(); i++) {
            String l = out.get(i).stripLeading();
            int eq = l.indexOf('=');
            if (l.startsWith("#") || eq <= 0) {
                continue;
            }
            String k = l.substring(0, eq).strip();
            if (rest.containsKey(k)) {
                out.set(i, k + "=" + rest.remove(k));
            }
        }
        rest.forEach((k, v) -> out.add(k + "=" + v));
        return out;
    }

    Map<String, Object> save(String base, Map<String, String> changes, String by)
            throws IOException, Dashboard.UserError {
        if (changes.isEmpty()) {
            throw new Dashboard.UserError(400, "Keine Änderung.");
        }
        byte[] raw = Files.readAllBytes(file);
        if (base == null || !PluginAdmin.sha256(raw).equals(base)) {
            throw new Dashboard.UserError(409, "server.properties wurde inzwischen geändert – Seite neu laden.");
        }
        Map<String, String> checked = new LinkedHashMap<>();
        for (Map.Entry<String, String> c : changes.entrySet()) {
            checked.put(c.getKey(), check(c.getKey(), c.getValue()));
        }
        byte[] fresh = (String.join("\n", apply(PluginAdmin.lines(raw), checked)) + "\n")
                .getBytes(StandardCharsets.UTF_8);
        if (fresh.length > MAX_BYTES) {
            throw new Dashboard.UserError(413, "server.properties wäre zu groß.");
        }
        LOG.info("dashboard | eigenschaften_ändern | von=" + by + " schlüssel=" + String.join(",", checked.keySet()));
        Commands.Result w = helper.call("eigenschaften schreiben " + fresh.length, fresh);
        if (!w.ok()) {
            throw new Dashboard.UserError(502, "Helfer konnte server.properties nicht schreiben: " + w.output().strip());
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("antwort", "Gespeichert (alte Fassung gesichert). Minecraft liest server.properties nur beim Start – "
                + "wirkt nach dem nächsten Neustart.");
        m.put("geändert", List.copyOf(checked.keySet()));
        return m;
    }
}
