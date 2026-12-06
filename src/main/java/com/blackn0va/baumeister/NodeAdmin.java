package com.blackn0va.baumeister;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

/**
 * Rechenknoten verwalten (Vertrag v014, AK-48): /bm knoten zeigt, wer am Relay hängt, und pflegt die Knotendatei, die
 * das Relay alle 2 s neu liest (relay RelayConfig.readNodeFile, knoten.datei).
 *
 * Ablauf für einen Mitspieler mit Grafikkarte: Er stellt in der Baumeister-App „Meine Grafikkarte anderen Servern zur
 * Verfügung stellen“ an, kopiert dort seinen Fingerabdruck und tippt /bm knoten anmelden &lt;fingerabdruck&gt;. Ein
 * Admin gibt ihn mit /bm knoten freigeben &lt;spieler&gt; frei. Ohne Freigabe kommt der PC nicht durch den
 * TLS-Handshake des Relays – es gibt keinen offenen Beitritt.
 *
 * Was ein Knoten sieht: nur Baupläne von Spielern ohne Admin- und Gefahr-Recht (BuildService.openToNodes), nie Vera,
 * Sprache, Stadt, Admin-Bauten. Das erzwingt das Relay (Hub), nicht diese Klasse.
 *
 * Die Datei enthält nur knoten.&lt;name&gt;=sha256:… – das Relay verwirft sie ganz, sobald etwas anderes darin steht
 * (fail-closed). Deshalb schreibt diese Klasse sie immer vollständig neu (Nachbardatei + Umbenennen), nie angehängt.
 *
 * Threads: Hauptthread (Befehle); Dateizugriffe sind klein (≤ 64 KiB). Fehler: IOException → Meldung an den Absender.
 */
final class NodeAdmin implements BuildService.NodeOutcomes {

    private static final Logger LOG = Logger.getLogger("Baumeister");

    static final String PERMISSION = "baumeister.knoten";
    static final String SECTION = "fernverbindung.knoten";
    /** Präfix der eigenen Apps in der relay.properties (RelayConfig: erlaubt.<name>). */
    static final String OWN_PREFIX = "erlaubt.";
    static final Pattern NAME = Pattern.compile("[a-z0-9-]{1,32}");
    static final Pattern PIN = Pattern.compile("sha256:[0-9a-f]{64}");
    private static final String PREFIX = "knoten.";
    /** Grenze der Relay-Konfiguration (RelayConfig.MAX_FILE). */
    private static final int MAX_FILE = 64 * 1024;

    /** Eine Zeile der Statusdatei des Relays (relay StatusFile). */
    record Entry(String app, String klasse, int max, int running, long done, String leistung, long measuredBps,
            String device) {

        boolean node() {
            return klasse.equals("knoten");
        }
    }

    /**
     * fernverbindung.knoten.*: an = Baupläne dürfen an Knoten; datei = Knotendatei (leer = Verwaltung aus);
     * relay-konfig = relay.properties des Relays, nur gelesen, um eigene Apps (erlaubt.*) zu erkennen.
     */
    record Config(boolean enabled, Path nodeFile, Path statusFile, Path requestFile, Path relayConfig,
            Path ledgerFile, int revokeAfter) {

        Config(boolean enabled, Path nodeFile, Path statusFile, Path requestFile) {
            this(enabled, nodeFile, statusFile, requestFile, null, null, DEFAULT_REVOKE_AFTER);
        }

        static Config from(FileConfiguration c, Path dataFolder) {
            String file = c.getString(SECTION + ".datei", "").strip();
            String status = c.getString(SECTION + ".status-datei", "/run/baumeister-relay/status").strip();
            String relay = c.getString(SECTION + ".relay-konfig", "/etc/baumeister-relay/relay.properties").strip();
            return new Config(c.getBoolean(SECTION + ".an", true), file.isEmpty() ? null : Path.of(file),
                    status.isEmpty() ? null : Path.of(status), dataFolder.resolve("knoten-anmeldungen.properties"),
                    relay.isEmpty() ? null : Path.of(relay), dataFolder.resolve("knoten-statistik.properties"),
                    Math.clamp(c.getInt(SECTION + ".entzug-nach-fehlschlägen", DEFAULT_REVOKE_AFTER), 0, 20));
        }
    }

