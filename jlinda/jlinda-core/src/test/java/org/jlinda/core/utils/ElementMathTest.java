/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. https://www.skywatch.com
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
package org.jlinda.core.utils;

import org.ejml.data.DMatrixRMaj;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

public class ElementMathTest {

    // Row-major {{1e16, 1}, {-1e16, 1}}. Summed by columns (jblas storage order): (1e16 - 1e16) + 1 + 1 = 2.
    // Summed by rows: 1e16 + 1 rounds to 1e16, then - 1e16 + 1 = 1. The two orders give different results.
    private static DMatrixRMaj cancelling() {
        return new DMatrixRMaj(new double[][]{{1e16, 1}, {-1e16, 1}});
    }

    @Test
    public void sumRunsInColumnOrder() {
        assertEquals(2.0, ElementMath.sum(cancelling()), 0.0);
    }

    @Test
    public void meanUsesColumnOrderSum() {
        assertEquals(0.5, ElementMath.mean(cancelling()), 0.0);
    }

    @Test
    public void centerSubtractsTheGlobalMeanInPlace() {
        final DMatrixRMaj m = new DMatrixRMaj(new double[][]{{1, 2, 3}, {4, 5, 9}});
        final DMatrixRMaj out = ElementMath.center(m);
        assertSame(m, out);
        assertArrayEquals(new double[]{-3, -2, -1, 0, 1, 5}, m.data, 0.0);
    }

    @Test
    public void minAndMaxSkipNaN() {
        final DMatrixRMaj m = new DMatrixRMaj(new double[][]{{Double.NaN, 3, -2}, {7, Double.NaN, 0}});
        assertEquals(-2.0, ElementMath.min(m), 0.0);
        assertEquals(7.0, ElementMath.max(m), 0.0);
    }

    @Test
    public void minAndMaxOfAllNaNAreInfinite() {
        // PhaseFilter relies on max() of an all-NaN block being -Infinity, as jblas returned
        final DMatrixRMaj m = new DMatrixRMaj(new double[][]{{Double.NaN, Double.NaN}});
        assertEquals(Double.POSITIVE_INFINITY, ElementMath.min(m), 0.0);
        assertEquals(Double.NEGATIVE_INFINITY, ElementMath.max(m), 0.0);
    }

    @Test
    public void minAndMaxKeepInfinities() {
        final DMatrixRMaj m = new DMatrixRMaj(new double[][]{{Double.NEGATIVE_INFINITY, 1, Double.POSITIVE_INFINITY}});
        assertEquals(Double.NEGATIVE_INFINITY, ElementMath.min(m), 0.0);
        assertEquals(Double.POSITIVE_INFINITY, ElementMath.max(m), 0.0);
    }

    @Test
    public void elementWiseFunctions() {
        final DMatrixRMaj m = new DMatrixRMaj(new double[][]{{-4, 0.5}, {9, -0.25}});

        assertArrayEquals(new double[]{16, 0.25, 81, 0.0625}, ElementMath.pow(m, 2).data, 0.0);
        assertArrayEquals(new double[]{4, 0.5, 9, 0.25}, ElementMath.abs(m).data, 0.0);
        assertArrayEquals(new double[]{Math.cos(-4), Math.cos(0.5), Math.cos(9), Math.cos(-0.25)},
                ElementMath.cos(m).data, 0.0);
        assertArrayEquals(new double[]{Math.sin(-4), Math.sin(0.5), Math.sin(9), Math.sin(-0.25)},
                ElementMath.sin(m).data, 0.0);
        assertArrayEquals("non-i variants do not modify the input",
                new double[]{-4, 0.5, 9, -0.25}, m.data, 0.0);

        final DMatrixRMaj s = new DMatrixRMaj(new double[][]{{4, 9}});
        assertSame(s, ElementMath.sqrti(s));
        assertArrayEquals(new double[]{2, 3}, s.data, 0.0);
    }
}
