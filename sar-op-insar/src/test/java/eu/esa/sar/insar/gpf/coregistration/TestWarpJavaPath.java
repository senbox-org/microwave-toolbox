/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.insar.gpf.coregistration;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GcpDescriptor;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Placemark;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.ProductNodeGroup;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.StackUtils;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.jlinda.core.coregistration.PolynomialModel;
import org.jlinda.core.coregistration.SimpleLUT;
import org.junit.After;
import org.junit.Test;

import javax.media.jai.JAI;
import javax.media.jai.RasterFactory;
import javax.media.jai.TiledImage;
import javax.media.jai.WarpAffine;
import javax.media.jai.WarpCubic;
import javax.media.jai.WarpQuadratic;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.image.DataBuffer;
import java.awt.image.SampleModel;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * WarpOp's plain-Java path for the look-up-table interpolations: output bit-identical to the JAI path
 * ({@code -Dsar.warp.useJai=true}), and only for the bands and source types it covers.
 */
public class TestWarpJavaPath {

    static {
        TestUtils.initTestEnvironment();
    }

    private static final int W = 384;
    private static final int H = 320;
    private static final String REF_I = "i_VV_ref_01Jan2020";
    private static final String REF_Q = "q_VV_ref_01Jan2020";
    private static final String SEC_I = "i_VV_sec1_13Jan2020";
    private static final String SEC_Q = "q_VV_sec1_13Jan2020";
    private static final String DEMOD = "DemodPhase" + StackUtils.getBandSuffix(SEC_I);

    @After
    public void tearDown() {
        System.clearProperty(WarpOp.USE_JAI_PROPERTY);
        GCPManager.instance().removeAllGcpGroups();
        JAI.getDefaultInstance().getTileCache().flush();
    }

    private static Band addBand(Product p, String name, String unit, long seed, int type) {
        final Random r = new Random(seed);
        final ProductData data = ProductData.createInstance(type, W * H);
        final double sigma = type == ProductData.TYPE_INT8 ? 60.0 : 300.0;
        for (int i = 0; i < W * H; i++) {
            final double v = r.nextGaussian() * sigma;
            if (type == ProductData.TYPE_INT8) {
                data.setElemIntAt(i, (int) Math.max(-128, Math.min(127, Math.round(v))));
            } else if (type == ProductData.TYPE_INT16) {
                data.setElemIntAt(i, (int) Math.round(v));
            } else if (type == ProductData.TYPE_UINT8) {
                // the full range, so half the samples have the top bit set
                data.setElemIntAt(i, r.nextInt(256));
            } else if (type == ProductData.TYPE_UINT16) {
                data.setElemIntAt(i, r.nextInt(65536));
            } else if (type == ProductData.TYPE_INT32) {
                data.setElemIntAt(i, (int) Math.round(v * 1.0e4));
            } else {
                data.setElemDoubleAt(i, v);
            }
        }
        final Band b = new Band(name, type, W, H);
        b.setUnit(unit);
        b.setRasterData(data);
        p.addBand(b);
        return b;
    }

    /**
     * A reference + one secondary i/q stack with 25 GCPs (a sub-pixel shift, a small scale and, for higher
     * orders, a mild quadratic term); 128-px tiles.
     */
    private static Product stack(int secondaryType, boolean withDemod) {
        final Product p = new Product("stack", "SLC", W, H);
        p.setPreferredTileSize(new Dimension(128, 128));
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        absRoot.setAttributeInt(AbstractMetadata.coregistered_stack, 1);
        absRoot.setAttributeString("processed_slave", SEC_I);
        final Band refI = addBand(p, REF_I, Unit.REAL, 1, ProductData.TYPE_FLOAT32);
        addBand(p, REF_Q, Unit.IMAGINARY, 2, ProductData.TYPE_FLOAT32);
        final Band secI = addBand(p, SEC_I, Unit.REAL, 3, secondaryType);
        addBand(p, SEC_Q, Unit.IMAGINARY, 4, secondaryType);
        if (withDemod) {
            addBand(p, DEMOD, Unit.RADIANS, 5, ProductData.TYPE_FLOAT32);
        }
        final ProductNodeGroup<Placemark> refGcps = GCPManager.instance().getGcpGroup(refI);
        final ProductNodeGroup<Placemark> secGcps = GCPManager.instance().getGcpGroup(secI);
        int k = 0;
        for (int i = 0; i < 5; i++) {
            for (int j = 0; j < 5; j++) {
                final double x = 20 + j * (W - 40) / 4.0;
                final double y = 20 + i * (H - 40) / 4.0;
                final String name = "gcp_" + k++;
                refGcps.add(Placemark.createPointPlacemark(GcpDescriptor.getInstance(), name, name, "",
                        new PixelPos(x, y), null, null));
                final double sx = x * 1.001 + 1.37 + 1.0e-5 * x * y;
                final double sy = y - 0.81 + 0.8e-5 * x * x;
                secGcps.add(Placemark.createPointPlacemark(GcpDescriptor.getInstance(), name, name, "",
                        new PixelPos(sx, sy), null, null));
            }
        }
        return p;
    }

