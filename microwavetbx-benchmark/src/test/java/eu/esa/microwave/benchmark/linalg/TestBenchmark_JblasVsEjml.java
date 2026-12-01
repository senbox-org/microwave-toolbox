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

import org.jblas.ComplexDouble;
import org.jblas.ComplexDoubleMatrix;
import org.junit.Assume;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.DoubleSupplier;

import static org.junit.Assert.assertTrue;

/**
 * jblas vs EJML on the operations jLinda actually runs, at the sizes it runs them.
 *
 * parity() always runs and checks the two implementations agree. benchmark() runs only with
 * -Dlinalg.bench=true:
 * <pre>
 *   mvn -o test -pl microwavetbx-benchmark -Dtest=TestBenchmark_JblasVsEjml -Dlinalg.bench=true
 * </pre>
 * Timing: time-based warmup per kernel, then interleaved trials (jblas, EJML alternating, order flipped
 * every trial) so drift hits both sides equally; reported figure is the median ns/op over trials.
 */
public class TestBenchmark_JblasVsEjml {

    private static final long WARMUP_NS = 1_500_000_000L;
    private static final long TRIAL_NS = 150_000_000L;
    private static final int TRIALS = 15;

    private static volatile double sink;

    // ------------------------------------------------------------------ parity

    @Test
    public void parity() {
        final List<String> rows = new ArrayList<>();
        for (int deg : new int[]{2, 3, 5}) {
            final LinAlgKernels.PolyFit2D k = new LinAlgKernels.PolyFit2D(501, deg, 11);
            rows.add(check("K1 polyFit2D deg" + deg, relDiff(k.jblas(), k.ejml()), 1e-9));
            final LinAlgKernels.FlatEarthLU f = new LinAlgKernels.FlatEarthLU(501, deg, 12);
            rows.add(check("K2 flatEarth LU deg" + deg, relDiff(f.jblas(), f.ejml()), 1e-9));
            for (LinAlgKernels.NormalEq m : LinAlgKernels.NormalEq.values()) {
                rows.add(check("K1 deg" + deg + " " + m, relDiff(k.jblas(), k.ejml(m)), 1e-9));
                rows.add(check("K2 deg" + deg + " " + m, relDiff(f.jblas(), f.ejml(m)), 1e-9));
            }
        }
        final LinAlgKernels.BaselineChol b = new LinAlgKernels.BaselineChol(100, 12, 13);
        rows.add(check("K3 baseline chol", relDiff(b.jblas(), b.ejml()), 1e-9));
        for (int[] w : new int[][]{{3, 10}, {10, 10}}) {
            final LinAlgKernels.LprWindowFit l = new LinAlgKernels.LprWindowFit(w[0], w[1], 14);
            rows.add(check("K4 LPR fit " + w[0] + "x" + w[1], relDiff(l.jblas(), l.ejml()), 1e-12));
        }
        for (int chip : new int[]{16, 32, 64}) {
            final LinAlgKernels.OversampledPeak o = new LinAlgKernels.OversampledPeak(chip, 16, 15);
            rows.add(check("K5 oversampledPeak " + chip, relDiff(flat(o.jblas()), flat(o.ejml())), 1e-12));
            rows.add(check("K5 oversampledPeak tuned " + chip, relDiff(flat(o.jblas()), flat(o.javaTuned())), 1e-12));
        }
        final LinAlgKernels.AzimuthFilterApply az = new LinAlgKernels.AzimuthFilterApply(128, 96, 16);
        rows.add(check("K6 azimuth diag shim", relDiff(interleave(az.jblas()), az.shimDiag()), 0));
        rows.add(check("K6 azimuth literal gemm", relDiff(interleave(az.jblas()), az.literalDenseGemm()), 0));
        final LinAlgKernels.IfgTileKernel ifg = new LinAlgKernels.IfgTileKernel(128, 96, 17);
        rows.add(check("K7 ifg tile kernel", relDiff(interleave(ifg.jblas()), ifg.shim()), 0));
        rows.forEach(System.out::println);
    }

