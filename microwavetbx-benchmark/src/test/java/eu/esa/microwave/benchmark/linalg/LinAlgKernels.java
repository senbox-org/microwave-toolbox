/*
 * Copyright (C) 2026 SkyWatch Space Applications Inc. https://www.skywatch.com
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
package eu.esa.microwave.benchmark.linalg;

import org.ejml.data.DMatrixRMaj;
import org.ejml.dense.row.CommonOps_DDRM;
import org.ejml.dense.row.factory.DecompositionFactory_DDRM;
import org.ejml.dense.row.factory.LinearSolverFactory_DDRM;
import org.ejml.interfaces.decomposition.CholeskyDecomposition_F64;
import org.ejml.interfaces.linsol.LinearSolverDense;
import org.jblas.ComplexDoubleMatrix;
import org.jblas.Decompose;
import org.jblas.DoubleMatrix;
import org.jblas.MatrixFunctions;
import org.jblas.Solve;

import java.util.Random;

/**
 * Each kernel reproduces one jblas call site in jLinda / sar-op-insar, with the shapes it runs at, next to
 * the EJML (real) or interleaved row-major double[] (complex) code the migration would put in its place.
 * Every kernel returns a checksum so the JIT cannot drop the work, and exposes its result for the
 * jblas-vs-EJML parity check.
 */
final class LinAlgKernels {

    private LinAlgKernels() {
    }

    /** Ways to form N = AᵀA and rhs = Aᵀy. */
    enum NormalEq {
        /** Straight port: two general products. */
        MULT_TRANS_A {
            @Override
            void build(DMatrixRMaj A, DMatrixRMaj y, DMatrixRMaj N, DMatrixRMaj rhs) {
                CommonOps_DDRM.multTransA(A, A, N);
                CommonOps_DDRM.multTransA(A, y, rhs);
            }
        },
        /** EJML symmetric inner product: computes the upper triangle only. */
        MULT_INNER {
            @Override
            void build(DMatrixRMaj A, DMatrixRMaj y, DMatrixRMaj N, DMatrixRMaj rhs) {
                CommonOps_DDRM.multInner(A, N);
                CommonOps_DDRM.multTransA(A, y, rhs);
            }
        },
        /** One pass over the rows of A: rank-1 update of the upper triangle; inner loop is a contiguous axpy. */
        RANK1_LOOP {
            @Override
            void build(DMatrixRMaj A, DMatrixRMaj y, DMatrixRMaj N, DMatrixRMaj rhs) {
                final int m = A.numRows, n = A.numCols;
                final double[] a = A.data, nd = N.data, r = rhs.data, yd = y.data;
                java.util.Arrays.fill(nd, 0, n * n, 0.0);
                java.util.Arrays.fill(r, 0, n, 0.0);
                for (int row = 0; row < m; row++) {
                    final int off = row * n;
                    final double yv = yd[row];
                    for (int i = 0; i < n; i++) {
                        final double ai = a[off + i];
                        r[i] += ai * yv;
                        final int ni = i * n;
                        for (int j = i; j < n; j++) {
                            nd[ni + j] += ai * a[off + j];
                        }
                    }
                }
                for (int i = 1; i < n; i++) {
                    for (int j = 0; j < i; j++) {
                        nd[i * n + j] = nd[j * n + i];
                    }
                }
            }
        };

        abstract void build(DMatrixRMaj A, DMatrixRMaj y, DMatrixRMaj N, DMatrixRMaj rhs);
    }

    // ---------------------------------------------------------------------------------------------------
    // K1  PolyUtils.polyFit2D (PolyUtils.java:88-108): normal equations, solveSymmetric, inverse check.
    // ---------------------------------------------------------------------------------------------------
    static final class PolyFit2D {
        final int nObs;
        final int nCoef;
        final DoubleMatrix jA;
        final DoubleMatrix jY;
        final DMatrixRMaj eA;
        final DMatrixRMaj eY;