    private static Product stack() {
        return stack(ProductData.TYPE_FLOAT32, false);
    }

    /** Gives the secondary bands source images on a 96-px tile grid, so JAI tile seams cross target tiles. */
    private static Product retileSecondary(Product p) {
        for (String name : new String[]{SEC_I, SEC_Q}) {
            final Band band = p.getBand(name);
            final float[] data = (float[]) band.getData().getElems();
            final SampleModel sm = RasterFactory.createBandedSampleModel(DataBuffer.TYPE_FLOAT, 96, 96, 1);
            final TiledImage image = new TiledImage(0, 0, W, H, 0, 0, sm, TiledImage.createColorModel(sm));
            image.setData(RasterFactory.createBandedRaster(DataBuffer.TYPE_FLOAT, W, H, 1, null));
            for (int y = 0; y < H; y++) {
                for (int x = 0; x < W; x++) {
                    image.setSample(x, y, 0, data[y * W + x]);
                }
            }
            band.setSourceImage(image);
        }
        return p;
    }

    private static final class Run {
        final float[] i;
        final float[] q;
        final long javaTiles;
        final Class<?> warpClass;

        Run(float[] i, float[] q, long javaTiles, Class<?> warpClass) {
            this.i = i;
            this.q = q;
            this.javaTiles = javaTiles;
            this.warpClass = warpClass;
        }
    }

    private static Run run(Product source, String interpolation, int order, boolean useJai, String... bands) {
        if (useJai) {
            System.setProperty(WarpOp.USE_JAI_PROPERTY, "true");
        } else {
            System.clearProperty(WarpOp.USE_JAI_PROPERTY);
        }
        final WarpOp op = (WarpOp) new WarpOp.Spi().createOperator();
        op.setSourceProduct(source);
        op.setParameter("interpolationMethod", interpolation);
        op.setParameter("warpPolynomialOrder", order);
        op.setParameter("rmsThreshold", 0.05f);
        try {
            final Product target = op.getTargetProduct();
            final String bandI = bands.length > 0 ? bands[0] : SEC_I;
            final float[] i = samples(target, bandI);
            final float[] q = bands.length > 0 ? null : samples(target, SEC_Q);
            return new Run(i, q, op.javaWarpTiles(), warpClass(op, source.getBand(SEC_I)));
        } finally {
            op.dispose();
            GCPManager.instance().removeAllGcpGroups();
            JAI.getDefaultInstance().getTileCache().flush();
        }
    }

