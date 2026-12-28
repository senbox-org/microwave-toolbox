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
package eu.esa.sar.io.saocom;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Which SAOCOM product types are flagged as DEM terrain corrected.
 */
public class TestSaocomTerrainCorrectedFlag {

    @Test
    @STTM("SNAP-4380")
    public void gtcIsTerrainCorrected() {
        assertTrue(SaocomProductDirectory.isTerrainCorrectedProductType("GTC"));
    }

    @Test
    @STTM("SNAP-4380")
    public void gecDiAndSlcAreNotTerrainCorrected() {
        assertFalse(SaocomProductDirectory.isTerrainCorrectedProductType("GEC"));
        assertFalse(SaocomProductDirectory.isTerrainCorrectedProductType("DI"));
        assertFalse(SaocomProductDirectory.isTerrainCorrectedProductType("SLC"));
        assertFalse(SaocomProductDirectory.isTerrainCorrectedProductType(null));
    }

    private static MetadataElement dataSetInfo(final String projection, final String parameters) {
        final MetadataElement elem = new MetadataElement("DataSetInfo");
        if (projection != null) {
            elem.setAttributeString("Projection", projection);
        }
        if (parameters != null) {
            // <ProjectionParameters Format="CUSTOM">...</ProjectionParameters> is read as an element
            final MetadataElement params = new MetadataElement("ProjectionParameters");
            params.setAttributeString("Format", "CUSTOM");
            params.setAttributeString("ProjectionParameters", parameters);
            elem.addElement(params);
        }
        return elem;
    }

    @Test
    @STTM("SNAP-4380")
    public void gecAndGtcNameTheirMapProjection() {
        final String utm = "+proj=utm +zone=20 +ellps=WGS84 +datum=WGS84 +units=m +no_defs +south";
        assertEquals(utm, SaocomProductDirectory.getMapProjectionName("GEC", dataSetInfo("GEOCODED_ELLIPSOID", utm)));
        assertEquals(utm, SaocomProductDirectory.getMapProjectionName("GTC", dataSetInfo("GEOCODED_TERRAIN", utm)));
        assertEquals("GEOCODED_ELLIPSOID",
                SaocomProductDirectory.getMapProjectionName("GEC", dataSetInfo("GEOCODED_ELLIPSOID", null)));
        assertEquals("GTC map grid", SaocomProductDirectory.getMapProjectionName("GTC", null));
    }

    @Test
    @STTM("SNAP-4380")
    public void radarGeometryHasNoMapProjection() {
        assertNull(SaocomProductDirectory.getMapProjectionName("DI", dataSetInfo("GROUND RANGE", null)));
        assertNull(SaocomProductDirectory.getMapProjectionName("SLC", dataSetInfo("SLANT RANGE", null)));
        assertNull(SaocomProductDirectory.getMapProjectionName(null, null));
    }
}