        PolyFit2D(int nObs, int degree, long seed) {
            this.nObs = nObs;
            this.nCoef = (degree + 1) * (degree + 2) / 2;
            final double[][] a = new double[nObs][nCoef];
            final double[] y = new double[nObs];
            final Random rnd = new Random(seed);
            final double[] truth = new double[nCoef];
            for (int k = 0; k < nCoef; k++) {
                truth[k] = (rnd.nextDouble() - 0.5) * 1e3;
            }
            for (int i = 0; i < nObs; i++) {
                final double l = rnd.nextDouble() * 4 - 2;   // PolyUtils.normalize2 range [-2,2]
                final double p = rnd.nextDouble() * 4 - 2;
                int idx = 0;
                for (int j = 0; j <= degree; j++) {
                    for (int k = 0; k <= j; k++) {
                        a[i][idx] = Math.pow(l, j - k) * Math.pow(p, k);
                        y[i] += truth[idx] * a[i][idx];
                        idx++;
                    }
                }
                y[i] += rnd.nextGaussian() * 1e-3;
            }
            jA = new DoubleMatrix(a);
            jY = new DoubleMatrix(y);
            eA = new DMatrixRMaj(a);
            eY = new DMatrixRMaj(nObs, 1, true, y);
        }

        double[] jblas() {
            final DoubleMatrix N = jA.transpose().mmul(jA);
            DoubleMatrix rhs = jA.transpose().mmul(jY);
            rhs = Solve.solveSymmetric(N, rhs);
            final DoubleMatrix Qx = Solve.solveSymmetric(N, DoubleMatrix.eye(N.getRows()));
            final double maxDev = N.mmul(Qx).sub(DoubleMatrix.eye(Qx.rows)).normmax();
            final DoubleMatrix yHat = jA.mmul(rhs);
            final double[] out = rhs.toArray();
            out[0] += 0 * (maxDev + yHat.get(0));
            return out;
        }

        double[] ejml() {
            return ejml(NormalEq.MULT_TRANS_A);
        }

        double[] ejml(NormalEq mode) {
            final DMatrixRMaj N = new DMatrixRMaj(nCoef, nCoef);
            final DMatrixRMaj rhs = new DMatrixRMaj(nCoef, 1);
            mode.build(eA, eY, N, rhs);
            final LinearSolverDense<DMatrixRMaj> solver = LinearSolverFactory_DDRM.symmPosDef(nCoef);
            if (!solver.setA(solver.modifiesA() ? N.copy() : N)) {
                throw new IllegalStateException("singular");
            }
            final DMatrixRMaj x = new DMatrixRMaj(nCoef, 1);
            solver.solve(rhs, x);
            final DMatrixRMaj Qx = new DMatrixRMaj(nCoef, nCoef);
            solver.invert(Qx);
            final DMatrixRMaj chk = new DMatrixRMaj(nCoef, nCoef);
            CommonOps_DDRM.mult(N, Qx, chk);
            for (int i = 0; i < nCoef; i++) {
                chk.add(i, i, -1.0);
            }
            final double maxDev = CommonOps_DDRM.elementMaxAbs(chk);
            final DMatrixRMaj yHat = new DMatrixRMaj(nObs, 1);
            CommonOps_DDRM.mult(eA, x, yHat);
            final double[] out = x.data.clone();
            out[0] += 0 * (maxDev + yHat.get(0));
            return out;
        }
    }

    // ---------------------------------------------------------------------------------------------------
    // K2  InterferogramOp.estimateFlatEarthPolynomial (InterferogramOp.java:2655-2660): AᵀA, Aᵀy, LU solve.
    // ---------------------------------------------------------------------------------------------------
    static final class FlatEarthLU {
        final PolyFit2D d;

        FlatEarthLU(int nObs, int degree, long seed) {
            d = new PolyFit2D(nObs, degree, seed);
        }

        double[] jblas() {
            final DoubleMatrix At = d.jA.transpose();
            final DoubleMatrix N = At.mmul(d.jA);
            final DoubleMatrix rhs = At.mmul(d.jY);
            return Solve.solve(N, rhs).toArray();
        }

        double[] ejml() {
            return ejml(NormalEq.MULT_TRANS_A);
        }

        double[] ejml(NormalEq mode) {
            final DMatrixRMaj N = new DMatrixRMaj(d.nCoef, d.nCoef);
            final DMatrixRMaj rhs = new DMatrixRMaj(d.nCoef, 1);
            mode.build(d.eA, d.eY, N, rhs);
            final LinearSolverDense<DMatrixRMaj> lu = LinearSolverFactory_DDRM.lu(d.nCoef);
            if (!lu.setA(N)) {
                throw new IllegalStateException("singular");
            }
            final DMatrixRMaj x = new DMatrixRMaj(d.nCoef, 1);
            lu.solve(rhs, x);
            return x.data;
        }
    }

