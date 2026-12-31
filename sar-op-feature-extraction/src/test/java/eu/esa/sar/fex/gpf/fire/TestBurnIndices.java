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

/**
 * Unit tests for {@link BurnIndices}, test-plan items 1-2 of
 * {@code docs/Burned-Area-Mapping-Op-Spec.md} §7.
 */
public class TestBurnIndices {

    private static final double DELTA = 1e-9;

    @Test
    public void testCompositeLinearMeanExcludesInvalidSamples() {
        final double[] linear = {5.0, 999.0, 7.0};
        final boolean[] valid = {true, false, true};
        assertEquals(6.0, BurnIndices.compositeLinearIntensity(linear, valid), DELTA);
    }

    @Test
    public void testCompositeAllInvalidIsNaN() {
        final double[] linear = {5.0, 7.0};
        final boolean[] valid = {false, false};
        assertTrue(Double.isNaN(BurnIndices.compositeLinearIntensity(linear, valid)));
    }

    @Test
    public void testRbdPositiveWhenBackscatterDrops() {
        assertEquals(0.05, BurnIndices.rbd(0.1, 0.05), DELTA);
    }

    @Test
    public void testRbdNegativeWhenBackscatterIncreases() {
        assertEquals(-0.05, BurnIndices.rbd(0.05, 0.1), DELTA);
    }

    @Test
    public void testLogRbrSameSignConventionAsRbd() {
        // pre -10 dB, post -13 dB: backscatter dropped 3 dB after the fire -> positive LogRBR.
        assertEquals(3.0, BurnIndices.logRbr(-10.0, -13.0), DELTA);
        assertEquals(-3.0, BurnIndices.logRbr(-13.0, -10.0), DELTA);
    }

    @Test
    public void testRviFormula() {
        // RVI = 4*VH/(VV+VH) = 4*0.05/0.15
        assertEquals(4.0 * 0.05 / 0.15, BurnIndices.rvi(0.1, 0.05), DELTA);
    }

    @Test
    public void testRviDegenerateZeroDenominatorIsNaNNotException() {
        assertTrue(Double.isNaN(BurnIndices.rvi(0.0, 0.0)));
    }

    @Test
    public void testDeltaRviPositiveWhenVegetationStructureLost() {
        assertEquals(0.5, BurnIndices.deltaRvi(1.0, 0.5), DELTA);
    }
}
