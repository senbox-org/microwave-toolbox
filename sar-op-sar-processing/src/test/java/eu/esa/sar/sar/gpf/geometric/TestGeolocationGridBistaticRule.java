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
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Product;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.Field;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Ellipsoid-Correction-GG moves the geolocation-grid time to the image time by the Terrain-Correction bistatic
 * rule (SNAP-4397), because the providers' grids are zero-Doppler: the grid row differs from the range-Doppler
 * zero-Doppler row by well under a line, so the former fixed 2R/c (about 4 GRD lines for S1) was wrong.
 */
public class TestGeolocationGridBistaticRule {

    private static final File S1_GRD = new File(TestData.inputSAR
            + "S1/corner_reflectors/JPL/Rosamond/S1A_IW_GRDH_1SDV_20250427T135223_20250427T135248_058943_074EF3_3768.SAFE.zip");
    private static final File ASAR_IMS = TestData.inputASAR_IMS;

    @Test
    @STTM("SNAP-4397")
    public void sentinel1GrdUsesTheResidualOnAZeroDopplerGrid() throws Exception {
        assumeTrue(S1_GRD + " not found", S1_GRD.exists());
        final Product src = ProductIO.readProduct(S1_GRD);
        try {
            final GeolocationGridGeocodingOp op = new GeolocationGridGeocodingOp();
            op.setSourceProduct(src);
            op.getTargetProduct();
            assertEquals(Boolean.TRUE, field(op, "bulkBistaticApplied"));
            final S1BistaticCorrection residual = (S1BistaticCorrection) field(op, "bistaticResidual");
            assertNotNull(residual);
            assertArrayEquals(new String[]{"IW1", "IW2", "IW3"}, residual.getSwathNames());

            // {needed near, mid, far (h=0), needed mid (h=avg), grid - zero-Doppler mid} [lines]
            final double[] m = GeolocationGridConsistencyMeasurement.measure("S1 IW GRD Rosamond", src);
            assertEquals("S1 grid is zero-Doppler", 0.0, m[4], 0.3);
            // what GG must add is the residual (-0.27 lines at mid swath), nowhere near 2R/c (~4 lines)
            assertTrue(Math.abs(m[1]) < 0.5);
            assertTrue(Math.abs(m[3]) < 0.5);
        } finally {
            src.dispose();
        }
    }

    /** ASAR has no bistatic correction (flag 0): GG adds the one-way R/c, which the grid measurement confirms. */
    @Test
    @STTM("SNAP-4397")
    public void asarAddsOneWayBistaticTerm() throws Exception {
        assumeTrue(ASAR_IMS + " not found", ASAR_IMS.exists());
        final Product src = ProductIO.readProduct(ASAR_IMS);
        try {
            final GeolocationGridGeocodingOp op = new GeolocationGridGeocodingOp();
            op.setSourceProduct(src);
            op.getTargetProduct();
            assertEquals(Boolean.FALSE, field(op, "bulkBistaticApplied"));
            assertNull(field(op, "bistaticResidual"));

            final double[] m = GeolocationGridConsistencyMeasurement.measure("ASAR IMS subset", src);
            assertEquals("ASAR grid is zero-Doppler", 0.0, m[4], 0.1);
            // needed = R/c = 2.82 ms = 4.66 lines of 0.6052 ms; 2R/c would be 9.3 lines
            assertEquals(4.66, m[1], 0.1);
            assertFalse(Math.abs(m[1] - 9.3) < 1.0);
        } finally {
            src.dispose();
        }
    }

    private static Object field(final Object o, final String name) throws Exception {
        final Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }
}
