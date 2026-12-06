package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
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
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * Dauerhafte Zugangszeichen: gemerkte Geräte (einfacher Login im Heimnetz) und MCP-Zugänge.
 *
 * Gespeichert wird nur der SHA-256 des Zeichens (ASVS V2.10.1-artig: ein gestohlenes Backup der Datei ist kein
 * Zugang). Zeichen haben 32 Zufallsbytes, deshalb reicht ein schneller Hash ohne Salz – Raten ist aussichtslos.
 * Gerätezeichen werden bei jeder Nutzung ersetzt (Rotation): Wer ein altes Cookie kopiert hat, kommt nach der
 * nächsten Anmeldung des echten Geräts nicht mehr hinein, und der Versuch beendet beide (Wiederverwendung erkannt,
 * nach OWASP Session Management, „refresh token rotation“).
 *
 * Datei: hash=art|name|umfang|angelegt_ms|benutzt_ms|ablauf_ms (0600, atomar ersetzt).
 * Threads: alle Methoden synchronized. Fehler: IOException beim Speichern.
 */
final class TokenStore {

    record Token(String hash, String kind, String name, String scope, long created, long used, long expires) {
    }

    static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N} ._-]{1,40}");
    static final int MAX_PER_KIND = 20;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path file;
    private final Clock clock;
    private final Map<String, Token> byHash = new LinkedHashMap<>();
    /** Hashes rotierter Gerätezeichen der letzten 90 Tage: ein Treffer heißt „gestohlen und wiederverwendet“. */
    private final Map<String, String> rotated = new LinkedHashMap<>();

    TokenStore(Path file, Clock clock) throws IOException {
        this.file = file;
        this.clock = clock;
        load();
    }

    /** Neues Zeichen; zurück kommt der Klartext (nur dieses eine Mal). */
    synchronized String issue(String kind, String name, String scope, Duration lifetime) throws IOException {
        long now = clock.millis();
        purge(now);
        List<Token> same = byHash.values().stream().filter(t -> t.kind.equals(kind)).toList();
        if (same.size() >= MAX_PER_KIND) {
            byHash.remove(same.stream().min((a, b) -> Long.compare(a.used, b.used)).orElseThrow().hash);
        }
        String plain = random();
        String h = hash(plain);
        byHash.put(h, new Token(h, kind, name, scope, now, now, lifetime == null ? 0 : now + lifetime.toMillis()));
        save();
        return plain;
    }

    /** Gültiges Zeichen dieser Art, sonst leer. Aktualisiert „benutzt“. */
    synchronized Optional<Token> check(String kind, String plain) throws IOException {
        if (plain == null || plain.length() < 20 || plain.length() > 100) {
            return Optional.empty();
        }
        long now = clock.millis();
        purge(now);
        Token t = byHash.get(hash(plain));
        if (t == null || !t.kind.equals(kind)) {
            return Optional.empty();
        }
        Token u = new Token(t.hash, t.kind, t.name, t.scope, t.created, now, t.expires);
        byHash.put(t.hash, u);
        save();
        return Optional.of(u);
    }

    /**
     * Gerätezeichen einlösen und ersetzen. Leer = ungültig. Ein bereits rotiertes Zeichen beendet das Gerät ganz
     * (Wiederverwendung = Diebstahl).
     */
    synchronized Optional<Map.Entry<Token, String>> rotateDevice(String plain) throws IOException {
        if (plain == null || plain.length() < 20 || plain.length() > 100) {
            return Optional.empty();
        }
        long now = clock.millis();
        purge(now);
        String h = hash(plain);
        String stolenFrom = rotated.get(h);
        if (stolenFrom != null) {
            byHash.remove(stolenFrom);
            rotated.values().removeIf(v -> v.equals(stolenFrom));
            save();
            return Optional.empty();
        }
        Token t = byHash.get(h);
        if (t == null || !t.kind.equals("gerät")) {
            return Optional.empty();
        }
        String fresh = random();
        String fh = hash(fresh);
        byHash.remove(h);
        Token u = new Token(fh, t.kind, t.name, t.scope, t.created, now, t.expires);
        byHash.put(fh, u);
        rotated.put(h, fh);
        // Folgezeichen nachführen: Ein Treffer auf ein ganz altes Zeichen soll das AKTUELLE beenden.
        rotated.replaceAll((k, v) -> v.equals(h) ? fh : v);
        while (rotated.size() > 500) {
            rotated.remove(rotated.keySet().iterator().next());
        }
        save();
        return Optional.of(Map.entry(u, fresh));
    }

    synchronized List<Map<String, Object>> list(String kind) {
        purge(clock.millis());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Token t : byHash.values()) {
            if (t.kind.equals(kind)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("kennung", t.hash.substring(0, 12));
                m.put("name", t.name);
                m.put("umfang", t.scope);
                m.put("angelegt_ms", t.created);
                m.put("benutzt_ms", t.used);
                m.put("ablauf_ms", t.expires);
                out.add(m);
            }
        }
        return out;
    }

    /** Widerrufen über die angezeigte Kennung (Anfang des Hashs). */
    synchronized boolean revoke(String kind, String id) throws IOException {
        if (id == null || !id.matches("[0-9a-f]{12}")) {
            return false;
        }
        boolean removed = byHash.values().removeIf(t -> t.kind.equals(kind) && t.hash.startsWith(id));
        if (removed) {
            save();
        }
        return removed;
    }

    synchronized void revokeAll(String kind) throws IOException {
        byHash.values().removeIf(t -> t.kind.equals(kind));
        save();
    }

    private void purge(long now) {
        byHash.values().removeIf(t -> t.expires > 0 && now > t.expires);
    }

    static String hash(String plain) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(plain.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 fehlt im JDK", e);
        }
    }

    private static String random() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private void load() throws IOException {
        if (!Files.exists(file)) {
            return;
        }
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        for (String k : p.stringPropertyNames()) {
            String[] f = p.getProperty(k).split("\\|", -1);
            if (k.startsWith("rotiert.") && f.length == 1) {
                rotated.put(k.substring(8), f[0]);
            } else if (f.length == 6 && k.matches("[0-9a-f]{64}")) {
                try {
                    byHash.put(k, new Token(k, f[0], f[1], f[2], Long.parseLong(f[3]), Long.parseLong(f[4]),
                            Long.parseLong(f[5])));
                } catch (NumberFormatException e) {
                    continue; // kaputte Zeile: Zeichen gilt nicht (fail-closed)
                }
            }
        }
    }

    private void save() throws IOException {
        Properties p = new Properties();
        for (Token t : byHash.values()) {
            p.setProperty(t.hash, String.join("|", t.kind, t.name, t.scope, Long.toString(t.created),
                    Long.toString(t.used), Long.toString(t.expires)));
        }
        rotated.forEach((k, v) -> p.setProperty("rotiert." + k, v));
        Path tmp = file.resolveSibling(file.getFileName() + ".neu");
        try (var w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
            p.store(w, "Zugangszeichen des Dashboards – nur Hashes, nie Klartext");
        }
        try {
            Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException e) {
            // Windows (Tests): keine POSIX-Rechte; der Dienst läuft nur unter Linux mit UMask=0077.
            tmp.toFile().setReadable(true, true);
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
