package com.blackn0va.baumeister.dashboard;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * RCON-Client (Source-RCON, wie ihn Minecraft spricht) für die Konsole des Dashboards.
 *
 * Vorher: dev01 hatte keine Konsole und kein RCON – vor einem Neustart ließ sich im Spiel nichts ankündigen
 * (Gedaechtnis.md). Jetzt hält das Dashboard EINE Verbindung zu 127.0.0.1 offen. Grund für die stehende Verbindung:
 * Paper schreibt je RCON-Verbindung „Thread RCON Client … started/shutting down“ ins Log; eine Verbindung je Abfrage
 * füllte latest.log alle paar Sekunden mit zwei Zeilen.
 *
 * Lange Antworten teilt der Server in mehrere Pakete (je höchstens 4096 Byte Nutzlast). Das Ende erkennt der Client
 * an einem Teil unter 4096 Byte; ist ein Teil genau 4096 Byte lang, wartet er kurz ({@link #MORE_WAIT_MS}) auf einen
 * weiteren.
 * Vorher (bis 2026-12-06, live auf dev01 gemessen): Hinter jeden Befehl ging ein zweites „Marker“-Paket, dessen Echo
 * das Ende anzeigen sollte – der übliche Trick bei Source-RCON. Minecraft liest aber je read() genau EIN Paket und
 * trennt die Verbindung, wenn der gelesene Puffer länger ist als dieses Paket (RconClient: Länge ≠ gelesene Bytes − 4).
 * Kamen Befehl und Marker im selben TCP-Segment an, war die Verbindung weg: „list“ ging, „tps“ danach nicht, und
 * latest.log füllte sich mit „RCON Client … started/shutting down“. Wer den Marker zurückholt, bekommt das wieder.
 *
 * Threads: alle Methoden synchronized – ein Befehl nach dem anderen auf der einen Verbindung.
 * Fehler: IOException mit deutschem Text; nach einem Fehler wird die Verbindung verworfen und beim nächsten Befehl
 * neu aufgebaut. Das Passwort steht nie in einer Meldung.
 */
final class Rcon implements Closeable {

    static final int TYPE_RESPONSE = 0;
    static final int TYPE_COMMAND = 2;
    static final int TYPE_AUTH = 3;
    /** Minecraft lehnt längere Befehle ab (Paketgrenze 1460 Byte, abzüglich Kopf). */
    static final int MAX_COMMAND_BYTES = 1446;
    /** Größter Teil einer Antwort; ein kürzerer ist der letzte. */
    static final int MAX_PART = 4096;
    /** Wartezeit auf einen weiteren Teil nach einem Teil von genau {@link #MAX_PART} Byte. */
    static final int MORE_WAIT_MS = 250;
    /** Höchstens so viel Antwort sammeln; „/help“ ist das längste Übliche (~10 KiB). */
    static final int MAX_RESPONSE_BYTES = 256 * 1024;

    private final String host;
    private final int port;
    private final String password;
    private final Duration timeout;
    private Socket socket;
    private DataInputStream in;
    private OutputStream out;
    private int nextId = 1;

    Rcon(String host, int port, String password, Duration timeout) {
        this.host = host;
        this.port = port;
        this.password = password;
        this.timeout = timeout;
    }

    boolean configured() {
        return password != null && !password.isEmpty() && port > 0;
    }

    /** Befehl ohne führenden Schrägstrich ausführen und die Antwort ohne Farbcodes zurückgeben. */
    synchronized String command(String command) throws IOException {
        if (!configured()) {
            throw new IOException("RCON ist nicht eingerichtet (kein Passwort in der Konfiguration).");
        }
        byte[] body = command.getBytes(StandardCharsets.UTF_8);
        if (body.length == 0 || body.length > MAX_COMMAND_BYTES) {
            throw new IOException("Befehl leer oder länger als " + MAX_COMMAND_BYTES + " Byte.");
        }
        // Ein Versuch mit der stehenden Verbindung, bei Fehler EIN neuer Aufbau: Nach einem Neustart des Servers ist
        // die alte Verbindung tot, das merkt man erst beim Schreiben.
        try {
            ensureOpen();
            return stripColors(exchange(body));
        } catch (IOException first) {
            closeQuietly();
            ensureOpen();
            try {
                return stripColors(exchange(body));
            } catch (IOException second) {
                closeQuietly();
                throw second;
            }
        }
    }

    private void ensureOpen() throws IOException {
        if (socket != null && !socket.isClosed()) {
            return;
        }
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), (int) timeout.toMillis());
            s.setSoTimeout((int) timeout.toMillis());
            s.setTcpNoDelay(true);
            DataInputStream din = new DataInputStream(s.getInputStream());
            OutputStream dout = s.getOutputStream();
            int id = nextId();
            write(dout, id, TYPE_AUTH, password.getBytes(StandardCharsets.UTF_8));
            // Minecraft schickt vor der Auth-Antwort nichts weiter; Kennung -1 = falsches Passwort.
            Packet p = read(din);
            if (p.id == -1) {
                throw new IOException("RCON lehnt das Passwort ab.");
            }
            if (p.id != id) {
                throw new IOException("RCON antwortet mit fremder Kennung bei der Anmeldung.");
            }
            socket = s;
            in = din;
            out = dout;
        } catch (IOException e) {
            s.close();
            throw new IOException("RCON nicht erreichbar (" + host + ":" + port + "): " + e.getMessage(), e);
        }
    }

    private String exchange(byte[] body) throws IOException {
        int id = nextId();
        write(out, id, TYPE_COMMAND, body);
        ByteArrayOutputStream collected = new ByteArrayOutputStream();
        Packet p = read(in);
        while (true) {
            if (p.id != id) {
                throw new IOException("RCON antwortet mit fremder Kennung.");
            }
            if (collected.size() + p.body.length > MAX_RESPONSE_BYTES) {
                throw new IOException("RCON-Antwort zu lang.");
            }
            collected.write(p.body);
            if (p.body.length < MAX_PART) {
                return collected.toString(StandardCharsets.UTF_8);
            }
            // Genau 4096 Byte: Es kann ein weiterer Teil folgen – oder die Antwort war zufällig genau so lang.
            // Minecraft schreibt alle Teile direkt hintereinander; kommt in MORE_WAIT_MS nichts, war es der letzte.
            socket.setSoTimeout(MORE_WAIT_MS);
            try {
                p = read(in);
            } catch (SocketTimeoutException e) {
                return collected.toString(StandardCharsets.UTF_8);
            } finally {
                socket.setSoTimeout((int) timeout.toMillis());
            }
        }
    }

    private int nextId() {
        int id = nextId++;
        if (nextId > 1_000_000_000) {
            nextId = 1;
        }
        return id;
    }

    record Packet(int id, int type, byte[] body) {
    }

    static void write(OutputStream out, int id, int type, byte[] body) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + 4 + body.length + 2).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(4 + 4 + body.length + 2).putInt(id).putInt(type).put(body).put((byte) 0).put((byte) 0);
        out.write(b.array());
        out.flush();
    }

    static Packet read(InputStream input) throws IOException {
        DataInputStream din = input instanceof DataInputStream d ? d : new DataInputStream(input);
        byte[] head = new byte[4];
        try {
            din.readFully(head);
        } catch (EOFException e) {
            throw new IOException("RCON hat die Verbindung geschlossen.", e);
        }
        int length = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).getInt();
        if (length < 10 || length > 4096 + 10) {
            throw new IOException("RCON-Paket mit unmöglicher Länge " + length + ".");
        }
        byte[] rest = new byte[length];
        din.readFully(rest);
        ByteBuffer r = ByteBuffer.wrap(rest).order(ByteOrder.LITTLE_ENDIAN);
        int id = r.getInt();
        int type = r.getInt();
        byte[] body = new byte[length - 10];
        r.get(body);
        return new Packet(id, type, body);
    }

    /** Minecraft-Farbcodes (§ und das folgende Zeichen) entfernen; die Seite zeigt reinen Text. */
    static String stripColors(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '§') {
                i++;
                continue;
            }
            b.append(c);
        }
        return b.toString();
    }

    private void closeQuietly() {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException e) {
                // Verbindung ist ohnehin verloren; nichts weiter zu tun (bewusst ignoriert).
                socket = null;
            }
        }
        socket = null;
        in = null;
        out = null;
    }

    @Override
    public synchronized void close() {
        closeQuietly();
    }
}
