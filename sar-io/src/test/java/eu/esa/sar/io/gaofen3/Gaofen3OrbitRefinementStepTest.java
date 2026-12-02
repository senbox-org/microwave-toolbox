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
package eu.esa.sar.io.gaofen3;

import org.ejml.data.DMatrixRMaj;
import org.ejml.dense.row.CommonOps_DDRM;
import org.junit.Test;

import java.util.Random;

import static org.junit.Assert.assertEquals;

/**
 * The damped Gauss-Newton step of the Gaofen-3 state-vector refinement: dbeta = (J Jᵀ + lambda I)⁻¹ J r, with
 * the 6 x 2n Jacobian stored parameter by row, as constructStateVectorsFromRPC builds it.
 */
public class Gaofen3OrbitRefinementStepTest {

    private static final int PARAMS = 6;
    private static final int OBS = 40;   // 2 * nx residuals (lat and lon per range sample)

    private static DMatrixRMaj randomJacobian(Random rnd) {
        final DMatrixRMaj jac = new DMatrixRMaj(PARAMS, OBS);
        for (int k = 0; k < jac.data.length; k++) {
            jac.data[k] = rnd.nextGaussian();
        }
        return jac;
    }

    @Test
    public void undampedStepRecoversTheParameterError() {
        // residual = Jᵀ beta exactly, so with lambda -> 0 the step is beta itself
        final Random rnd = new Random(3);
        final DMatrixRMaj jac = randomJacobian(rnd);
        final double[] beta = {120.0, -35.5, 8.25, 0.75, -0.125, 0.0625};
        final DMatrixRMaj residual = new DMatrixRMaj(OBS, 1);
        CommonOps_DDRM.multTransA(jac, new DMatrixRMaj(PARAMS, 1, true, beta), residual);

        final DMatrixRMaj dbeta = Gaofen3ProductDirectory.dampedGaussNewtonStep(jac, residual, 1e-12);

        assertEquals(PARAMS, dbeta.numRows);
        assertEquals(1, dbeta.numCols);
        for (int i = 0; i < PARAMS; i++) {
            assertEquals("parameter " + i, beta[i], dbeta.get(i), 1e-9 * Math.max(1, Math.abs(beta[i])));
        }
    }

    @Test
    public void dampedStepSolvesTheDampedNormalEquations() {
        final Random rnd = new Random(11);
        final DMatrixRMaj jac = randomJacobian(rnd);
        final DMatrixRMaj residual = new DMatrixRMaj(OBS, 1);
        for (int k = 0; k < OBS; k++) {
            residual.data[k] = rnd.nextGaussian();
        }

        for (double lambda : new double[]{0.25, 1.0, 64.0}) {
            final DMatrixRMaj dbeta = Gaofen3ProductDirectory.dampedGaussNewtonStep(jac, residual, lambda);

            // independent check, written out element by element: (J Jᵀ + lambda I) dbeta = J r
            for (int i = 0; i < PARAMS; i++) {
                double lhs = lambda * dbeta.get(i);
                double rhs = 0;
                for (int k = 0; k < OBS; k++) {
                    rhs += jac.get(i, k) * residual.get(k);
                    double jjt = 0;
                    for (int j = 0; j < PARAMS; j++) {
                        jjt += jac.get(j, k) * dbeta.get(j);
                    }
                    lhs += jac.get(i, k) * jjt;
                }
                assertEquals("lambda " + lambda + ", equation " + i, rhs, lhs, 1e-10 * Math.max(1, Math.abs(rhs)));
            }
        }
    }

    @Test
    public void heavyDampingGivesAScaledGradientStep() {
        final Random rnd = new Random(5);
        final DMatrixRMaj jac = randomJacobian(rnd);
        final DMatrixRMaj residual = new DMatrixRMaj(OBS, 1);
        for (int k = 0; k < OBS; k++) {
            residual.data[k] = rnd.nextGaussian();
        }
        final double lambda = 1e9;

        final DMatrixRMaj dbeta = Gaofen3ProductDirectory.dampedGaussNewtonStep(jac, residual, lambda);
        final DMatrixRMaj gradient = new DMatrixRMaj(PARAMS, 1);
        CommonOps_DDRM.mult(jac, residual, gradient);
        // dbeta = g/lambda - J Jᵀ g/lambda² + ...: the correction is |J Jᵀ|/lambda (~4e-8) of the largest component
        final double scale = CommonOps_DDRM.elementMaxAbs(gradient) / lambda;
        for (int i = 0; i < PARAMS; i++) {
            assertEquals("parameter " + i, gradient.get(i) / lambda, dbeta.get(i), 1e-6 * scale);
        }
    }
}
