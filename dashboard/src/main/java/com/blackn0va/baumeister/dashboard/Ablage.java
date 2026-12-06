package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Ablage für Builds und Releases auf dev01 („darüber deployen“, Wunsch 2026-12-06): Installer, JARs, ZIPs aus jedem
 * Projekt mit Version, Notiz und SHA-256. Hochladen und Herunterladen gehen über kurzlebige Zeichen, damit es auch
 * aus Claude Code klappt (das MCP-Werkzeug liefert einen fertigen curl-Befehl), ohne Sitzung und ohne Cookie:
 * - Upload-Zeichen: einmalig, 15 min, legt Projekt/Name/Version vorher fest – der Hochladende wählt keinen Pfad.
 * - Download-Zeichen: 1 h, beliebig oft (zum Weitergeben im Heimnetz).
 * Gespeichert: ablage/&lt;id&gt;/&lt;name&gt; plus Verzeichnis ablage.json. Grenzen: je Datei und insgesamt (Platte
 * des Systems, nicht die NVMe von Minecraft).
 *
 * Threads: Verzeichnis synchronized; das Schreiben einer Datei läuft außerhalb der Sperre in eine .teil-Datei.
 * Fehler: Dashboard.UserError mit deutschem Text.
 */
final class Ablage {

    record Item(String id, String project, String name, String version, long bytes, String sha256, long time,
            String note) {
        Map<String, Object> map() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("projekt", project);
            m.put("name", name);
            m.put("version", version);
            m.put("bytes", bytes);
            m.put("sha256", sha256);
            m.put("zeit_ms", time);
            m.put("notiz", note);
            return m;
        }
    }

    private record Pending(String project, String name, String version, String note, long expires) {
    }

    private record Grant(String id, long expires) {
    }

    static final Pattern FILE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]{0,119}");
    static final Pattern VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]{0,39}");
    static final Duration UPLOAD_TTL = Duration.ofMinutes(15);
    static final Duration DOWNLOAD_TTL = Duration.ofHours(1);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path dir;
    private final Path index;
    private final Clock clock;
    private final long maxFile;
    private final long maxTotal;
    private final List<Item> items = new ArrayList<>();
    private final Map<String, Pending> uploads = new LinkedHashMap<>();
    private final Map<String, Grant> downloads = new LinkedHashMap<>();

    Ablage(Path dir, Clock clock, long maxFile, long maxTotal) throws IOException {
        this.dir = dir;
        this.index = dir.resolve("ablage.json");
        this.clock = clock;
        this.maxFile = maxFile;
        this.maxTotal = maxTotal;
        Files.createDirectories(dir);
        load();
    }

    synchronized List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = items.size() - 1; i >= 0; i--) {
            out.add(items.get(i).map());
        }
        return out;
    }

    synchronized Map<String, Object> usage() {
        long used = items.stream().mapToLong(Item::bytes).sum();
        return Map.of("belegt", used, "grenze", maxTotal, "je_datei", maxFile, "anzahl", (long) items.size());
    }

    /** Upload vorbereiten: Zeichen für genau diese Datei. */
    synchronized String prepare(String project, String name, String version, String note) throws Dashboard.UserError {
        if (project == null || !Werkstatt.PROJECT.matcher(project).matches()) {
            throw new Dashboard.UserError(400, "Projektname nur aus a–z, 0–9 und Bindestrich.");
        }
        if (name == null || !FILE.matcher(name).matches() || name.contains("..")) {
            throw new Dashboard.UserError(400, "Dateiname nur aus Buchstaben, Ziffern und . _ + - (ohne Pfad).");
        }
        String v = version == null || version.isBlank() ? "ohne-version" : version.strip();
        if (!VERSION.matcher(v).matches()) {
            throw new Dashboard.UserError(400, "Version nur aus Buchstaben, Ziffern und . _ + -.");
        }
        long now = clock.millis();
        uploads.values().removeIf(p -> p.expires < now);
        if (uploads.size() >= 20) {
            throw new Dashboard.UserError(429, "Zu viele offene Uploads.");
        }
        String token = token();
        uploads.put(token, new Pending(project, name, v, note == null ? "" : note.length() > 500
                ? note.substring(0, 500) : note, now + UPLOAD_TTL.toMillis()));
        return token;
    }

    /** Datei zum Zeichen annehmen; das Zeichen ist danach verbraucht – auch bei Fehler. */
    Map<String, Object> receive(String token, InputStream in) throws IOException, Dashboard.UserError {
        Pending p;
        synchronized (this) {
            p = uploads.remove(token == null ? "" : token);
            if (p == null || p.expires < clock.millis()) {
                throw new Dashboard.UserError(404, "Upload-Zeichen unbekannt oder abgelaufen.");
            }
        }
        String id = Long.toString(clock.millis(), 36) + "-" + token().substring(0, 6).toLowerCase();
        Path target = dir.resolve(id);
        Files.createDirectories(target);
        Path part = target.resolve(p.name + ".teil");
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 fehlt im JDK", e);
        }
        long written = 0;
        try (OutputStream out = new DigestOutputStream(Files.newOutputStream(part), sha)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) >= 0) {
                written += n;
                if (written > maxFile) {
                    throw new Dashboard.UserError(413, "Datei größer als " + (maxFile >> 20) + " MiB.");
                }
                out.write(buf, 0, n);
            }
        } catch (Dashboard.UserError | IOException e) {
            Files.deleteIfExists(part);
            Files.deleteIfExists(target);
            throw e;
        }
        if (written == 0) {
            Files.deleteIfExists(part);
            Files.deleteIfExists(target);
            throw new Dashboard.UserError(400, "Leere Datei.");
        }
        synchronized (this) {
            long used = items.stream().mapToLong(Item::bytes).sum();
            if (used + written > maxTotal) {
                Files.deleteIfExists(part);
                Files.deleteIfExists(target);
                throw new Dashboard.UserError(507, "Ablage voll – alte Dateien löschen.");
            }
            Files.move(part, target.resolve(p.name), StandardCopyOption.ATOMIC_MOVE);
            Item it = new Item(id, p.project, p.name, p.version, written, HexFormat.of().formatHex(sha.digest()),
                    clock.millis(), p.note);
            items.add(it);
            save();
            return it.map();
        }
    }

    synchronized String downloadToken(String id) throws Dashboard.UserError {
        find(id);
        long now = clock.millis();
        downloads.values().removeIf(g -> g.expires < now);
        String token = token();
        downloads.put(token, new Grant(id, now + DOWNLOAD_TTL.toMillis()));
        return token;
    }

    /** Datei zu Download-Zeichen ODER (mit Sitzung) zur Kennung. */
    synchronized Optional<Map.Entry<Item, Path>> byToken(String token) {
        Grant g = downloads.get(token == null ? "" : token);
        if (g == null || g.expires < clock.millis()) {
            return Optional.empty();
        }
        return byId(g.id);
    }

    synchronized Optional<Map.Entry<Item, Path>> byId(String id) {
        return items.stream().filter(i -> i.id.equals(id)).findFirst()
                .map(i -> Map.entry(i, dir.resolve(i.id).resolve(i.name)));
    }

    synchronized boolean delete(String id) throws IOException {
        Optional<Item> it = items.stream().filter(i -> i.id.equals(id)).findFirst();
        if (it.isEmpty()) {
            return false;
        }
        Files.deleteIfExists(dir.resolve(id).resolve(it.get().name));
        Files.deleteIfExists(dir.resolve(id));
        items.remove(it.get());
        downloads.values().removeIf(g -> g.id.equals(id));
        save();
        return true;
    }

    private Item find(String id) throws Dashboard.UserError {
        return items.stream().filter(i -> i.id.equals(id)).findFirst()
                .orElseThrow(() -> new Dashboard.UserError(404, "Datei nicht in der Ablage."));
    }

    private static String token() {
        byte[] b = new byte[24];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private void load() throws IOException {
        if (!Files.exists(index)) {
            return;
        }
        try {
            if (Json.parse(Files.readString(index, StandardCharsets.UTF_8), 6) instanceof Json.Arr arr) {
                for (Json.Value v : arr.items()) {
                    Map<?, ?> m = (Map<?, ?>) KiLink.plain(v);
                    items.add(new Item((String) m.get("id"), (String) m.get("projekt"), (String) m.get("name"),
                            (String) m.get("version"), (Long) m.get("bytes"), (String) m.get("sha256"),
                            (Long) m.get("zeit_ms"), (String) m.get("notiz")));
                }
            }
        } catch (Json.JsonException | ClassCastException e) {
            throw new IOException("ablage.json kaputt – prüfen statt überschreiben: " + index, e);
        }
    }

    private void save() throws IOException {
        List<Object> list = new ArrayList<>();
        for (Item i : items) {
            list.add(i.map());
        }
        Path tmp = dir.resolve("ablage.json.neu");
        Files.writeString(tmp, Json.write(list), StandardCharsets.UTF_8);
        Files.move(tmp, index, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
