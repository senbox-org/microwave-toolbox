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
package eu.esa.sar.fex.gpf.snow;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link WetSnowDetector}, test-plan items 1-3 of
 * {@code docs/Wet-Snow-Mapping-Op-Spec.md} §7.
 */
public class TestWetSnowDetector {

    private static final double DELTA = 1e-9;

    @Test
    public void testReferenceCompositeIsLinearMeanNotDbMean() {
        // Two reference samples of very different magnitude: a naive dB-domain average would
        // differ measurably from the correct linear-domain average (Jensen's inequality for the
        // concave log makes a dB-first average a biased-low geometric mean of the power).
        final double[] linear = {1.0, 100.0};
        final boolean[] valid = {true, true};

        final double linearMean = WetSnowDetector.referenceCompositeLinearIntensity(linear, valid);
        assertEquals(50.5, linearMean, DELTA);

        // The WRONG (dB-first) approach: average of 10*log10(1)=0 and 10*log10(100)=20 is 10 dB,
        // i.e. a linear value of 10 - very different from the correct 50.5.
        final double wrongDbFirstLinearEquivalent = Math.pow(10.0, ((0.0 + 20.0) / 2.0) / 10.0);
        assertTrue("sanity check that the two approaches really do diverge for this fixture",
                Math.abs(linearMean - wrongDbFirstLinearEquivalent) > 30.0);
    }

    @Test
    public void testReferenceCompositeExcludesInvalidSamples() {
        final double[] linear = {5.0, 999.0, 7.0};
        final boolean[] valid = {true, false, true};

        final double mean = WetSnowDetector.referenceCompositeLinearIntensity(linear, valid);
        assertEquals(6.0, mean, DELTA); // (5+7)/2, the invalid 999 must not contribute
    }

    @Test
    public void testReferenceCompositeAllInvalidIsNaN() {
        final double[] linear = {5.0, 7.0};
        final boolean[] valid = {false, false};

        final double mean = WetSnowDetector.referenceCompositeLinearIntensity(linear, valid);
        assertTrue(Double.isNaN(mean));
    }

    @Test
    public void testDeltaDbIsSourceMinusReference() {
        assertEquals(-5.0, WetSnowDetector.deltaDb(-20.0, -15.0), DELTA);
        assertEquals(5.0, WetSnowDetector.deltaDb(-10.0, -15.0), DELTA);
    }

    @Test
    public void testClassificationBoundary() {
        final double threshold = -3.0;
        assertEquals(WetSnowMappingOp.CLASS_WET_SNOW, WetSnowDetector.classify(-3.0, threshold)); // exact boundary, "at or below"
        assertEquals(WetSnowMappingOp.CLASS_WET_SNOW, WetSnowDetector.classify(-3.0001, threshold));
        assertEquals(WetSnowMappingOp.CLASS_NOT_WET_SNOW, WetSnowDetector.classify(-2.9999, threshold));
        assertEquals(WetSnowMappingOp.CLASS_NOT_WET_SNOW, WetSnowDetector.classify(0.0, threshold));
    }

    @Test
    public void testConfidenceClampingAndSymmetry() {
        final double threshold = -3.0;
        final double norm = 3.0;

        assertEquals(0.0, WetSnowDetector.confidence(threshold, threshold, norm), DELTA); // right at threshold
        assertEquals(1.0, WetSnowDetector.confidence(threshold - norm, threshold, norm), DELTA); // one norm below
        assertEquals(1.0, WetSnowDetector.confidence(threshold - 10 * norm, threshold, norm), DELTA); // clamped
        assertEquals(1.0, WetSnowDetector.confidence(threshold + 10 * norm, threshold, norm), DELTA); // clamped, other side

        // Symmetry: equidistant on either side of the threshold gives equal confidence magnitude.
        final double below = WetSnowDetector.confidence(threshold - 1.5, threshold, norm);
        final double above = WetSnowDetector.confidence(threshold + 1.5, threshold, norm);
        assertEquals(below, above, DELTA);
    }
}
