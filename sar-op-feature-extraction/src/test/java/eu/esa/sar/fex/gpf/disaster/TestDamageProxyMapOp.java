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
package eu.esa.sar.fex.gpf.disaster;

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
 * Unit/integration tests for {@link DamageProxyMapOp}, covering test-plan
 * item 4 of {@code docs/Damage-Proxy-Map-Op-Spec.md} §7 (item 5, the real
 * disaster-pair comparison, needs external data and is not run here).
 */
public class TestDamageProxyMapOp {

    @Test
    public void testSpiCreatesOperator() {
        final DamageProxyMapOp op = (DamageProxyMapOp) new DamageProxyMapOp.Spi().createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = DamageProxyMapOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Damage-Proxy-Map", md.alias());
    }

    @Test
    public void testRequiresAtLeastTwoCoherenceBands() {
        final Product srcProduct = TestUtils.createProduct("GRD", 4, 4);
        addCohBand(srcProduct, "coh_IW1_VV_01Jan2023_01Feb2023", 4, 4, constant(16, 0.5f));

        final DamageProxyMapOp op = new DamageProxyMapOp();
        op.setSourceProduct(srcProduct);

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException with only one coherence band");
        } catch (OperatorException e) {
            // expected
        }
    }

    /**
     * 8x8 synthetic scene: a "collapsed block" (3x3, coherence 0.8->0.2,
     * amplitude +8 dB) that must be flagged likely damage; an unperturbed
     * background that must stay no-damage; and an unperturbed "vegetation"
     * region seeded at gammaPreMean=0.25 (below the default
     * minPreCoherence=0.3) that must show confidence=0 without becoming a
     * false positive (its score is also genuinely ~0 since nothing changed
     * there).
     */
    @Test
    public void testSyntheticUrbanDamageScene() throws Exception {
        final int w = 8, h = 8;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        final float[] cohCo = new float[w * h];
        final float[] ampPre = new float[w * h];
        final float[] ampCo = new float[w * h];

        final double collapsedAmpCo = 0.01 * Math.pow(10.0, 8.0 / 10.0); // +8 dB in intensity (power) terms

        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                final int idx = y * w + x;
                final boolean isCollapsed = x >= 2 && x <= 4 && y >= 2 && y <= 4;
                final boolean isVegetation = y >= 6;

                ampPre[idx] = 0.01f;
                if (isCollapsed) {
                    cohCo[idx] = 0.2f; // dropped from the 0.8 baseline below
                    ampCo[idx] = (float) collapsedAmpCo;
                } else if (isVegetation) {
                    cohCo[idx] = 0.25f; // unperturbed, but the baseline below is also 0.25 < minPreCoherence
                    ampCo[idx] = 0.01f;
                } else {
                    cohCo[idx] = 0.8f; // unperturbed urban background
                    ampCo[idx] = 0.01f;
                }
            }
        }

        // The pre-event baseline coherence must match cohCo's per-zone value
        // wherever nothing actually changed, and be set per-pixel here since
        // the vegetation zone needs its OWN (low) baseline rather than the
        // collapsed-block/background 0.8 used elsewhere.
        final float[] cohPreBaseline = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                final int idx = y * w + x;
                cohPreBaseline[idx] = (y >= 6) ? 0.25f : 0.8f;
            }
        }

        // Pre-event baseline pair (01Jan2023 -> 01Feb2023) and co-event pair
        // (01Feb2023 -> 15Mar2023), sharing 01Feb2023 as the common
        // last-pre-event reference date.
        addCohBand(srcProduct, "coh_IW1_VV_01Jan2023_01Feb2023", w, h, cohPreBaseline);
        addCohBand(srcProduct, "coh_IW1_VV_01Feb2023_15Mar2023", w, h, cohCo);

        addAmpBand(srcProduct, "Sigma0_VV_01Feb2023", w, h, ampPre);
        addAmpBand(srcProduct, "Sigma0_VV_15Mar2023", w, h, ampCo);

        final DamageProxyMapOp op = new DamageProxyMapOp();
        op.setSourceProduct(srcProduct);

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(DamageProxyMapOp.DPM_CLASS_BAND_NAME);
        final Band confidenceBand = target.getBand(DamageProxyMapOp.DPM_CONFIDENCE_BAND_NAME);
        assertNotNull(classBand);
        assertNotNull(confidenceBand);

        assertEquals("collapsed block must be classified likely damage",
                DamageProxyMapOp.CLASS_LIKELY_DAMAGE, readIntPixel(classBand, 3, 3));
        assertEquals("unperturbed background must be classified no damage",
                DamageProxyMapOp.CLASS_NO_DAMAGE, readIntPixel(classBand, 0, 0));
        assertEquals("unperturbed vegetation must be classified no damage (no real change occurred)",
                DamageProxyMapOp.CLASS_NO_DAMAGE, readIntPixel(classBand, 0, 6));
        assertEquals("vegetation's low pre-event baseline coherence must drive confidence to 0",
                0, readIntPixel(confidenceBand, 0, 6));
        assertEquals("unperturbed background must be confident",
                1, readIntPixel(confidenceBand, 0, 0));
    }

    @Test
    public void testRejectsMoreThanTwoPairsWithoutEventDate() {
        final int w = 2, h = 2;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        addCohBand(srcProduct, "coh_IW1_VV_01Jan2023_01Feb2023", w, h, constant(w * h, 0.8f));
        addCohBand(srcProduct, "coh_IW1_VV_01Feb2023_15Mar2023", w, h, constant(w * h, 0.3f));
        addCohBand(srcProduct, "coh_IW1_VV_01Feb2023_20Apr2023", w, h, constant(w * h, 0.3f));
        addAmpBand(srcProduct, "Sigma0_VV_01Feb2023", w, h, constant(w * h, 0.01f));
        addAmpBand(srcProduct, "Sigma0_VV_20Apr2023", w, h, constant(w * h, 0.01f));

        final DamageProxyMapOp op = new DamageProxyMapOp();
        op.setSourceProduct(srcProduct);

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException: auto-selection is ambiguous with more than 2 coherence pairs");
        } catch (OperatorException e) {
            // expected
        }
    }

    @Test
    public void testAmbiguousPolarizationRequiresExplicitParameter() {
        final int w = 2, h = 2;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);
        // Coherence band name carries no polarization token, so auto-detection returns "".
        addCohBand(srcProduct, "coh_IW1_01Jan2023_01Feb2023", w, h, constant(w * h, 0.8f));
        addCohBand(srcProduct, "coh_IW1_01Feb2023_15Mar2023", w, h, constant(w * h, 0.2f));
        // Two calibrated amplitude candidates for the same date, no polarization filter possible.
        addAmpBand(srcProduct, "Sigma0_VV_01Feb2023", w, h, constant(w * h, 0.01f));
        addAmpBand(srcProduct, "Sigma0_VH_01Feb2023", w, h, constant(w * h, 0.001f));
        addAmpBand(srcProduct, "Sigma0_VV_15Mar2023", w, h, constant(w * h, 0.01f));
        addAmpBand(srcProduct, "Sigma0_VH_15Mar2023", w, h, constant(w * h, 0.001f));

        final DamageProxyMapOp op = new DamageProxyMapOp();
        op.setSourceProduct(srcProduct);

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException: ambiguous amplitude band without a detectable polarization");
        } catch (OperatorException e) {
            // expected
        }

        // Setting coPolarization explicitly resolves the ambiguity.
        final DamageProxyMapOp op2 = new DamageProxyMapOp();
        op2.setSourceProduct(srcProduct);
        op2.setParameter("coPolarization", "vv");
        assertNotNull(op2.getTargetProduct());
    }

    /**
     * A no-data co-event coherence pixel against a VALID pre-event baseline
     * (an asymmetric, realistic no-data pattern — each coherence pair has
     * its own per-pair decorrelation-estimation window) must come out as
     * CLASS_NO_DATA, not a spurious "likely damage" — the exact failure
     * mode the adversarial review traced through the math by hand.
     */
    @Test
    public void testNoDataCoEventPixelIsExcludedNotMisclassified() throws Exception {
        final int w = 2, h = 2;
        final Product srcProduct = TestUtils.createProduct("GRD", w, h);

        final float[] cohPre = constant(w * h, 0.8f);
        final float[] cohCo = constant(w * h, 0.8f); // unperturbed everywhere except pixel 0
        final Band coCohBand = addCohBand(srcProduct, "coh_IW1_VV_01Jan2023_01Feb2023", w, h, cohPre);
        final Band coEventCohBand = addCohBand(srcProduct, "coh_IW1_VV_01Feb2023_15Mar2023", w, h, cohCo);
        addAmpBand(srcProduct, "Sigma0_VV_01Feb2023", w, h, constant(w * h, 0.01f));
        addAmpBand(srcProduct, "Sigma0_VV_15Mar2023", w, h, constant(w * h, 0.01f));

        coEventCohBand.setNoDataValue(0.0);
        coEventCohBand.setNoDataValueUsed(true);
        cohCo[0] = 0.0f; // pixel (0,0): no-data in the co-event pair only, valid (0.8) in the baseline
        coEventCohBand.setData(ProductData.createInstance(cohCo));

        final DamageProxyMapOp op = new DamageProxyMapOp();
        op.setSourceProduct(srcProduct);

        final Product target = op.getTargetProduct();
        final Band classBand = target.getBand(DamageProxyMapOp.DPM_CLASS_BAND_NAME);

        assertEquals("a no-data co-event coherence pixel must come out as CLASS_NO_DATA, "
                        + "not a false 'likely damage' from an apparent full-scale coherence drop",
                DamageProxyMapOp.CLASS_NO_DATA, readIntPixel(classBand, 0, 0));
        assertEquals("an unaffected pixel elsewhere must classify normally",
                DamageProxyMapOp.CLASS_NO_DAMAGE, readIntPixel(classBand, 1, 1));
    }

    /** Undeclared NaN in the co-event coherence must be no-data, not "no damage". */
    @Test
    public void testUndeclaredNaNIsNoData() throws Exception {
        final Product srcProduct = TestUtils.createProduct("GRD", 2, 1);
        addCohBand(srcProduct, "coh_IW1_VV_01Jan2023_01Feb2023", 2, 1, constant(2, 0.8f));
        addCohBand(srcProduct, "coh_IW1_VV_01Feb2023_15Mar2023", 2, 1, new float[]{Float.NaN, 0.8f});
        addAmpBand(srcProduct, "Sigma0_VV_01Feb2023", 2, 1, constant(2, 0.01f));
        addAmpBand(srcProduct, "Sigma0_VV_15Mar2023", 2, 1, constant(2, 0.01f));

        final DamageProxyMapOp op = new DamageProxyMapOp();
        op.setSourceProduct(srcProduct);
        final Product target = op.getTargetProduct();
        assertEquals(DamageProxyMapOp.CLASS_NO_DATA,
                readIntPixel(target.getBand(DamageProxyMapOp.DPM_CLASS_BAND_NAME), 0, 0));
        assertEquals(-1, readIntPixel(target.getBand(DamageProxyMapOp.DPM_CONFIDENCE_BAND_NAME), 0, 0));
        assertEquals(DamageProxyMapOp.CLASS_NO_DAMAGE,
                readIntPixel(target.getBand(DamageProxyMapOp.DPM_CLASS_BAND_NAME), 1, 0));
    }

    /** With coherence of two polarizations for the same dates, the polarization parameter selects the pairs. */
    @Test
    public void testPolarizationSelectsCoherence() throws Exception {
        final Product srcProduct = TestUtils.createProduct("GRD", 1, 1);
        addCohBand(srcProduct, "coh_IW1_VH_01Jan2023_01Feb2023", 1, 1, constant(1, 0.5f));
        addCohBand(srcProduct, "coh_IW1_VV_01Jan2023_01Feb2023", 1, 1, constant(1, 0.8f));
        addCohBand(srcProduct, "coh_IW1_VH_01Feb2023_15Mar2023", 1, 1, constant(1, 0.5f));
        addCohBand(srcProduct, "coh_IW1_VV_01Feb2023_15Mar2023", 1, 1, constant(1, 0.2f));
        addAmpBand(srcProduct, "Sigma0_VV_01Feb2023", 1, 1, constant(1, 0.01f));
        addAmpBand(srcProduct, "Sigma0_VV_15Mar2023", 1, 1, constant(1, 0.01f));

        final DamageProxyMapOp op = new DamageProxyMapOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("eventDate", "2023-03-01");
        op.setParameter("coPolarization", "VV");
        final float[] loss = new float[1];
        op.getTargetProduct().getBand(DamageProxyMapOp.COHERENCE_LOSS_BAND_NAME)
                .readPixels(0, 0, 1, 1, loss, ProgressMonitor.NULL);
        assertEquals(0.75, loss[0], 1e-5);
    }

    private static Product createStack(final String... coherenceNames) {
        final Product srcProduct = TestUtils.createProduct("GRD", 1, 1);
        for (final String name : coherenceNames) {
            addCohBand(srcProduct, name, 1, 1, constant(1, 0.8f));
        }
        return srcProduct;
    }

    private static float readAmplitudeChange(final DamageProxyMapOp op) throws Exception {
        final float[] change = new float[1];
        op.getTargetProduct().getBand(DamageProxyMapOp.AMPLITUDE_CHANGE_DB_BAND_NAME)
                .readPixels(0, 0, 1, 1, change, ProgressMonitor.NULL);
        return change[0];
    }

    /** InterferogramOp adds an intensity band per pair, whose name contains both dates. It comes first here. */
    @Test
    public void testInterferogramIntensityIsNoAmplitude() throws Exception {
        final Product srcProduct = createStack("coh_IW1_VV_01Jan2023_01Feb2023", "coh_IW1_VV_01Feb2023_15Mar2023");
        addAmpBand(srcProduct, "Intensity_ifg_IW1_VV_01Feb2023_15Mar2023", 1, 1, constant(1, 7f));
        addAmpBand(srcProduct, "Intensity_IW1_VV_01Feb2023", 1, 1, constant(1, 0.01f));
        addAmpBand(srcProduct, "Intensity_IW1_VV_15Mar2023", 1, 1, constant(1, 0.1f));
        final DamageProxyMapOp op = new DamageProxyMapOp();
        op.setSourceProduct(srcProduct);
        NullParameter.set(op, "eventDate"); // what the parameter dialogs hand over for empty fields
        NullParameter.set(op, "coPolarization");
        assertEquals(10.0, readAmplitudeChange(op), 1e-3);
    }

    @Test
    public void testAmplitudeWithoutPolarizationInTheName() throws Exception {
        final Product srcProduct = createStack("coh_IW1_VV_01Jan2023_01Feb2023", "coh_IW1_VV_01Feb2023_15Mar2023");
        addAmpBand(srcProduct, "Sigma0_01Feb2023", 1, 1, constant(1, 0.01f));
        addAmpBand(srcProduct, "Sigma0_15Mar2023", 1, 1, constant(1, 0.1f));
        final DamageProxyMapOp op = new DamageProxyMapOp();
        op.setSourceProduct(srcProduct);
        assertEquals(10.0, readAmplitudeChange(op), 1e-3);
    }

    @Test
    public void testNamesWithPrefix() throws Exception {
        final Product srcProduct = createStack("coh_IW1_VV_01Jan2023_01Feb2023", "coh_IW1_VV_01Feb2023_15Mar2023");
        addAmpBand(srcProduct, "pre_Sigma0_VV_01Feb2023", 1, 1, constant(1, 0.01f));
        addAmpBand(srcProduct, "post_Sigma0_VV_15Mar2023", 1, 1, constant(1, 0.1f));
        final DamageProxyMapOp op = new DamageProxyMapOp();
        op.setSourceProduct(srcProduct);
        assertEquals(10.0, readAmplitudeChange(op), 1e-3);
    }

    @Test
    public void testRejectsDifferentQuantities() {
        final Product srcProduct = createStack("coh_IW1_VV_01Jan2023_01Feb2023", "coh_IW1_VV_01Feb2023_15Mar2023");
        addAmpBand(srcProduct, "Sigma0_VV_01Feb2023", 1, 1, constant(1, 0.01f));
        addAmpBand(srcProduct, "Gamma0_VV_15Mar2023", 1, 1, constant(1, 0.1f));
        final DamageProxyMapOp op = new DamageProxyMapOp();
        op.setSourceProduct(srcProduct);
        try {
            op.getTargetProduct();
            fail("Sigma0 against Gamma0");
        } catch (OperatorException e) {
            // expected
        }
    }

    private static Band addCohBand(final Product product, final String name, final int w, final int h,
                                    final float[] data) {
        final Band band = new Band(name, ProductData.TYPE_FLOAT32, w, h);
        band.setUnit(Unit.COHERENCE);
        product.addBand(band);
        band.setData(ProductData.createInstance(data));
        return band;
    }

    private static Band addAmpBand(final Product product, final String name, final int w, final int h,
                                    final float[] data) {
        final Band band = new Band(name, ProductData.TYPE_FLOAT32, w, h);
        band.setUnit(Unit.INTENSITY);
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