    // ---------------------------------------------------------------------------------------------------
    // K3  Baseline.modelParameters (Baseline.java:323-339): Cholesky factor + 4 solvePositive + A·x.
    // ---------------------------------------------------------------------------------------------------
    static final class BaselineChol {
        final DoubleMatrix jA;
        final DoubleMatrix jN;
        final DoubleMatrix[] jRhs = new DoubleMatrix[4];
        final DMatrixRMaj eA;
        final DMatrixRMaj eN;
        final DMatrixRMaj[] eRhs = new DMatrixRMaj[4];
        final int n;

        BaselineChol(int nObs, int nUnknowns, long seed) {
            n = nUnknowns;
            final Random rnd = new Random(seed);
            final double[][] a = new double[nObs][nUnknowns];
            for (int i = 0; i < nObs; i++) {
                final double t = rnd.nextDouble() * 2 - 1;
                final double h = rnd.nextDouble() * 2 - 1;
                for (int k = 0; k < nUnknowns; k++) {
                    a[i][k] = Math.pow(t, k % 4) * Math.pow(h, k / 4);
                }
            }
            jA = new DoubleMatrix(a);
            jN = jA.transpose().mmul(jA);
            eA = new DMatrixRMaj(a);
            eN = new DMatrixRMaj(nUnknowns, nUnknowns);
            CommonOps_DDRM.multTransA(eA, eA, eN);
            for (int r = 0; r < 4; r++) {
                final double[] v = new double[nUnknowns];
                for (int k = 0; k < nUnknowns; k++) {
                    v[k] = rnd.nextGaussian() * 100;
                }
                jRhs[r] = new DoubleMatrix(v);
                eRhs[r] = new DMatrixRMaj(nUnknowns, 1, true, v);
            }
        }

        double[] jblas() {
            final DoubleMatrix U = Decompose.cholesky(jN).transpose();
            final DoubleMatrix[] x = new DoubleMatrix[4];
            for (int r = 0; r < 4; r++) {
                x[r] = Solve.solvePositive(jN, jRhs[r]);
            }
            final DoubleMatrix yHat = jA.mmul(x[0]);
            final double[] out = new double[4 * n];
            for (int r = 0; r < 4; r++) {
                System.arraycopy(x[r].data, 0, out, r * n, n);
            }
            out[0] += 0 * (U.get(0) + yHat.get(0));
            return out;
        }

        double[] ejml() {
            final CholeskyDecomposition_F64<DMatrixRMaj> chol = DecompositionFactory_DDRM.chol(n, false);
            if (!chol.decompose(eN.copy())) {
                throw new IllegalStateException("not SPD");
            }
            final DMatrixRMaj U = chol.getT(null);
            final LinearSolverDense<DMatrixRMaj> solver = LinearSolverFactory_DDRM.chol(n);
            if (!solver.setA(eN.copy())) {
                throw new IllegalStateException("not SPD");
            }
            final double[] out = new double[4 * n];
            final DMatrixRMaj x = new DMatrixRMaj(n, 1);
            DMatrixRMaj x0 = null;
            for (int r = 0; r < 4; r++) {
                solver.solve(eRhs[r], x);
                System.arraycopy(x.data, 0, out, r * n, n);
                if (r == 0) {
                    x0 = x.copy();
                }
            }
            final DMatrixRMaj yHat = new DMatrixRMaj(eA.numRows, 1);
            CommonOps_DDRM.mult(eA, x0, yHat);
            out[0] += 0 * (U.get(0) + yHat.get(0));
            return out;
        }
    }

    // ---------------------------------------------------------------------------------------------------
    // K4  SarUtils.coherence_LPR inner LS (SarUtils.java:520-523): per output pixel, tiny 2-unknown fit.
    //     Runs once per coherence pixel, so this is the call-overhead case.
    // ---------------------------------------------------------------------------------------------------
    static final class LprWindowFit {
        final int winL;
        final int winP;
        final int nPoints;
        final double[] phase;   // winL x winP window phases, row-major
        // EJML scratch reused across pixels, as the migrated loop would hold it per call of coherence_LPR
        private final DMatrixRMaj eA;
        private final DMatrixRMaj eB;
        private final DMatrixRMaj eAtA = new DMatrixRMaj(2, 2);
        private final DMatrixRMaj eAtb = new DMatrixRMaj(2, 1);
        private final DMatrixRMaj eX = new DMatrixRMaj(2, 1);
        private final LinearSolverDense<DMatrixRMaj> lu = LinearSolverFactory_DDRM.lu(2);

