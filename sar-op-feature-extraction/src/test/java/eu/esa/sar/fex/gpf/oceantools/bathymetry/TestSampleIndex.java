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

import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Unit tests for {@link SampleIndex}. */
public class TestSampleIndex {

    private static double interpolate(final SampleIndex index, final int x, final int y, final float... values) {
        final double[] result = new double[1];
        index.interpolate(x, y, 2.0, new float[][]{values}, result);
        return result[0];
    }

    @Test
    public void testValueAtSampleAndBetweenTwoSamples() {
        final SampleIndex index = new SampleIndex(5, 1, new int[]{0, 4}, new int[]{0, 0}, 10.0);
        assertEquals(10.0, interpolate(index, 4, 0, 0f, 10f), 0.0);
        assertEquals(5.0, interpolate(index, 2, 0, 0f, 10f), 1e-6);
        assertEquals(1.0, interpolate(index, 1, 0, 0f, 10f), 1e-6); // weights 1 and 1/9
    }

    @Test
    public void testBeyondSearchRadius() {
        final SampleIndex index = new SampleIndex(10, 1, new int[]{0}, new int[]{0}, 2.0);
        assertEquals(5.0, interpolate(index, 2, 0, 5f), 0.0);
        assertTrue(Double.isNaN(interpolate(index, 3, 0, 5f)));
        assertEquals(0, index.findNearest(2, 0));
        assertEquals(-1, index.findNearest(3, 0));
    }

    @Test
    public void testNoSamples() {
        final SampleIndex index = new SampleIndex(2, 2, new int[0], new int[0], 10.0);
        assertTrue(Double.isNaN(interpolate(index, 1, 1)));
        assertEquals(-1, index.findNearest(1, 1));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectsMismatchedArrayLengths() {
        new SampleIndex(2, 2, new int[]{0, 1}, new int[]{0}, 10.0);
    }

    /** The cells must give what a search over all samples gives, also for pixels that are not square. */
    @Test
    public void testIndexedSearchEqualsFullSearch() {
        final int w = 90, h = 70;
        final Random random = new Random(1);
        final int[] sx = new int[60];
        final int[] sy = new int[60];
        final float[] values = new float[60];
        for (int i = 0; i < sx.length; i++) {
            sx[i] = random.nextInt(w);
            sy[i] = random.nextInt(h);
            values[i] = random.nextFloat() * 50f;
        }
        for (final double[] c : new double[][]{{1.0, 1.0, 13.0}, {10.0, 2.5, 60.0}, {3.0, 14.0, 90.0}}) {
            final SampleIndex index = new SampleIndex(w, h, sx, sy, c[0], c[1], c[2]);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    double weights = 0.0, sum = 0.0, best = Double.POSITIVE_INFINITY;
                    int nearest = -1;
                    for (int i = 0; i < sx.length; i++) {
                        final double d2 = Math.pow((x - sx[i]) * c[0], 2) + Math.pow((y - sy[i]) * c[1], 2);
                        if (d2 > c[2] * c[2]) {
                            continue;
                        }
                        if (d2 < best) {
                            best = d2;
                            nearest = i;
                        }
                        weights += 1.0 / d2;
                        sum += values[i] / d2;
                    }
                    assertEquals(nearest, index.findNearest(x, y));
                    final double expected = nearest < 0 ? Double.NaN : best == 0.0 ? values[nearest] : sum / weights;
                    assertEquals(expected, interpolate(index, x, y, values), 1e-3);
                }
            }
        }
    }
}
