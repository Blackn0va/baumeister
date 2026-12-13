package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Spielerbuch (2026-12-06): Profile aller Spieler, die je auf dem Server waren – aus den Dateien, die Minecraft und
 * Essentials ohnehin schreiben. Nur lesen, kein RCON, kein Plugin-Aufruf.
 *
 * Quellen: world/players/stats/&lt;uuid&gt;.json (Vanilla-Statistik), world/players/advancements/&lt;uuid&gt;.json
 * (Fortschritte ohne Rezepte), usercache.json (Name), ops.json, whitelist.json, banned-players.json und
 * plugins/Essentials/userdata/&lt;uuid&gt;.yml (Geld, letzte Anmeldung/Abmeldung, Ort beim Abmelden).
 * Die Essentials-Datei enthält auch die letzte IP – die liest das Dashboard bewusst NICHT (Datenschutz, das Spielerbuch
 * braucht sie nicht).
 *
 * Werte: play_time in Ticks (20 je s), Strecken in cm. Zwischenspeicher 30 s – die Dateien schreibt der Server beim
 * Speichern der Welt (alle paar Minuten) bzw. beim Abmelden.
 *
 * Threads: synchronized. Fehler: kaputte Einzeldateien werden übersprungen, nie geworfen.
 */
final class Spielerbuch {

    static final Pattern UUID_FILE = Pattern.compile("([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})"
            + "\\.json");
    private static final List<String> DISTANCES = List.of("walk_one_cm", "sprint_one_cm", "crouch_one_cm",
            "swim_one_cm", "walk_under_water_one_cm", "walk_on_water_one_cm", "climb_one_cm", "fly_one_cm",
            "aviate_one_cm", "horse_one_cm", "boat_one_cm", "minecart_one_cm", "pig_one_cm", "strider_one_cm",
            "happy_ghast_one_cm", "nautilus_one_cm", "fall_one_cm");

    private final Path mc;
    private final Clock clock;
    private List<Map<String, Object>> cache = List.of();
    private long until;

    Spielerbuch(Path minecraftDir, Clock clock) {
        this.mc = minecraftDir;
        this.clock = clock;
    }

