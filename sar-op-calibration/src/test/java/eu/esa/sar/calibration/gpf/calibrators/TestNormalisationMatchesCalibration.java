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
package eu.esa.sar.calibration.gpf.calibrators;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.calibration.gpf.CalibrationOp;
import eu.esa.sar.calibration.gpf.support.Calibrator;
import eu.esa.sar.calibration.gpf.support.CalibratorRegistry;
import eu.esa.sar.commons.SARGeocoding;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Terrain correction with radiometric normalisation gives the Calibration operator's sigma0 times
 * sin(projected local angle) / sin(ellipsoid angle), for every mission, band unit and angle selection. Data-free.
 */
public class TestNormalisationMatchesCalibration {

    private static final double THETA = 30, LOCAL = 47, I = 30, Q = 40;
    private static final String[] SELECTIONS = {SARGeocoding.USE_PROJECTED_INCIDENCE_ANGLE_FROM_DEM,
            SARGeocoding.USE_LOCAL_INCIDENCE_ANGLE_FROM_DEM, SARGeocoding.USE_INCIDENCE_ANGLE_FROM_ELLIPSOID};

    private static MetadataElement element(final MetadataElement parent, final String... names) {
        MetadataElement result = parent;
        for (String name : names) {
            if (result.getElement(name) == null) {
                result.addElement(new MetadataElement(name));
            }
            result = result.getElement(name);
        }
        return result;
    }

    private static void grid(final Product p, final String name, final double value) {
        final float[] values = new float[4];
        Arrays.fill(values, (float) value);
        p.addTiePointGrid(new TiePointGrid(name, 2, 2, 0, 0, 10, 10, values));
    }

    private static void band(final Product p, final String name, final String unit, final double value) {
        final Band band = p.addBand(name, ProductData.TYPE_FLOAT32);
        band.setUnit(unit);
        final float[] values = new float[100];
        Arrays.fill(values, (float) value);
        band.setRasterData(ProductData.createInstance(values));
    }

