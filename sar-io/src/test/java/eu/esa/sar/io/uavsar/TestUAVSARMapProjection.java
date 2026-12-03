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
package eu.esa.sar.io.uavsar;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * UAVSAR GRD products are on a geographic lat/lon grid but get a tie-point geo-coding from the
 * corner coordinates, so the reader names the map projection.
 */
public class TestUAVSARMapProjection {

    @Test
    @STTM("SNAP-4380")
    public void grdIsOnAGeographicGrid() {
        assertEquals("Geographic Lat/Lon (WGS84)", UAVSARReader.getMapProjectionName("GRD"));
    }

    @Test
    @STTM("SNAP-4380")
    public void slcAndMlcAreInRadarGeometry() {
        assertNull(UAVSARReader.getMapProjectionName("SLC"));
        assertNull(UAVSARReader.getMapProjectionName("MLC"));
        assertNull(UAVSARReader.getMapProjectionName("DAT"));
        assertNull(UAVSARReader.getMapProjectionName(null));
    }
}
