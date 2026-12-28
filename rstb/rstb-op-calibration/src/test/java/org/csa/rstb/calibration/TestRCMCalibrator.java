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
package org.csa.rstb.calibration;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.calibration.gpf.CalibrationOp;
import com.bc.ceres.annotation.STTM;
import eu.esa.sar.calibration.gpf.RCMRemoveThermalNoiseOp;
import eu.esa.sar.calibration.gpf.support.Calibrator;
import eu.esa.sar.calibration.gpf.support.CalibratorRegistry;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import java.io.File;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link RCMCalibrator}.
 */
public class TestRCMCalibrator {

    @Test
    public void testDefaultConstructor() {
        final RCMCalibrator cal = new RCMCalibrator();
        assertNotNull(cal);
    }

    @Test
    public void testSupportedMissionsIsExactlyRCM() {
        final String[] missions = new RCMCalibrator().getSupportedMissions();
        assertNotNull(missions);
        assertArrayEquals("RCMCalibrator should declare exactly mission RCM",
                new String[] { "RCM" }, missions);
    }

    @Test
    public void testSetExternalAuxFileRejectsNonNullFile() {
        final RCMCalibrator cal = new RCMCalibrator();
        try {
            cal.setExternalAuxFile(new File("dummy.xml"));
            fail("RCMCalibrator must reject an external auxiliary file");
        } catch (OperatorException expected) {
            assertTrue("Error message should explain the rejection",
                    expected.getMessage().contains("RCM"));
        }
    }

    @Test
    public void testSetExternalAuxFileAcceptsNull() {
        // Passing null must always be allowed, otherwise factory construction breaks.
        new RCMCalibrator().setExternalAuxFile(null);
    }

    @Test
    public void testRegisteredInCalibratorRegistry() throws Exception {
        final Calibrator cal = CalibratorRegistry.getInstance().getCalibrator("RCM");
        assertNotNull("RCM mission must resolve to a registered calibrator", cal);
        assertTrue(cal instanceof RCMCalibrator);
    }

    @Test
    public void testRegistryLookupIsCaseInsensitive() throws Exception {
        final Calibrator cal = CalibratorRegistry.getInstance().getCalibrator("rcm");
        assertNotNull(cal);
        assertTrue(cal instanceof RCMCalibrator);
    }

    @Test
    public void testRegistryReturnsFreshInstanceEachCall() throws Exception {
        final Calibrator first = CalibratorRegistry.getInstance().getCalibrator("RCM");
        final Calibrator second = CalibratorRegistry.getInstance().getCalibrator("RCM");
        assertNotNull(first);
        assertNotNull(second);
        assertTrue("Registry must return a new instance per call", first != second);
    }

    @Test
    public void testRegisteredAsServiceProvider() {
        final Calibrator[] all = CalibratorRegistry.getInstance().getAllCalibrators();
        assertNotNull(all);
        final boolean found = Arrays.stream(all)
                .anyMatch(c -> c instanceof RCMCalibrator);
        assertTrue("RCMCalibrator must appear in CalibratorRegistry.getAllCalibrators()", found);
    }

    @Test
    public void testFirstSupportedMissionResolvesViaRegistry() throws Exception {
        final String[] missions = new RCMCalibrator().getSupportedMissions();
        for (String mission : missions) {
            final Calibrator resolved = CalibratorRegistry.getInstance().getCalibrator(mission);
            assertNotNull("Mission " + mission + " declared but not reachable through the registry",
                    resolved);
            assertEquals(RCMCalibrator.class, resolved.getClass());
        }
    }

    // Synthetic HV product: beta noise -20 dB (0.01), lutBeta and lutSigma gains A = 100, offset 0.

