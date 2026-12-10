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

import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import java.lang.reflect.Field;

import static org.junit.Assert.assertEquals;

/**
 * ICEYE radiometric normalisation used by terrain correction (review 2i): applyCalibration must agree with
 * computeTile (sigma0 = K*DN^2 for GRD, K*|DN|^2*sin(theta_e) for SLC), and applyRetroCalibration must undo it.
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
    public void ellipsoidMatchesComputeTile() throws Exception {
        assertEquals(K * V, apply(calibrator(false, ELLIPSOID), V), 1e-12);
        assertEquals(K * V * sin(THETA_E), apply(calibrator(true, ELLIPSOID), V), 1e-12);
    }

    @Test
    public void localIncidenceReplacesTheEllipsoidAngle() throws Exception {
        // SLC: K*|DN|^2 is beta0; GRD: K*DN^2 is sigma0 on the ellipsoid
        assertEquals(K * V * sin(THETA_LOCAL), apply(calibrator(true, DEM), V), 1e-12);
        assertEquals(K * V / sin(THETA_E) * sin(THETA_LOCAL), apply(calibrator(false, DEM), V), 1e-12);
    }

    @Test
    public void retroCalibrationUndoesCalibration() throws Exception {
        final double sigma0 = 0.0421;
        for (boolean complex : new boolean[]{false, true}) {
            final IceyeCalibrator c = calibrator(complex, ELLIPSOID);
            final double raw = c.applyRetroCalibration(10, 10, sigma0, "VV", Unit.UnitType.INTENSITY, null);
            assertEquals("complex=" + complex, sigma0, apply(c, raw), 1e-15);
        }
    }
}
