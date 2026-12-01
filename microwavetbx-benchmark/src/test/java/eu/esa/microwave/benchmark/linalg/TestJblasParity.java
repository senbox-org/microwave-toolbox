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
package eu.esa.microwave.benchmark.linalg;

import eu.esa.microwave.benchmark.linalg.jblasref.CoregistrationUtils;
import eu.esa.microwave.benchmark.linalg.jblasref.LinearAlgebraUtils;
import eu.esa.microwave.benchmark.linalg.jblasref.PhaseFilter;
import eu.esa.microwave.benchmark.linalg.jblasref.PolyUtils;
import eu.esa.microwave.benchmark.linalg.jblasref.SarUtils;
import eu.esa.microwave.benchmark.linalg.jblasref.SpectralUtils;
import org.ejml.data.DMatrixRMaj;
import org.jblas.ComplexDoubleMatrix;
import org.jblas.DoubleMatrix;
import org.jlinda.core.Window;
import org.jlinda.core.utils.complex.DComplexMatrix;
import org.junit.Test;

import java.util.Random;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Numerical equivalence of the EJML / {@link DComplexMatrix} port against the jblas code it replaced.
 * <p>
 * The reference classes in {@code jblasref} are the pre-migration sources (commit f7e79531d) unchanged except
 * for their package. Each test feeds both versions the same input and compares every output element. Where the
 * port does the same arithmetic in the same order the results must be bit-identical (tolerance 0); where a
 * library routine changed (FFT pass order, LAPACK vs EJML solves, BLAS vs Java sums) the bound is relative
 * to the largest output magnitude and recorded in the assertion.
 */
public class TestJblasParity {

    private static final double FFT_TOL = 1e-12;     // JTransforms 2-D, rows-then-columns vs the transposed problem
    private static final double SOLVE_TOL = 1e-9;
    private static final double POLYVAL_TOL = 1e-14; // regrouped products in the row-major grid evaluation    // LAPACK (dsysv/dgesv) vs EJML Cholesky/LU on normal equations

    // ------------------------------------------------------------------------------------- SpectralUtils

    @Test
    public void fft2DAndInverse_nonSquare() {
        final ComplexDoubleMatrix j = randomComplex(16, 32, 1);
        final DComplexMatrix e = toPort(j);
        SpectralUtils.fft2D_inplace(j);
        org.jlinda.core.utils.SpectralUtils.fft2D_inplace(e);
        assertClose("fft2D", j, e, FFT_TOL);
        SpectralUtils.invfft2D_inplace(j);
        org.jlinda.core.utils.SpectralUtils.invfft2D_inplace(e);
        assertClose("invfft2D", j, e, FFT_TOL);
    }

    @Test
    public void fftAlongEachDimension() {
        for (int dim = 1; dim <= 2; dim++) {
            final ComplexDoubleMatrix j = randomComplex(8, 16, 2 + dim);
            final DComplexMatrix e = toPort(j);
            assertClose("fft dim" + dim, SpectralUtils.fft(j, dim), org.jlinda.core.utils.SpectralUtils.fft(e, dim), 0);
            assertClose("invfft dim" + dim, SpectralUtils.invfft(j, dim), org.jlinda.core.utils.SpectralUtils.invfft(e, dim), 0);
        }
    }

    @Test
    public void shiftsOnVectors() {
        for (int n : new int[]{7, 8}) {
            final DoubleMatrix jr = new DoubleMatrix(randomArray(n, 10 + n));
            final DMatrixRMaj er = column(jr.toArray());
            assertArrayEquals(SpectralUtils.fftshift(jr).toArray(), org.jlinda.core.utils.SpectralUtils.fftshift(er).data, 0);
            assertArrayEquals(SpectralUtils.ifftshift(jr).toArray(), org.jlinda.core.utils.SpectralUtils.ifftshift(er).data, 0);
            final ComplexDoubleMatrix jc = randomComplex(1, n, 20 + n);
            final DComplexMatrix ec = toPort(jc);
            assertClose("fftshift cplx", SpectralUtils.fftshift(jc), org.jlinda.core.utils.SpectralUtils.fftshift(ec), 0);
            assertClose("ifftshift cplx", SpectralUtils.ifftshift(jc), org.jlinda.core.utils.SpectralUtils.ifftshift(ec), 0);
        }
    }

