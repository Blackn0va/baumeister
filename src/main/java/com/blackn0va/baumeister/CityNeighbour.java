package com.blackn0va.baumeister;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Was in der Stadtwelt an eine gewählte Fläche anschließt (2026-12-19, Wunsch aus dem Dashboard: „es muss hier
 * automatisch erkannt werden in der stadtwelt, was anschließt, das muss ja die korrekte karte sein, maßstabgetreu“).
 *
 * Vorher verlangte „Echte Stadt hier bauen“ einen Ortsnamen und setzte die Mitte dieses Orts auf die gewählte Stelle.
 * Neben einer gebauten Stadt entstand so ein zweites Stadtzentrum statt der Straßen, die in Wirklichkeit dort
 * weitergehen. Ohne Namen rechnete das Plugin die Stelle über die Projektion der Erdwelt um – die Städte der Stadtwelt
 * stehen aber meist nicht an ihrer Erdwelt-Stelle, die Fläche lag dann irgendwo in Kanada.
 *
 * Jetzt ist die nächste gebaute Stadt derselben Welt der Bezug: Ihre Mitte (lat/lon) liegt auf ihrer Basis (x/z), und
 * 1 Block = 1 m in derselben Projektion wie beim Bau (OsmImport.around). Damit hat jede Stelle daneben genau eine echte
 * Erdposition, und CityStages.Extension baut dort im Rahmen dieser Stadt weiter.
 *
 * Bezug ist die Stadt, deren Fläche der gewählten am nächsten liegt (Lücke zwischen den Rändern; bei gleicher Lücke die
 * nähere Mitte), höchstens {@link #MAX_GAP} entfernt. Weiter weg ist es kein Anschluss mehr, sondern eine andere Stadt
 * (Ortsname) – und die Projektion um eine ferne Mitte verzerrt: Bei 49° N ist 5 km nördlich der Mitte eine Strecke in
 * Ost-West-Richtung um knapp 0,1 % zu lang (tan φ · Abstand / Erdradius), 50 km nördlich um knapp 1 %.
 *
 * Die Vorschau im Dashboard (StadtAnschluss) rechnet dieselbe Regel – MAX_GAP, Flächen und Lücke dort gleich halten.
 *
 * Threads: rein, beliebig. Fehler: keine; leer = kein Anschluss.
 */
final class CityNeighbour {

    /** Größte Lücke zwischen gewählter Fläche und gebauter Stadt, die noch als Anschluss gilt (Blöcke = Meter). */
    static final int MAX_GAP = 5_000;
    /** Wie OsmImport.project – die Umkehrung muss genau dessen Vorwärtsrechnung treffen (CityNeighbourTest). */
    private static final double M_PER_DEG_LAT = 110_540.0;
    private static final double M_PER_DEG_LON = 111_320.0;
    private static final String[] DIRECTIONS = {"Ost", "Nordost", "Nord", "Nordwest", "West", "Südwest", "Süd",
        "Südost"};

    /** Bezugsstadt und Lücke in Blöcken (0 = berührt oder überlappt die gewählte Fläche). */
    record Match(CityResume.State city, int gap) {
    }

    private CityNeighbour() {
    }

    /** Fläche um (x, z) mit halber Seite half in world; leer, wenn dort keine gebaute Stadt anschließt. */
    static Optional<Match> find(List<CityResume.State> cities, String world, int x, int z, int half) {
        Match best = null;
        double bestCentre = Double.MAX_VALUE;
        for (CityResume.State c : cities) {
            if (!c.world().equals(world)) {
                continue;
            }
            int gap = gap(c, x, z, half);
            if (gap > MAX_GAP) {
                continue;
            }
            double centre = Math.hypot((double) x - centreX(c), (double) z - centreZ(c));
            if (best == null || gap < best.gap() || gap == best.gap() && centre < bestCentre) {
                best = new Match(c, gap);
                bestCentre = centre;
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * Lücke zwischen der gewählten Fläche (Quadrat mit 2·half Seite) und der Fläche der Stadt: Ort mit eigener Mitte =
     * Kreis mit seinem Radius um die Basis, Anschluss = Quadrat um seine Mitte. Kaufmännisch gerundet.
     */
    static int gap(CityResume.State c, int x, int z, int half) {
        CityStages.Extension e = c.extension();
        double dx = Math.abs((double) x - centreX(c));
        double dz = Math.abs((double) z - centreZ(c));
        if (e == null) {
            double out = Math.hypot(Math.max(0, dx - half), Math.max(0, dz - half));
            return (int) Math.round(Math.max(0, out - c.radius()));
        }
        return (int) Math.round(Math.hypot(Math.max(0, dx - half - e.half()), Math.max(0, dz - half - e.half())));
    }

    private static double centreX(CityResume.State c) {
        return (double) c.x() + (c.extension() == null ? 0 : c.extension().x());
    }

    private static double centreZ(CityResume.State c) {
        return (double) c.z() + (c.extension() == null ? 0 : c.extension().z());
    }

    /** Erdposition {lat, lon} der Stelle x/z im Rahmen der Stadt c – Umkehrung von OsmImport.project um ihre Mitte. */
    static double[] geo(CityResume.State c, int x, int z) {
        double lat = c.lat() - ((double) z - c.z()) / M_PER_DEG_LAT;
        double lon = c.lon() + ((double) x - c.x()) / (M_PER_DEG_LON * Math.cos(Math.toRadians(c.lat())));
        return new double[] {lat, lon};
    }

    /**
     * Name des Anschlusses: Grundname der Bezugsstadt (ohne „Anschluss …“, auch bei einem Anschluss an einen Anschluss),
     * „Anschluss“ und die Himmelsrichtung von ihrer Mitte aus; ist der Name schon vergeben, eine Zahl dahinter. Eigener
     * Name, weil das Städteverzeichnis je Name einen Eintrag hält – unter dem Namen der Bezugsstadt ersetzte der
     * Anschluss deren Eintrag, und /bm ort &lt;Stadt&gt; &lt;Straße&gt; fände die Straßen der Stadt nicht mehr.
     */
    static String name(CityResume.State ref, int dx, int dz, Collection<String> taken) {
        String root = ref.place().replaceFirst("\\s+Anschluss(\\s.*)?$", "");
        Set<String> keys = taken.stream().map(CityIndex::key).collect(Collectors.toSet());
        String base = root + " Anschluss " + direction(dx, dz);
        String name = base;
        for (int n = 2; keys.contains(CityIndex.key(name)); n++) {
            name = base + " " + n;
        }
        return name;
    }

    /** Himmelsrichtung von der Mitte zu (dx, dz), acht Richtungen; Nord ist −z wie in Minecraft. */
    static String direction(int dx, int dz) {
        if (dx == 0 && dz == 0) {
            return "Mitte";
        }
        double deg = Math.toDegrees(Math.atan2(-(double) dz, dx));
        return DIRECTIONS[Math.floorMod(Math.round(deg / 45.0), 8)];
    }
}
