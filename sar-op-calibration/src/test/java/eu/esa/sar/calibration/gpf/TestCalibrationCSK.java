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
package eu.esa.sar.calibration.gpf;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ProcessorTest;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Calibration tests for COSMO-SkyMed. Guards against regressions where the polarisation
 * filter in BaseCalibrator silently drops all bands when band names don't end in a
 * recognisable pol suffix (e.g. older CSK readers wrote "i_1"/"Amplitude_1").
 */
public class TestCalibrationCSK extends ProcessorTest {

    private final static OperatorSpi spi = new CalibrationOp.Spi();

    // first generation: the calibration formula's reference values are in the product
    private final static File inputCSK_SCS = new File(TestData.inputSAR
            + "Cosmo/level1B/hdf5/EL20100624_102783_1129476.6.2/CSKS2_SCS_B_S2_01_VV_RA_SF_20100623045532_20100623045540.h5");
    // second generation (CSG): no reference slant range / incidence angle / root rescaling factor
    private final static File inputCSG_SCS = new File(TestData.inputSAR
            + "Cosmo/STRIPMAP/HH_Level_1A_hdf5/CSG_SSAR1_SCS_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.h5");

    private final static File inputCSG_SC1 = new File(TestData.inputSAR
            + "Cosmo/SCANSAR-1/HH_Level_1B_hdf5/CSG_SSAR1_DGM_B_0301_SC1_001_HH_RA_F_20200923102555_20200923102610_1_F_41N_Z18_N00.h5");

    /**
     * Per-class product cache. Read-only tests reuse a single loaded copy
     * of the HDF5 (the load is expensive). The band-rename regression test
     * intentionally bypasses this cache — see {@link #testCSK_bandsWithCounterSuffix_polFilterShouldNotDropAll}.
     */
    private static final Map<String, Product> PRODUCT_CACHE = new ConcurrentHashMap<>();

    private static Product loadCached(final File file) throws Exception {
        final String key = file.getAbsolutePath();
        Product p = PRODUCT_CACHE.get(key);
        if (p == null) {
            p = TestUtils.readSourceProduct(file);
            PRODUCT_CACHE.put(key, p);
        }
        return p;
    }

    @AfterClass
    public static void disposeCachedProducts() {
        for (Product p : PRODUCT_CACHE.values()) {
            if (p != null) {
                p.dispose();
            }
        }
        PRODUCT_CACHE.clear();
    }

    @Before
    public void setUp() {
        assumeTrue(inputCSK_SCS + " not found", inputCSK_SCS.exists());
        assumeTrue(inputCSG_SCS + " not found", inputCSG_SCS.exists());
    }

    @Test
    @STTM("SNAP-4161")
    public void testCSK_noPolarizationSelected() throws Exception {
        final Product srcProduct = loadCached(inputCSK_SCS);
        final CalibrationOp op = (CalibrationOp) spi.createOperator();
        op.setSourceProduct(srcProduct);

        final Product tgt = op.getTargetProduct();
        assertNotNull(tgt);
        assertTrue(tgt.getNumBands() > 0);
        assertFiniteSigma0(tgt);
    }

    /** CSG calibration produced Inf on every pixel (99999^199998 from missing reference values). */
    @Test
    @STTM("SNAP-4412")
    public void testCSG_sigma0IsTheSquaredAmplitude() throws Exception {
        final double[] mean = assertCSGSigma0(inputCSG_SCS, 1.0);
        assertTrue("sigma0 " + mean[0] + " dB", mean[0] > -20 && mean[0] < 0);
    }

    /** Its rescaling factor is not 1: ignoring it makes sigma0 52 dB too low. */
    @Test
    @STTM("SNAP-4412")
    public void testCSG_rescalingFactorIsApplied() throws Exception {
        assumeTrue(inputCSG_SC1 + " not found", inputCSG_SC1.exists());
        final double[] mean = assertCSGSigma0(inputCSG_SC1, 0.0023942011051863994);
        assertTrue("sigma0 " + mean[0] + " dB", mean[0] > -25 && mean[0] < 5);
    }

    private static double[] assertCSGSigma0(final File file, final double rescalingFactor) throws Exception {
        final Product srcProduct = loadCached(file);
        final CalibrationOp op = (CalibrationOp) spi.createOperator();
        op.setSourceProduct(srcProduct);
        final Product tgt = op.getTargetProduct();
        assertFiniteSigma0(tgt);

        final int w = 64, h = 64, x0 = tgt.getSceneRasterWidth() / 2, y0 = tgt.getSceneRasterHeight() / 2;
        final float[] sigma0 = new float[w * h], a = new float[w * h], b = new float[w * h];
        tgt.getBandAt(0).readPixels(x0, y0, w, h, sigma0);
        final boolean complex = srcProduct.getBandAt(0).getName().startsWith("i_");
        srcProduct.getBandAt(0).readPixels(x0, y0, w, h, a);
        if (complex) {
            srcProduct.getBandAt(1).readPixels(x0, y0, w, h, b);
        }
        double sum = 0;
        for (int k = 0; k < sigma0.length; k++) {
            final double expected = ((double) a[k] * a[k] + (double) b[k] * b[k]) / (rescalingFactor * rescalingFactor);
            assertEquals(expected, sigma0[k], 1e-5 * expected + 1e-12);
            sum += sigma0[k];
        }
        return new double[]{10 * Math.log10(sum / sigma0.length)};
    }

