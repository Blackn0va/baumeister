package com.blackn0va.baumeister.dashboard;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Tagesbericht als Markdown (2026-12-06): was auf dev01 an einem Tag los war – für das Projektgedächtnis, damit Claude
 * und der Admin später nachlesen können („war gestern Abend was?“), ohne Logs zu wälzen.
 *
 * Inhalt: Spieler (Spitze, wer da war), Leistung (TPS Mittel/Tief, CPU, RAM), Ereignisse (Beitritte, Fehler, Lags,
 * Alarme, Neustarts) und Zustand (Dienste, Platten, Updates). Reine Funktion über fertige Daten – deshalb ohne
 * Server testbar.
 *
 * Threads: zustandslos. Fehler: keine (fehlende Werte erscheinen als „–“).
 */
final class Tagesbericht {

    private Tagesbericht() {
    }

    static String build(LocalDate tag, ZoneId zone, List<Object> punkte, List<Map<String, Object>> ereignisse,
            List<Map<String, Object>> spieler, Map<String, Object> uebersicht) {
        long von = tag.atStartOfDay(zone).toInstant().toEpochMilli();
        long bis = tag.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        StringBuilder b = new StringBuilder();
        b.append("# Bericht ").append(tag).append(" – dev01\n\n");

        double spitze = 0;
        double tpsSumme = 0;
        double tpsTief = 99;
        int tpsN = 0;
        double cpuSumme = 0;
        double ramMax = 0;
        int n = 0;
        for (Object o : punkte) {
            List<?> p = (List<?>) o;
            long t = ((Number) p.get(0)).longValue();
            if (t < von || t >= bis) {
                continue;
            }
            n++;
            cpuSumme += Math.max(0, ((Number) p.get(1)).doubleValue());
            ramMax = Math.max(ramMax, ((Number) p.get(2)).doubleValue());
            spitze = Math.max(spitze, ((Number) p.get(3)).doubleValue());
            double tps = ((Number) p.get(4)).doubleValue();
            if (tps >= 0) {
                tpsSumme += tps;
                tpsTief = Math.min(tpsTief, tps);
                tpsN++;
            }
        }
        List<String> heute = spieler.stream().filter(s -> s.get("zuletzt_ms") instanceof Number z
                && z.longValue() >= von && z.longValue() < bis).map(s -> String.valueOf(s.get("name"))).toList();
        b.append("## Spieler\n");
        b.append("- Höchstens gleichzeitig: ").append(n == 0 ? "–" : (long) spitze).append('\n');
        b.append("- Zuletzt online an diesem Tag: ").append(heute.isEmpty() ? "niemand" : String.join(", ", heute))
                .append("\n\n");

        b.append("## Leistung\n");
        b.append("- Messpunkte: ").append(n).append(" (einer je Minute)\n");
        b.append("- TPS: ").append(tpsN == 0 ? "–" : String.format(Locale.GERMANY, "Mittel %.1f, Tief %.1f",
                tpsSumme / tpsN, tpsTief)).append('\n');
        b.append("- CPU im Mittel: ").append(n == 0 ? "–" : String.format(Locale.GERMANY, "%.0f %%", cpuSumme / n))
                .append('\n');
        b.append("- RAM höchstens: ").append(n == 0 ? "–" : String.format(Locale.GERMANY, "%.0f %%", ramMax))
                .append("\n\n");

        int beitritte = 0;
        int fehler = 0;
        int lags = 0;
        StringBuilder wichtig = new StringBuilder();
        for (Map<String, Object> e : ereignisse) {
            long t = ((Number) e.get("zeit_ms")).longValue();
            if (t < von || t >= bis) {
                continue;
            }
            String art = String.valueOf(e.get("art"));
            switch (art) {
                case "betreten" -> beitritte++;
                case "fehler" -> fehler++;
                case "last" -> lags++;
                default -> {
                    // übrige Arten zählen nicht, einige stehen unten als wichtig
                }
            }
            if (List.of("alarm", "start", "stopp", "automatik", "fehler").contains(art)) {
                wichtig.append("- ").append(Instant.ofEpochMilli(t).atZone(zone).toLocalTime().withNano(0))
                        .append(' ').append(e.get("text")).append('\n');
            }
        }
        b.append("## Ereignisse\n");
        b.append("- Beitritte: ").append(beitritte).append(", Fehler: ").append(fehler).append(", Lags: ")
                .append(lags).append('\n');
        if (wichtig.length() > 0) {
            b.append("\n### Wichtig\n").append(wichtig.length() > 6000 ? wichtig.substring(0, 6000) + "…\n"
                    : wichtig);
        }
        b.append('\n');

        b.append("## Zustand am Ende\n");
        if (uebersicht.get("dienste") instanceof List<?> dl) {
            for (Object o : dl) {
                if (o instanceof Map<?, ?> d) {
                    b.append("- ").append(d.get("Id")).append(": ").append(d.get("ActiveState"))
                            .append(" (Neustarts ").append(d.get("NRestarts")).append(")\n");
                }
            }
        }
        if (uebersicht.get("rechner") instanceof Map<?, ?> r && r.get("platten") instanceof List<?> pl) {
            for (Object o : pl) {
                if (o instanceof Map<?, ?> d && d.get("gesamt") instanceof Number g && d.get("frei") instanceof Number f
                        && g.longValue() > 0) {
                    b.append("- Platte ").append(d.get("pfad")).append(": ").append(f.longValue() >> 30)
                            .append(" GiB frei von ").append(g.longValue() >> 30).append(" GiB\n");
                }
            }
        }
        if (Boolean.TRUE.equals(uebersicht.get("neustart_nötig"))) {
            b.append("- Ein Paket-Update verlangt einen Neustart des Rechners.\n");
        }
        return b.toString();
    }
}
