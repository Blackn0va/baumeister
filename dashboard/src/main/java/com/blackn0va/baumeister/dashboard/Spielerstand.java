package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Tagesstände der Spielerstatistik (2026-12-13, Ausbau „Spielerbuch und Wochenbilanz“): einmal am Tag je Spieler
 * Spielzeit, Abbau, Strecke, besiegte Monster, Tode und Fortschritte – daraus „was hat wer in den letzten 7 Tagen
 * getan“ und der Vergleich mit der Woche davor.
 *
 * Warum: Minecraft zählt nur Summen seit dem ersten Besuch. Die Wochenbilanz konnte deshalb nur sagen, WER da war,
 * nicht wie viel; Ranglisten im Spielerbuch kannten nur „für immer“, wo ein Stammspieler von vor zwei Jahren jeden
 * Neuen schlägt. Ein Stand je Tag (der erste des Tages) reicht für Wochenwerte und kostet je Spieler eine Zeile.
 *
 * Datei spielerstand.json im Zustandsordner, atomar ersetzt; 35 Tage, ältere fallen heraus. Ohne Datei (Tests, frisch
 * eingespielt) gibt es Wochenwerte erst, wenn ein Stand alt genug ist – „seit“ sagt, ab wann gezählt wird.
 *
 * Threads: synchronized. Fehler: kaputte Datei = leer anfangen (und beiseitelegen), Speicherfehler nach außen.
 */
final class Spielerstand {

    static final int TAGE = 35;
    /** Spalten eines Stands, Reihenfolge wie gespeichert. */
    static final List<String> FELDER = List.of("spielzeit_s", "abgebaut", "strecke_km", "mob_kills", "tode",
            "fortschritte");

    private final Path file;
    /** Tag → uuid → Werte in FELDER-Reihenfolge. */
    private final TreeMap<LocalDate, Map<String, double[]>> stände = new TreeMap<>();

    Spielerstand(Path file) throws IOException {
        this.file = file;
        if (file == null || !Files.exists(file)) {
            return;
        }
        try {
            if (Json.parse(Files.readString(file, StandardCharsets.UTF_8), 6) instanceof Json.Obj o) {
                for (var tag : o.fields().entrySet()) {
                    if (!(tag.getValue() instanceof Json.Obj spieler)) {
                        continue;
                    }
                    Map<String, double[]> m = new LinkedHashMap<>();
                    for (var s : spieler.fields().entrySet()) {
                        if (s.getValue() instanceof Json.Arr a && a.items().size() == FELDER.size()) {
                            double[] v = new double[FELDER.size()];
                            for (int i = 0; i < v.length; i++) {
                                v[i] = a.items().get(i) instanceof Json.Num n ? Double.parseDouble(n.text()) : 0;
                            }
                            m.put(s.getKey(), v);
                        }
                    }
                    stände.put(LocalDate.parse(tag.getKey()), m);
                }
            }
        } catch (Json.JsonException | java.time.format.DateTimeParseException | NumberFormatException e) {
            // Kaputt: beiseitelegen statt überschreiben, damit man nachsehen kann; Wochenwerte beginnen neu.
            Files.move(file, file.resolveSibling(file.getFileName() + ".kaputt"), StandardCopyOption.REPLACE_EXISTING);
            stände.clear();
        }
    }

    /** Fehlt für diesen Tag noch ein Stand? (Vor dem teuren Lesen des Spielerbuchs fragen.) */
    synchronized boolean braucht(LocalDate tag) {
        return !stände.containsKey(tag);
    }

    /** Ersten Stand des Tages merken; spätere Aufrufe am selben Tag ändern nichts. */
    synchronized void merke(LocalDate tag, List<Map<String, Object>> spieler) throws IOException {
        if (stände.containsKey(tag)) {
            return;
        }
        Map<String, double[]> m = new LinkedHashMap<>();
        for (Map<String, Object> p : spieler) {
            if (p.get("uuid") instanceof String u) {
                m.put(u, werte(p));
            }
        }
        stände.put(tag, m);
        while (stände.size() > TAGE) {
            stände.pollFirstEntry();
        }
        save();
    }

    private static double[] werte(Map<String, Object> p) {
        double[] v = new double[FELDER.size()];
        for (int i = 0; i < v.length; i++) {
            v[i] = p.get(FELDER.get(i)) instanceof Number n ? n.doubleValue() : 0;
        }
        return v;
    }

