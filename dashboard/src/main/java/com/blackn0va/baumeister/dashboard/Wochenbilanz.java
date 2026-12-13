package com.blackn0va.baumeister.dashboard;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Wochenbilanz (2026-12-13, Wunsch „erweiter es sinnvoll … überrasch mich“): die letzten sieben Kalendertage auf
 * einen Blick – Spielerstunden, Spitze, wer da war, wie rund der Server lief, was gebaut wurde – samt
 * Auszeichnungen („Eiserner Takt“, „Nachteulen“ …) und der ruhigsten Stunde für Neustarts.
 *
 * Warum eigene Klasse statt einer weiteren Kurve: Der Verlauf zeigt Rohwerte, der Tagesbericht einen Tag. Die Frage
 * „Wie war die Woche, und was sollte ich ändern?“ beantwortete bisher niemand – man musste Heatmap, Spielerbuch und
 * Chronik nebeneinanderlegen. Die Auszeichnungen sind bewusst einfache, feste Schwellen: Sie sollen Spaß machen und
 * auffallen, nicht messen; ein Nutzer kann sie nachrechnen.
 *
 * Quellen sind nur Daten, die das Dashboard ohnehin hat (Metriken je Minute, Spielerbuch, Chronik des Plugins,
 * Ereignisse seit dem Start des Dashboards) – keine neuen Dateien, kein RCON, keine Netzaufrufe. Reine Funktion über
 * fertige Daten, deshalb ohne Server testbar.
 *
 * Threads: zustandslos. Fehler: keine – fehlende Quellen ergeben leere Teile, nie eine Ausnahme.
 */
final class Wochenbilanz {

    static final int TAGE = 7;
    /** Eine Stunde zählt als „schlechteste“ erst ab so vielen Minuten mit Spielern – sonst gewinnt ein Ausreißer. */
    static final int MIN_MINUTEN_STUNDE = 10;
    /** Zwei Messpunkte gelten als zusammenhängend, wenn höchstens so viel dazwischen liegt (Takt je Minute). */
    private static final long GAP_MS = 150_000L;

    private Wochenbilanz() {
    }

    /**
     * @param punkte     Rohpunkte aus {@link Metriken#since} (zeitlich sortiert)
     * @param spieler    {@link Spielerbuch#all()} – name, spielzeit_s, zuletzt_ms
     * @param chronik    „chronik“ aus der Statusdatei des Plugins (zeit_ms, ergebnis, blöcke, rechner, besitzer)
     * @param ereignisse Ringpuffer der Ereignisse (nur für „neu“)
     */
    static Map<String, Object> build(long now, ZoneId zone, List<Metriken.Point> punkte,
            List<Map<String, Object>> spieler, List<?> chronik, List<Map<String, Object>> ereignisse) {
        return build(now, zone, punkte, spieler, chronik, ereignisse, null);
    }

