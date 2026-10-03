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
     * Flooded vegetation (elevated VH, double-bounce) is only reachable past
     * the seed/grow fuzzy-score gate when VH is down-weighted relative to
     * the defaults — otherwise its own elevated VH drags the fuzzy score
     * below growThreshold before the post-hoc flooded-vegetation delta rule
     * ever gets a chance to run. This is a real, documented parameter
     * interaction (see the note added to
     * docs/Water-Extent-Mapping-Op-Spec.md), not a test artifact: it
     * reflects the genuine difficulty of flooded-vegetation detection from
     * backscatter alone that the wider literature also flags.
     */
    @Test
    public void testFloodedVegetationClassificationWithDownweightedVH() throws Exception {
        final int w = 6, h = 6;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        final float[] vv = new float[w * h];
        final float[] vh = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                final int idx = y * w + x;
                final boolean isWaterRow = y == 2 || y == 3;
                final boolean isFloodedVegCol = x >= 3;
                if (isWaterRow && !isFloodedVegCol) {
                    vv[idx] = -22f; // open water
                    vh[idx] = -28f;
                } else if (isWaterRow) {
                    vv[idx] = -20f; // flooded vegetation: VH elevated relative to VV
                    vh[idx] = -14f;
                } else {
                    vv[idx] = -5f; // dry land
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
        op.setParameter("outputFloodedVegetation", true);
        op.setParameter("wVV", 0.65);
        op.setParameter("wVH", 0.05);
        op.setParameter("wSlope", 0.30);

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(WaterExtentMappingOp.CLASS_BAND_NAME);

        assertEquals("open-water sub-region must stay classified as plain water",
                WaterExtentMappingOp.CLASS_WATER, readIntPixel(classBand, 1, 2));
        assertEquals("flooded-vegetation sub-region must be classified as flooded vegetation",
                WaterExtentMappingOp.CLASS_FLOODED_VEGETATION, readIntPixel(classBand, 4, 2));
        assertEquals("dry land must stay classified no-water",
                WaterExtentMappingOp.CLASS_NO_WATER, readIntPixel(classBand, 1, 0));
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
