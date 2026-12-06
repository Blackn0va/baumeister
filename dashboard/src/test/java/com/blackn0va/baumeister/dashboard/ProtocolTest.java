package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** RCON und Serverliste gegen kleine Nachbauten des Minecraft-Servers. */
class ProtocolTest {

    /** RCON-Server wie Minecraft: Auth (Typ 3), Befehl (Typ 2), unbekannter Typ → Echo mit dessen Kennung. */
    private static final class FakeRcon implements AutoCloseable {
        final ServerSocket server;
        final AtomicInteger connections = new AtomicInteger();
        final Thread thread;
        volatile String longAnswer = "";
        volatile boolean dropAfterFirst;

        FakeRcon(String password) throws IOException {
            server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
            thread = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket s = server.accept()) {
                        connections.incrementAndGet();
                        serve(s, password);
                    } catch (IOException e) {
                        // Verbindung zu Ende oder Server geschlossen – nächste annehmen bzw. Schleife endet.
                        continue;
                    }
                }
            }, "fake-rcon");
            thread.setDaemon(true);
            thread.start();
        }

        /**
         * Liest wie Minecrafts RconClient: EIN read() in einen Puffer von 1460 Byte, und ist der Puffer nicht genau
         * ein Paket (Länge ≠ gelesen − 4), wird die Verbindung beendet. Die 50 ms Pause vor jedem read() sorgen dafür,
         * dass ein zweites, direkt hinterhergeschicktes Paket sicher im selben read() landet – so ist das Verhalten
         * aus der Live-Messung (2026-12-06) im Test nicht mehr vom Zufall der TCP-Segmente abhängig.
         */
        private static Rcon.Packet readLikeMinecraft(java.io.InputStream in) throws IOException {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
            byte[] buf = new byte[1460];
            int n = in.read(buf, 0, buf.length);
            if (n < 10) {
                throw new IOException("zu kurz – Minecraft trennt");
            }
            int len = java.nio.ByteBuffer.wrap(buf, 0, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt();
            if (len != n - 4) {
                throw new IOException("mehr als ein Paket im Puffer – Minecraft trennt");
            }
            return Rcon.read(new java.io.ByteArrayInputStream(buf, 0, n));
        }

        private void serve(Socket s, String password) throws IOException {
            java.io.InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            boolean authed = false;
            int commands = 0;
            while (true) {
                Rcon.Packet p = readLikeMinecraft(in);
                if (p.type() == Rcon.TYPE_AUTH) {
                    authed = new String(p.body(), StandardCharsets.UTF_8).equals(password);
                    Rcon.write(out, authed ? p.id() : -1, 2, new byte[0]);
                    if (!authed) {
                        return;
                    }
                } else if (p.type() == Rcon.TYPE_COMMAND && authed) {
                    String cmd = new String(p.body(), StandardCharsets.UTF_8);
                    String answer = switch (cmd) {
                        case "list" -> "There are 2 of a max of 50 players online: Alex, §aSteve";
                        case "lang" -> longAnswer;
                        default -> "Unknown command: " + cmd;
                    };
                    byte[] b = answer.getBytes(StandardCharsets.UTF_8);
                    // In Teilen zu 4096 Byte, wie Minecraft.
                    for (int i = 0; i < Math.max(1, b.length); i += 4096) {
                        byte[] part = java.util.Arrays.copyOfRange(b, i, Math.min(b.length, i + 4096));
                        Rcon.write(out, p.id(), 0, part);
                    }
                    if (dropAfterFirst && ++commands == 1) {
                        // Wie ein Neustart des Servers: nach der ersten Antwort ist die Verbindung weg.
                        return;
                    }
                } else {
                    Rcon.write(out, p.id(), 0, "Unknown request 0".getBytes(StandardCharsets.UTF_8));
                }
            }
        }

        int port() {
            return server.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    @Test
    void rconAuthenticatesRunsCommandsAndStripsColors() throws Exception {
        try (FakeRcon fake = new FakeRcon("pw"); Rcon r = new Rcon("127.0.0.1", fake.port(), "pw",
                Duration.ofSeconds(3))) {
            assertEquals("There are 2 of a max of 50 players online: Alex, Steve", r.command("list"));
            assertEquals("Unknown command: tps", r.command("tps"));
            assertEquals(1, fake.connections.get(), "eine stehende Verbindung für alle Befehle");
        }
    }

    @Test
    void rconJoinsMultiPacketAnswers() throws Exception {
        try (FakeRcon fake = new FakeRcon("pw"); Rcon r = new Rcon("127.0.0.1", fake.port(), "pw",
                Duration.ofSeconds(3))) {
            fake.longAnswer = "ä".repeat(5000) + "Ende";
            assertEquals(fake.longAnswer, r.command("lang"));
            // Genau zwei volle Teile: Ende erst nach der kurzen Wartezeit, kein Hängen bis zum Timeout.
            fake.longAnswer = "x".repeat(2 * Rcon.MAX_PART);
            long t0 = System.nanoTime();
            assertEquals(fake.longAnswer, r.command("lang"));
            assertTrue((System.nanoTime() - t0) / 1_000_000 < 2000, "nicht bis zum Timeout gewartet");
            assertEquals("Unknown command: x", r.command("x"), "Verbindung danach weiter brauchbar");
            assertEquals(1, fake.connections.get(), "Minecraft-Lesart: Verbindung nie getrennt");
        }
    }

    @Test
    void rconRejectsWrongPasswordAndReconnectsAfterServerRestart() throws Exception {
        try (FakeRcon fake = new FakeRcon("pw")) {
            try (Rcon wrong = new Rcon("127.0.0.1", fake.port(), "falsch", Duration.ofSeconds(3))) {
                IOException e = assertThrows(IOException.class, () -> wrong.command("list"));
                assertTrue(e.getMessage().contains("Passwort"), e.getMessage());
                assertTrue(!e.getMessage().contains("falsch"), "Passwort nie in der Meldung");
            }
            fake.dropAfterFirst = true;
            try (Rcon r = new Rcon("127.0.0.1", fake.port(), "pw", Duration.ofSeconds(3))) {
                r.command("list");
                // Server hat die Verbindung geschlossen (wie nach einem Neustart): ein neuer Aufbau, kein Fehler.
                assertEquals("There are 2 of a max of 50 players online: Alex, Steve", r.command("list"));
            }
        }
    }

    @Test
    void rconWithoutPasswordIsNotConfigured() {
        Rcon r = new Rcon("127.0.0.1", 25575, "", Duration.ofSeconds(1));
        assertTrue(!r.configured());
        assertThrows(IOException.class, () -> r.command("list"));
    }

    @Test
    void serverPingReadsStatusFromFakeServer() throws Exception {
        String json = "{\"version\":{\"name\":\"Paper 26.2\",\"protocol\":776},\"players\":{\"max\":50,\"online\":1,"
                + "\"sample\":[{\"name\":\"Alex\",\"id\":\"x\"}]},\"description\":{\"text\":\"\"}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept()) {
                    DataInputStream in = new DataInputStream(s.getInputStream());
                    // Handshake und Status-Anfrage lesen.
                    for (int i = 0; i < 2; i++) {
                        int len = ServerPing.readVarInt(in);
                        in.readFully(new byte[len]);
                    }
                    ByteArrayOutputStream body = new ByteArrayOutputStream();
                    ServerPing.writeVarInt(body, 0);
                    byte[] j = json.getBytes(StandardCharsets.UTF_8);
                    ServerPing.writeVarInt(body, j.length);
                    body.write(j);
                    ByteArrayOutputStream frame = new ByteArrayOutputStream();
                    ServerPing.writeVarInt(frame, body.size());
                    frame.write(body.toByteArray());
                    s.getOutputStream().write(frame.toByteArray());
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
            t.start();
            ServerPing.Result r = ServerPing.ping("127.0.0.1", server.getLocalPort(), Duration.ofSeconds(3));
            t.join();
            assertEquals("Paper 26.2", r.version());
            assertEquals(1, r.online());
            assertEquals(50, r.max());
            assertEquals(List.of("Alex"), r.sample());
        }
    }

    @Test
    void serverPingRejectsGarbage() {
        assertThrows(IOException.class, () -> ServerPing.parse("[1,2]", 0));
        assertThrows(IOException.class, () -> ServerPing.parse("{kaputt", 0));
        assertEquals(0, assertDoesNotThrow(() -> ServerPing.parse("{}", 0)).online());
    }

    private static <T> T assertDoesNotThrow(java.util.concurrent.Callable<T> c) {
        try {
            return c.call();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