    private static String check(String name, double diff, double tol) {
        assertTrue(name + ": relative diff " + diff + " > " + tol, diff <= tol);
        return String.format("%-28s max rel diff = %.3e (tol %.0e)", name, diff, tol);
    }

    // ------------------------------------------------------------------ benchmark

    @Test
    public void benchmark() throws IOException {
        Assume.assumeTrue("set -Dlinalg.bench=true to run", Boolean.getBoolean("linalg.bench"));

        final List<Row> rows = new ArrayList<>();

        // throwaway: absorbs jblas native loading and its temp-DLL cleanup thread
        final LinAlgKernels.PolyFit2D warm = new LinAlgKernels.PolyFit2D(501, 3, 10);
        run("warmup", "", () -> warm.jblas()[0], () -> warm.ejml()[0], "jblas", "EJML");

        for (int deg : new int[]{2, 3, 5}) {
            final LinAlgKernels.PolyFit2D k = new LinAlgKernels.PolyFit2D(501, deg, 11);
            rows.add(run("K1 PolyUtils.polyFit2D", "501 obs, " + k.nCoef + "x" + k.nCoef,
                    () -> k.jblas()[0], () -> k.ejml()[0], "jblas", "EJML symmPosDef"));
            rows.add(run("K1 PolyUtils.polyFit2D", "501 obs, " + k.nCoef + "x" + k.nCoef,
                    () -> k.jblas()[0], () -> k.ejml(LinAlgKernels.NormalEq.MULT_INNER)[0], "jblas", "+ multInner"));
            rows.add(run("K1 PolyUtils.polyFit2D", "501 obs, " + k.nCoef + "x" + k.nCoef,
                    () -> k.jblas()[0], () -> k.ejml(LinAlgKernels.NormalEq.RANK1_LOOP)[0], "jblas", "+ rank-1 loop"));
        }
        for (int deg : new int[]{2, 5}) {
            final LinAlgKernels.FlatEarthLU f = new LinAlgKernels.FlatEarthLU(501, deg, 12);
            rows.add(run("K2 Ifg flat-earth fit", "501 obs, " + f.d.nCoef + "x" + f.d.nCoef,
                    () -> f.jblas()[0], () -> f.ejml()[0], "jblas", "EJML lu"));
            rows.add(run("K2 Ifg flat-earth fit", "501 obs, " + f.d.nCoef + "x" + f.d.nCoef,
                    () -> f.jblas()[0], () -> f.ejml(LinAlgKernels.NormalEq.MULT_INNER)[0], "jblas", "+ multInner"));
            rows.add(run("K2 Ifg flat-earth fit", "501 obs, " + f.d.nCoef + "x" + f.d.nCoef,
                    () -> f.jblas()[0], () -> f.ejml(LinAlgKernels.NormalEq.RANK1_LOOP)[0], "jblas", "+ rank-1 loop"));
        }
        final LinAlgKernels.BaselineChol b = new LinAlgKernels.BaselineChol(100, 12, 13);
        rows.add(run("K3 Baseline chol + 4 solves", "100 obs, 12x12",
                () -> b.jblas()[0], () -> b.ejml()[0], "jblas", "EJML chol"));
        for (int[] w : new int[][]{{3, 10}, {10, 10}}) {
            final LinAlgKernels.LprWindowFit l = new LinAlgKernels.LprWindowFit(w[0], w[1], 14);
            rows.add(run("K4 coherence_LPR per-pixel fit", "win " + w[0] + "x" + w[1] + " (" + l.nPoints + "x2)",
                    () -> l.jblas()[0], () -> l.ejml()[0], "jblas", "EJML lu reused"));
        }
        for (int chip : new int[]{16, 32, 64}) {
            final LinAlgKernels.OversampledPeak o = new LinAlgKernels.OversampledPeak(chip, 16, 15);
            rows.add(run("K5 oversampledPeak kr·chip·kcᵀ", "chip " + chip + ", ovs 16 (49x" + chip + ")",
                    () -> o.jblas()[0][0], () -> o.ejml()[0][0], "jblas", "EJML mult"));
            rows.add(run("K5 oversampledPeak kr·chip·kcᵀ", "chip " + chip + ", ovs 16 (49x" + chip + ")",
                    () -> o.jblas()[0][0], () -> o.javaTuned()[0][0], "jblas", "Java i-k-j"));
        }
        for (int n : new int[]{256, 512}) {
            final LinAlgKernels.AzimuthFilterApply az = new LinAlgKernels.AzimuthFilterApply(n, n, 16);
            rows.add(run("K6 AzimuthFilter.applyFilter", n + "x" + n + " tile",
                    () -> az.jblas().get(0).real(), () -> az.shimDiag()[0], "jblas zgemm", "row-scale"));
            rows.add(run("K6 AzimuthFilter.applyFilter", n + "x" + n + " tile",
                    () -> az.jblas().get(0).real(), () -> az.literalDenseGemm()[0], "jblas zgemm", "Java dense gemm"));
        }
        for (int n : new int[]{512, 1024}) {
            final LinAlgKernels.IfgTileKernel ifg = new LinAlgKernels.IfgTileKernel(n, n, 17);
            rows.add(run("K7 Ifg tile cos/sin+mul+conjmul", n + "x" + n + " tile",
                    () -> ifg.jblas().get(0).real(), () -> ifg.shim()[0], "jblas", "double[] shim"));
        }

        rows.removeIf(java.util.Objects::isNull);
        final String report = format(rows);
        System.out.println(report);
        final Path out = Paths.get("target", "jblas-vs-ejml.md");
        Files.createDirectories(out.getParent());
        Files.writeString(out, report);
    }

