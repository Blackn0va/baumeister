package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Automatik (2026-12-06): Was der Server ohne Zutun tun soll.
 *
 * - Täglicher Minecraft-Neustart zur eingestellten Zeit, über den Planer – also mit Ansage im Spiel und abbrechbar.
 *   Ab Werk AUS: Ein Neustart unter Spielern ist eine Entscheidung des Admins (Gedaechtnis.md).
 * - Täglicher Bericht als Notiz „dev01 / Bericht JJJJ-MM-TT“ im Projektgedächtnis (Tagesbericht).
 * - Alarme mit Hysterese: TPS unter Schwelle (über 3 Messungen), Platte über, RAM über, ein angezeigter Dienst
 *   „failed“, ein Erreichbarkeits-Ziel gestört. Ein Alarm meldet sich beim Eintreten und bei der Erholung – nicht
 *   jede Minute erneut.
 * - Zeitplan (2026-12-07): eigene Ansagen und Konsolenbefehle, täglich zu einer Uhrzeit oder alle N Minuten.
 *   Ansagen ab Werk nur, wenn jemand online ist. stop/restart/reload sind gesperrt – dafür gibt es den Planer mit
 *   Vorlauf und Ansage; ein „stop“ im Zeitplan würde Spieler ohne Warnung rauswerfen.
 * - Grief-Alarm (2026-12-09): Solange jemand online ist, alle grief_takt_min Minuten „bm protokoll 1“ (CoreProtect,
 *   letzte Stunde, siehe Schutz/BlockLogReport). Wer kein Op ist und in dieser Stunde mindestens grief_grenze Blöcke
 *   abgebaut hat, löst „grief:&lt;name&gt;“ aus – Hinweis auf jeder Seite, Webhook, Erholung, sobald er darunter fällt.
 *   Nachtrag 2026-12-13 (gemessen auf dev01): ops.json ist dort leer, Rechte laufen über LuckPerms – der Admin selbst
 *   löste am 2026-12-09 19:07 „grief:Blackkn0va“ aus, und der Alarm stand bis 2026-12-12 18:55, weil ohne Spieler
 *   keine neue Auswertung kam. Jetzt: Ausnahmeliste grief_ausnahmen (zusätzlich zu den Ops), und solange ein
 *   Grief-Alarm offen ist, wird auch ohne Spieler weiter ausgewertet – so erholt er sich nach einer Stunde.
 *   Ops zählen nicht: Der Admin baut selbst am meisten ab (dev01: ~900 Blöcke je Stunde im Mittel der letzten Woche).
 * - Takt-Alarm (2026-12-09): Rechenzeit je Tick (MSPT aus der Leistungsdatei des Plugins) über mspt_über, drei
 *   Messungen in Folge, nur mit Spielern online. Die Meldung nennt den Chunk mit den meisten Objekten – vorher hieß ein
 *   TPS-Alarm nur „langsam“, die Ursache suchte man im Spiel.
 * - Sicherungs-Alarm (2026-12-09): neueste Sicherung älter als sicherung_max_h (Vorgabe 36 h) oder keine da. Geprüft
 *   alle 10 Minuten (jede Abfrage startet den Root-Helfer). Vorher fiel eine ausgefallene Nachtsicherung erst auf,
 *   wenn man sie brauchte.
 * - Ausbau fertig (2026-12-13): Ein Lauf des Cloud-Agenten dauert 10–40 Minuten. Endet einer, kommt ein Hinweis
 *   (mit Pull Request oder Grund) und eine Webhook-Meldung – vorher musste man die Seite offen halten. Abgefragt alle
 *   2 Minuten; was beim Start schon fertig war, meldet sich nicht noch einmal.
 * - Benachrichtigung an einen Webhook (Discord, ntfy oder JSON), ab Werk leer. Nur https, keine Zugangsdaten in der
 *   Adresse, höchstens eine Meldung je Alarm und 60 s; Versand im Hintergrund, Fehler landen im Log.
 *
 * Zeiten in der Zeitzone des Servers (dev01: Europe/Berlin). Einstellungen in automatik.json im Zustandsordner.
 * Threads: tick() aus dem Takt (alle 30 s), Einstellungen von HTTP-Threads; synchronized. Fehler: nie nach außen aus
 * tick() – Takt läuft weiter.
 */
final class Automatik {

    static final Pattern TIME = Pattern.compile("([01]\\d|2[0-3]):[0-5]\\d");
    private static final Logger LOG = Logger.getLogger("dashboard");

    /** Werte, die der Takt braucht – als Lieferanten, damit der Test sie setzen kann. */
    record Quellen(Supplier<Map<String, Object>> rechner, Supplier<Map<String, Object>> minecraft,
            Supplier<List<Map<String, String>>> dienste, Supplier<List<Map<String, Object>>> erreichbarkeit,
            Supplier<Map<String, Object>> claude, Supplier<Map<String, Object>> schutz,
            Supplier<java.util.Set<String>> ops, Supplier<Map<String, Object>> leistung,
            Supplier<Map<String, Object>> sicherungen) {

        /** Ohne Sicherungsquelle (Aufbau vor dem Sicherungs-Alarm): sicherungen = null schaltet ihn ab. */
        Quellen(Supplier<Map<String, Object>> rechner, Supplier<Map<String, Object>> minecraft,
                Supplier<List<Map<String, String>>> dienste, Supplier<List<Map<String, Object>>> erreichbarkeit,
                Supplier<Map<String, Object>> claude, Supplier<Map<String, Object>> schutz,
                Supplier<java.util.Set<String>> ops, Supplier<Map<String, Object>> leistung) {
            this(rechner, minecraft, dienste, erreichbarkeit, claude, schutz, ops, leistung, null);
        }

        /** Ohne Leistungsquelle (Aufbau vor dem Takt-Alarm). */
        Quellen(Supplier<Map<String, Object>> rechner, Supplier<Map<String, Object>> minecraft,
                Supplier<List<Map<String, String>>> dienste, Supplier<List<Map<String, Object>>> erreichbarkeit,
                Supplier<Map<String, Object>> claude, Supplier<Map<String, Object>> schutz,
                Supplier<java.util.Set<String>> ops) {
            this(rechner, minecraft, dienste, erreichbarkeit, claude, schutz, ops, Map::of);
        }

        /** Ohne Grief-Quellen (Tests, Aufbau vor 2026-12-09): schutz = null schaltet den Grief-Alarm ganz ab. */
        Quellen(Supplier<Map<String, Object>> rechner, Supplier<Map<String, Object>> minecraft,
                Supplier<List<Map<String, String>>> dienste, Supplier<List<Map<String, Object>>> erreichbarkeit,
                Supplier<Map<String, Object>> claude) {
            this(rechner, minecraft, dienste, erreichbarkeit, claude, null, java.util.Set::of, Map::of);
        }

        /** Ohne Claude-Quelle (Tests, Aufbau vor 2026-12-08). */
        Quellen(Supplier<Map<String, Object>> rechner, Supplier<Map<String, Object>> minecraft,
                Supplier<List<Map<String, String>>> dienste, Supplier<List<Map<String, Object>>> erreichbarkeit) {
            this(rechner, minecraft, dienste, erreichbarkeit, Map::of);
        }
    }

