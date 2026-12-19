package com.blackn0va.baumeister.dashboard;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;

/**
 * HTTP(S)-Schicht: Anmeldung, Sitzung, CSRF, Sicherheitsköpfe, Routen. Die Fachlogik liegt in {@link Dashboard}.
 *
 * Sicherheitsentscheidungen (ASVS 4.0.3 L2, weil hinter dem Dashboard ein root-Helfer steht):
 * - Nur TLS 1.3/1.2 (V9.1.2); „tls=nein“ nur auf localhost (siehe {@link DashboardConfig}).
 * - Cookie {@code __Host-bmd}: Secure, HttpOnly, SameSite=Strict, Path=/ (V3.4.1–V3.4.5).
 * - Jede ändernde Anfrage: POST, Content-Type application/x-www-form-urlencoded, Kopf X-CSRF-Token gleich dem
 *   Zeichen der Sitzung, und – falls der Browser ihn schickt – Origin gleich der eigenen Adresse (V4.2.2, OWASP A01).
 * - CSP ohne 'unsafe-inline': Seite, Skript und Stil sind eigene Dateien (V14.4.3). Keine fremden Quellen.
 * - Antworten der API mit Cache-Control: no-store (V8.2.1).
 * - gzip (2026-12-07) nur für die festen Dateien und für GET-Antworten der API, nie für POST, Anmeldung, Sitzung und
 *   Konto: Dort stehen Geheimnisse (CSRF-Zeichen, neue MCP-Zugänge), und Kompression neben Geheimnissen öffnet
 *   BREACH (CVE-2013-3587, OWASP A02). Wer gzip auf alle Antworten ausdehnt, macht das CSRF-Zeichen erratbar.
 * - Höchstens eine Passwortprüfung zur Zeit: PBKDF2 mit 600 000 Runden kostet auf dem Celeron spürbar CPU; parallele
 *   Rateversuche sollen den Minecraft-Server nicht ausbremsen.
 *
 * Threads: HttpServer mit eigenem Pool (8). Fehler: Jede Ausnahme einer Route wird zu JSON {ok:false, fehler}; der
 * Stack-Trace landet nur im Log.
 */
final class WebServer {

    static final String COOKIE = "__Host-bmd";
    /** Formulare und MCP: 2 MiB, weil Notizen bis 1 MiB groß sein dürfen (Werkstatt). Dateien gehen gestreamt. */
    static final int MAX_BODY = 2 * 1024 * 1024;
    private static final Logger LOG = Logger.getLogger("dashboard");
    private static final String CSP = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
            + "connect-src 'self'; manifest-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'";
    // Map.ofEntries statt Map.of: Map.of endet bei 10 Paaren (2026-12-09 mit der Web-App waren es 11).
    private static final Map<String, String[]> STATIC = Map.ofEntries(
            Map.entry("/", new String[] {"/web/index.html", "text/html; charset=utf-8"}),
            Map.entry("/app.js", new String[] {"/web/app.js", "text/javascript; charset=utf-8"}),
            Map.entry("/leitstand.js", new String[] {"/web/leitstand.js", "text/javascript; charset=utf-8"}),
            Map.entry("/leistung.js", new String[] {"/web/leistung.js", "text/javascript; charset=utf-8"}),
            Map.entry("/schutz.js", new String[] {"/web/schutz.js", "text/javascript; charset=utf-8"}),
            Map.entry("/ausbau.js", new String[] {"/web/ausbau.js", "text/javascript; charset=utf-8"}),
            Map.entry("/bilanz.js", new String[] {"/web/bilanz.js", "text/javascript; charset=utf-8"}),
            Map.entry("/downloads.js", new String[] {"/web/downloads.js", "text/javascript; charset=utf-8"}),
            Map.entry("/logbuch.js", new String[] {"/web/logbuch.js", "text/javascript; charset=utf-8"}),
            Map.entry("/wartung.js", new String[] {"/web/wartung.js", "text/javascript; charset=utf-8"}),
            Map.entry("/app.css", new String[] {"/web/app.css", "text/css; charset=utf-8"}),
            Map.entry("/favicon.svg", new String[] {"/web/favicon.svg", "image/svg+xml"}),
            // Web-App fürs Handy (2026-12-09): Manifest und Icons, ohne Anmeldung abrufbar wie favicon.svg – Chrome
            // holt das Manifest ohne Cookie. Sie verraten nichts außer Name und Farben.
            Map.entry("/manifest.webmanifest", new String[] {"/web/manifest.webmanifest",
                    "application/manifest+json; charset=utf-8"}),
            Map.entry("/icon-192.png", new String[] {"/web/icon-192.png", "image/png"}),
            Map.entry("/icon-512.png", new String[] {"/web/icon-512.png", "image/png"}),
            Map.entry("/icon-maskable.png", new String[] {"/web/icon-maskable.png", "image/png"}));

    private final DashboardConfig cfg;
    private final Dashboard dash;
    private final Sessions sessions;
    private final LoginThrottle throttle;
    private final TokenStore tokens;
    private final TestCenter tests;
    private final McpEndpoint mcp;
    private final Workshop shop;
    private volatile Leitstand leitstand;
    private volatile Automatik automatik;
    /** Logbuch der Eingriffe (2026-12-16); null in Tests und altem Aufbau – dann wird nichts protokolliert. */
    private volatile Logbuch logbuch;
    private final Semaphore verifying = new Semaphore(1);
    private final Fido fido;
    private final Anmeldungen anmeldungen;
    private final Map<String, byte[]> resources = new HashMap<>();
    private final Map<String, byte[]> gzipped = new HashMap<>();
    private final Map<String, String> etags = new HashMap<>();
    /**
     * Zustand EINER Anfrage (2026-12-16): darf die Antwort komprimiert werden (siehe Kopf, BREACH), und was kommt ins
     * Logbuch. Vorher hing „darf komprimiert werden“ als Attribut am HttpExchange. Die Attribute liegen im JDK aber am
     * HttpContext und gelten damit für ALLE Anfragen (gemessen mit JDK 21: Eine Anfrage setzt, die nächste liest es).
     * Nach dem ersten GET /api/status war deshalb jede spätere Antwort ab {@link #GZIP_MIN} komprimiert – auch POST,
     * Konto und Sicherheit, genau das, was die BREACH-Regel ausschließt. Der Test sah es nicht, weil seine Antworten
     * unter 1 KiB blieben. Jede Anfrage läuft von Anfang bis Ende in einem Thread des Pools, deshalb ein ThreadLocal;
     * handle() räumt es in finally ab. Wer hier wieder ex.setAttribute benutzt, teilt den Zustand zwischen Anfragen.
     */
    private static final class Anfrage {
        boolean gzip;
        /** Gesetzt, sobald eine ändernde Route Sitzung, CSRF-Zeichen und Bestätigung hinter sich hat. */
        String route;
        Map<String, String> felder;
        String wer;
        long start;
    }

    private static final ThreadLocal<Anfrage> ANFRAGE = new ThreadLocal<>();
    /** Darunter lohnt gzip nicht (Kopf ~20 Byte, kleine JSON-Antworten werden kaum kleiner). */
    static final int GZIP_MIN = 1024;
    private HttpServer server;
    private ExecutorService pool;

    WebServer(DashboardConfig cfg, Dashboard dash, Sessions sessions, LoginThrottle throttle, TokenStore tokens)
            throws IOException {
        this(cfg, dash, sessions, throttle, tokens, null);
    }

    WebServer(DashboardConfig cfg, Dashboard dash, Sessions sessions, LoginThrottle throttle, TokenStore tokens,
            Workshop shop) throws IOException {
        this.cfg = cfg;
        this.dash = dash;
        this.sessions = sessions;
        this.throttle = throttle;
        this.tokens = tokens;
        this.tests = new TestCenter(cfg, dash, dash.helper());
        this.shop = shop;
        this.mcp = new McpEndpoint(dash, shop);
        this.mcp.tests(tests);
        Path state = cfg.accessFile().toAbsolutePath().getParent();
        this.fido = new Fido(state.resolve("fido.json"), sessions.clock(), cfg.fidoName(), this::expectedOrigin);
        this.anmeldungen = new Anmeldungen(state.resolve("anmeldungen.txt"), sessions.clock());
        for (String[] r : STATIC.values()) {
            try (InputStream in = WebServer.class.getResourceAsStream(r[0])) {
                if (in == null) {
                    throw new IOException("Ressource fehlt im JAR: " + r[0]);
                }
                byte[] b = in.readAllBytes();
                resources.put(r[0], b);
                gzipped.put(r[0], gzip(b));
                etags.put(r[0], "\"" + sha256Hex(b).substring(0, 16) + "\"");
            }
        }
    }