    /**
     * Wie oben, dazu die Wochenwerte je Spieler aus den Tagesständen ({@link Spielerstand#zeitraum}, darf null sein):
     * Ranglisten der Woche und Spielzeit je Spieler in dieser Woche statt nur „gesamt“ (2026-12-13).
     */
    static Map<String, Object> build(long now, ZoneId zone, List<Metriken.Point> punkte,
            List<Map<String, Object>> spieler, List<?> chronik, List<Map<String, Object>> ereignisse,
            Map<String, Object> woche) {
        Map<String, Object> out = grund(now, zone, punkte, spieler, chronik, ereignisse);
        if (woche == null || !Boolean.TRUE.equals(woche.get("vorhanden"))) {
            out.put("woche", Map.of("vorhanden", false, "seit", woche == null ? "" : woche.getOrDefault("seit", "")));
            return out;
        }
        Map<String, Object> w = new LinkedHashMap<>();
        w.put("vorhanden", true);
        w.put("seit", woche.get("seit"));
        w.put("vollständig", woche.get("vollständig"));
        w.put("summe", woche.get("summe"));
        if (woche.get("vorher_spielzeit_s") instanceof Number v) {
            w.put("vorher_spielzeit_s", v.longValue());
        }
        w.put("ranglisten", wochenRanglisten(woche, 5));
        out.put("woche", w);
        // Spielzeit dieser Woche an die aktiven Spieler hängen und danach sortieren – „gesamt“ bevorzugte Veteranen.
        Map<String, Long> proSpieler = new HashMap<>();
        if (woche.get("spieler") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m && m.get("uuid") instanceof String u && m.get("spielzeit_s") instanceof Number s) {
                    proSpieler.put(u, s.longValue());
                }
            }
        }
        if (out.get("aktive_spieler") instanceof List<?> aktiv) {
            List<Map<String, Object>> neu = new ArrayList<>();
            for (Object o : aktiv) {
                @SuppressWarnings("unchecked")
                Map<String, Object> m = new LinkedHashMap<>((Map<String, Object>) o);
                m.put("woche_s", proSpieler.getOrDefault(String.valueOf(m.get("uuid")), 0L));
                neu.add(m);
            }
            neu.sort(Comparator.comparingLong((Map<String, Object> m) -> (Long) m.get("woche_s")).reversed());
            out.put("aktive_spieler", neu);
        }
        return out;
    }

    /** Top {@code n} der Woche je Kategorie aus den Wochenwerten (nur wer dort etwas hat). Rein, testbar. */
    static Map<String, Object> wochenRanglisten(Map<String, Object> woche, int n) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> l = new ArrayList<>();
        if (woche.get("spieler") instanceof List<?> raw) {
            for (Object o : raw) {
                if (o instanceof Map<?, ?> m) {
                    Map<String, Object> c = new LinkedHashMap<>();
                    m.forEach((k, v) -> c.put(String.valueOf(k), v));
                    l.add(c);
                }
            }
        }
        for (String k : List.of("spielzeit_s", "abgebaut", "strecke_km", "mob_kills", "fortschritte")) {
            List<Object> top = new ArrayList<>();
            l.stream().filter(m -> m.get(k) instanceof Number x && x.doubleValue() > 0)
                    .sorted((a, b) -> Double.compare(((Number) b.get(k)).doubleValue(), ((Number) a.get(k)).doubleValue()))
                    .limit(n).forEach(m -> top.add(Map.of("name", m.get("name"), "uuid", m.get("uuid"), "wert", m.get(k))));
            out.put(k, top);
        }
        return out;
    }

    private static Map<String, Object> grund(long now, ZoneId zone, List<Metriken.Point> punkte,
            List<Map<String, Object>> spieler, List<?> chronik, List<Map<String, Object>> ereignisse) {
        LocalDate heute = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        LocalDate erster = heute.minusDays(TAGE - 1L);
        long von = erster.atStartOfDay(zone).toInstant().toEpochMilli();

        // Je Tag: gemessen, Antwort, Spielerminuten, Minuten mit Spielern, Spitze, TPS-Summe, TPS-Anzahl
        double[][] tag = new double[TAGE][7];
        double[] stundeSpieler = new double[24];
        double[] stundeGemessen = new double[24];
        Map<Long, double[]> stundenTps = new TreeMap<>();
        double spitze = 0;
        long spitzeMs = 0;
        double tpsSumme = 0;
        int tpsN = 0;
        double cpuSumme = 0;
        int cpuN = 0;
        double ramSpitze = -1;
        long nachtMinuten = 0;
        long ausfallStart = -1;
        long ausfallLetzt = -1;
        long ausfallMax = 0;
        long ausfallMaxStart = 0;
        for (Metriken.Point p : punkte) {
            if (p.time() < von || p.time() > now) {
                continue;
            }
            ZonedDateTime t = Instant.ofEpochMilli(p.time()).atZone(zone);
            int d = (int) (t.toLocalDate().toEpochDay() - erster.toEpochDay());
            if (d < 0 || d >= TAGE) {
                continue;
            }
            double[] c = tag[d];
            c[0]++;
            stundeGemessen[t.getHour()]++;
            boolean antwortet = p.tps() >= 0;
            if (antwortet) {
                c[1]++;
            }
            if (p.players() > 0) {
                c[2] += p.players();
                c[3]++;
                stundeSpieler[t.getHour()] += p.players();
                if (t.getHour() < 5) {
                    nachtMinuten += (long) p.players();
                }
                if (antwortet) {
                    tpsSumme += p.tps();
                    tpsN++;
                    c[5] += p.tps();
                    c[6]++;
                    double[] h = stundenTps.computeIfAbsent(p.time() / 3_600_000L, k -> new double[2]);
                    h[0] += p.tps();
                    h[1]++;
                }
            }
            if (p.players() > spitze) {
                spitze = p.players();
                spitzeMs = p.time();
            }
            c[4] = Math.max(c[4], p.players());
            if (p.cpu() >= 0) {
                cpuSumme += p.cpu();
                cpuN++;
            }
            ramSpitze = Math.max(ramSpitze, p.ram());
            // Längste Strecke ohne Antwort: nur zusammenhängende Messpunkte. Läuft das Dashboard selbst nicht, gibt
            // es keine Punkte – das ist keine Störung des Servers und darf nicht als Ausfall zählen.
            if (!antwortet && ausfallStart >= 0 && p.time() - ausfallLetzt <= GAP_MS) {
                ausfallLetzt = p.time();
            } else if (!antwortet) {
                ausfallStart = p.time();
                ausfallLetzt = p.time();
            } else {
                ausfallStart = -1;
            }
            if (ausfallStart >= 0) {
                long dauer = (ausfallLetzt - ausfallStart) / 60_000L + 1;
                if (dauer > ausfallMax) {
                    ausfallMax = dauer;
                    ausfallMaxStart = ausfallStart;
                }
            }
        }

        long gemessen = 0;
        long antwort = 0;
        double spielerMinuten = 0;
        long minutenMitSpielern = 0;
        List<Object> tage = new ArrayList<>();
        int lebhaftester = -1;
        for (int i = 0; i < TAGE; i++) {
            double[] c = tag[i];
            gemessen += (long) c[0];
            antwort += (long) c[1];
            spielerMinuten += c[2];
            minutenMitSpielern += (long) c[3];
            LocalDate dt = erster.plusDays(i);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("datum", dt.toString());
            m.put("wochentag", dt.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.GERMANY).replace(".", ""));
            m.put("gemessen_min", (long) c[0]);
            m.put("spielerstunden", runde1(c[2] / 60.0));
            m.put("spitze", (long) c[4]);
            m.put("tps_mittel", c[6] == 0 ? -1 : runde1(c[5] / c[6]));
            tage.add(m);
            if (c[2] > 0 && (lebhaftester < 0 || c[2] > tag[lebhaftester][2])) {
                lebhaftester = i;
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("von", erster.toString());
        out.put("bis", heute.toString());
        out.put("zeit_ms", now);
        out.put("gemessen_min", gemessen);
        out.put("antwort_prozent", gemessen == 0 ? -1 : runde1(100.0 * antwort / gemessen));
        out.put("spielerstunden", runde1(spielerMinuten / 60.0));
        out.put("minuten_mit_spielern", minutenMitSpielern);
        out.put("spitze", (long) spitze);
        out.put("spitze_ms", spitzeMs);
        double tpsMittel = tpsN == 0 ? -1 : runde1(tpsSumme / tpsN);
        out.put("tps_mit_spielern", tpsMittel);
        out.put("cpu_mittel", cpuN == 0 ? -1 : runde1(cpuSumme / cpuN));
        out.put("ram_spitze", runde1(ramSpitze));
        out.put("tage", tage);
        out.put("lebhaftester_tag", lebhaftester < 0 ? "" : erster.plusDays(lebhaftester).toString());

        // Schlechteste Stunde mit Spielern: wo es für die Spieler wirklich geruckelt hat.
        long schlechtStunde = -1;
        double schlechtTps = 99;
        for (Map.Entry<Long, double[]> e : stundenTps.entrySet()) {
            double[] h = e.getValue();
            if (h[1] >= MIN_MINUTEN_STUNDE && h[0] / h[1] < schlechtTps) {
                schlechtTps = h[0] / h[1];
                schlechtStunde = e.getKey();
            }
        }
        out.put("schlechteste_stunde", schlechtStunde < 0 ? Map.of()
                : Map.of("zeit_ms", schlechtStunde * 3_600_000L, "tps", runde1(schlechtTps)));
        out.put("längste_stille", ausfallMax == 0 ? Map.of()
                : Map.of("minuten", ausfallMax, "ab_ms", ausfallMaxStart));
        int ruhig = ruhigsteStunde(stundeSpieler, stundeGemessen);
        out.put("ruhigste_stunde", ruhig);

        List<Map<String, Object>> aktiv = new ArrayList<>();
        for (Map<String, Object> s : spieler) {
            if (s.get("zuletzt_ms") instanceof Number z && z.longValue() >= von) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", String.valueOf(s.get("name")));
                m.put("uuid", s.get("uuid") == null ? "" : String.valueOf(s.get("uuid")));
                m.put("spielzeit_s", s.get("spielzeit_s") instanceof Number n ? n.longValue() : 0L);
                m.put("zuletzt_ms", z.longValue());
                aktiv.add(m);
            }
        }
        aktiv.sort(Comparator.comparingLong((Map<String, Object> m) -> (Long) m.get("spielzeit_s")).reversed());
        out.put("aktive_spieler", aktiv.size() > 20 ? new ArrayList<>(aktiv.subList(0, 20)) : aktiv);
        out.put("aktive_anzahl", aktiv.size());

        List<String> neu = new ArrayList<>();
        for (Map<String, Object> e : ereignisse) {
            if ("neu".equals(e.get("art")) && e.get("zeit_ms") instanceof Number z && z.longValue() >= von) {
                String text = String.valueOf(e.get("text"));
                // „Neuer Spieler: X ist zum ersten Mal da.“ (Ereignisse.classify) – nur den Namen zeigen.
                int a = text.indexOf(": ");
                int b = text.indexOf(' ', a + 2);
                neu.add(a > 0 && b > a ? text.substring(a + 2, b) : text);
            }
        }
        out.put("neue_spieler", neu);

        int bauten = 0;
        int mitClaude = 0;
        long blocks = 0;
        Map<String, Integer> bauherren = new HashMap<>();
        for (Object o : chronik == null ? List.of() : chronik) {
            if (o instanceof Map<?, ?> c && c.get("zeit_ms") instanceof Number t && t.longValue() >= von
                    && t.longValue() <= now && "gebaut".equals(c.get("ergebnis"))) {
                bauten++;
                blocks += c.get("blöcke") instanceof Number b ? b.longValue() : 0;
                mitClaude += "claude".equals(c.get("rechner")) ? 1 : 0;
                if (c.get("besitzer") instanceof String w && !w.isBlank()) {
                    bauherren.merge(w, 1, Integer::sum);
                }
            }
        }
        String busiest = bauherren.entrySet().stream()
                .max(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey(
                        Comparator.reverseOrder())))
                .map(Map.Entry::getKey).orElse("");
        Map<String, Object> bau = new LinkedHashMap<>();
        bau.put("anzahl", bauten);
        bau.put("blöcke", blocks);
        bau.put("mit_claude", mitClaude);
        bau.put("fleißigster", busiest);
        out.put("bauten", bau);

        out.put("auszeichnungen", auszeichnungen(gemessen, out, spielerMinuten, nachtMinuten, schlechtTps,
                schlechtStunde >= 0, bauten, neu.size()));
        return out;
    }

    /**
     * Ruhigste volle Stunde des Tages (0–23) über die Woche: am wenigsten Spielerminuten je gemessener Minute. Bei
     * Gleichstand gewinnt die Stunde am nächsten an 4 Uhr – dort stört ein Neustart erfahrungsgemäß am wenigsten,
     * und „0 Uhr“ als bloße erste Stunde ohne Spieler wäre ein schlechter Rat für Nachtschwärmer. -1 ohne Messung.
     */
    static int ruhigsteStunde(double[] spielerMinuten, double[] gemessen) {
        int best = -1;
        double bestRate = Double.MAX_VALUE;
        for (int h = 0; h < 24; h++) {
            if (gemessen[h] <= 0) {
                continue;
            }
            double rate = spielerMinuten[h] / gemessen[h];
            boolean besser = rate < bestRate - 1e-9
                    || Math.abs(rate - bestRate) <= 1e-9 && abstandZuVier(h) < abstandZuVier(best);
            if (best < 0 || besser) {
                best = h;
                bestRate = rate;
            }
        }
        return best;
    }

    private static int abstandZuVier(int h) {
        int d = Math.abs(h - 4);
        return Math.min(d, 24 - d);
    }

    /** Feste Schwellen, damit jeder sie nachrechnen kann (Begründung im Text der Auszeichnung). */
    private static List<Object> auszeichnungen(long gemessen, Map<String, Object> w, double spielerMinuten,
            long nachtMinuten, double schlechtTps, boolean schlechtBekannt, int bauten, int neu) {
        List<Object> a = new ArrayList<>();
        double antwort = ((Number) w.get("antwort_prozent")).doubleValue();
        double tps = ((Number) w.get("tps_mit_spielern")).doubleValue();
        long spitze = ((Number) w.get("spitze")).longValue();
        if (gemessen >= 3 * 1440 && antwort >= 99.5) {
            a.add(preis("⏱", "Dauerläufer", "Der Server hat in " + fmt(antwort) + " % der gemessenen Minuten geantwortet.",
                    "gut"));
        }
        if (spielerMinuten >= 60 && tps >= 19.5) {
            a.add(preis("🛡", "Eiserner Takt", "Mit Spielern online lag der Takt im Mittel bei " + fmt(tps)
                    + " TPS – kaum ein Ruckler.", "gut"));
        }
        if (spielerMinuten >= 60 && nachtMinuten >= spielerMinuten * 0.25) {
            a.add(preis("🦉", "Nachteulen", Math.round(100.0 * nachtMinuten / spielerMinuten)
                    + " % der Spielzeit lag zwischen 0 und 5 Uhr.", "info"));
        }
        if (spitze >= 5) {
            a.add(preis("🏠", "Volles Haus", spitze + " Spieler waren gleichzeitig online.", "gut"));
        }
        if (bauten >= 10) {
            a.add(preis("🏗", "Baufieber", bauten + " fertige Bauaufträge in einer Woche.", "gut"));
        }
        if (neu > 0) {
            a.add(preis("🌱", "Frischer Wind", neu == 1 ? "Ein neuer Spieler war zum ersten Mal da."
                    : neu + " neue Spieler waren zum ersten Mal da.", "gut"));
        }
        if (schlechtBekannt && schlechtTps < 15) {
            a.add(preis("🐌", "Ruckelstunde", "In der schlechtesten Stunde lag der Takt bei " + fmt(schlechtTps)
                    + " TPS – ein Blick auf die Leistungsseite lohnt.", "warnung"));
        }
        if (gemessen >= 1440 && spielerMinuten == 0) {
            a.add(preis("😴", "Stille Woche", "Niemand war online – Zeit für Updates und Aufräumen.", "info"));
        }
        return a;
    }

    private static Map<String, Object> preis(String symbol, String titel, String text, String art) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("symbol", symbol);
        m.put("titel", titel);
        m.put("text", text);
        m.put("art", art);
        return m;
    }

    /** Die Bilanz als Markdown – für die Notiz im Projektgedächtnis und für MCP. */
    static String markdown(Map<String, Object> w, ZoneId zone) {
        StringBuilder b = new StringBuilder();
        b.append("# Wochenbilanz ").append(w.get("von")).append(" bis ").append(w.get("bis")).append(" – dev01\n\n");
        b.append("## Spieler\n");
        b.append("- Spielerstunden: ").append(fmt(((Number) w.get("spielerstunden")).doubleValue())).append('\n');
        long spitze = ((Number) w.get("spitze")).longValue();
        b.append("- Höchstens gleichzeitig: ").append(spitze);
        if (spitze > 0) {
            b.append(" (").append(wann(((Number) w.get("spitze_ms")).longValue(), zone)).append(')');
        }
        b.append('\n');
        b.append("- Aktiv: ").append(w.get("aktive_anzahl"));
        if (w.get("aktive_spieler") instanceof List<?> l && !l.isEmpty()) {
            List<String> namen = new ArrayList<>();
            for (Object o : l) {
                namen.add(String.valueOf(((Map<?, ?>) o).get("name")));
            }
            b.append(" – ").append(String.join(", ", namen));
        }
        b.append('\n');
        if (w.get("neue_spieler") instanceof List<?> n && !n.isEmpty()) {
            b.append("- Neu: ").append(String.join(", ", n.stream().map(String::valueOf).toList())).append('\n');
        }
        if (!String.valueOf(w.get("lebhaftester_tag")).isEmpty()) {
            b.append("- Lebhaftester Tag: ").append(w.get("lebhaftester_tag")).append('\n');
        }
        b.append("\n## Server\n");
        double antwort = ((Number) w.get("antwort_prozent")).doubleValue();
        b.append("- Antwortete in ").append(antwort < 0 ? "–" : fmt(antwort) + " %").append(" von ")
                .append(w.get("gemessen_min")).append(" gemessenen Minuten\n");
        double tps = ((Number) w.get("tps_mit_spielern")).doubleValue();
        b.append("- TPS mit Spielern im Mittel: ").append(tps < 0 ? "–" : fmt(tps)).append('\n');
        if (w.get("schlechteste_stunde") instanceof Map<?, ?> s && !s.isEmpty()) {
            b.append("- Schlechteste Stunde: ").append(wann(((Number) s.get("zeit_ms")).longValue(), zone))
                    .append(" mit ").append(fmt(((Number) s.get("tps")).doubleValue())).append(" TPS\n");
        }
        if (w.get("längste_stille") instanceof Map<?, ?> s && !s.isEmpty()) {
            b.append("- Längste Zeit ohne Antwort: ").append(s.get("minuten")).append(" min ab ")
                    .append(wann(((Number) s.get("ab_ms")).longValue(), zone)).append('\n');
        }
        int ruhig = ((Number) w.get("ruhigste_stunde")).intValue();
        if (ruhig >= 0) {
            b.append("- Ruhigste Stunde für Neustarts: ").append(String.format(Locale.GERMANY, "%02d:00", ruhig))
                    .append(" Uhr\n");
        }
        if (w.get("bauten") instanceof Map<?, ?> bau) {
            b.append("\n## Baumeister\n- Fertige Bauten: ").append(bau.get("anzahl")).append(" (")
                    .append(bau.get("blöcke")).append(" Blöcke, davon mit Claude ").append(bau.get("mit_claude"))
                    .append(")\n");
            if (!String.valueOf(bau.get("fleißigster")).isEmpty()) {
                b.append("- Fleißigster Bauherr: ").append(bau.get("fleißigster")).append('\n');
            }
        }
        if (w.get("woche") instanceof Map<?, ?> wo && Boolean.TRUE.equals(wo.get("vorhanden"))
                && wo.get("ranglisten") instanceof Map<?, ?> r && r.get("spielzeit_s") instanceof List<?> top
                && !top.isEmpty()) {
            b.append("\n## Meiste Spielzeit diese Woche\n");
            int platz = 1;
            for (Object o : top) {
                Map<?, ?> m = (Map<?, ?>) o;
                long s = ((Number) m.get("wert")).longValue();
                b.append(platz++).append(". ").append(m.get("name")).append(" – ").append(s / 3600).append(" h ")
                        .append(s % 3600 / 60).append(" min\n");
            }
        }
        if (w.get("auszeichnungen") instanceof List<?> l && !l.isEmpty()) {
            b.append("\n## Auszeichnungen\n");
            for (Object o : l) {
                Map<?, ?> p = (Map<?, ?>) o;
                b.append("- ").append(p.get("symbol")).append(' ').append(p.get("titel")).append(": ")
                        .append(p.get("text")).append('\n');
            }
        }
        return b.toString();
    }

    private static String wann(long ms, ZoneId zone) {
        ZonedDateTime t = Instant.ofEpochMilli(ms).atZone(zone);
        return t.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.GERMANY).replace(".", "") + " "
                + String.format(Locale.GERMANY, "%02d.%02d. %02d:%02d", t.getDayOfMonth(), t.getMonthValue(),
                        t.getHour(), t.getMinute());
    }

    private static String fmt(double v) {
        return String.format(Locale.GERMANY, "%.1f", v);
    }

    private static double runde1(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