    @Test
    public void clippedZeroAfterNoiseRemovalIsNotNoData() throws Exception {
        // ESA Eq-2 floor 0 on a product with no-data 0: the noise op moves no-data to NaN, Calibration must keep it
        final Product src = createRcmProduct("GRD", false);
        final Band amp = TestUtils.createBand(src, "Amplitude_HV", ProductData.TYPE_FLOAT32, Unit.AMPLITUDE, W, H, false);
        fill(amp, 0.5f);                                    // DN^2 = 0.25 < noise DN^2 = 0.01 * 100 = 1
        amp.setNoDataValue(0);
        amp.setNoDataValueUsed(true);

        final RCMRemoveThermalNoiseOp noiseOp = new RCMRemoveThermalNoiseOp();
        noiseOp.setSourceProduct(src);
        noiseOp.setParameter("clipFloorValue", 0.0);
        final Product denoised = noiseOp.getTargetProduct();

        final Band sigma0 = calibrate(denoised).getBand("Sigma0_HV");
        assertNotNull(sigma0);
        final float[] v = new float[1];
        sigma0.readPixels(10, 0, 1, 1, v, ProgressMonitor.NULL);
        assertEquals(0.0f, v[0], 0f);
        assertTrue("clipped pixel flagged as no-data (no-data " + sigma0.getNoDataValue() + ")",
                !sigma0.isNoDataValueUsed() || sigma0.getNoDataValue() != v[0]);
    }

    @Test
    public void grcUsesComplexCalibration() throws Exception {
        // RCM-SP-53-0419 7.5.1: complex products including SLC and GRC: sigma0 = |DN|^2 / A^2
        final Product src = createRcmProduct("GRC", true);
        fill(TestUtils.createBand(src, "i_HV", ProductData.TYPE_FLOAT32, Unit.REAL, W, H, false), 3f);
        fill(TestUtils.createBand(src, "q_HV", ProductData.TYPE_FLOAT32, Unit.IMAGINARY, W, H, false), 4f);
        final float[] v = new float[1];
        calibrate(src).getBand("Sigma0_HV").readPixels(10, 0, 1, 1, v, ProgressMonitor.NULL);
        assertEquals(25.0 / (100 * 100), v[0], 1e-7);
    }

    @Test
    public void grdUsesDetectedCalibration() throws Exception {
        final Product src = createRcmProduct("GRD", false);
        fill(TestUtils.createBand(src, "Amplitude_HV", ProductData.TYPE_FLOAT32, Unit.AMPLITUDE, W, H, false), 5f);
        final float[] v = new float[1];
        calibrate(src).getBand("Sigma0_HV").readPixels(10, 0, 1, 1, v, ProgressMonitor.NULL);
        assertEquals(25.0 / 100, v[0], 1e-6);
    }

    private static final int W = 21, H = 4;

    private static Product calibrate(final Product src) {
        final CalibrationOp op = (CalibrationOp) new CalibrationOp.Spi().createOperator();
        op.setSourceProduct(src);
        return op.getTargetProduct();
    }

    private static void fill(final Band band, final float value) {
        final float[] data = new float[band.getRasterWidth() * band.getRasterHeight()];
        Arrays.fill(data, value);
        band.setData(ProductData.createInstance(data));
    }

    /** RCM product without image bands, with the metadata read by RCMCalibrator and the RCM noise removal. */
    private static Product createRcmProduct(final String productType, final boolean complex) {
        final Product p = TestUtils.createProduct(productType, W, H);
        final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(p);
        abs.setAttributeString(AbstractMetadata.MISSION, "RCM");
        abs.setAttributeString(AbstractMetadata.PRODUCT_TYPE, productType);
        abs.setAttributeString(AbstractMetadata.SAMPLE_TYPE, complex ? "COMPLEX" : "DETECTED");
        abs.setAttributeDouble(AbstractMetadata.radar_frequency, 5405.0);
        abs.setAttributeDouble(AbstractMetadata.range_spacing, 20.0);
        abs.setAttributeDouble(AbstractMetadata.azimuth_spacing, 20.0);

        final MetadataElement orig = AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot());
        final MetadataElement cal = new MetadataElement("calibration");
        orig.addElement(cal);
        final MetadataElement noise = new MetadataElement("noiseLevels_HV");
        final MetadataElement ref = new MetadataElement("referenceNoiseLevel");
        ref.setAttributeString("sarCalibrationType", "Beta Nought");
        ref.setAttributeString("pixelFirstNoiseValue", "0");
        ref.setAttributeString("stepSize", "10");
        ref.setAttributeString("numberOfValues", "3");
        ref.setAttributeString("noiseLevelValues", "-20 -20 -20");
        noise.addElement(ref);
        cal.addElement(noise);
        cal.addElement(lut("lutBeta_HV"));
        cal.addElement(lut("lutSigma_HV"));

