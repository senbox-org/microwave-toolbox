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
package eu.esa.sar.sar.gpf.reformat;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataio.AbstractProductReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.VirtualBand;
import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.function.IntBinaryOperator;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TestFadedEdges {

    private static final double NO_NOISE_LEVEL = Double.NaN;

    /** Power rising as (d / ramp)^2 from the edge, flat 1 beyond the ramp, on top of a noise floor. */
    private static double[] ramp(int n, int ramp, double floor) {
        final double[] p = new double[n];
        for (int d = 0; d < n; d++) {
            final double a = Math.min(1.0, d / (double) ramp);
            p[d] = Math.max(floor, a * a);
        }
        return p;
    }

    /** First distance where (d / ramp)^2 reaches the level thresholdDb below 1. */
    private static int exact(int ramp, double thresholdDb) {
        return (int) Math.ceil(ramp * Math.sqrt(Math.pow(10, -thresholdDb / 10)));
    }

    private static double db(double db) {
        return Math.pow(10, db / 10);
    }

    @Test
    @STTM("SNAP-4345")
    public void trimEndsWhereTheRampReachesTheThreshold() {
        for (double thr : new double[]{0.25, 0.5, 1, 3}) {
            assertEquals("threshold " + thr, exact(400, thr), FadedEdges.trimDistance(ramp(2048, 400, 1e-3), thr), 3);
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void flatProfileIsNotTrimmed() {
        final double[] p = new double[2048];
        Arrays.fill(p, 2.5);
        assertEquals(0, FadedEdges.trimDistance(p, 0.5));
    }

    @Test
    @STTM("SNAP-4345")
    public void darkFeatureInsideTheImageDoesNotExtendTheTrim() {
        final double[] p = ramp(2048, 300, 1e-3);
        for (int d = 700; d < 900; d++) {
            p[d] = 0.1;
        }
        assertEquals(exact(300, 0.5), FadedEdges.trimDistance(p, 0.5), 3);
    }

    @Test
    @STTM("SNAP-4345")
    public void interiorLevelIgnoresBrightFeatures() {
        final double[] p = ramp(2048, 300, 1e-3);
        for (int d = 1100; d < 1300; d++) {
            p[d] = 100;   // a bright target in the reference zone must not raise the level the ramp has to reach
        }
        assertEquals(exact(300, 0.5), FadedEdges.trimDistance(p, 0.5), 3);
    }

    @Test
    @STTM("SNAP-4345")
    public void neverTrimsIntoTheCentreZone() {
        // a profile runs from the edge to the image centre; the centre zone (its last 30%) is never trimmed
        final int t = FadedEdges.trimDistance(ramp(2048, 5000, 1e-3), 0.5);
        assertTrue("trim " + t, t <= (int) (0.7 * 2048));
    }

    @Test
    @STTM("SNAP-4345")
    public void deadZoneOfZeroFillIsTrimmedHoweverWide() {
        // Umbra Kaseya Center: only the middle ~64% of the SICD columns hold data, the rest is fill ~50 dB down
        final double[] p = new double[2048];
        for (int d = 0; d < p.length; d++) {
            p[d] = d < 700 ? 1e-5 : 1;
        }
        assertEquals(700, FadedEdges.trimDistance(p, 0.5), 6);
        assertEquals("fill below the noise floor", 700, FadedEdges.trimDistance(p, 0.5, FadedEdges.deadLevel(db(-30))), 6);
    }

    @Test
    @STTM("SNAP-4345")
    public void broadGradientAcrossTheSceneIsNotTrimmed() {
        // Umbra Santa Barbara: a steep roll-off at the edge, then a gentle 5 dB slope to the centre (illumination or
        // scene content, not the edge fade): only the roll-off goes
        final double[] p = ramp(2048, 200, 1e-3);
        for (int d = 0; d < p.length; d++) {
            p[d] *= Math.pow(10, -0.5 * (1 - d / 2047.0));
        }
        final int t = FadedEdges.trimDistance(p, 0.5);
        assertTrue("trim " + t, t >= 150 && t <= 260);
    }

    /**
     * A coast: the image fades into calm water 12-20 dB below the land, and the land starts well inside. The water
     * is scene content, as bright as the noise floor or brighter (measured power is signal plus noise), so only the
     * fade is trimmed, not the water up to the coast.
     */
    @Test
    @STTM("SNAP-4345")
    public void darkWaterAlongAnEdgeIsNotTrimmed() {
        for (double waterDb : new double[]{-12, -15, -20}) {
            for (int coast : new int[]{300, 500}) {
                final double[] p = new double[1024];
                for (int d = 0; d < p.length; d++) {
                    final double fade = Math.min(1, d / 60.0);
                    p[d] = Math.max(1e-6, fade * fade * (d < coast ? db(waterDb) : 1));
                }
                final String what = "water " + waterDb + " dB, coast at " + coast;
                // the median over speckle of water at the noise floor is 1.6 dB below its mean
                final double noise = db(waterDb + 1.6);
                assertTrue(what + ", noise floor known", FadedEdges.trimDistance(p, 1, FadedEdges.deadLevel(noise)) < 80);
                assertTrue(what + ", no noise level", FadedEdges.trimDistance(p, 1) < 80);
            }
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void trimsOfAComplexImageFadedAtEachEdge() {
        final int w = 3000, h = 4000;
        final Product p = new Product("p", "t", w, h);
        // amplitude fades over 200 / 300 px in x and 400 / 500 px in y; power is the square of the product
        final String fade = "min(1, X / 200) * min(1, (" + w + " - X) / 300) * min(1, Y / 400) * min(1, (" + h + " - Y) / 500)";
        final Band i = new VirtualBand("i", ProductData.TYPE_FLOAT32, w, h, "0.6 * " + fade);
        final Band q = new VirtualBand("q", ProductData.TYPE_FLOAT32, w, h, "-0.8 * " + fade);
        p.addBand(i);
        p.addBand(q);
        final int[] t = FadedEdges.trims(i, q, ValidRegion.whole(w, h), 0.5, NO_NOISE_LEVEL);
        final int[] expected = {exact(200, 0.5), exact(300, 0.5), exact(400, 0.5), exact(500, 0.5)};
        for (int k = 0; k < 4; k++) {
            assertEquals("trim " + k + " " + Arrays.toString(t), expected[k], t[k], 3);
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void unfadedImageIsNotTrimmed() {
        final Product p = new Product("p", "t", 1500, 1200);
        final Band i = new VirtualBand("i", ProductData.TYPE_FLOAT32, 1500, 1200, "3");
        final Band q = new VirtualBand("q", ProductData.TYPE_FLOAT32, 1500, 1200, "4");
        p.addBand(i);
        p.addBand(q);
        assertArrayEquals(new int[4], FadedEdges.trims(i, q, ValidRegion.whole(1500, 1200), 0.5, NO_NOISE_LEVEL));
    }

    /** Parallelogram with its left and right sides sheared by 0.3 px per row, like Umbra 2023 ValidData. */
    static double[][] shearedPolygon(int w, int h) {
        return new double[][]{{300, 100}, {w - 101, 100}, {w - 101 + 0.3 * (h - 201), h - 101}, {300 + 0.3 * (h - 201), h - 101}};
    }

    /**
     * The fade follows the ValidData boundary, not the image edge: it is profiled from the polygon, lane by lane,
     * however the boundary is sheared, and the polygon's outside (zero fill) is not part of it.
     */
    @Test
    @STTM("SNAP-4345")
    public void fadeIsMeasuredFromAShearedValidDataBoundary() {
        final int w = 4000, h = 3000;
        final Product p = new Product("p", "t", w, h);
        // band maths X, Y are pixel centres: pixel indices are X - 0.5, Y - 0.5
        final String left = "((X - 0.5) - (300 + 0.3 * ((Y - 0.5) - 100)))";
        final String inside = left + " >= 0 && (X - 0.5) <= " + (w - 101) + " + 0.3 * ((Y - 0.5) - 100) + 1e-6"
                + " && (Y - 0.5) >= 100 && (Y - 0.5) <= " + (h - 101);
        final Band i = new VirtualBand("i", ProductData.TYPE_FLOAT32, w, h, inside + " ? min(1, " + left + " / 250) : 0");
        final Band q = new VirtualBand("q", ProductData.TYPE_FLOAT32, w, h, "0");
        p.addBand(i);
        p.addBand(q);
        final ValidRegion region = ValidRegion.polygon(shearedPolygon(w, h), w, h);
        final int[] t = FadedEdges.trims(i, q, region, 0.5, NO_NOISE_LEVEL);
        assertEquals("left (faded) " + Arrays.toString(t), exact(250, 0.5), t[0], 4);
        for (int k = 1; k < 4; k++) {
            assertEquals("edge " + k + " (not faded) " + Arrays.toString(t), 0, t[k], 2);
        }
    }

    /** Product with i and q bands read by a reader that serves value(x, y), counts reads and can fail thin ones. */
    private static final class FunctionReader extends AbstractProductReader {
        final IntBinaryOperator value;
        final boolean failColumnReads;
        int reads, failures;

        FunctionReader(IntBinaryOperator value, boolean failColumnReads) {
            super(null);
            this.value = value;
            this.failColumnReads = failColumnReads;
        }

        @Override
        protected Product readProductNodesImpl() {
            throw new UnsupportedOperationException();
        }

        @Override
        protected synchronized void readBandRasterDataImpl(int sx, int sy, int sw, int sh, int step, int step2, Band b,
                                                           int x0, int y0, int w, int h, ProductData buf,
                                                           ProgressMonitor pm) throws IOException {
            if (failColumnReads && w == 1) {
                failures++;
                throw new IOException("column reads fail");
            }
            reads++;
            final boolean isI = b.getName().equals("i");
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    buf.setElemFloatAt(y * w + x, isI ? value.applyAsInt(x0 + x, y0 + y) / 1000f : 0f);
                }
            }
        }
    }

    private static Band[] readerBands(FunctionReader reader, int w, int h) {
        final Product p = new Product("p", "t", w, h);
        p.setProductReader(reader);
        return new Band[]{p.addBand("i", ProductData.TYPE_FLOAT32), p.addBand("q", ProductData.TYPE_FLOAT32)};
    }

    /** Amplitude (x 1000) fading over 200 px at the left edge only. */
    private static int leftFade(int x, int y) {
        return (int) (1000 * Math.min(1, x / 200.0));
    }

    @Test
    @STTM("SNAP-4345")
    public void fileBackedBandsAreReadThroughTheirReader() {
        final FunctionReader reader = new FunctionReader(TestFadedEdges::leftFade, false);
        final Band[] b = readerBands(reader, 3000, 2000);
        final int[] t = FadedEdges.trims(b[0], b[1], ValidRegion.whole(3000, 2000), 0.5, NO_NOISE_LEVEL);
        assertEquals(Arrays.toString(t), exact(200, 0.5), t[0], 3);
        assertTrue("reads through the reader: " + reader.reads, reader.reads > 0);
    }

    @Test
    @STTM("SNAP-4345")
    public void failedReaderReadsFallBackToTheImage() {
        final FunctionReader reader = new FunctionReader(TestFadedEdges::leftFade, true);
        final Band[] b = readerBands(reader, 3000, 2000);
        final int[] t = FadedEdges.trims(b[0], b[1], ValidRegion.whole(3000, 2000), 0.5, NO_NOISE_LEVEL);
        assertEquals(Arrays.toString(t), exact(200, 0.5), t[0], 3);
        assertTrue("the direct read was tried", reader.failures > 0);
        assertTrue("and not retried for every sample: " + reader.failures, reader.failures <= 2);
    }
}
