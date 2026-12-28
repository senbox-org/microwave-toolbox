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
package eu.esa.sar.io.cosmo;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Which COSMO-SkyMed product types the NetCDF reader flags as DEM terrain corrected.
 */
public class TestCosmoSkymedTerrainCorrectedFlag {

    @Test
    @STTM("SNAP-4380")
    public void gtcIsTerrainCorrected() {
        assertTrue(CosmoSkymedNetCDFReader.isTerrainCorrectedProductType("GTC_B"));
        assertTrue(CosmoSkymedNetCDFReader.isTerrainCorrectedProductType("GTC_A"));
    }

    @Test
    @STTM("SNAP-4380")
    public void gecScsAndDgmAreNotTerrainCorrected() {
        assertFalse(CosmoSkymedNetCDFReader.isTerrainCorrectedProductType("GEC_B"));
        assertFalse(CosmoSkymedNetCDFReader.isTerrainCorrectedProductType("SCS_B"));
        assertFalse(CosmoSkymedNetCDFReader.isTerrainCorrectedProductType("DGM_B"));
        assertFalse(CosmoSkymedNetCDFReader.isTerrainCorrectedProductType(null));
    }

    @Test
    @STTM("SNAP-4380")
    public void gecAndGtcNameTheirMapProjection() {
        assertEquals("UTM", CosmoSkymedNetCDFReader.getMapProjectionName("GEC_B", "UTM"));
        assertEquals("UTM", CosmoSkymedNetCDFReader.getMapProjectionName("GTC_B", "UTM"));
        assertEquals("GTC_B map grid", CosmoSkymedNetCDFReader.getMapProjectionName("GTC_B", null));
        assertEquals("GEC_B map grid", CosmoSkymedNetCDFReader.getMapProjectionName("GEC_B", " "));
    }

    @Test
    @STTM("SNAP-4380")
    public void radarGeometryHasNoMapProjection() {
        assertNull(CosmoSkymedNetCDFReader.getMapProjectionName("SCS_B", "SLANT RANGE/AZIMUTH"));
        assertNull(CosmoSkymedNetCDFReader.getMapProjectionName("DGM_B", "GROUND RANGE/AZIMUTH"));
        assertNull(CosmoSkymedNetCDFReader.getMapProjectionName(null, null));
    }
}
