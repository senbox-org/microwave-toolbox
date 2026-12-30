/*
 * Copyright (C) 2026 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.fex.gpf.fire;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.fex.gpf.NullParameter;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit/integration tests for {@link BurnedAreaMappingOp}, covering test-plan
 * items 4-5 of {@code docs/Burned-Area-Mapping-Op-Spec.md} §7 (item 6, the
 * real fire-event comparison, needs external data and is not run here).
 */
public class TestBurnedAreaMappingOp {

    private static final double BACKGROUND_LINEAR = 0.01;

    @Test
    public void testSpiCreatesOperator() {
        final BurnedAreaMappingOp op = (BurnedAreaMappingOp) new BurnedAreaMappingOp.Spi().createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = BurnedAreaMappingOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Burned-Area-Mapping", md.alias());
    }

    @Test
    public void testRequiresPreCrossPolBand() {
        final Product srcProduct = TestUtils.createProduct("GRD", 2, 2);
        addIntensityBand(srcProduct, "post_vh", 2, 2, constant(4, (float) BACKGROUND_LINEAR));

        final BurnedAreaMappingOp op = new BurnedAreaMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("postCrossPolBandNames", new String[]{"post_vh"});

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException with no Pre-Fire Cross-Pol Band");
        } catch (OperatorException e) {
            // expected
        }
    }

    @Test
    public void testManualModeRequiresBothThresholds() {
        final Product srcProduct = TestUtils.createProduct("GRD", 2, 2);
        addIntensityBand(srcProduct, "pre_vh", 2, 2, constant(4, (float) BACKGROUND_LINEAR));
        addIntensityBand(srcProduct, "post_vh", 2, 2, constant(4, (float) BACKGROUND_LINEAR));

        final BurnedAreaMappingOp op = new BurnedAreaMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("preCrossPolBandNames", new String[]{"pre_vh"});
        op.setParameter("postCrossPolBandNames", new String[]{"post_vh"});
        op.setParameter("thresholdMode", "manual");
        // seedThreshold/growThreshold deliberately left null

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException: manual mode requires both thresholds");
        } catch (OperatorException e) {
            // expected
        }
    }

    @Test
    public void testZeroVarianceBackgroundRejectedCleanly() {
        // A perfectly uniform scene has zero background variance, so autoKSigma's
        // seedThreshold/growThreshold would collapse to the same value - must be rejected with a
        // clear message, not leak HysteresisRegionGrower's generic IllegalArgumentException.
        final Product srcProduct = TestUtils.createProduct("GRD", 2, 2);
        addIntensityBand(srcProduct, "pre_vh", 2, 2, constant(4, (float) BACKGROUND_LINEAR));
        addIntensityBand(srcProduct, "post_vh", 2, 2, constant(4, (float) BACKGROUND_LINEAR));

        final BurnedAreaMappingOp op = new BurnedAreaMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("preCrossPolBandNames", new String[]{"pre_vh"});
        op.setParameter("postCrossPolBandNames", new String[]{"post_vh"});

        try {
            // The zero-variance check lives in doExecute(), not initialize() - doExecute only runs
            // lazily on the first tile read or an explicit execute() call, never from
            // getTargetProduct() alone, so this must call execute() directly to trigger it.
            op.execute(ProgressMonitor.NULL);
            fail("Expected an OperatorException for a zero-variance background");
        } catch (OperatorException e) {
            // expected
        }
    }

    @Test
    public void testRejectsNonPositiveKSigmaGrow() {
        final Product srcProduct = TestUtils.createProduct("GRD", 2, 2);
        addIntensityBand(srcProduct, "pre_vh", 2, 2, constant(4, (float) BACKGROUND_LINEAR));
        addIntensityBand(srcProduct, "post_vh", 2, 2, constant(4, (float) BACKGROUND_LINEAR));

        final BurnedAreaMappingOp op = new BurnedAreaMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("preCrossPolBandNames", new String[]{"pre_vh"});
        op.setParameter("postCrossPolBandNames", new String[]{"post_vh"});
        op.setParameter("kSigmaGrow", 0.0);

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException for a non-positive k-Sigma Grow");
        } catch (OperatorException e) {
            // expected
        }
    }

    /**
     * Guards the fix for a found-by-review gap: with the default Burn Index (RBD, linear-intensity
     * scale) and the OLD fixed Confidence Norm default of 3.0 (a LogRBR/dB-scale number), the
     * unambiguously-burned pixel in {@link #testSyntheticSceneAutoKSigma}'s own fixture reported a
     * confidence of roughly 0.0017 - effectively meaningless. Confidence Norm now auto-derives from
     * (Seed Threshold - Grow Threshold), which is always on the active burn index's own scale.
     */
    @Test
    public void testConfidenceAutoScalesToActiveThresholdGap() throws Exception {
        final int w = 8, h = 8;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        final float[] pre = constant(w * h, (float) BACKGROUND_LINEAR);
        final float[] post = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                final int idx = y * w + x;
                final boolean isBurned = (x == 2 || x == 3) && (y == 2 || y == 3);
                post[idx] = isBurned ? 0.001f : (((x + y) % 2 == 0) ? 0.0098f : 0.0102f);
            }
        }
        addIntensityBand(srcProduct, "pre_vh", w, h, pre);
        addIntensityBand(srcProduct, "post_vh", w, h, post);

        final BurnedAreaMappingOp op = new BurnedAreaMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("preCrossPolBandNames", new String[]{"pre_vh"});
        op.setParameter("postCrossPolBandNames", new String[]{"post_vh"});

        final Product target = op.getTargetProduct();
        final Band confidenceBand = target.getBand(BurnedAreaMappingOp.CONFIDENCE_BAND_NAME);
        assertNotNull(confidenceBand);

        final float[] value = new float[1];
        confidenceBand.readPixels(2, 2, 1, 1, value, ProgressMonitor.NULL);
        assertTrue("the clearly-burned pixel must report a meaningfully high confidence with the "
                        + "auto-scaled norm, not the ~0.0017 the old fixed dB-scale default produced - was "
                        + value[0],
                value[0] > 0.5);
    }

    /**
     * An 8x8 scene: a checkerboard-speckled unburned background (+-0.0002 linear intensity
     * change, giving autoKSigma a realistic non-zero background variance to estimate from -
     * exactly per the spec's own test-plan item 5 rationale) and a 2x2 burned patch with a much
     * larger backscatter drop (pre=0.01, post=0.001).
     */
    @Test
    public void testSyntheticSceneAutoKSigma() throws Exception {
        final int w = 8, h = 8;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        final float[] pre = constant(w * h, (float) BACKGROUND_LINEAR);
        final float[] post = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                final int idx = y * w + x;
                final boolean isBurned = (x == 2 || x == 3) && (y == 2 || y == 3);
                if (isBurned) {
                    post[idx] = 0.001f;
                } else {
                    // Checkerboard speckle: +-0.0002 around the 0.01 background.
                    post[idx] = ((x + y) % 2 == 0) ? 0.0098f : 0.0102f;
                }
            }
        }

        addIntensityBand(srcProduct, "pre_vh", w, h, pre);
        addIntensityBand(srcProduct, "post_vh", w, h, post);

        final BurnedAreaMappingOp op = new BurnedAreaMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("preCrossPolBandNames", new String[]{"pre_vh"});
        op.setParameter("postCrossPolBandNames", new String[]{"post_vh"});

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(BurnedAreaMappingOp.CLASS_BAND_NAME);
        assertNotNull(classBand);

        assertEquals("the burned patch must classify burned",
                BurnedAreaMappingOp.CLASS_BURNED, readIntPixel(classBand, 2, 2));
        assertEquals("unburned checkerboard background must classify not-burned",
                BurnedAreaMappingOp.CLASS_NOT_BURNED, readIntPixel(classBand, 0, 0));
        assertEquals("unburned checkerboard background (other parity) must classify not-burned",
                BurnedAreaMappingOp.CLASS_NOT_BURNED, readIntPixel(classBand, 1, 0));
    }

    /**
     * A hotspot-flagged pixel whose own RBD value sits between growThreshold and seedThreshold
     * (too weak to self-seed) must still be classified burned - forced to seed by the hotspot
     * mask. An identical, isolated (non-adjacent) pixel at the same RBD value WITHOUT a hotspot
     * flag must NOT be classified burned, since it can neither self-seed nor be grown into from
     * any neighbour.
     */
    @Test
    public void testHotspotForcesSeedingBelowSelfSeedThreshold() throws Exception {
        final int w = 5, h = 1;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        final double subSeedPost = BACKGROUND_LINEAR - 0.003; // RBD = 0.003, between grow(0.002) and seed(0.005)
        final float[] pre = constant(w * h, (float) BACKGROUND_LINEAR);
        final float[] post = constant(w * h, (float) BACKGROUND_LINEAR);
        post[1] = (float) subSeedPost; // hotspot pixel
        post[3] = (float) subSeedPost; // isolated non-hotspot pixel, same RBD value

        final float[] hotspot = new float[w * h];
        hotspot[1] = 1.0f;

        addIntensityBand(srcProduct, "pre_vh", w, h, pre);
        addIntensityBand(srcProduct, "post_vh", w, h, post);
        addFloatBand(srcProduct, "hotspot", Unit.INDEX, w, h, hotspot);

        final BurnedAreaMappingOp op = new BurnedAreaMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("preCrossPolBandNames", new String[]{"pre_vh"});
        op.setParameter("postCrossPolBandNames", new String[]{"post_vh"});
        op.setParameter("hotspotMaskBandName", "hotspot");
        op.setParameter("thresholdMode", "manual");
        op.setParameter("seedThreshold", 0.005);
        op.setParameter("growThreshold", 0.002);

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(BurnedAreaMappingOp.CLASS_BAND_NAME);

        assertEquals("a hotspot-flagged pixel below its own seed threshold must still be forced to seed",
                BurnedAreaMappingOp.CLASS_BURNED, readIntPixel(classBand, 1, 0));
        assertEquals("an identical, isolated, non-hotspot pixel must NOT self-seed or be grown into",
                BurnedAreaMappingOp.CLASS_NOT_BURNED, readIntPixel(classBand, 3, 0));
    }

    @Test
    public void testNoDataWhenCrossPolInvalid() throws Exception {
        final int w = 2, h = 2;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        final Band preBand = addIntensityBand(srcProduct, "pre_vh", w, h, constant(w * h, (float) BACKGROUND_LINEAR));
        addIntensityBand(srcProduct, "post_vh", w, h, constant(w * h, (float) BACKGROUND_LINEAR));

        preBand.setNoDataValue(0.0);
        preBand.setNoDataValueUsed(true);
        final float[] preData = constant(w * h, (float) BACKGROUND_LINEAR);
        preData[0] = 0.0f; // pixel (0,0) invalid
        preBand.setData(ProductData.createInstance(preData));

        final BurnedAreaMappingOp op = new BurnedAreaMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("preCrossPolBandNames", new String[]{"pre_vh"});
        op.setParameter("postCrossPolBandNames", new String[]{"post_vh"});
        op.setParameter("thresholdMode", "manual");
        op.setParameter("seedThreshold", 0.005);
        op.setParameter("growThreshold", 0.002);

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(BurnedAreaMappingOp.CLASS_BAND_NAME);

        assertEquals("an invalid pre-fire cross-pol pixel must come out as CLASS_NO_DATA",
                BurnedAreaMappingOp.CLASS_NO_DATA, readIntPixel(classBand, 0, 0));
        assertEquals("an unaffected pixel elsewhere must classify normally",
                BurnedAreaMappingOp.CLASS_NOT_BURNED, readIntPixel(classBand, 1, 1));
    }

    @Test
    public void testDeltaRviOmittedWithoutCoPolBands() {
        final int w = 2, h = 2;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addIntensityBand(srcProduct, "pre_vh", w, h, constant(w * h, (float) BACKGROUND_LINEAR));
        addIntensityBand(srcProduct, "post_vh", w, h, constant(w * h, (float) BACKGROUND_LINEAR));

        final BurnedAreaMappingOp op = new BurnedAreaMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("preCrossPolBandNames", new String[]{"pre_vh"});
        op.setParameter("postCrossPolBandNames", new String[]{"post_vh"});
        op.setParameter("thresholdMode", "manual");
        op.setParameter("seedThreshold", 0.005);
        op.setParameter("growThreshold", 0.002);

        final Product target = op.getTargetProduct();
        assertNull("delta_rvi must be omitted when no co-pol bands are supplied",
                target.getBand(BurnedAreaMappingOp.DELTA_RVI_BAND_NAME));
    }

    @Test
    public void testDeltaRviComputedWhenBothCoPolBandsSupplied() throws Exception {
        final int w = 2, h = 2;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        final double crossPol = 0.05;
        final double coPolPre = 0.1;
        final double coPolPost = 0.2; // co-pol increases after fire (rougher char/ash surface) -> RVI drops

        addIntensityBand(srcProduct, "pre_vh", w, h, constant(w * h, (float) crossPol));
        addIntensityBand(srcProduct, "post_vh", w, h, constant(w * h, (float) crossPol));
        addIntensityBand(srcProduct, "pre_vv", w, h, constant(w * h, (float) coPolPre));
        addIntensityBand(srcProduct, "post_vv", w, h, constant(w * h, (float) coPolPost));

        final BurnedAreaMappingOp op = new BurnedAreaMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("preCrossPolBandNames", new String[]{"pre_vh"});
        op.setParameter("postCrossPolBandNames", new String[]{"post_vh"});
        op.setParameter("preCoPolBandNames", new String[]{"pre_vv"});
        op.setParameter("postCoPolBandNames", new String[]{"post_vv"});
        op.setParameter("thresholdMode", "manual");
        op.setParameter("seedThreshold", 0.005);
        op.setParameter("growThreshold", 0.002);

        final Product target = op.getTargetProduct();
        final Band deltaRviBand = target.getBand(BurnedAreaMappingOp.DELTA_RVI_BAND_NAME);
        assertNotNull(deltaRviBand);

        final double rviPre = 4.0 * crossPol / (coPolPre + crossPol);
        final double rviPost = 4.0 * crossPol / (coPolPost + crossPol);
        final float[] value = new float[1];
        deltaRviBand.readPixels(0, 0, 1, 1, value, ProgressMonitor.NULL);
        assertEquals(rviPre - rviPost, value[0], 1e-4);
    }

    /** A 3 dB drop in intensity is a drop of 1.5 in amplitude dB. */
    @Test
    public void testAmplitudeDbScale() throws Exception {
        final Product srcProduct = TestUtils.createProduct("GRD", 1, 1);
        addFloatBand(srcProduct, "pre_vh", Unit.AMPLITUDE_DB, 1, 1, new float[]{-8.0f});
        addFloatBand(srcProduct, "post_vh", Unit.AMPLITUDE_DB, 1, 1, new float[]{-9.5f});

        final BurnedAreaMappingOp op = new BurnedAreaMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("preCrossPolBandNames", new String[]{"pre_vh"});
        op.setParameter("postCrossPolBandNames", new String[]{"post_vh"});
        op.setParameter("burnIndex", "LogRBR");
        op.setParameter("thresholdMode", "manual");
        op.setParameter("seedThreshold", 2.5);
        op.setParameter("growThreshold", 1.0);

        final Product target = op.getTargetProduct();
        final float[] value = new float[1];
        target.getBand(BurnedAreaMappingOp.LOG_RBR_BAND_NAME).readPixels(0, 0, 1, 1, value, ProgressMonitor.NULL);
        assertEquals(3.0, value[0], 1e-4);
        assertEquals(BurnedAreaMappingOp.CLASS_BURNED,
                readIntPixel(target.getBand(BurnedAreaMappingOp.CLASS_BAND_NAME), 0, 0));
    }

    @Test
    public void testRejectsBandThatIsNotBackscatter() {
        final Product srcProduct = TestUtils.createProduct("GRD", 1, 1);
        addFloatBand(srcProduct, "pre_vh", Unit.PHASE, 1, 1, new float[]{1f});
        addFloatBand(srcProduct, "post_vh", Unit.INTENSITY, 1, 1, new float[]{1f});

        final BurnedAreaMappingOp op = new BurnedAreaMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("preCrossPolBandNames", new String[]{"pre_vh"});
        op.setParameter("postCrossPolBandNames", new String[]{"post_vh"});
        try {
            op.getTargetProduct();
            fail("Expected an OperatorException for a phase band");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("pre_vh"));
        }
    }

    /** Larger than one processing tile; the zeros and NaNs must not move the automatic thresholds of LogRBR. */
    @Test
    public void testLogRbrWithZeroAndNaNSamples() throws Exception {
        final int w = 1100, h = 520;
        final java.util.Random random = new java.util.Random(1);
        final float[] pre = new float[w * h];
        final float[] post = new float[w * h];
        for (int i = 0; i < pre.length; i++) {
            pre[i] = (float) (BACKGROUND_LINEAR * (1.0 + 0.1 * random.nextGaussian()));
            post[i] = (float) (BACKGROUND_LINEAR * (1.0 + 0.1 * random.nextGaussian()));
            if (i % 101 == 0) {
                post[i] = 0.0f; // noise subtraction
            } else if (i % 101 == 1) {
                pre[i] = Float.NaN;
            }
        }
        for (int y = 505; y < 515; y++) { // across the tile border at 512
            for (int x = 1020; x < 1030; x++) {
                pre[y * w + x] = (float) BACKGROUND_LINEAR;
                post[y * w + x] = (float) (0.2 * BACKGROUND_LINEAR);
            }
        }
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addIntensityBand(srcProduct, "pre_vh", w, h, pre);
        addIntensityBand(srcProduct, "post_vh", w, h, post);

        final BurnedAreaMappingOp op = new BurnedAreaMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("preCrossPolBandNames", new String[]{"pre_vh"});
        op.setParameter("postCrossPolBandNames", new String[]{"post_vh"});
        op.setParameter("burnIndex", "LogRBR");
        final Band classBand = op.getTargetProduct().getBand(BurnedAreaMappingOp.CLASS_BAND_NAME);
        final int[] classes = new int[w * h];
        classBand.readPixels(0, 0, w, h, classes, ProgressMonitor.NULL);
        assertEquals(-1, classes[0]);
        assertEquals(-1, classes[1]);
        for (int y = 505; y < 515; y++) {
            for (int x = 1020; x < 1030; x++) {
                assertEquals("x=" + x + " y=" + y, 1, classes[y * w + x]);
            }
        }
        int burned = 0;
        for (final int c : classes) {
            burned += c == 1 ? 1 : 0;
        }
        assertTrue("burned pixels: " + burned, burned < 0.01 * w * h);
    }

    private static BurnedAreaMappingOp createOp(final Product product, final String pre, final String post) throws Exception {
        final BurnedAreaMappingOp op = new BurnedAreaMappingOp();
        op.setSourceProduct(product);
        op.setParameter("preCrossPolBandNames", new String[]{pre});
        op.setParameter("postCrossPolBandNames", new String[]{post});
        NullParameter.set(op, "hotspotMaskBandName"); // what the parameter dialogs hand over for empty fields
        NullParameter.set(op, "preCoPolBandNames");
        NullParameter.set(op, "postCoPolBandNames");
        return op;
    }

    @Test
    public void testRejectsBandsThatCannotBeCompared() throws Exception {
        final Product srcProduct = TestUtils.createProduct("GRD", 1, 1);
        for (final String name : new String[]{"a_VV", "a_VH"}) {
            addIntensityBand(srcProduct, name, 1, 1, constant(1, 0.01f));
        }
        for (final String[] names : new String[][]{{"a_VV", "a_VH"}, {"a_VH", "a_VH"}}) {
            try {
                createOp(srcProduct, names[0], names[1]).getTargetProduct();
                fail(String.join(" ", names));
            } catch (OperatorException e) {
                // expected
            }
        }
    }

    /** A large fire hides itself in the statistics unless the hotspots are left out. */
    @Test
    public void testHotspotsAreExcludedFromTheStatistics() throws Exception {
        final int w = 40, h = 40;
        final java.util.Random random = new java.util.Random(4);
        final float[] post = new float[w * h];
        final float[] hot = new float[w * h];
        for (int i = 0; i < post.length; i++) {
            final boolean burned = i % w < 16;
            post[i] = (float) ((burned ? 0.004 : BACKGROUND_LINEAR) + 0.0002 * random.nextGaussian());
            hot[i] = burned && i % w < 14 ? 1f : 0f;
        }
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addIntensityBand(srcProduct, "pre_vh", w, h, constant(w * h, (float) BACKGROUND_LINEAR));
        addIntensityBand(srcProduct, "post_vh", w, h, post);
        addFloatBand(srcProduct, "fires", Unit.INDEX, w, h, hot);
        final Band without = createOp(srcProduct, "pre_vh", "post_vh").getTargetProduct()
                .getBand(BurnedAreaMappingOp.CLASS_BAND_NAME);
        final BurnedAreaMappingOp op = createOp(srcProduct, "pre_vh", "post_vh");
        op.setParameter("hotspotMaskBandName", "fires");
        final Band with = op.getTargetProduct().getBand(BurnedAreaMappingOp.CLASS_BAND_NAME);
        assertEquals("not a hotspot, burned", 1, readIntPixel(with, 15, 20));
        assertEquals(0, readIntPixel(without, 15, 20));
        assertEquals(0, readIntPixel(with, 30, 20));
    }

    private static Band addIntensityBand(final Product product, final String name, final int w, final int h,
                                          final float[] data) {
        return addFloatBand(product, name, Unit.INTENSITY, w, h, data);
    }

    private static Band addFloatBand(final Product product, final String name, final String unit,
                                      final int w, final int h, final float[] data) {
        final Band band = new Band(name, ProductData.TYPE_FLOAT32, w, h);
        band.setUnit(unit);
        product.addBand(band);
        band.setData(ProductData.createInstance(data));
        return band;
    }

    private static float[] constant(final int size, final float value) {
        final float[] data = new float[size];
        java.util.Arrays.fill(data, value);
        return data;
    }

    private static int readIntPixel(final Band band, final int x, final int y) throws java.io.IOException {
        final int[] value = new int[1];
        band.readPixels(x, y, 1, 1, value, ProgressMonitor.NULL);
        return value[0];
    }
}
