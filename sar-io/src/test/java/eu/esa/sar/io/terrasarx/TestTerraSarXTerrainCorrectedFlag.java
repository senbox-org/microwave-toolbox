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
package eu.esa.sar.io.terrasarx;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Which TerraSAR-X / TanDEM-X / PAZ product variants are flagged as DEM terrain corrected.
 */
public class TestTerraSarXTerrainCorrectedFlag {

    @Test
    @STTM("SNAP-4380")
    public void eecIsTerrainCorrected() {
        assertTrue(TerraSarXProductDirectory.isTerrainCorrected("EEC", "EEC_SE_"));
        assertTrue(TerraSarXProductDirectory.isTerrainCorrected(null, "EEC_RE_"));
        assertTrue(TerraSarXProductDirectory.isTerrainCorrected("", "EEC_SE_"));
    }

    @Test
    @STTM("SNAP-4380")
    public void gecSscAndMgdAreNotTerrainCorrected() {
        assertFalse(TerraSarXProductDirectory.isTerrainCorrected("GEC", "GEC_SE_"));
        assertFalse(TerraSarXProductDirectory.isTerrainCorrected("SSC", "SSC_"));
        assertFalse(TerraSarXProductDirectory.isTerrainCorrected("MGD", "MGD_RE_SC_S"));
        assertFalse(TerraSarXProductDirectory.isTerrainCorrected(null, null));
    }

    @Test
    @STTM("SNAP-4380")
    public void mapProductsNameTheirMapProjection() {
        assertEquals("UTM", TerraSarXProductDirectory.getMapProjectionName("GEC", "MAP", "UTM"));
        assertEquals("UPS", TerraSarXProductDirectory.getMapProjectionName("EEC", "MAP", "UPS"));
        // on a map grid even when mapProjection is missing from productVariantInfo
        assertEquals("EEC map grid", TerraSarXProductDirectory.getMapProjectionName("EEC", "MAP", ""));
        assertEquals("GEC map grid", TerraSarXProductDirectory.getMapProjectionName("GEC", null, null));
        assertEquals("MAP map grid", TerraSarXProductDirectory.getMapProjectionName(null, "MAP", null));
    }

    @Test
    @STTM("SNAP-4380")
    public void radarGeometryHasNoMapProjection() {
        assertNull(TerraSarXProductDirectory.getMapProjectionName("SSC", "SLANTRANGE", null));
        assertNull(TerraSarXProductDirectory.getMapProjectionName("MGD", "GROUNDRANGE", " "));
        assertNull(TerraSarXProductDirectory.getMapProjectionName(null, null, null));
    }
}
