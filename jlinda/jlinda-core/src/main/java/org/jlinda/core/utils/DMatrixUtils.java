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
import org.ejml.dense.row.CommonOps_DDRM;
import org.ejml.dense.row.decomposition.lu.LUDecompositionAlt_DDRM;
import org.ejml.dense.row.factory.DecompositionFactory_DDRM;
import org.ejml.dense.row.factory.LinearSolverFactory_DDRM;
import org.ejml.dense.row.linsol.lu.LinearSolverLu_DDRM;
import org.ejml.interfaces.decomposition.CholeskyDecomposition_F64;
import org.ejml.interfaces.linsol.LinearSolverDense;

/**
 * Allocating helpers over EJML {@link DMatrixRMaj} for the jblas {@code DoubleMatrix} idioms jLinda uses:
 * factories, row/column access, the solves, and {@code double[][]} conversion. Element-wise functions are
 * in {@link ElementMath}. All matrices are row-major; vectors are n x 1 unless stated otherwise.
 */
public final class DMatrixUtils {

    private DMatrixUtils() {
    }

    // ---------------------------------------------------------------- factories

    /** Column vector holding a copy of {@code values} (jblas {@code new DoubleMatrix(double[])}). */
    public static DMatrixRMaj column(double... values) {
        return new DMatrixRMaj(values.length, 1, true, values);
    }

    public static DMatrixRMaj ones(int rows, int columns) {
        final DMatrixRMaj m = new DMatrixRMaj(rows, columns);
        CommonOps_DDRM.fill(m, 1.0);
        return m;
    }

    /** Column vector of {@code n} values from {@code lower} to {@code upper}, as jblas {@code linspace}. */
    public static DMatrixRMaj linspace(int lower, int upper, int n) {
        final DMatrixRMaj m = new DMatrixRMaj(n, 1);
        for (int i = 0; i < n; i++) {
            final double t = (double) i / (n - 1);
            m.data[i] = lower * (1 - t) + t * upper;
        }
        return m;
    }

    /** {@code double[][]} indexed [row][column] (jblas {@code toArray2()}). */
    public static double[][] toArray2(DMatrixRMaj m) {
        final double[][] out = new double[m.numRows][m.numCols];
        for (int r = 0; r < m.numRows; r++) {
            System.arraycopy(m.data, r * m.numCols, out[r], 0, m.numCols);
        }
        return out;
    }

    /** Copy of the vector {@code v} (row or column) as an n x 1 column vector. */
    public static DMatrixRMaj asColumn(DMatrixRMaj v) {
        if (!isVector(v)) {
            throw new IllegalArgumentException("asColumn: " + v.numRows + "x" + v.numCols + " is not a vector");
        }
        return new DMatrixRMaj(v.getNumElements(), 1, true, toArray(v));
    }

    /** All elements in storage (row-major) order; for a vector this is its elements in order. */
    public static double[] toArray(DMatrixRMaj m) {
        return java.util.Arrays.copyOf(m.data, m.getNumElements());
    }

    // ---------------------------------------------------------------- shape

    public static boolean isVector(DMatrixRMaj m) {
        return m.numRows == 1 || m.numCols == 1;
    }

    public static boolean isColumnVector(DMatrixRMaj m) {
        return m.numCols == 1;
    }

    // ---------------------------------------------------------------- rows and columns

    /** Row {@code r} as a 1 x columns matrix. */
    public static DMatrixRMaj getRow(DMatrixRMaj m, int r) {
        final DMatrixRMaj out = new DMatrixRMaj(1, m.numCols);
        System.arraycopy(m.data, r * m.numCols, out.data, 0, m.numCols);
        return out;
    }

    /** Column {@code c} as a rows x 1 matrix. */
    public static DMatrixRMaj getColumn(DMatrixRMaj m, int c) {
        final DMatrixRMaj out = new DMatrixRMaj(m.numRows, 1);
        for (int r = 0; r < m.numRows; r++) {
            out.data[r] = m.data[r * m.numCols + c];
        }
        return out;
    }

    /** Copies the elements of vector {@code v} into row {@code r}. */
    public static void putRow(DMatrixRMaj m, int r, DMatrixRMaj v) {
        if (v.getNumElements() != m.numCols) {
            throw new IllegalArgumentException("putRow: vector has " + v.getNumElements() + " elements, need " + m.numCols);
        }
        System.arraycopy(v.data, 0, m.data, r * m.numCols, m.numCols);
    }

    /** Copies the elements of vector {@code v} into column {@code c}. */
    public static void putColumn(DMatrixRMaj m, int c, DMatrixRMaj v) {
        if (v.getNumElements() != m.numRows) {
            throw new IllegalArgumentException("putColumn: vector has " + v.getNumElements() + " elements, need " + m.numRows);
        }
        for (int r = 0; r < m.numRows; r++) {
            m.data[r * m.numCols + c] = v.data[r];
        }
    }

    // ---------------------------------------------------------------- arithmetic

    /** a * b (matrix product), new matrix. */
    public static DMatrixRMaj mmul(DMatrixRMaj a, DMatrixRMaj b) {
        final DMatrixRMaj c = new DMatrixRMaj(a.numRows, b.numCols);
        CommonOps_DDRM.mult(a, b, c);
        return c;
    }

    /** aᵀ * b, new matrix. */
    public static DMatrixRMaj multTransA(DMatrixRMaj a, DMatrixRMaj b) {
        final DMatrixRMaj c = new DMatrixRMaj(a.numCols, b.numCols);
        CommonOps_DDRM.multTransA(a, b, c);
        return c;
    }