    /** Claude-Budget: Alarm ab diesem Anteil des Monatslimits (Prozent). */
    static final double CLAUDE_BUDGET_ALARM = 80;

    interface Aktionen {
        void neustartPlanen(int vorlaufS) throws Dashboard.UserError;

        void berichtSchreiben(LocalDate tag) throws Dashboard.UserError, IOException;

        /** Nachricht an alle im Spiel (say). */
        default String ansage(String text) throws Dashboard.UserError {
            throw new Dashboard.UserError(503, "Ansagen sind hier nicht verfügbar.");
        }

        /** Konsolenbefehl über RCON. */
        default String befehl(String command) throws Dashboard.UserError {
            throw new Dashboard.UserError(503, "Befehle sind hier nicht verfügbar.");
        }
    }

    static final int ZEITPLAN_MAX = 20;
    /** Erstes Wort, das der Zeitplan nie schickt (siehe Kopf). */
    static final List<String> GESPERRT = List.of("stop", "restart", "reload", "minecraft:stop", "minecraft:reload");

    private final Path file;
    private final Clock clock;
    private final Ereignisse ereignisse;
    private final Quellen quellen;
    private final Aktionen aktionen;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ExecutorService sender = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "dashboard-webhook");
        t.setDaemon(true);
        return t;
    });
    private Map<String, Object> cfg = defaults();
    private final Map<String, Boolean> aktiv = new HashMap<>();
    private final Map<String, Long> zuletztGesendet = new HashMap<>();
    private int tpsNiedrig;
    private int msptHoch;
    private long neuGesehen = -1;
    private Supplier<Map<String, Object>> ausbau;
    private java.util.Set<String> ausbauFertig;
    private long ausbauGeprüft = -1;
    /** -1 = noch nie. Nicht Long.MIN_VALUE: „jetzt − MIN_VALUE“ läuft über, die erste Prüfung käme nie. */
    private long sicherungGeprüft = -1;
    private long griefAngestoßen;
    private long griefGelesen;
    private final List<String> gesendet = new ArrayList<>();
    /** Alarmverlauf über Neustarts (2026-12-13); null = nur Live-Feed wie vorher. */
    private Alarmverlauf verlauf;
    /** Letzte Zustellung an den Webhook (Test oder echt): zeit_ms, ok, status/fehler, test. */
    private Map<String, Object> zustellung = Map.of();
    private long letzterTest = -1;
    /** Zwischen zwei Testmeldungen mindestens so lange – ein Doppelklick soll Discord nicht zweimal klingeln lassen. */
    static final long TEST_ABSTAND_MS = 10_000;

    Automatik(Path file, Clock clock, Ereignisse ereignisse, Quellen quellen, Aktionen aktionen) throws IOException {
        this.file = file;
        this.clock = clock;
        this.ereignisse = ereignisse;
        this.quellen = quellen;
        this.aktionen = aktionen;
        if (Files.exists(file)) {
            try {
                if (KiLink.plain(Json.parse(Files.readString(file, StandardCharsets.UTF_8), 6)) instanceof Map<?, ?> m) {
                    Map<String, Object> merged = defaults();
                    m.forEach((k, v) -> {
                        if (merged.containsKey(k)) {
                            merged.put((String) k, v);
                        }
                    });
                    cfg = merged;
                }
            } catch (Json.JsonException | ClassCastException e) {
                throw new IOException("automatik.json kaputt – prüfen statt überschreiben: " + file, e);
            }
        }
    }

    static Map<String, Object> defaults() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("neustart_an", false);
        m.put("neustart_zeit", "05:00");
        m.put("neustart_vorlauf_s", 300L);
        m.put("bericht_an", true);
        m.put("bericht_zeit", "23:55");
        m.put("alarme_an", true);
        m.put("tps_unter", 15L);
        m.put("platte_über", 90L);
        m.put("ram_über", 95L);
        m.put("mspt_über", 40L);
        m.put("sicherung_max_h", 36L);
        m.put("grief_an", true);
        m.put("grief_grenze", 500L);
        m.put("grief_takt_min", 15L);
        m.put("grief_ausnahmen", List.of());
        m.put("webhook_url", "");
        m.put("webhook_art", "discord");
        m.put("letzter_neustart", "");
        m.put("letzter_bericht", "");
        m.put("zeitplan", List.of());
        return m;
    }

    synchronized Map<String, Object> settings() {
        Map<String, Object> m = new LinkedHashMap<>(cfg);
        List<String> an = aktiv.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey).sorted().toList();
        m.put("alarme_aktiv", an);
        // Für die Seite (2026-12-13): lesbare Namen, letzte Zustellung, wann Neustart und Bericht als Nächstes laufen –
        // vorher stand dort nur „neustart_zeit 05:00“, ob er heute schon lief, sah man nicht.
        m.put("alarme_namen", an.stream().map(Ampel::alarmName).toList());
        m.put("webhook_zuletzt", zustellung);
        ZonedDateTime now = ZonedDateTime.now(clock);
        m.put("nächster_neustart_ms", Boolean.TRUE.equals(cfg.get("neustart_an"))
                ? nächsterLauf(now, (String) cfg.get("neustart_zeit"), (String) cfg.get("letzter_neustart")) : -1L);
        m.put("nächster_bericht_ms", Boolean.TRUE.equals(cfg.get("bericht_an"))
                ? nächsterLauf(now, (String) cfg.get("bericht_zeit"), (String) cfg.get("letzter_bericht")) : -1L);
        return m;
    }

    /**
     * Wann läuft eine tägliche Aufgabe als Nächstes (ms)? Heute zur Uhrzeit, wenn sie heute noch nicht lief und das
     * Fenster von {@link #due} nicht vorbei ist, sonst morgen. Rein, testbar; Sommerzeit über die Zone.
     */
    static long nächsterLauf(ZonedDateTime now, String hhmm, String lastDay) {
        LocalTime at = LocalTime.parse(hhmm);
        ZonedDateTime heute = now.toLocalDate().atTime(at).atZone(now.getZone());
        boolean heuteGelaufen = now.toLocalDate().toString().equals(lastDay);
        boolean fensterVorbei = Duration.between(heute, now).toMinutes() >= 120;
        ZonedDateTime next = heuteGelaufen || fensterVorbei ? now.toLocalDate().plusDays(1).atTime(at).atZone(now.getZone())
                : heute;
        return next.toInstant().toEpochMilli();
    }

    synchronized void alarmverlauf(Alarmverlauf v) {
        this.verlauf = v;
    }

    /** Verlauf und Wochenstatistik der Alarme für die Seite; leer ohne Verlauf. */
    synchronized Map<String, Object> verlauf(int max) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (verlauf == null) {
            m.put("einträge", List.of());
            m.put("statistik", List.of());
            return m;
        }
        List<String> an = aktiv.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey).toList();
        m.put("einträge", verlauf.list(clock.millis(), an, max));
        m.put("statistik", verlauf.statistik(clock.millis(), 7));
        return m;
    }

    synchronized void update(Map<String, String> f) throws Dashboard.UserError, IOException {
        Map<String, Object> n = new LinkedHashMap<>(cfg);
        for (String k : List.of("neustart_an", "bericht_an", "alarme_an", "grief_an")) {
            if (f.containsKey(k)) {
                n.put(k, "ja".equals(f.get(k)) || "true".equals(f.get(k)));
            }
        }
        for (String k : List.of("neustart_zeit", "bericht_zeit")) {
            if (f.containsKey(k)) {
                if (!TIME.matcher(f.get(k)).matches()) {
                    throw new Dashboard.UserError(400, "Uhrzeit als HH:MM.");
                }
                n.put(k, f.get(k));
            }
        }
        num(f, n, "neustart_vorlauf_s", 0, 3600);
        num(f, n, "tps_unter", 1, 20);
        num(f, n, "platte_über", 50, 99);
        num(f, n, "ram_über", 50, 99);
        num(f, n, "mspt_über", 10, 500);
        num(f, n, "sicherung_max_h", 6, 24 * 14);
        num(f, n, "grief_grenze", 50, 100_000);
        num(f, n, "grief_takt_min", 5, 240);
        if (f.containsKey("grief_ausnahmen")) {
            n.put("grief_ausnahmen", names(f.get("grief_ausnahmen")));
        }
        if (f.containsKey("webhook_art")) {
            if (!List.of("discord", "ntfy", "json").contains(f.get("webhook_art"))) {
                throw new Dashboard.UserError(400, "Webhook-Art: discord, ntfy oder json.");
            }
            n.put("webhook_art", f.get("webhook_art"));
        }
        if (f.containsKey("webhook_url")) {
            String u = f.get("webhook_url").strip();
            if (!u.isEmpty()) {
                URI uri = Erreichbarkeit.checkUrl(u);
                if (!"https".equals(uri.getScheme())) {
                    throw new Dashboard.UserError(400, "Webhook nur über https.");
                }
            }
            n.put("webhook_url", u);
        }
        cfg = n;
        save();
    }

    /** „A, B c“ → [A, B, c]; jeder Name wie Minecraft, höchstens 50. Rein, testbar. */
    static List<String> names(String text) throws Dashboard.UserError {
        List<String> out = new ArrayList<>();
        for (String part : (text == null ? "" : text).split("[,\\s]+")) {
            if (part.isBlank()) {
                continue;
            }
            if (!Dashboard.PLAYER.matcher(part).matches()) {
                throw new Dashboard.UserError(400, "Ungültiger Spielername: " + part);
            }
            if (!out.contains(part)) {
                out.add(part);
            }
        }
        if (out.size() > 50) {
            throw new Dashboard.UserError(400, "Höchstens 50 Ausnahmen.");
        }
        return out;
    }

    static void num(Map<String, String> f, Map<String, Object> n, String k, long min, long max)
            throws Dashboard.UserError {
        if (!f.containsKey(k)) {
            return;
        }
        try {
            long v = Long.parseLong(f.get(k).strip());
            if (v < min || v > max) {
                throw new Dashboard.UserError(400, k + " zwischen " + min + " und " + max + ".");
            }
            n.put(k, v);
        } catch (NumberFormatException e) {
            throw new Dashboard.UserError(400, k + " ist keine Zahl.");
        }
    }

    private void save() throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".neu");
        Files.writeString(tmp, Json.write(cfg), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    // ---------------------------------------------------------------- Zeitplan

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> plan() {
        List<Map<String, Object>> out = new ArrayList<>();
        if (cfg.get("zeitplan") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m) {
                    out.add(new LinkedHashMap<>((Map<String, Object>) m));
                }
            }
        }
        return out;
    }

    /**
     * Eintrag anlegen (ohne „nr“) oder ändern. Felder: art (ansage|befehl), text, modus (täglich|alle), zeit (HH:MM),
     * alle_min (5–1440), an (ja/nein), nur_mit_spielern (ja/nein).
     */
    synchronized Map<String, Object> zeitplanSetzen(Map<String, String> f) throws Dashboard.UserError, IOException {
        List<Map<String, Object>> list = plan();
        Map<String, Object> e = null;
        String nr = f.getOrDefault("nr", "").strip();
        if (!nr.isEmpty()) {
            for (Map<String, Object> x : list) {
                if (String.valueOf(x.get("nr")).equals(nr)) {
                    e = x;
                }
            }
            if (e == null) {
                throw new Dashboard.UserError(404, "Eintrag " + nr + " gibt es nicht.");
            }
        } else {
            if (list.size() >= ZEITPLAN_MAX) {
                throw new Dashboard.UserError(400, "Höchstens " + ZEITPLAN_MAX + " Einträge im Zeitplan.");
            }
            long next = 1;
            for (Map<String, Object> x : list) {
                if (x.get("nr") instanceof Number n) {
                    next = Math.max(next, n.longValue() + 1);
                }
            }
            e = new LinkedHashMap<>();
            e.put("nr", next);
            e.put("art", "ansage");
            e.put("text", "");
            e.put("modus", "alle");
            e.put("zeit", "12:00");
            e.put("alle_min", 60L);
            e.put("an", true);
            e.put("nur_mit_spielern", true);
            e.put("letzter_tag", "");
            // Intervall zählt ab dem Anlegen – sonst feuerte ein neuer Eintrag sofort beim nächsten Takt.
            e.put("zuletzt", clock.millis());
            e.put("läufe", 0L);
            list.add(e);
        }
        if (f.containsKey("art")) {
            if (!List.of("ansage", "befehl").contains(f.get("art"))) {
                throw new Dashboard.UserError(400, "Art: ansage oder befehl.");
            }
            e.put("art", f.get("art"));
        }
        if (f.containsKey("text")) {
            e.put("text", f.get("text"));
        }
        e.put("text", checkText((String) e.get("art"), (String) e.get("text")));
        if (f.containsKey("modus")) {
            if (!List.of("täglich", "alle").contains(f.get("modus"))) {
                throw new Dashboard.UserError(400, "Modus: täglich oder alle.");
            }
            e.put("modus", f.get("modus"));
        }
        if (f.containsKey("zeit")) {
            if (!TIME.matcher(f.get("zeit")).matches()) {
                throw new Dashboard.UserError(400, "Uhrzeit als HH:MM.");
            }
            e.put("zeit", f.get("zeit"));
        }
        num(f, e, "alle_min", 5, 1440);
        for (String k : List.of("an", "nur_mit_spielern")) {
            if (f.containsKey(k)) {
                e.put(k, "ja".equals(f.get(k)) || "true".equals(f.get(k)));
            }
        }
        cfg.put("zeitplan", list);
        save();
        return e;
    }

    /** Text prüfen: Ansage wie der Chat (Dashboard.cleanChat), Befehl eine Zeile ohne gesperrtes erstes Wort. */
    static String checkText(String art, String text) throws Dashboard.UserError {
        String t = text == null ? "" : text.strip();
        if ("befehl".equals(art)) {
            if (t.startsWith("/")) {
                t = t.substring(1).strip();
            }
            if (t.isEmpty() || t.length() > 200 || t.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
                throw new Dashboard.UserError(400, "Befehl: eine Zeile, 1–200 Zeichen.");
            }
            String first = t.split(" ", 2)[0].toLowerCase(java.util.Locale.ROOT);
            if (GESPERRT.contains(first)) {
                throw new Dashboard.UserError(400, "„" + first + "“ nicht im Zeitplan – Neustart und Stopp über die "
                        + "Automatik oder den Planer, mit Vorlauf und Ansage.");
            }
            return t;
        }
        String c = Dashboard.cleanChat(t);
        if (c.isEmpty()) {
            throw new Dashboard.UserError(400, "Die Ansage ist leer.");
        }
        return c;
    }

    synchronized boolean zeitplanEntfernen(String nr) throws IOException {
        List<Map<String, Object>> list = plan();
        boolean removed = list.removeIf(x -> String.valueOf(x.get("nr")).equals(nr));
        if (removed) {
            cfg.put("zeitplan", list);
            save();
        }
        return removed;
    }

    /** Eintrag sofort ausführen (Test aus der Seite), unabhängig von Zeit und Spielern. */
    synchronized String zeitplanJetzt(String nr) throws Dashboard.UserError, IOException {
        List<Map<String, Object>> list = plan();
        for (Map<String, Object> e : list) {
            if (String.valueOf(e.get("nr")).equals(nr)) {
                String r = run(e);
                cfg.put("zeitplan", list);
                save();
                return r;
            }
        }
        throw new Dashboard.UserError(404, "Eintrag " + nr + " gibt es nicht.");
    }

    private String run(Map<String, Object> e) throws Dashboard.UserError {
        String text = (String) e.get("text");
        String r = "befehl".equals(e.get("art")) ? aktionen.befehl(text) : aktionen.ansage(text);
        e.put("zuletzt", clock.millis());
        e.put("läufe", (e.get("läufe") instanceof Number n ? n.longValue() : 0) + 1);
        ereignisse.add("automatik", "Zeitplan " + e.get("nr") + ": " + ("befehl".equals(e.get("art")) ? "/" : "")
                + text, "aktion");
        return r == null ? "" : r;
    }

    /** Fällige Einträge des Zeitplans; ein Fehler in einem Eintrag hält die übrigen nicht auf. */
    private void zeitplanTick(ZonedDateTime now) {
        List<Map<String, Object>> list = plan();
        if (list.isEmpty()) {
            return;
        }
        Object on = quellen.minecraft().get().get("online");
        int online = on instanceof Number n ? n.intValue() : 0;
        boolean changed = false;
        for (Map<String, Object> e : list) {
            if (!Boolean.TRUE.equals(e.get("an"))) {
                continue;
            }
            boolean fällig;
            if ("täglich".equals(e.get("modus"))) {
                fällig = due(now, String.valueOf(e.get("zeit")), String.valueOf(e.get("letzter_tag")));
            } else {
                long every = (e.get("alle_min") instanceof Number n ? n.longValue() : 60) * 60_000L;
                long last = e.get("zuletzt") instanceof Number n ? n.longValue() : 0;
                fällig = clock.millis() - last >= every;
            }
            if (!fällig) {
                continue;
            }
            if (Boolean.TRUE.equals(e.get("nur_mit_spielern")) && online <= 0) {
                // Niemand da: täglich gilt als erledigt (sonst käme die Ansage Stunden später), Intervall wartet.
                if ("täglich".equals(e.get("modus"))) {
                    e.put("letzter_tag", now.toLocalDate().toString());
                    changed = true;
                }
                continue;
            }
            e.put("letzter_tag", now.toLocalDate().toString());
            changed = true;
            try {
                run(e);
            } catch (Dashboard.UserError ex) {
                // Zeitstempel trotzdem setzen: ein kaputter Befehl soll nicht alle 30 s erneut scheitern.
                e.put("zuletzt", clock.millis());
                LOG.warning("dashboard | zeitplan_fehler | nr=" + e.get("nr") + " grund=" + ex.getMessage());
                ereignisse.add("alarm", "Zeitplan " + e.get("nr") + ": " + ex.getMessage(), "fehler");
            }
        }
        if (changed) {
            cfg.put("zeitplan", list);
            try {
                save();
            } catch (IOException ex) {
                LOG.warning("dashboard | zeitplan_speichern_fehler | grund=" + ex.getMessage());
            }
        }
    }

    // ---------------------------------------------------------------- Takt

    /** Alle 30 s: Zeitpläne und Alarme. */
    synchronized void tick() {
        ZonedDateTime now = ZonedDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        try {
            if (Boolean.TRUE.equals(cfg.get("neustart_an")) && due(now, (String) cfg.get("neustart_zeit"),
                    (String) cfg.get("letzter_neustart"))) {
                cfg.put("letzter_neustart", today.toString());
                save();
                long vorlauf = ((Number) cfg.get("neustart_vorlauf_s")).longValue();
                aktionen.neustartPlanen((int) vorlauf);
                ereignisse.add("automatik", "Geplanter Tagesneustart angestoßen (Vorlauf " + vorlauf + " s).", "aktion");
            }
            if (Boolean.TRUE.equals(cfg.get("bericht_an")) && due(now, (String) cfg.get("bericht_zeit"),
                    (String) cfg.get("letzter_bericht"))) {
                cfg.put("letzter_bericht", today.toString());
                save();
                aktionen.berichtSchreiben(today);
                ereignisse.add("automatik", "Tagesbericht " + today + " ins Projektgedächtnis geschrieben.", "gut");
            }
        } catch (Dashboard.UserError | IOException e) {
            LOG.warning("dashboard | automatik_fehler | grund=" + e.getMessage());
            ereignisse.add("alarm", "Automatik: " + e.getMessage(), "fehler");
        }
        zeitplanTick(now);
        neueSpieler();
        ausbauFertig();
        if (Boolean.TRUE.equals(cfg.get("alarme_an"))) {
            alarme();
        }
    }

    /** Fällig, wenn die Uhrzeit erreicht und heute noch nicht gelaufen ist (höchstens 2 h danach – nach einem langen
     * Ausfall keine Nachholung mitten am Tag). */
    static boolean due(ZonedDateTime now, String hhmm, String lastDay) {
        LocalTime at = LocalTime.parse(hhmm);
        LocalTime t = now.toLocalTime();
        // Ohne Umlauf über Mitternacht: Bei 23:55 endet das Fenster um 23:59 (der nächste Tag hat ein neues Datum).
        return !now.toLocalDate().toString().equals(lastDay) && !t.isBefore(at)
                && Duration.between(at, t).toMinutes() < 120;
    }

    private void alarme() {
        Map<String, Object> host = quellen.rechner().get();
        Map<String, Object> mc = quellen.minecraft().get();
        // TPS: nur, wenn Spieler online sind und TPS bekannt (ohne Spieler pausiert Paper teils absichtlich).
        double tps = mc.get("tps") instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Number x
                ? x.doubleValue() : -1;
        int online = mc.get("online") instanceof Number o ? o.intValue() : 0;
        long grenze = ((Number) cfg.get("tps_unter")).longValue();
        tpsNiedrig = tps >= 0 && online > 0 && tps < grenze ? tpsNiedrig + 1 : 0;
        setze("tps", tpsNiedrig >= 3, "TPS seit 3 Messungen unter " + grenze + " (jetzt " + tps + ", " + online
                + " Spieler).", "TPS wieder normal.");
        // Takt (2026-12-09): MSPT aus der Leistungsdatei; veraltete Datei = Server aus, dann kein Takt-Alarm.
        Map<String, Object> lg = quellen.leistung().get();
        double mspt = lg.get("aktuell") instanceof Map<?, ?> akt && akt.get("tick") instanceof Map<?, ?> t
                && t.get("mspt") instanceof Number x && !Boolean.TRUE.equals(lg.get("veraltet")) ? x.doubleValue() : -1;
        long msptGrenze = ((Number) cfg.get("mspt_über")).longValue();
        msptHoch = mspt >= 0 && online > 0 && mspt > msptGrenze ? msptHoch + 1 : 0;
        setze("takt", msptHoch >= 3, "Rechenzeit je Tick seit 3 Messungen über " + msptGrenze + " ms (jetzt "
                + Math.round(mspt) + " ms, " + online + " Spieler)" + ursache(lg) + ".",
                "Rechenzeit je Tick wieder unter " + msptGrenze + " ms.");
        long platte = ((Number) cfg.get("platte_über")).longValue();
        if (host.get("platten") instanceof List<?> pl) {
            for (Object o : pl) {
                if (o instanceof Map<?, ?> d && d.get("gesamt") instanceof Number g && d.get("frei") instanceof Number fr
                        && g.longValue() > 0) {
                    double belegt = 100.0 * (g.longValue() - fr.longValue()) / g.longValue();
                    setze("platte:" + d.get("pfad"), belegt > platte, "Platte " + d.get("pfad") + " zu "
                            + Math.round(belegt) + " % voll.", "Platte " + d.get("pfad") + " wieder unter " + platte
                            + " %.");
                }
            }
        }
        if (host.get("ram_gesamt") instanceof Number t && host.get("ram_verfügbar") instanceof Number v
                && t.longValue() > 0 && v.longValue() >= 0) {
            double ram = 100.0 * (t.longValue() - v.longValue()) / t.longValue();
            long ramGrenze = ((Number) cfg.get("ram_über")).longValue();
            setze("ram", ram > ramGrenze, "Arbeitsspeicher zu " + Math.round(ram) + " % belegt.",
                    "Arbeitsspeicher wieder unter " + ramGrenze + " %.");
        }
        for (Map<String, String> d : quellen.dienste().get()) {
            String id = d.getOrDefault("Id", "?");
            setze("dienst:" + id, "failed".equals(d.get("ActiveState")), "Dienst " + id + " ist ausgefallen (failed).",
                    "Dienst " + id + " läuft wieder.");
        }
        // Claude (2026-12-08): Budget fast aufgebraucht, oder der Baumeister meldet einen Fehler vom Claude-Weg (Zeichen
        // fehlt, Budget leer, kein Schlüssel). Vorher fiel beides erst auf, wenn ein Spieler „Claude: …“ im Chat las.
        Map<String, Object> cl = quellen.claude().get();
        if (cl.get("ausgegeben_eur") instanceof Number spent && cl.get("limit_eur") instanceof Number limit
                && limit.doubleValue() > 0) {
            double share = 100.0 * spent.doubleValue() / limit.doubleValue();
            setze("claude:budget", share >= CLAUDE_BUDGET_ALARM, "Claude-Budget zu " + Math.round(share)
                    + " % verbraucht (" + Math.round(spent.doubleValue() * 100) / 100.0 + " von " + limit + " €).",
                    "Claude-Budget wieder unter " + Math.round(CLAUDE_BUDGET_ALARM) + " % (neuer Monat?).");
        }
        if (cl.get("plugin_fehler") instanceof String err) {
            setze("claude:baumeister", !err.isBlank(), "Claude im Baumeister meldet: " + err,
                    "Claude im Baumeister läuft wieder.");
        }
        grief(online);
        sicherung();
        for (Map<String, Object> z : quellen.erreichbarkeit().get()) {
            if (z.get("letztes") instanceof Map<?, ?> l) {
                setze("ziel:" + z.get("name"), Boolean.FALSE.equals(l.get("ok")), "„" + z.get("name")
                        + "“ nicht erreichbar.", "„" + z.get("name") + "“ wieder erreichbar.");
            }
        }
    }

    /**
     * Neue Spieler (2026-12-09) an den Webhook: Ereignisse vom Typ „neu“ seit dem letzten Takt. Beim ersten Takt nur
     * merken, wo wir stehen – sonst ginge nach jedem Neustart des Dashboards alles noch einmal hinaus.
     */
    private void neueSpieler() {
        long last = ereignisse.lastId();
        if (neuGesehen < 0) {
            neuGesehen = last;
            return;
        }
        for (Map<String, Object> e : ereignisse.since(neuGesehen, 50)) {
            if ("neu".equals(e.get("art"))) {
                melde("neu:" + e.get("id"), "🆕 " + e.get("text"));
            }
        }
        neuGesehen = last;
    }

    private void sicherung() {
        long now = clock.millis();
        if (quellen.sicherungen() == null || sicherungGeprüft >= 0 && now - sicherungGeprüft < 10 * 60_000L) {
            return;
        }
        sicherungGeprüft = now;
        Map<String, Object> s = quellen.sicherungen().get();
        if (!Boolean.TRUE.equals(s.get("ok"))) {
            return;  // Helfer nicht erreichbar: kein Urteil (das meldet der Dienst-Alarm), sonst Fehlalarm
        }
        long max = ((Number) cfg.get("sicherung_max_h")).longValue();
        long age = sicherungAlterS(s, now / 1000);
        setze("sicherung", age < 0 || age > max * 3600, age < 0 ? "Keine Sicherung gefunden."
                : "Neueste Sicherung ist " + (age / 3600) + " h alt (Grenze " + max + " h).",
                "Sicherung wieder aktuell.");
    }

    /** Alter der neuesten Sicherung in s; -1 ohne Sicherung. Rein, testbar. */
    static long sicherungAlterS(Map<String, Object> backups, long nowS) {
        long newest = -1;
        if (backups.get("sicherungen") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m && m.get("zeit_s") instanceof Number z) {
                    newest = Math.max(newest, z.longValue());
                }
            }
        }
        return newest < 0 ? -1 : Math.max(0, nowS - newest);
    }

    /** Quelle der Ausbau-Läufe (Claude-Anbindung); ohne Aufruf bleibt die Meldung aus. */
    synchronized void ausbau(Supplier<Map<String, Object>> quelle) {
        this.ausbau = quelle;
    }

    private void ausbauFertig() {
        long now = clock.millis();
        if (ausbau == null || ausbauGeprüft >= 0 && now - ausbauGeprüft < 120_000) {
            return;
        }
        ausbauGeprüft = now;
        Map<String, Object> d = ausbau.get();
        if (!(d.get("läufe") instanceof List<?> runs)) {
            return;  // Anbindung nicht erreichbar oder Ausbau aus: kein Urteil
        }
        boolean first = ausbauFertig == null;
        if (first) {
            ausbauFertig = new java.util.HashSet<>();
        }
        for (Object o : runs) {
            if (!(o instanceof Map<?, ?> r) || !Boolean.TRUE.equals(r.get("fertig")) || !(r.get("id") instanceof String id)
                    || !ausbauFertig.add(id) || first) {
                continue;
            }
            String wish = String.valueOf(r.get("wunsch")).lines().findFirst().orElse("");
            String text = r.get("pr") instanceof String pr && !pr.isBlank()
                    ? "Ausbau fertig: „" + wish + "“ – Pull Request: " + pr
                    : "Ausbau beendet ohne Pull Request: „" + wish + "“ (" + (r.get("fehler") != null ? r.get("fehler")
                            : r.get("ergebnis") != null ? r.get("ergebnis") : r.get("stopp")) + ")";
            ereignisse.add("ausbau", text, r.get("pr") != null ? "gut" : "warnung");
            melde("ausbau:" + id, (r.get("pr") != null ? "🛠 " : "⚠ ") + text);
        }
    }

    /** „ – meiste Objekte: welt Chunk x/z (n, meist art)“ aus den Hotspots; leer ohne. Rein, testbar. */
    static String ursache(Map<String, Object> leistung) {
        if (leistung.get("aktuell") instanceof Map<?, ?> akt && akt.get("hotspots") instanceof List<?> l && !l.isEmpty()
                && l.get(0) instanceof Map<?, ?> h) {
            return " – meiste Objekte: " + h.get("welt") + " Chunk " + h.get("cx") + " / " + h.get("cz") + " ("
                    + h.get("anzahl") + ", meist " + h.get("art") + ")";
        }
        return "";
    }

    /** Grief-Alarm: Auswertung anstoßen und das Ergebnis lesen, sobald es da ist (siehe Klassenkopf). */
    private void grief(int online) {
        if (!Boolean.TRUE.equals(cfg.get("grief_an")) || quellen.schutz() == null) {
            return;  // ohne Quelle schickte er sonst Befehle, deren Ergebnis niemand liest
        }
        long now = clock.millis();
        long takt = ((Number) cfg.get("grief_takt_min")).longValue() * 60_000;
        boolean offen = aktiv.entrySet().stream().anyMatch(e -> e.getKey().startsWith("grief:") && e.getValue());
        if ((online > 0 || offen) && now - griefAngestoßen >= takt) {
            griefAngestoßen = now;
            try {
                aktionen.befehl("bm protokoll 1");
            } catch (Dashboard.UserError e) {
                LOG.warning("dashboard | grief_auswertung | grund=" + e.getMessage());
            }
        }
        Map<String, Object> r = quellen.schutz().get();
        if (!(r.get("zeit_ms") instanceof Number z) || z.longValue() <= griefGelesen
                || !(r.get("stunden") instanceof Number h) || h.longValue() != 1 || r.get("fehler") != null) {
            return;  // nur frische Einstunden-Auswertungen; eine 7-Tage-Auswertung von Hand löst nichts aus
        }
        griefGelesen = z.longValue();
        java.util.Set<String> frei = new java.util.HashSet<>(quellen.ops().get());
        if (cfg.get("grief_ausnahmen") instanceof List<?> l) {
            l.forEach(o -> frei.add(String.valueOf(o)));
        }
        Map<String, String> verdacht = griefVerdacht(r, frei, ((Number) cfg.get("grief_grenze")).longValue());
        verdacht.forEach((name, text) -> setze("grief:" + name, true, text, ""));
        for (String key : new ArrayList<>(aktiv.keySet())) {
            String name = key.startsWith("grief:") ? key.substring(6) : null;
            if (name != null && aktiv.get(key) && !verdacht.containsKey(name)) {
                setze(key, false, "", "Grief-Verdacht " + name + " erledigt: in der letzten Stunde unter der Grenze.");
            }
        }
    }

    /** Wer (kein Op) in der Auswertung mindestens grenze Blöcke abgebaut hat → Meldung. Rein, testbar. */
    static Map<String, String> griefVerdacht(Map<String, Object> report, java.util.Set<String> ops, long grenze) {
        Map<String, String> out = new LinkedHashMap<>();
        if (!(report.get("spieler") instanceof List<?> l)) {
            return out;
        }
        java.util.Set<String> lower = new java.util.HashSet<>();
        ops.forEach(o -> lower.add(o.toLowerCase(java.util.Locale.ROOT)));
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> p) || !(p.get("name") instanceof String name)
                    || lower.contains(name.toLowerCase(java.util.Locale.ROOT))
                    || !(p.get("abgebaut") instanceof Number ab) || ab.longValue() < grenze) {
                continue;
            }
            String wo = "";
            if (p.get("orte") instanceof List<?> orte && !orte.isEmpty() && orte.get(0) instanceof Map<?, ?> ort) {
                wo = " – meist bei " + ort.get("welt") + " " + ort.get("x") + " / " + ort.get("z");
            }
            out.put(name, "Grief-Verdacht: " + name + " hat in der letzten Stunde " + ab.longValue()
                    + " Blöcke abgebaut" + wo + ". Prüfen: Dashboard → Schutz.");
        }
        return out;
    }

    private void setze(String key, boolean jetzt, String meldung, String erholt) {
        boolean vorher = aktiv.getOrDefault(key, false);
        if (jetzt == vorher) {
            return;
        }
        aktiv.put(key, jetzt);
        ereignisse.add("alarm", (jetzt ? "Alarm: " : "Erledigt: ") + (jetzt ? meldung : erholt), jetzt ? "fehler" : "gut");
        if (verlauf != null) {
            try {
                verlauf.add(clock.millis(), key, jetzt, jetzt ? meldung : erholt);
            } catch (IOException e) {
                LOG.warning("dashboard | alarmverlauf_fehler | grund=" + e.getMessage());
            }
        }
        LOG.warning("dashboard | alarm | schlüssel=" + key + " aktiv=" + jetzt);
        // Bremse je Schlüssel UND Richtung: Vorher teilten sich Alarm und Erholung eine Minute – erholte sich etwas
        // schnell, verschluckte die Bremse das „wieder in Ordnung“ und der Webhook zeigte den Alarm als offen
        // (gefunden 2026-12-06 im AutomatikTest).
        melde(key + (jetzt ? ":an" : ":aus"), (jetzt ? "⚠ " : "✓ ") + (jetzt ? meldung : erholt));
    }

    // ---------------------------------------------------------------- Webhook

    /** An den Webhook schicken (im Hintergrund); höchstens eine Meldung je Schlüssel und Minute. */
    synchronized void melde(String key, String text) {
        String url = (String) cfg.get("webhook_url");
        if (url == null || url.isBlank()) {
            return;
        }
        long now = clock.millis();
        Long last = zuletztGesendet.get(key);
        if (last != null && now - last < 60_000) {
            return;
        }
        zuletztGesendet.put(key, now);
        HttpRequest req = request(url, (String) cfg.get("webhook_art"), text);
        sender.submit(() -> {
            try {
                HttpResponse<Void> r = http.send(req, HttpResponse.BodyHandlers.discarding());
                synchronized (this) {
                    gesendet.add(r.statusCode() + " " + text);
                    zustellung = zustellung(r.statusCode(), "", false);
                }
                if (r.statusCode() >= 300) {
                    LOG.warning("dashboard | webhook_abgelehnt | status=" + r.statusCode());
                }
            } catch (IOException e) {
                synchronized (this) {
                    zustellung = zustellung(-1, fehlerText(e), false);
                }
                LOG.warning("dashboard | webhook_fehler | grund=" + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static HttpRequest request(String url, String art, String text) {
        String body = switch (art) {
            case "ntfy" -> text;
            case "json" -> Json.write(Map.of("text", text, "quelle", "dev01"));
            default -> Json.write(Map.of("content", "**dev01** " + text));
        };
        String type = "ntfy".equals(art) ? "text/plain; charset=utf-8" : "application/json";
        return HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", type).header("User-Agent", "baumeister-dashboard")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
    }

    private Map<String, Object> zustellung(int status, String fehler, boolean test) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("zeit_ms", clock.millis());
        m.put("ok", status >= 200 && status < 300);
        m.put("status", status);
        m.put("fehler", fehler);
        m.put("test", test);
        return m;
    }

    /** Verständlicher Grund statt Java-Ausnahme – die Adresse selbst (mit Geheimnis im Pfad) nie. */
    static String fehlerText(IOException e) {
        String n = e.getClass().getSimpleName();
        if (e instanceof java.net.http.HttpTimeoutException) {
            return "Keine Antwort innerhalb von 10 s.";
        }
        if (e instanceof java.net.ConnectException) {
            return "Verbindung abgelehnt oder Ziel nicht erreichbar.";
        }
        if (e instanceof java.net.UnknownHostException || n.contains("UnresolvedAddress")) {
            return "Name des Dienstes nicht auflösbar (DNS).";
        }
        if (e instanceof javax.net.ssl.SSLException) {
            return "TLS-Fehler: Zertifikat des Dienstes nicht vertrauenswürdig.";
        }
        return "Netzfehler (" + n + ").";
    }

    /**
     * Testmeldung sofort und mit Ergebnis (2026-12-13): Vorher ging „Testmeldung“ still in den Hintergrund – ob Discord
     * sie annahm (204), die Adresse falsch war (404) oder ntfy gar nicht erreichbar, stand nur im Journal. Jetzt wartet
     * die Seite höchstens 10 s auf die Antwort. Nur an die gespeicherte Adresse (die zu ändern braucht eine
     * Bestätigung), höchstens alle {@link #TEST_ABSTAND_MS}.
     */
    Map<String, Object> testeWebhook() throws Dashboard.UserError {
        String url;
        String art;
        synchronized (this) {
            url = (String) cfg.get("webhook_url");
            art = (String) cfg.get("webhook_art");
            if (url == null || url.isBlank()) {
                throw new Dashboard.UserError(400, "Kein Webhook eingetragen – erst Adresse speichern.");
            }
            long now = clock.millis();
            if (letzterTest >= 0 && now - letzterTest < TEST_ABSTAND_MS) {
                throw new Dashboard.UserError(429, "Eben erst getestet – bitte ein paar Sekunden warten.");
            }
            letzterTest = now;
        }
        long t0 = System.nanoTime();
        Map<String, Object> z;
        try {
            HttpResponse<Void> r = http.send(request(url, art, "🧪 Testmeldung vom Server-Dashboard – wenn du das liest, "
                    + "kommen Alarme an."), HttpResponse.BodyHandlers.discarding());
            z = zustellung(r.statusCode(), "", true);
        } catch (IOException e) {
            z = zustellung(-1, fehlerText(e), true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Dashboard.UserError(503, "Abgebrochen.");
        }
        z.put("dauer_ms", (System.nanoTime() - t0) / 1_000_000);
        synchronized (this) {
            zustellung = z;
        }
        LOG.info("dashboard | webhook_test | status=" + z.get("status"));
        return z;
    }

    synchronized List<String> gesendet() {
        return new ArrayList<>(gesendet);
    }
}
