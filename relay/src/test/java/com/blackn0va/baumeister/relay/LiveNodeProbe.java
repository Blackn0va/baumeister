package com.blackn0va.baumeister.relay;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.cert.X509Certificate;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Messprobe gegen ein ECHTES Relay (Vertrag v014, AK-51 ohne zweiten PC): meldet sich als Rechenknoten an und
 * beantwortet jede Anfrage mit einer festen Chat-Antwort. Wer von der Plugin-Seite (lokal.port) Anfragen schickt,
 * sieht so, welche bei einem Knoten ankommen – nur POST /v1/chat/completions mit „X-Baumeister-Knoten: offen“.
 *
 * Läuft nur mit -Drelay.live=ja; Ziel und Server-Pin kommen als Eigenschaften, nichts davon steht im Repo:
 * relay.live.host, relay.live.port, relay.live.serverpin, relay.live.out (Ordner für pin.txt und anfragen.log),
 * relay.live.sekunden (Bedienzeit nach der Anmeldung). Der Schlüssel entsteht je Lauf (TestKeys „app2“); sein Pin
 * steht in pin.txt und muss als knoten.<name> in die Knotendatei des Relays, bevor die Anmeldung gelingt – die Probe
 * versucht es bis zu 180 s lang alle 2 s.
 */
@EnabledIfSystemProperty(named = "relay.live", matches = "ja")
class LiveNodeProbe {

    private static final String ANSWER = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":"
            + "\"{\\\"probe\\\":true}\"},\"finish_reason\":\"stop\"}]}";

    @Test
    void servesAsComputeNodeAgainstLiveRelay() throws Exception {
        InetAddress host = InetAddress.getByName(System.getProperty("relay.live.host"));
        int port = Integer.parseInt(System.getProperty("relay.live.port", "25580"));
        Path out = Path.of(System.getProperty("relay.live.out"));
        long serve = Long.parseLong(System.getProperty("relay.live.sekunden", "120"));
        TestKeys keys = TestKeys.get();
        Files.createDirectories(out);
        Files.writeString(out.resolve("pin.txt"), keys.pin("app2") + "\n", StandardCharsets.US_ASCII);
        Path log = out.resolve("anfragen.log");
        Files.writeString(log, "", StandardCharsets.UTF_8);
        FakeApp.Identity id = new FakeApp.Identity(keys.key("app2"), new X509Certificate[] {keys.cert("app2")},
                System.getProperty("relay.live.serverpin"));
        // leistung 55 = 5,5 Token/s (wie die Arc-iGPU gemessen), geraet nur ASCII. umlaut-ok: Protokollfeld
        Message.Hello hello = new Message.Hello(Codec.Direction.APP_TO_RELAY, "LiveNodeProbe/1", 2, 55,
                "Laptop-Probe (Vulkan)");
        FakeApp app = null;
        long until = System.nanoTime() + 180_000_000_000L;
        while (app == null && System.nanoTime() < until) {
            try {
                app = FakeApp.connect(id, host, port, hello);
            } catch (IOException e) {
                append(log, "anmeldung_abgelehnt " + e.getClass().getSimpleName());
                Thread.sleep(2_000);
            }
        }
        assertTrue(app != null, "Relay hat den Knoten nicht angenommen (Pin in der Knotendatei?)");
        append(log, "angemeldet relay_hallo=" + app.relayHello);
        app.socket().setSoTimeout(1_000);
        long end = System.nanoTime() + serve * 1_000_000_000L;
        int served = 0;
        byte[] body = ANSWER.getBytes(StandardCharsets.UTF_8);
        while (System.nanoTime() < end) {
            FakeApp.Request r;
            try {
                r = app.request();
            } catch (java.net.SocketTimeoutException e) {
                continue;
            } catch (IOException e) {
                // Erwartet, wenn der Pin aus der Knotendatei verschwindet: Das Relay trennt (pin_entzogen). Vorher
                // schlug die Probe dann fehl, obwohl genau das Verhalten gemessen werden sollte.
                append(log, "getrennt " + e.getClass().getSimpleName());
                break;
            }
            served++;
            append(log, "anfrage " + r.method() + " " + r.path() + " bytes=" + r.body().length);
            app.answer(r.id(), 200, "application/json", body, 4096);
        }
        append(log, "ende bedient=" + served);
        app.close();
    }

    private static void append(Path log, String line) throws IOException {
        Files.writeString(log, Instant.now() + " " + line + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
    }
}
