package com.blackn0va.baumeister;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.blackn0va.baumeister.earth.EarthProjection;
import com.blackn0va.baumeister.earth.ProjectionChoice;

import org.junit.jupiter.api.Test;

/** Städte an ihrer echten Stelle (Wunsch 2026-10-30). */
class CityPlacementTest {

    private static final EarthProjection AIROCEAN = ProjectionChoice.byName(ProjectionChoice.AIROCEAN);

    @Test
    void munichAndNurembergLieWhereTheyBelongRelativeToEachOther() {
        int[] muc = CityPlacement.real(AIROCEAN, 48.1374, 11.5755, 5000).orElseThrow();
        int[] nue = CityPlacement.real(AIROCEAN, 49.4521, 11.0767, 5000).orElseThrow();
        double km = Math.hypot(muc[0] - nue[0], muc[1] - nue[1]) / 1000;
        assertTrue(km > 140 && km < 170, "Abstand wie in echt (~151 km), gemessen " + km);
        assertTrue(nue[1] < muc[1], "Nürnberg liegt nördlich (kleineres z)");
        assertTrue(nue[0] < muc[0], "und etwas westlich");
    }

    @Test
    void aSpotPickedOnTheMapIsBuiltRightThere() {
        // /bm stadt hier (2026-12-17): Kartenstelle → lat/lon (6 Nachkommastellen wie im Befehl) → echte Stelle.
        // Weicht das mehr als zwei Blöcke ab, stünde die Stadt neben dem Rahmen, den man im Dashboard gesetzt hat.
        double[] w = AIROCEAN.toWorld(49.8451, 7.8676);
        int x = (int) Math.round(w[0]) + 137;
        int z = (int) Math.round(w[1]) - 251;
        double[] g = AIROCEAN.toGeo(x, z);
        String query = CityService.geoQuery(g);
        String[] parts = query.split(",");
        int[] back = CityPlacement.real(AIROCEAN, Double.parseDouble(parts[0]), Double.parseDouble(parts[1]), 400)
                .orElseThrow();
        assertTrue(Math.abs(back[0] - x) <= 2 && Math.abs(back[1] - z) <= 2,
                "gewählt " + x + "/" + z + ", gebaut " + back[0] + "/" + back[1]);
    }

    @Test
    void emptySpotIsNamedInPlainWords() {
        // dev01 2026-12-18: x -128 z -4919 der Stadtwelt lag in der Wildnis von Manitoba.
        assertEquals("61,40° N, 97,84° W", CityService.geoText(new double[] {61.40177, -97.84425}));
        assertEquals("33,87° S, 151,21° O", CityService.geoText(new double[] {-33.8688, 151.2093}));
    }

    @Test
    void sameSpotAsInTheEarthWorld() {
        double[] earth = AIROCEAN.toWorld(49.8451, 7.8676);
        int[] city = CityPlacement.real(AIROCEAN, 49.8451, 7.8676, 400).orElseThrow();
        assertEquals(Math.round(earth[0]), city[0]);
        assertEquals(Math.round(earth[1]), city[1]);
    }

    @Test
    void aTownWhoseRadiusWouldCrossTheWorldBorderIsRefused() {
        EarthProjection edge = new EarthProjection() {
            @Override
            public double[] toWorld(double lat, double lon) {
                return new double[] {29_999_000, 0};
            }

            @Override
            public double[] toGeo(double x, double z) {
                return null;
            }
        };
        assertTrue(CityPlacement.real(edge, 0, 0, 2000).isEmpty());
    }
}
