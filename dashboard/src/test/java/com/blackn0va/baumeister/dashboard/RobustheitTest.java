package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Robustheit 2026-12-13: Keine Route darf mit kaputten Eingaben in einen internen Fehler (500) laufen – jede muss
 * prüfen und mit einem Grund ablehnen. Dazu die nachgezogenen heiklen Aktionen und die Grenze für Formularfelder.
 */
class RobustheitTest {

    private static final String PASSWORD = "Test-Passwort-123";
    /** Alle GET-Routen außer „aussen“ und „heute“ (die fragen den Router im Netz – im Test nicht erwünscht). */
    static final List<String> GET = List.of("status", "log", "journal", "sicherungen", "plugin/einstellungen",
            "automatik", "automatik/verlauf", "plugins", "bericht", "mcp/werkzeuge", "mcp/protokoll", "konto", "test/sicherheit",
            "werkstatt/notizen", "werkstatt/notiz", "werkstatt/suche", "werkstatt/aufgaben", "ablage",
            "erreichbarkeit", "karte/welten", "karte/regionen", "karte/region", "karte/gesamt", "karte/spieler", "karte/spur",
            "spielerbuch", "spielerbuch/profil", "spielerbuch/vergleich", "spielerbuch/ranglisten", "ereignisse",
            "metriken", "test/datenbanken", "knoten", "mods", "ki", "pakete", "sicherheit", "speicher",
            "eigenschaften", "fehlerbild/abstürze", "fehlerbild/absturz", "fehlerbild/log", "baumeister",
            "leistung", "leistung/stadt-anschluss", "schutz", "ausbau", "ausbau/fassung", "welt/regeln",
            "karte/heatmap", "aktivität",
            "wochenbilanz", "logbuch", "logbuch/prüfen", "wartung", "gibt-es-nicht");
    /** Alle POST-Routen außer „abmelden“ (beendete die Sitzung des Tests). */
    static final List<String> POST = List.of("konto/gerät-entfernen", "konto/mcp-neu", "werkstatt/notiz",
            "werkstatt/notiz-löschen", "werkstatt/aufgabe", "werkstatt/aufgabe-ändern", "werkstatt/aufgabe-löschen",
            "ablage/vorbereiten", "ablage/link", "ablage/löschen", "erreichbarkeit", "erreichbarkeit/löschen",
            "erreichbarkeit/jetzt", "automatik", "plugins/einspielen", "plugins/zurück", "automatik/zeitplan",
            "automatik/zeitplan-entfernen", "automatik/zeitplan-jetzt", "automatik/test", "bericht",
            "wochenbilanz/notiz", "fido/bestätigen-start", "fido/bestätigen", "fido/registrieren-start",
            "fido/registrieren", "fido/entfernen", "sitzungen/beenden", "konto/mcp-entfernen", "passwort",
            "konsole", "spieler", "nachricht", "plan", "plan/abbrechen", "dienst", "sicherung",
            "plugin/einstellungen", "eigenschaften", "fehlerbild/quittieren", "welt/zeit", "welt/wetter",
            "welt/regel", "baumeister/vera", "baumeister/bauen", "ausbau/start", "ausbau/zeichen",
            "ausbau/einspielen", "ausbau/zurück", "ausbau/stopp", "schutz/auswerten", "schutz/zurücksetzen",
            "leistung/vorgenerieren", "leistung/warteschlange", "leistung/stadt", "leistung/gegenstände", "speicher/aufräumen", "plugin/aktion", "knoten",
            "ki/frage", "ki/schlüssel", "mods/link", "pakete", "wartung", "gibt-es-nicht");
    /** Kaputte Werte für alle Felder, die irgendeine Route liest: Pfade, Überläufe, Steuerzeichen, Unsinn. */
    static final String MÜLL = "x=%ZZ&welt=..%2F..%2Fx&uuid=..%2F..%2Fetc&name=%3Cscript%3E&spieler=a%20b&q=a"
            + "&tage=-5&stunden=99999999999999999999&minuten=abc&ab=-9&dienst=evil&zeilen=99999999999&anzahl=0"
            + "&a=x&b=y&projekt=..%2Fx&x=1e99&y=NaN&z=abc&cx=99999999999&cz=a&radius=0&aktion=..%2F&ziel=evil"
            + "&vorlauf=-99999&id=..%2Fx&nr=abc&text=&titel=&prio=evil&f%C3%A4llig=gestern&url=javascript%3Aalert(1)"
            + "&befehl=stop%0Aop%20x&stand=x&artefakt=abc&obergrenze=999&wunsch=kurz&zeichen=&kennung=x&art=evil"
            + "&modus=evil&zeit=99%3A99&an=vielleicht&regel=..%2F&wert=%00&richtung=evil&auftrag=&verlauf=%5B"
            + "&datei=..%2F..%2Fpasswd&art=..&muster=&clientData=%25&umfang=root&alt=x&neu=y";