    synchronized List<Map<String, Object>> all() {
        long now = clock.millis();
        if (now < until) {
            return cache;
        }
        until = now + 30_000;
        Map<String, String> names = names();
        Set<String> ops = uuids("ops.json");
        Set<String> white = uuids("whitelist.json");
        Set<String> banned = uuids("banned-players.json");
        List<Map<String, Object>> out = new ArrayList<>();
        Path dir = mc.resolve("world/players/stats");
        if (Files.isDirectory(dir)) {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.json")) {
                for (Path f : ds) {
                    Matcher m = UUID_FILE.matcher(f.getFileName().toString());
                    if (!m.matches()) {
                        continue;
                    }
                    String uuid = m.group(1);
                    Map<String, Object> p = summary(uuid, f);
                    if (p == null) {
                        continue;
                    }
                    p.put("name", names.getOrDefault(uuid, uuid.substring(0, 8)));
                    p.put("op", ops.contains(uuid));
                    p.put("whitelist", white.contains(uuid));
                    p.put("gebannt", banned.contains(uuid));
                    out.add(p);
                }
            } catch (IOException e) {
                // Ordner nicht lesbar: leeres Buch statt Fehler
                return cache;
            }
        }
        out.sort((a, b) -> Long.compare((Long) b.get("spielzeit_s"), (Long) a.get("spielzeit_s")));
        cache = out;
        return out;
    }

    private Map<String, Object> summary(String uuid, Path statsFile) {
        Map<String, Map<String, Long>> s = stats(statsFile);
        if (s == null) {
            return null;
        }
        Map<String, Long> custom = s.getOrDefault("minecraft:custom", Map.of());
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("uuid", uuid);
        p.put("spielzeit_s", custom.getOrDefault("minecraft:play_time", 0L) / 20);
        p.put("tode", custom.getOrDefault("minecraft:deaths", 0L));
        p.put("mob_kills", custom.getOrDefault("minecraft:mob_kills", 0L));
        p.put("spieler_kills", custom.getOrDefault("minecraft:player_kills", 0L));
        long cm = 0;
        for (String d : DISTANCES) {
            cm += custom.getOrDefault("minecraft:" + d, 0L);
        }
        p.put("strecke_km", Math.round(cm / 100_000.0 * 10) / 10.0);
        p.put("abgebaut", sum(s.get("minecraft:mined")));
        p.put("hergestellt", sum(s.get("minecraft:crafted")));
        p.put("sprünge", custom.getOrDefault("minecraft:jump", 0L));
        p.put("fortschritte", advancements(uuid));
        Map<String, Object> ess = essentials(uuid);
        p.putAll(ess);
        if (!p.containsKey("zuletzt_ms")) {
            try {
                p.put("zuletzt_ms", Files.getLastModifiedTime(statsFile).toMillis());
            } catch (IOException e) {
                p.put("zuletzt_ms", 0L);
            }
        }
        return p;
    }

    /** Einzelheiten zu einem Spieler: Spitzenreiter je Kategorie. */
    synchronized Map<String, Object> detail(String uuid) throws Dashboard.UserError {
        if (uuid == null || !UUID_FILE.matcher(uuid + ".json").matches()) {
            throw new Dashboard.UserError(400, "Ungültige Spielerkennung.");
        }
        Path f = mc.resolve("world/players/stats/" + uuid + ".json");
        Map<String, Map<String, Long>> s = stats(f);
        if (s == null) {
            throw new Dashboard.UserError(404, "Keine Statistik für diesen Spieler.");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        all().stream().filter(p -> uuid.equals(p.get("uuid"))).findFirst().ifPresent(out::putAll);
        out.put("abgebaut_top", top(s.get("minecraft:mined"), 10));
        out.put("getötet_top", top(s.get("minecraft:killed"), 10));
        out.put("getötet_von", top(s.get("minecraft:killed_by"), 5));
        out.put("benutzt_top", top(s.get("minecraft:used"), 10));
        out.put("hergestellt_top", top(s.get("minecraft:crafted"), 10));
        Map<String, Long> custom = s.getOrDefault("minecraft:custom", Map.of());
        out.put("allgemein", top(custom, 40));
        if (out.containsKey("name")) {
            out.put("einordnung", einordnung(out, all()));
        }
        return out;
    }

    // ---------------------------------------------------------------- Einordnen und Vergleichen (2026-12-13)

    /** Kategorien für Ränge und Vergleich: Schlüssel, Name, mehr ist besser? */
    static final List<String[]> KATEGORIEN = List.of(
            new String[] {"spielzeit_s", "Spielzeit", "ja"}, new String[] {"abgebaut", "Abgebaut", "ja"},
            new String[] {"strecke_km", "Strecke", "ja"}, new String[] {"mob_kills", "Monster besiegt", "ja"},
            new String[] {"hergestellt", "Hergestellt", "ja"}, new String[] {"fortschritte", "Fortschritte", "ja"},
            new String[] {"tode", "Tode", "nein"});
    /** Unter einer Stunde Spielzeit sagen Raten je Stunde nichts – „Neuling“ statt eines zufälligen Typs. */
    static final long MIN_SPIELZEIT_S = 3600;

    private static double wert(Map<String, Object> p, String key) {
        return p.get(key) instanceof Number n ? n.doubleValue() : 0;
    }

    /** Die besten {@code n} je Kategorie (Tode: die meisten – auch das ist eine Rangliste). Rein, testbar. */
    static Map<String, Object> ranglisten(List<Map<String, Object>> all, int n) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String[] k : KATEGORIEN) {
            List<Object> top = new ArrayList<>();
            all.stream().filter(p -> wert(p, k[0]) > 0)
                    .sorted((a, b) -> Double.compare(wert(b, k[0]), wert(a, k[0]))).limit(n)
                    .forEach(p -> top.add(Map.of("uuid", String.valueOf(p.get("uuid")), "name",
                            String.valueOf(p.get("name")), "wert", p.get(k[0]))));
            out.put(k[0], top);
        }
        return out;
    }

    /**
     * Wo steht ein Spieler: Platz je Kategorie unter allen, Raten je Spielstunde mit dem Median des Servers daneben und
     * ein Spielertyp (Bergmann, Entdecker, Kämpfer, Handwerker, Allrounder, Neuling). Der Typ ist die Rate, die am
     * weitesten über dem Server-Median liegt (mindestens 1,5-fach) – so hängt er vom Server ab, nicht von festen
     * Zahlen, die auf jedem Server anders passen. Vorher zeigte das Profil Summen ohne Maßstab. Rein, testbar.
     */
    static Map<String, Object> einordnung(Map<String, Object> p, List<Map<String, Object>> all) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> ränge = new LinkedHashMap<>();
        for (String[] k : KATEGORIEN) {
            double v = wert(p, k[0]);
            long besser = all.stream().filter(o -> wert(o, k[0]) > v).count();
            ränge.put(k[0], Map.of("platz", besser + 1, "von", all.size()));
        }
        out.put("ränge", ränge);
        String[][] raten = {{"abgebaut", "Bergmann", "baut je Stunde viel ab"},
            {"strecke_km", "Entdecker", "legt je Stunde weite Strecken zurück"},
            {"mob_kills", "Kämpfer", "besiegt je Stunde viele Monster"},
            {"hergestellt", "Handwerker", "stellt je Stunde viel her"}};
        double stunden = wert(p, "spielzeit_s") / 3600.0;
        Map<String, Object> jeStunde = new LinkedHashMap<>();
        Map<String, Object> median = new LinkedHashMap<>();
        String typ = "Allrounder";
        String typText = "nichts sticht heraus – von allem etwas";
        double bestQuote = 1.5;
        for (String[] r : raten) {
            double rate = stunden > 0 ? wert(p, r[0]) / stunden : 0;
            List<Double> alle = all.stream().filter(o -> wert(o, "spielzeit_s") >= MIN_SPIELZEIT_S)
                    .map(o -> wert(o, r[0]) / (wert(o, "spielzeit_s") / 3600.0)).sorted().toList();
            double med = alle.isEmpty() ? 0 : alle.size() % 2 == 1 ? alle.get(alle.size() / 2)
                    : (alle.get(alle.size() / 2 - 1) + alle.get(alle.size() / 2)) / 2;
            jeStunde.put(r[0], Math.round(rate * 10) / 10.0);
            median.put(r[0], Math.round(med * 10) / 10.0);
            if (med > 0 && rate / med >= bestQuote) {
                bestQuote = rate / med;
                typ = r[1];
                typText = r[2] + " – " + String.format(java.util.Locale.GERMANY, "%.1f", rate / med)
                        + "-mal so viel wie üblich auf diesem Server";
            }
        }
        double tode = wert(p, "tode");
        jeStunde.put("tode", stunden > 0 ? Math.round(tode / stunden * 100) / 100.0 : 0);
        out.put("je_stunde", jeStunde);
        out.put("median_je_stunde", median);
        if (wert(p, "spielzeit_s") < MIN_SPIELZEIT_S) {
            typ = "Neuling";
            typText = "noch keine Stunde gespielt";
        }
        out.put("typ", Map.of("name", typ, "text", typText));
        out.put("kills_je_tod", tode > 0 ? Math.round(wert(p, "mob_kills") / tode * 10) / 10.0 : -1);
        return out;
    }

    /** Zwei Spieler nebeneinander: je Kategorie beide Werte und wer vorn liegt (bei Toden: wer weniger hat). */
    static List<Map<String, Object>> vergleich(Map<String, Object> a, Map<String, Object> b) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String[] k : KATEGORIEN) {
            double x = wert(a, k[0]);
            double y = wert(b, k[0]);
            boolean mehrBesser = "ja".equals(k[2]);
            String vorn = x == y ? "gleich" : (x > y) == mehrBesser ? "a" : "b";
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("schlüssel", k[0]);
            m.put("name", k[1]);
            m.put("a", a.get(k[0]) == null ? 0 : a.get(k[0]));
            m.put("b", b.get(k[0]) == null ? 0 : b.get(k[0]));
            m.put("vorn", vorn);
            out.add(m);
        }
        return out;
    }

    /** Zwei Spieler aus dem Buch vergleichen (Route spielerbuch/vergleich). */
    synchronized Map<String, Object> vergleiche(String uuidA, String uuidB) throws Dashboard.UserError {
        for (String u : new String[] {uuidA, uuidB}) {
            if (u == null || !UUID_FILE.matcher(u + ".json").matches()) {
                throw new Dashboard.UserError(400, "Ungültige Spielerkennung.");
            }
        }
        if (uuidA.equals(uuidB)) {
            throw new Dashboard.UserError(400, "Zwei verschiedene Spieler wählen.");
        }
        List<Map<String, Object>> all = all();
        Map<String, Object> a = all.stream().filter(p -> uuidA.equals(p.get("uuid"))).findFirst()
                .orElseThrow(() -> new Dashboard.UserError(404, "Spieler nicht im Buch."));
        Map<String, Object> b = all.stream().filter(p -> uuidB.equals(p.get("uuid"))).findFirst()
                .orElseThrow(() -> new Dashboard.UserError(404, "Spieler nicht im Buch."));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("a", Map.of("uuid", uuidA, "name", a.get("name"), "einordnung", einordnung(a, all)));
        out.put("b", Map.of("uuid", uuidB, "name", b.get("name"), "einordnung", einordnung(b, all)));
        out.put("kategorien", vergleich(a, b));
        return out;
    }

    // ---------------------------------------------------------------- Lesen

    private static Map<String, Map<String, Long>> stats(Path f) {
        try {
            if (!(Json.parse(Files.readString(f, StandardCharsets.UTF_8), 8) instanceof Json.Obj o)
                    || !(o.get("stats") instanceof Json.Obj st)) {
                return null;
            }
            Map<String, Map<String, Long>> out = new HashMap<>();
            for (var cat : st.fields().entrySet()) {
                if (cat.getValue() instanceof Json.Obj vals) {
                    Map<String, Long> m = new HashMap<>();
                    for (var v : vals.fields().entrySet()) {
                        if (v.getValue() instanceof Json.Num n) {
                            m.put(v.getKey(), n.exactLong().orElse(0));
                        }
                    }
                    out.put(cat.getKey(), m);
                }
            }
            return out;
        } catch (IOException | Json.JsonException e) {
            return null; // kaputte oder halb geschriebene Datei: Spieler diesmal auslassen
        }
    }

    private static long sum(Map<String, Long> m) {
        return m == null ? 0 : m.values().stream().mapToLong(Long::longValue).sum();
    }

    private static List<Object> top(Map<String, Long> m, int n) {
        List<Object> out = new ArrayList<>();
        if (m == null) {
            return out;
        }
        m.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue(), a.getValue())).limit(n)
                .forEach(e -> out.add(List.of(e.getKey().replace("minecraft:", ""), e.getValue())));
        return out;
    }

    private long advancements(String uuid) {
        Path f = mc.resolve("world/players/advancements/" + uuid + ".json");
        try {
            if (Json.parse(Files.readString(f, StandardCharsets.UTF_8), 6) instanceof Json.Obj o) {
                long n = 0;
                for (var e : o.fields().entrySet()) {
                    if (!e.getKey().startsWith("minecraft:recipes/") && e.getValue() instanceof Json.Obj a
                            && a.get("done") instanceof Json.Bool b && b.value()) {
                        n++;
                    }
                }
                return n;
            }
        } catch (IOException | Json.JsonException e) {
            return 0; // keine Fortschritte gespeichert
        }
        return 0;
    }

    private Map<String, String> names() {
        Map<String, String> out = new HashMap<>();
        try {
            if (Json.parse(Files.readString(mc.resolve("usercache.json"), StandardCharsets.UTF_8), 4)
                    instanceof Json.Arr arr) {
                for (Json.Value v : arr.items()) {
                    if (v instanceof Json.Obj o && o.get("uuid") instanceof Json.Str u
                            && o.get("name") instanceof Json.Str n) {
                        out.putIfAbsent(u.value(), n.value());
                    }
                }
            }
        } catch (IOException | Json.JsonException e) {
            return out; // ohne Cache: Kurzkennung statt Name
        }
        return out;
    }

    private Set<String> uuids(String file) {
        Set<String> out = new HashSet<>();
        try {
            if (Json.parse(Files.readString(mc.resolve(file), StandardCharsets.UTF_8), 4) instanceof Json.Arr arr) {
                for (Json.Value v : arr.items()) {
                    if (v instanceof Json.Obj o && o.get("uuid") instanceof Json.Str u) {
                        out.add(u.value());
                    }
                }
            }
        } catch (IOException | Json.JsonException e) {
            return out; // Datei fehlt: niemand drin
        }
        return out;
    }

    /**
     * Wenige Felder aus der Essentials-Datei, zeilenweise: money, timestamps.login/logout, logoutlocation
     * (world-name, x, y, z). Kein YAML-Parser nötig, die Datei schreibt Essentials immer gleich eingerückt.
     */
    Map<String, Object> essentials(String uuid) {
        Map<String, Object> out = new LinkedHashMap<>();
        Path f = mc.resolve("plugins/Essentials/userdata/" + uuid + ".yml");
        List<String> lines;
        try {
            lines = Files.readAllLines(f, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return out; // kein Essentials-Eintrag
        }
        String section = "";
        Map<String, String> loc = new HashMap<>();
        for (String line : lines) {
            if (!line.startsWith(" ") && line.contains(":")) {
                section = line.substring(0, line.indexOf(':'));
                String v = line.substring(line.indexOf(':') + 1).strip().replace("'", "");
                if (section.equals("money") && !v.isEmpty()) {
                    try {
                        out.put("geld", Double.parseDouble(v));
                    } catch (NumberFormatException e) {
                        continue; // kein Betrag
                    }
                }
                continue;
            }
            String t = line.strip();
            int colon = t.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String k = t.substring(0, colon);
            String v = t.substring(colon + 1).strip().replace("'", "");
            try {
                if (section.equals("timestamps") && k.equals("logout")) {
                    out.put("zuletzt_ms", Long.parseLong(v));
                } else if (section.equals("timestamps") && k.equals("login")) {
                    out.put("angemeldet_ms", Long.parseLong(v));
                } else if (section.equals("logoutlocation")) {
                    loc.put(k, v);
                }
            } catch (NumberFormatException e) {
                continue; // Feld ohne Zahl
            }
        }
        if (loc.containsKey("world-name") && loc.containsKey("x") && loc.containsKey("z")) {
            try {
                out.put("ort", Map.of("welt", loc.get("world-name"), "x", Math.round(Double.parseDouble(loc.get("x"))),
                        "y", Math.round(Double.parseDouble(loc.getOrDefault("y", "0"))),
                        "z", Math.round(Double.parseDouble(loc.get("z")))));
            } catch (NumberFormatException e) {
                return out; // kaputte Koordinate: ohne Ort
            }
        }
        return out;
    }
}
