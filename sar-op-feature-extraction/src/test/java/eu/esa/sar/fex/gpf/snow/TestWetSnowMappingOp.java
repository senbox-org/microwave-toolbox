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
package eu.esa.sar.fex.gpf.snow;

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
 * Unit/integration tests for {@link WetSnowMappingOp}, covering test-plan
 * item 4 of {@code docs/Wet-Snow-Mapping-Op-Spec.md} §7 (item 5, the real
 * scene vs. independent reference comparison, needs external data and is
 * not run here).
 */
public class TestWetSnowMappingOp {

    private static final double REFERENCE_LINEAR = 0.01; // -20 dB

    @Test
    public void testSpiCreatesOperator() {
        final WetSnowMappingOp op = (WetSnowMappingOp) new WetSnowMappingOp.Spi().createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = WetSnowMappingOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Wet-Snow-Mapping", md.alias());
    }

    @Test
    public void testRequiresAtLeastOneReferenceBand() {
        final Product srcProduct = TestUtils.createProduct("GRD", 4, 4);
        addIntensityBand(srcProduct, "Sigma0_VV", 4, 4, constant(16, (float) REFERENCE_LINEAR));

        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException when no Reference Band is supplied");
        } catch (OperatorException e) {
            // expected
        }
    }

    @Test
    public void testRejectsNonNegativeThreshold() {
        final Product srcProduct = TestUtils.createProduct("GRD", 4, 4);
        addIntensityBand(srcProduct, "Sigma0_VV", 4, 4, constant(16, (float) REFERENCE_LINEAR));
        addIntensityBand(srcProduct, "Sigma0_VV_ref", 4, 4, constant(16, (float) REFERENCE_LINEAR));

        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("referenceBandNames", new String[]{"Sigma0_VV_ref"});
        op.setParameter("wetSnowThresholdDb", 3.0); // must be negative

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException for a non-negative Wet Snow Threshold");
        } catch (OperatorException e) {
            // expected
        }
    }

    /**
     * This operator's own core use case (spec §3) is a single collocated stack where the current
     * scene AND every reference acquisition are the same polarization - so auto-detection must
     * exclude the already-resolved Reference Bands from candidacy, not just reject ">1 VV band"
     * outright (which would break the normal case of one source + N references).
     */
    @Test
    public void testAutoDetectExcludesReferenceBandsFromCandidacy() throws Exception {
        final int w = 2, h = 2;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addIntensityBand(srcProduct, "Sigma0_VV_current", w, h, constant(w * h, (float) REFERENCE_LINEAR));
        addIntensityBand(srcProduct, "Sigma0_VV_ref1", w, h, constant(w * h, (float) REFERENCE_LINEAR));
        addIntensityBand(srcProduct, "Sigma0_VV_ref2", w, h, constant(w * h, (float) REFERENCE_LINEAR));

        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);
        // sourceBandName left empty (auto-detect) - three VV bands exist, but only one (the
        // current scene) isn't also named as a reference, so auto-detection must still succeed.
        op.setParameter("referenceBandNames", new String[]{"Sigma0_VV_ref1", "Sigma0_VV_ref2"});

        assertNotNull(op.getTargetProduct());
    }

    /** A true ambiguity (two VV bands, neither of which is a declared reference) must still be rejected. */
    @Test
    public void testAutoDetectRejectsGenuineAmbiguity() {
        final int w = 2, h = 2;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addIntensityBand(srcProduct, "Sigma0_VV_1", w, h, constant(w * h, (float) REFERENCE_LINEAR));
        addIntensityBand(srcProduct, "Sigma0_VV_2", w, h, constant(w * h, (float) REFERENCE_LINEAR));
        addIntensityBand(srcProduct, "Sigma0_VV_ref", w, h, constant(w * h, (float) REFERENCE_LINEAR));

        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("referenceBandNames", new String[]{"Sigma0_VV_ref"});

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException: two non-reference VV bands is genuinely ambiguous");
        } catch (OperatorException e) {
            // expected
        }
    }

    @Test
    public void testRejectsSourceBandAlsoListedAsReference() {
        final int w = 2, h = 2;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addIntensityBand(srcProduct, "Sigma0_VV", w, h, constant(w * h, (float) REFERENCE_LINEAR));

        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("sourceBandName", "Sigma0_VV");
        op.setParameter("referenceBandNames", new String[]{"Sigma0_VV"});

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException: Source Band must not also be a Reference Band");
        } catch (OperatorException e) {
            // expected
        }
    }

    @Test
    public void testRejectsDuplicateReferenceBandEntry() {
        final int w = 2, h = 2;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addIntensityBand(srcProduct, "Sigma0_VV", w, h, constant(w * h, (float) REFERENCE_LINEAR));
        addIntensityBand(srcProduct, "Sigma0_VV_ref", w, h, constant(w * h, (float) REFERENCE_LINEAR));

        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("sourceBandName", "Sigma0_VV");
        op.setParameter("referenceBandNames", new String[]{"Sigma0_VV_ref", "Sigma0_VV_ref"});

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException for a duplicate Reference Bands entry");
        } catch (OperatorException e) {
            // expected
        }
    }

    /**
     * A raw NaN sample must be treated as invalid even when the band's own no-data configuration
     * doesn't happen to flag it (no no-data value set here at all, so isPixelValid() alone would
     * return true) - otherwise it reaches Math.max(NaN, EPSILON_LINEAR), which Java defines as
     * NaN (NOT the epsilon floor), and a NaN deltaDb would silently classify NOT_WET_SNOW instead
     * of NO_DATA.
     */
    @Test
    public void testNaNSampleTreatedAsNoDataEvenWithoutNoDataValueConfigured() throws Exception {
        final int w = 2, h = 1;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        final Band sourceBand = addIntensityBand(srcProduct, "Sigma0_VV", w, h,
                constant(w * h, (float) REFERENCE_LINEAR));
        addIntensityBand(srcProduct, "Sigma0_VV_ref", w, h, constant(w * h, (float) REFERENCE_LINEAR));

        // Deliberately do NOT call setNoDataValue/setNoDataValueUsed - isPixelValid() alone would
        // report this pixel as valid despite its raw value being NaN.
        final float[] sourceData = constant(w * h, (float) REFERENCE_LINEAR);
        sourceData[0] = Float.NaN;
        sourceBand.setData(ProductData.createInstance(sourceData));

        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("referenceBandNames", new String[]{"Sigma0_VV_ref"});

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(WetSnowMappingOp.CLASS_BAND_NAME);

        assertEquals("a raw NaN source sample must come out as CLASS_NO_DATA, not a silently-wrong "
                        + "NOT_WET_SNOW from NaN failing every threshold comparison",
                WetSnowMappingOp.CLASS_NO_DATA, readIntPixel(classBand, 0, 0));
        assertEquals("an unaffected pixel elsewhere must classify normally",
                WetSnowMappingOp.CLASS_NOT_WET_SNOW, readIntPixel(classBand, 1, 0));
    }

    /**
     * Three zones on an 8x8 scene, all sharing one -20 dB reference: a wet-snow zone
     * (current scene -6 dB relative to reference, past the default -3 dB threshold), an
     * unchanged zone (0 dB delta), and a zone flagged by the unreliable mask regardless of its
     * (also unchanged) delta.
     */
    @Test
    public void testSyntheticThreeZoneScene() throws Exception {
        final int w = 8, h = 8;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        final double wetSnowLinear = Math.pow(10.0, -26.0 / 10.0); // -6 dB relative to the -20 dB reference

        final float[] source = new float[w * h];
        final float[] mask = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                final int idx = y * w + x;
                if (y < 3) {
                    source[idx] = (float) wetSnowLinear; // wet-snow zone
                } else {
                    source[idx] = (float) REFERENCE_LINEAR; // unchanged elsewhere
                }
                mask[idx] = (y >= 6) ? 1.0f : 0.0f; // unreliable zone, rows 6-7
            }
        }

        addIntensityBand(srcProduct, "Sigma0_VV", w, h, source);
        addIntensityBand(srcProduct, "Sigma0_VV_ref", w, h, constant(w * h, (float) REFERENCE_LINEAR));
        addFloatBand(srcProduct, "unreliable_mask", Unit.INDEX, w, h, mask);

        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("referenceBandNames", new String[]{"Sigma0_VV_ref"});
        op.setParameter("unreliableMaskBandName", "unreliable_mask");

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(WetSnowMappingOp.CLASS_BAND_NAME);
        assertNotNull(classBand);

        assertEquals("a -6 dB drop past the default -3 dB threshold must classify wet snow",
                WetSnowMappingOp.CLASS_WET_SNOW, readIntPixel(classBand, 0, 0));
        assertEquals("an unchanged pixel must classify not-wet-snow",
                WetSnowMappingOp.CLASS_NOT_WET_SNOW, readIntPixel(classBand, 0, 4));
        assertEquals("a pixel flagged by the unreliable mask must classify unreliable regardless of its delta",
                WetSnowMappingOp.CLASS_UNRELIABLE, readIntPixel(classBand, 0, 7));
    }

    @Test
    public void testNoDataWhenSourceInvalid() throws Exception {
        final int w = 2, h = 2;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        final Band sourceBand = addIntensityBand(srcProduct, "Sigma0_VV", w, h, constant(w * h, (float) REFERENCE_LINEAR));
        addIntensityBand(srcProduct, "Sigma0_VV_ref", w, h, constant(w * h, (float) REFERENCE_LINEAR));

        sourceBand.setNoDataValue(0.0);
        sourceBand.setNoDataValueUsed(true);
        final float[] sourceData = constant(w * h, (float) REFERENCE_LINEAR);
        sourceData[0] = 0.0f; // pixel (0,0) invalid in the source band
        sourceBand.setData(ProductData.createInstance(sourceData));

        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("referenceBandNames", new String[]{"Sigma0_VV_ref"});

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(WetSnowMappingOp.CLASS_BAND_NAME);

        assertEquals("an invalid source pixel must come out as CLASS_NO_DATA, not a spurious classification",
                WetSnowMappingOp.CLASS_NO_DATA, readIntPixel(classBand, 0, 0));
        assertEquals("an unaffected pixel elsewhere must classify normally",
                WetSnowMappingOp.CLASS_NOT_WET_SNOW, readIntPixel(classBand, 1, 1));
    }

    @Test
    public void testNoDataOnlyWhenEveryReferenceBandInvalidAtThatPixel() throws Exception {
        final int w = 2, h = 2;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        addIntensityBand(srcProduct, "Sigma0_VV", w, h, constant(w * h, (float) REFERENCE_LINEAR));

        final Band ref1 = addIntensityBand(srcProduct, "ref1", w, h, constant(w * h, (float) REFERENCE_LINEAR));
        final Band ref2 = addIntensityBand(srcProduct, "ref2", w, h, constant(w * h, (float) REFERENCE_LINEAR));

        ref1.setNoDataValue(0.0);
        ref1.setNoDataValueUsed(true);
        ref2.setNoDataValue(0.0);
        ref2.setNoDataValueUsed(true);

        final float[] ref1Data = constant(w * h, (float) REFERENCE_LINEAR);
        final float[] ref2Data = constant(w * h, (float) REFERENCE_LINEAR);
        // Pixel (0,0): BOTH references invalid -> must be NO_DATA.
        ref1Data[0] = 0.0f;
        ref2Data[0] = 0.0f;
        // Pixel (1,0): only ref1 invalid -> ref2 alone must still produce a normal classification.
        ref1Data[1] = 0.0f;
        ref1.setData(ProductData.createInstance(ref1Data));
        ref2.setData(ProductData.createInstance(ref2Data));

        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("referenceBandNames", new String[]{"ref1", "ref2"});

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(WetSnowMappingOp.CLASS_BAND_NAME);

        assertEquals("every reference band invalid at this pixel must come out as CLASS_NO_DATA",
                WetSnowMappingOp.CLASS_NO_DATA, readIntPixel(classBand, 0, 0));
        assertEquals("a partially-invalid reference set must still classify normally using the valid one(s)",
                WetSnowMappingOp.CLASS_NOT_WET_SNOW, readIntPixel(classBand, 1, 0));
    }

    /** Mixed AMPLITUDE/INTENSITY reference units must combine on a common linear-intensity basis. */
    @Test
    public void testMixedAmplitudeAndIntensityReferenceUnits() throws Exception {
        final int w = 2, h = 2;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        addIntensityBand(srcProduct, "Sigma0_VV", w, h, constant(w * h, (float) REFERENCE_LINEAR));
        // Same physical value (0.01 intensity) expressed as an amplitude band: amplitude = sqrt(intensity).
        addFloatBand(srcProduct, "ref_amplitude", Unit.AMPLITUDE, w, h,
                constant(w * h, (float) Math.sqrt(REFERENCE_LINEAR)));

        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("referenceBandNames", new String[]{"ref_amplitude"});

        final Product target = op.getTargetProduct();
        final Band deltaBand = target.getBand(WetSnowMappingOp.DELTA_DB_BAND_NAME);
        assertNotNull(deltaBand);

        final float[] delta = new float[1];
        deltaBand.readPixels(0, 0, 1, 1, delta, ProgressMonitor.NULL);
        assertEquals("an amplitude reference representing the same physical intensity as the source "
                        + "must produce ~0 dB delta, not a spurious offset from the unit mismatch",
                0.0, delta[0], 0.01);
    }

    /** A 4 dB drop in intensity is a drop of 2 in amplitude dB. */
    @Test
    public void testAmplitudeDbScale() throws Exception {
        final Product srcProduct = TestUtils.createProduct("GRD", 1, 1);
        addFloatBand(srcProduct, "current", Unit.AMPLITUDE_DB, 1, 1, new float[]{-7f});
        addFloatBand(srcProduct, "reference", Unit.AMPLITUDE_DB, 1, 1, new float[]{-5f});

        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("sourceBandName", "current");
        op.setParameter("referenceBandNames", new String[]{"reference"});
        final float[] delta = new float[1];
        op.getTargetProduct().getBand(WetSnowMappingOp.DELTA_DB_BAND_NAME)
                .readPixels(0, 0, 1, 1, delta, ProgressMonitor.NULL);
        assertEquals(-4.0, delta[0], 1e-4);
    }

    /** Zero fill and infinite values that no no-data value declares are no-data, not a strong backscatter drop. */
    @Test
    public void testUndeclaredZeroAndInfinity() throws Exception {
        final float ref = (float) REFERENCE_LINEAR;
        final float inf = Float.POSITIVE_INFINITY;
        final Product srcProduct = TestUtils.createProduct("GRD", 5, 1);
        addIntensityBand(srcProduct, "Sigma0_VV_now", 5, 1, new float[]{0f, inf, ref, ref, ref});
        addIntensityBand(srcProduct, "Sigma0_VV_ref1", 5, 1, new float[]{ref, ref, inf, 0f, 0f});
        addIntensityBand(srcProduct, "Sigma0_VV_ref2", 5, 1, new float[]{ref, ref, ref, ref, inf});
        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);
        NullParameter.set(op, "sourceBandName"); // what the parameter dialogs hand over for an empty field
        op.setParameter("referenceBandNames", new String[]{"Sigma0_VV_ref1", "Sigma0_VV_ref2"});
        final Band classBand = op.getTargetProduct().getBand(WetSnowMappingOp.CLASS_BAND_NAME);
        final int[] expected = {-1, -1, 0, 0, -1};
        for (int x = 0; x < expected.length; x++) {
            assertEquals("x=" + x, expected[x], readIntPixel(classBand, x, 0));
        }
    }

    /** Ratio bands and dB versions beside the source do not stop the automatic selection. Negative is no-data. */
    @Test
    public void testAutoDetectIgnoresRatioAndDbVersions() throws Exception {
        final Product srcProduct = TestUtils.createProduct("GRD", 2, 1);
        addIntensityBand(srcProduct, "Sigma0_VH_div_Sigma0_VV", 2, 1, constant(2, 0.1f));
        addIntensityBand(srcProduct, "Sigma0_VV_now", 2, 1, new float[]{0.001f, -0.001f});
        addFloatBand(srcProduct, "Sigma0_VV_now_db", Unit.INTENSITY_DB, 2, 1, constant(2, -30f));
        addIntensityBand(srcProduct, "Sigma0_VV_ref", 2, 1, constant(2, 0.01f));
        addFloatBand(srcProduct, "Sigma0_VV_ref_db", Unit.INTENSITY_DB, 2, 1, constant(2, -20f));
        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("referenceBandNames", new String[]{"Sigma0_VV_ref"});
        final Band classBand = op.getTargetProduct().getBand(WetSnowMappingOp.CLASS_BAND_NAME);
        assertEquals(1, readIntPixel(classBand, 0, 0));
        assertEquals(-1, readIntPixel(classBand, 1, 0));
    }

    @Test
    public void testRejectsReferenceOfAnotherPolarization() {
        final Product srcProduct = TestUtils.createProduct("GRD", 1, 1);
        addIntensityBand(srcProduct, "Sigma0_VV_now", 1, 1, constant(1, 0.01f));
        addIntensityBand(srcProduct, "Sigma0_VH_ref", 1, 1, constant(1, 0.01f));
        final WetSnowMappingOp op = new WetSnowMappingOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("referenceBandNames", new String[]{"Sigma0_VH_ref"});
        try {
            op.getTargetProduct();
            fail("VV against VH");
        } catch (OperatorException e) {
            // expected
        }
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
