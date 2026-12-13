package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Werkstatt (Wunsch 2026-12-06: „Werkzeuge auf dem Server, die ich für StreamWizard brauche, in Claude eingehängt“):
 * Notizbuch je Projekt und Aufgaben. Beides liegt auf dev01 und ist über die Seite UND über MCP erreichbar – so teilen
 * Claude auf dem PC, dem Laptop und im Browser dasselbe Projektgedächtnis.
 *
 * Notizen: Markdown-Dateien unter notizen/&lt;projekt&gt;/&lt;name&gt;.md, je höchstens {@link #MAX_NOTE} Byte. Beim
 * Überschreiben bleibt die alte Fassung als .alt-&lt;zeit&gt; liegen (die 10 neuesten) – eine KI, die eine Notiz
 * versehentlich leert, soll nichts unwiederbringlich löschen.
 * Aufgaben: aufgaben.json, atomar ersetzt.
 *
 * Namen sind streng (keine Pfade, kein „..“): Projekt [a-z0-9-], Notiz Buchstaben/Ziffern/Leerzeichen/._-.
 * Threads: alle öffentlichen Methoden synchronized. Fehler: Dashboard.UserError mit deutschem Text.
 */
final class Werkstatt {

    static final Pattern PROJECT = Pattern.compile("[a-z0-9][a-z0-9-]{0,31}");
    static final Pattern NOTE = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} ._-]{0,59}");
    static final int MAX_NOTE = 1024 * 1024;
    static final int MAX_TASKS = 2000;
    static final List<String> STATES = List.of("offen", "läuft", "erledigt");
    private static final int KEEP_OLD = 10;

    private final Path notes;
    private final Path tasksFile;
    private final Clock clock;
    private final List<Map<String, Object>> tasks = new ArrayList<>();
    private long nextId = 1;

    Werkstatt(Path dir, Clock clock) throws IOException {
        this.notes = dir.resolve("notizen");
        this.tasksFile = dir.resolve("aufgaben.json");
        this.clock = clock;
        Files.createDirectories(notes);
        loadTasks();
    }

    // ---------------------------------------------------------------- Notizen

    private Path noteFile(String project, String name) throws Dashboard.UserError {
        if (project == null || !PROJECT.matcher(project).matches()) {
            throw new Dashboard.UserError(400, "Projektname nur aus a–z, 0–9 und Bindestrich (z. B. streamwizard).");
        }
        if (name == null || !NOTE.matcher(name).matches() || name.contains("..")) {
            throw new Dashboard.UserError(400, "Notizname: Buchstaben, Ziffern, Leerzeichen, Punkt, Bindestrich.");
        }
        return notes.resolve(project).resolve(name + ".md");
    }

    synchronized List<Map<String, Object>> noteList() throws IOException {
        List<Map<String, Object>> out = new ArrayList<>();
        try (DirectoryStream<Path> projects = Files.newDirectoryStream(notes)) {
            for (Path p : projects) {
                if (!Files.isDirectory(p)) {
                    continue;
                }
                try (DirectoryStream<Path> files = Files.newDirectoryStream(p, "*.md")) {
                    for (Path f : files) {
                        String n = f.getFileName().toString();
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("projekt", p.getFileName().toString());
                        m.put("name", n.substring(0, n.length() - 3));
                        m.put("bytes", Files.size(f));
                        m.put("geändert_ms", Files.getLastModifiedTime(f).toMillis());
                        out.add(m);
                    }
                }
            }
        }
        out.sort(Comparator.comparing((Map<String, Object> m) -> (Long) m.get("geändert_ms")).reversed());
        return out;
    }

    synchronized String readNote(String project, String name) throws IOException, Dashboard.UserError {
        Path f = noteFile(project, name);
        if (!Files.exists(f)) {
            throw new Dashboard.UserError(404, "Notiz nicht gefunden: " + project + "/" + name);
        }
        return Files.readString(f, StandardCharsets.UTF_8);
    }

    synchronized Map<String, Object> writeNote(String project, String name, String text, boolean append)
            throws IOException, Dashboard.UserError {
        Path f = noteFile(project, name);
        String t = text == null ? "" : text;
        String full = append && Files.exists(f) ? Files.readString(f, StandardCharsets.UTF_8) + "\n" + t : t;
        byte[] b = full.getBytes(StandardCharsets.UTF_8);
        if (b.length > MAX_NOTE) {
            throw new Dashboard.UserError(413, "Notiz zu groß (höchstens 1 MiB).");
        }
        Files.createDirectories(f.getParent());
        if (Files.exists(f)) {
            Files.copy(f, backupName(f));
            pruneOld(f);
        }
        Path tmp = f.resolveSibling(f.getFileName() + ".neu");
        Files.write(tmp, b);
        Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return Map.of("projekt", project, "name", name, "bytes", (long) b.length);
    }

    synchronized boolean deleteNote(String project, String name) throws IOException, Dashboard.UserError {
        Path f = noteFile(project, name);
        if (!Files.exists(f)) {
            return false;
        }
        // Nicht weg, sondern zur alten Fassung: Löschen per KI soll rückholbar bleiben.
        Files.move(f, backupName(f));
        pruneOld(f);
        return true;
    }

    /**
     * Freier Name für eine Sicherung. Vorher „.alt-&lt;millis&gt;“ allein: Zwei Sicherungen in derselben Millisekunde
     * (KI schreibt und löscht direkt hintereinander) kollidierten – Löschen brach ab, Speichern überschrieb die ältere
     * Sicherung (gefunden 2026-12-06 im WerkstattTest).
     */
    private Path backupName(Path f) {
        String base = f.getFileName() + ".alt-" + clock.millis();
        Path p = f.resolveSibling(base);
        for (int i = 2; Files.exists(p); i++) {
            p = f.resolveSibling(base + "-" + i);
        }
        return p;
    }

    private void pruneOld(Path f) throws IOException {
        String prefix = f.getFileName() + ".alt-";
        List<Path> old = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(f.getParent(), prefix + "*")) {
            ds.forEach(old::add);
        }
        old.sort(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed());
        for (int i = KEEP_OLD; i < old.size(); i++) {
            Files.deleteIfExists(old.get(i));
        }
    }

    /** Volltextsuche (ohne Groß/Klein) über alle Notizen: höchstens 30 Treffer mit Zeile. */
    synchronized List<Map<String, Object>> search(String query) throws IOException, Dashboard.UserError {
        return search(query, null);
    }

    /** Je Notiz höchstens so viele Trefferzeilen – sonst füllt eine lange Notiz alle 30 Plätze. */
    static final int HITS_PER_NOTE = 5;

    /**
     * Suche mit mehreren Wörtern (2026-12-13): Eine Notiz passt, wenn JEDES Wort in Name oder Text vorkommt; gezeigt
     * werden die Zeilen mit einem der Wörter (je Notiz höchstens {@link #HITS_PER_NOTE}), „treffer“ zählt alle. Vorher
     * war „release yubikey“ ein einziger Suchtext und fand nichts, wenn die Wörter in verschiedenen Zeilen standen;
     * eine lange Notiz mit vielen Treffern verdrängte alle anderen. Optional nur ein Projekt.
     */
    synchronized List<Map<String, Object>> search(String query, String project) throws IOException, Dashboard.UserError {
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        if (q.length() < 2) {
            throw new Dashboard.UserError(400, "Suchbegriff mit mindestens 2 Zeichen.");
        }
        if (project != null && !project.isEmpty() && !PROJECT.matcher(project).matches()) {
            throw new Dashboard.UserError(400, "Projektname nur aus a–z, 0–9 und Bindestrich.");
        }
        List<String> words = java.util.Arrays.stream(q.split("\\s+")).filter(x -> !x.isEmpty()).distinct().limit(8)
                .toList();
        List<Map<String, Object>> hits = new ArrayList<>();
        for (Map<String, Object> n : noteList()) {
            if (project != null && !project.isEmpty() && !project.equals(n.get("projekt"))) {
                continue;
            }
            Path f = notes.resolve((String) n.get("projekt")).resolve(n.get("name") + ".md");
            String name = ((String) n.get("name")).toLowerCase(Locale.ROOT);
            String text = Files.readString(f, StandardCharsets.UTF_8);
            String all = name + "\n" + text.toLowerCase(Locale.ROOT);
            if (!words.stream().allMatch(all::contains)) {
                continue;
            }
            List<String> lines = text.lines().toList();
            List<Map<String, Object>> own = new ArrayList<>();
            int count = 0;
            for (int i = 0; i < lines.size(); i++) {
                String l = lines.get(i).toLowerCase(Locale.ROOT);
                if (words.stream().anyMatch(l::contains)) {
                    count++;
                    if (own.size() < HITS_PER_NOTE) {
                        own.add(hit(n, i, lines.get(i)));
                    }
                }
            }
            if (own.isEmpty()) {
                own.add(hit(n, 0, lines.isEmpty() ? "" : lines.get(0))); // nur der Name passte
            }
            for (Map<String, Object> h : own) {
                h.put("treffer", Math.max(1, count));
            }
            for (Map<String, Object> h : own) {
                if (hits.size() < 30) {
                    hits.add(h);
                }
            }
        }
        return hits;
    }

    private static Map<String, Object> hit(Map<String, Object> note, int i, String line) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("projekt", note.get("projekt"));
        m.put("name", note.get("name"));
        m.put("zeile", i + 1);
        m.put("text", line.length() > 200 ? line.substring(0, 200) : line);
        return m;
    }

    // ---------------------------------------------------------------- Aufgaben

    synchronized List<Map<String, Object>> tasks(String project) {
        List<Map<String, Object>> out = new ArrayList<>();
        java.time.LocalDate heute = java.time.LocalDate.now(clock);
        for (Map<String, Object> t : tasks) {
            if (project == null || project.isEmpty() || project.equals(t.get("projekt"))) {
                Map<String, Object> c = new LinkedHashMap<>(t);
                // Überfällig (2026-12-13): Fälligkeit vor heute und nicht erledigt – gerechnet, nicht gespeichert.
                c.put("überfällig", überfällig(t.get("fällig"), t.get("status"), heute));
                out.add(c);
            }
        }
        return out;
    }

    synchronized Map<String, Object> addTask(String project, String title, String text, String prio)
            throws IOException, Dashboard.UserError {
        return addTask(project, title, text, prio, null);
    }

    /** Von Hand verdorbene aufgaben.json (kein Datum) soll die Liste nicht sprengen – dann eben nicht überfällig. */
    private static boolean überfällig(Object due, Object status, java.time.LocalDate heute) {
        if (!(due instanceof String f) || f.isEmpty() || "erledigt".equals(status)) {
            return false;
        }
        try {
            return java.time.LocalDate.parse(f).isBefore(heute);
        } catch (java.time.format.DateTimeParseException e) {
            return false;
        }
    }

    /** Fälligkeit: leer = keine, sonst JJJJ-MM-TT zwischen 2000 und 2100. */
    static String fällig(String v) throws Dashboard.UserError {
        String s = v == null ? "" : v.strip();
        if (s.isEmpty()) {
            return "";
        }
        try {
            java.time.LocalDate d = java.time.LocalDate.parse(s);
            if (d.getYear() >= 2000 && d.getYear() <= 2100) {
                return d.toString();
            }
        } catch (java.time.format.DateTimeParseException e) {
            // fällt unten in die Meldung
        }
        throw new Dashboard.UserError(400, "Fälligkeit als Datum JJJJ-MM-TT.");
    }

    synchronized Map<String, Object> addTask(String project, String title, String text, String prio, String due)
            throws IOException, Dashboard.UserError {
        if (project == null || !PROJECT.matcher(project).matches()) {
            throw new Dashboard.UserError(400, "Projektname nur aus a–z, 0–9 und Bindestrich.");
        }
        String t = clean(title, 200);
        if (t.isEmpty()) {
            throw new Dashboard.UserError(400, "Die Aufgabe braucht einen Titel.");
        }
        if (tasks.size() >= MAX_TASKS) {
            throw new Dashboard.UserError(409, "Zu viele Aufgaben – erledigte aufräumen.");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", nextId++);
        m.put("projekt", project);
        m.put("titel", t);
        m.put("text", text == null ? "" : text.length() > 20_000 ? text.substring(0, 20_000) : text);
        m.put("status", "offen");
        m.put("prio", prio(prio));
        m.put("fällig", fällig(due));
        m.put("angelegt_ms", clock.millis());
        m.put("geändert_ms", clock.millis());
        tasks.add(m);
        saveTasks();
        return new LinkedHashMap<>(m);
    }

    synchronized Map<String, Object> updateTask(long id, String status, String title, String text, String prio)
            throws IOException, Dashboard.UserError {
        return updateTask(id, status, title, text, prio, null);
    }

    /** Wie oben; due null = unverändert, "" = Fälligkeit entfernen. */
    synchronized Map<String, Object> updateTask(long id, String status, String title, String text, String prio,
            String due) throws IOException, Dashboard.UserError {
        String dueChecked = due == null ? null : fällig(due);
        Map<String, Object> m = tasks.stream().filter(t -> ((Long) t.get("id")) == id).findFirst()
                .orElseThrow(() -> new Dashboard.UserError(404, "Aufgabe " + id + " gibt es nicht."));
        if (status != null && !status.isEmpty()) {
            if (!STATES.contains(status)) {
                throw new Dashboard.UserError(400, "Status nur offen, läuft oder erledigt.");
            }
            m.put("status", status);
        }
        if (title != null && !title.isBlank()) {
            m.put("titel", clean(title, 200));
        }
        if (text != null) {
            m.put("text", text.length() > 20_000 ? text.substring(0, 20_000) : text);
        }
        if (prio != null && !prio.isEmpty()) {
            m.put("prio", prio(prio));
        }
        if (dueChecked != null) {
            m.put("fällig", dueChecked);
        }
        m.put("geändert_ms", clock.millis());
        saveTasks();
        return new LinkedHashMap<>(m);
    }

    synchronized boolean deleteTask(long id) throws IOException {
        boolean removed = tasks.removeIf(t -> ((Long) t.get("id")) == id);
        if (removed) {
            saveTasks();
        }
        return removed;
    }

    private static String prio(String p) throws Dashboard.UserError {
        String v = p == null || p.isEmpty() ? "normal" : p;
        if (!List.of("hoch", "normal", "niedrig").contains(v)) {
            throw new Dashboard.UserError(400, "Priorität nur hoch, normal oder niedrig.");
        }
        return v;
    }

    private static String clean(String s, int max) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder();
        s.codePoints().filter(cp -> cp >= 0x20 && cp != 0x7f).limit(max).forEach(b::appendCodePoint);
        return b.toString().strip();
    }

    private void loadTasks() throws IOException {
        if (!Files.exists(tasksFile)) {
            return;
        }
        try {
            if (Json.parse(Files.readString(tasksFile, StandardCharsets.UTF_8), 6) instanceof Json.Arr arr) {
                for (Json.Value v : arr.items()) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) KiLink.plain(v);
                    tasks.add(new LinkedHashMap<>(m));
                    nextId = Math.max(nextId, ((Long) m.get("id")) + 1);
                }
            }
        } catch (Json.JsonException | ClassCastException | NullPointerException e) {
            // Kaputte Datei nicht überschreiben (das wären alle Aufgaben weg): beiseitelegen und leer beginnen.
            Files.move(tasksFile, tasksFile.resolveSibling("aufgaben.json.kaputt-" + clock.millis()));
            tasks.clear();
        }
    }

    private void saveTasks() throws IOException {
        Path tmp = tasksFile.resolveSibling("aufgaben.json.neu");
        Files.writeString(tmp, Json.write(tasks), StandardCharsets.UTF_8);
        Files.move(tmp, tasksFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static Optional<Long> id(String s) {
        try {
            return s == null ? Optional.empty() : Optional.of(Long.parseLong(s.strip()));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