    /**
     * Verworfene Pläne in Folge bis zum automatischen Entzug. 3: Eine einzelne verworfene Antwort passiert auch der
     * eigenen Grafikkarte (dev01 bis 2026-12-06: „plan_verworfen“ vereinzelt), drei hintereinander deuten auf ein zu
     * kleines Modell oder Unfug. Nicht gemessen, gewählt; 0 = nie.
     */
    static final int DEFAULT_REVOKE_AFTER = 3;

    private volatile Config config;
    /** Statistik, beim ersten Zugriff aus ledgerFile geladen. Hauptthread. */
    private NodeLedger ledger;

    NodeAdmin(Config config) {
        this.config = config;
    }

    void reconfigure(Config c) {
        config = c;
    }

    Config config() {
        return config;
    }

    // ------------------------------------------------------------------ rein, testbar

    /** Name aus einem Spielernamen: klein, nur a–z, 0–9, „-“ (Pin-Namen des Relays). */
    static String nameFor(String player) {
        String n = player.toLowerCase(Locale.ROOT).replace('_', '-').replaceAll("[^a-z0-9-]", "");
        return n.length() > 32 ? n.substring(0, 32) : n;
    }

    /**
     * Fingerabdruck aus der Eingabe: die App zeigt „sha256:“ + 64 Hex; Groß-/Kleinschreibung und Doppelpunkte zwischen
     * Bytepaaren (wie Windows sie zeigt) werden angenommen. Leer, wenn es keiner ist.
     */
    static Optional<String> normalizePin(String input) {
        String s = input.strip().toLowerCase(Locale.ROOT);
        if (s.startsWith("sha256:")) {
            s = s.substring(7);
        }
        s = s.replace(":", "");
        String pin = "sha256:" + s;
        return PIN.matcher(pin).matches() ? Optional.of(pin) : Optional.empty();
    }