    @TempDir
    Path dir;
    private WebServer web;
    private String base;
    private String cookie;
    private String csrf;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeEach
    void start() throws Exception {
        Path access = dir.resolve("zugang");
        Files.writeString(access, Passwords.hash(PASSWORD.toCharArray(), Passwords.MIN_ITERATIONS) + "\n");
        DashboardConfig cfg = new DashboardConfig("127.0.0.1", 0, false, null, null, access, dir, 1, 1, "",
                dir.resolve("helfer.sock"), dir.resolve("relay-status"), List.of("minecraft.service"), List.of(dir),
                Duration.ofMinutes(30), Duration.ofHours(12), "http://127.0.0.1:1", "", "http://127.0.0.1:1",
                "localhost");
        Clock clock = Clock.systemUTC();
        Dashboard dash = new Dashboard(cfg, clock, (argv, t) -> new Commands.Result(0, ""),
                new ActionsTest.RecordingHelper(), new Rcon("127.0.0.1", 1, "", Duration.ofSeconds(1)),
                new HostStats(dir, dir, List.of(dir)));
        Workshop shop = new Workshop(new Werkstatt(dir, clock), new Ablage(dir.resolve("ablage"), clock, 1 << 20,
                1 << 22), new Erreichbarkeit(dir.resolve("e.json"), clock));
        web = new WebServer(cfg, dash, new Sessions(clock, cfg.sessionIdle(), cfg.sessionMax(), 20),
                new LoginThrottle(clock), new TokenStore(dir.resolve("zeichen.properties"), clock), shop);
        Leitstand ls = new Leitstand(dash, clock, new Weltkarte(dir), new Ereignisse(clock, dir.resolve("kein.log")),
                new Metriken(dir.resolve("m.txt")), new Spielerbuch(dir, clock), new Spuren(dir.resolve("s.txt")),
                new Spielerstand(dir.resolve("stand.json")));
        web.leitstand(ls);
        Automatik auto = new Automatik(dir.resolve("a.json"), clock, ls.ereignisse, new Automatik.Quellen(Map::of,
                Map::of, List::of, List::of), new Automatik.Aktionen() {
                    @Override
                    public void neustartPlanen(int vorlaufS) {
                        // im Test nicht gebraucht
                    }

                    @Override
                    public void berichtSchreiben(LocalDate tag) {
                        // im Test nicht gebraucht
                    }
                });
        auto.alarmverlauf(new Alarmverlauf(dir.resolve("av.json")));
        web.automatik(auto);
        // Mit Logbuch (2026-12-16): Der Müll geht dann auch durch die Protokollierung – kaputte Feldwerte dürfen sie
        // nicht zu einem internen Fehler machen.
        web.logbuch(new Logbuch(dir.resolve(Logbuch.DATEI), clock));
        web.start();
        base = "http://127.0.0.1:" + web.port();
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/api/anmelden"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("passwort=" + PASSWORD)).build(),
                HttpResponse.BodyHandlers.ofString());
        String c = r.headers().firstValue("Set-Cookie").orElseThrow();
        cookie = c.substring(0, c.indexOf(';'));
        Matcher m = Pattern.compile("\"csrf\":\"([^\"]+)\"").matcher(r.body());
        assertTrue(m.find());
        csrf = m.group(1);
    }

    @AfterEach
    void stop() {
        web.stop();
    }

    private HttpResponse<String> post(String route, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + "/api/" + route))
                .header("Content-Type", "application/x-www-form-urlencoded").header("Cookie", cookie)
                .header("X-CSRF-Token", csrf).POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void garbageNeverCausesAnInternalError() throws Exception {
        List<String> fünfhundert = new ArrayList<>();
        for (String route : GET) {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/api/" + route + "?"
                    + MÜLL.replace("%ZZ", "%25ZZ")))
                    .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 500) {
                fünfhundert.add("GET " + route + " → " + r.body());
            }
            assertTrue(r.body().isEmpty() || r.body().startsWith("{") || route.equals("karte/region") || route.equals("karte/gesamt"), route + ": JSON");
        }
        for (String route : POST) {
            // Einmal mit Müll in jedem Feld, einmal ganz ohne Felder (fehlende Werte dürfen kein NullPointer werden).
            for (String body : List.of(MÜLL, "")) {
                HttpResponse<String> r = post(route, body);
                if (r.statusCode() == 500) {
                    fünfhundert.add("POST " + route + (body.isEmpty() ? " (leer)" : "") + " → " + r.body());
                }
                assertTrue(r.body().contains("\"ok\""), route + ": Antwort mit ok/fehler: " + r.body());
            }
        }
        for (String route : GET) {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/api/" + route))
                    .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 500) {
                fünfhundert.add("GET " + route + " (ohne Felder) → " + r.body());
            }
        }
        assertEquals(List.of(), fünfhundert, "interne Fehler statt geprüfter Ablehnung");
    }

    @Test
    void formFloodIsRejectedBeforeParsing() throws Exception {
        HttpResponse<String> r = post("nachricht", "a&".repeat(WebServer.MAX_FIELDS + 5));
        assertEquals(413, r.statusCode());
        assertTrue(r.body().contains("Zu viele Formularfelder"));
        assertEquals(0, WebServer.fieldCount(""));
        assertEquals(1, WebServer.fieldCount("a=1"));
        assertEquals(3, WebServer.fieldCount("a=1&b=2&c"));
    }

    @Test
    void newlySensitiveActionsNeedAFreshConfirmation() {
        assertTrue(WebServer.needsConfirmation("spieler", Map.of("aktion", "op")), "Operator ist ein Zugang");
        assertFalse(WebServer.needsConfirmation("spieler", Map.of("aktion", "kick")));
        assertTrue(WebServer.needsConfirmation("automatik/zeitplan", Map.of("art", "befehl", "text", "time set day")));
        assertTrue(WebServer.needsConfirmation("automatik/zeitplan", Map.of("nr", "1", "text", "op x")),
                "neuer Text ohne Art zählt als Befehl");
        assertFalse(WebServer.needsConfirmation("automatik/zeitplan", Map.of("art", "ansage", "text", "Hallo")));
        assertFalse(WebServer.needsConfirmation("automatik/zeitplan", Map.of("nr", "1", "an", "nein")),
                "An/Aus bleibt frei");
        assertTrue(WebServer.needsConfirmation("knoten", Map.of("aktion", "freigeben")));
        assertFalse(WebServer.needsConfirmation("knoten", Map.of("aktion", "entziehen")), "Entziehen ist sicher");
        assertTrue(WebServer.needsConfirmation("leistung/gegenstände", Map.of()));
        assertTrue(WebServer.needsConfirmation("erreichbarkeit", Map.of()));
        assertFalse(WebServer.needsConfirmation("erreichbarkeit/löschen", Map.of()));
        assertFalse(WebServer.needsConfirmation("automatik/test", Map.of()), "nur an die gespeicherte Adresse");
    }
}
