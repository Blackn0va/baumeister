package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.io.Reader;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * Konfiguration aus dashboard.properties (Vorlage: dashboard/deploy/dashboard.properties.beispiel).
 *
 * Geheimnisse (TLS-Schlüsselpasswort, RCON-Passwort) stehen nie in der Datei selbst, sondern als
 * {@code credential:<name>} – systemd legt sie per LoadCredential in $CREDENTIALS_DIRECTORY, lesbar nur für den Dienst
 * (wie beim Relay). Ein Wert {@code datei:<pfad>} liest eine Datei, für Probeläufe ohne systemd.
 *
 * Fail-closed: Unbekannte Schlüssel, fehlende Geheimnisse oder „tls=nein“ auf einer Adresse außerhalb von localhost
 * sind ein Startfehler ({@link IllegalArgumentException} mit deutschem Text) – lieber kein Dashboard als eines, das
 * das Passwort unverschlüsselt durchs WLAN schickt (ASVS V9.1.1).
 *
 * Threads: unveränderlich nach dem Laden.
 */
record DashboardConfig(
        String address,
        int port,
        boolean tls,
        Path keystore,
        char[] keystorePassword,
        Path accessFile,
        Path minecraftDir,
        int minecraftPort,
        int rconPort,
        String rconPassword,
        Path helperSocket,
        Path relayStatus,
        List<String> units,
        List<Path> disks,
        Duration sessionIdle,
        Duration sessionMax,
        String claudeUrl,
        String claudeToken,
        String relayLocal,
        String fidoName) {

    static final Pattern UNIT = Pattern.compile("[a-z0-9][a-z0-9@._-]{0,80}\\.(service|timer|socket)");
    private static final List<String> KEYS = List.of("adresse", "port", "tls", "tls.schlüssel", "tls.passwort",
            "zugang", "minecraft.ordner", "minecraft.port", "rcon.port", "rcon.passwort", "helfer", "relay.status",
            "dienste", "platten", "sitzung.leerlauf.minuten", "sitzung.höchstens.stunden", "claude.adresse",
            "claude.zugang", "relay.lokal", "fido.name");

    static DashboardConfig load(Path file) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        return from(p, System.getenv("CREDENTIALS_DIRECTORY"));
    }

    static DashboardConfig from(Properties p, String credentialsDir) throws IOException {
        for (String key : p.stringPropertyNames()) {
            if (!KEYS.contains(key)) {
                throw new IllegalArgumentException("Unbekannter Schlüssel in der Konfiguration: " + key);
            }
        }
        String address = p.getProperty("adresse", "0.0.0.0").strip();
        int port = intIn(p, "port", 8443, 1, 65535);
        boolean tls = yes(p.getProperty("tls", "ja"), "tls");
        if (!tls && !loopback(address)) {
            throw new IllegalArgumentException("tls=nein ist nur auf 127.0.0.1/::1 erlaubt, nicht auf " + address
                    + " – das Passwort ginge sonst unverschlüsselt durchs Netz.");
        }
        Path keystore = null;
        char[] keystorePassword = null;
        if (tls) {
            String ks = required(p, "tls.schlüssel");
            keystore = ks.startsWith("credential:") ? credentialPath(credentialsDir, ks.substring(11)) : Path.of(ks);
            keystorePassword = secret(required(p, "tls.passwort"), credentialsDir).toCharArray();
        }
        String rconRaw = p.getProperty("rcon.passwort", "").strip();
        String rconPassword = rconRaw.isEmpty() ? "" : secret(rconRaw, credentialsDir);
        List<String> units = new ArrayList<>();
        for (String u : p.getProperty("dienste", "minecraft.service,baumeister-relay.service,"
                + "baumeister-dashboard.service,minecraft-backup.timer,minecraft-backup.service,ssh.service")
                .split(",")) {
            String s = u.strip();
            if (s.isEmpty()) {
                continue;
            }
            if (!UNIT.matcher(s).matches()) {
                throw new IllegalArgumentException("Ungültiger Dienstname in dienste: " + s);
            }
            units.add(s);
        }
        List<Path> disks = new ArrayList<>();
        for (String d : p.getProperty("platten", "/").split(",")) {
            if (!d.isBlank()) {
                disks.add(Path.of(d.strip()));
            }
        }
        return new DashboardConfig(address, port, tls, keystore, keystorePassword,
                Path.of(p.getProperty("zugang", "/var/lib/baumeister-dashboard/zugang").strip()),
                Path.of(p.getProperty("minecraft.ordner", "/srv/minecraft").strip()),
                intIn(p, "minecraft.port", 25565, 1, 65535),
                intIn(p, "rcon.port", 25575, 1, 65535),
                rconPassword,
                Path.of(p.getProperty("helfer", "/run/baumeister-dashboard-helfer.sock").strip()),
                Path.of(p.getProperty("relay.status", "/run/baumeister-relay/status").strip()),
                List.copyOf(units), List.copyOf(disks),
                Duration.ofMinutes(intIn(p, "sitzung.leerlauf.minuten", 30, 1, 240)),
                Duration.ofHours(intIn(p, "sitzung.höchstens.stunden", 12, 1, 72)),
                loopbackUrl(p.getProperty("claude.adresse", "http://127.0.0.1:18090")),
                optionalSecret(p.getProperty("claude.zugang", ""), credentialsDir),
                loopbackUrl(p.getProperty("relay.lokal", "http://127.0.0.1:18080")),
                fidoName(p.getProperty("fido.name")));
    }

    /**
     * Name, unter dem das Dashboard für Sicherheitsschlüssel (WebAuthn) erreichbar ist – die RP-ID (2026-12-08).
     * Ohne Angabe der Rechnername (dev01). Keine IP: Browser verweigern WebAuthn auf IP-Adressen. Leer = aus.
     * Wer den Namen später ändert, macht alle registrierten Schlüssel unbrauchbar (sie sind an den Namen gebunden).
     */
    static String fidoName(String configured) {
        String n = configured;
        if (n == null) {
            try {
                n = java.net.InetAddress.getLocalHost().getHostName();
            } catch (java.net.UnknownHostException e) {
                return "";
            }
        }
        n = n.strip().toLowerCase(java.util.Locale.ROOT);
        if (n.isEmpty()) {
            return "";
        }
        if (!Fido.RP_ID.matcher(n).matches() || n.matches("[0-9.]+")) {
            if (configured == null) {
                return ""; // Rechnername taugt nicht (z. B. IP): Schlüssel aus, statt den Start zu verhindern
            }
            throw new IllegalArgumentException("fido.name muss ein Rechnername sein (keine IP): " + configured);
        }
        return n;
    }

    /**
     * Claude-Anbindung und Relay nur über localhost: Das Zugangszeichen soll nie über das Netz gehen, und eine
     * Konfiguration, die auf einen fremden Rechner zeigt, wäre ein Weg, Fragen des Admins umzuleiten.
     */
    static String loopbackUrl(String url) {
        java.net.URI u = java.net.URI.create(url.strip());
        if (!"http".equals(u.getScheme()) || u.getHost() == null || !loopback(u.getHost()) || u.getPort() < 1
                || (u.getPath() != null && !u.getPath().isEmpty())) {
            throw new IllegalArgumentException("Nur http://127.0.0.1:<port> erlaubt: " + url);
        }
        return "http://" + u.getHost() + ":" + u.getPort();
    }

    /** Leer = Funktion aus (keine Claude-Anbindung); sonst wie {@link #secret}, fehlende Datei = aus. */
    private static String optionalSecret(String value, String credentialsDir) throws IOException {
        String v = value.strip();
        if (v.isEmpty()) {
            return "";
        }
        if (v.startsWith("credential:") && (credentialsDir == null
                || !Files.exists(credentialPath(credentialsDir, v.substring(11))))) {
            return "";
        }
        return secret(v, credentialsDir);
    }

    private static String required(Properties p, String key) {
        String v = p.getProperty(key, "").strip();
        if (v.isEmpty()) {
            throw new IllegalArgumentException("Pflichtschlüssel fehlt in der Konfiguration: " + key);
        }
        return v;
    }

    private static int intIn(Properties p, String key, int def, int min, int max) {
        String v = p.getProperty(key);
        if (v == null || v.isBlank()) {
            return def;
        }
        try {
            int n = Integer.parseInt(v.strip());
            if (n < min || n > max) {
                throw new IllegalArgumentException(key + " muss zwischen " + min + " und " + max + " liegen.");
            }
            return n;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " ist keine Zahl: " + v, e);
        }
    }

    private static boolean yes(String v, String key) {
        return switch (v.strip()) {
            case "ja" -> true;
            case "nein" -> false;
            default -> throw new IllegalArgumentException(key + " muss „ja“ oder „nein“ sein.");
        };
    }

    static boolean loopback(String address) {
        try {
            return InetAddress.getByName(address).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false; // unauflösbar: nicht als localhost werten (fail-closed)
        }
    }

    private static Path credentialPath(String dir, String name) {
        if (dir == null || dir.isEmpty()) {
            throw new IllegalArgumentException("credential:" + name + " braucht $CREDENTIALS_DIRECTORY (systemd "
                    + "LoadCredential) – außerhalb von systemd datei:<pfad> nehmen.");
        }
        if (!name.matches("[A-Za-z0-9._-]{1,64}") || name.contains("..")) {
            throw new IllegalArgumentException("Ungültiger Credential-Name: " + name);
        }
        return Path.of(dir, name);
    }

    private static String secret(String value, String credentialsDir) throws IOException {
        Path file;
        if (value.startsWith("credential:")) {
            file = credentialPath(credentialsDir, value.substring(11));
        } else if (value.startsWith("datei:")) {
            file = Path.of(value.substring(6));
        } else {
            throw new IllegalArgumentException("Geheimnisse nur als credential:<name> oder datei:<pfad>, nie im "
                    + "Klartext in der Konfiguration.");
        }
        String s = Files.readString(file, StandardCharsets.UTF_8).strip();
        if (s.isEmpty()) {
            throw new IllegalArgumentException("Geheimnis ist leer: " + file.getFileName());
        }
        return s;
    }
}