    /**
     * Whole per-window cost of CoregistrationUtils.crossCorrelateFFT as currently built, for scale. Before the
     * EJML migration (jblas, Linux) it was 2.5 / 7.1 / 20.7 ms for 32 / 64 / 128 windows.
     */
    @Test
    public void crossCorrelateFFTCost() {
        Assume.assumeTrue("set -Dlinalg.bench=true to run", Boolean.getBoolean("linalg.bench"));
        for (int win : new int[]{32, 64, 128}) {
            final java.util.Random rnd = new java.util.Random(win);
            final org.jlinda.core.utils.complex.DComplexMatrix m = new org.jlinda.core.utils.complex.DComplexMatrix(win, win);
            final org.jlinda.core.utils.complex.DComplexMatrix s = new org.jlinda.core.utils.complex.DComplexMatrix(win, win);
            for (int i = 0; i < m.data.length; i++) {
                m.data[i] = rnd.nextGaussian();
                s.data[i] = 0.7 * m.data[i] + 0.3 * rnd.nextGaussian();
            }
            final DoubleSupplier op = () -> {
                final double[] off = new double[2];
                return org.jlinda.core.coregistration.utils.CoregistrationUtils.crossCorrelateFFT(off, m, s, 16, 8, 8);
            };
            final double est = warm(op);
            final double[] t = new double[TRIALS];
            for (int i = 0; i < TRIALS; i++) {
                t[i] = trial(op, Math.max(1, (long) (TRIAL_NS / est)));
            }
            System.out.printf("crossCorrelateFFT %dx%d ovs16: %s per window%n", win, win, fmt(median(t)));
        }
    }

    record Row(String kernel, String shape, String libA, String libB, double nsA, double nsB) {
    }