    // ------------------------------------------------------------------------------------- SarUtils

    @Test
    public void oversample_rowsColumnsAndBoth() throws Exception {
        final int[][] factors = {{1, 2}, {2, 1}, {2, 2}, {4, 4}};
        for (int[] f : factors) {
            final ComplexDoubleMatrix j = randomComplex(16, 16, 30 + f[0] * 10 + f[1]);
            final DComplexMatrix e = toPort(j);
            final double tol = (f[0] > 1 && f[1] > 1) ? FFT_TOL : 0;
            assertClose("oversample " + f[0] + "x" + f[1], SarUtils.oversample(j, f[0], f[1]),
                    org.jlinda.core.utils.SarUtils.oversample(e, f[0], f[1]), tol);
        }
    }

    @Test
    public void oversampledPeak_onCorrelationSurface() {
        for (int chip : new int[]{16, 32}) {
            final DoubleMatrix j = correlationSurface(chip, 40 + chip);
            final double[] a = SarUtils.oversampledPeak(j, 16, 16);
            final double[] b = org.jlinda.core.utils.SarUtils.oversampledPeak(toPort(j), 16, 16);
            assertNotNull(a);
            assertNotNull(b);
            assertEquals("peak row", a[0], b[0], 0);
            assertEquals("peak column", a[1], b[1], 0);
            assertEquals("peak value", a[2], b[2], 1e-14 * Math.abs(a[2]));
        }
    }

    @Test
    public void intensityMagnitudeAngle() {
        final ComplexDoubleMatrix j = randomComplex(12, 20, 50);
        final DComplexMatrix e = toPort(j);
        assertClose("intensity", SarUtils.intensity(j), org.jlinda.core.utils.SarUtils.intensity(e), 0);
        assertClose("magnitude", SarUtils.magnitude(j), org.jlinda.core.utils.SarUtils.magnitude(e), 0);
        assertClose("angle", SarUtils.angle(j), org.jlinda.core.utils.SarUtils.angle(e), 0);
    }

    @Test
    public void coherenceEstimators() throws Exception {
        final ComplexDoubleMatrix ref = randomComplex(40, 48, 60);
        final ComplexDoubleMatrix sec = correlated(ref, 0.6, 61);
        // inputs as the operators build them: ifg and (|sec|^2, |ref|^2)
        final ComplexDoubleMatrix ifg = ref.mul(sec.conj());
        final ComplexDoubleMatrix norms = new ComplexDoubleMatrix(
                SarUtils.intensity(sec), SarUtils.intensity(ref));
        final DComplexMatrix eIfg = toPort(ifg);
        final DComplexMatrix eNorms = toPort(norms);
        for (int[] w : new int[][]{{3, 10}, {5, 5}, {10, 10}}) {
            assertClose("coherence3 " + w[0] + "x" + w[1], SarUtils.coherence3(ifg, norms, w[0], w[1]),
                    org.jlinda.core.utils.SarUtils.coherence3(eIfg, eNorms, w[0], w[1]), 0);
            assertClose("coherence2 " + w[0] + "x" + w[1], SarUtils.coherence2(ifg, norms, w[0], w[1]),
                    org.jlinda.core.utils.SarUtils.coherence2(eIfg, eNorms, w[0], w[1]), 0);
            assertClose("coherence_LPR " + w[0] + "x" + w[1], SarUtils.coherence_LPR(ifg, norms, w[0], w[1]),
                    org.jlinda.core.utils.SarUtils.coherence_LPR(eIfg, eNorms, w[0], w[1]), 0);
        }
        assertClose("computeIfg", SarUtils.computeIfg(ref, sec), org.jlinda.core.utils.SarUtils.computeIfg(toPort(ref), toPort(sec)), 0);
        assertClose("multilook", SarUtils.multilook(ref, 2, 4), org.jlinda.core.utils.SarUtils.multilook(toPort(ref), 2, 4), 0);
    }

    // ------------------------------------------------------------------------------------- PolyUtils

