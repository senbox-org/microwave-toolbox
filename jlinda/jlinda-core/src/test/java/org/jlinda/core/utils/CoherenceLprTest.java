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

import org.apache.commons.math3.util.FastMath;
import org.ejml.data.DMatrixRMaj;
import org.ejml.dense.row.CommonOps_DDRM;
import org.ejml.dense.row.factory.LinearSolverFactory_DDRM;
import org.ejml.interfaces.linsol.LinearSolverDense;
import org.jlinda.core.utils.complex.DComplex;
import org.jlinda.core.utils.complex.DComplexMatrix;
import org.junit.Test;

import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Coherence with local phase-ramp removal ({@link SarUtils#coherence_LPR}).
 */
public class CoherenceLprTest {

    private static final int ROWS = 12;
    private static final int COLS = 15;

    /** Interferogram exp(i (a r + b c)) of unit amplitude, with matching norms (|ref|^2, |sec|^2) = (1, 1). */
    private static DComplexMatrix[] ramp(double a, double b) {
        final DComplexMatrix ifg = new DComplexMatrix(ROWS, COLS);
        final DComplexMatrix norms = new DComplexMatrix(ROWS, COLS);
        for (int r = 0; r < ROWS; r++) {
            for (int c = 0; c < COLS; c++) {
                final double phi = a * r + b * c;
                ifg.put(r, c, new DComplex(Math.cos(phi), Math.sin(phi)));
                norms.put(r, c, new DComplex(1, 1));
            }
        }
        return new DComplexMatrix[]{ifg, norms};
    }

    @Test
    public void linearRampGivesFullCoherenceForEveryWindowShape() {
        final DComplexMatrix[] in = ramp(0.4, -0.7);
        // 1-wide windows used to give a singular 2x2 normal matrix; CoherenceOp produces them with square pixels
        final int[][] windows = {{3, 5}, {1, 5}, {5, 1}, {1, 1}};
        for (int[] w : windows) {
            final DMatrixRMaj coh = SarUtils.coherence_LPR(in[0], in[1], w[0], w[1]);
            assertEquals(ROWS - w[0] + 1, coh.numRows);
            assertEquals(COLS - w[1] + 1, coh.numCols);
            for (int k = 0; k < coh.getNumElements(); k++) {
                assertEquals("window " + w[0] + "x" + w[1] + ", element " + k, 1.0, coh.data[k], 1e-12);
            }
        }
        // without ramp removal the same data decorrelates
        final DMatrixRMaj plain = SarUtils.coherence3(in[0], in[1], 3, 5);
        assertTrue(plain.get(0, 0) < 0.9);
    }

    @Test
    public void matchesTwoByTwoLeastSquaresSolve() {
        final Random rnd = new Random(7);
        final DComplexMatrix ifg = new DComplexMatrix(ROWS, COLS);
        final DComplexMatrix norms = new DComplexMatrix(ROWS, COLS);
        for (int k = 0; k < ROWS * COLS; k++) {
            ifg.data[2 * k] = rnd.nextGaussian();
            ifg.data[2 * k + 1] = rnd.nextGaussian();
            norms.data[2 * k] = 0.5 + rnd.nextDouble();
            norms.data[2 * k + 1] = 0.5 + rnd.nextDouble();
        }
        final int winL = 3;
        final int winP = 4;
        final DMatrixRMaj coh = SarUtils.coherence_LPR(ifg, norms, winL, winP);
        final DMatrixRMaj ref = referenceLpr(ifg, norms, winL, winP);
        for (int k = 0; k < coh.getNumElements(); k++) {
            assertEquals("element " + k, ref.data[k], coh.data[k], 0.0);
        }
    }

    /** The general least-squares formulation: design matrix A, normal matrix AtA solved by LU per pixel. */
    private static DMatrixRMaj referenceLpr(DComplexMatrix input, DComplexMatrix norms, int winL, int winP) {
        final int cols = input.columns;
        final int resRows = input.rows - winL + 1;
        final int resCols = cols - winP + 1;
        final double[] phase = new double[input.rows * cols];
        for (int k = 0; k < phase.length; k++) {
            phase[k] = FastMath.atan2(input.data[2 * k + 1], input.data[2 * k]);   // as SarUtils.angle
        }
        final int nPoints = (winL - 1) * winP + winL * (winP - 1);
        final DMatrixRMaj a = new DMatrixRMaj(nPoints, 2);
        final DMatrixRMaj b = new DMatrixRMaj(nPoints, 1);
        final DMatrixRMaj ata = new DMatrixRMaj(2, 2);
        final DMatrixRMaj atb = new DMatrixRMaj(2, 1);
        final DMatrixRMaj x = new DMatrixRMaj(2, 1);
        final LinearSolverDense<DMatrixRMaj> lu = LinearSolverFactory_DDRM.lu(2);
        final DMatrixRMaj result = new DMatrixRMaj(resRows, resCols);
        for (int r = 0; r < resRows; r++) {
            for (int c = 0; c < resCols; c++) {
                int k = 0;
                for (int i = 0; i < winL; i++) {
                    for (int j = 0; j < winP; j++) {
                        final int here = (r + i) * cols + (c + j);
                        if (i < winL - 1) {
                            final double d = phase[here + cols] - phase[here];
                            a.set(k, 0, 1);
                            a.set(k, 1, 0);
                            b.data[k++] = Math.atan2(Math.sin(d), Math.cos(d));
                        }
                        if (j < winP - 1) {
                            final double d = phase[here + 1] - phase[here];
                            a.set(k, 0, 0);
                            a.set(k, 1, 1);
                            b.data[k++] = Math.atan2(Math.sin(d), Math.cos(d));
                        }
                    }
                }
                CommonOps_DDRM.multTransA(a, a, ata);
                CommonOps_DDRM.multTransA(a, b, atb);
                lu.setA(ata.copy());
                lu.solve(atb, x);
                double sir = 0, sii = 0, snr = 0, sni = 0;
                for (int i = 0; i < winL; i++) {
                    for (int j = 0; j < winP; j++) {
                        final int q = 2 * ((r + i) * cols + (c + j));
                        final double ramp = x.get(0) * (i - winL / 2.0) + x.get(1) * (j - winP / 2.0);
                        final double cr = Math.cos(ramp);
                        final double ci = -Math.sin(ramp);
                        final double ar = input.data[q], ai = input.data[q + 1];
                        sir += ar * cr - ai * ci;
                        sii += ar * ci + ai * cr;
                        snr += norms.data[q];
                        sni += norms.data[q + 1];
                    }
                }
                final double product = snr * sni;
                result.set(r, c, product > 0.0 ? Math.sqrt(sir * sir + sii * sii) / Math.sqrt(product) : 0.0);
            }
        }
        return result;
    }
}
