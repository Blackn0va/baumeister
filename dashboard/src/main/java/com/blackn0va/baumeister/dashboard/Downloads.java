package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Link-Downloader (2026-12-14): Videos, Streams und eingebettete Videos über yt-dlp auf dev01 laden und danach im
 * Browser herunterladen.
 *
 * Warum so gebaut:
 * - yt-dlp läuft NICHT im Dashboard-Prozess. Der Dienst hat MemoryMax=200M, ein Download mit ffmpeg-Zusammenführen
 *   darin hätte im Ernstfall das Dashboard selbst vom OOM-Killer abschießen lassen. Stattdessen startet der Root-Helfer
 *   je Auftrag eine eigene, abgeschottete systemd-Einheit (baumeister-download-&lt;id&gt;) als Benutzer des Dashboards –
 *   mit eigener Speichergrenze, Laufzeitgrenze und Netzsperre für das Heimnetz (gegen SSRF über eine präparierte
 *   Seite, OWASP A10). Der Helfer liest dabei keine Datei aus dem Auftragsordner als root.
 * - Die Adresse geht nie über die Befehlszeile, sondern als url.txt (--batch-file): Ein Link, der mit „-“ beginnt oder
 *   Leerzeichen trägt, kann so keine Option von yt-dlp werden.
 * - Grenzen: höchstens MAX_AKTIV gleichzeitig, mindestens MIN_FREI frei auf der Platte, alle Downloads zusammen
 *   höchstens MAX_GESAMT. Ein Livestream läuft höchstens die gewählten Minuten (RuntimeMaxSec), dann endet die
 *   Aufnahme mit dem, was bis dahin da ist.
 *
 * Threads: von WebServer aus (synchronized). Fehler: Dashboard.UserError mit deutschem Text, IOException nach außen.
 */
final class Downloads {

    private static final Logger LOG = Logger.getLogger("dashboard");

