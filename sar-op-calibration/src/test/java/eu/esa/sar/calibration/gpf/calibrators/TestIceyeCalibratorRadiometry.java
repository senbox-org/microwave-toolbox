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
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import java.lang.reflect.Field;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * ICEYE radiometric normalisation used by terrain correction (review 2i): applyCalibration must agree with
 * computeTile (sigma0 = K*DN^2 for GRD, K*|DN|^2*sin(theta_e) for SLC) once the projected local incidence angle is
 * replaced by the ellipsoid's, which terrain correction does with a virtual band for the ellipsoid selection.
 */
public class TestIceyeCalibratorRadiometry {

    private static final double K = 2.5e-6, THETA_E = 30, THETA_LOCAL = 40, V = 1234.5;
    private static final String ELLIPSOID = "Use incidence angle from Ellipsoid";
    private static final String DEM = "Use projected local incidence angle from DEM";

    private static IceyeCalibrator calibrator(boolean complex, String selection) throws Exception {
        final IceyeCalibrator c = new IceyeCalibrator();
        set(c, IceyeCalibrator.class, "calibrationFactor", K);
        set(c, IceyeCalibrator.class, "incidenceAngle", new TiePointGrid("incident_angle", 2, 2, 0, 0, 100, 100,
                new float[]{(float) THETA_E, (float) THETA_E, (float) THETA_E, (float) THETA_E}));
        set(c, c.getClass().getSuperclass(), "isComplex", complex);
        c.setIncidenceAngleForSigma0(selection);
        return c;
    }

    private static void set(Object o, Class<?> type, String name, Object value) throws Exception {
        final Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        f.set(o, value);
    }

    private static double apply(IceyeCalibrator c, double v) {
        return c.applyCalibration(v, 10, 10, 0, 0, 0, THETA_LOCAL, "Intensity_VV", "VV", Unit.UnitType.INTENSITY, null);
    }

    private static double sin(double deg) {
        return Math.sin(Math.toRadians(deg));
    }

    @Test
    @STTM("SNAP-4412")
    public void ellipsoidMatchesComputeTile() throws Exception {
        final double virtualBand = sin(THETA_E) / sin(THETA_LOCAL); // CalibrationFactory's expression
        assertEquals(K * V, apply(calibrator(false, ELLIPSOID), V) * virtualBand, 1e-12);
        assertEquals(K * V * sin(THETA_E), apply(calibrator(true, ELLIPSOID), V) * virtualBand, 1e-12);
    }

    @Test
    @STTM("SNAP-4412")
    public void localIncidenceReplacesTheEllipsoidAngle() throws Exception {
        // SLC: K*|DN|^2 is beta0; GRD: K*DN^2 is sigma0 on the ellipsoid
        assertEquals(K * V * sin(THETA_LOCAL), apply(calibrator(true, DEM), V), 1e-12);
        assertEquals(K * V / sin(THETA_E) * sin(THETA_LOCAL), apply(calibrator(false, DEM), V), 1e-12);
    }

