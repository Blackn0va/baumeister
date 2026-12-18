package com.blackn0va.baumeister;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.Location;

/**
 * Statusdatei für das Server-Dashboard (2026-12-08, Wunsch: „aus der Sicht des Plugins sehen, wo gerade Vera steht“):
 * plugins/Baumeister/dashboard-status.json, alle 5 s.
 *
 * Warum eine Datei und kein RCON-Befehl: Das Dashboard liest schon Minikarte und Knotenstatus als Dateien (0644); ein
 * Befehl je Abfrage stünde im Server-Log und kostete einen Platz in der einen RCON-Verbindung. Geschrieben wird nur,
 * wenn sich etwas geändert hat (Vergleich des Textes ohne Zeitstempel) – sonst schriebe der Server alle 5 s dieselbe
 * Datei auf die Platte.
 *
 * Inhalt: Vera je Besitzer (Welt, Ort, was sie tut), der laufende Bau (Besitzer, Ort, Fortschritt), ob der
 * Baumeister gerade nachdenkt, der Claude-Stand (Modus, Aufträge, letzter Fehler, Kosten seit dem Start) und der
 * Wartungsmodus (an, Grund, seit, wer hinein darf, abgewiesene Verbindungen). Keine Chatinhalte, keine IP.
 *
 * Threads: snapshot() im Hauptthread (liest Entities), Schreiben asynchron. Fehler: Schreibfehler nur ins Log.
 */
final class DashboardStatus {

    static final String FILE = "dashboard-status.json";
    private static final Logger LOG = Logger.getLogger("Baumeister");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final BaumeisterPlugin plugin;
    static final String CHRONICLE = "dashboard-chronik.json";
    private final Path file;
    private final Path chronicle;
    private String last = "";
    private String lastChronicle = "";

    DashboardStatus(BaumeisterPlugin plugin) {
        this.plugin = plugin;
        this.file = plugin.getDataFolder().toPath().resolve(FILE);
        this.chronicle = plugin.getDataFolder().toPath().resolve(CHRONICLE);
        BuildChronicle.load(chronicle);
        lastChronicle = BuildChronicle.json();
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 100L, 100L);
    }

    private void tick() {
        Map<String, Object> m;
        try {
            m = snapshot();
        } catch (RuntimeException e) {
            // Taktgrenze: Ein Fehler beim Lesen (Welt entladen) soll den Takt nicht beenden.
            LOG.log(Level.FINE, "dashboard_status | lesefehler", e);
            return;
        }
        String body = GSON.toJson(m);
        if (body.equals(last)) {
            return;
        }
        last = body;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("zeit_ms", System.currentTimeMillis());
        out.putAll(m);
        String text = GSON.toJson(out);
        String chron = BuildChronicle.json();
        boolean chronChanged = !chron.equals(lastChronicle);
        lastChronicle = chron;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            write(file, text);
            if (chronChanged) {
                write(chronicle, chron);
            }
        });
    }

    static void write(Path file, String text) {
        try {
            Path tmp = file.resolveSibling(file.getFileName() + ".neu");
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.warning(() -> "dashboard_status | schreibfehler | grund=" + e.getMessage());
        }
    }

    /** Hauptthread. Paketprivat für den Test der Form (claude()). */
    Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        CompanionService c = plugin.companion();
        m.put("vera", c == null ? List.of() : c.dashboard());
        BuildService s = plugin.service();
        m.put("denkt", s != null && s.isThinking());
        BuildJob job = s == null ? null : s.activeJob();
        if (job != null) {
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("besitzer", job.ownerName());
            Location at = job.center();
            if (at != null && at.getWorld() != null) {
                b.put("welt", at.getWorld().getName());
                b.put("x", at.getBlockX());
                b.put("y", at.getBlockY());
                b.put("z", at.getBlockZ());
            }
            b.put("gesetzt", job.placed());
            b.put("gesamt", job.total());
            b.put("prüft", job.checking());
            m.put("bau", b);
        } else {
            m.put("bau", null);
        }
        m.put("stadt", plugin.city() == null ? null : plugin.city().dashboard());
        m.put("claude", claude(plugin.claudeConfig()));
        m.put("chronik", BuildChronicle.list());
        // Wartungsmodus (2026-12-16): Das Dashboard zeigt ihn auf jeder Seite, damit er nicht vergessen wird. Der
        // Schlüssel fehlt nie – an ihm erkennt das Dashboard, dass dieses Plugin /bm wartung kennt.
        MaintenanceService w = plugin.maintenance();
        m.put("wartung", w == null ? Map.of("an", false) : w.dashboard());
        return m;
    }

    /** Claude-Teil der Statusdatei. Rein, testbar. */
    static Map<String, Object> claude(ClaudeRoute.Config c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("modus", c.mode().name().toLowerCase(java.util.Locale.ROOT));
        m.put("vera", c.vera());
        m.put("modell", c.model());
        m.put("max_schritte", c.maxSteps());
        m.put("max_ausdehnung", c.maxExtent());
        m.put("aufträge", ClaudeRoute.CALLS.get());
        m.put("zuletzt_ok_ms", ClaudeRoute.LAST_OK_MS.get());
        m.put("letzter_fehler", ClaudeRoute.LAST_ERROR.get());
        m.put("kosten_eur", ClaudeRoute.MICRO_EUR.get() / 1e6);
        return m;
    }
}
