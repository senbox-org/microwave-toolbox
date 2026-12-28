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
package eu.esa.sar.io.pcidsk;

import com.bc.ceres.annotation.STTM;
import org.geotools.geometry.DirectPosition2D;
import org.geotools.referencing.CRS;
import org.junit.Test;
import org.opengis.geometry.DirectPosition;
import org.opengis.referencing.operation.MathTransform;

import static org.junit.Assert.assertEquals;

public class TestUTM2LatLon {

    /** The northing of a southern zone counts from 10,000 km: 1,000 km put the grids of NISAR L2 81 degrees off. */
    @Test
    @STTM("SNAP-4412")
    public void bothHemispheresMatchGeoTools() throws Exception {
        final Object[][] points = {{"EPSG:32633", "33 N", 350_000.0, 4_600_000.0}, {"EPSG:32719", "19 M", 620_000.0, 7_300_000.0},
                {"EPSG:32755", "55 M", 300_000.0, 9_990_000.0}, {"EPSG:32755", "55 M", 500_000.0, 5_200_000.0}};
        for (Object[] p : points) {
            final MathTransform toGeo = CRS.findMathTransform(CRS.decode((String) p[0], true), CRS.decode("EPSG:4326", true), true);
            final DirectPosition expected = toGeo.transform(new DirectPosition2D((double) p[2], (double) p[3]), null);
            final double[] actual = new UTM2LatLon().convertUTMToLatLong(p[1] + " " + p[2] + " " + p[3]);
            assertEquals(p[0] + " latitude", expected.getOrdinate(1), actual[0], 1e-5);
            assertEquals(p[0] + " longitude", expected.getOrdinate(0), actual[1], 1e-5);
        }
    }
}