    private static IceyeCalibrator initialized(boolean complex, String selection, boolean withGrid) {
        final Product p = new Product("iceye", complex ? "SLC" : "GRD", 100, 100);
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot());
        AbstractMetadata.setAttribute(abs, AbstractMetadata.MISSION, "ICEYE");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.SAMPLE_TYPE, complex ? "COMPLEX" : "DETECTED");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.calibration_factor, K);
        if (withGrid) {
            p.addTiePointGrid(new TiePointGrid("incident_angle", 2, 2, 0, 0, 100, 100,
                    new float[]{(float) THETA_E, (float) THETA_E, (float) THETA_E, (float) THETA_E}));
        }
        final IceyeCalibrator c = new IceyeCalibrator();
        c.initialize(null, p, p, true, false);
        c.setIncidenceAngleForSigma0(selection);
        return c;
    }

    /** What terrain correction does with a product pixel: retro-calibrate it, then calibrate. */
    private static double terrainCorrect(IceyeCalibrator c) {
        return apply(c, c.applyRetroCalibration(10, 10, V, "VV", Unit.UnitType.INTENSITY, null));
    }

    @Test
    @STTM("SNAP-4412")
    public void terrainCorrectionCalibratesTheProductsValues() {
        assertEquals(K * V * sin(THETA_LOCAL), terrainCorrect(initialized(true, ELLIPSOID, true)), 1e-12);
        assertEquals(K * V * sin(THETA_LOCAL), terrainCorrect(initialized(true, DEM, true)), 1e-12);
        assertEquals(K * V / sin(THETA_E) * sin(THETA_LOCAL), terrainCorrect(initialized(false, ELLIPSOID, true)), 1e-12);
        assertEquals(K * V / sin(THETA_E) * sin(THETA_LOCAL), terrainCorrect(initialized(false, DEM, true)), 1e-12);
    }

    @Test
    @STTM("SNAP-4412")
    public void detectedProductNeedsTheIncidenceGrid() {
        try {
            terrainCorrect(initialized(false, DEM, false));
            fail("no incidence angle to normalise with");
        } catch (OperatorException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("incidence angle"));
        }
    }

    /** A Beta0 or Gamma0 band of a calibrated product was taken for sigma0, by terrain correction and Calibration. */
    @Test
    @STTM("SNAP-4412")
    public void aCalibratedBandIsConvertedFromItsQuantity() throws Exception {
        final double[] sigma0 = {0.3, 0.3 * Math.cos(Math.toRadians(THETA_E)), 0.3 * sin(THETA_E)};
        final String[] names = {"Sigma0_VV", "Gamma0_VV", "Beta0_VV"};
        for (int b = 0; b < 3; b++) {
            final Product p = new Product("iceye", "GRD", 100, 100);
            p.setStartTime(AbstractMetadata.parseUTC("01-JAN-2026 00:00:00.000"));
            p.setEndTime(AbstractMetadata.parseUTC("01-JAN-2026 00:00:10.000"));
            final org.esa.snap.core.datamodel.Band band = p.addBand(names[b], ProductData.TYPE_FLOAT32);
            band.setUnit(Unit.INTENSITY);
            final float[] data = new float[100 * 100];
            java.util.Arrays.fill(data, 0.3f);
            band.setData(ProductData.createInstance(data));
            final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
            AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot());
            AbstractMetadata.setAttribute(abs, AbstractMetadata.MISSION, "ICEYE");
            AbstractMetadata.setAttribute(abs, AbstractMetadata.SAMPLE_TYPE, "DETECTED");
            AbstractMetadata.setAttribute(abs, AbstractMetadata.calibration_factor, K);
            AbstractMetadata.setAttribute(abs, AbstractMetadata.abs_calibration_flag, 1);
            AbstractMetadata.setAttribute(abs, AbstractMetadata.radar_frequency, 9650.0);
            final float t = (float) THETA_E;
            p.addTiePointGrid(new TiePointGrid("incident_angle", 2, 2, 0, 0, 100, 100, new float[]{t, t, t, t}));
            final IceyeCalibrator c = new IceyeCalibrator();
            c.initialize(null, p, p, true, false);
            assertEquals(names[b], sigma0[b] * sin(THETA_LOCAL) / sin(THETA_E), c.applyCalibration(0.3, 10, 10, 0, 0, 0,
                    THETA_LOCAL, "Sigma0_VV", "VV", Unit.UnitType.INTENSITY, null, names[b]), 1e-8);

            final eu.esa.sar.calibration.gpf.CalibrationOp op =
                    (eu.esa.sar.calibration.gpf.CalibrationOp) new eu.esa.sar.calibration.gpf.CalibrationOp.Spi().createOperator();
            op.setSourceProduct(p);
            final float[] v = new float[1];
            op.getTargetProduct().getBand("Sigma0_VV").readPixels(5, 5, 1, 1, v);
            assertEquals("calibration of " + names[b], sigma0[b], v[0], 1e-6);
        }
    }
}