    /** The same signal as amplitude, intensity, dB or an i/q pair, with the metadata of the mission. */
    private static Product product(final String mission, final String unit) {
        final Product p = new Product("p", mission.equals("NISAR") ? "RSLC" : "SLC", 10, 10);
        final boolean complex = unit.equals(Unit.REAL);
        if (complex) {
            band(p, "i_VV", Unit.REAL, I);
            band(p, "q_VV", Unit.IMAGINARY, Q);
        } else {
            band(p, (unit.equals(Unit.AMPLITUDE) ? "Amplitude" : "Intensity") + "_VV", unit,
                    unit.equals(Unit.AMPLITUDE) ? Math.hypot(I, Q) : I * I + Q * Q);
        }
        grid(p, "incident_angle", THETA);
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        abs.setAttributeString(AbstractMetadata.MISSION, mission);
        abs.setAttributeDouble(AbstractMetadata.radar_frequency, 5405);
        abs.setAttributeString(AbstractMetadata.PRODUCT_TYPE, p.getProductType());
        abs.setAttributeString(AbstractMetadata.SAMPLE_TYPE, complex ? "COMPLEX" : "DETECTED");
        abs.setAttributeString(AbstractMetadata.mds1_tx_rx_polar, "VV");
        abs.setAttributeInt(AbstractMetadata.abs_calibration_flag, 0);
        abs.setAttributeDouble(AbstractMetadata.calibration_factor, 0.02);
        abs.setAttributeDouble(AbstractMetadata.incidence_near, THETA);
        abs.setAttributeDouble(AbstractMetadata.incidence_far, THETA);
        final MetadataElement orig = AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot());
        switch (mission) {
            case "SAOCOM" -> element(abs, "calibration", "calibrationLut_VV", "CalibrationVector")
                    .setAttributeString("values", "2 2 2");
            case "Capella" -> element(orig, "ProductMetadata", "collect", "image").setAttributeString("radiometry", "beta_nought");
            case "RISAT1" -> {
                element(orig, "ProductMetadata").setAttributeString("IncidenceAngle", "35");
                element(orig, "VV_Metadata", "Leader", "Radiometric").setAttributeDouble("Calibration_constant", 20);
            }
            case "NISAR" -> {
                final MetadataElement meta = AbstractMetadata.addBandAbstractedMetadata(abs, "Band_VV");
                meta.setAttributeString(AbstractMetadata.polarization, "VV");
                meta.setAttributeDouble(AbstractMetadata.calibration_factor, 0.03);
            }
            case "BIOMASS" -> grid(p, "sigmaNought", 0.04);
            case "Umbra" -> {
                grid(p, "sigma0_scale", 1e-4 * Math.sin(Math.toRadians(THETA)));
                grid(p, "beta0_scale", 1e-4);
                grid(p, "gamma0_scale", 1e-4 * Math.tan(Math.toRadians(THETA)));
            }
            case "TSX", "PAZ" -> {
                final MetadataElement level1 = element(orig, "level1Product");
                final MetadataElement constant = element(level1, "calibration", "calibrationConstant");
                constant.setAttributeString("polLayer", "VV");
                constant.setAttributeString("calFactor", "0.05");
                element(level1, "processing", "processingFlags").setAttributeString("noiseCorrectedFlag", "true");
            }
            default -> {
            }
        }
        return p;
    }

    private static double calibrated(final Product source) throws Exception {
        final CalibrationOp op = new CalibrationOp();
        op.setSpi(new CalibrationOp.Spi());
        op.setParameterDefaultValues();
        op.setSourceProduct(source);
        final Product target = op.getTargetProduct();
        final float[] v = new float[1];
        target.getBand("Sigma0_VV").readPixels(5, 5, 1, 1, v);
        return v[0];
    }

    private static void check(final String mission) throws Exception {
        for (String unit : new String[]{Unit.AMPLITUDE, Unit.INTENSITY, Unit.REAL}) {
            final Product source = product(mission, unit);
            final double sigma0 = calibrated(source);
            assertTrue(mission + " sigma0 " + sigma0, sigma0 > 0);
            for (String selection : SELECTIONS) {
                final Calibrator calibrator = CalibratorRegistry.getInstance().getCalibrator(mission);
                calibrator.initialize(null, source, product(mission, unit), true, false);
                calibrator.setIncidenceAngleForSigma0(selection);
                final Unit.UnitType type = Unit.getUnitType(source.getBandAt(0));
                final double v = unit.equals(Unit.AMPLITUDE) ? Math.hypot(I, Q) : I * I + Q * Q; // of a pair i^2 + q^2
                for (double local : new double[]{THETA, LOCAL}) {
                    final double retro = calibrator.applyRetroCalibration(5, 5, v, "VV", type, new int[1]);
                    final double actual = calibrator.applyCalibration(retro, 5, 5, 0, 0, 0, local, "Sigma0_VV", "VV",
                            type, new int[1], source.getBandAt(0).getName());
                    final double expected = sigma0 * Math.sin(Math.toRadians(local)) / Math.sin(Math.toRadians(THETA));
                    assertEquals(mission + ", " + unit + ", " + selection + ", " + local, expected, actual, 1e-5 * expected);
                }
            }
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void alos() throws Exception {
        check("ALOS2");
    }

    @Test
    @STTM("SNAP-4412")
    public void strix() throws Exception {
        check("STRIX-1");
    }

    @Test
    @STTM("SNAP-4412")
    public void saocom() throws Exception {
        check("SAOCOM");
    }

    @Test
    @STTM("SNAP-4412")
    public void capella() throws Exception {
        check("Capella");
    }

    @Test
    @STTM("SNAP-4412")
    public void risat1() throws Exception {
        check("RISAT1");
    }

    @Test
    @STTM("SNAP-4412")
    public void nisar() throws Exception {
        check("NISAR");
    }

    @Test
    @STTM("SNAP-4412")
    public void biomass() throws Exception {
        check("BIOMASS");
    }

    @Test
    @STTM("SNAP-4412")
    public void iceye() throws Exception {
        check("ICEYE");
    }

    @Test
    @STTM("SNAP-4412")
    public void umbra() throws Exception {
        check("Umbra");
    }

    @Test
    @STTM("SNAP-4412")
    public void terraSarXAndPaz() throws Exception {
        check("TSX");
        check("PAZ");
    }

    /** After multilooking only the constant and the angle are left to apply; the pixel value was lost. */
    @Test
    @STTM("SNAP-4412")
    public void aMultilookedErsPixelKeepsItsValue() throws Exception {
        final ERSCalibrator calibrator = new ERSCalibrator();
        for (Object[] field : new Object[][]{{"multilookFlag", true}, {"antennaPatternCorrectionFlag", true},
                {"calibrationConstant", 1000.0}}) {
            final Field f = ERSCalibrator.class.getDeclaredField((String) field[0]);
            f.setAccessible(true);
            f.set(calibrator, field[1]);
        }
        final double angles = Math.sin(Math.toRadians(LOCAL)) / Math.sin(Math.toRadians(23));
        assertEquals(400 / 1000.0 * angles, calibrator.applyCalibration(20, 5, 5, 0, 0, 0, LOCAL, "Sigma0_VV", "VV",
                Unit.UnitType.AMPLITUDE, new int[1]), 1e-9);
        assertEquals(400 / 1000.0 * angles, calibrator.applyCalibration(400, 5, 5, 0, 0, 0, LOCAL, "Sigma0_VV", "VV",
                Unit.UnitType.INTENSITY, new int[1]), 1e-9);
    }
}
