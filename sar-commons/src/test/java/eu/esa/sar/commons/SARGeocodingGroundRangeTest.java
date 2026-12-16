package eu.esa.sar.commons;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.util.Maths;
import org.junit.Assume;
import org.junit.Test;

import java.util.Random;

import static org.junit.Assert.*;

/**
 * computeGroundRange solves the SRGR polynomial for the ground range with a bracketed Newton iteration.
 * It must match the exact root to 1 mm, and differ from the former binary search ({@link #legacyGroundRange},
 * which returned the first midpoint within 0.1 m of slant range) by no more than that search's own error bound
 * 0.1 m / min dP/dx over the swath.
 */
public class SARGeocodingGroundRangeTest {

    // Sentinel-1 EW GRD style, 13 coefficients (same numbers as SARGeocodingTest)
    private static final double[] COEFF_13 = {631472.8789249088, 0.3166902223370849, 7.865149038750229E-7,
            -3.957704908474775E-13, -2.925522813361202E-19, 6.3335584020426205E-25, -2.9413809749818036E-32,
            -1.200473077501047E-36, 1.8014886333677E-42, -1.0241528233671593E-48, -2.2068205749647573E-55,
            6.021394462107571E-61, -2.373033835294464E-67};
    private static final int WIDTH_13 = 13638;
    private static final double SPACING_13 = 40.0;

    // Sentinel-1 IW GRDH style, 5 coefficients, 10 m spacing, 250 km swath
    private static final double[] COEFF_5 = {8.303596e+05, 4.698616e-01, 3.716426e-07, -1.010330e-13, 1.632085e-20};
    private static final int WIDTH_5 = 25000;
    private static final double SPACING_5 = 10.0;

    private static final double EXACT_TOLERANCE = 1e-3; // metres

    /** The binary search computeGroundRange used before the Newton solver. */
    private static double legacyGroundRange(final int sourceImageWidth, final double groundRangeSpacing,
                                            final double slantRange, final double[] srgrCoeff,
                                            final double ground_range_origin) {
        double lowerGroundRange = ground_range_origin;
        final double lowerSlantRange = Maths.computePolynomialValue(lowerGroundRange, srgrCoeff);
        if (slantRange < lowerSlantRange) {
            return -1.0;
        }
        double upperGroundRange = ground_range_origin + sourceImageWidth * groundRangeSpacing;
        final double upperSlantRange = Maths.computePolynomialValue(upperGroundRange, srgrCoeff);
        if (slantRange > upperSlantRange) {
            return -1.0;
        }
        while (upperGroundRange - lowerGroundRange > 0.1) {
            final double midGroundRange = (lowerGroundRange + upperGroundRange) / 2.0;
            final double midSlantRange = Maths.computePolynomialValue(midGroundRange, srgrCoeff);
            if (Math.abs(midSlantRange - slantRange) < 0.1) {
                return midGroundRange;
            } else if (midSlantRange < slantRange) {
                lowerGroundRange = midGroundRange;
            } else if (midSlantRange > slantRange) {
                upperGroundRange = midGroundRange;
            }
        }
        return -1.0;
    }

