package com.blackn0va.baumeister.dashboard;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ampeln für „Heute auf dev01“ (2026-12-13, Ausbau „Übersicht“): je Bereich gut / warn / schlecht / grau (unbekannt)
 * mit einem Satz und der Seite, auf der man nachsieht, dazu eine Gesamtampel.
 *
 * Warum eigene Klasse: Vorher stand jede Zahl für sich (CPU 34 %, TPS 19,8, 1 Alarm …) – ob man etwas tun muss,
 * musste man selbst zusammensetzen. Die Schwellen folgen denen der Automatik (tps_unter, platte_über, ram_über), damit
 * Ampel und Alarm nie widersprechen: „warn“ beginnt 10 Punkte vor der Alarmgrenze, „schlecht“ an ihr.
 *
 * Grau heißt „keine Daten“ (Plugin schreibt nicht, Fritzbox fragt nicht) – das zählt nicht in die Gesamtampel, sonst
 * stünde sie bei jedem abgeschalteten Nebenteil auf Gelb.
 *
 * Threads: zustandslos. Fehler: keine – fehlende Werte ergeben grau.
 */
final class Ampel {

    static final String GUT = "gut";
    static final String WARN = "warn";
    static final String SCHLECHT = "schlecht";
    static final String GRAU = "grau";

    private Ampel() {
    }

    /**
     * @param rechner   HostStats.snapshot() (cpu_prozent, ram_gesamt, ram_verfügbar, platten)
     * @param minecraft Dashboard.minecraftNow() (erreichbar, online, max, tps)
     * @param leistung  Leistung.status() (veraltet, aktuell.tick.tps/mspt)
     * @param alarme    Schlüssel der aktiven Alarme (Automatik)
     * @param aussen    Aussen.status() (ok, grund) – darf leer sein
     * @param grenzen   Einstellungen der Automatik (tps_unter, platte_über, ram_über) – darf leer sein
     */
    static List<Map<String, Object>> bewerten(Map<String, Object> rechner, Map<String, Object> minecraft,
            Map<String, Object> leistung, List<?> alarme, Map<String, Object> aussen, Map<String, Object> grenzen) {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(minecraft(minecraft));
        out.add(takt(minecraft, leistung, zahl(grenzen.get("tps_unter"), 15)));
        out.add(rechner(rechner, zahl(grenzen.get("ram_über"), 95)));
        out.add(platte(rechner, zahl(grenzen.get("platte_über"), 90)));
        out.add(alarme(alarme));
        out.add(aussen(aussen));
        return out;
    }

    private static Map<String, Object> minecraft(Map<String, Object> mc) {
        if (mc == null || mc.isEmpty()) {
            return signal("minecraft", "Minecraft", GRAU, "kein Zustand", "minecraft");
        }
        if (!Boolean.TRUE.equals(mc.get("erreichbar"))) {
            return signal("minecraft", "Minecraft", SCHLECHT, "antwortet nicht", "minecraft");
        }
        long online = (long) zahl(mc.get("online"), 0);
        return signal("minecraft", "Minecraft", GUT, "online · " + online + " Spieler",
                "minecraft");
    }

    /** TPS und Rechenzeit je Tick: Plugin-Werte, ohne Plugin die TPS über RCON. */
    private static Map<String, Object> takt(Map<String, Object> mc, Map<String, Object> lg, double tpsGrenze) {
        double tps = -1;
        double mspt = -1;
        if (lg != null && !Boolean.TRUE.equals(lg.get("veraltet")) && lg.get("aktuell") instanceof Map<?, ?> akt
                && akt.get("tick") instanceof Map<?, ?> t && zahl(t.get("ticks"), 0) > 0) {
            tps = zahl(t.get("tps"), -1);
            mspt = zahl(t.get("mspt"), -1);
        }
        if (tps < 0 && mc != null && mc.get("tps") instanceof List<?> l && !l.isEmpty()) {
            tps = zahl(l.get(0), -1);
        }
        if (tps < 0) {
            return signal("takt", "Takt", GRAU, "keine Messung", "leistung");
        }
        String text = fmt(tps) + " TPS" + (mspt >= 0 ? " · " + fmt(mspt) + " ms je Tick" : "");
        String stufe = tps < tpsGrenze || mspt > 50 ? SCHLECHT : tps < 19 || mspt > 40 ? WARN : GUT;
        return signal("takt", "Takt", stufe, text, "leistung");
    }

    private static Map<String, Object> rechner(Map<String, Object> r, double ramGrenze) {
        if (r == null || !(r.get("ram_gesamt") instanceof Number total) || total.longValue() <= 0
                || !(r.get("ram_verfügbar") instanceof Number avail) || avail.longValue() < 0) {
            return signal("rechner", "Rechner", GRAU, "keine Werte", "übersicht");
        }
        double ram = 100.0 * (total.longValue() - avail.longValue()) / total.longValue();
        double cpu = zahl(r.get("cpu_prozent"), -1);
        String text = "RAM " + Math.round(ram) + " %" + (cpu >= 0 ? " · CPU " + Math.round(cpu) + " %" : "");
        String stufe = ram > ramGrenze ? SCHLECHT : ram > ramGrenze - 10 || cpu > 90 ? WARN : GUT;
        return signal("rechner", "Rechner", stufe, text, "übersicht");
    }