    static final Pattern ID = Pattern.compile("\\d{8}-\\d{6}-[a-z0-9]{4}");
    static final List<String> ARTEN = List.of("beste", "1080", "720", "audio");
    static final int MAX_AKTIV = 2;
    static final int MAX_MINUTEN = 360;
    static final long MIN_FREI = 5L * 1024 * 1024 * 1024;
    static final long MAX_GESAMT = 40L * 1024 * 1024 * 1024;
    static final int MAX_URL = 2000;
    /** Aufbewahrung in Tagen, wenn nichts eingestellt ist; 0 = nie automatisch löschen. */
    static final int AUFBEWAHREN_STANDARD = 7;
    static final int AUFBEWAHREN_MAX = 365;
    /** Dateien, die zum Auftrag gehören und nicht zum Herunterladen angeboten werden. */
    static final Set<String> INTERN = Set.of("url.txt", "auftrag.properties", "ausgabe.log", "ende", ".cache",
            "einstellungen.properties");

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})");
    private static final Pattern FORTSCHRITT = Pattern.compile(
            "\\[fortschritt] *([0-9.]+)% *(\\S*) *(\\S*)");
    private final SecureRandom random = new SecureRandom();

    private final Path dir;
    private final Clock clock;
    private final Commands.Privileged helper;
    private Set<String> active = Set.of();
    private long activeAt = Long.MIN_VALUE / 2;

    Downloads(Path dir, Clock clock, Commands.Privileged helper) {
        this.dir = dir;
        this.clock = clock;
        this.helper = helper;
    }

    /**
     * Adresse prüfen. Nur http/https, kein Benutzer:Passwort in der Adresse, kein localhost und keine privaten oder
     * lokalen IP-Adressen als Host. Das ist die erste Schranke; die maßgebliche ist die Netzsperre der Einheit (sie
     * greift auch bei Weiterleitungen und Hostnamen, die auf das Heimnetz zeigen). Rein, testbar.
     */
    static String checkUrl(String raw) throws Dashboard.UserError {
        String url = raw == null ? "" : raw.strip();
        if (url.length() < 10 || url.length() > MAX_URL) {
            throw new Dashboard.UserError(400, "Adresse fehlt oder ist zu lang (höchstens " + MAX_URL + " Zeichen).");
        }
        if (url.chars().anyMatch(c -> c <= 0x20 || c == 0x7f)) {
            throw new Dashboard.UserError(400, "Leer- oder Steuerzeichen in der Adresse.");
        }
        URI u;
        try {
            u = new URI(url);
        } catch (URISyntaxException e) {
            throw new Dashboard.UserError(400, "Keine gültige Adresse.");
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(java.util.Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new Dashboard.UserError(400, "Nur Adressen mit http:// oder https://.");
        }
        if (u.getRawUserInfo() != null) {
            throw new Dashboard.UserError(400, "Adressen mit Benutzername oder Passwort werden nicht geladen.");
        }
        String host = u.getHost() == null ? "" : u.getHost().toLowerCase(java.util.Locale.ROOT);
        if (host.isEmpty()) {
            throw new Dashboard.UserError(400, "Adresse ohne Host.");
        }
        if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local")
                || host.endsWith(".fritz.box") || host.endsWith(".lan") || host.endsWith(".internal")
                || !host.contains(".") && !host.startsWith("[")) {
            throw new Dashboard.UserError(400, "Adressen im Heimnetz werden nicht geladen.");
        }
        if (host.startsWith("[")) {
            throw new Dashboard.UserError(400, "IPv6-Adressen direkt als Host werden nicht geladen – bitte den Namen.");
        }
        Matcher m = IPV4.matcher(host);
        if (m.matches()) {
            int a = Integer.parseInt(m.group(1));
            int b = Integer.parseInt(m.group(2));
            if (a == 0 || a == 10 || a == 127 || a >= 224 || a == 169 && b == 254 || a == 172 && b >= 16 && b <= 31
                    || a == 192 && b == 168 || a == 100 && b >= 64 && b <= 127) {
                throw new Dashboard.UserError(400, "Adressen im Heimnetz werden nicht geladen.");
            }
        }
        return url;
    }

    synchronized Map<String, Object> start(String rawUrl, String art, int minuten, String by)
            throws Dashboard.UserError, IOException {
        return start(rawUrl, art, minuten, false, false, by);
    }

    /**
     * Zusatzwünsche (2026-12-16) gehen als Anhang an der Art zum Helfer („720+ut+live“), nicht als eigene Angabe: Die
     * erste Schranke (Commands.REQUEST) lässt hinter dem Befehl höchstens vier Angaben zu, und „download start“ braucht
     * mit Kennung, Art und Dauer schon alle vier. Der Helfer prüft den Anhang selbst gegen eine feste Liste.
     */
    synchronized Map<String, Object> start(String rawUrl, String art, int minuten, boolean untertitel,
            boolean vonAnfang, String by) throws Dashboard.UserError, IOException {
        String url = checkUrl(rawUrl);
        if (art == null || !ARTEN.contains(art)) {
            throw new Dashboard.UserError(400, "Art: beste, 1080, 720 oder audio.");
        }
        String token = art + (untertitel ? "+ut" : "") + (vonAnfang ? "+live" : "");
        if (minuten < 1 || minuten > MAX_MINUTEN) {
            throw new Dashboard.UserError(400, "Höchstdauer 1 bis " + MAX_MINUTEN + " Minuten.");
        }
        Files.createDirectories(dir);
        if (activeIds(true).size() >= MAX_AKTIV) {
            throw new Dashboard.UserError(409, "Es laufen schon " + MAX_AKTIV + " Downloads – erst einen abwarten.");
        }
        long free = Files.getFileStore(dir).getUsableSpace();
        if (free < MIN_FREI) {
            throw new Dashboard.UserError(507, "Zu wenig Platz auf dev01 (frei: " + free / (1024 * 1024) + " MB).");
        }
        long used = size(dir);
        if (used >= MAX_GESAMT) {
            throw new Dashboard.UserError(507, "Die Downloads belegen schon " + used / (1024 * 1024 * 1024)
                    + " GB – erst alte löschen.");
        }
        String id = STAMP.format(clock.instant().atZone(ZoneId.systemDefault())) + "-" + suffix();
        Path job = Files.createDirectory(dir.resolve(id));
        Files.writeString(job.resolve("url.txt"), url + "\n", StandardCharsets.UTF_8);
        Files.writeString(job.resolve("ausgabe.log"), "", StandardCharsets.UTF_8);
        Properties p = new Properties();
        p.setProperty("url", url);
        p.setProperty("art", art);
        p.setProperty("minuten", Integer.toString(minuten));
        p.setProperty("untertitel", Boolean.toString(untertitel));
        p.setProperty("live", Boolean.toString(vonAnfang));
        p.setProperty("von", by);
        p.setProperty("start_ms", Long.toString(clock.millis()));
        store(job, p);
        Commands.Result r = helper.call("download start " + id + " " + token + " " + minuten);
        activeAt = Long.MIN_VALUE / 2;
        if (!r.ok()) {
            p.setProperty("fehler", "Start abgelehnt: " + r.output().strip());
            store(job, p);
            throw new Dashboard.UserError(502, "Helfer: " + r.output().strip());
        }
        LOG.info("dashboard | download_start | von=" + by + " id=" + id + " art=" + token + " host="
                + URI.create(url).getHost());
        return Map.of("id", id);
    }

    synchronized List<Map<String, Object>> list() throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        Set<String> on = activeIds(false);
        List<Map<String, Object>> out = new ArrayList<>();
        List<Path> jobs;
        try (Stream<Path> s = Files.list(dir)) {
            jobs = s.filter(x -> ID.matcher(x.getFileName().toString()).matches()
                    && Files.isDirectory(x, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.comparing((Path x) -> x.getFileName().toString()).reversed()).toList();
        }
        for (Path job : jobs) {
            out.add(describe(job, on.contains(job.getFileName().toString())));
        }
        return out;
    }

    private Map<String, Object> describe(Path job, boolean running) throws IOException {
        Properties p = load(job);
        Map<String, Object> m = new LinkedHashMap<>();
        String id = job.getFileName().toString();
        m.put("id", id);
        m.put("url", p.getProperty("url", ""));
        m.put("art", p.getProperty("art", ""));
        m.put("minuten", p.getProperty("minuten", ""));
        m.put("untertitel", Boolean.parseBoolean(p.getProperty("untertitel")));
        m.put("live", Boolean.parseBoolean(p.getProperty("live")));
        m.put("start_ms", parseLong(p.getProperty("start_ms")));
        List<String> lines = tail(job.resolve("ausgabe.log"), 64 * 1024);
        m.putAll(progress(lines));
        String end = readSmall(job.resolve("ende"));
        String state;
        if (running) {
            state = "läuft";
        } else if (p.getProperty("fehler") != null) {
            state = "fehler";
            m.put("fehler", p.getProperty("fehler"));
        } else if (end == null) {
            // Ohne Endmarke und nicht mehr aktiv: gestoppt oder Zeitgrenze erreicht (die Einheit wurde beendet).
            state = "beendet";
        } else {
            state = end.strip().equals("0") ? "fertig" : "fehler";
        }
        m.put("zustand", state);
        List<Map<String, Object>> files = new ArrayList<>();
        long total = 0;
        try (Stream<Path> s = Files.list(job)) {
            for (Path f : s.sorted().toList()) {
                String n = f.getFileName().toString();
                if (INTERN.contains(n) || !Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                long b = Files.size(f);
                total += b;
                files.add(Map.of("name", n, "bytes", b));
            }
        }
        m.put("dateien", files);
        m.put("bytes", total);
        return m;
    }

    /** Fortschritt und letzter Fehler aus der Ausgabe von yt-dlp (--progress-template, --newline). Rein, testbar. */
    static Map<String, Object> progress(List<String> lines) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = lines.size() - 1; i >= 0; i--) {
            Matcher f = FORTSCHRITT.matcher(lines.get(i));
            if (f.find()) {
                try {
                    m.put("prozent", Double.parseDouble(f.group(1)));
                } catch (NumberFormatException e) {
                    continue; // „N/A“ o. ä. – ältere Zeile nehmen
                }
                m.put("tempo", f.group(2).equals("Unknown") || f.group(2).equals("NA") ? "" : f.group(2));
                m.put("rest", f.group(3).equals("Unknown") || f.group(3).equals("NA") ? "" : f.group(3));
                break;
            }
        }
        for (int i = lines.size() - 1; i >= 0; i--) {
            String l = lines.get(i);
            if (l.startsWith("ERROR:")) {
                String t = l.substring(6).strip();
                m.put("meldung", t.length() > 300 ? t.substring(0, 300) + "…" : t);
                break;
            }
        }
        if (!m.containsKey("meldung") && !lines.isEmpty()) {
            String last = lines.get(lines.size() - 1).strip();
            m.put("zeile", last.length() > 200 ? last.substring(0, 200) + "…" : last);
        }
        return m;
    }

    synchronized String stop(String id, String by) throws Dashboard.UserError, IOException {
        check(id);
        Commands.Result r = helper.call("download stopp " + id);
        activeAt = Long.MIN_VALUE / 2;
        if (!r.ok()) {
            throw new Dashboard.UserError(502, "Helfer: " + r.output().strip());
        }
        LOG.info("dashboard | download_stopp | von=" + by + " id=" + id);
        return "Angehalten – was bis jetzt geladen ist, bleibt liegen.";
    }

    synchronized String delete(String id, String by) throws Dashboard.UserError, IOException {
        Path job = check(id);
        if (activeIds(true).contains(id)) {
            throw new Dashboard.UserError(409, "Läuft noch – erst anhalten.");
        }
        long bytes = size(job);
        try (Stream<Path> s = Files.walk(job)) {
            for (Path x : s.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(x);
            }
        }
        LOG.info("dashboard | download_gelöscht | von=" + by + " id=" + id + " bytes=" + bytes);
        return "Gelöscht (" + bytes / (1024 * 1024) + " MB frei).";
    }

    /** Datei eines Auftrags zum Herunterladen – nur Namen, die die Auflistung selbst liefert. */
    synchronized Path file(String id, String name) throws Dashboard.UserError, IOException {
        Path job = check(id);
        if (name == null || name.isEmpty() || INTERN.contains(name) || name.contains("/") || name.contains("\\")
                || name.startsWith(".")) {
            throw new Dashboard.UserError(400, "Ungültiger Dateiname.");
        }
        Path f = job.resolve(name).normalize();
        if (!f.getParent().equals(job) || !Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
            throw new Dashboard.UserError(404, "Datei nicht gefunden.");
        }
        return f;
    }

    synchronized String updateTool(String by) throws Dashboard.UserError, IOException {
        Commands.Result r = helper.call("download werkzeug");
        if (!r.ok()) {
            throw new Dashboard.UserError(502, "Werkzeuge aktualisieren: " + r.output().strip());
        }
        LOG.info("dashboard | download_werkzeug | von=" + by + " " + r.output().strip());
        return r.output().strip();
    }

    /** Eingestellte Aufbewahrung in Tagen (0 = nie automatisch löschen). */
    synchronized int keepDays() {
        Path f = dir.resolve("einstellungen.properties");
        Properties p = new Properties();
        if (Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
            try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                p.load(r);
            } catch (IOException e) {
                LOG.warning("dashboard | download_einstellungen_unlesbar | grund=" + e.getMessage());
                return AUFBEWAHREN_STANDARD;
            }
        }
        int d = (int) parseLong(p.getProperty("aufbewahren_tage", Integer.toString(AUFBEWAHREN_STANDARD)));
        return d < 0 || d > AUFBEWAHREN_MAX ? AUFBEWAHREN_STANDARD : d;
    }

    synchronized String setKeepDays(int days, String by) throws Dashboard.UserError, IOException {
        if (days < 0 || days > AUFBEWAHREN_MAX) {
            throw new Dashboard.UserError(400, "Aufbewahrung 0 (nie löschen) bis " + AUFBEWAHREN_MAX + " Tage.");
        }
        Files.createDirectories(dir);
        Properties p = new Properties();
        p.setProperty("aufbewahren_tage", Integer.toString(days));
        Path tmp = dir.resolve("einstellungen.properties.neu");
        try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
            p.store(w, "Link-Downloader");
        }
        Files.move(tmp, dir.resolve("einstellungen.properties"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        LOG.info("dashboard | download_aufbewahren | von=" + by + " tage=" + days);
        return days == 0 ? "Downloads werden nicht mehr automatisch gelöscht."
                : "Fertige Downloads werden nach " + days + " Tagen gelöscht.";
    }

    /**
     * Aufräumen (2026-12-16): löscht alle nicht laufenden Aufträge, die älter als {@code olderThanMs} sind
     * ({@code 0} = alle nicht laufenden). Vorher wuchs der Ordner bis zur 40-GB-Grenze, und dann lehnte jeder neue
     * Download ab, bis jemand von Hand löschte. Laufende fasst es nie an – die Liste der laufenden kommt frisch von
     * systemd; ist der Helfer nicht erreichbar, räumt es gar nicht auf (fail-closed: lieber ein Download zu viel
     * liegen lassen als einen laufenden unter den Füßen wegziehen).
     */
    synchronized Map<String, Object> cleanUp(long olderThanMs, String by) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("gelöscht", 0);
        m.put("bytes", 0L);
        if (!Files.isDirectory(dir)) {
            return m;
        }
        Commands.Result r;
        try {
            r = helper.call("download aktiv");
        } catch (IOException e) {
            LOG.fine("dashboard | download_aufräumen_übersprungen | grund=" + e);
            return m;
        }
        if (!r.ok()) {
            return m;
        }
        Set<String> running = new java.util.HashSet<>();
        for (String l : r.output().split("\n")) {
            running.add(l.strip());
        }
        long now = clock.millis();
        int n = 0;
        long bytes = 0;
        try (Stream<Path> s = Files.list(dir)) {
            for (Path job : s.toList()) {
                String id = job.getFileName().toString();
                if (!ID.matcher(id).matches() || !Files.isDirectory(job, LinkOption.NOFOLLOW_LINKS)
                        || running.contains(id)) {
                    continue;
                }
                long started = parseLong(load(job).getProperty("start_ms"));
                if (started <= 0) {
                    started = Files.getLastModifiedTime(job, LinkOption.NOFOLLOW_LINKS).toMillis();
                }
                if (olderThanMs > 0 && now - started < olderThanMs) {
                    continue;
                }
                bytes += size(job);
                try (Stream<Path> w = Files.walk(job)) {
                    for (Path x : w.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(x);
                    }
                }
                n++;
            }
        }
        if (n > 0) {
            LOG.info("dashboard | download_aufgeräumt | von=" + by + " anzahl=" + n + " bytes=" + bytes);
        }
        m.put("gelöscht", n);
        m.put("bytes", bytes);
        return m;
    }

    /** Takt (stündlich aus Main): alte Downloads nach der eingestellten Aufbewahrung löschen. */
    void cleanUpTick() {
        int days = keepDays();
        if (days == 0) {
            return;
        }
        try {
            cleanUp(days * 86_400_000L, "aufbewahrung");
        } catch (IOException e) {
            LOG.warning("dashboard | download_aufräumen_fehler | grund=" + e.getMessage());
        }
    }

    synchronized Map<String, Object> overview() throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("aufträge", list());
        m.put("aufbewahren_tage", keepDays());
        m.put("belegt", Files.isDirectory(dir) ? size(dir) : 0L);
        m.put("grenze", MAX_GESAMT);
        m.put("frei", Files.isDirectory(dir) ? Files.getFileStore(dir).getUsableSpace() : 0L);
        return m;
    }

    private Path check(String id) throws Dashboard.UserError {
        if (id == null || !ID.matcher(id).matches()) {
            throw new Dashboard.UserError(400, "Ungültige Kennung.");
        }
        Path job = dir.resolve(id);
        if (!Files.isDirectory(job, LinkOption.NOFOLLOW_LINKS)) {
            throw new Dashboard.UserError(404, "Kein Download mit dieser Kennung.");
        }
        return job;
    }

    /** Laufende Aufträge laut systemd (über den Helfer), 3 s zwischengespeichert. Fehler = keiner läuft (Anzeige). */
    private Set<String> activeIds(boolean fresh) {
        long now = clock.millis();
        if (!fresh && now - activeAt < 3000) {
            return active;
        }
        activeAt = now;
        try {
            Commands.Result r = helper.call("download aktiv");
            Set<String> s = new java.util.HashSet<>();
            if (r.ok()) {
                for (String l : r.output().split("\n")) {
                    if (ID.matcher(l.strip()).matches()) {
                        s.add(l.strip());
                    }
                }
            }
            active = Set.copyOf(s);
        } catch (IOException e) {
            // fail-open nur für die Anzeige; start() zählt dann eben 0 laufende – die Einheiten selbst begrenzen
            // Speicher und Dauer, und der Helfer startet keine zweite Einheit mit derselben Kennung.
            LOG.fine("dashboard | download_aktiv_unbekannt | grund=" + e);
            active = Set.of();
        }
        return active;
    }

    private String suffix() {
        String abc = "abcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            b.append(abc.charAt(random.nextInt(abc.length())));
        }
        return b.toString();
    }

    private static long size(Path p) throws IOException {
        try (Stream<Path> s = Files.walk(p)) {
            return s.filter(x -> Files.isRegularFile(x, LinkOption.NOFOLLOW_LINKS)).mapToLong(x -> {
                try {
                    return Files.size(x);
                } catch (IOException e) {
                    return 0; // gerade gelöscht oder umbenannt (läuft) – zählt nicht
                }
            }).sum();
        }
    }

    private static void store(Path job, Properties p) throws IOException {
        Path tmp = job.resolve("auftrag.properties.neu");
        try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
            p.store(w, "Download-Auftrag");
        }
        Files.move(tmp, job.resolve("auftrag.properties"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static Properties load(Path job) {
        Properties p = new Properties();
        Path f = job.resolve("auftrag.properties");
        if (Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
            try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                p.load(r);
            } catch (IOException e) {
                p.setProperty("fehler", "Auftrag unlesbar.");
            }
        }
        return p;
    }

    private static List<String> tail(Path f, int max) {
        if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        try (var ch = java.nio.channels.FileChannel.open(f)) {
            long size = ch.size();
            long from = Math.max(0, size - max);
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate((int) (size - from));
            ch.read(buf, from);
            String text = new String(buf.array(), 0, buf.position(), StandardCharsets.UTF_8);
            return text.lines().map(l -> l.contains("\r") ? l.substring(l.lastIndexOf('\r') + 1) : l).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static String readSmall(Path f) {
        try {
            return Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS) && Files.size(f) < 64 ? Files.readString(f) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static long parseLong(String s) {
        try {
            return s == null ? 0 : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
