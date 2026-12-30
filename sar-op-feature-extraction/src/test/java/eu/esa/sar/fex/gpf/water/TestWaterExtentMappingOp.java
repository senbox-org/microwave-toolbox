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
package eu.esa.sar.fex.gpf.water;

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
import static org.junit.Assert.fail;

/**
 * Unit/integration tests for {@link WaterExtentMappingOp}, covering
 * test-plan item 4 of {@code docs/Water-Extent-Mapping-Op-Spec.md} §7 (item
 * 5, the real-flood-event comparison, needs external data and is not run
 * here).
 * <p>
 * All scenarios supply an explicit {@code slopeBandName} to avoid exercising
 * the internal {@code Compute-Slope-Aspect}/DEM-download chain in unit
 * tests; that chain is snap-dem's own responsibility, not this operator's.
 */
public class TestWaterExtentMappingOp {

    @Test
    public void testSpiCreatesOperator() {
        final WaterExtentMappingOp op = (WaterExtentMappingOp) new WaterExtentMappingOp.Spi().createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = WaterExtentMappingOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Water-Extent-Mapping", md.alias());
    }

    @Test
    public void testThrowsWhenGrowThresholdNotBelowFuzzyThreshold() {
        final Product srcProduct = TestUtils.createProduct("GRD", 4, 4);
        addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY_DB, 4, 4, constant(4 * 4, -20f));
        addFloatBand(srcProduct, "slope", Unit.DEGREES, 4, 4, constant(4 * 4, 0f));

