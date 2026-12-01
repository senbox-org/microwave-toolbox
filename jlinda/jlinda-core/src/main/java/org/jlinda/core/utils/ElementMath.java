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

/**
 * Element-wise functions on EJML matrices, replacing jblas {@code MatrixFunctions} and
 * {@code Geometry.center}. Each uses the same {@code java.lang.Math} call per element as jblas, so the
 * results are bit-identical. Methods ending in {@code i} work in place and return their argument.
 * <p>
 * {@link #sum}, {@link #mean} and {@link #center} sum in column order on purpose: jblas stored matrices
 * column-major and summed them in storage order, and keeping that order keeps the rounding identical.
 */
public final class ElementMath {

    private ElementMath() {
    }

    public static DMatrixRMaj pow(DMatrixRMaj m, double exponent) {
        return powi(m.copy(), exponent);
    }

    public static DMatrixRMaj powi(DMatrixRMaj m, double exponent) {
        final double[] d = m.data;
        final int n = m.getNumElements();
        for (int k = 0; k < n; k++) {
            d[k] = Math.pow(d[k], exponent);
        }
        return m;
    }

    public static DMatrixRMaj cos(DMatrixRMaj m) {
        final DMatrixRMaj out = m.copy();
        final int n = out.getNumElements();
        for (int k = 0; k < n; k++) {
            out.data[k] = Math.cos(out.data[k]);
        }
        return out;
    }

    public static DMatrixRMaj sin(DMatrixRMaj m) {
        final DMatrixRMaj out = m.copy();
        final int n = out.getNumElements();
        for (int k = 0; k < n; k++) {
            out.data[k] = Math.sin(out.data[k]);
        }
        return out;
    }

    public static DMatrixRMaj sqrti(DMatrixRMaj m) {
        final double[] d = m.data;
        final int n = m.getNumElements();
        for (int k = 0; k < n; k++) {
            d[k] = Math.sqrt(d[k]);
        }
        return m;
    }

    public static DMatrixRMaj abs(DMatrixRMaj m) {
        return absi(m.copy());
    }

    public static DMatrixRMaj absi(DMatrixRMaj m) {
        final double[] d = m.data;
        final int n = m.getNumElements();
        for (int k = 0; k < n; k++) {
            d[k] = Math.abs(d[k]);
        }
        return m;
    }

    /**
     * Subtracts the mean of all elements from every element, in place (jblas {@code Geometry.center},
     * which is {@code m.subi(m.mean())}). The sum runs in column order, as jblas summed its column-major
     * storage, so the mean is bit-identical.
     */
    public static DMatrixRMaj center(DMatrixRMaj m) {
        final double mean = mean(m);
        final double[] d = m.data;
        final int n = m.getNumElements();
        for (int k = 0; k < n; k++) {
            d[k] -= mean;
        }
        return m;
    }

    /** Sum of all elements, accumulated column by column (jblas {@code sum()}). */
    public static double sum(DMatrixRMaj m) {
        final int rows = m.numRows;
        final int cols = m.numCols;
        final double[] d = m.data;
        double sum = 0.0;
        for (int c = 0; c < cols; c++) {
            for (int r = 0; r < rows; r++) {
                sum += d[r * cols + c];
            }
        }
        return sum;
    }

    /** Mean of all elements (jblas {@code mean()}). */
    public static double mean(DMatrixRMaj m) {
        return sum(m) / m.getNumElements();
    }

    /** Smallest element, skipping NaN; +Infinity when there is none (jblas {@code min()}). */
    public static double min(DMatrixRMaj m) {
        double v = Double.POSITIVE_INFINITY;
        final double[] d = m.data;
        final int n = m.getNumElements();
        for (int k = 0; k < n; k++) {
            if (!Double.isNaN(d[k]) && d[k] < v) {
                v = d[k];
            }
        }
        return v;
    }

    /** Largest element, skipping NaN; -Infinity when there is none (jblas {@code max()}). */
    public static double max(DMatrixRMaj m) {
        double v = Double.NEGATIVE_INFINITY;
        final double[] d = m.data;
        final int n = m.getNumElements();
        for (int k = 0; k < n; k++) {
            if (!Double.isNaN(d[k]) && d[k] > v) {
                v = d[k];
            }
        }
        return v;
    }
}
