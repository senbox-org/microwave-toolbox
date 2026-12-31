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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link FuzzyMembership}, covering test-plan items 1 and 2
 * of {@code docs/Water-Extent-Mapping-Op-Spec.md} §7.
 */
public class TestFuzzyMembership {

    private static final double EPS = 1e-9;

    @Test
    public void testSigmoidAtThresholdIsHalf() {
        assertEquals(0.5, FuzzyMembership.sigmoid(-17.0, -17.0, 2.0), EPS);
        assertEquals(0.5, FuzzyMembership.sigmoid(0.0, 0.0, 5.0), EPS);
    }

    @Test
    public void testSigmoidIsMonotonicallyDecreasingForPositiveSteepness() {
        final double a = -17.0;
        final double b = 2.0;
        double previous = FuzzyMembership.sigmoid(-40.0, a, b);
        for (double x = -39.0; x <= 10.0; x += 1.0) {
            final double current = FuzzyMembership.sigmoid(x, a, b);
            assertTrue("sigmoid must decrease as x increases (x=" + x + ")", current < previous);
            previous = current;
        }
    }

    @Test
    public void testSigmoidIsBounded() {
        // Extreme x (e.g. +-1000) saturates (x-a)/b well past where exp()
        // under/overflows double precision, so 1/(1+exp(...)) rounds to
        // exactly 1.0 or 0.0 — true in the limit, but useless for asserting
        // "< 1.0" / "> 0.0" as a bounds check. Pick offsets large enough to
        // be deep in each tail but still numerically distinct from 0/1.
        assertTrue(FuzzyMembership.sigmoid(-45.0, -17.0, 2.0) < 1.0);
        assertTrue(FuzzyMembership.sigmoid(-45.0, -17.0, 2.0) > 0.99);
        assertTrue(FuzzyMembership.sigmoid(11.0, -17.0, 2.0) > 0.0);
        assertTrue(FuzzyMembership.sigmoid(11.0, -17.0, 2.0) < 0.01);
    }

    @Test
    public void testWeightedGeometricMeanAllOnesWeightsEqually() {
        final double[] memberships = {0.8, 0.6, 0.9};
        final double[] weights = {1.0, 1.0, 1.0};
        final double expected = Math.pow(0.8 * 0.6 * 0.9, 1.0 / 3.0);
        assertEquals(expected, FuzzyMembership.weightedGeometricMean(memberships, weights), 1e-6);
    }

    /**
     * Test-plan item 2: dropping an inactive term (e.g. no HAND band) and
     * renormalizing the remaining weights must give the same result as
     * scaling the active-only weights by any positive constant — i.e. the
     * combination is scale-invariant, which is exactly what "renormalize to
     * sum to 1" means in practice.
     */
    @Test
    public void testWeightRenormalizationIsScaleInvariant() {
        final double[] memberships = {0.8, 0.6, 0.3}; // VV, VH, slope (no HAND term)
        final double[] unnormalizedWeights = {0.35, 0.35, 0.15}; // sums to 0.85, not 1.0
        final double[] normalizedWeights = {0.35 / 0.85, 0.35 / 0.85, 0.15 / 0.85};

        final double resultUnnormalized = FuzzyMembership.weightedGeometricMean(memberships, unnormalizedWeights);
        final double resultNormalized = FuzzyMembership.weightedGeometricMean(memberships, normalizedWeights);

        assertEquals("weightedGeometricMean must renormalize internally", resultNormalized, resultUnnormalized, 1e-9);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testWeightedGeometricMeanRejectsMismatchedLengths() {
        FuzzyMembership.weightedGeometricMean(new double[]{0.5, 0.5}, new double[]{1.0});
    }

    @Test(expected = IllegalArgumentException.class)
    public void testWeightedGeometricMeanRejectsZeroWeightSum() {
        FuzzyMembership.weightedGeometricMean(new double[]{0.5, 0.5}, new double[]{0.0, 0.0});
    }
}