        final WaterExtentMappingOp op = new WaterExtentMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("slopeBandName", "slope");
        op.setParameter("fuzzyThreshold", 0.3);
        op.setParameter("growThreshold", 0.5); // invalid: grow >= fuzzy

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException for growThreshold >= fuzzyThreshold");
        } catch (OperatorException e) {
            // expected
        }
    }

    @Test
    public void testThrowsWhenSteepnessNotPositive() {
        final Product srcProduct = TestUtils.createProduct("GRD", 4, 4);
        addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY_DB, 4, 4, constant(4 * 4, -20f));
        addFloatBand(srcProduct, "slope", Unit.DEGREES, 4, 4, constant(4 * 4, 0f));

        final WaterExtentMappingOp op = new WaterExtentMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("slopeBandName", "slope");
        op.setParameter("vvSteepness", 0.0); // a steepness of 0 divides by zero in the sigmoid

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException for a non-positive steepness");
        } catch (OperatorException e) {
            // expected
        }
    }

    @Test
    public void testThrowsWhenWeightsNegative() {
        final Product srcProduct = TestUtils.createProduct("GRD", 4, 4);
        addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY_DB, 4, 4, constant(4 * 4, -20f));
        addFloatBand(srcProduct, "slope", Unit.DEGREES, 4, 4, constant(4 * 4, 0f));

        final WaterExtentMappingOp op = new WaterExtentMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("slopeBandName", "slope");
        op.setParameter("wVV", -0.1);

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException for a negative weight");
        } catch (OperatorException e) {
            // expected
        }
    }

    @Test
    public void testRequiresCoPolBand() {
        final Product srcProduct = TestUtils.createProduct("GRD", 4, 4);
        // Only a cross-pol band, no VV/HH.
        addFloatBand(srcProduct, "Sigma0_VH", Unit.INTENSITY_DB, 4, 4, constant(4 * 4, -28f));
        addFloatBand(srcProduct, "slope", Unit.DEGREES, 4, 4, constant(4 * 4, 0f));

        final WaterExtentMappingOp op = new WaterExtentMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("slopeBandName", "slope");

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException when no VV/HH band is present");
        } catch (OperatorException e) {
            // expected
        }
    }

    /**
     * Flat terrain, three zones: dry land (rows 0-2 and 6-7), open/flood
     * water (rows 3-5, cols 0-3), permanent water (rows 3-5, cols 4-7, via a
     * high reference-water-occurrence band). Default weights/thresholds.
     */
    @Test
    public void testOpenWaterAndPermanentWaterClassification() throws Exception {
        final int w = 8, h = 8;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        final float[] vv = new float[w * h];
        final float[] vh = new float[w * h];
        final float[] refWater = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                final int idx = y * w + x;
                final boolean isWaterRow = y >= 3 && y <= 5;
                final boolean isPermanentCol = x >= 4;
                if (isWaterRow) {
                    vv[idx] = -22f;
                    vh[idx] = -28f;
                    refWater[idx] = isPermanentCol ? 80f : 0f;
                } else {
                    vv[idx] = -5f; // dry land
                    vh[idx] = -10f;
                    refWater[idx] = 0f;
                }
            }
        }

        addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY_DB, w, h, vv);
        addFloatBand(srcProduct, "Sigma0_VH", Unit.INTENSITY_DB, w, h, vh);
        addFloatBand(srcProduct, "slope", Unit.DEGREES, w, h, constant(w * h, 0f));
        addFloatBand(srcProduct, "refWater", Unit.INDEX, w, h, refWater);

        final WaterExtentMappingOp op = new WaterExtentMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("slopeBandName", "slope");
        op.setParameter("referenceWaterBandName", "refWater");

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(WaterExtentMappingOp.CLASS_BAND_NAME);
        final Band maskBand = target.getBand(WaterExtentMappingOp.MASK_BAND_NAME);
        assertNotNull(classBand);
        assertNotNull(maskBand);

        assertEquals("dry land must be classified no-water",
                WaterExtentMappingOp.CLASS_NO_WATER, readIntPixel(classBand, 1, 1));
        assertEquals("open-water zone must be classified water",
                WaterExtentMappingOp.CLASS_WATER, readIntPixel(classBand, 1, 4));
        assertEquals("permanent-water zone must be classified permanent water",
                WaterExtentMappingOp.CLASS_PERMANENT_WATER, readIntPixel(classBand, 5, 4));

        assertEquals(0, readIntPixel(maskBand, 1, 1));
        assertEquals(1, readIntPixel(maskBand, 1, 4));
        assertEquals(1, readIntPixel(maskBand, 5, 4));
    }

    /**
     * Row 0: open water, then flooded vegetation next to it (bright VV, VV/VH ratio 10 dB), then land. Row 2: the
     * same bright signature without water nearby, as dry bare soil can show. Default weights.
     */
    @Test
    public void testFloodedVegetationNextToWater() throws Exception {
        final int w = 9, h = 1;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        final float[] vv = {-22, -22, -8, -6, -6, -8, -8, -8, -6}; // one land-like pixel between water and vegetation
        final float[] vh = {-28, -28, -13, -16, -16, -13, -13, -13, -16};
        addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY_DB, w, h, vv);
        addFloatBand(srcProduct, "Sigma0_VH", Unit.INTENSITY_DB, w, h, vh);
        addFloatBand(srcProduct, "slope", Unit.DEGREES, w, h, constant(w * h, 0f));

        final WaterExtentMappingOp op = new WaterExtentMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("slopeBandName", "slope");
        op.setParameter("outputFloodedVegetation", true);

        final Band classBand = op.getTargetProduct().getBand(WaterExtentMappingOp.CLASS_BAND_NAME);
        assertEquals(WaterExtentMappingOp.CLASS_WATER, readIntPixel(classBand, 0, 0));
        assertEquals(WaterExtentMappingOp.CLASS_NO_WATER, readIntPixel(classBand, 2, 0));
        assertEquals(WaterExtentMappingOp.CLASS_FLOODED_VEGETATION, readIntPixel(classBand, 3, 0));
        assertEquals(WaterExtentMappingOp.CLASS_FLOODED_VEGETATION, readIntPixel(classBand, 4, 0));
        assertEquals("ordinary vegetation has a low ratio",
                WaterExtentMappingOp.CLASS_NO_WATER, readIntPixel(classBand, 5, 0));
        assertEquals("a high ratio away from water is not evidence of flooding",
                WaterExtentMappingOp.CLASS_NO_WATER, readIntPixel(classBand, 8, 0));
    }

    /** A NaN that no no-data value declares must neither stop the operator nor get a class. */
    @Test
    public void testUndeclaredNaNIsNoData() throws Exception {
        final int w = 3, h = 1;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY_DB, w, h, new float[]{-22f, Float.NaN, -5f});
        addFloatBand(srcProduct, "slope", Unit.DEGREES, w, h, constant(w * h, 0f));

        final WaterExtentMappingOp op = new WaterExtentMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("slopeBandName", "slope");

        final Band classBand = op.getTargetProduct().getBand(WaterExtentMappingOp.CLASS_BAND_NAME);
        assertEquals(WaterExtentMappingOp.CLASS_WATER, readIntPixel(classBand, 0, 0));
        assertEquals(WaterExtentMappingOp.CLASS_NO_DATA, readIntPixel(classBand, 1, 0));
        assertEquals(WaterExtentMappingOp.CLASS_NO_WATER, readIntPixel(classBand, 2, 0));
    }

    /** Amplitude in dB is half the intensity in dB: -5 is bright land (-10 dB), -11 is water (-22 dB). */
    @Test
    public void testAmplitudeDbScale() throws Exception {
        final int w = 2, h = 1;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addFloatBand(srcProduct, "Amplitude_VV_db", Unit.AMPLITUDE_DB, w, h, new float[]{-11f, -5f});
        addFloatBand(srcProduct, "slope", Unit.DEGREES, w, h, constant(w * h, 0f));

        final WaterExtentMappingOp op = new WaterExtentMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("slopeBandName", "slope");

        final Band classBand = op.getTargetProduct().getBand(WaterExtentMappingOp.CLASS_BAND_NAME);
        assertEquals(WaterExtentMappingOp.CLASS_WATER, readIntPixel(classBand, 0, 0));
        assertEquals(WaterExtentMappingOp.CLASS_NO_WATER, readIntPixel(classBand, 1, 0));
    }

    /** The scene is reduced in 512-pixel tiles; a region must still grow across their border. */
    @Test
    public void testRegionGrowsAcrossSceneTiles() throws Exception {
        final int w = 530, h = 3;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        final float[] vv = constant(w * h, -5f);
        for (int x = 500; x < 525; x++) {
            vv[w + x] = x == 500 ? -22f : -15.5f; // one seed, then pixels between the grow and fuzzy thresholds
        }
        addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY_DB, w, h, vv);
        addFloatBand(srcProduct, "slope", Unit.DEGREES, w, h, constant(w * h, 0f));

        final WaterExtentMappingOp op = new WaterExtentMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("slopeBandName", "slope");
        op.setParameter("maxGrowIterations", 20);

        final Band classBand = op.getTargetProduct().getBand(WaterExtentMappingOp.CLASS_BAND_NAME);
        assertEquals(WaterExtentMappingOp.CLASS_WATER, readIntPixel(classBand, 520, 1));
        assertEquals("one pixel beyond the iteration cap",
                WaterExtentMappingOp.CLASS_NO_WATER, readIntPixel(classBand, 521, 1));
        assertEquals(WaterExtentMappingOp.CLASS_NO_WATER, readIntPixel(classBand, 515, 0));
    }

    /**
     * A no-data VV pixel (the standard SAR border/invalid-region fill value)
     * must come out as CLASS_NO_DATA, not get floored to ~-100dB and read as
     * maximal water membership (the exact failure mode the adversarial
     * review found: zero-padded border pixels silently misclassified as
     * high-confidence water).
     */
    @Test
    public void testNoDataPixelIsExcludedNotMisclassified() throws Exception {
        final int w = 4, h = 4;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        final float[] vv = constant(w * h, -22f); // otherwise all "open water"
        final float[] vh = constant(w * h, -28f);
        final Band vvBand = addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY_DB, w, h, vv);
        addFloatBand(srcProduct, "Sigma0_VH", Unit.INTENSITY_DB, w, h, vh);
        addFloatBand(srcProduct, "slope", Unit.DEGREES, w, h, constant(w * h, 0f));

        vvBand.setNoDataValue(-9999.0);
        vvBand.setNoDataValueUsed(true);
        // Mark pixel (0,0) as no-data by writing the declared no-data value into VV there.
        vv[0] = -9999f;
        vvBand.setData(ProductData.createInstance(vv));

        final WaterExtentMappingOp op = new WaterExtentMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("slopeBandName", "slope");

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(WaterExtentMappingOp.CLASS_BAND_NAME);
        final Band maskBand = target.getBand(WaterExtentMappingOp.MASK_BAND_NAME);

        assertEquals("a no-data VV pixel must come out as CLASS_NO_DATA, not a confident classification",
                WaterExtentMappingOp.CLASS_NO_DATA, readIntPixel(classBand, 0, 0));
        assertEquals("the no-data sentinel must also propagate to the mask band",
                -1, readIntPixel(maskBand, 0, 0));
        assertEquals("a genuinely valid open-water pixel elsewhere must be unaffected",
                WaterExtentMappingOp.CLASS_WATER, readIntPixel(classBand, 2, 2));
    }

    /**
     * Forces the target product to be computed across multiple JAI tiles
     * (the whole-scene doExecute/computeTileStack split's reason for
     * existing was never actually exercised at a non-origin tile offset by
     * any prior test) and confirms classification at a pixel far from
     * (0,0) still matches the same expectations as the single-tile test.
     */
    @Test
    public void testClassificationCorrectAcrossMultipleTiles() throws Exception {
        final int w = 24, h = 24;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        srcProduct.setPreferredTileSize(6, 6); // forces a 4x4 grid of tiles over the 24x24 scene

        final float[] vv = new float[w * h];
        final float[] vh = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                final int idx = y * w + x;
                final boolean isWaterRow = y >= 9 && y <= 15;
                if (isWaterRow) {
                    vv[idx] = -22f;
                    vh[idx] = -28f;
                } else {
                    vv[idx] = -5f;
                    vh[idx] = -10f;
                }
            }
        }
        addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY_DB, w, h, vv);
        addFloatBand(srcProduct, "Sigma0_VH", Unit.INTENSITY_DB, w, h, vh);
        addFloatBand(srcProduct, "slope", Unit.DEGREES, w, h, constant(w * h, 0f));

        final WaterExtentMappingOp op = new WaterExtentMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("slopeBandName", "slope");

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(WaterExtentMappingOp.CLASS_BAND_NAME);

        // (20, 20) and (20, 3) both fall in tiles away from the origin tile under a 6x6 tiling
        // of a 24x24 scene; this is exactly the alignment a srcIdx=ty*width+tx bug would scramble.
        assertEquals("water zone pixel in a non-origin tile must still classify correctly",
                WaterExtentMappingOp.CLASS_WATER, readIntPixel(classBand, 20, 12));
        assertEquals("dry-land pixel in a non-origin tile must still classify correctly",
                WaterExtentMappingOp.CLASS_NO_WATER, readIntPixel(classBand, 20, 3));
    }

    /** Vegetation is limited by the slope, but not by the number of growing steps, which is meant for water. */
    @Test
    public void testFloodedVegetationLimits() throws Exception {
        final int w = 200, h = 1;
        final float[] vv = constant(w, -6f);
        final float[] vh = constant(w, -16f);
        final float[] slope = constant(w, 0f);
        vv[0] = -22f;
        vh[0] = -28f;
        slope[150] = 30f;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY_DB, w, h, vv);
        addFloatBand(srcProduct, "Sigma0_VH", Unit.INTENSITY_DB, w, h, vh);
        addFloatBand(srcProduct, "slope", Unit.DEGREES, w, h, slope);

        final WaterExtentMappingOp op = new WaterExtentMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("slopeBandName", "slope");
        op.setParameter("outputFloodedVegetation", true);
        final Band classBand = op.getTargetProduct().getBand(WaterExtentMappingOp.CLASS_BAND_NAME);
        assertEquals(WaterExtentMappingOp.CLASS_FLOODED_VEGETATION, readIntPixel(classBand, 149, 0));
        assertEquals("steep", WaterExtentMappingOp.CLASS_NO_WATER, readIntPixel(classBand, 150, 0));
        assertEquals("behind the steep pixel", WaterExtentMappingOp.CLASS_NO_WATER, readIntPixel(classBand, 151, 0));
    }

    /** Stands in for Compute-Slope-Aspect without a DEM download: no height for x < 2, as over the sea. */
    @OperatorMetadata(alias = "Compute-Slope-Aspect")
    public static final class SlopeWithoutSeaOp extends org.esa.snap.core.gpf.Operator {
        @org.esa.snap.core.gpf.annotations.SourceProduct
        private Product sourceProduct;
        @org.esa.snap.core.gpf.annotations.TargetProduct
        private Product target;
        @org.esa.snap.core.gpf.annotations.Parameter
        private String demName;
        @org.esa.snap.core.gpf.annotations.Parameter
        private String demResamplingMethod;

        @Override
        public void initialize() {
            final int w = sourceProduct.getSceneRasterWidth(), h = sourceProduct.getSceneRasterHeight();
            target = new Product("slope", "slope", w, h);
            final float[] slope = new float[w * h];
            for (int i = 0; i < slope.length; i++) {
                slope[i] = i % w < 2 ? Float.NaN : 0f;
            }
            addFloatBand(target, "slope", Unit.DEGREES, w, h, slope);
        }

        public static final class Spi extends org.esa.snap.core.gpf.OperatorSpi {
            public Spi() {
                super(SlopeWithoutSeaOp.class);
            }
        }
    }

    /** Most DEMs have no height over the sea: the backscatter alone decides there. */
    @Test
    public void testSeaWithoutElevation() throws Exception {
        final org.esa.snap.core.gpf.OperatorSpiRegistry registry =
                org.esa.snap.core.gpf.GPF.getDefaultInstance().getOperatorSpiRegistry();
        final org.esa.snap.core.gpf.OperatorSpi original = registry.getOperatorSpi("Compute-Slope-Aspect");
        final org.esa.snap.core.gpf.OperatorSpi replacement = new SlopeWithoutSeaOp.Spi();
        if (original != null) {
            registry.removeOperatorSpi(original);
        }
        registry.addOperatorSpi("Compute-Slope-Aspect", replacement);
        try {
            final Product srcProduct = TestUtils.createProduct("GRD", 4, 1);
            addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY_DB, 4, 1, new float[]{-22f, -5f, -22f, -5f});
            final WaterExtentMappingOp op = new WaterExtentMappingOp();
            op.setSourceProduct(srcProduct);
            final Band classBand = op.getTargetProduct().getBand(WaterExtentMappingOp.CLASS_BAND_NAME);
            assertEquals(WaterExtentMappingOp.CLASS_WATER, readIntPixel(classBand, 0, 0));
            assertEquals(WaterExtentMappingOp.CLASS_NO_WATER, readIntPixel(classBand, 1, 0));
            assertEquals(WaterExtentMappingOp.CLASS_WATER, readIntPixel(classBand, 2, 0));
        } finally {
            registry.removeOperatorSpi(replacement);
            if (original != null) {
                registry.addOperatorSpi(original);
            }
        }
    }

    /** Undeclared zero fill is no-data; a single empty cross-pol sample is no sign of flooded vegetation. */
    @Test
    public void testZeroSamplesAndMissingAuxiliaryValues() throws Exception {
        final int w = 5, h = 1;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY, w, h, new float[]{0.005f, 0.3f, 0.3f, 0f, 0.005f});
        addFloatBand(srcProduct, "Sigma0_VH", Unit.INTENSITY, w, h, new float[]{0.001f, 0f, 0.1f, 0f, 0.001f});
        addFloatBand(srcProduct, "slope", Unit.DEGREES, w, h, constant(w, 0f));
        addFloatBand(srcProduct, "hand", Unit.METERS, w, h, new float[]{0f, 0f, 0f, 0f, Float.NaN});
        addFloatBand(srcProduct, "occurrence", Unit.INDEX, w, h, new float[]{100f, 0f, 0f, 0f, Float.NaN});
        final WaterExtentMappingOp op = new WaterExtentMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("slopeBandName", "slope");
        op.setParameter("handBandName", "hand");
        op.setParameter("referenceWaterBandName", "occurrence");
        op.setParameter("outputFloodedVegetation", true);
        final Band classBand = op.getTargetProduct().getBand(WaterExtentMappingOp.CLASS_BAND_NAME);
        final int[] expected = {WaterExtentMappingOp.CLASS_PERMANENT_WATER, 0, 0, -1, WaterExtentMappingOp.CLASS_WATER};
        for (int x = 0; x < w; x++) {
            assertEquals("x=" + x, expected[x], readIntPixel(classBand, x, 0));
        }
    }

    /** The parameter dialogs hand over null for empty fields. */
    @Test
    public void testNullBandNames() throws Exception {
        final Product srcProduct = TestUtils.createProduct("GRD", 1, 1);
        addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY_DB, 1, 1, constant(1, -22f));
        addFloatBand(srcProduct, "slope", Unit.DEGREES, 1, 1, constant(1, 0f));
        final WaterExtentMappingOp op = new WaterExtentMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("slopeBandName", "slope");
        NullParameter.set(op, "handBandName");
        NullParameter.set(op, "referenceWaterBandName");
        assertEquals(WaterExtentMappingOp.CLASS_WATER, readIntPixel(
                op.getTargetProduct().getBand(WaterExtentMappingOp.CLASS_BAND_NAME), 0, 0));
    }

    @Test
    public void testRejectsNaNParameters() {
        for (final String name : new String[]{"fuzzyThreshold", "growThreshold", "floodedVegDeltaDb",
                "floodedVegCoPolMinDb", "slopeMax", "handMax", "permanentWaterMinPct"}) {
            final Product srcProduct = TestUtils.createProduct("GRD", 1, 1);
            addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY_DB, 1, 1, constant(1, -22f));
            addFloatBand(srcProduct, "slope", Unit.DEGREES, 1, 1, constant(1, 0f));
            final WaterExtentMappingOp op = new WaterExtentMappingOp();
            op.setSourceProduct(srcProduct);
            op.setParameter("slopeBandName", "slope");
            op.setParameter(name, Double.NaN);
            try {
                op.getTargetProduct();
                fail(name);
            } catch (OperatorException e) {
                // expected
            }
        }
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
