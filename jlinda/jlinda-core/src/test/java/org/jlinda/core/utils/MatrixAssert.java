/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc.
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
import org.jlinda.core.utils.complex.DComplexMatrix;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Exact element-wise matrix comparisons with the same semantics as jblas {@code equals}: same shape and
 * {@link Arrays#equals(double[], double[])} on the elements.
 */
public final class MatrixAssert {

    private MatrixAssert() {
    }

    public static void assertMatrixEquals(DMatrixRMaj expected, DMatrixRMaj actual) {
        assertEquals("rows", expected.numRows, actual.numRows);
        assertEquals("columns", expected.numCols, actual.numCols);
        final int n = expected.getNumElements();
        assertTrue("expected " + expected + " but was " + actual,
                Arrays.equals(Arrays.copyOf(expected.data, n), Arrays.copyOf(actual.data, n)));
    }

    public static void assertMatrixEquals(DComplexMatrix expected, DComplexMatrix actual) {
        assertEquals("rows", expected.rows, actual.rows);
        assertEquals("columns", expected.columns, actual.columns);
        final int n = 2 * expected.length;
        assertTrue("expected " + expected + " but was " + actual,
                Arrays.equals(Arrays.copyOf(expected.data, n), Arrays.copyOf(actual.data, n)));
    }
}
