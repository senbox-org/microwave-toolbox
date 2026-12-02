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
import org.ejml.interfaces.linsol.LinearSolverDense;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

public class DMatrixUtilsTest {

    @Test
    public void solveReturnsTheSolution() {
        final DMatrixRMaj a = new DMatrixRMaj(new double[][]{{4, -2, 1}, {-2, 4, -2}, {1, -2, 4}});
        final DMatrixRMaj x = new DMatrixRMaj(new double[][]{{1, 0.5}, {-2, 0}, {3, -1}});
        final DMatrixRMaj b = DMatrixUtils.mmul(a, x);
        final DMatrixRMaj aBefore = a.copy();

        final DMatrixRMaj solved = DMatrixUtils.solve(a, b);

        assertArrayEquals(x.data, solved.data, 1e-12);
        assertArrayEquals("A is not modified", aBefore.data, a.data, 0.0);
    }

    @Test(expected = IllegalArgumentException.class)
    public void solveRejectsSingularMatrix() {
        // EJML's LU reports success here; jblas (LAPACK dgesv) threw
        DMatrixUtils.solve(new DMatrixRMaj(new double[][]{{1, 2}, {2, 4}}), DMatrixUtils.column(1, 2));
    }

    @Test(expected = IllegalArgumentException.class)
    public void solveRejectsZeroMatrix() {
        DMatrixUtils.solve(new DMatrixRMaj(3, 3), DMatrixUtils.column(1, 2, 3));
    }

    @Test(expected = IllegalArgumentException.class)
    public void solveRejectsNonSquareMatrix() {
        DMatrixUtils.solve(new DMatrixRMaj(3, 2), DMatrixUtils.column(1, 2, 3));
    }

    @Test
    public void choleskyUpperIsTheUpperFactor() {
        final DMatrixRMaj a = new DMatrixRMaj(new double[][]{{4, 2, -2}, {2, 10, 2}, {-2, 2, 6}});
        final DMatrixRMaj u = DMatrixUtils.choleskyUpper(a);
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < r; c++) {
                assertEquals("below the diagonal", 0.0, u.get(r, c), 0.0);
            }
        }
        assertArrayEquals("U^T U = A", a.data, DMatrixUtils.multInner(u).data, 1e-12);
    }

    @Test(expected = IllegalArgumentException.class)
    public void choleskyUpperRejectsIndefiniteMatrix() {
        DMatrixUtils.choleskyUpper(new DMatrixRMaj(new double[][]{{1, 2}, {2, 1}}));
    }

    @Test(expected = IllegalArgumentException.class)
    public void choleskyUpperRejectsNaN() {
        // EJML's Cholesky accepts NaN (its pivot test is sum <= 0); jblas (LAPACK dpotrf) threw
        DMatrixUtils.choleskyUpper(new DMatrixRMaj(new double[][]{{4, 1}, {1, Double.NaN}}));
    }

    @Test(expected = IllegalArgumentException.class)
    public void choleskyUpperRejectsInfinity() {
        DMatrixUtils.choleskyUpper(new DMatrixRMaj(new double[][]{{Double.POSITIVE_INFINITY, 1}, {1, 4}}));
    }

    @Test
    public void symmetricSolverSolvesPositiveDefiniteSystem() {
        final DMatrixRMaj a = new DMatrixRMaj(new double[][]{{4, -2, 1}, {-2, 4, -2}, {1, -2, 4}});
        final DMatrixRMaj x = DMatrixUtils.column(1, -2, 3);
        final DMatrixRMaj aBefore = a.copy();

        final DMatrixRMaj solved = solveWith(DMatrixUtils.symmetricSolver(a), DMatrixUtils.mmul(a, x));

        assertArrayEquals(x.data, solved.data, 1e-12);
        assertArrayEquals("A is not modified", aBefore.data, a.data, 0.0);
    }

    @Test
    public void symmetricSolverSolvesIndefiniteSystem() {
        // Cholesky fails; jblas Solve.solveSymmetric (dsysv) returned [1/3; 1/3] for this system
        final DMatrixRMaj a = new DMatrixRMaj(new double[][]{{1, 2}, {2, 1}});
        final DMatrixRMaj solved = solveWith(DMatrixUtils.symmetricSolver(a), DMatrixUtils.column(1, 1));
        assertArrayEquals(new double[]{1.0 / 3, 1.0 / 3}, solved.data, 1e-15);
    }

    @Test
    public void symmetricSolverInvertsIndefiniteMatrix() {
        final DMatrixRMaj a = new DMatrixRMaj(new double[][]{{1, 2}, {2, 1}});
        final DMatrixRMaj inv = new DMatrixRMaj(2, 2);
        DMatrixUtils.symmetricSolver(a).invert(inv);
        final DMatrixRMaj identity = DMatrixUtils.mmul(a, inv);
        assertArrayEquals(new double[]{1, 0, 0, 1}, identity.data, 1e-15);
    }

    @Test(expected = IllegalArgumentException.class)
    public void symmetricSolverRejectsSingularMatrix() {
        // dsysv threw on this exactly singular matrix
        DMatrixUtils.symmetricSolver(new DMatrixRMaj(new double[][]{{1, 1}, {1, 1}}));
    }

    @Test(expected = IllegalArgumentException.class)
    public void symmetricSolverRejectsNaN() {
        // dsysv threw on NaN; without the check, LU would return NaN
        DMatrixUtils.symmetricSolver(new DMatrixRMaj(new double[][]{{4, 1}, {1, Double.NaN}}));
    }

    @Test
    public void requireFiniteNamesTheElement() {
        try {
            DMatrixUtils.requireFinite(new DMatrixRMaj(new double[][]{{1, 2, 3}, {4, Double.NaN, 6}}), "test");
            fail("NaN accepted");
        } catch (IllegalArgumentException e) {
            assertEquals("test: matrix element (1,1) is NaN", e.getMessage());
        }
        DMatrixUtils.requireFinite(new DMatrixRMaj(new double[][]{{1, -Double.MAX_VALUE}}), "finite");
    }

    private static DMatrixRMaj solveWith(LinearSolverDense<DMatrixRMaj> solver, DMatrixRMaj b) {
        final DMatrixRMaj x = new DMatrixRMaj(b.numRows, b.numCols);
        solver.solve(b, x);
        return x;
    }

    @Test
    public void argmaxScansColumnByColumn() {
        // two equal maxima: (0,1) comes first by rows, (1,0) comes first by columns, which is what jblas returned
        final DMatrixRMaj m = new DMatrixRMaj(new double[][]{{1, 5, Double.NaN}, {5, 2, 3}});
        assertArrayEquals(new int[]{1, 0}, DMatrixUtils.argmaxColumnMajor(m));
        assertNull(DMatrixUtils.argmaxColumnMajor(new DMatrixRMaj(new double[][]{{Double.NaN}})));
    }
}