        LprWindowFit(int winL, int winP, long seed) {
            this.winL = winL;
            this.winP = winP;
            this.nPoints = (winL - 1) * winP + winL * (winP - 1);
            final Random rnd = new Random(seed);
            phase = new double[winL * winP];
            for (int i = 0; i < phase.length; i++) {
                phase[i] = 0.3 * (i / winP) - 0.2 * (i % winP) + rnd.nextGaussian() * 0.1;
            }
            eA = new DMatrixRMaj(nPoints, 2);
            eB = new DMatrixRMaj(nPoints, 1);
        }

        double[] jblas() {
            final DoubleMatrix A = new DoubleMatrix(nPoints, 2);
            final DoubleMatrix b = new DoubleMatrix(nPoints, 1);
            int k = 0;
            for (int i = 0; i < winL; i++) {
                for (int j = 0; j < winP; j++) {
                    if (i < winL - 1) {
                        A.put(k, 0, 1);
                        A.put(k, 1, 0);
                        final double d = phase[(i + 1) * winP + j] - phase[i * winP + j];
                        b.put(k, Math.atan2(Math.sin(d), Math.cos(d)));
                        k++;
                    }
                    if (j < winP - 1) {
                        A.put(k, 0, 0);
                        A.put(k, 1, 1);
                        final double d = phase[i * winP + j + 1] - phase[i * winP + j];
                        b.put(k, Math.atan2(Math.sin(d), Math.cos(d)));
                        k++;
                    }
                }
            }
            final DoubleMatrix At = A.transpose();
            final DoubleMatrix AtA = At.mmul(A);
            final DoubleMatrix Atb = At.mmul(b);
            final DoubleMatrix x = Solve.solve(AtA, Atb);
            return new double[]{x.get(0), x.get(1)};
        }

        double[] ejml() {
            int k = 0;
            final double[] a = eA.data;
            final double[] bb = eB.data;
            for (int i = 0; i < winL; i++) {
                for (int j = 0; j < winP; j++) {
                    if (i < winL - 1) {
                        a[2 * k] = 1;
                        a[2 * k + 1] = 0;
                        final double d = phase[(i + 1) * winP + j] - phase[i * winP + j];
                        bb[k] = Math.atan2(Math.sin(d), Math.cos(d));
                        k++;
                    }
                    if (j < winP - 1) {
                        a[2 * k] = 0;
                        a[2 * k + 1] = 1;
                        final double d = phase[i * winP + j + 1] - phase[i * winP + j];
                        bb[k] = Math.atan2(Math.sin(d), Math.cos(d));
                        k++;
                    }
                }
            }
            CommonOps_DDRM.multTransA(eA, eA, eAtA);
            CommonOps_DDRM.multTransA(eA, eB, eAtb);
            if (!lu.setA(eAtA)) {
                throw new IllegalStateException("singular");
            }
            lu.solve(eAtb, eX);
            return new double[]{eX.get(0), eX.get(1)};
        }
    }

    // ---------------------------------------------------------------------------------------------------
    // K5  SarUtils.oversampledPeak (SarUtils.java:189-191): window = kr · chip · kcᵀ, once per coreg window.
    // ---------------------------------------------------------------------------------------------------
    static final class OversampledPeak {
        final DoubleMatrix jKr;
        final DoubleMatrix jKc;
        final DoubleMatrix jChip;
        final DMatrixRMaj eKr;
        final DMatrixRMaj eKc;
        final DMatrixRMaj eChip;

        OversampledPeak(int chip, int factor, long seed) {
            final int half = (int) Math.ceil(1.5 * factor);   // SarUtils.PEAK_SEARCH_RADIUS = 1.5
            final int nk = 2 * half + 1;
            final Random rnd = new Random(seed);
            final double[][] c = new double[chip][chip];
            for (int i = 0; i < chip; i++) {
                for (int j = 0; j < chip; j++) {
                    c[i][j] = rnd.nextDouble();
                }
            }
            final double[][] kr = kernel(chip / 2 * factor - half, nk, chip, factor);
            final double[][] kc = kernel(chip / 2 * factor - half, nk, chip, factor);
            jKr = new DoubleMatrix(kr);
            jKc = new DoubleMatrix(kc);
            jChip = new DoubleMatrix(c);
            eKr = new DMatrixRMaj(kr);
            eKc = new DMatrixRMaj(kc);
            eChip = new DMatrixRMaj(c);
        }

