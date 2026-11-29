package eu.esa.sar.commons;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.util.Maths;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.*;

/**
 * computeRangeIndex / computeExtendedRangeIndex interpolate the SRGR coefficients into a per-thread
 * scratch array instead of a new array per call. The results must stay bit-identical to the
 * allocating version, also when the coefficient count changes and across threads.
 */
public class SARGeocodingSrgrScratchTest {

    private static final double[] COEFF_13 = {631472.8789249088, 0.3166902223370849, 7.865149038750229E-7,
            -3.957704908474775E-13, -2.925522813361202E-19, 6.3335584020426205E-25, -2.9413809749818036E-32,
            -1.200473077501047E-36, 1.8014886333677E-42, -1.0241528233671593E-48, -2.2068205749647573E-55,
            6.021394462107571E-61, -2.373033835294464E-67};
    private static final int WIDTH = 13638;
    private static final double SPACING = 40.0;
    private static final double FIRST = 100.0, LAST = 100.01;

    private static AbstractMetadata.SRGRCoefficientList entry(double timeMJD, double origin, double[] base,
                                                             double scale) {
        final AbstractMetadata.SRGRCoefficientList e = new AbstractMetadata.SRGRCoefficientList();
        e.timeMJD = timeMJD;
        e.ground_range_origin = origin;
        e.coefficients = new double[base.length];
        for (int i = 0; i < base.length; i++) {
            e.coefficients[i] = base[i] * (i == 0 ? 1.0 : scale);
        }
        return e;
    }

    private static AbstractMetadata.SRGRCoefficientList[] params(double[] base) {
        return new AbstractMetadata.SRGRCoefficientList[]{
                entry(FIRST, 0.0, base, 1.0),
                entry(FIRST + 0.004, 0.0, base, 1.0005),
                entry(FIRST + 0.008, 0.0, base, 0.9995)};
    }

    /** The allocating interpolation computeRangeIndex used before the scratch array. */
    private static double reference(double zdt, double slantRange, AbstractMetadata.SRGRCoefficientList[] p) {
        if (zdt < FIRST || zdt > LAST) {
            return -1.0;
        }
        int idx = 0;
        for (int i = 0; i < p.length && zdt >= p[i].timeMJD; i++) {
            idx = i;
        }
        final double[] c = new double[p[idx].coefficients.length];
        if (idx == p.length - 1) {
            idx--;
        }
        final double mu = (zdt - p[idx].timeMJD) / (p[idx + 1].timeMJD - p[idx].timeMJD);
        for (int i = 0; i < c.length; i++) {
            c[i] = Maths.interpolationLinear(p[idx].coefficients[i], p[idx + 1].coefficients[i], mu);
        }
        final double gr = SARGeocoding.computeGroundRange(WIDTH, SPACING, slantRange, c, p[idx].ground_range_origin);
        return gr < 0.0 ? -1.0 : (gr - p[idx].ground_range_origin) / SPACING;
    }

    private static void assertSameBits(String what, double expected, double actual) {
        assertEquals(what, Double.doubleToLongBits(expected), Double.doubleToLongBits(actual));
    }

    private static int checkGrid(AbstractMetadata.SRGRCoefficientList[] p) {
        int valid = 0;
        for (int t = 0; t <= 40; t++) {
            final double zdt = FIRST + t * 0.00025;
            for (int s = 0; s <= 60; s++) {
                final double slant = 840000.0 + s * 4000.0;
                final double expected = reference(zdt, slant, p);
                assertSameBits("computeRangeIndex t=" + t + " s=" + s, expected, SARGeocoding.computeRangeIndex(
                        true, WIDTH, FIRST, LAST, SPACING, zdt, slant, 0.0, p));
                if (zdt < p[p.length - 1].timeMJD) {   // below the last entry both methods interpolate
                    assertSameBits("computeExtendedRangeIndex t=" + t + " s=" + s, expected,
                            SARGeocoding.computeExtendedRangeIndex(true, WIDTH, FIRST, LAST, SPACING, zdt, slant,
                                    0.0, p));
                }
                if (expected >= 0.0) {
                    valid++;
                }
            }
        }
        return valid;
    }

    @Test
    @STTM("SNAP-4396")
    public void interpolatedRangeIndexIsBitIdenticalToAllocatingVersion() {
        final int valid = checkGrid(params(COEFF_13));
        assertTrue("the grid must hit the image, not only return -1 (valid " + valid + ")", valid > 500);
    }

    @Test
    @STTM("SNAP-4396")
    public void changingCoefficientCountOnOneThreadKeepsResultsExact() {
        final double[] coeff5 = java.util.Arrays.copyOf(COEFF_13, 5);
        // 13 -> 5 -> 13 coefficients on the same thread: a scratch array of the wrong length would
        // change the polynomial degree
        checkGrid(params(COEFF_13));
        checkGrid(params(coeff5));
        checkGrid(params(COEFF_13));
    }

    @Test
    @STTM("SNAP-4396")
    public void scratchArrayIsReusedForTheSameLengthOnly() {
        final double[] a = SARGeocoding.srgrScratch(13);
        assertSame(a, SARGeocoding.srgrScratch(13));
        final double[] b = SARGeocoding.srgrScratch(5);
        assertEquals(5, b.length);
        assertNotSame(a, b);
        assertEquals(13, SARGeocoding.srgrScratch(13).length);
    }

    @Test
    @STTM("SNAP-4396")
    public void concurrentCallersGetExactResults() throws Exception {
        final AbstractMetadata.SRGRCoefficientList[] p13 = params(COEFF_13);
        final AbstractMetadata.SRGRCoefficientList[] p5 = params(java.util.Arrays.copyOf(COEFF_13, 5));
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            final List<Future<Integer>> results = new ArrayList<>();
            for (int k = 0; k < 16; k++) {
                final AbstractMetadata.SRGRCoefficientList[] p = (k % 2 == 0) ? p13 : p5;
                results.add(pool.submit((Callable<Integer>) () -> checkGrid(p)));
            }
            for (Future<Integer> f : results) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