    private static Map<String, Object> platte(Map<String, Object> r, double grenze) {
        double schlimmste = -1;
        String pfad = "";
        if (r != null && r.get("platten") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> d && d.get("gesamt") instanceof Number g && g.longValue() > 0
                        && d.get("frei") instanceof Number f) {
                    double belegt = 100.0 * (g.longValue() - f.longValue()) / g.longValue();
                    if (belegt > schlimmste) {
                        schlimmste = belegt;
                        pfad = String.valueOf(d.get("pfad"));
                    }
                }
            }
        }
        if (schlimmste < 0) {
            return signal("platte", "Platten", GRAU, "keine Werte", "speicher");
        }
        String stufe = schlimmste > grenze ? SCHLECHT : schlimmste > grenze - 10 ? WARN : GUT;
        return signal("platte", "Platten", stufe, pfad + " zu " + Math.round(schlimmste) + " % voll", "speicher");
    }

    private static Map<String, Object> alarme(List<?> alarme) {
        List<?> l = alarme == null ? List.of() : alarme;
        if (l.isEmpty()) {
            return signal("alarme", "Alarme", GUT, "keiner aktiv", "automatik");
        }
        List<String> namen = new ArrayList<>();
        for (Object o : l) {
            if (namen.size() < 2) {
                namen.add(alarmName(String.valueOf(o)));
            }
        }
        String text = l.size() + " aktiv: " + String.join(", ", namen) + (l.size() > 2 ? " …" : "");
        return signal("alarme", "Alarme", SCHLECHT, text, "automatik");
    }

    private static Map<String, Object> aussen(Map<String, Object> a) {
        if (a == null || !(a.get("ok") instanceof Boolean ok)) {
            return signal("aussen", "Von außen", GRAU, "nicht geprüft", "übersicht");
        }
        return ok ? signal("aussen", "Von außen", GUT, "erreichbar", "übersicht")
                : signal("aussen", "Von außen", WARN, a.get("grund") instanceof String g && !g.isBlank() ? g
                        : "nicht erreichbar", "übersicht");
    }

    /**
     * Zusätzliche Ampel „Wartung“ (2026-12-16) – nur solange der Wartungsmodus an ist, sonst null: Ein immer grüner
     * Chip „Wartung aus“ wäre Rauschen. Gelb, nicht rot: Der Zustand ist gewollt, soll aber nicht vergessen werden –
     * Spieler kommen so lange nicht auf den Server.
     *
     * @param wartung Wartung.status() (an, grund, seit_ms) – darf leer sein
     */
    static Map<String, Object> wartung(Map<String, Object> wartung, long now) {
        if (wartung == null || !Boolean.TRUE.equals(wartung.get("an"))) {
            return null;
        }
        long min = wartung.get("seit_ms") instanceof Number n && n.longValue() > 0
                ? Math.max(0, (now - n.longValue()) / 60_000) : -1;
        String seit = min < 0 ? "" : min < 1 ? "seit eben" : min < 60 ? "seit " + min + " min"
                : min < 2880 ? "seit " + min / 60 + " h" : "seit " + min / 1440 + " Tagen";
        String grund = wartung.get("grund") instanceof String g && !g.isBlank() ? g : "";
        return signal("wartung", "Wartung", WARN, "Spieler ausgesperrt" + (seit.isEmpty() ? "" : " " + seit)
                + (grund.isEmpty() ? "" : " – " + grund), "minecraft");
    }

    /** Gesamtampel: das Schlimmste der bekannten Bereiche; nur graue = grau. */
    static Map<String, Object> gesamt(List<Map<String, Object>> signale) {
        int schlecht = 0;
        int warn = 0;
        int bekannt = 0;
        for (Map<String, Object> s : signale) {
            String st = String.valueOf(s.get("stufe"));
            if (!GRAU.equals(st)) {
                bekannt++;
            }
            schlecht += SCHLECHT.equals(st) ? 1 : 0;
            warn += WARN.equals(st) ? 1 : 0;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        if (bekannt == 0) {
            m.put("stufe", GRAU);
            m.put("text", "Noch keine Werte");
        } else if (schlecht > 0) {
            m.put("stufe", SCHLECHT);
            m.put("text", schlecht == 1 ? "Ein Bereich braucht Aufmerksamkeit" : schlecht + " Bereiche brauchen "
                    + "Aufmerksamkeit");
        } else if (warn > 0) {
            m.put("stufe", WARN);
            m.put("text", warn == 1 ? "Ein Bereich im Blick behalten" : warn + " Bereiche im Blick behalten");
        } else {
            m.put("stufe", GUT);
            m.put("text", "Alles im grünen Bereich");
        }
        return m;
    }

    /**
     * Lesbarer Name eines Alarmschlüssels der Automatik („platte:/srv“ → „Platte /srv“). Für Ampel, Alarmverlauf und
     * die Automatik-Seite – vorher stand dort der rohe Schlüssel. Unbekannte bleiben, wie sie sind.
     */
    static String alarmName(String key) {
        if (key == null) {
            return "";
        }
        int c = key.indexOf(':');
        String art = c < 0 ? key : key.substring(0, c);
        String rest = c < 0 ? "" : key.substring(c + 1);
        return switch (art) {
            case "tps" -> "TPS niedrig";
            case "takt" -> "Rechenzeit je Tick";
            case "ram" -> "Arbeitsspeicher";
            case "sicherung" -> "Sicherung veraltet";
            case "platte" -> "Platte " + rest;
            case "dienst" -> "Dienst " + rest.replaceAll("\\.service$", "");
            case "grief" -> "Grief-Verdacht " + rest;
            case "ziel" -> "Ziel „" + rest + "“";
            case "claude" -> "budget".equals(rest) ? "Claude-Budget" : "Claude im Baumeister";
            default -> key;
        };
    }

    private static Map<String, Object> signal(String id, String bereich, String stufe, String text, String seite) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("bereich", bereich);
        m.put("stufe", stufe);
        m.put("text", text);
        m.put("seite", seite);
        return m;
    }

    private static double zahl(Object o, double fallback) {
        return o instanceof Number n ? n.doubleValue() : fallback;
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.GERMANY, "%.1f", v);
    }
}