        private static double[][] kernel(int lo, int nk, int n, int factor) {
            final double[][] k = new double[nk][n];
            for (int i = 0; i < nk; i++) {
                for (int q = 0; q < n; q++) {
                    final double t = (double) (lo + i) / factor - q;
                    double w = 1.0 + Math.cos(Math.PI * t);
                    for (int s = 1; s < n / 2; s++) {
                        w += 2.0 * Math.cos(2.0 * Math.PI * s * t / n);
                    }
                    k[i][q] = w / n;
                }
            }
            return k;
        }

        double[][] jblas() {
            return jKr.mmul(jChip).mmul(jKc.transpose()).toArray2();
        }

        double[][] ejml() {
            final DMatrixRMaj tmp = new DMatrixRMaj(eKr.numRows, eChip.numCols);
            CommonOps_DDRM.mult(eKr, eChip, tmp);
            final DMatrixRMaj w = new DMatrixRMaj(tmp.numRows, eKc.numRows);
            CommonOps_DDRM.multTransB(tmp, eKc, w);
            final double[][] out = new double[w.numRows][w.numCols];
            for (int r = 0; r < w.numRows; r++) {
                System.arraycopy(w.data, r * w.numCols, out[r], 0, w.numCols);
            }
            return out;
        }

        /**
         * Plain row-major loops in i-k-j order, so each inner loop is a contiguous axpy the JIT vectorizes.
         * kcᵀ is formed explicitly (in production interpolationKernel can emit it transposed directly).
         */
        double[][] javaTuned() {
            final int nk = eKr.numRows, n = eChip.numRows, p = eChip.numCols, nc = eKc.numRows;
            final double[] kr = eKr.data, chip = eChip.data, kc = eKc.data;
            final double[] kcT = new double[p * nc];
            for (int i = 0; i < nc; i++) {
                for (int k = 0; k < p; k++) {
                    kcT[k * nc + i] = kc[i * p + k];
                }
            }
            final double[] tmp = new double[nk * p];
            for (int i = 0; i < nk; i++) {
                final int ti = i * p;
                for (int k = 0; k < n; k++) {
                    final double a = kr[i * n + k];
                    final int ck = k * p;
                    for (int j = 0; j < p; j++) {
                        tmp[ti + j] += a * chip[ck + j];
                    }
                }
            }
            final double[][] out = new double[nk][nc];
            for (int i = 0; i < nk; i++) {
                final double[] o = out[i];
                final int ti = i * p;
                for (int k = 0; k < p; k++) {
                    final double a = tmp[ti + k];
                    final int ck = k * nc;
                    for (int j = 0; j < nc; j++) {
                        o[j] += a * kcT[ck + j];
                    }
                }
            }
            return out;
        }
    }

    // ---------------------------------------------------------------------------------------------------
    // K6  AzimuthFilter.applyFilter (AzimuthFilter.java:120): ComplexDoubleMatrix(diag(f)).mmul(data).
    //     jblas runs a dense complex GEMM against a diagonal matrix. The port scales each row by f[i].
    // ---------------------------------------------------------------------------------------------------
    static final class AzimuthFilterApply {
        final int rows;
        final int cols;
        final DoubleMatrix jDiag;            // as AzimuthFilter.filter: DoubleMatrix.diag(filterVector)
        final ComplexDoubleMatrix jData;
        final double[] f;
        final double[] sData;                // interleaved row-major [re,im]

