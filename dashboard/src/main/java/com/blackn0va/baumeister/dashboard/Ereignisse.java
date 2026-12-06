package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Live-Ereignisse für den Leitstand: was auf dem Server passiert, als Zeitleiste und als Hinweis in der Seite.
 *
 * Quellen: (1) das Server-Log – Betreten, Verlassen, Chat, Start fertig, Stopp, Fehler – gelesen mit dem eigenen
 * LogTail alle 2 s, also ohne Plugin-Schnittstelle und ohne zusätzliche Last; (2) Aktionen im Dashboard (Neustart
 * geplant, Upload, Einstellungen, Anmeldung) über {@link #add}.
 * Die Seite fragt mit „ab=&lt;letzte Kennung&gt;“ nach (2 s); ein Ringpuffer hält die letzten {@link #KEEP}.
 *
 * Chat steht nur im Speicher, nie in einer Datei des Dashboards: Chat ist Spielerinhalt (Datenschutz), das Server-Log
 * hat ihn ohnehin. Nach einem Neustart des Dashboards beginnt die Zeitleiste leer.
 *
 * Threads: poll() aus dem Takt, add() von HTTP-Threads; alles synchronized. Fehler: Lesefehler des Logs werden still
 * übergangen (nächster Takt).
 */
final class Ereignisse {

    static final int KEEP = 500;
    // Paper-Logzeile: „[12:34:56] [Server thread/INFO]: Alex joined the game“
    private static final Pattern LINE = Pattern.compile("^\\[(\\d\\d:\\d\\d:\\d\\d)] \\[([^/\\]]+)/(\\w+)]: (.*)$");
    private static final Pattern JOIN = Pattern.compile("^(\\.?\\w{1,16}) joined the game$");
    private static final Pattern LEAVE = Pattern.compile("^(\\.?\\w{1,16}) left the game$");
    private static final Pattern CHAT = Pattern.compile("^(?:\\[Not Secure] )?<(\\.?\\w{1,16})> (.*)$");
    private static final Pattern DONE = Pattern.compile("^Done \\(([0-9.,]+)s\\)!.*");

    private final Clock clock;
    private final Path log;
    private final Deque<Map<String, Object>> ring = new ArrayDeque<>();
    private long nextId = 1;
    private long offset = -1;

    Ereignisse(Clock clock, Path latestLog) {
        this.clock = clock;
        this.log = latestLog;
    }

    synchronized void add(String kind, String text, String level) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("id", nextId++);
        e.put("zeit_ms", clock.millis());
        e.put("art", kind);
        e.put("text", text.length() > 300 ? text.substring(0, 300) : text);
        e.put("stufe", level);
        ring.addLast(e);
        while (ring.size() > KEEP) {
            ring.removeFirst();
        }
    }

    synchronized List<Map<String, Object>> since(long id, int max) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> e : ring) {
            if ((Long) e.get("id") > id) {
                out.add(e);
            }
        }
        return out.size() > max ? new ArrayList<>(out.subList(out.size() - max, out.size())) : out;
    }

    synchronized long lastId() {
        return nextId - 1;
    }

    /** Neue Logzeilen lesen und auswerten (Takt). Beim ersten Mal nur den Versatz merken – keine alten Meldungen. */
    void poll() {
        LogTail.Chunk c;
        try {
            synchronized (this) {
                c = LogTail.read(log, offset);
                boolean first = offset < 0;
                offset = c.offset();
                if (first) {
                    return;
                }
            }
        } catch (IOException e) {
            return; // Log gerade nicht lesbar (Rotation beim Start): nächster Takt
        }
        for (String line : c.lines()) {
            classify(line);
        }
    }

    /** Eine Logzeile einordnen; nicht Interessantes fällt weg. Paketprivat für Tests. */
    void classify(String line) {
        Matcher m = LINE.matcher(line);
        if (!m.matches()) {
            return;
        }
        String thread = m.group(2);
        String level = m.group(3);
        String msg = Rcon.stripColors(m.group(4));
        Matcher x;
        if ((x = JOIN.matcher(msg)).matches()) {
            add("betreten", x.group(1) + " ist dem Server beigetreten.", "info");
        } else if ((x = LEAVE.matcher(msg)).matches()) {
            add("verlassen", x.group(1) + " hat den Server verlassen.", "info");
        } else if ((x = CHAT.matcher(msg)).matches()) {
            add("chat", x.group(1) + ": " + x.group(2), "chat");
        } else if ((x = DONE.matcher(msg)).matches()) {
            add("start", "Minecraft-Server ist bereit (Start " + x.group(1).replace('.', ',') + " s).", "gut");
        } else if (msg.startsWith("Stopping server") || msg.startsWith("Stopping the server")) {
            add("stopp", "Minecraft-Server wird gestoppt.", "warnung");
        } else if (msg.startsWith("Can't keep up!")) {
            add("last", "Server kommt nicht hinterher: " + msg.replaceAll("^Can't keep up! ", ""), "warnung");
        } else if ((level.equals("ERROR") || level.equals("FATAL")) && !msg.contains("PlotSquared")) {
            add("fehler", "[" + thread + "] " + msg, "fehler");
        }
    }
}