    /** aᵀ * a (normal matrix, symmetric), new matrix. */
    public static DMatrixRMaj multInner(DMatrixRMaj a) {
        final DMatrixRMaj c = new DMatrixRMaj(a.numCols, a.numCols);
        CommonOps_DDRM.multInner(a, c);
        return c;
    }

    public static DMatrixRMaj transpose(DMatrixRMaj a) {
        return CommonOps_DDRM.transpose(a, null);
    }

    /** a - b, new matrix. */
    public static DMatrixRMaj sub(DMatrixRMaj a, DMatrixRMaj b) {
        final DMatrixRMaj c = new DMatrixRMaj(a.numRows, a.numCols);
        CommonOps_DDRM.subtract(a, b, c);
        return c;
    }

    /**
     * {row, column} of the first maximum when scanning column by column, skipping NaN, or null for an empty
     * or all-NaN matrix. This is jblas {@code argmax()} on its column-major storage, so ties resolve the same.
     */
    public static int[] argmaxColumnMajor(DMatrixRMaj m) {
        final int rows = m.numRows;
        final int cols = m.numCols;
        double best = Double.NEGATIVE_INFINITY;
        int bestRow = -1;
        int bestCol = -1;
        for (int c = 0; c < cols; c++) {
            for (int r = 0; r < rows; r++) {
                final double v = m.data[r * cols + c];
                if (!Double.isNaN(v) && v > best) {
                    best = v;
                    bestRow = r;
                    bestCol = c;
                }
            }
        }
        return bestRow < 0 ? null : new int[]{bestRow, bestCol};
    }

    /** max |a_ij| (jblas {@code normmax()}). */
    public static double normmax(DMatrixRMaj a) {
        return CommonOps_DDRM.elementMaxAbs(a);
    }

    // ---------------------------------------------------------------- solves

    /**
     * Solves A x = b with LU and partial pivoting (jblas {@code Solve.solve}). A is not modified.
     *
     * @throws IllegalArgumentException if A is not square or is singular, i.e. LU has an exactly zero
     *                                  pivot. That is LAPACK {@code dgesv}'s test, on which jblas threw.
     *                                  EJML's LU always reports success, so the pivots are checked here.
     */
    public static DMatrixRMaj solve(DMatrixRMaj a, DMatrixRMaj b) {
        final LinearSolverDense<DMatrixRMaj> solver = luSolver(a);
        final DMatrixRMaj x = new DMatrixRMaj(a.numCols, b.numCols);
        solver.solve(b, x);
        return x;
    }

    /** LU solver for A, throwing on an exactly zero pivot (see {@link #solve}). A is not modified. */
    private static LinearSolverDense<DMatrixRMaj> luSolver(DMatrixRMaj a) {
        if (a.numRows != a.numCols) {
            throw new IllegalArgumentException("LU solve: matrix is " + a.numRows + "x" + a.numCols);
        }
        final LUDecompositionAlt_DDRM lu = new LUDecompositionAlt_DDRM();
        final LinearSolverLu_DDRM solver = new LinearSolverLu_DDRM(lu);
        solver.setA(a.copy());
        final DMatrixRMaj factors = lu.getLU();
        for (int i = 0; i < a.numRows; i++) {
            if (factors.get(i, i) == 0.0) {
                throw new IllegalArgumentException("LU solve: matrix is singular");
            }
        }
        return solver;
    }

    /**
     * Solver for a symmetric A, standing in for jblas {@code Solve.solveSymmetric} (LAPACK {@code dsysv}).
     * Cholesky is used when A is numerically positive definite, the normal-equation case; otherwise LU with
     * partial pivoting, so an indefinite or ill-conditioned A is solved, not rejected, as {@code dsysv} did.
     * A is not modified; the returned solver also provides {@code invert}.
     *
     * @throws IllegalArgumentException if A holds NaN or infinity, or is exactly singular, the cases on
     *                                  which {@code dsysv} failed
     */
    public static LinearSolverDense<DMatrixRMaj> symmetricSolver(DMatrixRMaj a) {
        requireFinite(a, "symmetric solve");
        final LinearSolverDense<DMatrixRMaj> chol = LinearSolverFactory_DDRM.symmPosDef(a.numRows);
        if (chol.setA(a.copy())) {
            return chol;
        }
        return luSolver(a);
    }

    /**
     * @throws IllegalArgumentException if any element of {@code a} is NaN or infinite. EJML decompositions
     *                                  accept such input and return NaN; the LAPACK routines jblas called
     *                                  ({@code dpotrf}, {@code dsysv}) rejected it.
     */
    public static void requireFinite(DMatrixRMaj a, String what) {
        final double[] d = a.data;
        final int n = a.getNumElements();
        for (int k = 0; k < n; k++) {
            if (!Double.isFinite(d[k])) {
                throw new IllegalArgumentException(what + ": matrix element (" + (k / a.numCols) + ","
                        + (k % a.numCols) + ") is " + d[k]);
            }
        }
    }

    /**
     * Upper-triangular Cholesky factor U with A = Uᵀ U, i.e. jblas {@code Decompose.cholesky(A)}.
     * A is not modified.
     *
     * @throws IllegalArgumentException if A is not positive definite or holds NaN or infinity
     */
    public static DMatrixRMaj choleskyUpper(DMatrixRMaj a) {
        requireFinite(a, "Cholesky");
        final CholeskyDecomposition_F64<DMatrixRMaj> chol = DecompositionFactory_DDRM.chol(a.numRows, false);
        if (!chol.decompose(a.copy())) {
            throw new IllegalArgumentException("Cholesky: matrix is not positive definite");
        }
        return chol.getT(null);
    }
}
