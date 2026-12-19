package com.blackn0va.baumeister.dashboard;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Woran eine gewählte Fläche der Stadtwelt anschließt (2026-12-19, Wunsch: „es muss hier automatisch erkannt werden in
 * der stadtwelt, was anschließt, das muss ja die korrekte karte sein, maßstabgetreu“).
 *
 * Vorher verlangte „Echte Stadt hier bauen“ einen Ortsnamen und setzte dessen Mitte auf die Stelle – neben einer
 * gebauten Stadt entstand ein zweites Stadtzentrum statt der Straßen, die dort wirklich weitergehen. Jetzt baut das
 * Plugin ohne Namen die echte Umgebung der nächsten gebauten Stadt, in deren Rahmen (gleiche Mitte, gleiche Projektion,
 * 1 Block = 1 m) und damit nahtlos (CityNeighbour im Plugin).
 *
 * Das Dashboard rechnet dieselbe Regel vorab aus der Liste „städte“, die das Plugin in dashboard-status.json schreibt:
 * Es zeigt im Vorab-Feld, woran die Fläche anschließt und wo ihre Mitte auf der Erde liegt, und lässt „ohne Ortsnamen
 * bauen“ nur dann zu. Ohne Anschluss nähme das Plugin die Projektion der Erdwelt – in der Stadtwelt fast immer Wildnis,
 * gebaut würde nichts (2026-12-18).
 *
 * Gleich halten mit CityNeighbour: {@link #MAX_LÜCKE}, die Flächen (Ort mit eigener Mitte = Kreis um die Basis,
 * Anschluss = Quadrat um Basis + Versatz), die Lücke zwischen den Rändern (kaufmännisch gerundet), bei gleicher Lücke
 * die nähere Mitte, und die Umkehrung der Projektion (110 540 m je Breiten-, 111 320 m · cos je Längengrad).
 *
 * Threads: rein, beliebig. Fehler: unbrauchbare Einträge der Statusdatei werden übersprungen, nie geraten.
 */
final class StadtAnschluss {

    /** Name der Stadtwelt im Plugin (BaumeisterPlugin.CITY_WORLD). */
    static final String WELT = "stadtwelt";
    /** Größte Lücke, die noch als Anschluss gilt – wie CityNeighbour.MAX_GAP. */
    static final long MAX_LÜCKE = 5_000;
    private static final double M_JE_GRAD_BREITE = 110_540.0;
    private static final double M_JE_GRAD_LÄNGE = 111_320.0;
    private static final long GRENZE = 30_000_000L;
    private static final String[] RICHTUNGEN = {"Ost", "Nordost", "Nord", "Nordwest", "West", "Südwest", "Süd",
        "Südost"};

    /**
     * Eine gebaute Stadt: Mitte lat/lon liegt auf der Basis x/z. Anschluss: Fläche um (x + ax, z + az) mit halber Seite
     * halb; sonst Kreis mit radius um die Basis.
     */
    record Stadt(String ort, String welt, long x, long z, long radius, double lat, double lon, boolean anschluss,
            long ax, long az, long halb) {

        double mitteX() {
            return (double) x + (anschluss ? ax : 0);
        }

        double mitteZ() {
            return (double) z + (anschluss ? az : 0);
        }
    }

    private StadtAnschluss() {
    }

