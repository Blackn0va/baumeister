package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Rechnerwerte aus /proc und /sys – ohne fremde Prozesse zu sehen (die Unit setzt ProtectProc=invisible).
 *
 * CPU-Last und Netzdurchsatz sind Differenzen zwischen zwei Messungen; {@link #sample()} läuft deshalb im Takt
 * (Dashboard: alle 5 s) und hält die letzten {@link #HISTORY} Punkte für die Verlaufskurven der Seite (= 30 min).
 * Lesen von /proc kostet je Takt unter 1 ms; gemessen wird nur, solange der Dienst läuft.
 *
 * Unter Windows (Tests, Probelauf) fehlen /proc und /sys: Dann bleiben die Werte -1 und die Seite zeigt „–“.
 *
 * Threads: sample() aus EINEM Takt-Thread; snapshot() von beliebigen Threads (synchronized).
 * Fehler: keine nach außen – ein fehlender Wert ist -1.
 */
final class HostStats {

    static final int HISTORY = 360;

    record CpuTimes(long busy, long total) {
    }

    record Point(long epochMillis, double cpu, double memory, double rxPerSec, double txPerSec) {
    }

    private final Path proc;
    private final Path sys;
    private final List<Path> disks;
    private final Deque<Point> history = new ArrayDeque<>();
    private CpuTimes lastCpu;
    private long[] lastNet;
    private long lastNetMillis;
    private double cpu = -1;
    private double rx = -1;
    private double tx = -1;

    HostStats(Path proc, Path sys, List<Path> disks) {
        this.proc = proc;
        this.sys = sys;
        this.disks = List.copyOf(disks);
    }

    synchronized void sample(long nowMillis) {
        CpuTimes c = readCpu();
        if (c != null && lastCpu != null && c.total > lastCpu.total) {
            cpu = 100.0 * (c.busy - lastCpu.busy) / (c.total - lastCpu.total);
        }
        if (c != null) {
            lastCpu = c;
        }
        long[] net = readNet();
        if (net != null && lastNet != null && nowMillis > lastNetMillis) {
            double seconds = (nowMillis - lastNetMillis) / 1000.0;
            rx = Math.max(0, (net[0] - lastNet[0]) / seconds);
            tx = Math.max(0, (net[1] - lastNet[1]) / seconds);
        }
        if (net != null) {
            lastNet = net;
            lastNetMillis = nowMillis;
        }
        Map<String, Long> mem = meminfo();
        double memPercent = -1;
        Long total = mem.get("MemTotal");
        Long avail = mem.get("MemAvailable");
        if (total != null && avail != null && total > 0) {
            memPercent = 100.0 * (total - avail) / total;
        }
        history.addLast(new Point(nowMillis, round1(cpu), round1(memPercent), Math.round(rx), Math.round(tx)));
        while (history.size() > HISTORY) {
            history.removeFirst();
        }
    }

    /** Alles für die Übersicht, als JSON-fähige Map. */
    synchronized Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rechnername", firstLine(proc.resolve("sys/kernel/hostname")));
        m.put("kernel", firstLine(proc.resolve("sys/kernel/osrelease")));
        m.put("system", osName());
        m.put("laufzeit_s", uptimeSeconds());
        m.put("last", loadavg());
        m.put("kerne", Runtime.getRuntime().availableProcessors());
        m.put("cpu_prozent", round1(cpu));
        Map<String, Long> mem = meminfo();
        m.put("ram_gesamt", kib(mem.get("MemTotal")));
        m.put("ram_verfügbar", kib(mem.get("MemAvailable")));
        m.put("swap_gesamt", kib(mem.get("SwapTotal")));
        m.put("swap_frei", kib(mem.get("SwapFree")));
        m.put("netz_rx_s", Math.round(rx));
        m.put("netz_tx_s", Math.round(tx));
        m.put("temperaturen", temperatures());
        m.put("platten", diskInfo());
        List<Object> h = new ArrayList<>(history.size());
        for (Point p : history) {
            h.add(List.of(p.epochMillis, p.cpu, p.memory, p.rxPerSec, p.txPerSec));
        }
        m.put("verlauf", h);
        return m;
    }

    // ---------------------------------------------------------------- Parser (paketprivat für Tests)

    static CpuTimes parseCpu(String statFirstLine) {
        if (statFirstLine == null || !statFirstLine.startsWith("cpu ")) {
            return null;
        }
        String[] f = statFirstLine.trim().split("\\s+");
        long total = 0;
        long idle = 0;
        // user nice system idle iowait irq softirq steal (guest/guest_nice sind in user/nice schon enthalten)
        for (int i = 1; i < f.length && i <= 8; i++) {
            long v = Long.parseLong(f[i]);
            total += v;
            if (i == 4 || i == 5) {
                idle += v;
            }
        }
        return new CpuTimes(total - idle, total);
    }

    static Map<String, Long> parseMeminfo(List<String> lines) {
        Map<String, Long> m = new LinkedHashMap<>();
        for (String line : lines) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String[] rest = line.substring(colon + 1).trim().split("\\s+");
            try {
                m.put(line.substring(0, colon), Long.parseLong(rest[0]));
            } catch (NumberFormatException e) {
                // Zeile ohne Zahl (gibt es in meminfo nicht, aber fremde Kernel): überspringen, kein Wert.
                continue;
            }
        }
        return m;
    }

    /** Summe empfangen/gesendet aller Schnittstellen außer lo, aus /proc/net/dev. */
    static long[] parseNetDev(List<String> lines) {
        long rxSum = 0;
        long txSum = 0;
        for (String line : lines) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String name = line.substring(0, colon).trim();
            if (name.equals("lo")) {
                continue;
            }
            String[] f = line.substring(colon + 1).trim().split("\\s+");
            if (f.length < 9) {
                continue;
            }
            rxSum += Long.parseLong(f[0]);
            txSum += Long.parseLong(f[8]);
        }
        return new long[] {rxSum, txSum};
    }

    // ---------------------------------------------------------------- Lesen

    private CpuTimes readCpu() {
        try {
            List<String> lines = Files.readAllLines(proc.resolve("stat"), StandardCharsets.UTF_8);
            return lines.isEmpty() ? null : parseCpu(lines.get(0));
        } catch (IOException | RuntimeException e) {
            return null; // kein /proc (Windows) oder fremdes Format: Wert bleibt -1
        }
    }

    private long[] readNet() {
        try {
            return parseNetDev(Files.readAllLines(proc.resolve("net/dev"), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return null; // kein /proc: kein Durchsatz
        }
    }

    private Map<String, Long> meminfo() {
        try {
            return parseMeminfo(Files.readAllLines(proc.resolve("meminfo"), StandardCharsets.UTF_8));
        } catch (IOException e) {
            return Map.of(); // kein /proc
        }
    }

    private long uptimeSeconds() {
        String s = firstLine(proc.resolve("uptime"));
        if (s.isEmpty()) {
            return -1;
        }
        try {
            return (long) Double.parseDouble(s.split("\\s+")[0]);
        } catch (NumberFormatException e) {
            return -1; // fremdes Format
        }
    }

    private List<Object> loadavg() {
        String s = firstLine(proc.resolve("loadavg"));
        List<Object> l = new ArrayList<>();
        if (!s.isEmpty()) {
            String[] f = s.split("\\s+");
            for (int i = 0; i < 3 && i < f.length; i++) {
                try {
                    l.add(Double.parseDouble(f[i]));
                } catch (NumberFormatException e) {
                    l.add(null); // fremdes Format: einzelner Wert fehlt
                }
            }
        }
        return l;
    }

    private String osName() {
        for (Path p : List.of(Path.of("/etc/os-release"), Path.of("/usr/lib/os-release"))) {
            try {
                for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                    if (line.startsWith("PRETTY_NAME=")) {
                        return line.substring(12).replace("\"", "");
                    }
                }
            } catch (IOException e) {
                continue; // nächste Fundstelle
            }
        }
        return System.getProperty("os.name", "");
    }

    private List<Object> temperatures() {
        List<Object> out = new ArrayList<>();
        Path zones = sys.resolve("class/thermal");
        if (!Files.isDirectory(zones)) {
            return out;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(zones, "thermal_zone*")) {
            for (Path z : ds) {
                String type = firstLine(z.resolve("type"));
                String temp = firstLine(z.resolve("temp"));
                if (temp.isEmpty()) {
                    continue;
                }
                try {
                    out.add(Map.of("name", type, "grad", Long.parseLong(temp) / 1000.0));
                } catch (NumberFormatException e) {
                    continue; // Zone ohne Messwert
                }
            }
        } catch (IOException e) {
            return out; // /sys nicht lesbar: keine Temperaturen
        }
        return out;
    }

    private List<Object> diskInfo() {
        List<Object> out = new ArrayList<>();
        for (Path d : disks) {
            try {
                FileStore fs = Files.getFileStore(d);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("pfad", d.toString().replace('\\', '/'));
                m.put("gesamt", fs.getTotalSpace());
                m.put("frei", fs.getUsableSpace());
                out.add(m);
            } catch (IOException e) {
                continue; // Einhängepunkt fehlt (z. B. NVMe ab): nicht anzeigen statt falscher Zahl
            }
        }
        return out;
    }

    private static long kib(Long v) {
        return v == null ? -1 : v * 1024;
    }

    private static double round1(double v) {
        return v < 0 ? -1 : Math.round(v * 10) / 10.0;
    }

    static String firstLine(Path p) {
        try {
            List<String> l = Files.readAllLines(p, StandardCharsets.UTF_8);
            return l.isEmpty() ? "" : l.get(0).trim();
        } catch (IOException | RuntimeException e) {
            return ""; // fehlt oder nicht lesbar
        }
    }
}