    static Row run(String kernel, String shape, DoubleSupplier a, DoubleSupplier b, String libA, String libB) {
        final String only = System.getProperty("linalg.only");
        if (only != null && !kernel.startsWith("warmup")
                && Arrays.stream(only.split(",")).noneMatch(kernel::startsWith)) {
            return null;
        }
        final double estA = warm(a);
        final double estB = warm(b);
        final long batchA = Math.max(1, (long) (TRIAL_NS / estA));
        final long batchB = Math.max(1, (long) (TRIAL_NS / estB));
        final double[] ta = new double[TRIALS];
        final double[] tb = new double[TRIALS];
        for (int t = 0; t < TRIALS; t++) {
            if ((t & 1) == 0) {
                ta[t] = trial(a, batchA);
                tb[t] = trial(b, batchB);
            } else {
                tb[t] = trial(b, batchB);
                ta[t] = trial(a, batchA);
            }
        }
        final Row row = new Row(kernel, shape, libA, libB, median(ta), median(tb));
        System.out.printf("%-34s %-26s %14s %12.0f ns  %16s %12.0f ns  ratio %.2f%n",
                kernel, shape, libA, row.nsA, libB, row.nsB, row.nsB / row.nsA);
        return row;
    }

    private static double warm(DoubleSupplier op) {
        final long end = System.nanoTime() + WARMUP_NS;
        long n = 0;
        double s = 0;
        final long start = System.nanoTime();
        while (System.nanoTime() < end || n < 3) {
            s += op.getAsDouble();
            n++;
        }
        sink += s;
        return (double) (System.nanoTime() - start) / n;
    }

    private static double trial(DoubleSupplier op, long batch) {
        double s = 0;
        final long t0 = System.nanoTime();
        for (long i = 0; i < batch; i++) {
            s += op.getAsDouble();
        }
        final long t1 = System.nanoTime();
        sink += s;
        return (double) (t1 - t0) / batch;
    }

    private static double median(double[] v) {
        final double[] c = v.clone();
        Arrays.sort(c);
        return c[c.length / 2];
    }

    static String format(List<Row> rows) {
        final StringBuilder sb = new StringBuilder();
        sb.append("Java ").append(System.getProperty("java.version")).append(", ")
                .append(System.getProperty("os.name")).append(' ').append(System.getProperty("os.arch"))
                .append(", ").append(Runtime.getRuntime().availableProcessors()).append(" CPUs\n\n");
        sb.append("| Kernel | Shape | jblas | ns/op | port | ns/op | port / jblas |\n");
        sb.append("|---|---|---|---:|---|---:|---:|\n");
        for (Row r : rows) {
            sb.append(String.format("| %s | %s | %s | %s | %s | %s | **%.2f** |%n",
                    r.kernel, r.shape, r.libA, fmt(r.nsA), r.libB, fmt(r.nsB), r.nsB / r.nsA));
        }
        return sb.toString();
    }

    private static String fmt(double ns) {
        if (ns >= 1e6) {
            return String.format("%.2f ms", ns / 1e6);
        }
        if (ns >= 1e3) {
            return String.format("%.2f µs", ns / 1e3);
        }
        return String.format("%.0f ns", ns);
    }

    // ------------------------------------------------------------------ helpers

    private static double relDiff(double[] a, double[] b) {
        if (a.length != b.length) {
            throw new IllegalArgumentException("length " + a.length + " vs " + b.length);
        }
        double maxAbs = 0, maxDiff = 0;
        for (int i = 0; i < a.length; i++) {
            maxAbs = Math.max(maxAbs, Math.abs(a[i]));
            maxDiff = Math.max(maxDiff, Math.abs(a[i] - b[i]));
        }
        return maxAbs == 0 ? maxDiff : maxDiff / maxAbs;
    }

    private static double[] flat(double[][] m) {
        return Arrays.stream(m).flatMapToDouble(Arrays::stream).toArray();
    }

    /** jblas column-major complex matrix -> interleaved row-major, for comparison with the shim layout. */
    private static double[] interleave(ComplexDoubleMatrix m) {
        final double[] out = new double[2 * m.rows * m.columns];
        final ComplexDouble c = new ComplexDouble(0);
        for (int r = 0; r < m.rows; r++) {
            for (int col = 0; col < m.columns; col++) {
                m.get(r, col, c);
                out[2 * (r * m.columns + col)] = c.real();
                out[2 * (r * m.columns + col) + 1] = c.imag();
            }
        }
        return out;
    }
}