    /** Liste „stadt.städte“ aus dem Inhalt der Statusdatei (BaumeisterLink.status); leer, wenn das Plugin sie nicht hat. */
    static List<Stadt> städte(Map<String, Object> status) {
        List<Stadt> out = new ArrayList<>();
        if (!(status.get("stadt") instanceof Map<?, ?> stadt) || !(stadt.get("städte") instanceof List<?> liste)) {
            return out;
        }
        for (Object o : liste) {
            if (o instanceof Map<?, ?> m) {
                Stadt s = stadt(m);
                if (s != null) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    /** Ein Eintrag oder null, wenn etwas fehlt oder außerhalb liegt (fail-closed: lieber kein Anschluss als ein falscher). */
    static Stadt stadt(Map<?, ?> m) {
        if (!(m.get("ort") instanceof String ort) || ort.isBlank() || !(m.get("welt") instanceof String welt)) {
            return null;
        }
        Long x = ganz(m.get("x"), GRENZE);
        Long z = ganz(m.get("z"), GRENZE);
        Long r = ganz(m.get("radius"), 60_000);
        if (x == null || z == null || r == null || r < 30 || !(m.get("lat") instanceof Number lat)
                || !(m.get("lon") instanceof Number lon) || !(Math.abs(lat.doubleValue()) <= 90)
                || !(Math.abs(lon.doubleValue()) <= 180)) {
            return null;
        }
        if (m.get("anschluss") == null) {
            return new Stadt(ort, welt, x, z, r, lat.doubleValue(), lon.doubleValue(), false, 0, 0, 0);
        }
        if (!(m.get("anschluss") instanceof Map<?, ?> a)) {
            return null;
        }
        Long ax = ganz(a.get("x"), GRENZE);
        Long az = ganz(a.get("z"), GRENZE);
        Long halb = ganz(a.get("halb"), 60_000);
        if (ax == null || az == null || halb == null || halb < 30) {
            return null;
        }
        return new Stadt(ort, welt, x, z, r, lat.doubleValue(), lon.doubleValue(), true, ax, az, halb);
    }

    private static Long ganz(Object o, long grenze) {
        if (!(o instanceof Number n) || n.doubleValue() != Math.rint(n.doubleValue())
                || Math.abs(n.doubleValue()) > grenze) {
            return null;
        }
        return n.longValue();
    }

    /** Lücke zwischen der gewählten Fläche (Quadrat, 2·halb Seite) und der Fläche der Stadt; 0 = berührt/überlappt. */
    static long lücke(Stadt s, long x, long z, long halb) {
        double dx = Math.abs(x - s.mitteX());
        double dz = Math.abs(z - s.mitteZ());
        if (!s.anschluss()) {
            double außen = Math.hypot(Math.max(0, dx - halb), Math.max(0, dz - halb));
            return Math.round(Math.max(0, außen - s.radius()));
        }
        return Math.round(Math.hypot(Math.max(0, dx - halb - s.halb()), Math.max(0, dz - halb - s.halb())));
    }

    /** Die Stadt, an die die Fläche anschließt, mit Lücke; leer = keine in der Stadtwelt bis MAX_LÜCKE. */
    static Optional<Map.Entry<Stadt, Long>> finde(List<Stadt> städte, long x, long z, long halb) {
        Stadt best = null;
        long bestLücke = Long.MAX_VALUE;
        double bestMitte = Double.MAX_VALUE;
        for (Stadt s : städte) {
            if (!WELT.equals(s.welt())) {
                continue;
            }
            long l = lücke(s, x, z, halb);
            if (l > MAX_LÜCKE) {
                continue;
            }
            double mitte = Math.hypot(x - s.mitteX(), z - s.mitteZ());
            if (best == null || l < bestLücke || l == bestLücke && mitte < bestMitte) {
                best = s;
                bestLücke = l;
                bestMitte = mitte;
            }
        }
        return best == null ? Optional.empty() : Optional.of(Map.entry(best, bestLücke));
    }

    /**
     * Antwort für das Vorab-Feld: gefunden, ort, lücke_m, richtung (von der Mitte der Bezugsstadt aus, wie im Namen des
     * Anschlusses), lat/lon der Flächenmitte (5 Nachkommastellen ≈ 1 m) und wie viele Städte die Stadtwelt kennt.
     */
    static Map<String, Object> vorschau(List<Stadt> städte, long x, long z, long halb) {
        Map<String, Object> m = new LinkedHashMap<>();
        Optional<Map.Entry<Stadt, Long>> t = finde(städte, x, z, halb);
        m.put("gefunden", t.isPresent());
        m.put("städte", städte.stream().filter(s -> WELT.equals(s.welt())).count());
        m.put("max_lücke_m", MAX_LÜCKE);
        if (t.isPresent()) {
            Stadt s = t.get().getKey();
            m.put("ort", s.ort());
            m.put("lücke_m", t.get().getValue());
            m.put("richtung", richtung(x - s.x(), z - s.z()));
            double[] g = erde(s, x, z);
            m.put("lat", Math.round(g[0] * 1e5) / 1e5);
            m.put("lon", Math.round(g[1] * 1e5) / 1e5);
        }
        return m;
    }

    /** Erdposition {lat, lon} von x/z im Rahmen der Stadt s – Umkehrung der Projektion des Stadtbaus. */
    static double[] erde(Stadt s, long x, long z) {
        double lat = s.lat() - (double) (z - s.z()) / M_JE_GRAD_BREITE;
        double lon = s.lon() + (double) (x - s.x()) / (M_JE_GRAD_LÄNGE * Math.cos(Math.toRadians(s.lat())));
        return new double[] {lat, lon};
    }

    /** Acht Himmelsrichtungen; Nord ist −z wie in Minecraft. */
    static String richtung(long dx, long dz) {
        if (dx == 0 && dz == 0) {
            return "Mitte";
        }
        double grad = Math.toDegrees(Math.atan2(-(double) dz, dx));
        return RICHTUNGEN[Math.floorMod(Math.round(grad / 45.0), 8)];
    }
}