        AzimuthFilterApply(int rows, int cols, long seed) {
            this.rows = rows;
            this.cols = cols;
            final Random rnd = new Random(seed);
            f = new double[rows];
            for (int i = 0; i < rows; i++) {
                f[i] = 0.5 + 0.5 * Math.cos(2 * Math.PI * i / rows);
            }
            jDiag = DoubleMatrix.diag(new DoubleMatrix(f));
            jData = new ComplexDoubleMatrix(rows, cols);
            sData = new double[2 * rows * cols];
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    final double re = rnd.nextGaussian();
                    final double im = rnd.nextGaussian();
                    jData.put(r, c, new org.jblas.ComplexDouble(re, im));
                    sData[2 * (r * cols + c)] = re;
                    sData[2 * (r * cols + c) + 1] = im;
                }
            }
        }

        ComplexDoubleMatrix jblas() {
            return new ComplexDoubleMatrix(jDiag).mmul(jData).dup();
        }

        /** Migration target: diagonal row scaling on the interleaved buffer. */
        double[] shimDiag() {
            final double[] out = new double[sData.length];
            for (int r = 0; r < rows; r++) {
                final double fr = f[r];
                final int base = 2 * r * cols;
                for (int i = base; i < base + 2 * cols; i++) {
                    out[i] = fr * sData[i];
                }
            }
            return out;
        }

        /** Literal port without jblas: dense complex GEMM in Java. Shows why the literal port is wrong. */
        double[] literalDenseGemm() {
            final double[] dRe = new double[rows * rows];
            for (int i = 0; i < rows; i++) {
                dRe[i * rows + i] = f[i];
            }
            final double[] out = new double[sData.length];
            for (int i = 0; i < rows; i++) {
                final int ob = 2 * i * cols;
                for (int k = 0; k < rows; k++) {
                    final double ar = dRe[i * rows + k];   // imaginary part of diag(f) is 0
                    final int bb = 2 * k * cols;
                    for (int j = 0; j < 2 * cols; j++) {
                        out[ob + j] += ar * sData[bb + j];
                    }
                }
            }
            return out;
        }
    }

    // ---------------------------------------------------------------------------------------------------
    // K7  InterferogramOp / CoherenceOp tile kernel (InterferogramOp.java:2944-2996):
    //     phase = cos(φ)+i·sin(φ); sec *= phase; ref *= conj(sec).
    // ---------------------------------------------------------------------------------------------------
    static final class IfgTileKernel {
        final int rows;
        final int cols;
        final DoubleMatrix jPhi;
        final ComplexDoubleMatrix jRef;
        final ComplexDoubleMatrix jSec;
        final double[] phi;      // row-major
        final double[] ref;      // interleaved row-major
        final double[] sec;

        IfgTileKernel(int rows, int cols, long seed) {
            this.rows = rows;
            this.cols = cols;
            final Random rnd = new Random(seed);
            jPhi = new DoubleMatrix(rows, cols);
            jRef = new ComplexDoubleMatrix(rows, cols);
            jSec = new ComplexDoubleMatrix(rows, cols);
            phi = new double[rows * cols];
            ref = new double[2 * rows * cols];
            sec = new double[2 * rows * cols];
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    final double p = rnd.nextDouble() * 200 - 100;
                    final double rr = rnd.nextGaussian(), ri = rnd.nextGaussian();
                    final double sr = rnd.nextGaussian(), si = rnd.nextGaussian();
                    jPhi.put(r, c, p);
                    jRef.put(r, c, new org.jblas.ComplexDouble(rr, ri));
                    jSec.put(r, c, new org.jblas.ComplexDouble(sr, si));
                    final int i = r * cols + c;
                    phi[i] = p;
                    ref[2 * i] = rr;
                    ref[2 * i + 1] = ri;
                    sec[2 * i] = sr;
                    sec[2 * i + 1] = si;
                }
            }
        }

        ComplexDoubleMatrix jblas() {
            final ComplexDoubleMatrix r = jRef.dup();     // the op pulls fresh tiles each call
            final ComplexDoubleMatrix s = jSec.dup();
            final ComplexDoubleMatrix phaseC = new ComplexDoubleMatrix(MatrixFunctions.cos(jPhi), MatrixFunctions.sin(jPhi));
            s.muli(phaseC);
            r.muli(s.conji());
            return r;
        }

        double[] shim() {
            final double[] r = ref.clone();
            final double[] s = sec.clone();
            final int n = rows * cols;
            final double[] ph = new double[2 * n];
            for (int i = 0; i < n; i++) {
                ph[2 * i] = Math.cos(phi[i]);
                ph[2 * i + 1] = Math.sin(phi[i]);
            }
            for (int i = 0; i < 2 * n; i += 2) {      // s *= ph
                final double a = s[i], b = s[i + 1], c = ph[i], d = ph[i + 1];
                s[i] = a * c - b * d;
                s[i + 1] = a * d + b * c;
            }
            for (int i = 0; i < 2 * n; i += 2) {      // r *= conj(s)
                final double a = r[i], b = r[i + 1], c = s[i], d = -s[i + 1];
                r[i] = a * c - b * d;
                r[i + 1] = a * d + b * c;
            }
            return r;
        }
    }
}
