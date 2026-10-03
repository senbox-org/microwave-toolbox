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

    /**
     * Direction-only checks (above) would not catch a scale error (wrong
     * multiplier, log base, missing n) that happened to preserve direction
     * — an adversarial review flagged this gap. Hand-computed:
     * cos(40 deg)=0.76604, cos(30 deg)=0.86603, ratio=0.88454,
     * log10=-0.05327, *10*1.0=-0.5327, corrected = -20 - (-0.5327) = -19.4673.
     */
    @Test
    public void testIncidenceAngleNormalizationExactMagnitude() {
        assertEquals(-19.4672333, IceClassificationRules.normalizeIncidenceAngle(-20.0, 40.0, 30.0, 1.0), 1e-6);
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

    /**
     * A misconfigured/inverted threshold set (hvOpenWaterMax == hvDeformedMin) is never
     * validated by the operator (it's a plausible operator-UI typo, not a crash), but the
     * cascade itself must still resolve deterministically rather than depend on evaluation
     * order in a way that could regress silently: the open-water branch is checked first, so
     * it always wins a tie.
     */
    @Test
    public void testClassifyTiedThresholdsAreDeterministic() {
        final double tied = -16.0; // hvOpenWaterMax == hvDeformedMin == hhOpenWaterMax
        // crossPolDb/coPolDb sit exactly on the tied value, satisfying BOTH the open-water "<="
        // and the deformed-ice ">=" conditions simultaneously.
        assertEquals("open-water branch (checked first) must win when hvOpenWaterMax == hvDeformedMin",
                IceClassificationRules.OPEN_WATER,
                IceClassificationRules.classify(tied, tied, tied, tied, tied, null, null, null));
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
                HV_OPEN, HH_OPEN, HV_DEFORMED, null, null, 5.0, 20.0), EPS);
    }

    @Test
    public void testConfidenceIsOneFarFromAnyBoundary() {
        // crossPolDb is 10 dB from hvOpenWaterMax/hvDeformedMin and coPolDb is far from hhOpenWaterMax;
        // with confidenceNormDb=5.0 the normalized distance clamps to 1.0.
        assertEquals(1.0, IceClassificationRules.confidence(-40.0, -34.0, null,
                HV_OPEN, HH_OPEN, HV_DEFORMED, null, null, 5.0, 20.0), EPS);
    }

    /**
     * The fixed dimensional-inconsistency case: a contrast value moderately
     * far (in contrast-units) from its threshold must NOT automatically
     * saturate to confidence=1.0 just because that raw distance is large
     * relative to a dB-scaled normalizer — it needs its own
     * confidenceNormContrast scale. Backscatter here is far from every dB
     * threshold (confidenceFromDb clamps to 1.0 on its own), so the result
     * is entirely driven by the contrast term, isolating what's being tested.
     */
    @Test
    public void testConfidenceContrastTermUsesItsOwnNormalizer() {
        // contrast is 10 units from its threshold; confidenceNormContrast=20 -> 10/20=0.5, not 1.0.
        final double confidence = IceClassificationRules.confidence(-40.0, -34.0, 50.0,
                HV_OPEN, HH_OPEN, HV_DEFORMED, 40.0, null, 5.0, 20.0);
        assertEquals(0.5, confidence, EPS);
    }

    @Test
    public void testConfidenceIsMinOfDbAndContrastSubScores() {
        // Backscatter is far from every dB threshold (confidenceFromDb would clamp to 1.0 alone),
        // but contrast is close to its threshold (confidenceFromContrast is small) -> overall
        // confidence must be driven down by the contrast term, not swamped by the dB term.
        final double confidence = IceClassificationRules.confidence(-40.0, -34.0, 41.0,
                HV_OPEN, HH_OPEN, HV_DEFORMED, 40.0, null, 5.0, 20.0);
        assertEquals(1.0 / 20.0, confidence, EPS);
    }
}
