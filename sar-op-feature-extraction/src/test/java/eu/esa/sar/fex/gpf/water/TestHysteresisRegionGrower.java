/*
 * Copyright (C) 2026 by Array Systems Computing Inc. http://www.array.ca
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, see http://www.gnu.org/licenses/
 */
package eu.esa.sar.fex.gpf.water;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link HysteresisRegionGrower}, test-plan item 3 of
 * {@code docs/Water-Extent-Mapping-Op-Spec.md} §7.
 * <p>
 * Layout, a 9x9 raster:
 * <ul>
 *   <li>a 3x3 high-confidence seed blob (score 0.9) at the centre</li>
 *   <li>a ring one pixel out (score 0.4, between growThreshold=0.3 and
 *       seedThreshold=0.5) — must be absorbed</li>
 *   <li>everything else (score 0.1, below growThreshold) — must not be absorbed</li>
 * </ul>
 */
public class TestHysteresisRegionGrower {

    private static final int SIZE = 9;
    private static final double SEED_THRESHOLD = 0.5;
    private static final double GROW_THRESHOLD = 0.3;

    private static float[] buildCheckerboard() {
        final float[] scores = new float[SIZE * SIZE];
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                final int idx = y * SIZE + x;
                final int dx = Math.abs(x - 4);
                final int dy = Math.abs(y - 4);
                final int chebyshev = Math.max(dx, dy);
                if (chebyshev <= 1) {
                    scores[idx] = 0.9f; // 3x3 seed blob
                } else if (chebyshev == 2) {
                    scores[idx] = 0.4f; // ring, between grow and seed threshold
                } else {
                    scores[idx] = 0.1f; // background, below grow threshold
                }
            }
        }
        return scores;
    }

    @Test
    public void testSeedBlobIsAlwaysInRegion() {
        final float[] scores = buildCheckerboard();
        final boolean[] result = HysteresisRegionGrower.grow(scores, SIZE, SIZE, SEED_THRESHOLD, GROW_THRESHOLD, 50);
        assertTrue(result[4 * SIZE + 4]); // centre of the blob
    }

    @Test
    public void testRingIsAbsorbedIntoRegion() {
        final float[] scores = buildCheckerboard();
        final boolean[] result = HysteresisRegionGrower.grow(scores, SIZE, SIZE, SEED_THRESHOLD, GROW_THRESHOLD, 50);
        // (4, 2) is chebyshev distance 2 from centre (4,4) -> on the ring
        assertTrue("ring pixel just above growThreshold must be absorbed", result[2 * SIZE + 4]);
    }

    @Test
    public void testBackgroundJustOutsideRingIsNotAbsorbed() {
        final float[] scores = buildCheckerboard();
        final boolean[] result = HysteresisRegionGrower.grow(scores, SIZE, SIZE, SEED_THRESHOLD, GROW_THRESHOLD, 50);
        // (4, 1) is chebyshev distance 3 -> background, below growThreshold
        assertFalse("background pixel below growThreshold must not be absorbed", result[1 * SIZE + 4]);
    }

    @Test
    public void testMaxIterationsCapsGrowthDistance() {
        final float[] scores = new float[SIZE * SIZE];
        // Every pixel is grow-eligible except the single seed, so with an
        // unbounded BFS the whole raster would be absorbed; capping
        // iterations to 1 must limit growth to immediate 8-neighbours only.
        for (int i = 0; i < scores.length; i++) {
            scores[i] = 0.4f;
        }
        final int seedIdx = 4 * SIZE + 4;
        scores[seedIdx] = 0.9f;

        final boolean[] result = HysteresisRegionGrower.grow(scores, SIZE, SIZE, SEED_THRESHOLD, GROW_THRESHOLD, 1);

        assertTrue(result[4 * SIZE + 5]); // immediate neighbour, 1 layer out
        assertFalse("growth must stop after maxIterations layers", result[4 * SIZE + 6]); // 2 layers out
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectsGrowThresholdNotBelowSeedThreshold() {
        HysteresisRegionGrower.grow(new float[]{0.5f}, 1, 1, 0.3, 0.5, 10);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectsNaNSeedThreshold() {
        // Without an explicit NaN check, "growThreshold >= NaN" is false (all NaN comparisons
        // are false in Java), so this would otherwise silently pass validation and return an
        // all-false mask instead of raising.
        HysteresisRegionGrower.grow(new float[]{0.5f}, 1, 1, Double.NaN, 0.3, 10);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectsNaNGrowThreshold() {
        HysteresisRegionGrower.grow(new float[]{0.5f}, 1, 1, 0.5, Double.NaN, 10);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectsScoresLengthMismatch() {
        HysteresisRegionGrower.grow(new float[]{0.5f, 0.5f, 0.5f}, 2, 2, 0.5, 0.3, 10);
    }

    /** A NaN score (not a NaN threshold) is a legitimate "no-data, exclude this pixel" signal, not an error. */
    @Test
    public void testNaNScoreIsExcludedNotRejected() {
        final float[] scores = {Float.NaN, 0.9f, 0.1f, 0.1f};
        final boolean[] result = HysteresisRegionGrower.grow(scores, 2, 2, 0.5, 0.3, 10);
        assertFalse("a NaN score must never be seeded or grown into", result[0]);
        assertTrue(result[1]);
    }

    /**
     * Test-plan item 3's boundary semantics: the `>=` comparisons are load-bearing for pixel
     * classification at the exact threshold value, but were previously untested (every existing
     * fixture used values strictly above/below the thresholds, so a `>` vs `>=` regression would
     * have passed unnoticed).
     */
    @Test
    public void testPixelExactlyAtSeedThresholdIsSeeded() {
        final float[] scores = {(float) SEED_THRESHOLD, 0.0f, 0.0f, 0.0f};
        final boolean[] result = HysteresisRegionGrower.grow(scores, 2, 2, SEED_THRESHOLD, GROW_THRESHOLD, 10);
        assertTrue(result[0]);
    }

    @Test
    public void testPixelExactlyAtGrowThresholdIsAbsorbed() {
        final float[] scores = {0.9f, (float) GROW_THRESHOLD};
        final boolean[] result = HysteresisRegionGrower.grow(scores, 2, 1, SEED_THRESHOLD, GROW_THRESHOLD, 10);
        assertTrue("a neighbour exactly at growThreshold must be absorbed (>=, not >)", result[1]);
    }

    /**
     * Test-plan item 3's "8-connected" claim, isolated to a pure diagonal hop: every existing
     * fixture happened to also be reachable 4-connected, so a regression to true 4-connectivity
     * would have passed every prior test in this file unnoticed.
     */
    @Test
    public void testPureDiagonalNeighbourIsReachable() {
        // 3x3: seed at (0,0), grow-eligible only at the diagonal (1,1); (1,0) and (0,1) are
        // deliberately left below growThreshold so the only path to (1,1) is the diagonal hop.
        final float[] scores = {
                0.9f, 0.0f, 0.0f,
                0.0f, 0.4f, 0.0f,
                0.0f, 0.0f, 0.0f};
        final boolean[] result = HysteresisRegionGrower.grow(scores, 3, 3, SEED_THRESHOLD, GROW_THRESHOLD, 10);
        assertTrue("a pure-diagonal (Chebyshev) neighbour must be reachable under true 8-connectivity",
                result[1 * 3 + 1]);
    }
}
