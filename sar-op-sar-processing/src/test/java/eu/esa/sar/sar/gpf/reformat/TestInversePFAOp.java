/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 */
package eu.esa.sar.sar.gpf.reformat;

import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class TestInversePFAOp {

    private static final OperatorSpi spi = new InversePFAOp.Spi();

    private static Product buildStubProductWithRadiometric() {
        Product p = buildStubProduct(true, true);
        MetadataElement orig = AbstractMetadata.getOriginalProductMetadata(p);
        MetadataElement sicdRoot = orig.getElement("ProductMetadata")
                .getElement("derivedProducts").getElement("SICD").getElement("SICD");
        MetadataElement radiometric = new MetadataElement("Radiometric");
        TestSICDMetadata.addPoly2d(radiometric, "Sigma0SFPoly",    new double[][]{{1.5e-7}});
        TestSICDMetadata.addPoly2d(radiometric, "BetaZeroSFPoly",  new double[][]{{2.0e-7}});
        TestSICDMetadata.addPoly2d(radiometric, "GammaZeroSFPoly", new double[][]{{2.5e-7}});
        TestSICDMetadata.addPoly2d(radiometric, "RCSSFPoly",       new double[][]{{3.0e-7}});
        sicdRoot.addElement(radiometric);
        return p;
    }

    private static Product buildStubProduct(boolean withSicd, boolean withPfaFlag) {
        Product p = new Product("stub", "SICD", 1024, 1024);

        Band i = p.addBand("i_VV", ProductData.TYPE_FLOAT32);
        i.setUnit(Unit.REAL);
        Band q = p.addBand("q_VV", ProductData.TYPE_FLOAT32);
        q.setUnit(Unit.IMAGINARY);

        MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        if (withPfaFlag) AbstractMetadata.setAttribute(abs, AbstractMetadata.algorithm, "PFA");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.MISSION, "Umbra");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.mds1_tx_rx_polar, "VV");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.range_spacing, 0.5);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.azimuth_spacing, 0.5);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.first_line_time,
                ProductData.UTC.create(new java.util.Date(0), 0));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.last_line_time,
                ProductData.UTC.create(new java.util.Date(10000), 0));

        MetadataElement orig = AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot());
        if (withSicd) {
            MetadataElement productMd = new MetadataElement("ProductMetadata");
            MetadataElement derived = new MetadataElement("derivedProducts");
            MetadataElement sicdContainer = new MetadataElement("SICD");
            sicdContainer.addElement(TestSICDMetadata.buildStubSICD());
            derived.addElement(sicdContainer);
            productMd.addElement(derived);
            orig.addElement(productMd);
        }
        return p;
    }

    // ===== Task 8: SPI smoke =====

    @Test
    public void spi_creates_operator() {
        assertNotNull(spi.createOperator());
    }

    @Test
    public void operator_metadata_is_correct() {
        OperatorMetadata md = InversePFAOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Inverse-PFA", md.alias());
        assertEquals("Radar/SAR Utilities/Reformat", md.category());
        assertEquals("1.0", md.version());
        assertTrue(md.description().toLowerCase().contains("pfa"));
    }

    // ===== Task 9: input validation =====

    @Test
    public void refuses_product_without_pfa_algorithm() {
        InversePFAOp op = (InversePFAOp) spi.createOperator();
        op.setSourceProduct(buildStubProduct(true, /*withPfaFlag=*/ false));
        try {
            op.getTargetProduct();
            fail("Expected OperatorException for non-PFA source");
        } catch (OperatorException e) {
            assertTrue(e.getMessage().toLowerCase().contains("pfa"));
        }
    }

    @Test
    public void refuses_product_without_sicd_metadata() {
        InversePFAOp op = (InversePFAOp) spi.createOperator();
        op.setSourceProduct(buildStubProduct(/*withSicd=*/ false, true));
        try {
            op.getTargetProduct();
            fail("Expected OperatorException for missing SICD metadata");
        } catch (OperatorException e) {
            assertTrue(e.getMessage().toLowerCase().contains("sicd"));
        }
    }

    @Test
    public void accepts_stub_pfa_sicd_product() {
        InversePFAOp op = (InversePFAOp) spi.createOperator();
        op.setSourceProduct(buildStubProduct(true, true));
        Product tgt = op.getTargetProduct();
        assertNotNull(tgt);
        assertNotNull(tgt.getBand("i_VV"));
        assertNotNull(tgt.getBand("q_VV"));
    }

    // ===== Task 10: target metadata =====

    @Test
    public void target_metadata_has_zerodop_schema() {
        InversePFAOp op = (InversePFAOp) spi.createOperator();
        op.setSourceProduct(buildStubProduct(true, true));
        Product tgt = op.getTargetProduct();
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(tgt);
        assertEquals("zero-Doppler (Inverse-PFA from SICD)",
                abs.getAttributeString(AbstractMetadata.algorithm));
        assertEquals("SLC", abs.getAttributeString(AbstractMetadata.PRODUCT_TYPE));
        assertEquals("COMPLEX", abs.getAttributeString(AbstractMetadata.SAMPLE_TYPE));
        assertTrue("slant_range_to_first_pixel must be positive",
                abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel) > 0);
        assertTrue("pulse_repetition_frequency must be positive",
                abs.getAttributeDouble(AbstractMetadata.pulse_repetition_frequency) > 0);
        assertEquals(0, abs.getAttributeInt(AbstractMetadata.bistatic_correction_applied));
        assertEquals(1, abs.getElement(AbstractMetadata.dop_coefficients).getNumElements());
    }

    // ===== Task 11: TPGs + geocoding =====

    @Test
    public void doExecute_populates_tpgs_and_geocoding() throws Exception {
        InversePFAOp op = (InversePFAOp) spi.createOperator();
        op.setSourceProduct(buildStubProduct(true, true));
        Product tgt = op.getTargetProduct();
        // Trigger doExecute by requesting a tile.
        try {
            tgt.getBand("i_VV").readPixels(0, 0, 1, 1, new float[1]);
        } catch (OperatorException ignored) {
            // computeTile failures are not relevant for this test.
        }
        TiePointGrid srt = tgt.getTiePointGrid("slant_range_time");
        TiePointGrid ia  = tgt.getTiePointGrid("incident_angle");
        TiePointGrid zdt = tgt.getTiePointGrid("zero_doppler_time");
        assertNotNull("slant_range_time TPG must be created", srt);
        assertNotNull("incident_angle TPG must be created", ia);
        assertNotNull("zero_doppler_time TPG must be created", zdt);
        assertNotNull("tie-point GeoCoding must be attached", tgt.getSceneGeoCoding());
    }

    // ===== Task 12: computeTile =====

    // ===== Calibration TPGs =====

    @Test
    public void calibration_tpgs_present_when_sicd_has_radiometric() throws Exception {
        InversePFAOp op = (InversePFAOp) spi.createOperator();
        op.setSourceProduct(buildStubProductWithRadiometric());
        Product tgt = op.getTargetProduct();
        try {
            tgt.getBand("i_VV").readPixels(0, 0, 1, 1, new float[1]);
        } catch (OperatorException ignored) {
            // computeTile not relevant here.
        }
        assertNotNull("sigma0_scale TPG must be created", tgt.getTiePointGrid("sigma0_scale"));
        assertNotNull("beta0_scale TPG must be created", tgt.getTiePointGrid("beta0_scale"));
        assertNotNull("gamma0_scale TPG must be created", tgt.getTiePointGrid("gamma0_scale"));
        // Constant poly ⇒ TPG value equals the constant
        TiePointGrid s0 = tgt.getTiePointGrid("sigma0_scale");
        assertEquals(1.5e-7, s0.getSampleFloat(0, 0), 1e-12);
    }

    @Test
    public void calibration_tpgs_absent_when_sicd_lacks_radiometric() throws Exception {
        InversePFAOp op = (InversePFAOp) spi.createOperator();
        op.setSourceProduct(buildStubProduct(true, true));
        Product tgt = op.getTargetProduct();
        try {
            tgt.getBand("i_VV").readPixels(0, 0, 1, 1, new float[1]);
        } catch (OperatorException ignored) {
            // computeTile not relevant here.
        }
        assertNull(tgt.getTiePointGrid("sigma0_scale"));
        assertNull(tgt.getTiePointGrid("beta0_scale"));
        assertNull(tgt.getTiePointGrid("gamma0_scale"));
    }

    // ===== Phase 6 integration tests (gated on real Umbra SICD data) =====

    private static final File inputSICD = new File(TestData.inputSAR
            + "Umbra/29d01dd8-fc23-48e7-8b9e-bda685cf97d7/2023-05-08-02-50-44_UMBRA-05/"
            + "2023-05-08-02-50-44_UMBRA-05_SICD.nitf");
    private static final File inputGEC = new File(TestData.inputSAR
            + "Umbra/29d01dd8-fc23-48e7-8b9e-bda685cf97d7/2023-05-08-02-50-44_UMBRA-05/"
            + "2023-05-08-02-50-44_UMBRA-05_GEC.tif");

    @Test
    public void real_sicd_output_schema_matches_zerodop() throws Exception {
        assumeTrue(inputSICD + " not found", inputSICD.exists());
        try (Product src = ProductIO.readProduct(inputSICD)) {
            InversePFAOp op = (InversePFAOp) spi.createOperator();
            op.setSourceProduct(src);
            Product tgt = op.getTargetProduct();
            try {
                assertNotNull(tgt.getBand("i_VV"));
                assertNotNull(tgt.getBand("q_VV"));
                assertNotNull(tgt.getBand("Intensity_VV"));
                MetadataElement abs = AbstractMetadata.getAbstractedMetadata(tgt);
                assertEquals("zero-Doppler (Inverse-PFA from SICD)",
                        abs.getAttributeString(AbstractMetadata.algorithm));
                assertEquals("SLC", abs.getAttributeString(AbstractMetadata.PRODUCT_TYPE));
                assertEquals("COMPLEX", abs.getAttributeString(AbstractMetadata.SAMPLE_TYPE));
                assertTrue(abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel) > 0);
                assertTrue(abs.getAttributeDouble(AbstractMetadata.pulse_repetition_frequency) > 0);
                assertNotNull(tgt.getTiePointGrid("slant_range_time"));
                assertNotNull(tgt.getTiePointGrid("incident_angle"));
                assertNotNull(tgt.getTiePointGrid("zero_doppler_time"));
            } finally {
                tgt.dispose();
            }
        }
    }

    @Test
    public void real_sicd_geocoding_at_scp_within_tolerance() throws Exception {
        assumeTrue(inputSICD + " not found", inputSICD.exists());
        try (Product src = ProductIO.readProduct(inputSICD)) {
            InversePFAOp op = (InversePFAOp) spi.createOperator();
            op.setSourceProduct(src);
            try (Product tgt = op.getTargetProduct()) {
                tgt.getBand("i_VV").readPixels(tgt.getSceneRasterWidth() / 2,
                        tgt.getSceneRasterHeight() / 2, 1, 1, new float[1]);
                MetadataElement orig = AbstractMetadata.getOriginalProductMetadata(src);
                MetadataElement sicdContainer = orig.getElement("ProductMetadata")
                        .getElement("derivedProducts").getElement("SICD");
                MetadataElement sicdRoot = sicdContainer.getElement("SICD") != null
                        ? sicdContainer.getElement("SICD") : sicdContainer;
                SICDMetadata md = new SICDMetadata(sicdRoot);
                double[] scpLLH = md.geoScpLLH();
                GeoPos gp = tgt.getSceneGeoCoding().getGeoPos(
                        new PixelPos(tgt.getSceneRasterWidth() / 2.0,
                                     tgt.getSceneRasterHeight() / 2.0), null);
                // First-pass: SCP-only corner-degenerate geocoding has limited accuracy.
                assertEquals("SCP latitude", scpLLH[0], gp.lat, 0.01);
                assertEquals("SCP longitude", scpLLH[1], gp.lon, 0.01);
            }
        }
    }

    @Test
    public void real_sicd_phase_flatness_on_flat_patch() throws Exception {
        assumeTrue(inputSICD + " not found", inputSICD.exists());
        // Patch coords assume the scene center is approximately flat for the
        // 2023-05-08-02-50-44_UMBRA-05 product. Adjust if the team identifies a
        // better flat region.
        final int patchSize = 256;

        try (Product src = ProductIO.readProduct(inputSICD)) {
            InversePFAOp op = (InversePFAOp) spi.createOperator();
            op.setSourceProduct(src);
            try (Product tgt = op.getTargetProduct()) {
                int patchX = Math.max(0, tgt.getSceneRasterWidth() / 2 - patchSize / 2);
                int patchY = Math.max(0, tgt.getSceneRasterHeight() / 2 - patchSize / 2);
                float[] iPatch = new float[patchSize * patchSize];
                float[] qPatch = new float[patchSize * patchSize];
                tgt.getBand("i_VV").readPixels(patchX, patchY, patchSize, patchSize, iPatch);
                tgt.getBand("q_VV").readPixels(patchX, patchY, patchSize, patchSize, qPatch);

                double[] mag2 = fft2dMag2(iPatch, qPatch, patchSize, patchSize);
                int peakIdx = 0;
                for (int k = 1; k < mag2.length; k++) {
                    if (mag2[k] > mag2[peakIdx]) peakIdx = k;
                }
                double peakVal = mag2[peakIdx];
                int px = peakIdx % patchSize;
                int py = peakIdx / patchSize;
                double offPeak = 0;
                for (int y = 0; y < patchSize; y++) {
                    for (int x = 0; x < patchSize; x++) {
                        int dx = Math.min(Math.abs(x - px), patchSize - Math.abs(x - px));
                        int dy = Math.min(Math.abs(y - py), patchSize - Math.abs(y - py));
                        if (dx + dy < 4) continue;
                        offPeak = Math.max(offPeak, mag2[y * patchSize + x]);
                    }
                }
                double ratio = offPeak / peakVal;
                assertTrue("phase non-flat: off-peak/peak FFT ratio = " + ratio,
                        ratio < 1e-2);
            }
        }
    }

    @Test
    public void end_to_end_tc_corner_alignment_vs_gec() throws Exception {
        assumeTrue(inputSICD + " not found", inputSICD.exists());
        assumeTrue(inputGEC + " not found", inputGEC.exists());

        try (Product src = ProductIO.readProduct(inputSICD)) {
            Product reformatted = GPF.createProduct("Inverse-PFA", new HashMap<String, Object>(), src);
            Map<String, Object> tcParams = new HashMap<>();
            tcParams.put("demName", "SRTM 1Sec HGT");
            tcParams.put("imgResamplingMethod", "BILINEAR_INTERPOLATION");
            Product tc = GPF.createProduct("Terrain-Correction", tcParams, reformatted);
            try {
                try (Product gec = ProductIO.readProduct(inputGEC)) {
                    GeoPos gecUL = gec.getSceneGeoCoding().getGeoPos(new PixelPos(0, 0), null);
                    GeoPos tcUL  = tc.getSceneGeoCoding().getGeoPos(new PixelPos(0, 0), null);
                    assertEquals("UL latitude", gecUL.lat, tcUL.lat, 5e-4);
                    assertEquals("UL longitude", gecUL.lon, tcUL.lon, 5e-4);
                }
            } finally {
                tc.dispose();
                reformatted.dispose();
            }
        }
    }

    @Test
    public void self_interferogram_has_zero_phase_and_unit_coherence() throws Exception {
        assumeTrue(inputSICD + " not found", inputSICD.exists());

        try (Product src1 = ProductIO.readProduct(inputSICD);
             Product src2 = ProductIO.readProduct(inputSICD)) {
            Product a = GPF.createProduct("Inverse-PFA", new HashMap<String, Object>(), src1);
            Product b = GPF.createProduct("Inverse-PFA", new HashMap<String, Object>(), src2);
            Product stack = GPF.createProduct("CreateStack", new HashMap<String, Object>(),
                    new Product[]{a, b});
            Product coreg = GPF.createProduct("Cross-Correlation", new HashMap<String, Object>(), stack);
            Map<String, Object> ifgParams = new HashMap<>();
            ifgParams.put("subtractFlatEarthPhase", false);
            Product ifg = GPF.createProduct("Interferogram", ifgParams, coreg);
            try {
                int cx = ifg.getSceneRasterWidth() / 2 - 32;
                int cy = ifg.getSceneRasterHeight() / 2 - 32;
                float[] phase = new float[64 * 64];
                float[] coh   = new float[64 * 64];
                Band phaseBand = findBandByUnit(ifg, Unit.PHASE);
                Band cohBand   = findBandByUnit(ifg, Unit.COHERENCE);
                assertNotNull("Interferogram product missing phase band", phaseBand);
                assertNotNull("Interferogram product missing coherence band", cohBand);
                phaseBand.readPixels(cx, cy, 64, 64, phase);
                cohBand.readPixels(cx, cy, 64, 64, coh);

                double meanPhase = 0, meanCoh = 0;
                int n = phase.length;
                for (int k = 0; k < n; k++) { meanPhase += phase[k]; meanCoh += coh[k]; }
                meanPhase /= n; meanCoh /= n;
                assertEquals("Self-interferogram mean phase", 0.0, meanPhase, Math.toRadians(1.0));
                assertTrue("Self-interferogram mean coherence too low: " + meanCoh, meanCoh > 0.95);
            } finally {
                ifg.dispose();
                coreg.dispose();
                stack.dispose();
                b.dispose();
                a.dispose();
            }
        }
    }

    private static Band findBandByUnit(Product p, String unit) {
        for (Band b : p.getBands()) {
            if (unit.equals(b.getUnit())) return b;
        }
        return null;
    }

    /** Naive 2-D FFT — for the phase-flatness test only. */
    private static double[] fft2dMag2(float[] iIn, float[] qIn, int W, int H) {
        double[] re = new double[W * H];
        double[] im = new double[W * H];
        for (int k = 0; k < W * H; k++) { re[k] = iIn[k]; im[k] = qIn[k]; }
        double[] reRow = new double[W];
        double[] imRow = new double[W];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                reRow[x] = re[y * W + x];
                imRow[x] = im[y * W + x];
            }
            fft1d(reRow, imRow);
            for (int x = 0; x < W; x++) {
                re[y * W + x] = reRow[x];
                im[y * W + x] = imRow[x];
            }
        }
        double[] reCol = new double[H];
        double[] imCol = new double[H];
        for (int x = 0; x < W; x++) {
            for (int y = 0; y < H; y++) {
                reCol[y] = re[y * W + x];
                imCol[y] = im[y * W + x];
            }
            fft1d(reCol, imCol);
            for (int y = 0; y < H; y++) {
                re[y * W + x] = reCol[y];
                im[y * W + x] = imCol[y];
            }
        }
        double[] mag2 = new double[W * H];
        for (int k = 0; k < W * H; k++) mag2[k] = re[k] * re[k] + im[k] * im[k];
        return mag2;
    }

    private static void fft1d(double[] re, double[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                double t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -2 * Math.PI / len;
            double wReBase = Math.cos(ang), wImBase = Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                double wRe = 1, wIm = 0;
                for (int k = 0; k < len / 2; k++) {
                    double uRe = re[i + k], uIm = im[i + k];
                    double vRe = re[i + k + len/2] * wRe - im[i + k + len/2] * wIm;
                    double vIm = re[i + k + len/2] * wIm + im[i + k + len/2] * wRe;
                    re[i + k] = uRe + vRe;
                    im[i + k] = uIm + vIm;
                    re[i + k + len/2] = uRe - vRe;
                    im[i + k + len/2] = uIm - vIm;
                    double nwRe = wRe * wReBase - wIm * wImBase;
                    wIm = wRe * wImBase + wIm * wReBase;
                    wRe = nwRe;
                }
            }
        }
    }

    // ===== existing computeTile test =====

    @Test
    public void computeTile_writes_finite_values_on_uniform_source() throws Exception {
        Product src = buildStubProduct(true, true);
        src.getBand("i_VV").ensureRasterData();
        src.getBand("q_VV").ensureRasterData();
        for (int k = 0; k < 1024 * 1024; k++) {
            src.getBand("i_VV").getRasterData().setElemFloatAt(k, 1.0f);
        }

        InversePFAOp op = (InversePFAOp) spi.createOperator();
        op.setSourceProduct(src);
        Product tgt = op.getTargetProduct();

        float[] iOut = new float[32 * 32];
        float[] qOut = new float[32 * 32];
        tgt.getBand("i_VV").readPixels(496, 496, 32, 32, iOut);
        tgt.getBand("q_VV").readPixels(496, 496, 32, 32, qOut);

        for (int k = 0; k < 32 * 32; k++) {
            float mag = (float) Math.hypot(iOut[k], qOut[k]);
            assertTrue("non-finite at idx " + k, Float.isFinite(mag));
            assertTrue("magnitude out of range at idx " + k + ": " + mag, mag > 0.0f && mag <= 2.0f);
        }
    }
}
