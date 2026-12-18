package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Logbuch (Ausbau 2026-12-16): wer hat wann was am Server getan – über Neustarts hinweg, mit Ergebnis, und so, dass
 * ein nachträglicher Eingriff in die Datei auffällt.
 *
 * Vorher: Eine Aktion im Dashboard stand als Zeile im Journal des Dienstes (das im Dashboard niemand sieht) und als
 * Ereignis „Dashboard: route (adresse)“ im Live-Feed – im Speicher, ohne Ergebnis, nach einem Neustart des Dienstes
 * weg. MCP-Aufrufe ebenso (McpProtokoll, nur im Speicher). Nach einem Vorfall („wer hat den Server um 3 Uhr gestoppt,
 * wer hat den Spieler gebannt, was hat der Agent eingespielt?“) blieb nur journalctl per SSH.
 *
 * Jetzt: eine Zeile je Eingriff in logbuch.jsonl im Zustandsordner – Weg (web, mcp, automatik, system), wer, Aktion,
 * wenige unbedenkliche Einzelheiten, Ergebnis (ok, abgelehnt, störung, fehler), Dauer.
 *
 * Was NICHT hineinkommt: Feldinhalte, außer sie stehen in den Freigabelisten {@link #WEB_FELDER} und
 * {@link #MCP_FELDER}. In Formularen stehen Passwörter, Schlüssel, Webhook-Adressen, Notizen, Chat – was nicht
 * ausdrücklich freigegeben ist, erscheint nicht (fail-closed). Bei Einstellungen nur die Namen der geänderten Werte.
 * Wer eine Route ergänzt, bekommt ohne Eintrag hier eine Zeile ohne Einzelheiten, nie ein Leck.
 *
 * Kette: Jede Zeile trägt den SHA-256 der Zeile davor („vor“) und ihren eigenen („hash“, über den Zeilentext ohne das
 * Hash-Feld). Wer eine Zeile ändert, löscht oder einfügt, bricht die Kette ab dieser Stelle; {@link #prüfen} findet
 * die erste Abweichung. Der Dienstbenutzer selbst könnte die ganze Datei neu verketten – deshalb schreibt das Logbuch
 * stündlich und beim ersten Eintrag nach dem Start den Kettenkopf als „logbuch_anker“ ins Journal, das root gehört.
 * Dort lässt sich der Stand unabhängig nachsehen.
 *
 * Größe: {@link #MAX_FILE} je Datei, dann wird sie zu logbuch-&lt;letzte Nr.&gt;.jsonl, die Kette läuft in der neuen
 * weiter; die neuesten {@link #KEEP_FILES} bleiben (zusammen rund 34 MiB, bei ~300 Byte je Eintrag über 100 000
 * Eingriffe). Für die Seite liegen die letzten {@link #RING} im Speicher.
 *
 * Ein Schreibfehler hält keine Aktion auf (fail-open fürs Protokoll, nicht für den Zugang): Ist die Platte voll,
 * braucht der Admin das Dashboard zum Aufräumen. Der Fehler steht dann im Kopf der Seite und im Journal, die Kette in
 * der Datei bleibt in sich stimmig (ein nicht geschriebener Eintrag verbraucht keine Nummer).
 *
 * Threads: alle Methoden synchronized (HTTP-Threads, Takt). Fehler: Schreibfehler nur ins Log und in {@link #stand}.
 */
final class Logbuch {

    static final int RING = 2000;
    static final long MAX_FILE = 2L << 20;
    static final int KEEP_FILES = 16;
    /** „vor“ des allerersten Eintrags. */
    static final String START = "0".repeat(64);
    static final String DATEI = "logbuch.jsonl";
    /** Stündlich ein Anker im Journal; kürzer füllte es nur, länger ließe mehr Zeilen ohne Gegenprobe. */
    static final long ANKER_MS = 3_600_000L;
    /** Gedrosselte Meldungen (abgewiesene MCP-Zugänge, CSRF): höchstens eine je Schlüssel in dieser Zeit. */
    static final long DROSSEL_MS = 60_000L;
    private static final Logger LOG = Logger.getLogger("dashboard");
    private static final Pattern ALT = Pattern.compile("logbuch-\\d{10}\\.jsonl");
    private static final Pattern HEX64 = Pattern.compile("[0-9a-f]{64}");
    /** Länge von ,"hash":"…64 Zeichen…"} am Ende jeder Zeile. */
    private static final int HASH_ENDE = 9 + 64 + 2;

    /**
     * Routen der Seite → Felder, deren Werte ins Logbuch dürfen. Auswahl: Kennungen, Namen, Zahlen, feste Wörter – nie
     * freie Texte, Adressen mit möglichen Zugangsdaten, Passwörter, Schlüssel oder Zeichen (LogbuchTest prüft die
     * Liste gegen diese Wörter). Der Konsolenbefehl ist die Ausnahme: Er IST der Eingriff und steht ohnehin im
     * Journal des Dienstes und im Server-Log.
     */
    static final Map<String, List<String>> WEB_FELDER = Map.ofEntries(
            Map.entry("konsole", List.of("befehl")),
            Map.entry("spieler", List.of("aktion", "name")),
            Map.entry("plan", List.of("ziel", "aktion", "vorlauf")),
            Map.entry("dienst", List.of("dienst", "aktion")),
            Map.entry("pakete", List.of("aktion")),
            Map.entry("wartung", List.of("aktion", "name", "grund")),
            Map.entry("welt/zeit", List.of("zeit")),
            Map.entry("welt/wetter", List.of("wetter")),
            Map.entry("welt/regel", List.of("regel", "wert")),
            Map.entry("baumeister/vera", List.of("spieler", "aktion")),
            Map.entry("baumeister/bauen", List.of("spieler", "welt", "x", "y", "z")),
            Map.entry("plugin/aktion", List.of("aktion")),
            Map.entry("knoten", List.of("aktion", "name")),
            Map.entry("mods/link", List.of("name")),
            Map.entry("plugins/einspielen", List.of("id", "vorlauf")),
            Map.entry("plugins/zurück", List.of("datei", "vorlauf")),
            Map.entry("speicher/aufräumen", List.of("art", "tage")),
            Map.entry("schutz/auswerten", List.of("stunden")),
            Map.entry("schutz/zurücksetzen", List.of("aktion", "spieler", "stunden")),
            Map.entry("leistung/vorgenerieren", List.of("aktion", "welt", "radius")),
            Map.entry("leistung/warteschlange", List.of("aktion", "welt", "radius", "id")),
            Map.entry("leistung/stadt", List.of("x", "z", "radius", "ort")),
            Map.entry("leistung/gegenstände", List.of("welt", "cx", "cz")),
            Map.entry("fehlerbild/quittieren", List.of("an")),
            Map.entry("automatik/zeitplan", List.of("nr", "art", "modus", "zeit", "alle_min", "an")),
            Map.entry("automatik/zeitplan-entfernen", List.of("nr")),
            Map.entry("automatik/zeitplan-jetzt", List.of("nr")),
            Map.entry("ausbau/start", List.of("obergrenze", "modell", "aufwand")),
            Map.entry("ausbau/einspielen", List.of("artefakt")),
            Map.entry("ausbau/plugin-einspielen", List.of("artefakt", "vorlauf")),
            Map.entry("ausbau/stopp", List.of("id")),
            Map.entry("ausbau/mergen", List.of("id")),
            Map.entry("downloads/start", List.of("art", "minuten")),
            Map.entry("downloads/stopp", List.of("id")),
            Map.entry("downloads/löschen", List.of("id")),
            Map.entry("downloads/aufbewahren", List.of("tage")),
            Map.entry("konto/mcp-neu", List.of("name", "umfang")),
            Map.entry("konto/mcp-entfernen", List.of("kennung")),
            Map.entry("konto/gerät-entfernen", List.of("kennung")),
            Map.entry("sitzungen/beenden", List.of("kennung")),
            Map.entry("fido/registrieren", List.of("name")),
            Map.entry("fido/nur-schlüssel", List.of("an")),
            Map.entry("werkstatt/notiz-löschen", List.of("projekt", "name")),
            Map.entry("werkstatt/aufgabe-löschen", List.of("id")),
            Map.entry("ablage/vorbereiten", List.of("projekt", "name", "version")),
            Map.entry("ablage/löschen", List.of("id")),
            Map.entry("erreichbarkeit", List.of("name", "minuten")),
            Map.entry("erreichbarkeit/löschen", List.of("name")));

    /**
     * Routen, bei denen nur die NAMEN der Felder zählen: Einstellungen. Die Werte können Geheimnisse sein
     * (Webhook-Adresse der Automatik, Zeichen in der config.yml), welche Einstellung jemand angefasst hat, nicht.
     */
    static final Set<String> NUR_NAMEN = Set.of("plugin/einstellungen", "eigenschaften", "automatik");

    /**
     * Nicht ins Logbuch: Arbeitsmittel ohne Eingriff am Server (Notizen und Aufgaben speichern, KI fragen, Link
     * erzeugen, sofort prüfen) und die Vorstufen der Schlüssel-Abfrage. Sie kämen dutzendfach am Tag und deckten die
     * Eingriffe zu. Löschen bleibt drin.
     */
    static final Set<String> LEISE = Set.of("werkstatt/notiz", "werkstatt/aufgabe", "werkstatt/aufgabe-ändern",
            "ki/frage", "ablage/link", "erreichbarkeit/jetzt", "fido/bestätigen-start", "fido/registrieren-start");

    /** MCP-Werkzeuge → Argumente, deren Werte ins Logbuch dürfen (Regeln wie bei {@link #WEB_FELDER}). */
    static final Map<String, List<String>> MCP_FELDER = Map.ofEntries(
            Map.entry("konsole", List.of("befehl")),
            Map.entry("spieler_aktion", List.of("aktion", "name")),
            Map.entry("minecraft_neustart", List.of("vorlauf_s", "stopp")),
            Map.entry("rechner_neustart", List.of("vorlauf_s")),
            Map.entry("wartung_setzen", List.of("aktion", "name", "grund")),
            Map.entry("plugin_aktion", List.of("aktion")),
            Map.entry("knoten_aktion", List.of("aktion", "name")),
            Map.entry("mods_link", List.of("name")),
            Map.entry("plugin_einstellung_setzen", List.of("pfad")),
            Map.entry("server_eigenschaft_setzen", List.of("schluessel")),  // umlaut-ok: MCP-Namen nur [a-z_]
            Map.entry("plugin_einspielen", List.of("ablage_id", "vorlauf_s")),
            Map.entry("plugin_vorige_fassung", List.of("datei", "vorlauf_s")),
            Map.entry("aufraeumen", List.of("art", "tage")),  // umlaut-ok: MCP-Namen nur [a-z_]
            Map.entry("schutz_auswerten", List.of("stunden")),
            Map.entry("schutz_zuruecksetzen", List.of("aktion", "spieler", "stunden")),  // umlaut-ok: MCP-Namen nur [a-z_]
            Map.entry("welt_steuern", List.of("art", "regel", "wert")),
            Map.entry("welt_vorgenerieren", List.of("aktion", "welt", "radius")),
            Map.entry("vera_steuern", List.of("spieler", "aktion")),
            Map.entry("baumeister_bauen", List.of("spieler", "welt", "x", "y", "z")),
            Map.entry("gegenstaende_entfernen", List.of("welt", "cx", "cz")),  // umlaut-ok: MCP-Namen nur [a-z_]
            Map.entry("zeitplan_setzen", List.of("nr", "art", "modus", "zeit", "alle_min", "an")),
            Map.entry("zeitplan_entfernen", List.of("nr")),
            Map.entry("zeitplan_jetzt", List.of("nr")),
            Map.entry("fehlerbild_quittieren", List.of("an")),
            Map.entry("notiz_loeschen", List.of("projekt", "name")),  // umlaut-ok: MCP-Namen nur [a-z_]
            Map.entry("aufgabe_loeschen", List.of("id")),  // umlaut-ok: MCP-Namen nur [a-z_]
            Map.entry("ablage_hochladen", List.of("projekt", "name", "version")),
            Map.entry("ablage_loeschen", List.of("id")),  // umlaut-ok: MCP-Namen nur [a-z_]
            Map.entry("erreichbarkeit_ziel", List.of("name", "minuten")),
            Map.entry("erreichbarkeit_entfernen", List.of("name")));

    /** MCP-Werkzeuge, bei denen nur die Namen der Argumente zählen (wie {@link #NUR_NAMEN}). */
    static final Set<String> MCP_NUR_NAMEN = Set.of("automatik_setzen");

    /** MCP-Werkzeuge, die nicht ins Logbuch kommen (wie {@link #LEISE}); sie stehen im Aufrufprotokoll. */
    static final Set<String> MCP_LEISE = Set.of("notiz_schreiben", "aufgabe_anlegen", "aufgabe_aendern",  // umlaut-ok
            "ki_claude", "erreichbarkeit_jetzt");

    /** Eine geprüfte Zeile: Nummer, Hash der Zeile davor, eigener Hash, Inhalt – oder der Grund, warum nicht. */
    record Zeile(long nr, String vor, String hash, Map<String, Object> felder, String grund) {

        boolean ok() {
            return grund == null;
        }

        static Zeile kaputt(String grund) {
            return new Zeile(-1, null, null, Map.of(), grund);
        }
    }

    private final Path file;
    private final Clock clock;
    private final long maxFile;
    private final int keepFiles;
    private final ArrayDeque<Map<String, Object>> ring = new ArrayDeque<>();
    private final Map<String, long[]> drossel = new HashMap<>();
    private long letzteNr;
    private String letzterHash = START;
    private long größe;
    private long ankerMs = -1;
    /** Erste Auffälligkeit beim Laden der laufenden Datei, sonst null. */
    private String ladeBefund;
    private String schreibfehler;

    Logbuch(Path file, Clock clock) {
        this(file, clock, MAX_FILE, KEEP_FILES);
    }

    /** Mit eigenen Grenzen – für den Test des Dateiwechsels, der sonst Megabytes schreiben müsste. */
    Logbuch(Path file, Clock clock, long maxFile, int keepFiles) {
        this.file = file;
        this.clock = clock;
        this.maxFile = maxFile;
        this.keepFiles = keepFiles;
        lade();
        LOG.info("dashboard | logbuch | einträge=" + letzteNr + " im_speicher=" + ring.size() + " kette="
                + (ladeBefund == null ? "ok" : "auffällig: " + ladeBefund));
    }

    // ---------------------------------------------------------------- rein, testbar

    /** Ergebniswort zum HTTP-Status: 2xx ok, 4xx abgelehnt, 502–504 störung (dahinter), alles andere fehler. */
    static String ergebnisVon(int status) {
        if (status >= 200 && status < 300) {
            return "ok";
        }
        if (status >= 400 && status < 500) {
            return "abgelehnt";
        }
        return status >= 502 && status <= 504 ? "störung" : "fehler";
    }

    /** Eine Zeile ohne Steuerzeichen, gekürzt – nichts aus einer Anfrage darf die Datei zerlegen oder aufblähen. */
    static String sauber(String s, int max) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(Math.min(s.length(), max + 1));
        s.codePoints().map(c -> c < 0x20 || c == 0x7f ? ' ' : c).limit(max + 1L).forEach(b::appendCodePoint);
        String t = b.toString().strip();
        return t.codePointCount(0, t.length()) > max ? t.substring(0, t.offsetByCodePoints(0, max)) + "…" : t;
    }

    /** Einzelheiten zu einer Route der Seite aus den freigegebenen Feldern; unbekannte Route = leer (fail-closed). */
    static String details(String route, Map<String, String> felder) {
        if (NUR_NAMEN.contains(route)) {
            Set<String> namen = new TreeSet<>();
            for (String k : felder.keySet()) {
                // „w.<pfad>“ trägt einen geänderten Wert, „stand“ nur die Prüfsumme der gelesenen Datei.
                if (!k.equals("stand")) {
                    namen.add(sauber(k.startsWith("w.") ? k.substring(2) : k, 60));
                }
            }
            return namen.isEmpty() ? "" : sauber("geändert=" + String.join(",", namen), 300);
        }
        return paare(WEB_FELDER.get(route), felder::get);
    }

    /** Einzelheiten zu einem MCP-Werkzeug aus den freigegebenen Argumenten. */
    static String mcpDetails(String werkzeug, Json.Obj args) {
        if (MCP_NUR_NAMEN.contains(werkzeug)) {
            return args.fields().isEmpty() ? "" : sauber("geändert=" + String.join(",",
                    new TreeSet<>(args.fields().keySet())), 300);
        }
        return paare(MCP_FELDER.get(werkzeug), k -> switch (args.get(k)) {
            case Json.Str s -> s.value();
            case Json.Num n -> n.text();
            case Json.Bool b -> b.value() ? "ja" : "nein";
            case null, default -> null;
        });
    }

    private static String paare(List<String> erlaubt, java.util.function.Function<String, String> wert) {
        if (erlaubt == null) {
            return "";
        }
        StringBuilder b = new StringBuilder();
        for (String k : erlaubt) {
            String v = wert.apply(k);
            if (v != null && !v.isBlank()) {
                b.append(b.length() > 0 ? " " : "").append(k).append('=').append(sauber(v, 120));
            }
        }
        return sauber(b.toString(), 300);
    }

    /** Zeile für sich prüfen: Form, eigener Hash, Nummer und „vor“. Sagt nichts über die Zeile davor. */
    static Zeile lese(String line) {
        int cut = line.length() - HASH_ENDE;
        if (cut < 2 || !line.startsWith(",\"hash\":\"", cut) || !line.endsWith("\"}")) {
            return Zeile.kaputt("Zeile hat nicht die Form eines Eintrags");
        }
        String hash = line.substring(cut + 9, cut + 9 + 64);
        String body = line.substring(0, cut) + "}";
        if (!HEX64.matcher(hash).matches() || !sha256(body).equals(hash)) {
            return Zeile.kaputt("Inhalt passt nicht zum Hash der Zeile (verändert)");
        }
        try {
            if (Json.parse(body, 2) instanceof Json.Obj o && o.get("nr") instanceof Json.Num n
                    && n.exactLong().isPresent() && o.get("vor") instanceof Json.Str v
                    && HEX64.matcher(v.value()).matches()) {
                Map<String, Object> m = new LinkedHashMap<>();
                o.fields().forEach((k, x) -> m.put(k, KiLink.plain(x)));
                m.remove("vor");
                return new Zeile(n.exactLong().getAsLong(), v.value(), hash, m, null);
            }
        } catch (Json.JsonException e) {
            return Zeile.kaputt("Zeile ist kein JSON");
        }
        return Zeile.kaputt("Nummer oder Verweis auf die Zeile davor fehlt");
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 fehlt im JDK", e);
        }
    }

    // ---------------------------------------------------------------- schreiben

    /** Aktion der Seite (POST mit Sitzung). Leise Routen und das bloße Neu-Lesen der Paketliste fallen weg. */
    synchronized void web(String route, Map<String, String> felder, String wer, int status, String meldung, long ms) {
        if (LEISE.contains(route) || route.equals("pakete") && "neu-lesen".equals(felder.get("aktion"))) {
            return;
        }
        add("web", wer, route, details(route, felder), status, meldung, ms);
    }

    /** Aufruf eines schreibenden MCP-Werkzeugs. */
    synchronized void mcp(String zugang, String werkzeug, Json.Obj args, boolean ok, String fehler, long ms) {
        if (MCP_LEISE.contains(werkzeug)) {
            return;
        }
        add("mcp", "mcp:" + zugang, werkzeug, mcpDetails(werkzeug, args), ok ? 200 : 400, ok ? "" : fehler, ms);
    }

    /**
     * Meldung, die jemand von außen beliebig oft auslösen kann (abgewiesener MCP-Zugang, abgelehntes CSRF-Zeichen):
     * höchstens eine je Schlüssel und Minute, die übrigen werden gezählt und stehen in der nächsten. Ohne Drossel
     * schriebe ein Skript im Heimnetz das Logbuch in Minuten durch alle Dateien – und die echten Einträge hinaus.
     */
    synchronized void gedrosselt(String schlüssel, String weg, String wer, String aktion, int status, String meldung) {
        long now = clock.millis();
        drossel.values().removeIf(z -> now - z[0] >= 10 * DROSSEL_MS);
        long[] z = drossel.get(schlüssel);
        if (z != null && now - z[0] < DROSSEL_MS) {
            z[1]++;
            return;
        }
        long mehr = z == null ? 0 : z[1];
        drossel.put(schlüssel, new long[] {now, 0});
        add(weg, wer, aktion, "", status, meldung + (mehr > 0 ? " (+" + mehr + " weitere seit der letzten Meldung)"
                : ""), 0);
    }

    /** Ein Eintrag. {@code status} wie HTTP (200 = ok); {@code meldung} nur bei Ablehnung oder Fehler. */
    synchronized void add(String weg, String wer, String aktion, String details, int status, String meldung,
            long ms) {
        long now = clock.millis();
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("nr", letzteNr + 1);
        e.put("zeit_ms", now);
        e.put("weg", sauber(weg, 12));
        e.put("wer", sauber(wer, 80));
        e.put("aktion", sauber(aktion, 60));
        e.put("details", sauber(details, 300));
        e.put("ergebnis", ergebnisVon(status));
        // Als long wie nach dem Lesen aus der Datei: Ein Eintrag sieht für die Seite vor und nach einem Neustart gleich aus.
        e.put("status", (long) status);
        e.put("meldung", status >= 200 && status < 300 ? "" : sauber(meldung, 200));
        e.put("ms", Math.max(0, ms));
        e.put("vor", letzterHash);
        String body = Json.write(e);
        String hash = sha256(body);
        byte[] line = (body.substring(0, body.length() - 1) + ",\"hash\":\"" + hash + "\"}\n")
                .getBytes(StandardCharsets.UTF_8);
        e.remove("vor");
        try {
            schreibe(line);
            letzteNr++;
            letzterHash = hash;
            schreibfehler = null;
            if (ankerMs < 0 || now - ankerMs >= ANKER_MS) {
                ankerMs = now;
                LOG.info("dashboard | logbuch_anker | nr=" + letzteNr + " hash=" + hash.substring(0, 16));
            }
        } catch (IOException | RuntimeException x) {
            // Bewusst fail-open (siehe Kopf). Ohne Nummer: Die Datei bleibt in sich stimmig, der Eintrag steht nur im
            // Speicher und ist auf der Seite als „nicht gespeichert“ zu erkennen.
            schreibfehler = x.getMessage() == null ? x.getClass().getSimpleName() : x.getMessage();
            LOG.warning("dashboard | logbuch_schreibfehler | grund=" + schreibfehler);
            e.put("nr", 0L);
            e.put("gespeichert", false);
        }
        ring.addLast(e);
        while (ring.size() > RING) {
            ring.removeFirst();
        }
    }

    private void schreibe(byte[] line) throws IOException {
        if (größe > 0 && größe + line.length > maxFile) {
            wechsle();
        }
        boolean neu = !Files.exists(file);
        Files.write(file, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        if (neu) {
            try {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException x) {
                // Windows (Tests): keine POSIX-Rechte; der Dienst läuft nur unter Linux.
                LOG.fine("dashboard | keine_posix_rechte");
            }
        }
        größe += line.length;
    }

    /** Volle Datei beiseitelegen (Name trägt ihre letzte Nummer), die ältesten über die Grenze hinaus löschen. */
    private void wechsle() throws IOException {
        Path ziel = file.resolveSibling(String.format(Locale.ROOT, "logbuch-%010d.jsonl", letzteNr));
        Files.move(file, ziel, StandardCopyOption.ATOMIC_MOVE);
        größe = 0;
        List<Path> alt = alteDateien();
        for (int i = 0; i < alt.size() - keepFiles; i++) {
            Files.deleteIfExists(alt.get(i));
        }
    }

    /** Beiseitegelegte Dateien, älteste zuerst (die Nummer im Namen ist zehnstellig, also sortiert der Name). */
    private List<Path> alteDateien() throws IOException {
        List<Path> out = new ArrayList<>();
        Path dir = file.toAbsolutePath().getParent();
        if (dir == null || !Files.isDirectory(dir)) {
            return out;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "logbuch-*.jsonl")) {
            for (Path p : ds) {
                if (ALT.matcher(p.getFileName().toString()).matches() && Files.isRegularFile(p)) {
                    out.add(p);
                }
            }
        }
        out.sort((a, b) -> a.getFileName().toString().compareTo(b.getFileName().toString()));
        return out;
    }

    // ---------------------------------------------------------------- laden

    /**
     * Beim Start: laufende Datei lesen, Kette fortsetzen, die letzten Einträge in den Speicher. Eine abgeschnittene
     * letzte Zeile (Absturz oder Stromausfall mitten im Schreiben – jede vollständige endet mit Zeilenumbruch) wird
     * entfernt; sie war nie ein Eintrag, und ohne das stünde die Kette danach für immer als unterbrochen da.
     * Alles andere Auffällige bleibt in der Datei und steht in {@link #stand} – ändern darf das Logbuch daran nichts.
     */
    private void lade() {
        try {
            List<Path> alt = alteDateien();
            if (!alt.isEmpty()) {
                // Anschluss für den Fall, dass die laufende Datei (noch) leer ist: letzte Zeile der neuesten alten.
                List<String> l = zeilen(alt.get(alt.size() - 1));
                for (int i = l.size() - 1; i >= 0; i--) {
                    Zeile z = lese(l.get(i));
                    if (z.ok()) {
                        letzteNr = z.nr();
                        letzterHash = z.hash();
                        break;
                    }
                }
            }
            if (!Files.isRegularFile(file)) {
                return;
            }
            stutze();
            größe = Files.size(file);
            boolean erste = true;
            int nr = 0;
            for (String line : zeilen(file)) {
                nr++;
                Zeile z = lese(line);
                if (!z.ok()) {
                    merke(DATEI + " Zeile " + nr + ": " + z.grund());
                    continue;
                }
                // Die erste Zeile darf an eine aufgeräumte ältere Datei anschließen, die es nicht mehr gibt.
                if (!(erste && alt.isEmpty())) {
                    if (!z.vor().equals(letzterHash)) {
                        merke(DATEI + " Zeile " + nr + ": passt nicht an den Eintrag davor (Kette unterbrochen)");
                    } else if (z.nr() != letzteNr + 1) {
                        merke(DATEI + " Zeile " + nr + ": Nummer springt von " + letzteNr + " auf " + z.nr());
                    }
                }
                erste = false;
                letzteNr = z.nr();
                letzterHash = z.hash();
                ring.addLast(z.felder());
                while (ring.size() > RING) {
                    ring.removeFirst();
                }
            }
        } catch (IOException | RuntimeException e) {
            // Unlesbar: leer weiterschreiben statt den Dienst nicht zu starten; der Befund steht auf der Seite.
            merke("Logbuch beim Start nicht lesbar: " + (e.getMessage() == null ? e.getClass().getSimpleName()
                    : e.getMessage()));
        }
    }

    private void merke(String befund) {
        if (ladeBefund == null) {
            ladeBefund = befund;
            LOG.warning("dashboard | logbuch_auffällig | " + befund);
        }
    }

    /** Abgeschnittenes Ende (ohne Zeilenumbruch) entfernen; siehe {@link #lade}. */
    private void stutze() throws IOException {
        byte[] raw = Files.readAllBytes(file);
        if (raw.length == 0 || raw[raw.length - 1] == '\n') {
            return;
        }
        int end = raw.length - 1;
        while (end >= 0 && raw[end] != '\n') {
            end--;
        }
        try (FileChannel c = FileChannel.open(file, StandardOpenOption.WRITE)) {
            c.truncate(end + 1L);
        }
        LOG.warning("dashboard | logbuch_gestutzt | bytes=" + (raw.length - end - 1)
                + " grund=unvollständige letzte Zeile (Absturz beim Schreiben)");
    }

    private static List<String> zeilen(Path p) throws IOException {
        if (Files.size(p) > MAX_FILE + (1 << 20)) {
            throw new IOException(p.getFileName() + " ist größer, als das Logbuch je schreibt");
        }
        List<String> out = new ArrayList<>();
        for (String l : new String(Files.readAllBytes(p), StandardCharsets.UTF_8).split("\n")) {
            if (!l.isEmpty()) {
                out.add(l);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- lesen

    /**
     * Neueste zuerst. {@code suche}: jedes Wort muss in wer, Aktion, Einzelheiten oder Meldung stehen (ohne
     * Groß/Klein); {@code weg}: web, mcp, automatik, system oder leer; {@code nurAuffällig}: alles außer „ok“.
     */
    synchronized Map<String, Object> liste(int max, String suche, String weg, boolean nurAuffällig) {
        String[] wörter = suche == null || suche.isBlank() ? new String[0]
                : suche.strip().toLowerCase(Locale.ROOT).split("\\s+");
        List<Map<String, Object>> out = new ArrayList<>();
        int treffer = 0;
        var it = ring.descendingIterator();
        while (it.hasNext()) {
            Map<String, Object> e = it.next();
            if (weg != null && !weg.isBlank() && !weg.strip().equals(e.get("weg"))
                    || nurAuffällig && "ok".equals(e.get("ergebnis"))) {
                continue;
            }
            String text = (e.get("wer") + " " + e.get("aktion") + " " + e.get("details") + " " + e.get("meldung"))
                    .toLowerCase(Locale.ROOT);
            if (!java.util.Arrays.stream(wörter).allMatch(text::contains)) {
                continue;
            }
            treffer++;
            if (out.size() < max) {
                out.add(new LinkedHashMap<>(e));
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("einträge", out);
        m.put("treffer", treffer);
        m.put("stand", stand());
        return m;
    }

    /** Kopfwerte für die Seite: wie viel, wie alt, ob beim Laden oder Schreiben etwas auffiel. */
    synchronized Map<String, Object> stand() {
        long tag = clock.millis() - 86_400_000L;
        long auffällig = ring.stream().filter(e -> !"ok".equals(e.get("ergebnis"))
                && e.get("zeit_ms") instanceof Long t && t >= tag).count();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("gesamt", letzteNr);
        m.put("im_speicher", ring.size());
        m.put("älteste_ms", ring.isEmpty() ? 0L : ring.peekFirst().get("zeit_ms"));
        m.put("auffällig_24h", auffällig);
        m.put("datei_bytes", größe);
        m.put("kopf_nr", letzteNr);
        m.put("kopf_hash", letzterHash.substring(0, 16));
        m.put("lade_befund", ladeBefund == null ? "" : ladeBefund);
        m.put("schreibfehler", schreibfehler == null ? "" : schreibfehler);
        return m;
    }

    /**
     * Die ganze Kette von der ältesten Datei bis zur laufenden nachrechnen (liest alles von der Platte, nicht aus dem
     * Speicher – sonst prüfte das Logbuch nur sich selbst). Meldet die erste Abweichung mit Datei und Zeile.
     */
    synchronized Map<String, Object> prüfen() {
        Map<String, Object> m = new LinkedHashMap<>();
        long einträge = 0;
        long ersteNr = 0;
        int dateien = 0;
        String vor = null;
        long nr = -1;
        String fehler = null;
        try {
            List<Path> alle = alteDateien();
            if (Files.isRegularFile(file)) {
                alle.add(file);
            }
            for (Path p : alle) {
                dateien++;
                int zeile = 0;
                for (String line : zeilen(p)) {
                    zeile++;
                    Zeile z = lese(line);
                    String ort = p.getFileName() + " Zeile " + zeile + ": ";
                    if (!z.ok()) {
                        fehler = ort + z.grund();
                    } else if (vor != null && !z.vor().equals(vor)) {
                        fehler = ort + "passt nicht an den Eintrag davor (Kette unterbrochen)";
                    } else if (nr >= 0 && z.nr() != nr + 1) {
                        fehler = ort + "Nummer springt von " + nr + " auf " + z.nr() + " (Einträge fehlen)";
                    }
                    if (fehler != null) {
                        break;
                    }
                    if (einträge == 0) {
                        ersteNr = z.nr();
                    }
                    vor = z.hash();
                    nr = z.nr();
                    einträge++;
                }
                if (fehler != null) {
                    break;
                }
            }
            if (fehler == null && einträge == 0 && letzteNr > 0) {
                fehler = "Die Dateien des Logbuchs fehlen (Stand im Speicher: Nr. " + letzteNr + ")";
            } else if (fehler == null && einträge > 0 && (nr != letzteNr || !letzterHash.equals(vor))) {
                fehler = "Das Ende der Datei passt nicht zum Stand im Speicher (Nr. " + nr + " statt " + letzteNr
                        + ") – jemand anderes hat die Datei verändert";
            }
        } catch (IOException | RuntimeException e) {
            fehler = "Logbuch nicht lesbar: " + (e.getMessage() == null ? e.getClass().getSimpleName()
                    : e.getMessage());
        }
        m.put("ok", fehler == null);
        m.put("einträge", einträge);
        m.put("dateien", dateien);
        m.put("erste_nr", ersteNr);
        m.put("kopf_nr", letzteNr);
        m.put("kopf_hash", letzterHash.substring(0, 16));
        m.put("grund", fehler == null ? "" : fehler);
        if (fehler != null) {
            LOG.warning("dashboard | logbuch_kette | " + fehler);
        }
        return m;
    }
}