    /** Reference root: plain bisection on the sign of P(x) - s down to 1e-9 m. */
    private static double exactRoot(final double lower, final double upper, final double s, final double[] c) {
        double lo = lower, hi = upper;
        while (hi - lo > 1e-9) {
            final double mid = 0.5 * (lo + hi);
            if (mid <= lo || mid >= hi) {
                break;
            }
            if (Maths.computePolynomialValue(mid, c) < s) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return 0.5 * (lo + hi);
    }

    private static double derivative(final double x, final double[] c) {
        double d = 0.0;
        for (int k = c.length - 1; k >= 1; k--) {
            d = d * x + k * c[k];
        }
        return d;
    }

    private static double minSlope(final double lower, final double upper, final double[] c) {
        double min = Double.MAX_VALUE;
        for (int i = 0; i <= 10000; i++) {
            min = Math.min(min, derivative(lower + (upper - lower) * i / 10000.0, c));
        }
        return min;
    }

    /** {max |new - exact|, max |new - old|, old bound} over a grid of slant ranges inside the swath */
    private static double[] checkGrid(final int width, final double spacing, final double[] coeff,
                                      final double origin, final int samples, final long seed) {
        final double lower = origin, upper = origin + width * spacing;
        final double srLo = Maths.computePolynomialValue(lower, coeff);
        final double srHi = Maths.computePolynomialValue(upper, coeff);
        final double slope = minSlope(lower, upper, coeff);
        assertTrue("test polynomial must increase over the swath", slope > 0.0);
        final double legacyBound = 0.1 / slope + EXACT_TOLERANCE;
        final Random rnd = new Random(seed);
        double maxExact = 0.0, maxLegacy = 0.0;
        for (int i = 0; i < samples; i++) {
            final double sr = srLo + (srHi - srLo) * (i + rnd.nextDouble()) / samples;
            final double actual = SARGeocoding.computeGroundRange(width, spacing, sr, coeff, origin);
            final double exact = exactRoot(lower, upper, sr, coeff);
            assertEquals("slantRange=" + sr, exact, actual, EXACT_TOLERANCE);
            maxExact = Math.max(maxExact, Math.abs(actual - exact));
            final double legacy = legacyGroundRange(width, spacing, sr, coeff, origin);
            if (legacy >= 0.0) {
                assertEquals("slantRange=" + sr, legacy, actual, legacyBound);
                maxLegacy = Math.max(maxLegacy, Math.abs(actual - legacy));
            }
        }
        return new double[]{maxExact, maxLegacy, legacyBound};
    }

    private static void report(final String label, final double spacing, final double[] r) {
        System.out.printf("srgr %s: max|new-exact| %.2e m, max|new-old| %.4f m = %.5f px (old bound %.4f m)%n",
                label, r[0], r[1], r[1] / spacing, r[2]);
    }

    @Test
    @STTM("SNAP-4398")
    public void testAccuracy13Coefficients() {
        report("13 coeff 40 m", SPACING_13, checkGrid(WIDTH_13, SPACING_13, COEFF_13, 0.0, 200_000, 1));
    }

    @Test
    @STTM("SNAP-4398")
    public void testAccuracy5Coefficients() {
        report("5 coeff 10 m", SPACING_5, checkGrid(WIDTH_5, SPACING_5, COEFF_5, 0.0, 200_000, 2));
    }

    @Test
    @STTM("SNAP-4398")
    public void testAccuracyNonZeroOrigin() {
        checkGrid(WIDTH_5, SPACING_5, COEFF_5, 12345.678, 50_000, 3);
        checkGrid(WIDTH_13, SPACING_13, COEFF_13, 2000.0, 50_000, 4);
        checkGrid(WIDTH_5, 10.000001, COEFF_5, 0.3, 50_000, 5);
    }

    @Test
    @STTM("SNAP-4398")
    public void testAccuracyPerturbedCoefficients() {
        // coefficient sets as produced by interpolating between SRGR entries, plus random widths and origins
        final Random rnd = new Random(42);
        for (int set = 0; set < 200; set++) {
            final double[] base = (set % 2 == 0) ? COEFF_13 : COEFF_5;
            final double[] c = new double[base.length];
            for (int k = 0; k < c.length; k++) {
                c[k] = base[k] * (1.0 + 0.05 * (rnd.nextDouble() - 0.5));
            }
            // realistic swaths (EW 13638 x 40 m, IW ~25000 x 10 m); far beyond them the EW polynomial turns over
            final int width = (set % 2 == 0) ? 1000 + rnd.nextInt(WIDTH_13 - 1000) : 1000 + rnd.nextInt(30000);
            final double spacing = (set % 2 == 0) ? 40.0 : 10.0;
            final double origin = rnd.nextBoolean() ? 0.0 : rnd.nextDouble() * 5000.0;
            checkGrid(width, spacing, c, origin, 2_000, set);
        }
    }

    @Test
    @STTM("SNAP-4398")
    public void testBracketEnds() {
        final double upper = WIDTH_5 * SPACING_5;
        final double srLo = Maths.computePolynomialValue(0.0, COEFF_5);
        final double srHi = Maths.computePolynomialValue(upper, COEFF_5);
        assertEquals(0.0, SARGeocoding.computeGroundRange(WIDTH_5, SPACING_5, srLo, COEFF_5, 0.0), EXACT_TOLERANCE);
        assertEquals(upper, SARGeocoding.computeGroundRange(WIDTH_5, SPACING_5, srHi, COEFF_5, 0.0), EXACT_TOLERANCE);
        assertEquals(0.0, SARGeocoding.computeGroundRange(WIDTH_5, SPACING_5, Math.nextUp(srLo), COEFF_5, 0.0), EXACT_TOLERANCE);
        assertEquals(upper, SARGeocoding.computeGroundRange(WIDTH_5, SPACING_5, Math.nextDown(srHi), COEFF_5, 0.0), EXACT_TOLERANCE);
        assertEquals(-1.0, SARGeocoding.computeGroundRange(WIDTH_5, SPACING_5, Math.nextDown(srLo), COEFF_5, 0.0), 0.0);
        assertEquals(-1.0, SARGeocoding.computeGroundRange(WIDTH_5, SPACING_5, Math.nextUp(srHi), COEFF_5, 0.0), 0.0);
        assertEquals(-1.0, SARGeocoding.computeGroundRange(WIDTH_5, SPACING_5, Double.NEGATIVE_INFINITY, COEFF_5, 0.0), 0.0);
        assertEquals(-1.0, SARGeocoding.computeGroundRange(WIDTH_5, SPACING_5, Double.POSITIVE_INFINITY, COEFF_5, 0.0), 0.0);
    }

    @Test(timeout = 10_000)
    @STTM("SNAP-4398")
    public void testNaNReturnsMinusOne() {
        // the binary search never terminated for NaN (no comparison moves either bound)
        assertEquals(-1.0, SARGeocoding.computeGroundRange(WIDTH_5, SPACING_5, Double.NaN, COEFF_5, 0.0), 0.0);
        final double[] nanCoeff = {8.0e5, Double.NaN, 0.0};
        assertEquals(-1.0, SARGeocoding.computeGroundRange(1000, 10.0, 8.0e5 + 100, nanCoeff, 0.0), 0.0);
    }

    @Test
    @STTM("SNAP-4398")
    public void testFlatAndDegeneratePolynomials() {
        final double[] flat = {5000.0, 0.0, 0.0};
        final double gr = SARGeocoding.computeGroundRange(1000, 10.0, 5000.0, flat, 0.0);
        assertTrue(gr >= 0.0 && gr <= 10000.0);
        assertEquals(-1.0, SARGeocoding.computeGroundRange(1000, 10.0, 5000.1, flat, 0.0), 0.0);
        final double grConst = SARGeocoding.computeGroundRange(1000, 10.0, 5000.0, new double[]{5000.0}, 0.0);
        assertTrue(grConst >= 0.0 && grConst <= 10000.0);
        // zero-width swath
        assertEquals(-1.0, SARGeocoding.computeGroundRange(0, 10.0, COEFF_5[0], COEFF_5, 0.0), 0.0);
        // swath narrower than the old 0.1 m search interval: the old search returned -1, the root is found now
        final double sr = COEFF_5[0] + 0.01;
        assertEquals(-1.0, legacyGroundRange(1, 0.05, sr, COEFF_5, 0.0), 0.0);
        assertEquals(exactRoot(0.0, 0.05, sr, COEFF_5),
                SARGeocoding.computeGroundRange(1, 0.05, sr, COEFF_5, 0.0), 1e-6);
    }

    @Test
    @STTM("SNAP-4398")
    public void testSteepPolynomial() {
        // slope 5 > 1: the old search often ran out of interval before |P - sr| < 0.1 and returned -1
        final double[] c = {1000.0, 5.0};
        int legacyMinusOne = 0;
        for (int i = 0; i < 20000; i++) {
            final double sr = 1000.0 + i * 0.2371;
            if (legacyGroundRange(1000, 1.0, sr, c, 0.0) == -1.0) {
                legacyMinusOne++;
            }
            assertEquals((sr - 1000.0) / 5.0, SARGeocoding.computeGroundRange(1000, 1.0, sr, c, 0.0), 1e-4);
        }
        assertTrue(legacyMinusOne > 0);
    }

    @Test(timeout = 60_000)
    @STTM("SNAP-4398")
    public void testNonMonotonicPolynomial() {
        // P(x) = x - 0.0015 x^2 + 6e-7 x^3 on [0, 2000]: local max ~201 at x~461, local min ~77 at x~1206,
        // so slant ranges in (77, 201) have three roots
        checkNonMonotonic(2000, new double[]{0.0, 1.0, -0.0015, 6e-7});
        // degree 7: P(x) = x + 150 T7(2x/3000 - 1), rising overall from -150 to 3150 with two local
        // maxima and two local minima on [0, 3000]
        checkNonMonotonic(3000, new double[]{-150.0, 5.9, -0.02613333333333333, 5.2266666666666665e-05,
                -4.9777777777777776e-08, 2.4335802469135804e-11, -5.899588477366255e-15, 5.618655692729766e-19});
    }

    private static void checkNonMonotonic(final int width, final double[] c) {
        final double srLo = Maths.computePolynomialValue(0.0, c), srHi = Maths.computePolynomialValue(width, c);
        assertTrue("test polynomial must rise end to end", srHi > srLo);
        double minP = Double.MAX_VALUE, maxP = -Double.MAX_VALUE;
        int slopeChanges = 0;
        double prevDelta = 0.0;
        for (int x = 0; x <= width; x++) {
            final double p = Maths.computePolynomialValue(x, c);
            minP = Math.min(minP, p);
            maxP = Math.max(maxP, p);
            if (x > 0) {
                final double delta = p - Maths.computePolynomialValue(x - 1, c);
                if (prevDelta != 0.0 && Math.signum(delta) != Math.signum(prevDelta)) {
                    slopeChanges++;
                }
                prevDelta = delta;
            }
        }
        assertTrue("test polynomial must be non-monotonic", slopeChanges >= 2);
        int checked = 0;
        for (int i = 0; i <= 50_000; i++) {
            final double sr = minP - 1.0 + (maxP - minP + 2.0) * i / 50_000;
            final double gr = SARGeocoding.computeGroundRange(width, 1.0, sr, c, 0.0);
            if (sr < srLo || sr > srHi) {
                assertEquals(-1.0, gr, 0.0); // same end checks as before
            } else {
                assertTrue("slantRange=" + sr + " gr=" + gr, gr >= 0.0 && gr <= width);
                assertEquals(sr, Maths.computePolynomialValue(gr, c), 1e-3);
                checked++;
            }
        }
        assertTrue("most slant ranges must lie inside the swath, checked " + checked, checked > 25_000);
    }

    private static AbstractMetadata.SRGRCoefficientList entry(double timeMJD, double[] base, double scale) {
        final AbstractMetadata.SRGRCoefficientList e = new AbstractMetadata.SRGRCoefficientList();
        e.timeMJD = timeMJD;
        e.ground_range_origin = 0.0;
        e.coefficients = new double[base.length];
        for (int i = 0; i < base.length; i++) {
            e.coefficients[i] = base[i] * (i == 0 ? 1.0 : scale);
        }
        return e;
    }

    private static double[] interpolatedCoefficients(double zdt, AbstractMetadata.SRGRCoefficientList[] list) {
        int idx = 0;
        for (int i = 0; i < list.length && zdt >= list[i].timeMJD; i++) {
            idx = i;
        }
        if (idx == list.length - 1) {
            idx--;
        }
        final double mu = (zdt - list[idx].timeMJD) / (list[idx + 1].timeMJD - list[idx].timeMJD);
        final double[] c = new double[list[idx].coefficients.length];
        for (int i = 0; i < c.length; i++) {
            c[i] = Maths.interpolationLinear(list[idx].coefficients[i], list[idx + 1].coefficients[i], mu);
        }
        return c;
    }

    @Test
    @STTM("SNAP-4398")
    public void testComputeRangeIndexMultiEntry() {
        final double first = 100.0, last = 100.01;
        for (double[] base : new double[][]{COEFF_13, COEFF_5}) {
            final int width = base == COEFF_13 ? WIDTH_13 : WIDTH_5;
            final double spacing = base == COEFF_13 ? SPACING_13 : SPACING_5;
            final AbstractMetadata.SRGRCoefficientList[] list = {
                    entry(first, base, 1.0), entry(first + 0.004, base, 1.01), entry(first + 0.008, base, 0.995)};
            double slope = Double.MAX_VALUE;
            for (AbstractMetadata.SRGRCoefficientList e : list) {
                slope = Math.min(slope, minSlope(0.0, width * spacing, e.coefficients));
            }
            // interpolated (or slightly extrapolated) coefficient sets: allow 10 % below the entries' min slope
            final double legacyIndexBound = (0.1 / (0.9 * slope) + EXACT_TOLERANCE) / spacing;
            final double srLo = Maths.computePolynomialValue(0.0, base);
            final double srHi = Maths.computePolynomialValue(width * spacing * 0.98, base);
            final Random rnd = new Random(11);
            int valid = 0;
            double maxIndexDiff = 0.0;
            for (int i = 0; i < 50_000; i++) {
                final double zdt = first + (last - first) * rnd.nextDouble();
                final double sr = srLo + (srHi - srLo) * rnd.nextDouble();
                final double[] c = interpolatedCoefficients(zdt, list);
                final double legacyGr = legacyGroundRange(width, spacing, sr, c, 0.0);
                final double ri = SARGeocoding.computeRangeIndex(true, width, first, last, spacing, zdt, sr, 0.0, list);
                if (legacyGr < 0.0) {
                    continue;
                }
                valid++;
                assertEquals(exactRoot(0.0, width * spacing, sr, c) / spacing, ri, EXACT_TOLERANCE / spacing);
                assertEquals(legacyGr / spacing, ri, legacyIndexBound);
                maxIndexDiff = Math.max(maxIndexDiff, Math.abs(legacyGr / spacing - ri));
                if (zdt <= list[list.length - 1].timeMJD) {
                    final double eri = SARGeocoding.computeExtendedRangeIndex(true, width, first, last, spacing, zdt,
                            sr, 0.0, list);
                    assertEquals(ri, eri, 0.0);
                }
            }
            assertTrue(valid > 45_000);
            System.out.printf("srgr range index %d coeff: max|new-old| %.5f px%n", base.length, maxIndexDiff);
        }
    }

    /** Run with -Dmtbx.test.srgrBench=true to print ns/call of the old binary search vs computeGroundRange. */
    @Test
    @STTM("SNAP-4398")
    public void benchmarkGroundRange() {
        Assume.assumeTrue(Boolean.getBoolean("mtbx.test.srgrBench"));
        bench("13 coefficients, 40 m", WIDTH_13, SPACING_13, COEFF_13);
        bench("5 coefficients, 10 m", WIDTH_5, SPACING_5, COEFF_5);
    }

    private static void bench(String label, int width, double spacing, double[] coeff) {
        final int n = 1 << 16;
        final double[] sr = new double[n];
        final double srLo = Maths.computePolynomialValue(0.0, coeff);
        final double srHi = Maths.computePolynomialValue(width * spacing, coeff);
        final Random rnd = new Random(5);
        for (int i = 0; i < n; i++) {
            sr[i] = srLo + (srHi - srLo) * rnd.nextDouble();
        }
        double sink = 0;
        long bestOld = Long.MAX_VALUE, bestNew = Long.MAX_VALUE;
        for (int round = 0; round < 30; round++) {
            long t0 = System.nanoTime();
            for (int i = 0; i < n; i++) {
                sink += legacyGroundRange(width, spacing, sr[i], coeff, 0.0);
            }
            long t1 = System.nanoTime();
            for (int i = 0; i < n; i++) {
                sink += SARGeocoding.computeGroundRange(width, spacing, sr[i], coeff, 0.0);
            }
            long t2 = System.nanoTime();
            bestOld = Math.min(bestOld, t1 - t0);
            bestNew = Math.min(bestNew, t2 - t1);
        }
        System.out.printf("srgr bench %s: binary search %.1f ns/call, computeGroundRange %.1f ns/call, speed-up %.2fx (sink %.1f)%n",
                label, (double) bestOld / n, (double) bestNew / n, (double) bestOld / bestNew, sink);
    }
}
