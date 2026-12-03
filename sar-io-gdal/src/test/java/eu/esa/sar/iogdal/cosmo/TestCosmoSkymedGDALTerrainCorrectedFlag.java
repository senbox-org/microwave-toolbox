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
package eu.esa.sar.iogdal.cosmo;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Which COSMO-SkyMed product types the GeoTIFF reader flags as DEM terrain corrected.
 */
public class TestCosmoSkymedGDALTerrainCorrectedFlag {

    @Test
    @STTM("SNAP-4380")
    public void gtcIsTerrainCorrected() {
        assertTrue(CosmoSkymedGDALProductDirectory.isTerrainCorrectedProductType("GTC_B"));
    }

    @Test
    @STTM("SNAP-4380")
    public void gecScsAndDgmAreNotTerrainCorrected() {
        assertFalse(CosmoSkymedGDALProductDirectory.isTerrainCorrectedProductType("GEC_B"));
        assertFalse(CosmoSkymedGDALProductDirectory.isTerrainCorrectedProductType("SCS_B"));
        assertFalse(CosmoSkymedGDALProductDirectory.isTerrainCorrectedProductType("DGM_B"));
        assertFalse(CosmoSkymedGDALProductDirectory.isTerrainCorrectedProductType(null));
    }

    @Test
    @STTM("SNAP-4380")
    public void gecAndGtcNameTheirMapProjection() {
        assertEquals("UTM", CosmoSkymedGDALProductDirectory.getMapProjectionName("GEC_B", "UTM"));
        assertEquals("GEODETIC", CosmoSkymedGDALProductDirectory.getMapProjectionName("GTC_B", "GEODETIC"));
        assertEquals("GTC_B map grid", CosmoSkymedGDALProductDirectory.getMapProjectionName("GTC_B", null));
    }

    /** A DGM GeoTIFF annotates "Projection ID" = "GROUND RANGE/AZIMUTH": radar geometry, not a map projection. */
    @Test
    @STTM("SNAP-4380")
    public void radarGeometryHasNoMapProjection() {
        assertNull(CosmoSkymedGDALProductDirectory.getMapProjectionName("DGM_B", "GROUND RANGE/AZIMUTH"));
        assertNull(CosmoSkymedGDALProductDirectory.getMapProjectionName("SCS_B", "SLANT RANGE/AZIMUTH"));
        assertNull(CosmoSkymedGDALProductDirectory.getMapProjectionName(null, null));
    }
}