    private void save() throws IOException {
        if (file == null) {
            return;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (var e : stände.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            e.getValue().forEach((u, v) -> {
                List<Object> l = new ArrayList<>();
                for (double d : v) {
                    l.add(d == Math.rint(d) ? (Object) (long) d : (Object) d);
                }
                m.put(u, l);
            });
            out.put(e.getKey().toString(), m);
        }
        Path tmp = file.resolveSibling(file.getFileName() + ".neu");
        Files.writeString(tmp, Json.write(out), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Was jeder in den letzten {@code tage} Tagen getan hat: Unterschied der jetzigen Werte zum Stand von „heute minus
     * tage“ – oder, wenn der fehlt, zum ältesten Stand danach („seit“ nennt den Tag, „vollständig“ sagt, ob es die ganze
     * Spanne ist). Spieler, die es damals noch nicht gab, zählen ab 0 (neu in der Woche). Nur wer etwas getan hat,
     * steht in der Liste, absteigend nach Spielzeit. Dazu, wenn auch die Woche davor bekannt ist, deren Summe.
     */
    synchronized Map<String, Object> zeitraum(LocalDate heute, List<Map<String, Object>> jetzt, int tage) {
        Map<String, Object> out = new LinkedHashMap<>();
        LocalDate ab = heute.minusDays(tage);
        Map.Entry<LocalDate, Map<String, double[]>> basis = stände.ceilingEntry(ab);
        if (basis == null || !basis.getKey().isBefore(heute)) {
            out.put("vorhanden", false);
            out.put("seit", basis == null ? "" : basis.getKey().toString());
            return out;
        }
        List<Map<String, Object>> liste = new ArrayList<>();
        double[] summe = new double[FELDER.size()];
        for (Map<String, Object> p : jetzt) {
            if (!(p.get("uuid") instanceof String u)) {
                continue;
            }
            double[] now = werte(p);
            double[] then = basis.getValue().getOrDefault(u, new double[FELDER.size()]);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("uuid", u);
            m.put("name", String.valueOf(p.get("name")));
            boolean aktiv = false;
            for (int i = 0; i < FELDER.size(); i++) {
                double d = Math.max(0, now[i] - then[i]); // nie negativ (gelöschte Statistik, Namenswechsel)
                summe[i] += d;
                aktiv |= d > 0;
                m.put(FELDER.get(i), zahl(FELDER.get(i), d));
            }
            m.put("neu", !basis.getValue().containsKey(u));
            if (aktiv) {
                liste.add(m);
            }
        }
        liste.sort(Comparator.comparingLong((Map<String, Object> m) -> (Long) m.get("spielzeit_s")).reversed());
        out.put("vorhanden", true);
        out.put("seit", basis.getKey().toString());
        out.put("vollständig", basis.getKey().equals(ab));
        out.put("spieler", liste);
        Map<String, Object> s = new LinkedHashMap<>();
        for (int i = 0; i < FELDER.size(); i++) {
            s.put(FELDER.get(i), zahl(FELDER.get(i), summe[i]));
        }
        out.put("summe", s);
        // Woche davor nur mit beiden Ständen genau auf dem Tag – sonst vergliche man ungleich lange Spannen.
        Map<String, double[]> vorAnfang = stände.get(ab.minusDays(tage));
        Map<String, double[]> vorEnde = stände.get(ab);
        if (vorAnfang != null && vorEnde != null) {
            double spielzeit = 0;
            for (var e : vorEnde.entrySet()) {
                double[] a = vorAnfang.getOrDefault(e.getKey(), new double[FELDER.size()]);
                spielzeit += Math.max(0, e.getValue()[0] - a[0]);
            }
            out.put("vorher_spielzeit_s", (long) spielzeit);
        }
        return out;
    }

    /** Wochenwerte eines Spielers (oder null ohne Stand / ohne Aktivität). */
    synchronized Map<String, Object> spieler(LocalDate heute, Map<String, Object> p, int tage) {
        Map<String, Object> z = zeitraum(heute, List.of(p), tage);
        if (!Boolean.TRUE.equals(z.get("vorhanden"))) {
            return null;
        }
        List<?> l = (List<?>) z.get("spieler");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("seit", z.get("seit"));
        if (!l.isEmpty()) {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) l.get(0);
            out.putAll(m);
        } else {
            for (String f : FELDER) {
                out.put(f, zahl(f, 0));
            }
        }
        return out;
    }

    /**
     * Strecke mit einer Nachkommastelle, alles andere ganz. Als Object, nicht als Ternär-Ausdruck mit long und double:
     * Java hebt dort beide auf double – Spielzeit käme als 7200.0 an (gefunden im SpielerVergleichTest).
     */
    private static Object zahl(String feld, double v) {
        if (feld.equals("strecke_km")) {
            return Math.round(v * 10) / 10.0;
        }
        return (long) v;
    }

    synchronized int size() {
        return stände.size();
    }
}
