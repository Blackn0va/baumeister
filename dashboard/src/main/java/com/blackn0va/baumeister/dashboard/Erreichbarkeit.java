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
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import javax.net.ssl.SSLSession;

/**
 * Erreichbarkeit eigener Dienste (Wunsch 2026-12-06: „was Nützliches für StreamWizard, ohne SSH“): je Ziel ein
 * einzelner GET in festem Abstand, gemessen werden Status, Antwortzeit und die Resttage des TLS-Zertifikats.
 *
 * Bewusst ab Werk LEER und nur vom Admin befüllbar: Gegen streamwizard.de wird nie ungefragt gemessen – eine
 * Testserie hat dort schon einmal die eigene IP per fail2ban gesperrt (CLAUDE.md). Deshalb auch: Abstand mindestens
 * 5 min, kein Folgen von Weiterleitungen, höchstens 20 Ziele, Kopf „User-Agent: baumeister-dashboard“ (im Access-Log
 * erkennbar).
 *
 * Threads: tick() aus dem Takt (jede Sekunde) startet fällige Prüfungen in einem eigenen Pool aus 2 Threads.
 * Fehler: werden als Ergebnis gespeichert, nie geworfen.
 */
final class Erreichbarkeit {

    static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} ._-]{0,39}");
    static final int MAX_TARGETS = 20;
    static final int MIN_MINUTES = 5;
    private static final Logger LOG = Logger.getLogger("dashboard");

    record Target(String name, String url, int minutes) {
    }

    private final Path file;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "dashboard-erreichbarkeit");
        t.setDaemon(true);
        return t;
    });
    private final List<Target> targets = new ArrayList<>();
    private final Map<String, Deque<Map<String, Object>>> results = new LinkedHashMap<>();
    private final Map<String, Long> due = new LinkedHashMap<>();
    private final Map<String, Boolean> running = new LinkedHashMap<>();

    Erreichbarkeit(Path file, Clock clock) throws IOException {
        this.file = file;
        this.clock = clock;
        load();
    }

    static URI checkUrl(String url) throws Dashboard.UserError {
        URI u;
        try {
            u = URI.create(url == null ? "" : url.strip());
        } catch (IllegalArgumentException e) {
            throw new Dashboard.UserError(400, "Keine gültige Adresse.");
        }
        if (!("https".equals(u.getScheme()) || "http".equals(u.getScheme())) || u.getHost() == null
                || u.getUserInfo() != null) {
            throw new Dashboard.UserError(400, "Nur http(s)://host/… ohne Zugangsdaten in der Adresse.");
        }
        return u;
    }

    synchronized void add(String name, String url, int minutes) throws IOException, Dashboard.UserError {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new Dashboard.UserError(400, "Name: Buchstaben, Ziffern, Leerzeichen, . _ -.");
        }
        checkUrl(url);
        if (minutes < MIN_MINUTES || minutes > 1440) {
            throw new Dashboard.UserError(400, "Abstand zwischen " + MIN_MINUTES + " und 1440 Minuten.");
        }
        targets.removeIf(t -> t.name.equals(name));
        if (targets.size() >= MAX_TARGETS) {
            throw new Dashboard.UserError(409, "Höchstens " + MAX_TARGETS + " Ziele.");
        }
        targets.add(new Target(name, url.strip(), minutes));
        due.put(name, 0L);
        save();
    }

    synchronized boolean remove(String name) throws IOException {
        boolean r = targets.removeIf(t -> t.name.equals(name));
        results.remove(name);
        due.remove(name);
        if (r) {
            save();
        }
        return r;
    }

    synchronized List<Map<String, Object>> status() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Target t : targets) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", t.name);
            m.put("url", t.url);
            m.put("minuten", t.minutes);
            Deque<Map<String, Object>> h = results.getOrDefault(t.name, new ArrayDeque<>());
            m.put("letztes", h.isEmpty() ? null : h.peekLast());
            m.put("verlauf", new ArrayList<>(h));
            out.add(m);
        }
        return out;
    }

    /** Fällige Prüfungen starten (aus dem Takt). */
    void tick() {
        List<Target> start = new ArrayList<>();
        synchronized (this) {
            long now = clock.millis();
            for (Target t : targets) {
                if (now >= due.getOrDefault(t.name, 0L) && !running.getOrDefault(t.name, false)) {
                    due.put(t.name, now + t.minutes * 60_000L);
                    running.put(t.name, true);
                    start.add(t);
                }
            }
        }
        for (Target t : start) {
            pool.submit(() -> record(t, probe(t.url)));
        }
    }

    synchronized void checkNow(String name) {
        due.put(name, 0L);
    }

    Map<String, Object> probe(String url) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("zeit_ms", clock.millis());
        long t0 = System.nanoTime();
        try {
            HttpResponse<Void> resp = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                    .header("User-Agent", "baumeister-dashboard (Erreichbarkeit)").GET().build(),
                    HttpResponse.BodyHandlers.discarding());
            r.put("status", resp.statusCode());
            r.put("ms", (System.nanoTime() - t0) / 1_000_000);
            r.put("ok", resp.statusCode() < 400);
            resp.sslSession().ifPresent(s -> r.put("tls_tage", certDays(s)));
        } catch (IOException | IllegalArgumentException e) {
            r.put("ok", false);
            r.put("fehler", e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            r.put("ok", false);
            r.put("fehler", "abgebrochen");
        }
        return r;
    }

    private long certDays(SSLSession s) {
        try {
            if (s.getPeerCertificates()[0] instanceof X509Certificate c) {
                return (c.getNotAfter().getTime() - clock.millis()) / 86_400_000L;
            }
        } catch (javax.net.ssl.SSLPeerUnverifiedException e) {
            LOG.fine("dashboard | erreichbarkeit | kein_zertifikat");
        }
        return -1;
    }

    private synchronized void record(Target t, Map<String, Object> r) {
        running.put(t.name, false);
        Deque<Map<String, Object>> h = results.computeIfAbsent(t.name, k -> new ArrayDeque<>());
        Map<String, Object> last = h.peekLast();
        h.addLast(r);
        while (h.size() > 96) {
            h.removeFirst();
        }
        if (last != null && !last.get("ok").equals(r.get("ok"))) {
            LOG.warning("dashboard | erreichbarkeit_wechsel | ziel=" + t.name + " ok=" + r.get("ok"));
        }
    }

    private void load() throws IOException {
        if (!Files.exists(file)) {
            return;
        }
        try {
            if (Json.parse(Files.readString(file, StandardCharsets.UTF_8), 4) instanceof Json.Arr arr) {
                for (Json.Value v : arr.items()) {
                    Map<?, ?> m = (Map<?, ?>) KiLink.plain(v);
                    targets.add(new Target((String) m.get("name"), (String) m.get("url"),
                            ((Long) m.get("minuten")).intValue()));
                }
            }
        } catch (Json.JsonException | ClassCastException | NullPointerException e) {
            throw new IOException("erreichbarkeit.json kaputt: " + file, e);
        }
    }

    private void save() throws IOException {
        List<Object> list = new ArrayList<>();
        for (Target t : targets) {
            list.add(Map.of("name", t.name, "url", t.url, "minuten", t.minutes));
        }
        Path tmp = file.resolveSibling(file.getFileName() + ".neu");
        Files.writeString(tmp, Json.write(list), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
