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
package eu.esa.sar.iogdal.alos2;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Which ALOS-2 GeoTIFF processing levels are flagged as DEM terrain corrected.
 */
public class TestAlos2GeoTiffTerrainCorrectedFlag {

    @Test
    @STTM("SNAP-4380")
    public void level21IsTerrainCorrected() {
        assertTrue(Alos2GeoTiffProductReader.isTerrainCorrectedLevel("2.1"));
    }

    @Test
    @STTM("SNAP-4380")
    public void level15IsNotTerrainCorrected() {
        assertFalse(Alos2GeoTiffProductReader.isTerrainCorrectedLevel("1.5"));
        assertFalse(Alos2GeoTiffProductReader.isTerrainCorrectedLevel(null));
    }
}