    private static void assertFiniteSigma0(final Product tgt) {
        final Band band = tgt.getBandAt(0);
        final int w = Math.min(64, band.getRasterWidth()), h = Math.min(64, band.getRasterHeight());
        final float[] px = band.getSourceImage().getData(new java.awt.Rectangle(
                band.getRasterWidth() / 2, band.getRasterHeight() / 2, w, h)).getSamples(
                band.getRasterWidth() / 2, band.getRasterHeight() / 2, w, h, 0, new float[w * h]);
        int positive = 0;
        for (float v : px) {
            assertTrue(band.getName() + " not finite: " + v, Float.isFinite(v));
            if (v > 0) {
                positive++;
            }
        }
        assertTrue("no positive sigma0 in " + band.getName(), positive > 0);
    }

    @Test
    @STTM("SNAP-4161")
    public void testCSK_withPolarizationSelected() throws Exception {
        final Product srcProduct = loadCached(inputCSK_SCS);
        final CalibrationOp op = (CalibrationOp) spi.createOperator();
        op.setSourceProduct(srcProduct);
        op.setParameter("selectedPolarisations", new String[]{"VV"});

        final Product tgt = op.getTargetProduct();
        assertNotNull(tgt);
        assertTrue("target empty when pol=VV selected on CSK", tgt.getNumBands() > 0);
    }

    /**
     * Regression guard: simulates an older CSK reader output where bands had a numeric
     * suffix ("i_1"/"q_1") instead of "_HH". BaseCalibrator's previous
     * substring-after-last-underscore pol extraction returned "1", which never matched
     * the user's selected polarisation — so every band was filtered out and the target
     * product came back empty. The pol filter must fall back to abstracted metadata.
     *
     * <p>This test MUTATES band names via {@code b.setName(...)}, so it MUST NOT use the
     * shared {@link #PRODUCT_CACHE}. It reads its own fresh copy and disposes it via
     * try-with-resources. If you cache here, the renamed bands leak into other tests
     * and they fail in confusing ways.</p>
     */
    @Test
    @STTM("SNAP-4161")
    public void testCSK_bandsWithCounterSuffix_polFilterShouldNotDropAll() throws Exception {
        try (Product srcProduct = TestUtils.readSourceProduct(inputCSK_SCS)) {
            for (Band b : srcProduct.getBands()) {
                final String n = b.getName();
                if (n.startsWith("i_VV")) b.setName("i_1");
                else if (n.startsWith("q_VV")) b.setName("q_1");
                else if (n.startsWith("Amplitude_VV")) b.setName("Amplitude_1");
                else if (n.startsWith("Intensity_VV")) b.setName("Intensity_1");
            }

            final CalibrationOp op = (CalibrationOp) spi.createOperator();
            op.setSourceProduct(srcProduct);
            op.setParameter("selectedPolarisations", new String[]{"VV"});

            final Product tgt = op.getTargetProduct();
            assertNotNull(tgt);
            assertTrue("pol filter wrongly dropped all bands", tgt.getNumBands() > 0);
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void testCSG_scanSarBeta0AndGamma0UseTheProductsIncidenceAngle() throws Exception {
        assumeTrue(inputCSG_SC1 + " not found", inputCSG_SC1.exists());
        try (Product src = TestUtils.readSourceProduct(inputCSG_SC1)) {
            final double w = src.getSceneRasterWidth();
            assertEquals(17.75, src.getTiePointGrid("incident_angle").getPixelDouble(0, 0), 0.01);
            assertEquals(31.39, src.getTiePointGrid("incident_angle").getPixelDouble(w, 0), 0.01);
            final CalibrationOp op = (CalibrationOp) spi.createOperator();
            op.setSourceProduct(src);
            op.setParameter("outputSigmaBand", true);
            op.setParameter("outputBetaBand", true);
            op.setParameter("outputGammaBand", true);
            final Product tgt = op.getTargetProduct();
            final int x = src.getSceneRasterWidth() / 2, y = src.getSceneRasterHeight() / 2;
            final double angle = Math.toRadians(src.getTiePointGrid("incident_angle").getPixelDouble(x, y));
            final float[] sigma = new float[1], beta = new float[1], gamma = new float[1];
            tgt.getBand("Sigma0_HH").readPixels(x, y, 1, 1, sigma);
            tgt.getBand("Beta0_HH").readPixels(x, y, 1, 1, beta);
            tgt.getBand("Gamma0_HH").readPixels(x, y, 1, 1, gamma);
            assertTrue(sigma[0] > 0);
            assertEquals(sigma[0] / Math.sin(angle), beta[0], 1e-3 * beta[0]);
            assertEquals(sigma[0] / Math.cos(angle), gamma[0], 1e-3 * gamma[0]);
        }
    }
}
