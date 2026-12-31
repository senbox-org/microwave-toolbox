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
package eu.esa.sar.fex.gpf.ice;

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
 * Unit/integration tests for {@link SeaIceClassificationOp}, covering
 * test-plan item 4 of {@code docs/Sea-Ice-Classification-Op-Spec.md} §7
 * (item 5, the real-scene-vs-ice-chart comparison, needs external data and
 * is not run here).
 * <p>
 * All scenarios omit an incidence-angle band and a GLCM Contrast band
 * deliberately, to exercise the documented graceful-degradation path
 * (normalization/texture auto-disable with a warning rather than failing)
 * instead of fabricating a synthetic tie-point grid.
 */
public class TestSeaIceClassificationOp {

    @Test
    public void testSpiCreatesOperator() {
        final SeaIceClassificationOp op = (SeaIceClassificationOp) new SeaIceClassificationOp.Spi().createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = SeaIceClassificationOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Sea-Ice-Classification", md.alias());
    }

    @Test
    public void testRequiresCrossPolBand() {
        final Product srcProduct = TestUtils.createProduct("GRD", 4, 4);
        addDbBand(srcProduct, "Sigma0_HH", 4, 4, constant(16, -18f));

        final SeaIceClassificationOp op = new SeaIceClassificationOp();
        op.setSourceProduct(srcProduct);

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException when no cross-pol band is present");
        } catch (OperatorException e) {
            // expected
        }
    }

    /**
     * Three zones, no incidence-angle/texture bands: open water (rows 0-1),
     * level ice (rows 2-3), deformed ice (rows 4-5).
     */
    @Test
    public void testThreeZoneClassification() throws Exception {
        final int w = 6, h = 6;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        final float[] hh = new float[w * h];
        final float[] hv = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                final int idx = y * w + x;
                if (y <= 1) {
                    hh[idx] = -18f; // open water
                    hv[idx] = -26f;
                } else if (y <= 3) {
                    hh[idx] = -14f; // level ice
                    hv[idx] = -20f;
                } else {
                    hh[idx] = -8f; // deformed ice
                    hv[idx] = -10f;
                }
            }
        }
        addDbBand(srcProduct, "Sigma0_HH", w, h, hh);
        addDbBand(srcProduct, "Sigma0_HV", w, h, hv);

        final SeaIceClassificationOp op = new SeaIceClassificationOp();
        op.setSourceProduct(srcProduct);

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(SeaIceClassificationOp.ICE_CLASS_BAND_NAME);
        assertNotNull(classBand);

        assertEquals(IceClassificationRules.OPEN_WATER, readIntPixel(classBand, 2, 0));
        assertEquals(IceClassificationRules.LEVEL_ICE, readIntPixel(classBand, 2, 2));
        assertEquals(IceClassificationRules.DEFORMED_ICE, readIntPixel(classBand, 2, 4));
    }

    @Test
    public void testLowWindReassignsOpenWaterToAmbiguous() throws Exception {
        final int w = 4, h = 2;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        addDbBand(srcProduct, "Sigma0_HH", w, h, constant(w * h, -18f)); // open-water-like everywhere
        addDbBand(srcProduct, "Sigma0_HV", w, h, constant(w * h, -26f));

        final float[] wind = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                wind[y * w + x] = (x < 2) ? 1.0f : 5.0f; // low wind on the left half, calm-but-windy on the right
            }
        }
        final Band windBand = new Band("wind_speed", ProductData.TYPE_FLOAT32, w, h);
        windBand.setUnit(Unit.METERS_PER_DAY); // unit irrelevant to the operator; it just reads the raw sample
        srcProduct.addBand(windBand);
        windBand.setData(ProductData.createInstance(wind));

        final SeaIceClassificationOp op = new SeaIceClassificationOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("windSpeedBandName", "wind_speed");

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(SeaIceClassificationOp.ICE_CLASS_BAND_NAME);

        assertEquals("low-wind side must be reassigned ambiguous",
                IceClassificationRules.AMBIGUOUS_LOW_WIND, readIntPixel(classBand, 0, 0));
        assertEquals("higher-wind side must stay open water",
                IceClassificationRules.OPEN_WATER, readIntPixel(classBand, 3, 0));
    }

    /**
     * A no-data HH pixel (the standard SAR border/invalid-region fill
     * value) must come out as CLASS_NO_DATA, not silently floor to ~-100dB
     * and read as maximal-confidence open water (confirmed by hand-tracing
     * the actual default thresholds/formula in the adversarial review).
     */
    @Test
    public void testNoDataPixelIsExcludedNotMisclassified() throws Exception {
        final int w = 4, h = 4;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        final float[] hh = constant(w * h, -8f); // otherwise all "deformed ice"
        final float[] hv = constant(w * h, -10f);
        final Band hhBand = addDbBand(srcProduct, "Sigma0_HH", w, h, hh);
        addDbBand(srcProduct, "Sigma0_HV", w, h, hv);

        hhBand.setNoDataValue(-9999.0);
        hhBand.setNoDataValueUsed(true);
        hh[0] = -9999f;
        hhBand.setData(ProductData.createInstance(hh));

        final SeaIceClassificationOp op = new SeaIceClassificationOp();
        op.setSourceProduct(srcProduct);

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(SeaIceClassificationOp.ICE_CLASS_BAND_NAME);

        assertEquals("a no-data HH pixel must come out as CLASS_NO_DATA, not a confident classification",
                SeaIceClassificationOp.CLASS_NO_DATA, readIntPixel(classBand, 0, 0));
        assertEquals("a genuinely valid deformed-ice pixel elsewhere must be unaffected",
                IceClassificationRules.DEFORMED_ICE, readIntPixel(classBand, 2, 2));
    }

    /**
     * Terrain-corrected/geocoded products (an extremely common "ready to
     * classify" input) carry incidence angle as a full-resolution Band
     * (e.g. "incidenceAngleFromEllipsoid"), not the "incident_angle"
     * tie-point grid OperatorUtils.getIncidenceAngle looks for. Without the
     * Band-name fallback, normalization silently disabled itself here with
     * only a log warning.
     */
    @Test
    public void testIncidenceAngleFallsBackToTerrainCorrectionBandName() throws Exception {
        final int w = 2, h = 1;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addDbBand(srcProduct, "Sigma0_HH", w, h, constant(w * h, -18f));
        addDbBand(srcProduct, "Sigma0_HV", w, h, constant(w * h, -26f));

        final Band incidenceAngleBand = new Band("incidenceAngleFromEllipsoid", ProductData.TYPE_FLOAT32, w, h);
        incidenceAngleBand.setUnit(Unit.DEGREES);
        srcProduct.addBand(incidenceAngleBand);
        incidenceAngleBand.setData(ProductData.createInstance(new float[]{40f, 40f}));

        final SeaIceClassificationOp op = new SeaIceClassificationOp();
        op.setSourceProduct(srcProduct);

        final Product target = op.getTargetProduct();
        // Normalization only stays active (and these diagnostic bands only get added) if the
        // Band-name fallback found "incidenceAngleFromEllipsoid" — without it, normalization
        // silently disables and neither band would exist.
        assertNotNull("incidence-angle normalization must have found the terrain-correction band",
                target.getBand(SeaIceClassificationOp.CO_POL_NORMALIZED_BAND_NAME));
        assertNotNull(target.getBand(SeaIceClassificationOp.CROSS_POL_NORMALIZED_BAND_NAME));
    }

    /** Undeclared NaN must be no-data, not level ice; amplitude dB is half the intensity dB. */
    @Test
    public void testUndeclaredNaNAndAmplitudeDb() throws Exception {
        final int w = 3, h = 1;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addDbBand(srcProduct, "Amplitude_HH", w, h, new float[]{Float.NaN, -9f, -4f}).setUnit(Unit.AMPLITUDE_DB);
        addDbBand(srcProduct, "Amplitude_HV", w, h, new float[]{-10f, -13f, -5f}).setUnit(Unit.AMPLITUDE_DB);

        final SeaIceClassificationOp op = new SeaIceClassificationOp();
        op.setSourceProduct(srcProduct);
        final Band classBand = op.getTargetProduct().getBand(SeaIceClassificationOp.ICE_CLASS_BAND_NAME);
        assertEquals(SeaIceClassificationOp.CLASS_NO_DATA, readIntPixel(classBand, 0, 0));
        assertEquals(IceClassificationRules.OPEN_WATER, readIntPixel(classBand, 1, 0));   // -18 / -26 dB
        assertEquals(IceClassificationRules.DEFORMED_ICE, readIntPixel(classBand, 2, 0)); // -8 / -10 dB
    }

    /** Angles outside [0, 90) and infinite samples are no-data; a missing wind speed or contrast is only ignored. */
    @Test
    public void testUnusableAuxiliaryValues() throws Exception {
        final int w = 6, h = 1;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addDbBand(srcProduct, "Sigma0_HH", w, h, new float[]{-18f, -18f, -18f, -18f, Float.NEGATIVE_INFINITY, -18f});
        addDbBand(srcProduct, "Sigma0_HV", w, h, constant(w, -26f));
        addDbBand(srcProduct, "theta", w, h, new float[]{30f, 90f, 120f, Float.NaN, 30f, 30f});
        addDbBand(srcProduct, "wind", w, h, new float[]{Float.NaN, 10f, 10f, 10f, 10f, 1f});
        addDbBand(srcProduct, "Sigma0_HH_Contrast", w, h, constant(w, Float.NaN)).setUnit(Unit.AMPLITUDE + "_none");

        final SeaIceClassificationOp op = new SeaIceClassificationOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("coPolBandName", "Sigma0_HH");
        NullParameter.set(op, "crossPolBandName"); // what the parameter dialogs hand over for empty fields
        NullParameter.set(op, "textureBandPrefix");
        op.setParameter("incidenceAngleBandName", "theta");
        op.setParameter("windSpeedBandName", "wind");
        op.setParameter("useTextureFeatures", true);
        op.setParameter("contrastOpenWaterMax", 5.0);
        final Band classBand = op.getTargetProduct().getBand(SeaIceClassificationOp.ICE_CLASS_BAND_NAME);
        assertEquals(IceClassificationRules.OPEN_WATER, readIntPixel(classBand, 0, 0));
        for (int x = 1; x <= 4; x++) {
            assertEquals("x=" + x, SeaIceClassificationOp.CLASS_NO_DATA, readIntPixel(classBand, x, 0));
        }
        assertEquals("low wind", 3, readIntPixel(classBand, 5, 0));
    }

    @Test
    public void testUndeclaredZeroFillIsNoData() throws Exception {
        final Product srcProduct = TestUtils.createProduct("GRD", 2, 1);
        addDbBand(srcProduct, "Sigma0_HH", 2, 1, new float[]{0f, 0.01f}).setUnit(Unit.INTENSITY);
        addDbBand(srcProduct, "Sigma0_HV", 2, 1, new float[]{0f, 0f}).setUnit(Unit.INTENSITY);
        final SeaIceClassificationOp op = new SeaIceClassificationOp();
        op.setSourceProduct(srcProduct);
        final Band classBand = op.getTargetProduct().getBand(SeaIceClassificationOp.ICE_CLASS_BAND_NAME);
        assertEquals(-1, readIntPixel(classBand, 0, 0));
        assertEquals("cross-pol below the noise", IceClassificationRules.OPEN_WATER, readIntPixel(classBand, 1, 0));
    }

    @Test
    public void testRejectsInvalidReferenceAngle() {
        for (final double angle : new double[]{90.0, -1.0, Double.NaN}) {
            final Product srcProduct = TestUtils.createProduct("GRD", 1, 1);
            addDbBand(srcProduct, "Sigma0_HH", 1, 1, constant(1, -18f));
            addDbBand(srcProduct, "Sigma0_HV", 1, 1, constant(1, -26f));
            final SeaIceClassificationOp op = new SeaIceClassificationOp();
            op.setSourceProduct(srcProduct);
            op.setParameter("referenceIncidenceAngle", angle);
            try {
                op.getTargetProduct();
                fail("angle " + angle);
            } catch (OperatorException e) {
                // expected
            }
        }
    }

    private static Band addDbBand(final Product product, final String name, final int w, final int h,
                                   final float[] data) {
        final Band band = new Band(name, ProductData.TYPE_FLOAT32, w, h);
        band.setUnit(Unit.INTENSITY_DB);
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
