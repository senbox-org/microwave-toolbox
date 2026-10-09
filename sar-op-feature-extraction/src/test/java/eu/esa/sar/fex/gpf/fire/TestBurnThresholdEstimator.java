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
package eu.esa.sar.fex.gpf.fire;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link BurnThresholdEstimator}, test-plan item 3 of
 * {@code docs/Burned-Area-Mapping-Op-Spec.md} §7.
 */
public class TestBurnThresholdEstimator {

    private static final double DELTA = 1e-9;

    @Test
    public void testBackgroundStatsExcludeHotspotPixels() {
        // Background {1,2,3}: mean=2, sample stddev=1. A hotspot value of 1000 must not
        // contribute to either statistic.
        final double[] scores = {1.0, 2.0, 3.0, 1000.0};
        final boolean[] valid = {true, true, true, true};
        final boolean[] hotspot = {false, false, false, true};

        final BurnThresholdEstimator.Thresholds t =
                BurnThresholdEstimator.estimate(scores, valid, hotspot, 3.0, 1.5);

        assertEquals(2.0, t.backgroundMean, DELTA);
        assertEquals(1.0, t.backgroundStdDev, DELTA);
        assertEquals(2.0 + 3.0 * 1.0, t.seedThreshold, DELTA);
        assertEquals(2.0 + 1.5 * 1.0, t.growThreshold, DELTA);
    }

    @Test
    public void testBackgroundStatsExcludeInvalidPixels() {
        final double[] scores = {1.0, 2.0, 3.0, -500.0};
        final boolean[] valid = {true, true, true, false};

        final BurnThresholdEstimator.Thresholds t = BurnThresholdEstimator.estimate(scores, valid, null, 3.0, 1.5);

        assertEquals(2.0, t.backgroundMean, DELTA);
        assertEquals(1.0, t.backgroundStdDev, DELTA);
    }

    @Test
    public void testNullHotspotTreatsEveryValidPixelAsBackground() {
        final double[] scores = {1.0, 2.0, 3.0};
        final boolean[] valid = {true, true, true};

        final BurnThresholdEstimator.Thresholds t = BurnThresholdEstimator.estimate(scores, valid, null, 3.0, 1.5);
        assertEquals(2.0, t.backgroundMean, DELTA);
    }

    @Test
    public void testSinglePixelBackgroundHasZeroStdDev() {
        final double[] scores = {5.0, 999.0};
        final boolean[] valid = {true, true};
        final boolean[] hotspot = {false, true};

        final BurnThresholdEstimator.Thresholds t =
                BurnThresholdEstimator.estimate(scores, valid, hotspot, 3.0, 1.5);

        assertEquals(5.0, t.backgroundMean, DELTA);
        assertEquals(0.0, t.backgroundStdDev, DELTA);
        // Zero-variance background: seedThreshold and growThreshold collapse to the same value -
        // detecting and rejecting this is BurnedAreaMappingOp's job (not this pure class's), so
        // this is intentionally NOT asserted as an error here, only as the degenerate-but-valid
        // statistic it is.
        assertEquals(t.seedThreshold, t.growThreshold, DELTA);
    }

    @Test
    public void testThrowsWhenNoBackgroundPixelsAvailable() {
        final double[] scores = {1.0, 2.0};
        final boolean[] valid = {true, true};
        final boolean[] hotspot = {true, true}; // every valid pixel is also a hotspot

        try {
            BurnThresholdEstimator.estimate(scores, valid, hotspot, 3.0, 1.5);
            fail("Expected an IllegalArgumentException with no valid, non-hotspot background pixels");
        } catch (IllegalArgumentException e) {
            // expected
        }
    }
}
