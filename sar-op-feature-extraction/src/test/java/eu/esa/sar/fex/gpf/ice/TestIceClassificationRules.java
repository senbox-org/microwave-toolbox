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
package eu.esa.sar.fex.gpf.ice;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * Unit tests for {@link IceClassificationRules}, test-plan items 1-3 of
 * {@code docs/Sea-Ice-Classification-Op-Spec.md} §7.
 */
public class TestIceClassificationRules {

    private static final double EPS = 1e-9;
    private static final double HV_OPEN = -24.0;
    private static final double HH_OPEN = -16.0;
    private static final double HV_DEFORMED = -16.0;

    /** Test-plan item 1: eq. 1 at theta == thetaRef is a no-op, and the correction direction matches physics. */
    @Test
    public void testIncidenceAngleNormalizationNoOpAtReference() {
        assertEquals(-20.0, IceClassificationRules.normalizeIncidenceAngle(-20.0, 30.0, 30.0, 1.0), EPS);
    }

    @Test
    public void testIncidenceAngleNormalizationDirection() {
        // Backscatter falls off with increasing incidence angle; at theta > thetaRef the raw
        // measurement is already attenuated, so the correction must ADD back a positive amount.
        final double corrected = IceClassificationRules.normalizeIncidenceAngle(-20.0, 40.0, 30.0, 1.0);
        assertEquals("correction at theta > thetaRef must increase (less negative) the dB value",
                1, Double.compare(corrected, -20.0));
    }

    /** Test-plan item 2: rule cascade, including boundary pixels and the texture sub-conditions. */
    @Test
    public void testClassifyOpenWater() {
        assertEquals(IceClassificationRules.OPEN_WATER,
                IceClassificationRules.classify(-20.0, -28.0, HV_OPEN, HH_OPEN, HV_DEFORMED, null, null, null));
    }

    @Test
    public void testClassifyOpenWaterAtExactBoundary() {
        // "<=" in the spec's rule cascade: pixels exactly at the threshold are open water.
        assertEquals(IceClassificationRules.OPEN_WATER,
                IceClassificationRules.classify(HH_OPEN, HV_OPEN, HV_OPEN, HH_OPEN, HV_DEFORMED, null, null, null));
    }

    @Test
    public void testClassifyDeformedIceByHV() {
        assertEquals(IceClassificationRules.DEFORMED_ICE,
                IceClassificationRules.classify(-10.0, -14.0, HV_OPEN, HH_OPEN, HV_DEFORMED, null, null, null));
    }

    @Test
    public void testClassifyLevelIceInBetween() {
        assertEquals(IceClassificationRules.LEVEL_ICE,
                IceClassificationRules.classify(-18.0, -20.0, HV_OPEN, HH_OPEN, HV_DEFORMED, null, null, null));
    }

    @Test
    public void testClassifyDeformedIceByContrastEvenWhenHVBelowThreshold() {
        // HV is below hvDeformedMin, but an active, exceeded contrast threshold still triggers deformed.
        assertEquals(IceClassificationRules.DEFORMED_ICE,
                IceClassificationRules.classify(-18.0, -20.0, HV_OPEN, HH_OPEN, HV_DEFORMED, 50.0, null, 40.0));
    }

    @Test
    public void testClassifyNotOpenWaterWhenContrastExceedsOpenWaterMax() {
        // HH/HV both look open-water-like, but an active contrast threshold vetoes it.
        assertEquals(IceClassificationRules.LEVEL_ICE,
                IceClassificationRules.classify(-20.0, -28.0, HV_OPEN, HH_OPEN, HV_DEFORMED, 10.0, 5.0, null));
    }

    @Test
    public void testClassifyIgnoresInactiveNullContrastThresholds() {
        // contrast is supplied but both thresholds are null (not yet calibrated) -> texture sub-conditions inactive.
        assertEquals(IceClassificationRules.OPEN_WATER,
                IceClassificationRules.classify(-20.0, -28.0, HV_OPEN, HH_OPEN, HV_DEFORMED, 999.0, null, null));
    }

    /** Test-plan item 3: low-wind gating. */
    @Test
    public void testLowWindGateReassignsOpenWater() {
        assertEquals(IceClassificationRules.AMBIGUOUS_LOW_WIND,
                IceClassificationRules.applyLowWindGate(IceClassificationRules.OPEN_WATER, 1.5, 3.0));
    }

    @Test
    public void testLowWindGateReassignsLevelIce() {
        assertEquals(IceClassificationRules.AMBIGUOUS_LOW_WIND,
                IceClassificationRules.applyLowWindGate(IceClassificationRules.LEVEL_ICE, 1.5, 3.0));
    }

    @Test
    public void testLowWindGateLeavesDeformedIceUnaffected() {
        assertEquals(IceClassificationRules.DEFORMED_ICE,
                IceClassificationRules.applyLowWindGate(IceClassificationRules.DEFORMED_ICE, 1.5, 3.0));
    }

    @Test
    public void testLowWindGateInactiveAboveThreshold() {
        assertEquals(IceClassificationRules.OPEN_WATER,
                IceClassificationRules.applyLowWindGate(IceClassificationRules.OPEN_WATER, 5.0, 3.0));
    }

    @Test
    public void testLowWindGateInactiveWhenWindSpeedNotSupplied() {
        assertEquals(IceClassificationRules.OPEN_WATER,
                IceClassificationRules.applyLowWindGate(IceClassificationRules.OPEN_WATER, null, 3.0));
    }

    @Test
    public void testConfidenceIsZeroAtExactBoundary() {
        assertEquals(0.0, IceClassificationRules.confidence(HH_OPEN, HV_OPEN, null,
                HV_OPEN, HH_OPEN, HV_DEFORMED, null, null, 5.0), EPS);
    }

    @Test
    public void testConfidenceIsOneFarFromAnyBoundary() {
        // crossPolDb is 10 dB from hvOpenWaterMax/hvDeformedMin and coPolDb is far from hhOpenWaterMax;
        // with confidenceNormDb=5.0 the normalized distance clamps to 1.0.
        assertEquals(1.0, IceClassificationRules.confidence(-40.0, -34.0, null,
                HV_OPEN, HH_OPEN, HV_DEFORMED, null, null, 5.0), EPS);
    }
}