    @Test
    public void polyFit1D() {
        final double[] t = new double[25];
        final double[] y = new double[25];
        final Random rnd = new Random(70);
        for (int i = 0; i < t.length; i++) {
            t[i] = i * 10.0 - 120.0;
            y[i] = 7000e3 + 1.5e3 * (t[i] / 10) - 2.0 * Math.pow(t[i] / 10, 2) + rnd.nextGaussian();
        }
        for (int degree = 1; degree <= 5; degree++) {
            final double[] a = PolyUtils.polyFitNormalized(new DoubleMatrix(t), new DoubleMatrix(y), degree);
            final double[] b = org.jlinda.core.utils.PolyUtils.polyFitNormalized(column(t), column(y), degree);
            assertArrayRelClose("polyFit degree " + degree, a, b, SOLVE_TOL);
        }
    }

    @Test
    public void polyFit2DAndGridEvaluation() {
        final int n = 501;
        final double[] x = new double[n];
        final double[] y = new double[n];
        final double[] z = new double[n];
        final Random rnd = new Random(80);
        for (int i = 0; i < n; i++) {
            x[i] = rnd.nextDouble() * 2 - 1;
            y[i] = rnd.nextDouble() * 2 - 1;
            z[i] = 3 + 2 * x[i] - y[i] + 0.5 * x[i] * y[i] + 0.1 * Math.pow(y[i], 3) + 1e-3 * rnd.nextGaussian();
        }
        final DoubleMatrix gridL = DoubleMatrix.linspace(-1, 1, 37).div(1.0);
        final DoubleMatrix gridP = DoubleMatrix.linspace(-1, 1, 53).div(1.0);
        for (int degree = 1; degree <= 5; degree++) {
            final double[] a = PolyUtils.polyFit2D(new DoubleMatrix(x), new DoubleMatrix(y), new DoubleMatrix(z), degree);
            final double[] b = org.jlinda.core.utils.PolyUtils.polyFit2D(column(x), column(y), column(z), degree);
            assertArrayRelClose("polyFit2D degree " + degree, a, b, SOLVE_TOL);

            // grid evaluation with identical coefficients: the port groups the factors by row (x) instead of by
            // column (y) for a sequential row-major write, which moves the rounding by about one ulp
            final DoubleMatrix ja = PolyUtils.polyval(gridL, gridP, new DoubleMatrix(a), degree);
            final DMatrixRMaj ea = org.jlinda.core.utils.PolyUtils.polyval(column(gridL.toArray()), column(gridP.toArray()), column(a), degree);
            assertClose("polyval degree " + degree, ja, ea, POLYVAL_TOL);
        }
        final double[] c6 = randomArray(28, 81);
        assertClose("polyval degree 6", PolyUtils.polyval(gridL, gridP, new DoubleMatrix(c6), 6),
                org.jlinda.core.utils.PolyUtils.polyval(column(gridL.toArray()), column(gridP.toArray()), column(c6), 6), 0); // generic path, unchanged order
    }

    // ------------------------------------------------------------------------------------- LinearAlgebraUtils

    @Test
    public void setdataWindows() {
        final ComplexDoubleMatrix jIn = randomComplex(20, 30, 90);
        final ComplexDoubleMatrix jOut = randomComplex(25, 35, 91);
        final DComplexMatrix eIn = toPort(jIn);
        final DComplexMatrix eOut = toPort(jOut);
        LinearAlgebraUtils.setdata(jOut, new Window(3, 12, 4, 20), jIn, new Window(5, 14, 2, 18));
        org.jlinda.core.utils.LinearAlgebraUtils.setdata(eOut, new Window(3, 12, 4, 20), eIn, new Window(5, 14, 2, 18));
        assertClose("setdata complex", jOut, eOut, 0);

        final DoubleMatrix jr = new DoubleMatrix(randomMatrix(20, 30, 92));
        final DoubleMatrix jo = new DoubleMatrix(randomMatrix(9, 11, 93));
        final DMatrixRMaj er = toPort(jr);
        final DMatrixRMaj eo = toPort(jo);
        LinearAlgebraUtils.setdata(jo, jr, new Window(2, 10, 7, 17));
        org.jlinda.core.utils.LinearAlgebraUtils.setdata(eo, er, new Window(2, 10, 7, 17));
        assertClose("setdata real", jo, eo, 0);
    }

