package com.blackn0va.baumeister.dashboard;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Die zwei Wege nach draußen, als Schnittstellen, damit die Tests sie ersetzen können.
 *
 * {@link Local}: Befehle, die der Dienstbenutzer selbst darf (systemctl show, journalctl über die Gruppe
 * systemd-journal, apt list). Argumente als Liste, nie über eine Shell – kein Einschleusen über Leerzeichen oder „;“.
 *
 * {@link Privileged}: alles, was root braucht, über den Helfer (dashboard/deploy/baumeister-dashboard-helfer). Der
 * Dienst kennt kein sudo und keine Capabilities; er schreibt eine Zeile wie „dienst restart minecraft“ in den
 * Unix-Socket, systemd startet je Verbindung den Helfer als root, und DER prüft die Zeile gegen seine feste Liste.
 * Die Prüfung hier ({@link #REQUEST}) ist nur die erste Schranke; maßgeblich ist die im Helfer (OWASP A01).
 *
 * Threads: zustandslos. Fehler: IOException mit deutschem Text.
 */
final class Commands {

    record Result(int exit, String output) {
        boolean ok() {
            return exit == 0;
        }
    }

    interface Local {
        Result run(List<String> argv, Duration timeout) throws IOException;
    }

    interface Privileged {
        default Result call(String request) throws IOException {
            return call(request, new byte[0]);
        }

        /** Mit Nutzlast hinter der Zeile (nur „konfig schreiben &lt;bytes&gt;“; der Helfer liest genau so viele Bytes). */
        Result call(String request, byte[] body) throws IOException;

        /**
         * Mit einer Datei als Nutzlast. Der echte Helfer streamt sie (ein Plugin-JAR soll nicht in den 48-MiB-Heap
         * des Dashboards); Test-Attrappen lesen sie einfach ein.
         */
        default Result callFile(String request, Path file) throws IOException {
            return call(request, Files.readAllBytes(file));
        }
    }

    /**
     * Zeilen an den Helfer: ein Befehlswort, danach bis zu vier Wörter aus Buchstaben, Ziffern und . _ + -
     * (Dateinamen von Plugins wie „Baumeister-0.2.0.jar“). Keine Leerzeichen in Wörtern, keine Shell-Zeichen.
     * Vorher nur Kleinbuchstaben – reichte, bis Plugin-Dateinamen dazukamen (2026-12-06).
     */
    // „-“ allein steht für „kein alter Dateiname“ (plugin einspielen, gleicher Name). Fehlte bis 2026-12-06 – live
    // gefunden: das Einspielen unter gleichem Dateinamen scheiterte mit „Ungültige Anfrage“.
    static final Pattern REQUEST = Pattern.compile("[a-z0-9-]{1,40}( (?:-|[A-Za-z0-9][A-Za-z0-9._+-]{0,79})){0,4}");
    static final int MAX_OUTPUT = 512 * 1024;

    private Commands() {
    }

    static Local processes() {
        return (argv, timeout) -> {
            ProcessBuilder pb = new ProcessBuilder(argv).redirectErrorStream(true);
            pb.environment().put("LC_ALL", "C.UTF-8");
            pb.environment().put("SYSTEMD_COLORS", "0");
            pb.environment().put("SYSTEMD_PAGER", "");
            Process p = pb.start();
            p.getOutputStream().close();
            byte[] out = readLimited(p.getInputStream());
            try {
                if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly();
                    throw new IOException(argv.get(0) + " antwortet nicht in " + timeout.toSeconds() + " s.");
                }
            } catch (InterruptedException e) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new IOException("Abgebrochen beim Warten auf " + argv.get(0) + ".", e);
            }
            return new Result(p.exitValue(), new String(out, StandardCharsets.UTF_8));
        };
    }

    /**
     * Helfer über den Unix-Socket. Antwortformat: Textzeilen, als letzte Zeile „#ende &lt;exitcode&gt;“. Fehlt die
     * Endzeile, ist der Helfer abgebrochen – dann gilt die Aktion als gescheitert (fail-closed), auch wenn sie
     * vielleicht doch lief.
     */
    static Privileged helper(Path socket) {
        return new Privileged() {
            @Override
            public Result call(String request, byte[] body) throws IOException {
                return send(socket, request, ch -> {
                    ByteBuffer payload = ByteBuffer.wrap(body);
                    while (payload.hasRemaining()) {
                        ch.write(payload);
                    }
                });
            }

            @Override
            public Result callFile(String request, Path file) throws IOException {
                return send(socket, request, ch -> {
                    try (java.nio.channels.FileChannel in = java.nio.channels.FileChannel.open(file)) {
                        long pos = 0;
                        long size = in.size();
                        while (pos < size) {
                            pos += in.transferTo(pos, size - pos, ch);
                        }
                    }
                });
            }
        };
    }

    private interface BodyWriter {
        void write(SocketChannel ch) throws IOException;
    }

    private static Result send(Path socket, String request, BodyWriter body) throws IOException {
        if (!REQUEST.matcher(request).matches()) {
            throw new IOException("Ungültige Anfrage an den Helfer.");
        }
        try (SocketChannel ch = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            ch.connect(UnixDomainSocketAddress.of(socket));
            ByteBuffer out = ByteBuffer.wrap((request + "\n").getBytes(StandardCharsets.US_ASCII));
            while (out.hasRemaining()) {
                ch.write(out);
            }
            body.write(ch);
            ch.shutdownOutput();
            byte[] raw = readLimited(Channels.newInputStream(ch));
            return parseHelperOutput(new String(raw, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IOException("Helfer nicht erreichbar (" + socket + "): " + e.getMessage(), e);
        }
    }

    static Result parseHelperOutput(String text) throws IOException {
        String t = text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
        int nl = t.lastIndexOf('\n');
        String last = nl < 0 ? t : t.substring(nl + 1);
        String body = nl < 0 ? "" : t.substring(0, nl);
        if (!last.startsWith("#ende ")) {
            throw new IOException("Helfer ohne Endzeile – Aktion gilt als gescheitert.");
        }
        try {
            return new Result(Integer.parseInt(last.substring(6).strip()), body);
        } catch (NumberFormatException e) {
            throw new IOException("Helfer mit kaputter Endzeile.", e);
        }
    }

    static byte[] readLimited(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (b.size() + n > MAX_OUTPUT) {
                b.write(buf, 0, MAX_OUTPUT - b.size());
                // Rest lesen und verwerfen, damit der Prozess nicht an einer vollen Pipe hängt.
                while (in.read(buf) >= 0) {
                    continue;
                }
                break;
            }
            b.write(buf, 0, n);
        }
        return b.toByteArray();
    }
}
