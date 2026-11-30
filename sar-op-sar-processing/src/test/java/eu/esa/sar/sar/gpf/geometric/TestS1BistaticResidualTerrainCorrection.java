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
package eu.esa.sar.sar.gpf.geometric;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.S1BistaticCorrection;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.sentinel1.gpf.TOPSARDeburstOp;
import eu.esa.sar.sentinel1.gpf.TOPSARSplitOp;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Product;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * Terrain-Correction's predicted radar position of a Rosamond corner reflector moves by the Sentinel-1
 * bistatic residual rank*PRI - (tau + tau_mid)/2 relative to applying no residual.
 * <p>
 * Reflector 14 of the JPL Rosamond list lies in IW2 (rank 8, PRF 1451.627112 Hz) at tau = 6.0055 ms; with
 * tau_mid = 5.8414 ms the residual is -0.4124 ms = -0.2006 lines (2.0556 ms each), i.e. about -2.8 m along
 * track: the reflector appears EARLIER than its geometric zero-Doppler time. The former residual,
 * +(tau - tau_first)/2 = +0.18 ms, moved it the other way. The snap-validation measurement (old model) found
 * the reflectors on average 4.7 m earlier than predicted; the new model predicts -5.0 m relative to the old.
 */
public class TestS1BistaticResidualTerrainCorrection {

    private static final File SLC = new File(TestData.inputSAR
            + "S1/corner_reflectors/JPL/Rosamond/S1A_IW_SLC__1SDV_20250415T135221_20250415T135248_058768_0747CA_07E0.SAFE.zip");

    // JPL Rosamond reflector 14 (2025-05-22 list, ellipsoidal height)
    private static final double LAT = 34.80544025;
    private static final double LON = -118.07892281;
    private static final double ALT = 661.1556;

    @Test
    @STTM("SNAP-4397")
    public void residualShiftsPredictedAzimuth() throws Exception {
        assumeTrue(SLC + " not found", SLC.exists());
        final Product slc = ProductIO.readProduct(SLC);
        try {
            final TOPSARSplitOp split = new TOPSARSplitOp();
            split.setSourceProduct(slc);
            split.setParameter("subswath", "IW2");
            split.setParameter("selectedPolarisations", new String[]{"VV"});
            final TOPSARDeburstOp deburst = new TOPSARDeburstOp();
            deburst.setSourceProduct(split.getTargetProduct());

            final RangeDopplerGeocodingOp tc = new RangeDopplerGeocodingOp();
            tc.setSourceProduct(deburst.getTargetProduct());
            tc.useAvgSceneHeight = true;   // no DEM needed to initialise
            tc.getTargetProduct();

            final Field residualField = RangeDopplerGeocodingOp.class.getDeclaredField("bistaticResidual");
            residualField.setAccessible(true);
            final S1BistaticCorrection residual = (S1BistaticCorrection) residualField.get(tc);
            assertNotNull("Sentinel-1 residual must be active", residual);
            assertArrayEquals(new String[]{"IW2"}, residual.getSwathNames());

            final double[] with = position(tc);
            residualField.set(tc, null);
            final double[] without = position(tc);

            final double lineTime = 2.055556299999998e-03;
            final double tau = 2 * with[2] / 299792458.0;
            assertEquals("reflector in IW2 near 6.0055 ms", 6.0055e-3, tau, 2e-6);
            final double expectedLines = (8 / 1.451627112193990e+03 - (tau + 5.841399527272036e-03) / 2) / lineTime;
            assertEquals(-0.2006, expectedLines, 0.002);
            assertEquals("azimuth shift [lines]", expectedLines, with[0] - without[0], 1e-4);
            assertEquals("range barely moves", 0.0, with[1] - without[1], 0.01);
        } finally {
            slc.dispose();
        }
    }

    /** {azimuthIndex, rangeIndex, slantRange} from the operator's own getPosition. */
    private static double[] position(final RangeDopplerGeocodingOp tc) throws Exception {
        final Class<?> pdClass = Class.forName(RangeDopplerGeocodingOp.class.getName() + "$PositionData");
        final Constructor<?> ctor = pdClass.getDeclaredConstructor();
        ctor.setAccessible(true);
        final Object data = ctor.newInstance();
        final Method getPosition = RangeDopplerGeocodingOp.class.getDeclaredMethod(
                "getPosition", double.class, double.class, double.class, pdClass);
        getPosition.setAccessible(true);
        assertEquals(Boolean.TRUE, getPosition.invoke(tc, LAT, LON, ALT, data));
        final double az = field(pdClass, data, "azimuthIndex");
        final double rg = field(pdClass, data, "rangeIndex");
        final double sr = field(pdClass, data, "slantRange");
        return new double[]{az, rg, sr};
    }

    private static double field(final Class<?> c, final Object o, final String name) throws Exception {
        final Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f.getDouble(o);
    }
}
