package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Warteschlange der Vorgenerierung (2026-12-17): weitere Läufe einreihen, die das Dashboard nacheinander startet.
 *
 * Warum: Das Plugin kennt genau einen Lauf; ein neuer Start ersetzt den alten. Für „erst die alte Basis, dann die
 * Hauptwelt bis 6 000“ stand am 2026-12-16 ein Shell-Skript als systemd-Einheit auf dev01, das minütlich per RCON den
 * Status las. Das war nur von der Konsole aus steuerbar und unsichtbar im Dashboard. Jetzt steht die Kette hier.
 *
 * Regeln (Wer das lockert, startet womöglich über einen laufenden Lauf hinweg – das Plugin ersetzt ihn stumm):
 * - gestartet wird nur, wenn der Plugin-Stand frisch ist und keinen Lauf zeigt oder einen fertigen
 * - ein angehaltener oder abgebrochener Lauf hält die Schlange an; weiter geht es erst nach „Weiter“ oder Entfernen
 * - nach einem Start {@link #GRACE_MS} warten, bis der neue Lauf im Stand steht, auch nach einem Fehlversuch
 *
 * Datei im Zustandsordner, atomar ersetzt; ohne Datei (Tests) nur im Speicher. Threads: synchronized (Takt und Web).
 * Fehler: kaputte Datei beiseite und leer beginnen; Schreibfehler gehen an den Aufrufer.
 */
final class PregenQueue {

    static final int MAX = 20;
    static final long GRACE_MS = 120_000;
    private static final Logger LOG = Logger.getLogger("dashboard");

    private final Path file;
    private final Clock clock;
    private final Supplier<Optional<Map<String, Object>>> run;
    private final BaumeisterLink.Console console;
    private final List<Map<String, Object>> jobs = new ArrayList<>();
    private long lastStartMs = Long.MIN_VALUE / 2;
    private String lastError = "";
    /**
     * Angehalten (2026-12-17, Nutzerwunsch „im Dashboard einstellen, ob vorab generiert wird“): Die Schlange startet
     * nichts, bis sie fortgesetzt wird. Seit 2026-12-19 ist das die Vorgabe (Nutzer: „automatische Weltgenerierung für
     * alle Welten standardmäßig aus“): Merker ist jetzt „.an“ neben der Schlange, nur mit ihm startet sie von selbst.
     * Vorher hieß der Merker „.angehalten“, und ohne Datei lief die Schlange. Wer das zurückdreht, lässt nach jedem
     * frischen Zustandsordner wieder automatisch erzeugen.
     */
    private boolean paused;

    PregenQueue(Path file, Clock clock, Supplier<Optional<Map<String, Object>>> run, BaumeisterLink.Console console) {
        this.file = file;
        this.clock = clock;
        this.run = run;
        this.console = console;
        load();
        paused = file == null || !Files.exists(runFile());
        if (file != null) {
            try {
                Files.deleteIfExists(file.resolveSibling(file.getFileName() + ".angehalten"));  // alter Merker
            } catch (IOException e) {
                LOG.warning("dashboard | vorgenerierung | alter_merker_bleibt | grund=" + e.getMessage());
            }
        }
    }

    private Path runFile() {
        return file.resolveSibling(file.getFileName() + ".an");
    }

    synchronized String pause(boolean on, String by) throws IOException {
        if (file != null) {
            if (on) {
                Files.deleteIfExists(runFile());
            } else {
                Files.writeString(runFile(), "von=" + by + "\n", StandardCharsets.UTF_8);
            }
        }
        paused = on;
        LOG.info("dashboard | vorgenerierung | warteschlange " + (on ? "angehalten" : "fortgesetzt") + " | von=" + by);
        return on ? "Automatik aus – die Warteschlange startet nichts von selbst."
                : "Automatik an – die Warteschlange startet den nächsten Eintrag, sobald frei ist.";
    }

    private void load() {
        if (file == null || !Files.exists(file)) {
            return;
        }
        try {
            if (KiLink.plain(Json.parse(Files.readString(file, StandardCharsets.UTF_8), 4)) instanceof List<?> l) {
                for (Object o : l) {
                    if (o instanceof Map<?, ?> m && valid(m)) {
                        Map<String, Object> j = new LinkedHashMap<>();
                        m.forEach((k, v) -> j.put(String.valueOf(k), v));
                        jobs.add(j);
                    }
                }
            }
        } catch (IOException | Json.JsonException e) {
            LOG.warning("dashboard | vorgenerierung | warteschlange unlesbar, beiseite | grund=" + e.getMessage());
            try {
                Files.move(file, file.resolveSibling(file.getFileName() + ".kaputt"),
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException moveFailed) {
                LOG.warning("dashboard | vorgenerierung | beiseitelegen fehlgeschlagen | grund="
                        + moveFailed.getMessage());
            }
            jobs.clear();
        }
    }

    /** Ein Eintrag aus der Datei zählt nur, wenn er dieselbe Prüfung besteht wie beim Einreihen. */
    private static boolean valid(Map<?, ?> m) {
        if (!(m.get("id") instanceof String id) || !id.matches("[a-f0-9]{8}")) {
            return false;
        }
        try {
            command(m);
            return true;
        } catch (Dashboard.UserError e) {
            return false;
        }
    }

    private static String command(Map<?, ?> j) throws Dashboard.UserError {
        return Leistung.startCommand(str(j.get("welt")), str(j.get("radius")), str(j.get("x")), str(j.get("z")),
                Boolean.TRUE.equals(j.get("mit_spielern")));
    }

    private static String str(Object o) {
        if (o == null) {
            return "";
        }
        return o instanceof Number n ? String.valueOf(n.longValue()) : String.valueOf(o);
    }

    synchronized Map<String, Object> view() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("einträge", jobs.stream().map(LinkedHashMap::new).toList());
        m.put("max", MAX);
        m.put("zustand", state());
        m.put("angehalten", paused);
        if (!lastError.isEmpty()) {
            m.put("fehler", lastError);
        }
        return m;
    }

    /** Lesbarer Grund, warum gerade (nicht) gestartet wird – für die Seite. */
    private String state() {
        if (jobs.isEmpty()) {
            return "leer";
        }
        if (paused) {
            return "pausiert";
        }
        Optional<Map<String, Object>> r = run.get();
        if (r.isEmpty()) {
            return "stand_unbekannt";
        }
        if (clock.millis() - lastStartMs < GRACE_MS) {
            return "startet";
        }
        return idle(r.get()) ? "bereit" : Boolean.TRUE.equals(r.get().get("läuft")) ? "wartet_auf_lauf" : "angehalten";
    }

    private static boolean idle(Map<String, Object> r) {
        if (r.isEmpty()) {
            return true;
        }
        long done = r.get("fertig") instanceof Number n ? n.longValue() : -1;
        long total = r.get("gesamt") instanceof Number n ? n.longValue() : Long.MAX_VALUE;
        return !Boolean.TRUE.equals(r.get("läuft")) && done >= total;
    }

    synchronized String add(String world, String radius, String x, String z, boolean withPlayers, String by)
            throws Dashboard.UserError, IOException {
        String cmd = Leistung.startCommand(world, radius, x, z, withPlayers);
        if (jobs.size() >= MAX) {
            throw new Dashboard.UserError(409, "Warteschlange voll (" + MAX + " Einträge).");
        }
        Map<String, Object> j = new LinkedHashMap<>();
        j.put("id", UUID.randomUUID().toString().replace("-", "").substring(0, 8));
        j.put("welt", world.strip());
        j.put("radius", Long.parseLong(radius.strip()));
        boolean hasX = x != null && !x.isBlank();
        if (hasX) {
            j.put("x", Long.parseLong(x.strip()));
            j.put("z", Long.parseLong(z.strip()));
        }
        j.put("mit_spielern", withPlayers);
        j.put("von", by);
        j.put("zeit_ms", clock.millis());
        jobs.add(j);
        save();
        LOG.info("dashboard | vorgenerierung | eingereiht | von=" + by + " befehl=" + cmd + " platz=" + jobs.size());
        return "Eingereiht als Nr. " + jobs.size() + ": " + cmd.substring("bm vorgenerieren ".length());
    }

    synchronized String remove(String id, String by) throws Dashboard.UserError, IOException {
        boolean gone = jobs.removeIf(j -> j.get("id").equals(id));
        if (!gone) {
            throw new Dashboard.UserError(404, "Eintrag nicht gefunden.");
        }
        save();
        LOG.info("dashboard | vorgenerierung | entfernt | von=" + by + " id=" + id);
        return "Entfernt.";
    }

    synchronized String clear(String by) throws IOException {
        int n = jobs.size();
        jobs.clear();
        lastError = "";
        save();
        LOG.info("dashboard | vorgenerierung | geleert | von=" + by + " anzahl=" + n);
        return n + " Einträge entfernt.";
    }

    /** Takt (30 s): den nächsten Lauf starten, wenn das Plugin frei ist. */
    synchronized void tick() {
        if (jobs.isEmpty() || !"bereit".equals(state())) {
            return;
        }
        Map<String, Object> j = jobs.get(0);
        lastStartMs = clock.millis();
        String cmd;
        try {
            cmd = command(j);
        } catch (Dashboard.UserError e) {
            // kann nur eine von Hand geänderte Datei sein: Eintrag verwerfen statt ewig zu blockieren
            jobs.remove(0);
            lastError = "Ungültiger Eintrag verworfen: " + e.getMessage();
            saveQuietly();
            return;
        }
        String answer;
        try {
            answer = console.run(cmd);
        } catch (Dashboard.UserError e) {
            lastError = "Start fehlgeschlagen: " + e.getMessage();
            LOG.warning("dashboard | vorgenerierung | start fehlgeschlagen | befehl=" + cmd + " grund=" + e.getMessage());
            return;
        }
        // Das Plugin meldet „Vorgenerierung gestartet: …“; alles andere (unbekannte Welt …) lässt den Eintrag stehen.
        if (answer == null || !answer.contains("gestartet")) {
            lastError = "Plugin hat nicht gestartet: " + (answer == null ? "" : answer.replaceAll("§.", "").strip());
            LOG.warning("dashboard | vorgenerierung | nicht gestartet | befehl=" + cmd + " antwort=" + answer);
            return;
        }
        jobs.remove(0);
        lastError = "";
        saveQuietly();
        LOG.info("dashboard | vorgenerierung | aus warteschlange gestartet | befehl=" + cmd + " rest=" + jobs.size());
    }

    private void saveQuietly() {
        try {
            save();
        } catch (IOException e) {
            LOG.warning("dashboard | vorgenerierung | warteschlange nicht gespeichert | grund=" + e.getMessage());
        }
    }

    private void save() throws IOException {
        if (file == null) {
            return;
        }
        Path tmp = file.resolveSibling(file.getFileName() + ".neu");
        Files.writeString(tmp, Json.write(new ArrayList<>(jobs)), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
