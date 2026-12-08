package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Kommen Spieler aus dem Internet auf den Server? (2026-12-08, Wunsch: „sicherstellen, dass Menschen aus dem Internet
 * beitreten können“.)
 *
 * Ohne fremden Dienst: Die öffentliche IPv4 fragt das Dashboard die FRITZ!Box selbst (UPnP-IGD, nur im Heimnetz,
 * GetExternalIPAddress), dann einen Server-List-Ping an genau diese Adresse – die Box nimmt dafür den Weg über ihre
 * Portfreigabe (NAT-Loopback). Dazu: Zeigt der DDNS-Name (mods.download.adresse aus der Plugin-Konfiguration) auf diese
 * Adresse? Gemessen 2026-12-08: echte IPv4 (kein DS-Lite), Ping über Adresse und Namen antwortet.
 *
 * Grenze: Das ist der Weg aus dem Heimnetz durch die Box, kein Test von einem fremden Netz – eine Sperre beim Anbieter
 * sähe man so nicht. Die Router-Adresse steht nirgends fest im Code, sondern kommt aus der Routing-Tabelle
 * (/proc/net/route, Standardroute).
 *
 * Ergebnis 10 min zwischengespeichert. Threads: synchronized. Fehler: werden zu Feldern (ok=false, grund), nie geworfen.
 */
final class Aussen {

    static final long TTL_MS = 10 * 60_000L;
    private static final Pattern EXT = Pattern.compile("<NewExternalIPAddress>([^<]*)<");
    private static final Logger LOG = Logger.getLogger("dashboard");

    private final Clock clock;
    private final Path route;
    private final int port;
    private final Supplier<String> ddnsName;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private Map<String, Object> cached;
    private long until;

    Aussen(Clock clock, Path procNetRoute, int minecraftPort, Supplier<String> ddnsName) {
        this.clock = clock;
        this.route = procNetRoute;
        this.port = minecraftPort;
        this.ddnsName = ddnsName;
    }

    synchronized Map<String, Object> status(boolean fresh) {
        long now = clock.millis();
        if (!fresh && cached != null && now < until) {
            return cached;
        }
        cached = measure();
        cached.put("geprüft_ms", now);
        until = now + TTL_MS;
        return cached;
    }

    private Map<String, Object> measure() {
        Map<String, Object> m = new LinkedHashMap<>();
        String name = ddnsName.get();
        m.put("name", name == null ? "" : name);
        m.put("port", port);
        String gw = gateway(route);
        if (gw == null) {
            m.put("ok", false);
            m.put("grund", "Keine Standardroute – Router unbekannt.");
            return m;
        }
        String ip;
        try {
            ip = externalIp(gw);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            m.put("ok", false);
            m.put("grund", "Router gibt keine öffentliche Adresse (UPnP in der FRITZ!Box aus?).");
            return m;
        }
        m.put("öffentlich", ip);
        boolean real = publicV4(ip);
        m.put("echte_ipv4", real);
        if (!real) {
            m.put("ok", false);
            m.put("grund", "Keine echte öffentliche IPv4 (DS-Lite/CGNAT) – von außen nur über IPv6 oder einen Tunnel.");
            return m;
        }
        try {
            ServerPing.Result r = ServerPing.ping(ip, port, Duration.ofSeconds(4));
            m.put("portfreigabe", true);
            m.put("antwort", r.version() + ", " + r.online() + " online");
        } catch (IOException e) {
            m.put("portfreigabe", false);
            m.put("grund", "Über die öffentliche Adresse keine Antwort – Portfreigabe " + port + " in der FRITZ!Box?");
        }
        if (name != null && !name.isBlank()) {
            try {
                boolean match = false;
                for (InetAddress a : InetAddress.getAllByName(name)) {
                    match |= a.getHostAddress().equals(ip);
                }
                m.put("name_passt", match);
            } catch (IOException e) {
                m.put("name_passt", false);
            }
        }
        boolean ok = Boolean.TRUE.equals(m.get("portfreigabe")) && !Boolean.FALSE.equals(m.get("name_passt"));
        m.put("ok", ok);
        if (ok) {
            m.put("grund", "");
        } else if (Boolean.FALSE.equals(m.get("name_passt")) && !m.containsKey("grund")) {
            m.put("grund", "Der Name " + name + " zeigt nicht auf die aktuelle Adresse (DDNS-Aktualisierung?).");
        }
        LOG.fine("dashboard | aussen | ok=" + ok);
        return m;
    }

    /** Standardroute aus /proc/net/route (Gateway als Hex, little endian). Rein, testbar. */
    static String gateway(Path procNetRoute) {
        try {
            for (String line : Files.readAllLines(procNetRoute, StandardCharsets.US_ASCII)) {
                String[] f = line.trim().split("\\s+");
                if (f.length > 3 && f[1].equals("00000000") && !f[2].equals("00000000")) {
                    long g = Long.parseLong(f[2], 16);
                    return (g & 0xff) + "." + ((g >> 8) & 0xff) + "." + ((g >> 16) & 0xff) + "." + ((g >> 24) & 0xff);
                }
            }
        } catch (IOException | NumberFormatException e) {
            LOG.fine("dashboard | aussen_route_unlesbar");
        }
        return null;
    }

    /** Öffentlich und nicht CGNAT (100.64/10), nicht privat. Rein, testbar. */
    static boolean publicV4(String ip) {
        Matcher m = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})").matcher(ip == null ? "" : ip);
        if (!m.matches()) {
            return false;
        }
        int a = Integer.parseInt(m.group(1));
        int b = Integer.parseInt(m.group(2));
        return !(a == 10 || a == 127 || a == 0 || a >= 224 || (a == 100 && b >= 64 && b <= 127)
                || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168) || (a == 169 && b == 254));
    }

    private String externalIp(String gateway) throws IOException, InterruptedException {
        String svc = "urn:schemas-upnp-org:service:WANIPConnection:1";
        String body = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:GetExternalIPAddress "
                + "xmlns:u=\"" + svc + "\"/></s:Body></s:Envelope>";
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://" + gateway
                + ":49000/igdupnp/control/WANIPConn1")).timeout(Duration.ofSeconds(4))
                .header("Content-Type", "text/xml; charset=\"utf-8\"")
                .header("SOAPAction", "\"" + svc + "#GetExternalIPAddress\"")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        Matcher m = EXT.matcher(r.body());
        if (r.statusCode() != 200 || !m.find() || m.group(1).isBlank()) {
            throw new IOException("keine Adresse");
        }
        return m.group(1).strip();
    }
}
