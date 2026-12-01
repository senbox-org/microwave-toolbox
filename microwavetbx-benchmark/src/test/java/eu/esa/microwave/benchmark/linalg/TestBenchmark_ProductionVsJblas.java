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
import eu.esa.microwave.benchmark.linalg.jblasref.PhaseFilter;
import eu.esa.microwave.benchmark.linalg.jblasref.PolyUtils;
import eu.esa.microwave.benchmark.linalg.jblasref.SarUtils;
import eu.esa.microwave.benchmark.linalg.jblasref.SpectralUtils;
import org.ejml.data.DMatrixRMaj;
import org.jblas.ComplexDouble;
import org.jblas.ComplexDoubleMatrix;
import org.jblas.DoubleMatrix;
import org.jblas.MatrixFunctions;
import org.jlinda.core.utils.complex.DComplexMatrix;
import org.junit.Assume;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Random;

/**
 * Times the migrated production methods against the pre-migration jblas sources ({@code jblasref}) on the same
 * inputs, at the shapes the operators use. Unlike {@link TestBenchmark_JblasVsEjml}, which times copies of the
 * call sites, this measures the code that ships. Runs only with {@code -Dlinalg.bench=true}; results also go to
 * {@code target/production-vs-jblas.md}.
 */
public class TestBenchmark_ProductionVsJblas {