    /** Zeilen knoten.<name>=<pin> in Dateireihenfolge; Kommentare und Leerzeilen übersprungen, sonst IOException. */
    static Map<String, String> parse(String text) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        for (String raw : text.split("\n", -1)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0 || !line.startsWith(PREFIX)) {
                throw new IOException("Zeile ohne knoten.<name>=…: " + line);
            }
            String name = line.substring(PREFIX.length(), eq).strip();
            String pin = line.substring(eq + 1).strip();
            if (!NAME.matcher(name).matches() || !PIN.matcher(pin).matches() || out.put(name, pin) != null) {
                throw new IOException("Ungültige oder doppelte Zeile: " + name);
            }
        }
        return out;
    }

    static String render(Map<String, String> nodes) {
        StringBuilder b = new StringBuilder("# Rechenknoten – gepflegt mit /bm knoten (Baumeister-Plugin). Das Relay liest\n"
                + "# die Datei alle 2 s; steht etwas anderes als knoten.<name>=sha256:… darin, gilt KEIN Knoten.\n");
        nodes.forEach((n, p) -> b.append(PREFIX).append(n).append('=').append(p).append('\n'));
        return b.toString();
    }

    /** Statusdatei des Relays lesen; unbekannte Felder ignoriert, ältere Relays ohne Felder → Werte „-“. */
    static List<Entry> parseStatus(String text) {
        List<Entry> out = new ArrayList<>();
        for (String line : text.split("\n")) {
            Map<String, String> f = new LinkedHashMap<>();
            for (String part : line.strip().split(" ")) {
                int eq = part.indexOf('=');
                if (eq > 0) {
                    f.put(part.substring(0, eq), part.substring(eq + 1));
                }
            }
            String app = f.get("app");
            if (app == null || app.equals("-")) {
                continue;
            }
            out.add(new Entry(app, f.getOrDefault("klasse", "eigen"), num(f.get("max")), num(f.get("laufend")),
                    num(f.get("erledigt")), f.getOrDefault("leistung_tps", "-"), num(f.get("gemessen_bps")),
                    f.getOrDefault("geraet", "-").replace('_', ' '))); // umlaut-ok: Protokollfeld
        }
        return out;
    }

    private static int num(String s) {
        try {
            return s == null ? 0 : Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ Dateien

    static Map<String, String> read(Path file) throws IOException {
        if (file == null || !Files.exists(file)) {
            return new LinkedHashMap<>();
        }
        if (Files.size(file) > MAX_FILE) {
            throw new IOException(file + " ist größer als 64 KiB");
        }
        return parse(Files.readString(file, StandardCharsets.UTF_8));
    }

    /** Vollständig neu schreiben: Nachbardatei, dann atomar umbenennen – das Relay liest nie eine halbe Datei. */
    static void write(Path file, Map<String, String> nodes) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".neu");
        Files.writeString(tmp, render(nodes), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Name der eigenen App (erlaubt.<name>) mit diesem Pin in der relay.properties, sonst leer. Nur Zeilen
     * „erlaubt.…=…“ zählen; alles andere (Schlüssel, Ports) wird überlesen.
     */
    static Optional<String> ownAppFor(String relayProperties, String pin) {
        for (String raw : relayProperties.split("\n")) {
            String line = raw.strip();
            int eq = line.indexOf('=');
            if (line.startsWith(OWN_PREFIX) && eq > OWN_PREFIX.length() && line.substring(eq + 1).strip().equals(pin)) {
                return Optional.of(line.substring(OWN_PREFIX.length(), eq).strip());
            }
        }
        return Optional.empty();
    }

    /**
     * Eigene App zu diesem Pin, gelesen aus relay-konfig. Vorher (2026-12-06) gab /bm knoten freigeben den GPU-PC
     * selbst frei – gleicher Pin wie erlaubt.gpu-pc –, meldete Erfolg, und das Relay verwarf den Eintrag still
     * (knoten_verworfen, Hauptdatei gewinnt). Bewusst fail-open: Fehlt oder sperrt die Datei, gibt es nur keine
     * Warnung – die Sicherheitsgrenze zieht das Relay selbst, hier geht es um eine ehrliche Meldung.
     */
    private Optional<String> ownApp(String pin) {
        Path f = config.relayConfig();
        if (f == null || !Files.isReadable(f)) {
            return Optional.empty();
        }
        try {
            return ownAppFor(Files.readString(f, StandardCharsets.UTF_8), pin);
        } catch (IOException e) {
            LOG.warning("knoten | relay_konfig_unlesbar | grund=" + e.getMessage());
            return Optional.empty();
        }
    }

    private static String ownAppText(String app) {
        return "Dieser PC ist schon als eigene App „" + app + "“ des Servers eingetragen und rechnet ohnehin alles mit "
                + "– als Knoten zählt er nicht. Knoten sind die PCs von Mitspielern.";
    }

    private NodeLedger ledger() {
        if (ledger == null) {
            try {
                ledger = NodeLedger.load(config.ledgerFile());
            } catch (IOException e) {
                LOG.warning("knoten | statistik_unlesbar | grund=" + e.getMessage() + " – beginne leer");
                ledger = new NodeLedger();
            }
        }
        return ledger;
    }

    private void saveLedger() {
        Path f = config.ledgerFile();
        if (f == null) {
            return;
        }
        try {
            ledger().save(f);
        } catch (IOException e) {
            LOG.warning("knoten | statistik_nicht_gespeichert | grund=" + e.getMessage());
        }
    }

    /** Online-Spieler, dem der Knoten gehört (Name nach nameFor), sonst null. */
    private static Player ownerOf(String node) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (nameFor(p.getName()).equals(node)) {
                return p;
            }
        }
        return null;
    }

    /**
     * Eine Antwort ist ausgewertet (BuildService.handleReply). Nur Namen aus der Knotendatei zählen – eigene Apps
     * rechnen ohnehin, und ihre Namen stehen dort nie (das Relay verwirft solche Einträge). Hauptthread.
     */
    @Override
    public void answered(String app, NodeLedger.Outcome outcome, LlmClient.Reply reply, CommandSender requester) {
        Config c = config;
        if (c.nodeFile() == null) {
            return;
        }
        Map<String, String> nodes;
        try {
            nodes = read(c.nodeFile());
        } catch (IOException e) {
            LOG.warning("knoten | datei_fehler | grund=" + e.getMessage());
            return;
        }
        String pin = nodes.get(app);
        if (pin == null) {
            return;
        }
        NodeLedger.Stats after = ledger().record(app, outcome, reply.tokens(), reply.millis());
        LOG.info("knoten | ergebnis | name=" + app + " ergebnis=" + outcome.name().toLowerCase(Locale.ROOT)
                + " token=" + reply.tokens() + " ms=" + reply.millis() + " serie=" + after.streak());
        Player owner = ownerOf(app);
        if (outcome == NodeLedger.Outcome.ACCEPTED) {
            if (owner != null) {
                Texts.info(owner, "Deine Grafikkarte hat gerade einen Bauplan" + (owner.equals(requester) ? ""
                        : " für " + requester.getName()) + " gerechnet (" + reply.tokens() + " Token, "
                        + Math.round(reply.millis() / 1000.0) + " s). Danke!");
            }
            if (!requester.equals(owner)) {
                Texts.info(requester, "Gerechnet hat der PC von „" + app + "“.");
            }
        }
        if (NodeLedger.revoke(outcome, after, c.revokeAfter())) {
            try {
                nodes.remove(app);
                write(c.nodeFile(), nodes);
                // Pin in die Anmeldungen: Ein Admin lässt den PC mit /bm knoten freigeben <name> wieder zu.
                Map<String, String> pending = read(c.requestFile());
                pending.put(app, pin);
                write(c.requestFile(), pending);
            } catch (IOException e) {
                LOG.warning("knoten | entzug_fehlgeschlagen | name=" + app + " grund=" + e.getMessage());
                saveLedger();
                return;
            }
            ledger().clearStreak(app);
            LOG.warning("knoten | entzogen_automatisch | name=" + app + " serie=" + after.streak());
            String text = "„" + app + "“ hat " + after.streak() + " unbrauchbare Pläne in Folge geliefert und rechnet "
                    + "nicht mehr mit. Wieder zulassen: /bm knoten freigeben " + app;
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.hasPermission(PERMISSION) || p.equals(owner)) {
                    Texts.info(p, text);
                }
            }
        }
        saveLedger();
    }

    /** Freigeben: Name und Pin dürfen nicht schon (anders) vergeben sein. Rückgabe: Fehlertext oder null. */
    static String add(Map<String, String> nodes, String name, String pin) {
        if (!NAME.matcher(name).matches()) {
            return "Name nur aus a–z, 0–9 und „-“ (1–32 Zeichen).";
        }
        if (nodes.containsKey(name)) {
            return "„" + name + "“ ist schon freigegeben – erst entziehen.";
        }
        if (nodes.containsValue(pin)) {
            return "Dieser Fingerabdruck ist schon unter einem anderen Namen freigegeben.";
        }
        nodes.put(name, pin);
        return null;
    }

    // ------------------------------------------------------------------ Befehl

    void command(CommandSender s, String[] args) {
        String verb = args.length < 2 ? "liste" : args[1].toLowerCase(Locale.ROOT);
        try {
            switch (verb) {
                case "liste", "status" -> list(s);
                case "top", "bestenliste" -> top(s);
                case "anmelden" -> register(s, args);
                case "freigeben" -> approve(s, args);
                case "entziehen" -> revoke(s, args);
                default -> help(s);
            }
        } catch (IOException e) {
            LOG.warning("knoten | datei_fehler | grund=" + e.getMessage());
            Texts.info(s, "Knotendatei nicht lesbar oder schreibbar: " + e.getMessage());
        }
    }

    private void help(CommandSender s) {
        Texts.info(s, "/bm knoten – wer rechnet mit · /bm knoten top – wer am meisten gerechnet hat · "
                + "/bm knoten anmelden <fingerabdruck> – eigene Grafikkarte anbieten" + (s.hasPermission(PERMISSION) ? " · /bm knoten freigeben <spieler|name> [fingerabdruck]"
                + " · /bm knoten entziehen <name>" : ""));
    }

    private void list(CommandSender s) throws IOException {
        Config c = config;
        List<Entry> entries = c.statusFile() != null && Files.exists(c.statusFile())
                ? parseStatus(Files.readString(c.statusFile(), StandardCharsets.UTF_8)) : List.of();
        if (entries.isEmpty()) {
            Texts.info(s, "Gerade rechnet keine App mit" + (c.statusFile() == null ? " (keine Statusdatei eingestellt)."
                    : "."));
        }
        for (Entry e : entries) {
            Texts.info(s, e.app() + (e.node() ? " (Knoten)" : " (eigene App)") + ": " + e.device() + ", "
                    + e.leistung() + " Token/s gemeldet" + (e.measuredBps() > 0 ? ", gemessen " + e.measuredBps()
                    + " B/s" : "") + ", " + e.running() + "/" + e.max() + " laufend, " + e.done() + " fertig");
        }
        if (s.hasPermission(PERMISSION)) {
            Map<String, String> nodes = read(c.nodeFile());
            Map<String, String> pending = read(c.requestFile());
            List<String> shown = new ArrayList<>();
            nodes.forEach((n, pin) -> shown.add(n + ownApp(pin).map(a -> " (= eigene App " + a + ", zählt nicht)")
                    .orElse("")));
            Texts.info(s, "Freigegeben: " + (shown.isEmpty() ? "–" : String.join(", ", shown))
                    + " · Anmeldungen: " + (pending.isEmpty() ? "–" : String.join(", ", pending.keySet()))
                    + (c.enabled() ? "" : " · Baupläne an Knoten: aus (fernverbindung.knoten.an)"));
        }
    }

    /** Zeile für einen Knoten: „lotte: 12 fertig, 3 nachgebessert, 1 verworfen, 9,8 Token/s“. Rein, testbar. */
    static String statsLine(String name, NodeLedger.Stats st) {
        return name + ": " + st.accepted() + " fertig, " + st.repaired() + " nachgebessert, " + st.rejected()
                + " verworfen, " + String.format(Locale.GERMANY, "%.1f", st.tokensPerSecond()) + " Token/s";
    }

    private void top(CommandSender s) {
        List<Map.Entry<String, NodeLedger.Stats>> best = ledger().top(10);
        if (best.isEmpty()) {
            Texts.info(s, "Noch hat kein Rechenknoten einen Bauplan gerechnet.");
            return;
        }
        Texts.info(s, "Rechenknoten – wer am meisten gerechnet hat:");
        int rank = 1;
        for (Map.Entry<String, NodeLedger.Stats> e : best) {
            Texts.info(s, rank++ + ". " + statsLine(e.getKey(), e.getValue()));
        }
    }

    private void register(CommandSender s, String[] args) throws IOException {
        if (!(s instanceof Player p)) {
            Texts.info(s, "Anmelden kann nur ein Spieler – Admins geben mit /bm knoten freigeben <name> <fingerabdruck> frei.");
            return;
        }
        if (args.length < 3) {
            Texts.info(s, "/bm knoten anmelden <fingerabdruck> – steht in der Baumeister-App unter „Grafikkarte "
                    + "teilen“.");
            return;
        }
        Optional<String> pin = normalizePin(args[2]);
        if (pin.isEmpty()) {
            Texts.info(s, "Das ist kein Fingerabdruck (sha256: und 64 Zeichen 0–9/a–f).");
            return;
        }
        Optional<String> own = ownApp(pin.get());
        if (own.isPresent()) {
            Texts.info(s, ownAppText(own.get()));
            return;
        }
        String name = nameFor(p.getName());
        Map<String, String> pending = read(config.requestFile());
        pending.put(name, pin.get());
        write(config.requestFile(), pending);
        LOG.info("knoten | angemeldet | spieler=" + p.getName() + " name=" + name + " pin=" + pin.get().substring(7, 15));
        Texts.info(s, "Angemeldet als „" + name + "“. Ein Admin gibt dich mit /bm knoten freigeben " + name + " frei.");
        for (Player admin : Bukkit.getOnlinePlayers()) {
            if (admin.hasPermission(PERMISSION) && !admin.equals(p)) {
                Texts.info(admin, p.getName() + " bietet seine Grafikkarte an: /bm knoten freigeben " + name);
            }
        }
    }

    private void approve(CommandSender s, String[] args) throws IOException {
        if (!s.hasPermission(PERMISSION)) {
            Texts.info(s, "Dafür fehlt dir " + PERMISSION + ".");
            return;
        }
        Config c = config;
        if (c.nodeFile() == null) {
            Texts.info(s, "Keine Knotendatei eingestellt (fernverbindung.knoten.datei, dieselbe wie knoten.datei im "
                    + "Relay).");
            return;
        }
        if (args.length < 3) {
            Texts.info(s, "/bm knoten freigeben <spieler|name> [fingerabdruck]");
            return;
        }
        String name = nameFor(args[2]);
        Map<String, String> pending = read(c.requestFile());
        String pin;
        if (args.length >= 4) {
            Optional<String> given = normalizePin(args[3]);
            if (given.isEmpty()) {
                Texts.info(s, "Das ist kein Fingerabdruck (sha256: und 64 Zeichen 0–9/a–f).");
                return;
            }
            pin = given.get();
        } else {
            pin = pending.get(name);
            if (pin == null) {
                Texts.info(s, "Keine Anmeldung von „" + name + "“ – Fingerabdruck dazuschreiben.");
                return;
            }
        }
        Optional<String> own = ownApp(pin);
        if (own.isPresent()) {
            Texts.info(s, ownAppText(own.get()));
            return;
        }
        Map<String, String> nodes = read(c.nodeFile());
        String problem = add(nodes, name, pin);
        if (problem != null) {
            Texts.info(s, problem);
            return;
        }
        write(c.nodeFile(), nodes);
        if (pending.remove(name) != null) {
            write(c.requestFile(), pending);
        }
        LOG.info("knoten | freigegeben | von=" + s.getName() + " name=" + name + " pin=" + pin.substring(7, 15));
        Texts.info(s, "„" + name + "“ ist freigegeben – das Relay nimmt den PC in spätestens 2 s an. Er bekommt nur "
                + "Baupläne von Spielern ohne Admin- und Gefahr-Recht.");
    }

    private void revoke(CommandSender s, String[] args) throws IOException {
        if (!s.hasPermission(PERMISSION)) {
            Texts.info(s, "Dafür fehlt dir " + PERMISSION + ".");
            return;
        }
        if (args.length < 3) {
            Texts.info(s, "/bm knoten entziehen <name>");
            return;
        }
        Config c = config;
        String name = nameFor(args[2]);
        Map<String, String> nodes = read(c.nodeFile());
        Map<String, String> pending = read(c.requestFile());
        boolean wasNode = nodes.remove(name) != null;
        boolean wasPending = pending.remove(name) != null;
        if (wasNode) {
            write(c.nodeFile(), nodes);
        }
        if (wasPending) {
            write(c.requestFile(), pending);
        }
        LOG.info("knoten | entzogen | von=" + s.getName() + " name=" + name + " knoten=" + wasNode);
        Texts.info(s, wasNode ? "„" + name + "“ entzogen – das Relay trennt den PC in spätestens 2 s."
                : wasPending ? "Anmeldung von „" + name + "“ gelöscht." : "„" + name + "“ ist nicht freigegeben.");
    }
}
