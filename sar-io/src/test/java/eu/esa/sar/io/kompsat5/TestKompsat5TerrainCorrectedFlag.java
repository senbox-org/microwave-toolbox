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
package eu.esa.sar.io.kompsat5;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Which KOMPSAT-5 product types are flagged as DEM terrain corrected.
 */
public class TestKompsat5TerrainCorrectedFlag {

    @Test
    @STTM("SNAP-4380")
    public void gtcIsTerrainCorrected() {
        assertTrue(K5Format.isTerrainCorrectedProductType("GTC_B"));
    }

    @Test
    @STTM("SNAP-4380")
    public void gecAndScsAreNotTerrainCorrected() {
        assertFalse(K5Format.isTerrainCorrectedProductType("GEC_B"));
        assertFalse(K5Format.isTerrainCorrectedProductType("SCS_B"));
        assertFalse(K5Format.isTerrainCorrectedProductType(null));
    }

    @Test
    @STTM("SNAP-4380")
    public void gecAndGtcNameTheirMapProjection() {
        assertEquals("UNIVERSAL TRANSVERSE MERCATOR",
                K5Format.getMapProjectionName("GEC_B", "UNIVERSAL TRANSVERSE MERCATOR"));
        assertEquals("UNIVERSAL TRANSVERSE MERCATOR",
                K5Format.getMapProjectionName("GTC_B", "UNIVERSAL TRANSVERSE MERCATOR"));
        // on a map grid even when the annotation does not name the projection
        assertEquals("GTC_B map grid", K5Format.getMapProjectionName("GTC_B", null));
        assertEquals("GEC_B map grid", K5Format.getMapProjectionName("GEC_B", "-"));
    }

    @Test
    @STTM("SNAP-4380")
    public void radarGeometryHasNoMapProjection() {
        assertNull(K5Format.getMapProjectionName("SCS_B", "SLANT RANGE"));
        assertNull(K5Format.getMapProjectionName("GRD_B", "GROUND RANGE"));
        assertNull(K5Format.getMapProjectionName(null, null));
    }
}