    @Test
    public void complexOuterProductAndChol() {
        // jblas runs this product in native zgemm, which rounds differently per platform: identical to the port
        // with the Windows reference BLAS, within one rounding step (1.9e-16 relative) with the Linux one
        final ComplexDoubleMatrix k = randomComplex(1, 32, 95);
        assertClose("matTxmat complex", LinearAlgebraUtils.matTxmat(k, k),
                org.jlinda.core.utils.LinearAlgebraUtils.matTxmat(toPort(k), toPort(k)), 1e-15);

        final DoubleMatrix a = new DoubleMatrix(randomMatrix(30, 8, 96));
        final DoubleMatrix n = a.transpose().mmul(a);
        final DMatrixRMaj en = toPort(n);
        assertClose("invert (chol)", LinearAlgebraUtils.invert(n), org.jlinda.core.utils.LinearAlgebraUtils.invert(en), 0);
    }

    // ------------------------------------------------------------------------------------- CoregistrationUtils

    @Test
    public void crossCorrelation() {
        for (int win : new int[]{32, 64}) {
            final ComplexDoubleMatrix m = randomComplex(win, win, 100 + win);
            final ComplexDoubleMatrix s = shifted(m, 3, -2, 0.3, 101 + win);
            final double[] oa = new double[2];
            final double[] ob = new double[2];
            final double ca = CoregistrationUtils.crossCorrelateFFT(oa, m, s, 16, 8, 8);
            final double cb = org.jlinda.core.coregistration.utils.CoregistrationUtils.crossCorrelateFFT(ob, toPort(m), toPort(s), 16, 8, 8);
            assertArrayEquals("crossCorrelateFFT offset " + win, oa, ob, 0);
            assertEquals("crossCorrelateFFT corr " + win, ca, cb, 1e-9 * Math.abs(ca));

            final double na = CoregistrationUtils.normalizedCrossCorrelation(oa, m, s, 16, 8, 8);
            final double nb = org.jlinda.core.coregistration.utils.CoregistrationUtils.normalizedCrossCorrelation(ob, toPort(m), toPort(s), 16, 8, 8);
            assertArrayEquals("normalizedCrossCorrelation offset " + win, oa, ob, 0);
            assertEquals("normalizedCrossCorrelation corr " + win, na, nb, 1e-9 * Math.abs(na));
        }
    }

    // ------------------------------------------------------------------------------------- PhaseFilter

    @Test
    public void phaseFilters() {
        final ComplexDoubleMatrix ref = randomComplex(64, 128, 110);
        final ComplexDoubleMatrix ifg = ref.mul(correlated(ref, 0.7, 111).conj());
        final double[] kernel = {1.0 / 3, 1.0 / 3, 1.0 / 3};
        for (String method : new String[]{"goldstein", "convolution"}) {
            final PhaseFilter j = new PhaseFilter(method, ifg.dup(), 32, 3, kernel, 0.5f);
            final org.jlinda.core.filtering.PhaseFilter e =
                    new org.jlinda.core.filtering.PhaseFilter(method, toPort(ifg), 32, 3, kernel, 0.5f);
            j.filter();
            e.filter();
            assertClose("PhaseFilter " + method, j.getData(), e.getData(), FFT_TOL);
        }
    }

    // ------------------------------------------------------------------------------------- helpers

    private static DComplexMatrix toPort(ComplexDoubleMatrix j) {
        final DComplexMatrix e = new DComplexMatrix(j.rows, j.columns);
        for (int r = 0; r < j.rows; r++) {
            for (int c = 0; c < j.columns; c++) {
                e.put(r, c, j.get(r, c).real(), j.get(r, c).imag());
            }
        }
        return e;
    }

    private static DMatrixRMaj toPort(DoubleMatrix j) {
        return new DMatrixRMaj(j.toArray2());
    }

    private static DMatrixRMaj column(double[] v) {
        return new DMatrixRMaj(v.length, 1, true, v);
    }

    /** max over elements of |a - b|, divided by max |a| (0 when both are exactly equal). */
    private static double relDiff(double[] a, double[] b, double scale) {
        double d = 0;
        for (int i = 0; i < a.length; i++) {
            if (Double.isNaN(a[i]) || Double.isNaN(b[i])) {
                if (Double.isNaN(a[i]) != Double.isNaN(b[i])) {
                    return Double.POSITIVE_INFINITY;
                }
                continue;
            }
            d = Math.max(d, Math.abs(a[i] - b[i]));
        }
        return d == 0 ? 0 : d / scale;
    }

