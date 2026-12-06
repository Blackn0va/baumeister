package com.blackn0va.baumeister.dashboard;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Serverlisten-Abfrage (Handshake + Status, wie der Mehrspieler-Bildschirm des Spiels) gegen den eigenen Server.
 * Geht auch ohne RCON und schreibt nichts ins Server-Log – deshalb die Quelle für „läuft und nimmt Spieler an“.
 * Gegenstück im Repo: betrieb/server/dev01/probes/serverliste_probe.py (gleiche Pakete).
 *
 * Threads: zustandslos. Fehler: IOException mit deutschem Text.
 */
final class ServerPing {

    record Result(String version, int online, int max, List<String> sample, long millis) {
    }

    private ServerPing() {
    }

    static Result ping(String host, int port, Duration timeout) throws IOException {
        long start = System.nanoTime();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), (int) timeout.toMillis());
            s.setSoTimeout((int) timeout.toMillis());
            OutputStream out = s.getOutputStream();
            ByteArrayOutputStream hs = new ByteArrayOutputStream();
            writeVarInt(hs, 0x00);
            writeVarInt(hs, -1); // Protokoll „unbekannt“: Der Server antwortet trotzdem mit seinem Status.
            byte[] h = host.getBytes(StandardCharsets.UTF_8);
            writeVarInt(hs, h.length);
            hs.write(h);
            hs.write((port >> 8) & 0xff);
            hs.write(port & 0xff);
            writeVarInt(hs, 1); // nächster Zustand: Status
            frame(out, hs.toByteArray());
            frame(out, new byte[] {0x00});
            DataInputStream in = new DataInputStream(s.getInputStream());
            int length = readVarInt(in);
            if (length <= 0 || length > 1 << 20) {
                throw new IOException("Serverliste: unmögliche Paketlänge " + length + ".");
            }
            byte[] packet = new byte[length];
            in.readFully(packet);
            DataInputStream p = new DataInputStream(new java.io.ByteArrayInputStream(packet));
            if (readVarInt(p) != 0x00) {
                throw new IOException("Serverliste: unerwartetes Paket.");
            }
            int jsonLength = readVarInt(p);
            if (jsonLength < 0 || jsonLength > packet.length) {
                throw new IOException("Serverliste: unmögliche Textlänge.");
            }
            byte[] json = new byte[jsonLength];
            p.readFully(json);
            long millis = (System.nanoTime() - start) / 1_000_000;
            return parse(new String(json, StandardCharsets.UTF_8), millis);
        }
    }

    static Result parse(String text, long millis) throws IOException {
        Json.Value v;
        try {
            v = Json.parse(text, 16);
        } catch (Json.JsonException e) {
            throw new IOException("Serverliste: ungültiges JSON (" + e.getMessage() + ").", e);
        }
        if (!(v instanceof Json.Obj root)) {
            throw new IOException("Serverliste: kein JSON-Objekt.");
        }
        String version = "";
        if (root.get("version") instanceof Json.Obj ver && ver.get("name") instanceof Json.Str name) {
            version = name.value();
        }
        int online = 0;
        int max = 0;
        List<String> sample = new ArrayList<>();
        if (root.get("players") instanceof Json.Obj players) {
            online = intOf(players.get("online"));
            max = intOf(players.get("max"));
            if (players.get("sample") instanceof Json.Arr arr) {
                for (Json.Value item : arr.items()) {
                    if (item instanceof Json.Obj o && o.get("name") instanceof Json.Str n) {
                        sample.add(n.value());
                    }
                }
            }
        }
        return new Result(version, online, max, List.copyOf(sample), millis);
    }

    private static int intOf(Json.Value v) {
        if (v instanceof Json.Num n) {
            long l = n.exactLong().orElse(0);
            return (int) Math.max(0, Math.min(Integer.MAX_VALUE, l));
        }
        return 0;
    }

    private static void frame(OutputStream out, byte[] payload) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        writeVarInt(b, payload.length);
        b.write(payload);
        out.write(b.toByteArray());
        out.flush();
    }

    static void writeVarInt(ByteArrayOutputStream out, int value) {
        int v = value;
        while (true) {
            if ((v & ~0x7F) == 0) {
                out.write(v);
                return;
            }
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
    }

    static int readVarInt(DataInputStream in) throws IOException {
        int value = 0;
        for (int i = 0; i < 5; i++) {
            int b = in.readUnsignedByte();
            value |= (b & 0x7F) << (7 * i);
            if ((b & 0x80) == 0) {
                return value;
            }
        }
        throw new IOException("Serverliste: VarInt zu lang.");
    }
}