        final MetadataElement spi = new MetadataElement("sarProcessingInformation");
        spi.setAttributeString("noiseSubtractionPerformed", "false");
        final MetadataElement igp = new MetadataElement("imageGenerationParameters");
        igp.addElement(spi);
        final MetadataElement product = new MetadataElement("product");
        product.addElement(igp);
        orig.addElement(product);
        return p;
    }

    private static MetadataElement lut(final String name) {
        final MetadataElement lut = new MetadataElement(name);
        lut.setAttributeString("pixelFirstLutValue", "0");
        lut.setAttributeString("stepSize", "10");
        lut.setAttributeString("numberOfValues", "3");
        lut.setAttributeString("offset", "0");
        lut.setAttributeString("gains", "100 100 100");
        return lut;
    }

    /** Each MLC channel is divided by the gains of its own polarisation, dual linear as compact. */
    @Test
    @STTM("SNAP-4412")
    public void mlcUsesTheTableOfEachChannel() throws Exception {
        for (String[] pols : new String[][]{{"CH", "CV"}, {"HH", "HV"}, {"VH", "VV"}}) {
            final Product src = createRcmProduct("MLC", false);
            final MetadataElement cal = AbstractMetadata.getOriginalProductMetadata(src).getElement("calibration");
            cal.removeElement(cal.getElement("lutSigma_HV"));
            final String[] gains = {"50 50 50", "200 200 200", "100 100 100"};
            for (int i = 0; i < 3; i++) {
                final MetadataElement table = lut("lutSigma_" + (i < 2 ? pols[i] : "XC"));
                table.setAttributeString("gains", gains[i]);
                cal.addElement(table);
            }
            fill(TestUtils.createBand(src, "C11", ProductData.TYPE_FLOAT32, Unit.INTENSITY, W, H, false), 10f);
            fill(TestUtils.createBand(src, "C22", ProductData.TYPE_FLOAT32, Unit.INTENSITY, W, H, false), 10f);
            final Product tgt = calibrate(src);
            final float[] v = new float[1];
            final boolean vertical = pols[1].equals("VV"); // C11 is VV there, SNAP's order
            tgt.getBand("Sigma0_" + pols[0]).readPixels(1, 1, 1, 1, v);
            assertEquals(2, v[0], 1e-6);
            tgt.getBand("Sigma0_" + pols[1]).readPixels(1, 1, 1, 1, v);
            assertEquals(0.5, v[0], 1e-6);
        }
    }

    /** An MLC of the given pair whose calibration tables are all 100: C11 10, C12 3 + 4i, C22 20 as stored. */
    private static Product mlc(final String h, final String v) {
        final Product src = createRcmProduct("MLC", true);
        final MetadataElement cal = AbstractMetadata.getOriginalProductMetadata(src).getElement("calibration");
        cal.removeElement(cal.getElement("lutSigma_HV"));
        for (String pol : new String[]{h, v, "XC"}) {
            cal.addElement(lut("lutSigma_" + pol));
        }
        fill(TestUtils.createBand(src, "C11", ProductData.TYPE_FLOAT32, Unit.INTENSITY, W, H, false), 10f);
        fill(TestUtils.createBand(src, "C12_real", ProductData.TYPE_FLOAT32, Unit.REAL, W, H, false), 3f);
        fill(TestUtils.createBand(src, "C12_imag", ProductData.TYPE_FLOAT32, Unit.IMAGINARY, W, H, false), 4f);
        fill(TestUtils.createBand(src, "C22", ProductData.TYPE_FLOAT32, Unit.INTENSITY, W, H, false), 20f);
        return src;
    }

    private static Product calibrate(final Product src, final String parameter) {
        final CalibrationOp op = (CalibrationOp) new CalibrationOp.Spi().createOperator();
        op.setSourceProduct(src);
        op.setParameter(parameter, true);
        return op.getTargetProduct();
    }

    private static float pixel(final Product p, final String band) throws Exception {
        final float[] v = new float[1];
        p.getBand(band).readPixels(1, 1, 1, 1, v);
        return v[0];
    }

    /** The covariance is the square of what is stored; the reader negates C12_imag of VV/VH by the band's scaling. */
    @Test
    @STTM("SNAP-4412")
    public void mlcComplexOutputIsTheCovarianceMatrix() throws Exception {
        for (int sign : new int[]{1, -1}) {
            final Product src = mlc("VH", "VV");
            src.getBand("C12_imag").setScalingFactor(sign);
            final Product tgt = calibrate(src, "outputImageInComplex");
            assertEquals(1, pixel(tgt, "C11"), 1e-6);
            assertEquals(-0.07, pixel(tgt, "C12_real"), 1e-6); // (3 + 4i)^2 = -7 + 24i
            assertEquals(sign * 0.24, pixel(tgt, "C12_imag"), 1e-6);
            assertEquals(4, pixel(tgt, "C22"), 1e-6);
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void mlcIsWrittenInDecibelWhenAsked() throws Exception {
        final Product tgt = calibrate(mlc("CH", "CV"), "outputImageScaleInDb");
        assertEquals(0, pixel(tgt, "Sigma0_CH_dB"), 1e-5);
        assertEquals(10 * Math.log10(4), pixel(tgt, "Sigma0_CV_dB"), 1e-5);
    }

    /** Both forms of a calibrated MLC keep their values when calibrated once more. */
    @Test
    @STTM("SNAP-4412")
    public void aCalibratedMlcIsNotCalibratedAgain() throws Exception {
        final Product again = calibrate(calibrate(mlc("VH", "VV")));
        assertEquals(1, pixel(again, "Sigma0_VV"), 1e-6);
        assertEquals(4, pixel(again, "Sigma0_VH"), 1e-6);
        final Product fromMatrix = calibrate(calibrate(mlc("VH", "VV"), "outputImageInComplex"));
        assertEquals(1, pixel(fromMatrix, "Sigma0_VV"), 1e-6);
        assertEquals(4, pixel(fromMatrix, "Sigma0_VH"), 1e-6);
        assertEquals(0.25, pixel(fromMatrix, "Sigma0_XC"), 1e-6);
    }

    /** As terrain correction calls it: sigma0 on the projected local angle, from any band and any unit. */
    @Test
    @STTM("SNAP-4412")
    public void terrainCorrectionCalibratesOnce() throws Exception {
        final double ellipsoid = 30, local = 40;
        final double toLocal = Math.sin(Math.toRadians(local)) / Math.sin(Math.toRadians(ellipsoid));
        for (boolean calibrated : new boolean[]{false, true}) {
            final Product src = createRcmProduct("GRD", false);
            final float t = (float) ellipsoid;
            src.addTiePointGrid(new org.esa.snap.core.datamodel.TiePointGrid("incident_angle", 2, 2, 0, 0, W, H,
                    new float[]{t, t, t, t}));
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(src);
            abs.setAttributeInt(AbstractMetadata.abs_calibration_flag, calibrated ? 1 : 0);
            // the gains fall from 100 to 50 at column 10: a subset starting there takes the second
            abs.setAttributeInt(AbstractMetadata.subset_offset_x, 10);
            AbstractMetadata.getOriginalProductMetadata(src).getElement("calibration").getElement("lutSigma_HV")
                    .setAttributeString("gains", "100 50 50");
            for (String selection : new String[]{"Use projected local incidence angle from DEM",
                    "Use incidence angle from Ellipsoid"}) {
                final RCMCalibrator c = new RCMCalibrator();
                c.setIncidenceAngleForSigma0(selection);
                c.initialize(null, src, src, true, false);
                final String[] names = calibrated ? new String[]{"Sigma0_HV", "Beta0_HV"} : new String[]{"Amplitude_HV"};
                for (String name : names) {
                    final Unit.UnitType unit = calibrated ? Unit.UnitType.INTENSITY : Unit.UnitType.AMPLITUDE;
                    final double v = c.applyRetroCalibration(2, 1, 5, "HV", unit, new int[1]);
                    final double sigma0 = !calibrated ? 25.0 / 50 : name.startsWith("Beta0") ? 2.5 : 5;
                    assertEquals(name + ' ' + selection, sigma0 * toLocal, c.applyCalibration(v, 2, 1, 0, 0, 0, local,
                            "Sigma0_HV", "HV", unit, new int[1], name), 1e-6);
                }
            }
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void terrainCorrectionRefusesAnUncalibratedMlc() {
        final Product src = mlc("CH", "CV");
        final RCMCalibrator c = new RCMCalibrator();
        c.initialize(null, src, src, true, false);
        try {
            c.applyCalibration(10, 1, 1, 0, 0, 0, 40, "Sigma0_C11", "", Unit.UnitType.INTENSITY, new int[1], "C11");
            org.junit.Assert.fail("the bands are square roots");
        } catch (org.esa.snap.core.gpf.OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Calibration operator"));
        }
    }

    /** SNAP names the type of a subset "Derived from (GRC)". */
    @Test
    @STTM("SNAP-4412")
    public void aSubsetOfAGrcIsStillComplex() throws Exception {
        final Product src = createRcmProduct("GRC", true);
        src.setProductType("Derived from (GRC)");
        fill(TestUtils.createBand(src, "i_HV", ProductData.TYPE_FLOAT32, Unit.REAL, W, H, false), 3f);
        fill(TestUtils.createBand(src, "q_HV", ProductData.TYPE_FLOAT32, Unit.IMAGINARY, W, H, false), 4f);
        assertEquals(25.0 / (100 * 100), pixel(calibrate(src), "Sigma0_HV"), 1e-7);
    }

    /** After multilooking pixel x takes the gain of another column. */
    @Test
    @STTM("SNAP-4412")
    public void aMultilookedOrSubsampledProductIsRefused() {
        for (int i = 0; i < 3; i++) {
            final Product src = createRcmProduct("GRD", false);
            fill(TestUtils.createBand(src, "Amplitude_HV", ProductData.TYPE_FLOAT32, Unit.AMPLITUDE, W, H, false), 5f);
            final MetadataElement raster = new MetadataElement("rasterAttributes");
            raster.setAttributeDouble("sampledPixelSpacing", 20);
            raster.setAttributeDouble("sampledLineSpacing", 20);
            final MetadataElement reference = new MetadataElement("imageReferenceAttributes");
            reference.addElement(raster);
            AbstractMetadata.getOriginalProductMetadata(src).getElement("product").addElement(reference);
            if (i == 0) {
                assertNotNull(calibrate(src).getBand("Sigma0_HV"));
                continue;
            } else if (i == 1) {
                AbstractMetadata.getAbstractedMetadata(src).setAttributeDouble(AbstractMetadata.range_spacing, 80);
            } else {
                final MetadataElement info = new MetadataElement("SubsetInfo");
                info.setAttributeInt("SubSampling.x", 4);
                final MetadataElement history = new MetadataElement(Product.HISTORY_ROOT_NAME);
                history.addElement(info);
                src.getMetadataRoot().addElement(history);
            }
            try {
                calibrate(src);
                fail("the gains are not the product's columns");
            } catch (OperatorException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("Calibration must be applied before"));
            }
        }
    }

    /** C12_real and C12_imag are no i/q pair: Multilook and terrain correction square those of other products. */
    @Test
    @STTM("SNAP-4412")
    public void theCovarianceMatrixIsMarkedAsPolarimetric() {
        final Product matrix = calibrate(mlc("CH", "CV"), "outputImageInComplex");
        assertEquals(1, AbstractMetadata.getAbstractedMetadata(matrix).getAttributeInt(AbstractMetadata.polsarData));
        final Product intensity = calibrate(mlc("CH", "CV"));
        assertEquals(0, AbstractMetadata.getAbstractedMetadata(intensity).getAttributeInt(AbstractMetadata.polsarData));
    }
}