    /** The class of the JAI warp fitted for a secondary band (read from the operator's private model map). */
    private static Class<?> warpClass(WarpOp op, Band band) {
        try {
            final Field f = WarpOp.class.getDeclaredField("warpDataMap");
            f.setAccessible(true);
            final PolynomialModel model = ((Map<?, PolynomialModel>) f.get(op)).get(band);
            return model == null || model.getJAIWarp() == null ? null : model.getJAIWarp().getClass();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static float[] samples(Product target, String band) {
        return target.getBand(band).getSourceImage().getData(new Rectangle(W, H))
                .getSamples(0, 0, W, H, 0, (float[]) null);
    }

    private static void assertBitIdentical(String label, float[] expected, float[] actual) {
        assertEquals(label + ": length", expected.length, actual.length);
        int valid = 0;
        for (int i = 0; i < expected.length; i++) {
            if (Float.floatToIntBits(expected[i]) != Float.floatToIntBits(actual[i])) {
                fail(label + ": pixel " + (i % W) + "," + (i / W) + " JAI " + expected[i] + " Java " + actual[i]);
            }
            if (expected[i] != 0f) {
                valid++;
            }
        }
        assertTrue(label + ": most pixels should be valid (" + valid + ")", valid > expected.length / 2);
    }

    private static void assertSamePair(String label, Run jai, Run java) {
        assertEquals(label + ": the JAI run must not use the Java path", 0, jai.javaTiles);
        assertTrue(label + ": the Java path should compute the tiles", java.javaTiles > 0);
        assertBitIdentical(label + " i", jai.i, java.i);
        assertBitIdentical(label + " q", jai.q, java.q);
    }

    @Test
    @STTM("SNAP-4403")
    public void javaPathMatchesJaiForEveryLut() {
        for (String method : new String[]{SimpleLUT.CC4P, SimpleLUT.CC6P, SimpleLUT.TS6P, SimpleLUT.TS8P,
                                          SimpleLUT.TS16P}) {
            final Run jai = run(stack(), method, 1, true);
            final Run java = run(stack(), method, 1, false);
            assertSamePair(method, jai, java);
            assertEquals(method + ": 3x3 tiles for each of i and q", 18, java.javaTiles);
        }
    }

    @Test
    @STTM("SNAP-4403")
    public void javaPathMatchesJaiForWarpOrders1To3() {
        final Class<?>[] expected = {WarpAffine.class, WarpQuadratic.class, WarpCubic.class};
        for (int order = 1; order <= 3; order++) {
            final Run java = run(stack(), SimpleLUT.CC6P, order, false);
            assertEquals("order " + order + " warp", expected[order - 1], java.warpClass);
            assertSamePair("order " + order, run(stack(), SimpleLUT.CC6P, order, true), java);
        }
    }

    @Test
    @STTM("SNAP-4403")
    public void javaPathMatchesJaiAcrossSourceTileSeams() {
        for (int order = 1; order <= 2; order++) {
            assertSamePair("96-px source tiles, order " + order,
                           run(retileSecondary(stack()), SimpleLUT.CC6P, order, true),
                           run(retileSecondary(stack()), SimpleLUT.CC6P, order, false));
        }
    }

    @Test
    @STTM("SNAP-4403")
    public void int16SourceMatchesJai() {
        assertSamePair("int16", run(stack(ProductData.TYPE_INT16, false), SimpleLUT.CC6P, 1, true),
                       run(stack(ProductData.TYPE_INT16, false), SimpleLUT.CC6P, 1, false));
    }

    @Test
    @STTM("SNAP-4403")
    public void unsignedAndInt32SourcesMatchJai() {
        // UINT8 and UINT16 above the signed range (e.g. S1 GRD amplitude) must stay unsigned, as JAI reads them
        for (int type : new int[]{ProductData.TYPE_UINT8, ProductData.TYPE_UINT16, ProductData.TYPE_INT32}) {
            final String label = ProductData.getTypeString(type);
            assertSamePair(label, run(stack(type, false), SimpleLUT.CC6P, 1, true),
                           run(stack(type, false), SimpleLUT.CC6P, 1, false));
        }
    }

    @Test
    @STTM("SNAP-4403")
    public void typesJaiCastsDifferentlyStayOnJai() {
        // JAI reads int8 bytes as unsigned and has no float32 path for float64: those stay on JAI
        for (int type : new int[]{ProductData.TYPE_INT8, ProductData.TYPE_FLOAT64}) {
            final Run jai = run(stack(type, false), SimpleLUT.CC6P, 1, true);
            final Run java = run(stack(type, false), SimpleLUT.CC6P, 1, false);
            final String label = ProductData.getTypeString(type);
            assertEquals(label + " must stay on JAI", 0, java.javaTiles);
            assertBitIdentical(label + " i", jai.i, java.i);
        }
    }

    @Test
    @STTM("SNAP-4403")
    public void demodPhaseBandStaysOnJai() {
        final Run jai = run(stack(ProductData.TYPE_FLOAT32, true), SimpleLUT.CC6P, 1, true, DEMOD);
        final Run java = run(stack(ProductData.TYPE_FLOAT32, true), SimpleLUT.CC6P, 1, false, DEMOD);
        assertEquals("the demodulation band is interpolated bilinearly by JAI", 0, java.javaTiles);
        assertBitIdentical(DEMOD, jai.i, java.i);
    }

    @Test
    @STTM("SNAP-4403")
    public void bilinearStaysOnJai() {
        assertEquals(0, run(stack(), WarpOp.BILINEAR, 1, false).javaTiles);
    }

    @Test
    @STTM("SNAP-4403")
    public void disposeIsIdempotent() {
        final WarpOp op = (WarpOp) new WarpOp.Spi().createOperator();
        op.setSourceProduct(stack());
        op.setParameter("interpolationMethod", SimpleLUT.CC6P);
        samples(op.getTargetProduct(), SEC_I);
        op.dispose();
        op.dispose();
    }
}
