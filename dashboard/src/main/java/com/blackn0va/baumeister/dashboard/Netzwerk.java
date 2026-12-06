package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Netzwerkzeuge auf dev01 für die Arbeit an StreamWizard (Wunsch 2026-12-06: „Werkzeuge, die ich brauche, in Claude
 * eingehängt“): DNS auflösen, TLS-Zertifikat prüfen, HTTP-Antwort samt Sicherheitsköpfen prüfen, Port testen.
 *
 * Gebremst, weil jeder Aufruf von einer KI kommen kann: höchstens {@link #PER_MINUTE} Aufrufe je Minute insgesamt und
 * je Ziel höchstens einer alle {@link #SAME_HOST_SECONDS} s. Grund ist streamwizard.de: Eine Testserie hat dort die
 * eigene IP per fail2ban gesperrt (CLAUDE.md). Keine Weiterleitungen, keine Zugangsdaten in Adressen, Kennung
 * „baumeister-dashboard“ im User-Agent.
 *
 * Threads: Bremse synchronized, Prüfungen selbst ohne gemeinsamen Zustand. Fehler: Dashboard.UserError (Eingabe,
 * Bremse) – Netzfehler sind ein Ergebnis („nicht erreichbar“), keine Ausnahme.
 */
final class Netzwerk {

    static final int PER_MINUTE = 20;
    static final int SAME_HOST_SECONDS = 5;
    static final Pattern HOST = Pattern.compile("(?=.{1,253}$)([A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?\\.)*"
            + "[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?|\\[?[0-9a-fA-F:.]{2,45}]?");
    static final List<String> SECURITY_HEADERS = List.of("strict-transport-security", "content-security-policy",
            "x-content-type-options", "x-frame-options", "referrer-policy", "permissions-policy");

    private final Clock clock;
    private final Deque<Long> calls = new ArrayDeque<>();
    private final Map<String, Long> lastByHost = new HashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    Netzwerk(Clock clock) {
        this.clock = clock;
    }

    /** Bremse: wirft, wenn zu viel. Paketprivat für Tests. */
    synchronized void admit(String host) throws Dashboard.UserError {
        long now = clock.millis();
        while (!calls.isEmpty() && calls.peekFirst() < now - 60_000) {
            calls.removeFirst();
        }
        if (calls.size() >= PER_MINUTE) {
            throw new Dashboard.UserError(429, "Zu viele Netzprüfungen – höchstens " + PER_MINUTE + " je Minute.");
        }
        String h = host.toLowerCase(java.util.Locale.ROOT);
        Long last = lastByHost.get(h);
        if (last != null && now - last < SAME_HOST_SECONDS * 1000L) {
            throw new Dashboard.UserError(429, "Dasselbe Ziel höchstens alle " + SAME_HOST_SECONDS + " s (fail2ban).");
        }
        calls.addLast(now);
        lastByHost.put(h, now);
        if (lastByHost.size() > 500) {
            lastByHost.clear();
        }
    }

    static String host(String h) throws Dashboard.UserError {
        String v = h == null ? "" : h.strip();
        if (!HOST.matcher(v).matches()) {
            throw new Dashboard.UserError(400, "Ungültiger Rechnername oder IP.");
        }
        return v.startsWith("[") ? v.substring(1, v.length() - 1) : v;
    }

    Map<String, Object> dns(String name) throws Dashboard.UserError {
        String h = host(name);
        admit("dns:" + h);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", h);
        long t0 = System.nanoTime();
        try {
            List<String> v4 = new ArrayList<>();
            List<String> v6 = new ArrayList<>();
            for (InetAddress a : InetAddress.getAllByName(h)) {
                (a.getAddress().length == 4 ? v4 : v6).add(a.getHostAddress());
            }
            m.put("ipv4", v4);
            m.put("ipv6", v6);
        } catch (IOException e) {
            m.put("fehler", "nicht auflösbar: " + e.getMessage());
        }
        m.put("ms", (System.nanoTime() - t0) / 1_000_000);
        return m;
    }

    Map<String, Object> port(String host, int port) throws Dashboard.UserError {
        String h = host(host);
        if (port < 1 || port > 65535) {
            throw new Dashboard.UserError(400, "Port 1–65535.");
        }
        admit(h + ":" + port);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ziel", h + ":" + port);
        long t0 = System.nanoTime();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(h, port), 3000);
            m.put("offen", true);
        } catch (java.net.SocketTimeoutException e) {
            m.put("offen", false);
            m.put("grund", "keine Antwort in 3 s (Firewall verwirft?)");
        } catch (IOException e) {
            m.put("offen", false);
            m.put("grund", e.getMessage());
        }
        m.put("ms", (System.nanoTime() - t0) / 1_000_000);
        return m;
    }

    Map<String, Object> tls(String host, int port) throws Dashboard.UserError {
        String h = host(host);
        int p = port <= 0 ? 443 : port;
        admit("tls:" + h + ":" + p);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ziel", h + ":" + p);
        try {
            SSLContext ctx = SSLContext.getDefault();
            try (SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket()) {
                s.connect(new InetSocketAddress(h, p), 5000);
                s.setSoTimeout(5000);
                s.startHandshake();
                m.put("gültig", true);
                describe(m, s);
            }
        } catch (javax.net.ssl.SSLException e) {
            // Ungültig (abgelaufen, falscher Name, eigene CA): trotzdem die Kette lesen, damit man sieht, warum.
            m.put("gültig", false);
            m.put("grund", e.getMessage());
            try {
                SSLContext any = SSLContext.getInstance("TLS");
                any.init(null, new TrustManager[] {new X509TrustManager() {
                    @Override
                    public void checkClientTrusted(X509Certificate[] c, String a) {
                        // nur lesen, nie vertrauen: die Verbindung transportiert nichts
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] c, String a) {
                        // nur lesen, nie vertrauen: die Verbindung transportiert nichts
                    }

                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                }}, null);
                try (SSLSocket s = (SSLSocket) any.getSocketFactory().createSocket()) {
                    s.connect(new InetSocketAddress(h, p), 5000);
                    s.setSoTimeout(5000);
                    s.startHandshake();
                    describe(m, s);
                }
            } catch (IOException | java.security.GeneralSecurityException e2) {
                m.put("kette", "nicht lesbar: " + e2.getMessage());
            }
        } catch (IOException | java.security.GeneralSecurityException e) {
            m.put("gültig", false);
            m.put("grund", "nicht erreichbar: " + e.getMessage());
        }
        return m;
    }

    private void describe(Map<String, Object> m, SSLSocket s) throws IOException {
        m.put("protokoll", s.getSession().getProtocol());
        m.put("chiffre", s.getSession().getCipherSuite());
        List<Object> chain = new ArrayList<>();
        for (Certificate c : s.getSession().getPeerCertificates()) {
            if (c instanceof X509Certificate x) {
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("für", x.getSubjectX500Principal().getName());
                e.put("von", x.getIssuerX500Principal().getName());
                e.put("bis", x.getNotAfter().toInstant().toString());
                e.put("tage", (x.getNotAfter().getTime() - clock.millis()) / 86_400_000L);
                try {
                    List<String> names = new ArrayList<>();
                    if (x.getSubjectAlternativeNames() != null) {
                        for (List<?> n : x.getSubjectAlternativeNames()) {
                            names.add(String.valueOf(n.get(1)));
                        }
                    }
                    if (!names.isEmpty()) {
                        e.put("namen", names);
                    }
                } catch (java.security.cert.CertificateParsingException ex) {
                    e.put("namen", "nicht lesbar");
                }
                chain.add(e);
            }
        }
        m.put("kette", chain);
    }

    Map<String, Object> http(String url) throws Dashboard.UserError {
        URI u = Erreichbarkeit.checkUrl(url);
        admit("http:" + u.getHost());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("url", u.toString());
        long t0 = System.nanoTime();
        try {
            HttpResponse<InputStream> r = http.send(HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(15))
                    .header("User-Agent", "baumeister-dashboard (Prüfung)").GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            long bytes;
            try (InputStream in = r.body()) {
                bytes = in.readNBytes(2 * 1024 * 1024).length;
            }
            m.put("status", r.statusCode());
            m.put("ms", (System.nanoTime() - t0) / 1_000_000);
            m.put("bytes", bytes);
            r.headers().firstValue("location").ifPresent(l -> m.put("weiterleitung", l));
            r.headers().firstValue("server").ifPresent(sv -> m.put("server", sv));
            r.headers().firstValue("content-type").ifPresent(ct -> m.put("typ", ct));
            Map<String, Object> sec = new LinkedHashMap<>();
            List<String> missing = new ArrayList<>();
            for (String h : SECURITY_HEADERS) {
                var v = r.headers().firstValue(h);
                if (v.isPresent()) {
                    sec.put(h, v.get().length() > 200 ? v.get().substring(0, 200) + "…" : v.get());
                } else {
                    missing.add(h);
                }
            }
            m.put("sicherheitsköpfe", sec);
            m.put("fehlende_köpfe", missing);
            r.sslSession().ifPresent(ss -> m.put("tls", ss.getProtocol()));
        } catch (IOException e) {
            m.put("status", 0);
            m.put("fehler", e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            m.put("fehler", "abgebrochen");
        }
        return m;
    }
}
