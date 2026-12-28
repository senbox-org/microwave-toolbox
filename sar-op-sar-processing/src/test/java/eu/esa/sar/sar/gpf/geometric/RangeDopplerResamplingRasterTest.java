package eu.esa.sar.sar.gpf.geometric;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.calibration.gpf.support.Calibrator;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.internal.TileImpl;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import java.awt.Point;
import java.awt.image.BandedSampleModel;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.File;
import java.lang.management.ManagementFactory;
import java.util.Random;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * {@link RangeDopplerGeocodingOp.ResamplingRaster#getSamples} reuses its sub-swath buffers instead
 * of allocating them per call (once per output pixel per band). These tests check it returns
 * exactly what the former allocating implementation returned, and that it no longer allocates.
 */
public class RangeDopplerResamplingRasterTest {

    private static final int X0 = 100, Y0 = 50, W = 40, H = 30;
    private static final double NO_DATA = 0.0;

    /** Fake retro-calibration: sub-swath depends on x, so kernels straddle sub-swath borders. */
    private static final class FakeCalibrator implements Calibrator {
        boolean sawDirtySubSwathInput = false;

        @Override
        public double applyRetroCalibration(int x, int y, double v, String bandPolar, Unit.UnitType bandUnit,
                                            int[] subSwathIndex) {
            if (subSwathIndex[0] != -1) {
                sawDirtySubSwathInput = true;
            }
            subSwathIndex[0] = 1 + (x / 7) % 3;
            return v * 1.5 + y;
        }

        @Override
        public double applyCalibration(double v, double rangeIndex, double azimuthIndex, double slantRange,
                                       double satelliteHeight, double sceneToEarthCentre, double localIncidenceAngle,
                                       String bandName, String bandPolar, Unit.UnitType bandUnit, int[] subSwathIndex) {
            return v;
        }

        @Override public void setUserSelections(Product p, String[] s, boolean a, boolean b, boolean c, boolean d) { }
        @Override public void initialize(Operator op, Product s, Product t, boolean a, boolean b) { }
        @Override public void computeTile(Band b, Tile t, ProgressMonitor pm) { }
        @Override public void setOutputImageInComplex(boolean flag) { }
        @Override public void setOutputImageIndB(boolean flag) { }
        @Override public void setIncidenceAngleForSigma0(String s) { }
        @Override public void setExternalAuxFile(File file) { }
        @Override public void setAuxFileFlag(String auxFile) { }
        @Override public void removeFactorsForCurrentTile(Band b, Tile t, String s) { }
        @Override public Product createTargetProduct(Product p, String[] names) { return null; }
        @Override public String[] getSupportedMissions() { return new String[0]; }
    }

    private static final class Fixture {
        final FakeCalibrator calibrator = new FakeCalibrator();
        final RangeDopplerGeocodingOp.TileData amplitude;   // computeIntensity == false
        final RangeDopplerGeocodingOp.TileData complex;     // i/q -> intensity
        final Tile tileI, tileQ, ampTile;

        Fixture() {
            final Product product = new Product("p", "t", X0 + W, Y0 + H);
            final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
            final Band amp = product.addBand("Amplitude_VV", ProductData.TYPE_FLOAT32);
            amp.setUnit(Unit.AMPLITUDE);
            amp.setNoDataValue(NO_DATA);
            final Band i = product.addBand("i_VV", ProductData.TYPE_FLOAT32);
            i.setUnit(Unit.REAL);
            i.setNoDataValue(NO_DATA);
            final Band q = product.addBand("q_VV", ProductData.TYPE_FLOAT32);
            q.setUnit(Unit.IMAGINARY);
            q.setNoDataValue(NO_DATA);
            final Band target = product.addBand("target", ProductData.TYPE_FLOAT32);

            final Random rnd = new Random(42);
            tileI = new TileImpl(i, filledRaster(rnd));
            tileQ = new TileImpl(q, filledRaster(rnd));
            ampTile = new TileImpl(amp, filledRaster(rnd));
            final Tile targetTile = new TileImpl(target, filledRaster(rnd));

            amplitude = new RangeDopplerGeocodingOp.TileData(targetTile, new Band[]{amp}, false, false, "Sigma0_VV",
                    Unit.UnitType.AMPLITUDE, absRoot, calibrator, Resampling.BILINEAR_INTERPOLATION, ampTile, null);
            amplitude.imgResamplingRaster.setSourceTiles(ampTile, null);
            complex = new RangeDopplerGeocodingOp.TileData(targetTile, new Band[]{i, q}, false, false, "Sigma0_VV",
                    Unit.UnitType.REAL, absRoot, calibrator, Resampling.BILINEAR_INTERPOLATION, tileI, tileQ);
            complex.imgResamplingRaster.setSourceTiles(tileI, tileQ);
            assertFalse(amplitude.computeIntensity);
            assertTrue(complex.computeIntensity);
        }

        private static Raster filledRaster(Random rnd) {
            final WritableRaster r = Raster.createWritableRaster(
                    new BandedSampleModel(DataBuffer.TYPE_FLOAT, W, H, 1), new Point(X0, Y0));
            for (int y = 0; y < H; y++) {
                for (int x = 0; x < W; x++) {
                    final int k = rnd.nextInt(20);
                    final float v = k == 0 ? Float.NaN : k == 1 ? (float) NO_DATA : 1 + rnd.nextFloat() * 100;
                    r.setSample(X0 + x, Y0 + y, 0, v);
                }
            }
            return r;
        }
    }

    /** Result of one getSamples call: return value, sub-swath index and samples, or the exception. */
    private static final class Result {
        boolean allValid;
        int subSwathIndex;
        double[][] samples;
        Class<?> exception;

        void assertSame(Result o, String msg) {
            assertEquals(msg, o.exception, exception);
            if (exception == null) {
                assertEquals(msg, o.allValid, allValid);
                assertEquals(msg, o.subSwathIndex, subSwathIndex);
                for (int i = 0; i < samples.length; i++) {
                    assertArrayEquals(msg, o.samples[i], samples[i], 0.0);
                }
            }
        }
    }

    /**
     * The pre-change getSamples, allocating per call; verbatim apart from field access and the no-data rule of a complex
     * pair, which is no data where both i and q are 0 (SNAP-4412).
     */
    private static Result legacyGetSamples(RangeDopplerGeocodingOp.TileData td, Calibrator calibrator, Tile tileI,
                                           Tile tileQ, double rangeIndex, double azimuthIndex, int[] x, int[] y) {
        final Result r = new Result();
        final double[][] samples = new double[y.length][x.length];
        r.samples = samples;
        final ProductData dataBufferI = tileI.getDataBuffer();
        final ProductData dataBufferQ = tileQ == null ? null : tileQ.getDataBuffer();
        try {
            final int[][] subSwathIndices = new int[y.length][x.length];
            boolean allPixelsFromSameSubSwath = true;
            boolean allValid = true;
            for (int i = 0; i < y.length; i++) {
                for (int j = 0; j < x.length; j++) {
                    final int index = tileI.getDataBufferIndex(x[j], y[i]);
                    double v = dataBufferI.getElemDoubleAt(index);
                    final double q = td.computeIntensity ? dataBufferQ.getElemDoubleAt(index) : 0;
                    if (Double.isNaN(v) || Double.isNaN(q) || v == NO_DATA && q == NO_DATA) {
                        samples[i][j] = td.noDataValue;
                        allValid = false;
                        continue;
                    }
                    samples[i][j] = v;
                    if (td.computeIntensity) {
                        samples[i][j] = v * v + q * q;
                    }
                    final int[] subSwathIndex = {-1};
                    if (td.applyRetroCalibration) {
                        samples[i][j] = calibrator.applyRetroCalibration(
                                x[j], y[i], samples[i][j], td.bandPolar, td.bandUnit, subSwathIndex);
                        subSwathIndices[i][j] = subSwathIndex[0];
                        if (subSwathIndex[0] != subSwathIndices[0][0]) {
                            allPixelsFromSameSubSwath = false;
                        }
                    }
                }
            }
            if (allPixelsFromSameSubSwath) {
                r.subSwathIndex = subSwathIndices[0][0];
            } else {
                int xIdx = -1, yIdx = -1;
                for (int i = 0; i < y.length; i++) {
                    if (Math.abs(azimuthIndex - y[i]) <= 0.5) {
                        yIdx = i;
                        break;
                    }
                }
                for (int j = 0; j < x.length; j++) {
                    if (Math.abs(rangeIndex - x[j]) <= 0.5) {
                        xIdx = j;
                        break;
                    }
                }
                if (xIdx != -1 && yIdx != -1) {
                    r.subSwathIndex = subSwathIndices[yIdx][xIdx];
                    final double sample = samples[yIdx][xIdx];
                    for (double[] row : samples) {
                        java.util.Arrays.fill(row, sample);
                    }
                } else {
                    throw new OperatorException("Invalid x and y input for getSamples");
                }
            }
            r.allValid = allValid;
        } catch (Exception e) {
            r.exception = e.getClass();
        }
        return r;
    }

    private static Result newGetSamples(RangeDopplerGeocodingOp.TileData td, double rangeIndex, double azimuthIndex,
                                        int[] x, int[] y) {
        final Result r = new Result();
        r.samples = new double[y.length][x.length];
        try {
            td.imgResamplingRaster.setRangeAzimuthIndices(rangeIndex, azimuthIndex);
            r.allValid = td.imgResamplingRaster.getSamples(x, y, r.samples);
            r.subSwathIndex = td.imgResamplingRaster.getSubSwathIndex();
        } catch (Exception e) {
            r.exception = e.getClass();
        }
        return r;
    }

    @Test
    @STTM("SNAP-4396")
    public void reusedBuffersGiveSameResultsAsAllocatingImplementation() {
        final Fixture f = new Fixture();
        final Random rnd = new Random(3);
        final int[] kernelSizes = {2, 4, 1, 2, 4, 2};   // size changes force buffer reallocation
        int mixed = 0, invalid = 0;
        for (int n = 0; n < 30_000; n++) {
            final boolean useComplex = rnd.nextBoolean();
            final RangeDopplerGeocodingOp.TileData td = useComplex ? f.complex : f.amplitude;
            td.applyRetroCalibration = rnd.nextInt(4) != 0;
            final int k = kernelSizes[(n / 500) % kernelSizes.length];
            final int x0 = X0 + rnd.nextInt(W - k + 1), y0 = Y0 + rnd.nextInt(H - k + 1);
            final int[] x = new int[k], y = new int[k];
            for (int i = 0; i < k; i++) {
                x[i] = x0 + i;
                y[i] = y0 + i;
            }
            // mostly inside the kernel; sometimes off it, which makes mixed sub-swaths throw
            final double rangeIndex = x0 + rnd.nextDouble() * (k + (rnd.nextInt(10) == 0 ? 3 : 0)) - 0.4;
            final double azimuthIndex = y0 + rnd.nextDouble() * k - 0.4;

            final Result expected = legacyGetSamples(td, f.calibrator, useComplex ? f.tileI : f.ampTile,
                    useComplex ? f.tileQ : null, rangeIndex, azimuthIndex, x, y);
            final Result actual = newGetSamples(td, rangeIndex, azimuthIndex, x, y);
            actual.assertSame(expected, "call " + n);
            if (expected.exception != null) {
                invalid++;
            } else if (td.applyRetroCalibration && expected.samples[0][0] == expected.samples[k - 1][k - 1] && k > 1) {
                mixed++;
            }
        }
        assertFalse("calibrator must always receive subSwathIndex[0] == -1", f.calibrator.sawDirtySubSwathInput);
        assertTrue("exercise the mixed-sub-swath branch", mixed > 0);
        assertTrue("exercise the invalid-kernel branch", invalid > 0);
    }

    @Test
    @STTM("SNAP-4396")
    public void getSamplesDoesNotAllocate() {
        assumeTrue(ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean);
        final com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        assumeTrue(mx.isThreadAllocatedMemorySupported() && mx.isThreadAllocatedMemoryEnabled());
        final Fixture f = new Fixture();
        final RangeDopplerGeocodingOp.TileData td = f.complex;
        td.applyRetroCalibration = true;
        final int[] x = new int[2], y = new int[2];
        final double[][] samples = new double[2][2];
        final RangeDopplerGeocodingOp.ResamplingRaster raster = td.imgResamplingRaster;
        final int calls = 200_000;
        long allocated = 0;
        for (int round = 0; round < 2; round++) {   // first round warms up / sizes the buffers
            final long before = mx.getThreadAllocatedBytes(Thread.currentThread().getId());
            for (int n = 0; n < calls; n++) {
                // stay inside one sub-swath (x / 7 constant) so no exception path is taken
                x[0] = X0 + (n % 6);
                x[1] = x[0] + 1;
                y[0] = Y0 + (n % (H - 1));
                y[1] = y[0] + 1;
                raster.setRangeAzimuthIndices(x[0] + 0.3, y[0] + 0.3);
                try {
                    raster.getSamples(x, y, samples);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }
            allocated = mx.getThreadAllocatedBytes(Thread.currentThread().getId()) - before;
        }
        // the former implementation allocated >= 4 arrays per call (> 100 bytes): > 20 MB here
        assertTrue("getSamples allocated " + allocated + " bytes over " + calls + " calls", allocated < 1024 * 1024);
    }

    /** Opt-in timing: -Dmtbx.test.rdBench=true. Bilinear (2x2) getSamples with retro-calibration. */
    @Test
    @STTM("SNAP-4396")
    public void benchGetSamples() throws Exception {
        assumeTrue(Boolean.getBoolean("mtbx.test.rdBench"));
        final com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        final Fixture f = new Fixture();
        for (boolean retro : new boolean[]{false, true}) {
            final RangeDopplerGeocodingOp.TileData td = f.complex;
            td.applyRetroCalibration = retro;
            final RangeDopplerGeocodingOp.ResamplingRaster raster = td.imgResamplingRaster;
            final int[] x = new int[2], y = new int[2];
            final double[][] samples = new double[2][2];
            final int calls = 5_000_000;
            for (int round = 0; round < 4; round++) {
                final long a0 = mx.getThreadAllocatedBytes(Thread.currentThread().getId());
                final long t0 = System.nanoTime();
                double sink = 0;
                for (int n = 0; n < calls; n++) {
                    x[0] = X0 + (n % 6);
                    x[1] = x[0] + 1;
                    y[0] = Y0 + (n % (H - 1));
                    y[1] = y[0] + 1;
                    raster.setRangeAzimuthIndices(x[0] + 0.3, y[0] + 0.3);
                    raster.getSamples(x, y, samples);
                    sink += samples[0][0];
                }
                final long t1 = System.nanoTime();
                final long a1 = mx.getThreadAllocatedBytes(Thread.currentThread().getId());
                System.out.printf("getSamples retro=%s: %.1f ns/call, %.1f bytes/call (sink %s)%n", retro,
                        (t1 - t0) / (double) calls, (a1 - a0) / (double) calls, sink != 0);
            }
        }
    }

    /** Tiles hold the stored numbers: a band's scale factor and offset must be applied to them (ICEYE Open Data). */
    @Test
    @STTM("SNAP-4412")
    public void scaledBandsAreReadInPhysicalValues() throws Exception {
        final Fixture f = new Fixture();
        final int[] x = {X0 + 3, X0 + 4}, y = {Y0 + 5, Y0 + 6};
        for (RangeDopplerGeocodingOp.TileData plain : new RangeDopplerGeocodingOp.TileData[]{f.amplitude, f.complex}) {
            for (Band band : plain.srcBands) {
                band.setScalingFactor(0.01);
                band.setScalingOffset(2);
            }
            final RangeDopplerGeocodingOp.TileData scaled = new RangeDopplerGeocodingOp.TileData(plain.targetTile,
                    plain.srcBands, false, false, "Sigma0_VV", plain.bandUnit,
                    AbstractMetadata.getAbstractedMetadata(plain.srcBands[0].getProduct()), f.calibrator,
                    Resampling.BILINEAR_INTERPOLATION, plain == f.amplitude ? f.ampTile : f.tileI,
                    plain == f.amplitude ? null : f.tileQ);
            final Tile a = plain == f.amplitude ? f.ampTile : f.tileI, b = plain == f.amplitude ? null : f.tileQ;
            scaled.imgResamplingRaster.setSourceTiles(a, b);
            scaled.imgResamplingRaster.setRangeAzimuthIndices(x[0], y[0]);
            final double[][] samples = new double[2][2];
            scaled.imgResamplingRaster.getSamples(x, y, samples);
            for (int i = 0; i < 2; i++) {
                for (int j = 0; j < 2; j++) {
                    final double v = a.getSampleDouble(x[j], y[i]), q = b == null ? 0 : b.getSampleDouble(x[j], y[i]);
                    if (Double.isNaN(v) || v == NO_DATA || Double.isNaN(q) || b != null && q == NO_DATA) {
                        continue;
                    }
                    final double vs = 0.01 * v + 2, qs = 0.01 * q + 2;
                    assertEquals(b == null ? vs : vs * vs + qs * qs, samples[i][j], 1e-9);
                }
            }
        }
    }

    /** With no-data 0, i = 0 or q = 0 is an ordinary pixel of an integer SLC; only both 0 is no data. */
    @Test
    @STTM("SNAP-4412")
    public void aZeroInOneOfIAndQIsValid() throws Exception {
        final Product product = new Product("p", "t", 2, 2);
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        final float[][] values = {{0, 3, 0, 2}, {4, 0, 0, Float.NaN}};
        final Band[] bands = new Band[2];
        final Tile[] tiles = new Tile[2];
        for (int b = 0; b < 2; b++) {
            bands[b] = product.addBand(b == 0 ? "i_VV" : "q_VV", ProductData.TYPE_FLOAT32);
            bands[b].setUnit(b == 0 ? Unit.REAL : Unit.IMAGINARY);
            final WritableRaster r = Raster.createWritableRaster(
                    new BandedSampleModel(DataBuffer.TYPE_FLOAT, 2, 2, 1), new Point(0, 0));
            r.setSamples(0, 0, 2, 2, 0, values[b]);
            tiles[b] = new TileImpl(bands[b], r);
        }
        for (double noData : new double[]{0, 4}) {
            bands[0].setNoDataValue(noData);
            final RangeDopplerGeocodingOp.TileData td = new RangeDopplerGeocodingOp.TileData(tiles[0], bands, false, false,
                    "Sigma0_VV", Unit.UnitType.REAL, absRoot, new FakeCalibrator(), Resampling.NEAREST_NEIGHBOUR,
                    tiles[0], tiles[1]);
            td.imgResamplingRaster.setSourceTiles(tiles[0], tiles[1]);
            final double[][] samples = new double[2][2];
            assertFalse(td.imgResamplingRaster.getSamples(new int[]{0, 1}, new int[]{0, 1}, samples));
            assertArrayEquals(new double[]{noData == 0 ? 16 : noData, 9}, samples[0], 0);
            assertArrayEquals(new double[]{0, noData}, samples[1], 0); // both 0; NaN
        }
    }
}
