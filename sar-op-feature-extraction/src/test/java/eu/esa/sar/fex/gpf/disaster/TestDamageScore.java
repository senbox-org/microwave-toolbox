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
package eu.esa.sar.fex.gpf.disaster;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link DamageScore}, test-plan items 1-3 of
 * {@code docs/Damage-Proxy-Map-Op-Spec.md} §7.
 */
public class TestDamageScore {

    private static final double EPS = 1e-9;

    /** Test-plan item 1: coherence-loss clamp with a near-zero pre-event baseline. */
    @Test
    public void testCoherenceLossClampNearZeroBaseline() {
        // gammaPreMean is below epsilonCoh, so the epsilon floor (not gammaPreMean) sets the denominator.
        final double dCNorm = DamageScore.coherenceLossNorm(0.05, 0.02, 0.1);
        assertTrue("result must stay within [0,1]", dCNorm >= 0.0 && dCNorm <= 1.0);
        assertEquals((0.05 - 0.02) / 0.1, dCNorm, EPS);
    }

    @Test
    public void testCoherenceLossClampUpperBound() {
        // A huge apparent drop (gammaCo negative, which shouldn't happen physically but must still be handled)
        // clamps to 1.0 rather than exceeding it.
        final double dCNorm = DamageScore.coherenceLossNorm(0.8, -5.0, 0.1);
        assertEquals(1.0, dCNorm, EPS);
    }

    @Test
    public void testCoherenceLossNoLossIsZero() {
        assertEquals(0.0, DamageScore.coherenceLossNorm(0.8, 0.8, 0.1), EPS);
    }

    /** Test-plan item 2: amplitude term mapping. */
    @Test
    public void testAmplitudeChangeScoreMapping() {
        assertEquals(0.0, DamageScore.amplitudeChangeScore(0.0, 6.0), EPS);
        assertEquals(1.0, DamageScore.amplitudeChangeScore(6.0, 6.0), EPS);
        assertEquals(1.0, DamageScore.amplitudeChangeScore(12.0, 6.0), EPS); // clamped, not 2.0
        assertEquals(1.0, DamageScore.amplitudeChangeScore(-12.0, 6.0), EPS); // sign-independent
        assertEquals(0.5, DamageScore.amplitudeChangeScore(3.0, 6.0), EPS);
    }

    @Test
    public void testCombinedScoreWeighting() {
        assertEquals(0.7 * 0.8 + 0.3 * 0.4, DamageScore.combinedScore(0.8, 0.4, 0.7), EPS);
        assertEquals(1.0, DamageScore.combinedScore(1.0, 1.0, 0.7), EPS);
        assertEquals(0.0, DamageScore.combinedScore(0.0, 0.0, 0.7), EPS);
    }

    /** Test-plan item 3: confidence gating. */
    @Test
    public void testConfidenceGatedByLowPreCoherence() {
        assertFalse(DamageScore.isConfident(0.2, 0.3, false, false));
        assertTrue(DamageScore.isConfident(0.3, 0.3, false, false));
        assertTrue(DamageScore.isConfident(0.5, 0.3, false, false));
    }

    @Test
    public void testConfidenceGatedByLayoverShadow() {
        assertFalse(DamageScore.isConfident(0.8, 0.3, true, false));
    }

    @Test
    public void testConfidenceGatedByUrbanMask() {
        assertFalse(DamageScore.isConfident(0.8, 0.3, false, true));
    }

    @Test
    public void testClassifyThreeLevels() {
        assertEquals(DamageProxyMapOp.CLASS_NO_DAMAGE, DamageScore.classify(0.1, 0.3, 0.5));
        assertEquals(DamageProxyMapOp.CLASS_POSSIBLE_DAMAGE, DamageScore.classify(0.3, 0.3, 0.5));
        assertEquals(DamageProxyMapOp.CLASS_POSSIBLE_DAMAGE, DamageScore.classify(0.4, 0.3, 0.5));
        assertEquals(DamageProxyMapOp.CLASS_LIKELY_DAMAGE, DamageScore.classify(0.5, 0.3, 0.5));
        assertEquals(DamageProxyMapOp.CLASS_LIKELY_DAMAGE, DamageScore.classify(0.9, 0.3, 0.5));
    }
}
