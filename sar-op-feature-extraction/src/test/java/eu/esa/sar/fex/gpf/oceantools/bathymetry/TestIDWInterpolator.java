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
package eu.esa.sar.fex.gpf.oceantools.bathymetry;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Unit tests for {@link IDWInterpolator}. */
public class TestIDWInterpolator {

    @Test
    public void testExactSampleLocationReturnsSampleValue() {
        final boolean[] mask = allTrue(4, 4);
        final float[] result = IDWInterpolator.interpolate(4, 4,
                new int[]{1}, new int[]{1}, new float[]{42.0f}, mask, 10.0, 2.0);
        assertEquals(42.0f, result[1 * 4 + 1], 1e-6f);
    }

    @Test
    public void testMidpointBetweenTwoEqualSamplesIsTheirAverage() {
        final boolean[] mask = allTrue(5, 1);
        final float[] result = IDWInterpolator.interpolate(5, 1,
                new int[]{0, 4}, new int[]{0, 0}, new float[]{0.0f, 10.0f}, mask, 10.0, 2.0);
        assertEquals(5.0f, result[2], 0.01f);
    }

    @Test
    public void testOutsideMaskStaysNaNEvenNearASample() {
        final boolean[] mask = allTrue(3, 1);
        mask[1] = false;
        final float[] result = IDWInterpolator.interpolate(3, 1,
                new int[]{0}, new int[]{0}, new float[]{5.0f}, mask, 10.0, 2.0);
        assertTrue(Float.isNaN(result[1]));
    }

    @Test
    public void testBeyondSearchRadiusStaysNaN() {
        final boolean[] mask = allTrue(10, 1);
        final float[] result = IDWInterpolator.interpolate(10, 1,
                new int[]{0}, new int[]{0}, new float[]{5.0f}, mask, 2.0, 2.0);
        assertTrue("pixel at distance 9 must be beyond a search radius of 2", Float.isNaN(result[9]));
        assertFalse("pixel at distance 1 must be within the search radius", Float.isNaN(result[1]));
    }

    @Test
    public void testNoSamplesLeavesEverythingNaN() {
        final boolean[] mask = allTrue(2, 2);
        final float[] result = IDWInterpolator.interpolate(2, 2, new int[0], new int[0], new float[0], mask, 10.0, 2.0);
        for (final float v : result) {
            assertTrue(Float.isNaN(v));
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectsMismatchedArrayLengths() {
        IDWInterpolator.interpolate(2, 2, new int[]{0, 1}, new int[]{0}, new float[]{1.0f}, allTrue(2, 2), 10.0, 2.0);
    }

    private static boolean[] allTrue(final int w, final int h) {
        final boolean[] mask = new boolean[w * h];
        java.util.Arrays.fill(mask, true);
        return mask;
    }
}
