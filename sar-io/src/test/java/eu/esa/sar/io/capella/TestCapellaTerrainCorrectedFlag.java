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
package eu.esa.sar.io.capella;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Which Capella product types are flagged as DEM terrain corrected.
 */
public class TestCapellaTerrainCorrectedFlag {

    @Test
    @STTM("SNAP-4380")
    public void geoIsTerrainCorrected() {
        assertTrue(CapellaProductDirectory.isTerrainCorrectedProductType("GEO"));
    }

    @Test
    @STTM("SNAP-4380")
    public void gecAndSlcAreNotTerrainCorrected() {
        assertFalse(CapellaProductDirectory.isTerrainCorrectedProductType("GEC"));
        assertFalse(CapellaProductDirectory.isTerrainCorrectedProductType("SLC"));
        assertFalse(CapellaProductDirectory.isTerrainCorrectedProductType(null));
    }

    @Test
    @STTM("SNAP-4380")
    public void productTypeFollowsTheFileName() {
        assertEquals("GEC", CapellaProductDirectory.productTypeFromName("CAPELLA_C13_SP_GEC_HH_20240101000000_20240101000010"));
        assertEquals("GEO", CapellaProductDirectory.productTypeFromName("CAPELLA_C02_SM_GEO_HH_20201118185123_20201118185127"));
        assertEquals("SLC", CapellaProductDirectory.productTypeFromName("CAPELLA_C02_SP_SLC_HH_20201209213329_20201209213332"));
    }

    @Test
    @STTM("SNAP-4380")
    public void productTypeComesFromTheMetadataWhenPresent() {
        // The metadata's product_type wins over the file name; the name is only a fallback.
        assertEquals("GEC", CapellaProductDirectory.resolveProductType("GEC", "CAPELLA_C13_SP_GEO_HH_20240101000000_20240101000010"));
        assertEquals("GEO", CapellaProductDirectory.resolveProductType(" geo ", "renamed_product"));
        assertEquals("GEC", CapellaProductDirectory.resolveProductType(null, "CAPELLA_C13_SP_GEC_HH_20240101000000_20240101000010"));
        assertEquals("SLC", CapellaProductDirectory.resolveProductType("", "CAPELLA_C02_SP_SLC_HH_20201209213329_20201209213332"));
    }

    @Test
    @STTM("SNAP-4380")
    public void descriptionMatchesTheProductType() {
        assertEquals("Single Look Complex", CapellaProductDirectory.productDescription("SLC"));
        assertEquals("GEO", CapellaProductDirectory.productDescription("GEO"));
        assertEquals("GEC", CapellaProductDirectory.productDescription("GEC"));
        assertEquals("SICD", CapellaProductDirectory.productDescription("SICD"));
    }
}