    private static void assertClose(String what, ComplexDoubleMatrix j, DComplexMatrix e, double relTol) {
        assertEquals(what + " rows", j.rows, e.rows);
        assertEquals(what + " columns", j.columns, e.columns);
        final double[] a = toPort(j).data;
        assertWithin(what, a, e.data, relTol);
    }

    private static void assertClose(String what, DoubleMatrix j, DMatrixRMaj e, double relTol) {
        assertEquals(what + " rows", j.rows, e.numRows);
        assertEquals(what + " columns", j.columns, e.numCols);
        assertWithin(what, toPort(j).data, java.util.Arrays.copyOf(e.data, e.getNumElements()), relTol);
    }

    private static void assertArrayRelClose(String what, double[] a, double[] b, double relTol) {
        assertWithin(what, a, b, relTol);
    }

    private static void assertWithin(String what, double[] a, double[] b, double relTol) {
        assertEquals(what + " length", a.length, b.length);
        double scale = 0;
        for (double v : a) {
            if (!Double.isNaN(v)) {
                scale = Math.max(scale, Math.abs(v));
            }
        }
        final double d = relDiff(a, b, scale == 0 ? 1 : scale);
        assertTrue(what + ": relative difference " + d + " > " + relTol, d <= relTol);
    }

    private static double[] randomArray(int n, long seed) {
        final Random rnd = new Random(seed);
        final double[] v = new double[n];
        for (int i = 0; i < n; i++) {
            v[i] = rnd.nextGaussian();
        }
        return v;
    }

    private static double[][] randomMatrix(int rows, int cols, long seed) {
        final Random rnd = new Random(seed);
        final double[][] m = new double[rows][cols];
        for (double[] row : m) {
            for (int c = 0; c < cols; c++) {
                row[c] = rnd.nextGaussian();
            }
        }
        return m;
    }

    private static ComplexDoubleMatrix randomComplex(int rows, int cols, long seed) {
        final Random rnd = new Random(seed);
        final ComplexDoubleMatrix m = new ComplexDoubleMatrix(rows, cols);
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                m.put(r, c, new org.jblas.ComplexDouble(rnd.nextGaussian(), rnd.nextGaussian()));
            }
        }
        return m;
    }

    /** gamma * a + sqrt(1 - gamma^2) * noise, element-wise. */
    private static ComplexDoubleMatrix correlated(ComplexDoubleMatrix a, double gamma, long seed) {
        final ComplexDoubleMatrix noise = randomComplex(a.rows, a.columns, seed);
        return a.mul(gamma).add(noise.mul(Math.sqrt(1 - gamma * gamma)));
    }

    /** a circularly shifted by (dl, dp) plus some noise: a secondary window with a known offset. */
    private static ComplexDoubleMatrix shifted(ComplexDoubleMatrix a, int dl, int dp, double noise, long seed) {
        final ComplexDoubleMatrix n = randomComplex(a.rows, a.columns, seed);
        final ComplexDoubleMatrix s = new ComplexDoubleMatrix(a.rows, a.columns);
        for (int r = 0; r < a.rows; r++) {
            for (int c = 0; c < a.columns; c++) {
                final int rr = Math.floorMod(r - dl, a.rows);
                final int cc = Math.floorMod(c - dp, a.columns);
                s.put(r, c, a.get(rr, cc).add(n.get(r, c).mul(noise)));
            }
        }
        return s;
    }

    /** A smooth peak (as from a coherence-correlation) with a sub-pixel centre and noise. */
    private static DoubleMatrix correlationSurface(int n, long seed) {
        final Random rnd = new Random(seed);
        final double r0 = n / 2.0 + 0.37;
        final double c0 = n / 2.0 - 0.81;
        final DoubleMatrix m = new DoubleMatrix(n, n);
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                final double d2 = (r - r0) * (r - r0) + (c - c0) * (c - c0);
                m.put(r, c, Math.exp(-d2 / 6.0) + 0.02 * rnd.nextGaussian());
            }
        }
        return m;
    }
}