    @Test
    public void benchmark() throws IOException {
        Assume.assumeTrue("set -Dlinalg.bench=true to run", Boolean.getBoolean("linalg.bench"));
        final List<TestBenchmark_JblasVsEjml.Row> rows = new ArrayList<>();

        // ---- per tile: interferogram formation (flat-earth + topo phase, conj multiply) and coherence
        final int t = 512;
        final ComplexDoubleMatrix jRef = randomComplex(t, t, 1);
        final ComplexDoubleMatrix jSec = randomComplex(t, t, 2);
        final double[][] phase = randomMatrix(t, t, 3);
        final DComplexMatrix eRef = toPort(jRef);
        final DComplexMatrix eSec = toPort(jSec);
        final DMatrixRMaj ePhase = new DMatrixRMaj(phase);
        final DoubleMatrix jPhase = new DoubleMatrix(phase);
        warmupNative(jRef);

        rows.add(TestBenchmark_JblasVsEjml.run("Ifg tile: exp(i phase), muli, conj muli", t + "x" + t,
                () -> {
                    final ComplexDoubleMatrix s = jSec.dup();
                    s.muli(new ComplexDoubleMatrix(MatrixFunctions.cos(jPhase), MatrixFunctions.sin(jPhase)));
                    return jRef.dup().muli(s.conji()).get(7).real();
                },
                () -> {
                    final DComplexMatrix s = eSec.dup();
                    s.muli(DComplexMatrix.expi(ePhase));
                    return eRef.dup().muli(s.conji()).getReal(0, 7);
                }, "jblas", "port"));

        final ComplexDoubleMatrix jIfg = jRef.mul(jSec.conj());
        final ComplexDoubleMatrix jNorms = new ComplexDoubleMatrix(SarUtils.intensity(jSec), SarUtils.intensity(jRef));
        final DComplexMatrix eIfg = toPort(jIfg);
        final DComplexMatrix eNorms = toPort(jNorms);
        rows.add(TestBenchmark_JblasVsEjml.run("SarUtils.coherence3 (tile)", t + "x" + t + ", win 10x3",
                () -> SarUtils.coherence3(jIfg, jNorms, 10, 3).get(5),
                () -> org.jlinda.core.utils.SarUtils.coherence3(eIfg, eNorms, 10, 3).get(5), "jblas", "port"));

        final ComplexDoubleMatrix jIfgS = sub(jIfg, 64);
        final ComplexDoubleMatrix jNormsS = sub(jNorms, 64);
        final DComplexMatrix eIfgS = toPort(jIfgS);
        final DComplexMatrix eNormsS = toPort(jNormsS);
        rows.add(TestBenchmark_JblasVsEjml.run("SarUtils.coherence_LPR", "64x64, win 3x10",
                () -> SarUtils.coherence_LPR(jIfgS, jNormsS, 3, 10).get(5),
                () -> org.jlinda.core.utils.SarUtils.coherence_LPR(eIfgS, eNormsS, 3, 10).get(5),
                "jblas", "port"));

        // ---- per tile: flat-earth phase evaluation, degree 5
        final double[] coeff = randomArray(21, 4);
        final DoubleMatrix jl = DoubleMatrix.linspace(-1, 1, t);
        final DoubleMatrix jp = DoubleMatrix.linspace(-1, 1, t);
        final DMatrixRMaj el = new DMatrixRMaj(t, 1, true, jl.toArray());
        final DMatrixRMaj ep = new DMatrixRMaj(t, 1, true, jp.toArray());
        rows.add(TestBenchmark_JblasVsEjml.run("PolyUtils.polyval grid deg 5 (tile)", t + "x" + t,
                () -> PolyUtils.polyval(jl, jp, new DoubleMatrix(coeff), 5).get(9),
                () -> org.jlinda.core.utils.PolyUtils.polyval(el, ep, new DMatrixRMaj(21, 1, true, coeff), 5).get(9),
                "jblas", "port"));

        // ---- once per burst / secondary: degree-5 polynomial fit
        final int n = 501;
        final double[] x = randomArray(n, 5);
        final double[] y = randomArray(n, 6);
        final double[] z = randomArray(n, 7);
        rows.add(TestBenchmark_JblasVsEjml.run("PolyUtils.polyFit2D deg 5", n + " obs",
                () -> PolyUtils.polyFit2D(new DoubleMatrix(x), new DoubleMatrix(y), new DoubleMatrix(z), 5)[0],
                () -> org.jlinda.core.utils.PolyUtils.polyFit2D(column(x), column(y), column(z), 5)[0],
                "jblas", "port"));

        // ---- once per coregistration window
        for (int win : new int[]{32, 64, 128}) {
            final ComplexDoubleMatrix m = randomComplex(win, win, 10 + win);
            final ComplexDoubleMatrix s = randomComplex(win, win, 11 + win);
            final DComplexMatrix em = toPort(m);
            final DComplexMatrix es = toPort(s);
            rows.add(TestBenchmark_JblasVsEjml.run("CoregistrationUtils.crossCorrelateFFT", win + "x" + win + ", ovs 16",
                    () -> CoregistrationUtils.crossCorrelateFFT(new double[2], m, s, 16, 8, 8),
                    () -> org.jlinda.core.coregistration.utils.CoregistrationUtils.crossCorrelateFFT(new double[2], em, es, 16, 8, 8),
                    "jblas", "port"));
        }

        // ---- FFT container and phase filtering
        final ComplexDoubleMatrix f = randomComplex(256, 256, 20);
        final DComplexMatrix ef = toPort(f);
        rows.add(TestBenchmark_JblasVsEjml.run("SpectralUtils.fft2D", "256x256",
                () -> SpectralUtils.fft2D(f).get(3).real(),
                () -> org.jlinda.core.utils.SpectralUtils.fft2D(ef).getReal(0, 3), "jblas", "port"));

        final ComplexDoubleMatrix pf = sub(jIfg, 256, 512);
        final DComplexMatrix epf = toPort(pf);
        final double[] kernel = {1.0 / 3, 1.0 / 3, 1.0 / 3};
        rows.add(TestBenchmark_JblasVsEjml.run("PhaseFilter goldstein", "256x512, block 32",
                () -> {
                    final PhaseFilter pfj = new PhaseFilter("goldstein", pf, 32, 3, kernel, 0.5f);
                    pfj.filter();
                    return pfj.getData().get(5).real();
                },
                () -> {
                    final org.jlinda.core.filtering.PhaseFilter pfe =
                            new org.jlinda.core.filtering.PhaseFilter("goldstein", epf, 32, 3, kernel, 0.5f);
                    pfe.filter();
                    return pfe.getData().getReal(0, 5);
                }, "jblas", "port"));

        rows.removeIf(Objects::isNull);
        final String report = TestBenchmark_JblasVsEjml.format(rows);
        System.out.println(report);
        final Path out = Path.of("target", "production-vs-jblas.md");
        Files.createDirectories(out.getParent());
        Files.writeString(out, report);
    }

    private static void warmupNative(ComplexDoubleMatrix m) {
        // first jblas call loads the native library; keep it out of the timed kernels
        m.mmul(sub(m, m.columns, 1));
    }

    private static ComplexDoubleMatrix sub(ComplexDoubleMatrix m, int n) {
        return sub(m, n, n);
    }

    private static ComplexDoubleMatrix sub(ComplexDoubleMatrix m, int rows, int cols) {
        final ComplexDoubleMatrix out = new ComplexDoubleMatrix(rows, cols);
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                out.put(r, c, m.get(r, c));
            }
        }
        return out;
    }

    private static DComplexMatrix toPort(ComplexDoubleMatrix j) {
        final DComplexMatrix e = new DComplexMatrix(j.rows, j.columns);
        for (int r = 0; r < j.rows; r++) {
            for (int c = 0; c < j.columns; c++) {
                final ComplexDouble v = j.get(r, c);
                e.put(r, c, v.real(), v.imag());
            }
        }
        return e;
    }

    private static DMatrixRMaj column(double[] v) {
        return new DMatrixRMaj(v.length, 1, true, v);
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
        for (int i = 0; i < m.data.length; i++) {
            m.data[i] = rnd.nextGaussian();
        }
        return m;
    }
}