    void start() throws IOException, GeneralSecurityException {
        InetSocketAddress bind = new InetSocketAddress(cfg.address(), cfg.port());
        if (cfg.tls()) {
            HttpsServer https = HttpsServer.create(bind, 64);
            SSLContext ctx = sslContext(cfg.keystore(), cfg.keystorePassword());
            https.setHttpsConfigurator(new HttpsConfigurator(ctx) {
                @Override
                public void configure(HttpsParameters params) {
                    SSLParameters p = ctx.getDefaultSSLParameters();
                    p.setProtocols(new String[] {"TLSv1.3", "TLSv1.2"});
                    params.setSSLParameters(p);
                }
            });
            server = https;
        } else {
            server = HttpServer.create(bind, 64);
        }
        pool = Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "dashboard-http");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(pool);
        server.createContext("/", this::handle);
        server.start();
        LOG.info("dashboard | lauscht | adresse=" + cfg.address() + " port=" + port() + " tls=" + cfg.tls());
    }

    int port() {
        return server.getAddress().getPort();
    }

    void stop() {
        if (server != null) {
            server.stop(1);
        }
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    static SSLContext sslContext(Path keystore, char[] password) throws IOException, GeneralSecurityException {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystore)) {
            ks.load(in, password);
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, password);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    // ---------------------------------------------------------------- Anfrage

    private void handle(HttpExchange ex) throws IOException {
        ANFRAGE.set(new Anfrage());
        try (ex) {
            securityHeaders(ex.getResponseHeaders());
            // Dekodierter Pfad: Routen tragen echte Umlaute („/api/gerät“), der Browser schickt sie als %C3%A4.
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            if (path.equals("/mcp")) {
                ex.getResponseHeaders().set("Cache-Control", "no-store");
                mcp(ex, method);
                return;
            }
            if (path.startsWith("/ablage/")) {
                ex.getResponseHeaders().set("Cache-Control", "no-store");
                ablageRaw(ex, path, method);
                return;
            }
            if (path.equals("/zertifikat.pem") && cfg.tls()) {
                send(ex, 200, "application/x-pem-file", certificatePem());
                return;
            }
            if (!path.startsWith("/api/")) {
                serveStatic(ex, path, method);
                return;
            }
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            try {
                route(ex, path.substring(5), method);
                protokolliere(200, "");
            } catch (Dashboard.UserError e) {
                protokolliere(e.status, e.getMessage());
                json(ex, e.status, Map.of("ok", false, "fehler", e.getMessage()));
            } catch (IOException e) {
                // Störung nach draußen (Helfer, systemctl, Log): eigene deutsche Texte ohne Geheimnisse – die Seite
                // darf sie zeigen. 502, weil nicht das Dashboard kaputt ist, sondern das, was dahinter liegt.
                LOG.warning("dashboard | störung | pfad=" + path + " grund=" + e);
                protokolliere(502, störungText(e));
                json(ex, 502, Map.of("ok", false, "fehler", störungText(e)));
            } catch (RuntimeException e) {
                // Anfragegrenze: alles abfangen, Text ohne Interna an die Seite, Einzelheiten ins Log.
                LOG.log(Level.WARNING, "dashboard | anfrage_fehler | pfad=" + path + " grund=" + e, e);
                protokolliere(500, "Interner Fehler: " + e.getClass().getSimpleName());
                json(ex, 500, Map.of("ok", false, "fehler", "Interner Fehler: " + e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : " – " + e.getMessage())));
            }
        } finally {
            ANFRAGE.remove();
        }
    }

    /**
     * Eingriff ins Logbuch, mit Ergebnis (2026-12-16). Nur wenn route() die Anfrage als ändernde Aktion vorgemerkt hat
     * – also nach Sitzung, CSRF-Zeichen und Bestätigung; was vorher scheitert, ist kein Eingriff. Einmal je Anfrage.
     * Grenze: Bricht die Verbindung erst beim Senden der Antwort ab, steht eine gelungene Aktion als Störung da.
     */
    private void protokolliere(int status, String meldung) {
        Anfrage a = ANFRAGE.get();
        Logbuch l = logbuch;
        if (a == null || a.route == null || l == null) {
            return;
        }
        l.web(a.route, a.felder, a.wer, status, meldung, (System.nanoTime() - a.start) / 1_000_000);
        a.route = null;
    }

    private void serveStatic(HttpExchange ex, String path, String method) throws IOException {
        String[] r = STATIC.get(path);
        if (r == null || !(method.equals("GET") || method.equals("HEAD"))) {
            send(ex, 404, "text/plain; charset=utf-8", "Nicht gefunden".getBytes(StandardCharsets.UTF_8));
            return;
        }
        // no-cache + ETag: Der Browser fragt jedes Mal nach, bekommt aber 304 ohne Inhalt, solange das JAR dasselbe ist
        // – nach einem Deploy sofort die neue Fassung, ohne „Strg+F5“.
        String etag = etags.get(r[0]);
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("ETag", etag);
        ex.getResponseHeaders().set("Vary", "Accept-Encoding");
        if (etagMatches(ex.getRequestHeaders().getFirst("If-None-Match"), etag)) {
            ex.sendResponseHeaders(304, -1);
            return;
        }
        if (acceptsGzip(ex)) {
            ex.getResponseHeaders().set("Content-Encoding", "gzip");
            sendRaw(ex, 200, r[1], gzipped.get(r[0]));
            return;
        }
        sendRaw(ex, 200, r[1], resources.get(r[0]));
    }

    private void route(HttpExchange ex, String route, String method) throws IOException, Dashboard.UserError {
        String address = ex.getRemoteAddress().getAddress().getHostAddress();
        if (route.equals("anmelden")) {
            requirePost(ex, method);
            login(ex, address);
            return;
        }
        if (route.equals("gerät")) {
            requirePost(ex, method);
            deviceLogin(ex, address);
            return;
        }
        if (route.equals("fido/anmelden-start") || route.equals("fido/anmelden")) {
            requirePost(ex, method);
            fidoLogin(ex, route, address);
            return;
        }
        Optional<Sessions.Session> s = session(ex);
        if (route.equals("sitzung")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ok", true);
            m.put("angemeldet", s.isPresent());
            s.ifPresent(x -> m.put("csrf", x.csrf));
            // Für die Anmeldeseite: gibt es Schlüssel, ist das Passwort gesperrt, unter welchem Namen geht WebAuthn.
            m.put("schlüssel", fido.available() && fido.hasKeys());
            m.put("nur_schlüssel", fido.keyOnly());
            m.put("fido_name", fido.rpId());
            json(ex, 200, m);
            return;
        }
        if (s.isEmpty()) {
            throw new Dashboard.UserError(401, "Nicht angemeldet.");
        }
        Sessions.Session session = s.get();
        String by = address;
        Map<String, String> q = query(ex.getRequestURI().getRawQuery());
        if (method.equals("GET")) {
            if (compressible(method, route)) {
                ANFRAGE.get().gzip = true;
            }
            switch (route) {
                case "status" -> json(ex, 200, ok(dash.overview()));
                case "log" -> json(ex, 200, ok(dash.log(longOf(q.get("ab"), -1))));
                case "journal" -> json(ex, 200, ok(dash.journal(q.get("dienst"), (int) longOf(q.get("zeilen"), 200))));
                case "sicherungen" -> json(ex, 200, ok(dash.backups()));
                case "plugin/einstellungen" -> json(ex, 200, ok(dash.plugin().settings()));
                case "automatik" -> json(ex, 200, ok(auto().settings()));
                case "automatik/verlauf" -> json(ex, 200, ok(auto().verlauf((int) bounded(q.getOrDefault("anzahl",
                        "100"), 1, Alarmverlauf.MAX, "anzahl"))));
                case "plugins" -> json(ex, 200, ok(Map.of("plugins", dash.plugins().list())));
                case "bericht" -> json(ex, 200, ok(Map.of("text", ls().bericht(java.time.LocalDate.now()))));
                case "mcp/werkzeuge" -> {
                    List<Object> list = new java.util.ArrayList<>();
                    for (McpEndpoint.Tool t : mcp.tools()) {
                        list.add(Map.of("name", t.name(), "titel", t.title(), "stufe", McpEndpoint.SCOPES.get(t.level()),
                                "art", String.valueOf(t.kind())));
                    }
                    json(ex, 200, ok(Map.of("werkzeuge", list)));
                }
                // Aufrufprotokoll (2026-12-16): was Claude über MCP getan hat, ohne Argumente (McpProtokoll).
                case "mcp/protokoll" -> json(ex, 200, ok(Map.of("aufrufe", mcp.protokoll().letzte(100, null),
                        "statistik", mcp.protokoll().statistik())));
                case "konto" -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("geräte", tokens.list("gerät"));
                    m.put("mcp", tokens.list("mcp"));
                    m.put("sitzungen", sessions.size());
                    json(ex, 200, ok(m));
                }
                case "test/sicherheit" -> json(ex, 200, ok(Map.of("prüfungen", tests.security())));
                case "werkstatt/notizen" -> json(ex, 200, ok(Map.of("notizen", shop().werkstatt().noteList())));
                case "werkstatt/notiz" -> json(ex, 200, ok(Map.of("text",
                        shop().werkstatt().readNote(q.get("projekt"), q.get("name")))));
                case "werkstatt/suche" -> json(ex, 200, ok(Map.of("treffer", shop().werkstatt().search(q.get("q"),
                        q.get("projekt")))));
                case "werkstatt/aufgaben" -> json(ex, 200, ok(Map.of("aufgaben",
                        shop().werkstatt().tasks(q.get("projekt")))));
                case "ablage" -> json(ex, 200, ok(Map.of("dateien", shop().ablage().list(), "belegung",
                        shop().ablage().usage())));
                case "erreichbarkeit" -> json(ex, 200, ok(Map.of("ziele", shop().erreichbarkeit().status())));
                case "karte/welten" -> json(ex, 200, ok(Map.of("welten", ls().karte.worlds())));
                case "karte/regionen" -> {
                    List<Object> r = new java.util.ArrayList<>();
                    for (int[] xz : ls().karte.regions(q.get("welt"))) {
                        r.add(List.of(xz[0], xz[1]));
                    }
                    json(ex, 200, ok(Map.of("regionen", r)));
                }
                case "karte/region" -> {
                    // Regionskoordinaten: Weltrand 30 Mio. Blöcke / 512 – mehr gibt es nicht, also 400 statt Suche.
                    int rx = (int) bounded(q.get("x"), -60_000, 60_000, "Regionskoordinate x");
                    int rz = (int) bounded(q.get("z"), -60_000, 60_000, "Regionskoordinate z");
                    String tag = ls().karte.regionTag(q.get("welt"), rx, rz);
                    // ETag + max-age (2026-12-13): nach 60 s fragt der Browser nach und bekommt 304 ohne Inhalt,
                    // solange das Plugin die Region nicht neu geschrieben hat – kein Entpacken und Schattieren.
                    ex.getResponseHeaders().set("Cache-Control", "private, max-age=60");
                    ex.getResponseHeaders().set("ETag", tag);
                    if (etagMatches(ex.getRequestHeaders().getFirst("If-None-Match"), tag)) {
                        ex.sendResponseHeaders(304, -1);
                        return;
                    }
                    send(ex, 200, "application/octet-stream", ls().karte.regionImage(q.get("welt"), rx, rz));
                }
                case "karte/gesamt" -> {
                    ex.getResponseHeaders().set("Cache-Control", "private, no-cache");
                    send(ex, 200, "application/octet-stream", ls().karte.overview(q.get("welt")));
                }
                case "karte/spieler" -> json(ex, 200, ok(Map.of("spieler", ls().positions())));
                case "karte/spur" -> json(ex, 200, ok(ls().spuren.query(q.get("name"), System.currentTimeMillis(),
                        Math.max(1, Math.min(24, longOf(q.get("stunden"), 2))) * 3_600_000L)));
                case "spielerbuch" -> json(ex, 200, ok(Map.of("spieler", ls().buch.all(), "online",
                        dash.minecraftNow().getOrDefault("spieler", List.of()))));
                case "spielerbuch/profil" -> {
                    Map<String, Object> p = new LinkedHashMap<>(ls().buch.detail(q.get("uuid")));
                    Map<String, Object> w = ls().spielerWoche(q.get("uuid"));
                    if (w != null) {
                        p.put("woche", w);
                    }
                    json(ex, 200, ok(p));
                }
                case "spielerbuch/vergleich" -> json(ex, 200, ok(ls().buch.vergleiche(q.get("a"), q.get("b"))));
                case "spielerbuch/ranglisten" -> {
                    // Ranglisten (2026-12-13): „für immer“ aus dem Buch, „diese Woche“ aus den Tagesständen.
                    List<Map<String, Object>> alle = ls().buch.all();
                    Map<String, Object> w = ls().woche(alle);
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("gesamt", Spielerbuch.ranglisten(alle, 5));
                    m.put("woche", w != null && Boolean.TRUE.equals(w.get("vorhanden"))
                            ? Wochenbilanz.wochenRanglisten(w, 5) : Map.of());
                    m.put("woche_seit", w == null ? "" : w.getOrDefault("seit", ""));
                    json(ex, 200, ok(m));
                }
                case "ereignisse" -> json(ex, 200, ok(Map.of("ereignisse", ls().ereignisse.since(longOf(q.get("ab"),
                        0), 200), "letzte", ls().ereignisse.lastId())));
                case "metriken" -> json(ex, 200, ok(Map.of("punkte", ls().metriken.query(System.currentTimeMillis(),
                        (int) Math.max(10, Math.min(Metriken.KEEP, longOf(q.get("minuten"), 60)))))));
                case "test/datenbanken" -> json(ex, 200, ok(Map.of("datenbanken", tests.databases())));
                case "knoten" -> json(ex, 200, ok(dash.plugin().nodes()));
                case "mods" -> json(ex, 200, ok(dash.plugin().mods()));
                case "ki" -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("claude", dash.ki().claudeStatus());
                    m.put("knoten", dash.plugin().nodes().get("summe"));
                    json(ex, 200, ok(m));
                }
                case "pakete" -> json(ex, 200, ok(dash.packages(false)));
                case "sicherheit" -> json(ex, 200, ok(security(session)));
                case "speicher" -> json(ex, 200, ok(dash.speicher().scan("ja".equals(q.get("neu")))));
                case "eigenschaften" -> json(ex, 200, ok(dash.eigenschaften().read()));
                case "fehlerbild/abstürze" -> json(ex, 200, ok(Map.of("berichte", dash.fehlerbild().reports())));
                case "fehlerbild/absturz" -> json(ex, 200, ok(Map.of("text", dash.fehlerbild().report(q.get("name")))));
                case "fehlerbild/log" -> json(ex, 200, ok(dash.fehlerbild().patterns((int) longOf(q.get("tage"), 1),
                        java.time.LocalDate.now())));
                case "baumeister" -> json(ex, 200, ok(dash.baumeister().status()));
                case "leistung" -> {
                    Map<String, Object> m = new LinkedHashMap<>(dash.leistung().status());
                    m.put("warteschlange", dash.pregenQueue().view());
                    json(ex, 200, ok(m));
                }
                // Vorab-Feld in der Stadtwelt (2026-12-19): woran die gewählte Fläche anschließt – nur lesend.
                case "leistung/stadt-anschluss" -> json(ex, 200, ok(StadtAnschluss.vorschau(städte(),
                        bounded(q.get("x"), -29_000_000, 29_000_000, "x"), bounded(q.get("z"), -29_000_000, 29_000_000,
                        "z"), bounded(q.get("radius"), 30, 5_000, "Radius"))));
                case "schutz" -> json(ex, 200, ok(schutz()));
                case "ausbau" -> json(ex, 200, ok(dash.ki().ausbau()));
                case "ausbau/fassung" -> json(ex, 200, ok(dash.fassung()));
                case "ausbau/plugin-fassung" -> json(ex, 200, ok(dash.pluginFassung()));
                case "downloads" -> json(ex, 200, ok(dash.downloads().overview()));
                case "downloads/datei" -> downloadFile(ex, q.get("id"), q.get("name"), by);
                case "welt/regeln" -> json(ex, 200, ok(Map.of("regeln", dash.welt().rules())));
                case "aussen" -> json(ex, 200, ok(dash.aussen().status("ja".equals(q.get("neu")))));
                case "heute" -> json(ex, 200, ok(today()));
                case "karte/heatmap" -> json(ex, 200, ok(ls().spuren.heat(q.getOrDefault("welt", ""),
                        System.currentTimeMillis(), Math.max(1, Math.min(24, longOf(q.get("stunden"), 24)))
                        * 3_600_000L, 16)));
                case "aktivität" -> json(ex, 200, ok(ls().metriken.heatmap(java.time.ZoneId.systemDefault())));
                case "wochenbilanz" -> json(ex, 200, ok(ls().wochenbilanz()));
                // Logbuch (2026-12-16): wer hat wann was getan. Prüfen rechnet die Kette von der Platte nach.
                case "logbuch" -> json(ex, 200, ok(lb().liste((int) bounded(q.getOrDefault("anzahl", "200"), 1, 500,
                        "anzahl"), q.get("suche"), q.get("weg"), "ja".equals(q.get("auffällig")))));
                case "logbuch/prüfen" -> json(ex, 200, ok(Map.of("kette", lb().prüfen())));
                case "wartung" -> json(ex, 200, ok(dash.wartung().status()));
                default -> throw new Dashboard.UserError(404, "Unbekannte Route.");
            }
            return;
        }
        requirePost(ex, method);
        requireCsrf(ex, session);
        Map<String, String> f = form(ex);
        if (needsConfirmation(route, f) && !session.confirmed(sessions.clock().instant())) {
            // 428: Die Seite fragt Passwort oder Schlüssel ab (POST bestätigen) und wiederholt die Anfrage.
            throw new Dashboard.UserError(428, "Bitte bestätigen (Passwort oder Sicherheitsschlüssel) – heikle Aktion.");
        }
        Leitstand l = leitstand;
        if (l != null && !route.equals("abmelden") && !route.equals("ki/schlüssel")) {
            // Aktionen im Dashboard als Ereignis (ohne Feldinhalte: dort können Passwörter, Notizen, Schlüssel stehen).
            l.ereignisse.add("aktion", "Dashboard: " + route + " (" + address + ")", "aktion");
        }
        // Ab hier ist es ein Eingriff: handle() schreibt ihn mit dem Ergebnis ins Logbuch (protokolliere).
        Anfrage anfrage = ANFRAGE.get();
        anfrage.route = route;
        anfrage.felder = f;
        anfrage.wer = address + " (" + session.method + ")";
        anfrage.start = System.nanoTime();
        switch (route) {
            case "konto/gerät-entfernen" -> json(ex, 200, Map.of("ok", true, "entfernt",
                    tokens.revoke("gerät", f.get("kennung"))));
            case "konto/mcp-neu" -> {
                String name = f.getOrDefault("name", "").strip();
                String scope = f.getOrDefault("umfang", "");
                if (!TokenStore.NAME.matcher(name).matches() || !McpEndpoint.SCOPES.contains(scope)) {
                    throw new Dashboard.UserError(400, "Name (1–40 Zeichen) und Umfang lesen, verwalten oder voll.");
                }
                String plain = tokens.issue("mcp", name, scope, null);
                LOG.info("dashboard | mcp_zugang_neu | von=" + address + " name=" + name + " umfang=" + scope);
                json(ex, 200, Map.of("ok", true, "zeichen", plain));
            }
            case "werkstatt/notiz" -> json(ex, 200, ok(shop().werkstatt().writeNote(f.get("projekt"), f.get("name"),
                    f.get("text"), "ja".equals(f.get("anhängen")))));
            case "werkstatt/notiz-löschen" -> json(ex, 200, Map.of("ok", true, "gelöscht",
                    shop().werkstatt().deleteNote(f.get("projekt"), f.get("name"))));
            case "werkstatt/aufgabe" -> json(ex, 200, ok(shop().werkstatt().addTask(f.get("projekt"), f.get("titel"),
                    f.get("text"), f.get("prio"), f.get("fällig"))));
            case "werkstatt/aufgabe-ändern" -> json(ex, 200, ok(shop().werkstatt().updateTask(
                    Werkstatt.id(f.get("id")).orElse(-1L), f.get("status"), f.get("titel"), f.get("text"),
                    f.get("prio"), f.get("fällig"))));
            case "werkstatt/aufgabe-löschen" -> json(ex, 200, Map.of("ok", true, "gelöscht",
                    shop().werkstatt().deleteTask(Werkstatt.id(f.get("id")).orElse(-1L))));
            case "ablage/vorbereiten" -> {
                String token = shop().ablage().prepare(f.get("projekt"), f.get("name"), f.get("version"),
                        f.get("notiz"));
                json(ex, 200, Map.of("ok", true, "url", "/ablage/hochladen/" + token));
            }
            case "ablage/link" -> json(ex, 200, Map.of("ok", true, "url",
                    "/ablage/datei/" + shop().ablage().downloadToken(f.get("id"))));
            case "ablage/löschen" -> json(ex, 200, Map.of("ok", true, "gelöscht", shop().ablage().delete(f.get("id"))));
            case "erreichbarkeit" -> {
                int minutes = (int) longOf(f.get("minuten"), 15);
                shop().erreichbarkeit().add(f.get("name"), f.get("url"), minutes);
                LOG.info("dashboard | erreichbarkeit_ziel | von=" + address + " name=" + f.get("name"));
                json(ex, 200, Map.of("ok", true));
            }
            case "erreichbarkeit/löschen" -> json(ex, 200, Map.of("ok", true, "gelöscht",
                    shop().erreichbarkeit().remove(f.get("name"))));
            case "erreichbarkeit/jetzt" -> {
                shop().erreichbarkeit().checkNow(f.getOrDefault("name", ""));
                json(ex, 200, Map.of("ok", true));
            }
            case "automatik" -> {
                auto().update(f);
                json(ex, 200, ok(auto().settings()));
            }
            case "plugins/einspielen" -> {
                var hit = shop().ablage().byId(f.getOrDefault("id", ""))
                        .orElseThrow(() -> new Dashboard.UserError(404, "Datei nicht in der Ablage."));
                json(ex, 200, Map.of("ok", true, "antwort", dash.plugins().deploy(hit.getValue(), hit.getKey().name(),
                        (int) longOf(f.get("vorlauf"), -1), address)));
            }
            case "plugins/zurück" -> json(ex, 200, Map.of("ok", true, "antwort", dash.plugins().rollback(
                    f.get("datei"), (int) longOf(f.get("vorlauf"), -1), address)));
            case "automatik/zeitplan" -> json(ex, 200, ok(Map.of("eintrag", auto().zeitplanSetzen(f))));
            case "automatik/zeitplan-entfernen" -> json(ex, 200, Map.of("ok", true, "entfernt",
                    auto().zeitplanEntfernen(f.getOrDefault("nr", ""))));
            case "automatik/zeitplan-jetzt" -> json(ex, 200, Map.of("ok", true, "antwort",
                    auto().zeitplanJetzt(f.getOrDefault("nr", ""))));
            case "automatik/test" -> {
                Map<String, Object> z = auto().testeWebhook();
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("ok", true);
                m.put("zustellung", z);
                m.put("antwort", Boolean.TRUE.equals(z.get("ok")) ? "Zugestellt (HTTP " + z.get("status") + ", "
                        + z.get("dauer_ms") + " ms)." : z.get("fehler") instanceof String grund && !grund.isEmpty()
                        ? "Nicht zugestellt: " + grund : "Nicht zugestellt: Der Dienst antwortete mit HTTP " + z.get("status")
                        + " – Adresse prüfen.");
                json(ex, 200, m);
            }
            case "bericht" -> {
                java.time.LocalDate tag = java.time.LocalDate.now();
                Map<String, Object> r = shop().werkstatt().writeNote("dev01", "Bericht " + tag, ls().bericht(tag),
                        false);
                json(ex, 200, ok(r));
            }
            case "wochenbilanz/notiz" -> {
                Map<String, Object> w = ls().wochenbilanz();
                json(ex, 200, ok(shop().werkstatt().writeNote("dev01", "Wochenbilanz " + w.get("bis"),
                        Wochenbilanz.markdown(w, java.time.ZoneId.systemDefault()), false)));
            }
            case "bestätigen" -> confirmWithPassword(ex, session, f, address);
            case "fido/bestätigen-start" -> json(ex, 200, ok(Map.of("optionen", fido.startAssertion("bestätigen",
                    session.id))));
            case "fido/bestätigen" -> {
                fido.finishAssertion("bestätigen", session.id, f.get("id"), f.get("clientData"), f.get("authData"),
                        f.get("signatur"));
                session.confirm(sessions.clock().instant().plus(Sessions.CONFIRM));
                anmeldungen.add(address, "bestätigung-schlüssel", true, "");
                json(ex, 200, ok(Map.of("bestätigt_bis_ms", session.confirmedUntil().toEpochMilli())));
            }
            case "fido/registrieren-start" -> json(ex, 200, ok(Map.of("optionen", fido.startRegistration(session.id))));
            case "fido/registrieren" -> {
                Map<String, Object> k = fido.finishRegistration(session.id, f.get("name"), f.get("id"),
                        f.get("clientData"), f.get("attestation"), f.getOrDefault("wege", ""));
                anmeldungen.add(address, "schlüssel-registriert", true, String.valueOf(k.get("name")));
                json(ex, 200, ok(Map.of("schlüssel", k)));
            }
            case "fido/entfernen" -> {
                boolean r = fido.remove(f.getOrDefault("id", ""));
                if (r) {
                    anmeldungen.add(address, "schlüssel-entfernt", true, "");
                }
                json(ex, 200, Map.of("ok", true, "entfernt", r));
            }
            case "fido/nur-schlüssel" -> {
                fido.setKeyOnly("ja".equals(f.get("an")));
                if ("ja".equals(f.get("an"))) {
                    // Gemerkte Geräte stammen evtl. aus einer Passwort-Anmeldung – mit „nur Schlüssel“ gelten sie
                    // nicht weiter, sonst bliebe das Passwort über ein altes Gerätezeichen wirksam.
                    tokens.revokeAll("gerät");
                }
                anmeldungen.add(address, "nur-schlüssel-" + ("ja".equals(f.get("an")) ? "an" : "aus"), true, "");
                json(ex, 200, ok(security(session)));
            }
            case "sitzungen/beenden" -> json(ex, 200, Map.of("ok", true, "beendet",
                    sessions.removeShort(f.get("kennung"), session)));
            case "konto/mcp-entfernen" -> json(ex, 200, Map.of("ok", true, "entfernt",
                    tokens.revoke("mcp", f.get("kennung"))));
            case "abmelden" -> {
                sessions.remove(session.id);
                ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=; Path=/; Max-Age=0; Secure; HttpOnly; "
                        + "SameSite=Strict");
                LOG.info("dashboard | abmeldung | adresse=" + address);
                json(ex, 200, Map.of("ok", true));
            }
            case "passwort" -> changePassword(ex, session, f, address);
            case "konsole" -> json(ex, 200, Map.of("ok", true, "antwort", dash.console(f.get("befehl"), by)));
            case "spieler" -> json(ex, 200, Map.of("ok", true, "antwort",
                    dash.playerAction(f.get("aktion"), f.get("name"), by)));
            case "nachricht" -> json(ex, 200, Map.of("ok", true, "antwort", dash.broadcast(f.get("text"), by)));
            // Wartungsmodus des Plugins (2026-12-16). Bewusst ohne frische Bestätigung, wie Kick und Stopp: Er wirkt
            // sofort, ist mit einem Klick zurückgenommen und steht im Logbuch.
            case "wartung" -> json(ex, 200, Map.of("ok", true, "antwort", dash.wartung().set(f.get("aktion"),
                    f.get("grund"), f.get("name"), by)));
            case "plan" -> json(ex, 200, ok(Map.of("plan", dash.plan(f.getOrDefault("ziel", ""),
                    f.getOrDefault("aktion", ""), (int) longOf(f.get("vorlauf"), -1), by))));
            case "plan/abbrechen" -> json(ex, 200, Map.of("ok", true, "abgebrochen", dash.planner().cancel(by)));
            case "dienst" -> json(ex, 200, Map.of("ok", true, "antwort",
                    dash.serviceAction(f.get("dienst"), f.get("aktion"), by)));
            case "sicherung" -> json(ex, 200, Map.of("ok", true, "antwort", dash.startBackup(by)));
            case "plugin/einstellungen" -> {
                Map<String, String> changes = new java.util.TreeMap<>();
                f.forEach((k, v) -> {
                    if (k.startsWith("w.")) {
                        changes.put(k.substring(2), v);
                    }
                });
                json(ex, 200, ok(dash.plugin().saveSettings(f.get("stand"), changes, by)));
            }
            case "eigenschaften" -> {
                Map<String, String> changes = new java.util.TreeMap<>();
                f.forEach((k, v) -> {
                    if (k.startsWith("w.")) {
                        changes.put(k.substring(2), v);
                    }
                });
                json(ex, 200, ok(dash.eigenschaften().save(f.get("stand"), changes, by)));
            }
            case "fehlerbild/quittieren" -> json(ex, 200, Map.of("ok", true, "geändert", dash.fehlerbild().ack(
                    f.get("schlüssel"), f.get("muster"), !"nein".equals(f.get("an")), java.time.LocalDateTime.now())));
            case "welt/zeit" -> json(ex, 200, Map.of("ok", true, "antwort", dash.welt().time(f.get("zeit"), by)));
            case "welt/wetter" -> json(ex, 200, Map.of("ok", true, "antwort", dash.welt().weather(f.get("wetter"),
                    by)));
            case "welt/regel" -> json(ex, 200, Map.of("ok", true, "antwort", dash.welt().setRule(f.get("regel"),
                    f.get("wert"), by)));
            case "baumeister/vera" -> json(ex, 200, Map.of("ok", true, "antwort", dash.baumeister().vera(
                    f.get("spieler"), f.get("aktion"), f.get("text"), f.get("welt"), f.get("x"), f.get("y"), f.get("z"),
                    by)));
            case "baumeister/bauen" -> json(ex, 200, Map.of("ok", true, "antwort", dash.baumeister().build(
                    f.get("spieler"), f.get("welt"), f.get("x"), f.get("y"), f.get("z"), f.get("richtung"),
                    f.get("auftrag"), by)));
            case "ausbau/start" -> json(ex, 200, ok(dash.ki().ausbauStart(f.get("wunsch"), f.get("obergrenze"),
                    f.get("modell"), f.get("aufwand"), by)));
            case "ausbau/zeichen" -> json(ex, 200, Map.of("ok", true, "antwort", dash.setGitHubToken(f.get("zeichen"),
                    by)));
            case "ausbau/einspielen" -> json(ex, 200, Map.of("ok", true, "antwort", dash.deployFromGitHub(
                    longOf(f.get("artefakt"), -1), by)));
            case "ausbau/zurück" -> json(ex, 200, Map.of("ok", true, "antwort", dash.rollbackDashboard(by)));
            case "ausbau/plugin-einspielen" -> json(ex, 200, Map.of("ok", true, "antwort",
                    dash.deployPluginFromGitHub(longOf(f.get("artefakt"), -1), (int) longOf(f.get("vorlauf"), -1), by)));
            case "ausbau/stopp" -> json(ex, 200, ok(dash.ki().ausbauStop(f.get("id"), by)));
            case "downloads/start" -> json(ex, 200, ok(dash.downloads().start(f.get("url"), f.getOrDefault("art",
                    "beste"), (int) longOf(f.get("minuten"), 120), "1".equals(f.get("untertitel")),
                    "1".equals(f.get("live")), by)));
            case "downloads/aufräumen" -> json(ex, 200, ok(dash.downloads().cleanUp(0, by)));
            case "downloads/aufbewahren" -> json(ex, 200, Map.of("ok", true, "antwort", dash.downloads().setKeepDays(
                    (int) longOf(f.get("tage"), -1), by)));
            case "downloads/stopp" -> json(ex, 200, Map.of("ok", true, "antwort", dash.downloads().stop(f.get("id"),
                    by)));
            case "downloads/löschen" -> json(ex, 200, Map.of("ok", true, "antwort", dash.downloads().delete(
                    f.get("id"), by)));
            case "downloads/werkzeug" -> json(ex, 200, Map.of("ok", true, "antwort", dash.downloads().updateTool(by)));
            case "ausbau/mergen" -> json(ex, 200, ok(dash.ki().ausbauMergen(f.get("id"), by)));
            case "schutz/auswerten" -> json(ex, 200, Map.of("ok", true, "antwort", dash.schutz().evaluate(
                    f.get("stunden"), by)));
            case "schutz/zurücksetzen" -> json(ex, 200, Map.of("ok", true, "antwort", dash.schutz().revert(
                    f.get("aktion"), f.get("spieler"), f.get("stunden"), by)));
            case "leistung/vorgenerieren" -> json(ex, 200, Map.of("ok", true, "antwort", dash.leistung().pregen(
                    f.get("aktion"), f.get("welt"), f.get("radius"), f.get("x"), f.get("z"),
                    "ja".equals(f.get("mitspielern")), by)));
            case "leistung/stadt" -> json(ex, 200, Map.of("ok", true, "antwort", dash.leistung().city(f.get("x"),
                    f.get("z"), f.get("radius"), f.get("ort"), städte(), by)));
            case "leistung/warteschlange" -> json(ex, 200, Map.of("ok", true, "antwort", switch (f.getOrDefault("aktion",
                    "")) {
                case "hinzu" -> dash.pregenQueue().add(f.get("welt"), f.get("radius"), f.get("x"), f.get("z"),
                        "ja".equals(f.get("mitspielern")), by);
                case "entfernen" -> dash.pregenQueue().remove(f.get("id"), by);
                case "leeren" -> dash.pregenQueue().clear(by);
                case "anhalten" -> dash.pregenQueue().pause(true, by);
                case "fortsetzen" -> dash.pregenQueue().pause(false, by);
                default -> throw new Dashboard.UserError(400, "Unbekannte Aktion.");
            }));
            case "leistung/gegenstände" -> json(ex, 200, Map.of("ok", true, "antwort", dash.leistung().clearItems(
                    f.get("welt"), f.get("cx"), f.get("cz"), by)));
            case "speicher/aufräumen" -> json(ex, 200, Map.of("ok", true, "antwort", dash.speicher().cleanup(
                    f.getOrDefault("art", ""), (int) longOf(f.get("tage"), -1), by)));
            case "plugin/aktion" -> json(ex, 200, Map.of("ok", true, "antwort",
                    dash.plugin().quick(f.get("aktion"), by)));
            case "knoten" -> json(ex, 200, Map.of("ok", true, "antwort",
                    dash.plugin().nodeAction(f.get("aktion"), f.get("name"), by)));
            case "ki/frage" -> {
                List<KiLink.Turn> turns = KiLink.parseTurns(f.get("verlauf"));
                Map<String, Object> r = "knoten".equals(f.get("ziel")) ? dash.ki().askNodes(turns, by)
                        : dash.ki().askClaude(f.get("modell"), f.get("aufwand"), turns, by);
                json(ex, 200, ok(r));
            }
            case "ki/schlüssel" -> json(ex, 200, Map.of("ok", true, "antwort",
                    dash.setClaudeKey(f.get("schlüssel"), by)));
            case "mods/link" -> json(ex, 200, Map.of("ok", true, "antwort",
                    dash.plugin().modLink(f.get("name"), by)));
            case "pakete" -> {
                String action = f.getOrDefault("aktion", "");
                if (action.equals("neu-lesen")) {
                    json(ex, 200, ok(dash.packages(true)));
                } else {
                    json(ex, 200, Map.of("ok", true, "antwort", dash.packageAction(action, by)));
                }
            }
            default -> throw new Dashboard.UserError(404, "Unbekannte Route.");
        }
    }

    private void login(HttpExchange ex, String address) throws IOException, Dashboard.UserError {
        Optional<Duration> wait = throttle.blocked(address);
        if (wait.isPresent()) {
            ex.getResponseHeaders().set("Retry-After", Long.toString(wait.get().toSeconds() + 1));
            throw new Dashboard.UserError(429, "Zu viele Fehlversuche – bitte " + (wait.get().toSeconds() + 1)
                    + " s warten.");
        }
        requireSameOrigin(ex);
        Map<String, String> f = form(ex);
        if (fido.keyOnly()) {
            anmeldungen.add(address, "passwort", false, "nur Schlüssel erlaubt");
            throw new Dashboard.UserError(403, "Anmeldung nur mit Sicherheitsschlüssel (YubiKey).");
        }
        char[] password = f.getOrDefault("passwort", "").toCharArray();
        boolean ok;
        try {
            if (!verifying.tryAcquire(5, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new Dashboard.UserError(503, "Gerade läuft eine andere Anmeldung – gleich noch einmal.");
            }
            try {
                ok = Passwords.verify(password, readAccess());
            } finally {
                verifying.release();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Dashboard.UserError(503, "Abgebrochen.");
        } finally {
            Passwords.wipe(password);
        }
        if (!ok) {
            loginFailed(address, "passwort", "Passwort falsch");
            throw new Dashboard.UserError(401, "Passwort falsch.");
        }
        startSession(ex, address, "passwort", "ja".equals(f.get("merken")));
    }

    /** Gemeinsamer Abschluss für Passwort und Schlüssel: Gerät merken (auf Wunsch), Sitzung, Protokoll. */
    private void startSession(HttpExchange ex, String address, String method, boolean remember) throws IOException {
        throttle.success(address);
        if (remember) {
            String device = tokens.issue("gerät", deviceName(ex), "", DEVICE_LIFETIME);
            ex.getResponseHeaders().add("Set-Cookie", DEVICE_COOKIE + "=" + device + "; Path=/; Max-Age="
                    + DEVICE_LIFETIME.toSeconds() + "; Secure; HttpOnly; SameSite=Strict");
        }
        Sessions.Session s = sessions.create(address, method);
        ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + s.id + "; Path=/; Secure; HttpOnly; SameSite=Strict");
        LOG.info("dashboard | anmeldung | adresse=" + address + " art=" + method);
        anmeldungen.add(address, method, true, "");
        insLogbuch(address, "anmeldung", "art=" + method + (remember ? " merken=ja" : ""), 200, "");
        json(ex, 200, Map.of("ok", true, "csrf", s.csrf));
    }

    /** Anmeldungen stehen außerhalb der ändernden Routen (noch keine Sitzung) – deshalb von Hand ins Logbuch. */
    private void insLogbuch(String address, String aktion, String details, int status, String meldung) {
        Logbuch l = logbuch;
        if (l != null) {
            l.add("web", address, aktion, details, status, meldung, 0);
        }
    }

    private void loginFailed(String address, String method, String reason) {
        throttle.failure(address);
        LOG.warning("dashboard | anmeldung_fehlgeschlagen | adresse=" + address + " art=" + method);
        anmeldungen.add(address, method, false, reason);
        // Nicht gedrosselt: Die Anmeldebremse (LoginThrottle) lässt je Adresse nur wenige Fehlversuche zu, gesperrte
        // kommen gar nicht bis hierher. Eine gescheiterte Bestätigung schreibt schon ihre Route („bestätigen“).
        if (!method.equals("bestätigung")) {
            insLogbuch(address, "anmeldung", "art=" + method, 401, reason);
        }
        Leitstand l = leitstand;
        if (l != null) {
            l.ereignisse.add("anmeldung", "Fehlgeschlagene Anmeldung (" + method + ") von " + address, "warnung");
        }
    }

    /**
     * Anmeldung mit Sicherheitsschlüssel ohne Passwort (2026-12-08). Start liefert die Optionen für
     * navigator.credentials.get(), Ende prüft die Signatur (Fido). Dieselbe Bremse wie das Passwort: Fehlversuche
     * zählen, gesperrte Adressen bekommen auch keine Challenge.
     */
    private void fidoLogin(HttpExchange ex, String route, String address) throws IOException, Dashboard.UserError {
        Optional<Duration> wait = throttle.blocked(address);
        if (wait.isPresent()) {
            ex.getResponseHeaders().set("Retry-After", Long.toString(wait.get().toSeconds() + 1));
            throw new Dashboard.UserError(429, "Zu viele Fehlversuche – bitte " + (wait.get().toSeconds() + 1)
                    + " s warten.");
        }
        requireSameOrigin(ex);
        Map<String, String> f = form(ex);
        if (route.equals("fido/anmelden-start")) {
            json(ex, 200, ok(Map.of("optionen", fido.startAssertion("anmelden", null))));
            return;
        }
        try {
            fido.finishAssertion("anmelden", null, f.get("id"), f.get("clientData"), f.get("authData"),
                    f.get("signatur"));
        } catch (Dashboard.UserError e) {
            loginFailed(address, "schlüssel", e.getMessage());
            throw e;
        }
        startSession(ex, address, "schlüssel", "ja".equals(f.get("merken")));
    }

    /** Bestätigung mit Passwort für heikle Aktionen; gesperrt, wenn nur Schlüssel erlaubt sind. */
    private void confirmWithPassword(HttpExchange ex, Sessions.Session session, Map<String, String> f, String address)
            throws IOException, Dashboard.UserError {
        if (fido.keyOnly()) {
            throw new Dashboard.UserError(403, "Bestätigung nur mit Sicherheitsschlüssel.");
        }
        Optional<Duration> wait = throttle.blocked(address);
        if (wait.isPresent()) {
            throw new Dashboard.UserError(429, "Zu viele Fehlversuche – bitte warten.");
        }
        char[] password = f.getOrDefault("passwort", "").toCharArray();
        try {
            if (!Passwords.verify(password, readAccess())) {
                loginFailed(address, "bestätigung", "Passwort falsch");
                throw new Dashboard.UserError(403, "Passwort falsch.");
            }
        } finally {
            Passwords.wipe(password);
        }
        session.confirm(sessions.clock().instant().plus(Sessions.CONFIRM));
        anmeldungen.add(address, "bestätigung", true, "");
        json(ex, 200, ok(Map.of("bestätigt_bis_ms", session.confirmedUntil().toEpochMilli())));
    }

    /**
     * Gebaute Städte aus der Statusdatei des Plugins (2026-12-19). Unlesbar = keine: Dann geht „ohne Ortsnamen bauen“
     * nicht (fail-closed) – sonst baute das Plugin womöglich in der Wildnis der Erdwelt-Projektion statt eines Anschlusses.
     */
    private List<StadtAnschluss.Stadt> städte() {
        try {
            return StadtAnschluss.städte(dash.baumeister().status());
        } catch (IOException e) {
            LOG.warning("dashboard | städte_unlesbar | grund=" + e.getMessage());
            return List.of();
        }
    }

    /**
     * Heikle Aktionen (2026-12-08): verlangen eine frische Anmeldung oder Bestätigung (Sessions.CONFIRM). Auswahl:
     * alles, was Zugänge, Code auf dem Server, die Server-Konfiguration oder Daten endgültig ändert. Konsole, Ansagen,
     * Neustart von Minecraft bleiben frei – die braucht man oft, und sie sind angesagt und abbrechbar.
     * Wer hier etwas streicht, erlaubt es jedem gemerkten Gerät ohne Passwort.
     */
    static boolean needsConfirmation(String route, Map<String, String> f) {
        return switch (route) {
            case "passwort", "konto/mcp-neu", "fido/registrieren-start", "fido/registrieren", "fido/entfernen",
                    "fido/nur-schlüssel", "plugins/einspielen", "plugins/zurück", "eigenschaften",
                    "speicher/aufräumen", "ki/schlüssel", "automatik", "plugin/einstellungen",
                    "schutz/zurücksetzen", "ausbau/start", "ausbau/zeichen", "ausbau/einspielen",
                    "ausbau/zurück", "ausbau/plugin-einspielen", "ausbau/mergen", "downloads/werkzeug" -> true;
            case "pakete" -> "einspielen".equals(f.get("aktion"));
            case "plan" -> "rechner".equals(f.get("ziel"));
            // Nachgezogen 2026-12-13 (Ausbau Robustheit), je mit Grund:
            // Operator gibt einem Spieler alle Befehle des Servers - ein Zugang wie ein MCP-Zeichen.
            case "spieler" -> "op".equals(f.get("aktion"));
            // Ein Konsolenbefehl im Zeitplan läuft künftig ohne Zutun, immer wieder. Ansagen und An/Aus bleiben frei;
            // ohne art zählt neuer Text vorsichtshalber als Befehl (Automatik prüft die Art erst danach).
            case "automatik/zeitplan" -> f.containsKey("text") && !"ansage".equals(f.get("art"));
            // Ein freigegebener Knoten rechnet Baupläne anderer Spieler auf einem fremden PC (Gedaechtnis, Rechenknoten).
            case "knoten" -> "freigeben".equals(f.get("aktion"));
            // Gegenstände im Chunk sind danach endgültig weg; ein neues Erreichbarkeits-Ziel lässt dev01 regelmäßig
            // eine beliebige Adresse abrufen, auch im Heimnetz.
            case "leistung/gegenstände", "erreichbarkeit" -> true;
            default -> false;
        };
    }

    private Map<String, Object> security(Sessions.Session session) {
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Object> fi = new LinkedHashMap<>();
        fi.put("verfügbar", fido.available());
        fi.put("name", fido.rpId());
        fi.put("adresse", fido.available() ? expectedOrigin() : "");
        fi.put("schlüssel", fido.keys());
        fi.put("nur_schlüssel", fido.keyOnly());
        m.put("fido", fi);
        m.put("bestätigt_bis_ms", session.confirmedUntil().toEpochMilli() < 0 ? 0
                : session.confirmedUntil().toEpochMilli());
        m.put("sitzungen", sessions.list(session));
        m.put("anmeldungen", anmeldungen.recent(100));
        return m;
    }

    /**
     * „Heute auf dev01“ (2026-12-08): eine Antwort für den Kopf der Übersicht – Spieler, Bauten (mit Claude-Anteil),
     * Claude-Kosten, Alarme, Erreichbarkeit von außen. Jede Quelle einzeln abgesichert: Fehlt eine (Plugin ohne
     * Statusdatei, Anbindung aus), fehlt nur ihr Teil, die Karte bleibt.
     */
    Map<String, Object> today() throws Dashboard.UserError {
        long now = System.currentTimeMillis();
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        long midnight = java.time.LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli();
        Map<String, Object> m = new LinkedHashMap<>();
        Leitstand l = ls();
        m.put("verlauf", l.metriken.today(now, zone));
        m.put("spieler_heute", l.spuren.namesSince(midnight));
        try {
            Map<String, Object> bm = dash.baumeister().status();
            int builds = 0;
            int claude = 0;
            long blocks = 0;
            if (bm.get("chronik") instanceof List<?> ch) {
                for (Object o : ch) {
                    if (o instanceof Map<?, ?> c && c.get("zeit_ms") instanceof Number t && t.longValue() >= midnight
                            && "gebaut".equals(c.get("ergebnis"))) {
                        builds++;
                        blocks += c.get("blöcke") instanceof Number b ? b.longValue() : 0;
                        claude += "claude".equals(c.get("rechner")) ? 1 : 0;
                    }
                }
            }
            m.put("bauten", Map.of("anzahl", builds, "blöcke", blocks, "mit_claude", claude));
            m.put("vera", bm.get("vera"));
            m.put("claude_modus", bm.get("claude") instanceof Map<?, ?> c ? c.get("modus") : null);
        } catch (IOException e) {
            m.put("bauten", Map.of());
        }
        if (dash.ki().claudeStatus().get("stand") instanceof Map<?, ?> st) {
            m.put("claude_monat", st);
        }
        Automatik a = automatik;
        Map<String, Object> autoCfg = a == null ? Map.of() : a.settings();
        List<?> alarme = autoCfg.get("alarme_aktiv") instanceof List<?> al ? al : List.of();
        m.put("alarme", alarme);
        m.put("alarme_namen", alarme.stream().map(k -> Ampel.alarmName(String.valueOf(k))).toList());
        Map<String, Object> aussen = dash.aussen().status(false);
        m.put("aussen", aussen);
        // Trend und Ampeln (2026-12-13): heute gegen gestern und Vorwoche zur selben Uhrzeit, Ampeln mit den
        // Schwellen der Automatik – vorher standen nur die heutigen Zahlen ohne Maßstab da.
        m.put("vergleich", l.metriken.vergleich(now, zone));
        // Takt und Vorgenerierung (2026-12-09) aus der Leistungsdatei des Plugins – nur die Kopfwerte, der Verlauf
        // bleibt auf der Leistungsseite.
        Map<String, Object> lg = dash.leistung().status();
        if (lg.get("aktuell") instanceof Map<?, ?> akt) {
            Map<String, Object> k = new LinkedHashMap<>();
            k.put("veraltet", lg.get("veraltet"));
            k.put("tick", akt.get("tick"));
            k.put("vorgenerierung", akt.get("vorgenerierung"));
            m.put("leistung", k);
        }
        List<Map<String, Object>> signale = Ampel.bewerten(dash.stats().snapshot(), dash.minecraftNow(), lg, alarme,
                aussen, autoCfg);
        Map<String, Object> wartung = Ampel.wartung(dash.wartung().status(), now);
        if (wartung != null) {
            signale.add(wartung);
        }
        m.put("ampeln", signale);
        m.put("gesamt", Ampel.gesamt(signale));
        return m;
    }

    /**
     * Grief-Wache mit Einschätzung (2026-12-13): Grenze und Ausnahmen aus der Automatik, Ops vom Server – dieselben
     * Regeln wie der Grief-Alarm, damit Seite und Alarm dasselbe sagen. Dazu der Verlauf der letzten Auswertungen.
     */
    private Map<String, Object> schutz() throws IOException {
        Automatik a = automatik;
        return dash.schutz().einstufung(a == null ? Automatik.defaults() : a.settings(), dash.opsNames());
    }

    /** Herkunft, die WebAuthn erwartet: https://&lt;fido.name&gt;:&lt;port&gt; (Port 443 ohne Angabe). */
    String expectedOrigin() {
        int p = server == null ? cfg.port() : port();
        boolean def = cfg.tls() ? p == 443 : p == 80;
        return (cfg.tls() ? "https://" : "http://") + fido.rpId() + (def ? "" : ":" + p);
    }

    private void changePassword(HttpExchange ex, Sessions.Session session, Map<String, String> f, String address)
            throws IOException, Dashboard.UserError {
        char[] old = f.getOrDefault("alt", "").toCharArray();
        char[] neu = f.getOrDefault("neu", "").toCharArray();
        try {
            if (!Passwords.verify(old, readAccess())) {
                throttle.failure(address);
                throw new Dashboard.UserError(403, "Das bisherige Passwort stimmt nicht.");
            }
            String problem = Passwords.problem(neu);
            if (!problem.isEmpty()) {
                throw new Dashboard.UserError(400, problem);
            }
            writeAccess(Passwords.hash(neu));
            sessions.removeAllExcept(session);
            tokens.revokeAll("gerät");
            LOG.info("dashboard | passwort_geändert | adresse=" + address);
            json(ex, 200, Map.of("ok", true));
        } finally {
            Passwords.wipe(old);
            Passwords.wipe(neu);
        }
    }

    private String readAccess() {
        try {
            return Files.readString(cfg.accessFile(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            // Ohne Zugangsdatei kommt niemand hinein (fail-closed); der Grund steht im Log.
            LOG.warning("dashboard | zugang_nicht_lesbar | grund=" + e.getMessage());
            return "";
        }
    }

    private void writeAccess(String line) throws IOException {
        Path target = cfg.accessFile();
        Path tmp = target.resolveSibling(target.getFileName() + ".neu");
        Files.writeString(tmp, line + "\n", StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException e) {
            // Windows (Tests): keine POSIX-Rechte; der Dienst läuft nur unter Linux.
            LOG.fine("dashboard | keine_posix_rechte");
        }
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    // ---------------------------------------------------------------- Prüfungen

    static final String DEVICE_COOKIE = "__Host-bmg";
    static final Duration DEVICE_LIFETIME = Duration.ofDays(90);

    /**
     * Einfacher Login im Heimnetz (Wunsch 2026-12-06): Ein gemerktes Gerät bekommt ohne Passwort eine neue Sitzung.
     * Das Gerätezeichen wird dabei ersetzt; ein wiederverwendetes altes Zeichen beendet das Gerät (TokenStore).
     * Passwort ändern beendet alle gemerkten Geräte. Nur POST mit gleicher Herkunft – ein fremde Seite kann das
     * Cookie (SameSite=Strict) ohnehin nicht mitschicken.
     */
    private void deviceLogin(HttpExchange ex, String address) throws IOException, Dashboard.UserError {
        requireSameOrigin(ex);
        String plain = cookie(ex, DEVICE_COOKIE);
        Optional<Map.Entry<TokenStore.Token, String>> r = tokens.rotateDevice(plain);
        if (r.isEmpty()) {
            ex.getResponseHeaders().add("Set-Cookie", DEVICE_COOKIE + "=; Path=/; Max-Age=0; Secure; HttpOnly; "
                    + "SameSite=Strict");
            throw new Dashboard.UserError(401, "Gerät nicht (mehr) gemerkt – bitte mit Passwort anmelden.");
        }
        ex.getResponseHeaders().add("Set-Cookie", DEVICE_COOKIE + "=" + r.get().getValue() + "; Path=/; Max-Age="
                + DEVICE_LIFETIME.toSeconds() + "; Secure; HttpOnly; SameSite=Strict");
        Sessions.Session s = sessions.create(address, "gerät");
        ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + s.id + "; Path=/; Secure; HttpOnly; SameSite=Strict");
        LOG.info("dashboard | anmeldung_gerät | adresse=" + address + " gerät=" + r.get().getKey().name());
        anmeldungen.add(address, "gerät", true, r.get().getKey().name());
        // Nur der Erfolg: Die Seite versucht die Geräte-Anmeldung bei jedem Öffnen (das Cookie ist für Skripte
        // unsichtbar) – jeder Besuch ohne gemerktes Gerät wäre sonst eine „Ablehnung“ im Logbuch.
        insLogbuch(address, "anmeldung", "art=gerät", 200, "");
        json(ex, 200, Map.of("ok", true, "csrf", s.csrf));
    }

    private static String deviceName(HttpExchange ex) {
        String ua = ex.getRequestHeaders().getFirst("User-Agent");
        String name = ua == null ? "Gerät" : ua.contains("Android") ? "Android" : ua.contains("iPhone") ? "iPhone"
                : ua.contains("Windows") ? "Windows" : ua.contains("Mac OS") ? "Mac" : ua.contains("Linux") ? "Linux"
                : "Gerät";
        String browser = ua == null ? "" : ua.contains("Edg/") ? " Edge" : ua.contains("Firefox/") ? " Firefox"
                : ua.contains("Chrome/") ? " Chrome" : ua.contains("Safari/") ? " Safari" : "";
        return name + browser + " (" + ex.getRemoteAddress().getAddress().getHostAddress() + ")";
    }

    private static String cookie(HttpExchange ex, String name) {
        List<String> cookies = ex.getRequestHeaders().get("Cookie");
        if (cookies == null) {
            return null;
        }
        for (String header : cookies) {
            for (String part : header.split(";")) {
                String p = part.strip();
                if (p.startsWith(name + "=")) {
                    return p.substring(name.length() + 1);
                }
            }
        }
        return null;
    }

    /**
     * MCP über HTTP: POST mit JSON-RPC, Bearer-Zeichen aus „Konto → MCP-Zugänge“. Kein Cookie, deshalb kein CSRF;
     * gegen DNS-Rebinding wird ein mitgeschickter Origin-Kopf wie bei der Seite geprüft (MCP-Spezifikation,
     * Abschnitt Sicherheit). GET (Ereignisstrom) gibt es nicht: 405.
     */
    private void mcp(HttpExchange ex, String method) throws IOException {
        if (!method.equals("POST")) {
            ex.getResponseHeaders().set("Allow", "POST");
            send(ex, 405, "text/plain; charset=utf-8", new byte[0]);
            return;
        }
        try {
            requireSameOrigin(ex);
        } catch (Dashboard.UserError e) {
            json(ex, 403, Map.of("ok", false, "fehler", e.getMessage()));
            return;
        }
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        Optional<TokenStore.Token> t = auth != null && auth.startsWith("Bearer ")
                ? tokens.check("mcp", auth.substring(7).strip()) : Optional.empty();
        if (t.isEmpty()) {
            // Vorher stand ein abgewiesener MCP-Zugang nirgends, nicht einmal im Journal. Gedrosselt, weil ihn jeder
            // im Heimnetz beliebig oft auslösen kann (Logbuch.gedrosselt).
            Logbuch l = logbuch;
            if (l != null) {
                String a = ex.getRemoteAddress().getAddress().getHostAddress();
                l.gedrosselt("mcp:" + a, "mcp", a, "mcp_zugang", 401, auth == null ? "Anfrage ohne Zeichen abgewiesen"
                        : "Anfrage mit ungültigem Zeichen abgewiesen");
            }
            ex.getResponseHeaders().set("WWW-Authenticate", "Bearer");
            json(ex, 401, Map.of("ok", false, "fehler", "Kein gültiger MCP-Zugang."));
            return;
        }
        byte[] body;
        try (InputStream in = ex.getRequestBody()) {
            body = in.readNBytes(MAX_BODY + 1);
        }
        if (body.length > MAX_BODY) {
            json(ex, 413, Map.of("ok", false, "fehler", "Anfrage zu groß."));
            return;
        }
        Json.Value v;
        try {
            v = Json.parse(new String(body, StandardCharsets.UTF_8), 16);
        } catch (Json.JsonException e) {
            json(ex, 400, Map.of("jsonrpc", "2.0", "error", Map.of("code", -32700, "message", "Parse error")));
            return;
        }
        if (!(v instanceof Json.Obj req)) {
            json(ex, 400, Map.of("jsonrpc", "2.0", "error", Map.of("code", -32600, "message",
                    "Nur einzelne Anfragen (keine Stapel).")));
            return;
        }
        Map<String, Object> answer = mcp.handle(req, t.get().scope(), t.get().name(), origin(ex));
        if (answer == null) {
            send(ex, 202, "text/plain; charset=utf-8", new byte[0]);
            return;
        }
        json(ex, 200, answer);
    }

    private byte[] certificatePem() throws IOException {
        try {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(cfg.keystore())) {
                ks.load(in, cfg.keystorePassword());
            }
            String alias = ks.aliases().nextElement();
            String b64 = java.util.Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                    .encodeToString(ks.getCertificate(alias).getEncoded());
            return ("-----BEGIN CERTIFICATE-----\n" + b64 + "\n-----END CERTIFICATE-----\n")
                    .getBytes(StandardCharsets.US_ASCII);
        } catch (GeneralSecurityException e) {
            throw new IOException("Zertifikat nicht lesbar", e);
        }
    }

    void automatik(Automatik a) {
        this.automatik = a;
        this.mcp.automatik(a);
    }

    private Automatik auto() throws Dashboard.UserError {
        Automatik a = automatik;
        if (a == null) {
            throw new Dashboard.UserError(503, "Automatik nicht geladen.");
        }
        return a;
    }

    void leitstand(Leitstand l) {
        this.leitstand = l;
        this.mcp.leitstand(l);
    }

    void logbuch(Logbuch l) {
        this.logbuch = l;
        this.mcp.logbuch(l);
        this.tests.logbuch(l);
    }

    private Logbuch lb() throws Dashboard.UserError {
        Logbuch l = logbuch;
        if (l == null) {
            throw new Dashboard.UserError(503, "Logbuch nicht geladen.");
        }
        return l;
    }

    private Leitstand ls() throws Dashboard.UserError {
        Leitstand l = leitstand;
        if (l == null) {
            throw new Dashboard.UserError(503, "Leitstand nicht geladen.");
        }
        return l;
    }

    private Workshop shop() throws Dashboard.UserError {
        if (shop == null) {
            throw new Dashboard.UserError(503, "Werkstatt nicht geladen.");
        }
        return shop;
    }

    private String origin(HttpExchange ex) {
        String host = ex.getRequestHeaders().getFirst("Host");
        return (cfg.tls() ? "https://" : "http://") + (host == null ? "<server>:" + port() : host);
    }

    /**
     * Ablage ohne Sitzung, nur mit Zeichen (für curl aus Claude Code und Links zum Weitergeben im Heimnetz):
     * PUT /ablage/hochladen/&lt;zeichen&gt; (einmalig, 15 min) und GET /ablage/datei/&lt;zeichen&gt; (1 h).
     * Kein Cookie im Spiel, deshalb kein CSRF; ein mitgeschickter Origin muss trotzdem der eigene sein.
     */
    private void ablageRaw(HttpExchange ex, String path, String method) throws IOException {
        try {
            requireSameOrigin(ex);
            if (shop == null) {
                throw new Dashboard.UserError(503, "Werkstatt nicht geladen.");
            }
            String address = ex.getRemoteAddress().getAddress().getHostAddress();
            if (path.startsWith("/ablage/hochladen/") && (method.equals("PUT") || method.equals("POST"))) {
                Map<String, Object> item;
                try (InputStream in = ex.getRequestBody()) {
                    item = shop.ablage().receive(path.substring("/ablage/hochladen/".length()), in);
                }
                LOG.info("dashboard | ablage_hochgeladen | von=" + address + " datei=" + item.get("name") + " bytes="
                        + item.get("bytes"));
                json(ex, 200, ok(item));
                return;
            }
            if (path.startsWith("/ablage/datei/") && (method.equals("GET") || method.equals("HEAD"))) {
                var hit = shop.ablage().byToken(path.substring("/ablage/datei/".length()));
                if (hit.isEmpty() || !Files.exists(hit.get().getValue())) {
                    throw new Dashboard.UserError(404, "Link unbekannt oder abgelaufen.");
                }
                Ablage.Item it = hit.get().getKey();
                ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
                ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + it.name() + "\"");
                ex.getResponseHeaders().set("X-SHA256", it.sha256());
                boolean head = method.equals("HEAD");
                ex.sendResponseHeaders(200, head ? -1 : it.bytes());
                if (!head) {
                    try (OutputStream out = ex.getResponseBody()) {
                        Files.copy(hit.get().getValue(), out);
                    }
                }
                LOG.info("dashboard | ablage_abgerufen | von=" + address + " datei=" + it.name());
                return;
            }
            ex.getResponseHeaders().set("Allow", "PUT, GET");
            throw new Dashboard.UserError(405, "Nur PUT …/hochladen/<zeichen> oder GET …/datei/<zeichen>.");
        } catch (Dashboard.UserError e) {
            json(ex, e.status, Map.of("ok", false, "fehler", e.getMessage()));
        }
    }

    /**
     * Geladene Datei an den Browser (2026-12-14). GET mit Sitzung, nur lesend – deshalb ohne CSRF-Zeichen, wie die
     * übrigen GET-Routen. Dateiname nur aus der Auflistung (Downloads.file), im Header nur ASCII: Die Dateinamen
     * kommen dank --restrict-filenames schon so von yt-dlp, filename* trägt sie zusätzlich kodiert.
     */
    private void downloadFile(HttpExchange ex, String id, String name, String by) throws IOException,
            Dashboard.UserError {
        Path f = dash.downloads().file(id, name);
        String ascii = name.replaceAll("[^A-Za-z0-9._+\\-\\[\\] ]", "_");
        ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
        ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + ascii + "\"; filename*=UTF-8''"
                + java.net.URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"));
        long size = Files.size(f);
        ex.sendResponseHeaders(200, size);
        try (OutputStream out = ex.getResponseBody()) {
            Files.copy(f, out);
        }
        LOG.info("dashboard | download_abgerufen | von=" + by + " id=" + id + " bytes=" + size);
    }

    private Optional<Sessions.Session> session(HttpExchange ex) {
        List<String> cookies = ex.getRequestHeaders().get("Cookie");
        if (cookies == null) {
            return Optional.empty();
        }
        for (String header : cookies) {
            for (String part : header.split(";")) {
                String p = part.strip();
                if (p.startsWith(COOKIE + "=")) {
                    Optional<Sessions.Session> s = sessions.touch(p.substring(COOKIE.length() + 1));
                    if (s.isPresent()) {
                        return s;
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static void requirePost(HttpExchange ex, String method) throws Dashboard.UserError {
        if (!method.equals("POST")) {
            ex.getResponseHeaders().set("Allow", "POST");
            throw new Dashboard.UserError(405, "Nur POST.");
        }
        String type = ex.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.toLowerCase(java.util.Locale.ROOT).startsWith("application/x-www-form-urlencoded")) {
            throw new Dashboard.UserError(415, "Formular erwartet.");
        }
    }

    private void requireCsrf(HttpExchange ex, Sessions.Session s) throws Dashboard.UserError {
        requireSameOrigin(ex);
        if (!Sessions.csrfMatches(s, ex.getRequestHeaders().getFirst("X-CSRF-Token"))) {
            LOG.warning("dashboard | csrf_abgelehnt | adresse=" + ex.getRemoteAddress().getAddress().getHostAddress());
            Logbuch l = logbuch;
            if (l != null) {
                String a = ex.getRemoteAddress().getAddress().getHostAddress();
                l.gedrosselt("csrf:" + a, "web", a, "csrf", 403, "Anfrage mit Sitzung, aber ohne gültiges "
                        + "Sitzungszeichen abgelehnt");
            }
            throw new Dashboard.UserError(403, "Sitzungszeichen fehlt oder stimmt nicht – Seite neu laden.");
        }
    }

    /** Origin (wenn vorhanden) muss genau unsere Adresse sein; Sec-Fetch-Site (wenn vorhanden) same-origin. */
    private void requireSameOrigin(HttpExchange ex) throws Dashboard.UserError {
        Headers h = ex.getRequestHeaders();
        String origin = h.getFirst("Origin");
        String host = h.getFirst("Host");
        if (origin != null) {
            String expected = (cfg.tls() ? "https://" : "http://") + host;
            if (host == null || !origin.equals(expected)) {
                throw new Dashboard.UserError(403, "Fremde Herkunft abgelehnt.");
            }
        }
        String site = h.getFirst("Sec-Fetch-Site");
        if (site != null && !site.equals("same-origin")) {
            throw new Dashboard.UserError(403, "Fremde Herkunft abgelehnt.");
        }
    }

    static void securityHeaders(Headers h) {
        h.set("Content-Security-Policy", CSP);
        h.set("X-Content-Type-Options", "nosniff");
        h.set("X-Frame-Options", "DENY");
        h.set("Referrer-Policy", "no-referrer");
        h.set("Cross-Origin-Opener-Policy", "same-origin");
        h.set("Cross-Origin-Resource-Policy", "same-origin");
        h.set("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
        h.set("Strict-Transport-Security", "max-age=31536000");
    }

    // ---------------------------------------------------------------- Ein- und Ausgabe

    private static Map<String, String> form(HttpExchange ex) throws IOException, Dashboard.UserError {
        byte[] body;
        try (InputStream in = ex.getRequestBody()) {
            body = in.readNBytes(MAX_BODY + 1);
        }
        if (body.length > MAX_BODY) {
            throw new Dashboard.UserError(413, "Anfrage zu groß.");
        }
        String raw = new String(body, StandardCharsets.UTF_8);
        if (fieldCount(raw) > MAX_FIELDS) {
            throw new Dashboard.UserError(413, "Zu viele Formularfelder (höchstens " + MAX_FIELDS + ").");
        }
        return query(raw);
    }

    /**
     * Höchstens so viele Felder je Formular (2026-12-13). Das größte echte Formular (Plugin-Einstellungen) hat rund
     * 150; ohne Grenze baute ein 2-MiB-Körper aus a&a&a… eine Million Einträge auf und hielt einen der acht Threads
     * fest – bei mehreren gleichzeitig war das Dashboard für alle anderen weg.
     */
    static final int MAX_FIELDS = 1000;

    /** Anzahl der Felder, ohne aufzuteilen (zählt die &-Zeichen). Rein, testbar. */
    static int fieldCount(String raw) {
        if (raw == null || raw.isEmpty()) {
            return 0;
        }
        int n = 1;
        for (int i = 0; i < raw.length(); i++) {
            if (raw.charAt(i) == '&') {
                n++;
            }
        }
        return n;
    }

    static Map<String, String> query(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null || raw.isEmpty()) {
            return m;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            String v = eq < 0 ? "" : pair.substring(eq + 1);
            try {
                m.putIfAbsent(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException e) {
                continue; // kaputtes %-Escape: Feld fehlt dann, die Route meldet es
            }
        }
        return m;
    }

    /**
     * Verständlicher Text für eine Störung dahinter (2026-12-13, Ausbau „Fehlermeldungen“). Vorher ging die Meldung der
     * Ausnahme ungefiltert an die Seite – bei einer fehlenden Datei stand dort nur ein nackter Pfad
     * („/srv/minecraft/plugins/Baumeister/config.yml“), bei einer Zeitüberschreitung „null“. Eigene deutsche Texte
     * (IOException mit Satz) bleiben, wie sie sind. Rein, testbar.
     */
    static String störungText(IOException e) {
        String m = e.getMessage();
        if (e instanceof java.nio.file.NoSuchFileException f) {
            return "Datei fehlt: " + dateiname(f.getFile()) + " – läuft der Minecraft-Server mit dem Baumeister-Plugin, "
                    + "und stimmt minecraft.ordner?";
        }
        if (e instanceof java.nio.file.AccessDeniedException f) {
            return "Keine Leserechte für " + dateiname(f.getFile()) + " – der Dienst läuft als eigener Benutzer "
                    + "(Gruppe minecraft?).";
        }
        if (e instanceof java.net.http.HttpTimeoutException || e instanceof java.net.SocketTimeoutException) {
            return "Keine Antwort in der erwarteten Zeit – der Dienst dahinter ist ausgelastet oder hängt.";
        }
        if (e instanceof java.net.ConnectException) {
            return "Dienst nicht erreichbar (Verbindung abgelehnt) – läuft er?";
        }
        if (m == null || m.isBlank()) {
            return "Störung (" + e.getClass().getSimpleName() + ") – Einzelheiten im Journal des Dashboards.";
        }
        return m;
    }

    private static String dateiname(String pfad) {
        return pfad == null ? "?" : pfad.substring(pfad.lastIndexOf('/') + 1);
    }

    /** If-None-Match (Liste, „*“, schwache Kennung W/) gegen die eigene Kennung. Rein, testbar. */
    static boolean etagMatches(String ifNoneMatch, String etag) {
        if (ifNoneMatch == null || etag == null) {
            return false;
        }
        for (String part : ifNoneMatch.split(",")) {
            String t = part.strip();
            if (t.equals("*") || t.equals(etag) || t.startsWith("W/") && t.substring(2).equals(etag)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Zahl aus einer Anfrage mit Grenzen (2026-12-13, Ausbau „Robustheit“): fehlt sie oder liegt sie außerhalb, gibt es
     * 400 mit Namen statt einer stillen Vorgabe – vorher wurde aus „x=abc“ Region 0 und aus „x=99999999999“ ein
     * übergelaufener int. Rein, testbar.
     */
    static long bounded(String s, long min, long max, String name) throws Dashboard.UserError {
        try {
            long v = Long.parseLong(s == null ? "" : s.strip());
            if (v >= min && v <= max) {
                return v;
            }
        } catch (NumberFormatException e) {
            // fällt unten in die Meldung
        }
        throw new Dashboard.UserError(400, name + ": ganze Zahl von " + min + " bis " + max + ".");
    }

    private static long longOf(String s, long def) {
        if (s == null || s.isBlank()) {
            return def;
        }
        try {
            return Long.parseLong(s.strip());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static Map<String, Object> ok(Map<String, Object> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.putAll(m);
        return out;
    }

    private static void json(HttpExchange ex, int status, Map<String, ?> body) throws IOException {
        send(ex, status, "application/json; charset=utf-8", Json.write(body).getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange ex, int status, String type, byte[] body) throws IOException {
        Anfrage a = ANFRAGE.get();
        if (a != null && a.gzip && body.length >= GZIP_MIN && acceptsGzip(ex)) {
            ex.getResponseHeaders().set("Content-Encoding", "gzip");
            ex.getResponseHeaders().set("Vary", "Accept-Encoding");
            body = gzip(body);
        }
        sendRaw(ex, status, type, body);
    }

    /** Darf diese API-Antwort komprimiert werden? Nur GET und nie dort, wo Geheimnisse stehen (BREACH, Kopf). */
    static boolean compressible(String method, String route) {
        return "GET".equals(method) && !List.of("sitzung", "konto", "anmelden", "gerät", "sicherheit").contains(route);
    }

    static boolean acceptsGzip(HttpExchange ex) {
        String ae = ex.getRequestHeaders().getFirst("Accept-Encoding");
        if (ae == null) {
            return false;
        }
        for (String part : ae.split(",")) {
            String[] p = part.strip().split(";");
            if (p[0].strip().equalsIgnoreCase("gzip")) {
                return !(p.length > 1 && p[1].replace(" ", "").matches("q=0(\\.0*)?"));
            }
        }
        return false;
    }

    static byte[] gzip(byte[] b) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(b.length / 3 + 64);
        try (java.util.zip.GZIPOutputStream z = new java.util.zip.GZIPOutputStream(out)) {
            z.write(b);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e); // ByteArrayOutputStream wirft nie – kann nicht eintreten
        }
        return out.toByteArray();
    }

    private static String sha256Hex(byte[] b) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(b));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 fehlt", e);
        }
    }

    private static void sendRaw(HttpExchange ex, int status, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        boolean head = ex.getRequestMethod().equals("HEAD");
        ex.sendResponseHeaders(status, head ? -1 : (body.length == 0 ? -1 : body.length));
        if (!head && body.length > 0) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        }
    }
}
