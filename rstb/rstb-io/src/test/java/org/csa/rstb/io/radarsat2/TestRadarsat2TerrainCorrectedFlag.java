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
package org.csa.rstb.io.radarsat2;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * A geocoded product is flagged as DEM terrain corrected only when mapProjection/elevationCorrection names a DEM.
 */
public class TestRadarsat2TerrainCorrectedFlag {

    private static MetadataElement mapProjection(final String elevationCorrection) {
        final MetadataElement elem = new MetadataElement("mapProjection");
        elem.setAttributeString("elevationCorrection", elevationCorrection);
        return elem;
    }

    @Test
    @STTM("SNAP-4380")
    public void geocodedWithDemIsTerrainCorrected() {
        assertTrue(Radarsat2ProductDirectory.isTerrainCorrected("SSG", mapProjection("Fine DEM")));
        assertTrue(Radarsat2ProductDirectory.isTerrainCorrected("SPG", mapProjection("Coarse DEM")));
    }

    @Test
    @STTM("SNAP-4380")
    public void geocodedWithBaseElevationIsNotTerrainCorrected() {
        assertFalse(Radarsat2ProductDirectory.isTerrainCorrected("SSG", mapProjection("Base")));
        assertFalse(Radarsat2ProductDirectory.isTerrainCorrected("SSG", null));
    }

    @Test
    @STTM("SNAP-4380")
    public void radarGeometryIsNotTerrainCorrected() {
        assertFalse(Radarsat2ProductDirectory.isTerrainCorrected("SGF", mapProjection("Fine DEM")));
        assertFalse(Radarsat2ProductDirectory.isTerrainCorrected(null, mapProjection("Fine DEM")));
    }

    private static MetadataElement geographicInformation(final String descriptor, final String zone,
                                                         final String hemisphere, final String elevationCorrection) {
        final MetadataElement geo = new MetadataElement("geographicInformation");
        final MetadataElement mapProjection = mapProjection(elevationCorrection);
        if (descriptor != null) {
            mapProjection.setAttributeString("mapProjectionDescriptor", descriptor);
        }
        if (zone != null) {
            final MetadataElement utm = new MetadataElement("utmProjectionParameters");
            utm.setAttributeString("utmZone", zone);
            utm.setAttributeString("hemisphere", hemisphere);
            mapProjection.addElement(utm);
        }
        geo.addElement(mapProjection);
        final MetadataElement ellipsoid = new MetadataElement("referenceEllipsoidParameters");
        ellipsoid.setAttributeString("ellipsoidName", "WGS 1984");
        geo.addElement(ellipsoid);
        return geo;
    }

    @Test
    @STTM("SNAP-4380")
    public void geocodedProductNamesItsMapProjectionWhateverTheElevationCorrection() {
        assertEquals("UTM Zone 10 N / WGS 1984",
                Radarsat2ProductDirectory.getMapProjectionName("SSG", geographicInformation("UTM", "10", "N", "Fine DEM")));
        // ellipsoid corrected at a base elevation: on a map grid as well, so it must be named too
        assertEquals("UTM Zone 14 N / WGS 1984",
                Radarsat2ProductDirectory.getMapProjectionName("SPG", geographicInformation("UTM", "14", "N", "Base")));
        assertEquals("LCC / WGS 1984",
                Radarsat2ProductDirectory.getMapProjectionName("SSG", geographicInformation("LCC", null, null, "Base")));
    }

    @Test
    @STTM("SNAP-4380")
    public void geocodedProductWithoutProjectionDetailsIsStillNamed() {
        assertEquals("SSG map grid", Radarsat2ProductDirectory.getMapProjectionName("SSG", null));
        assertEquals("SSG map grid / WGS 1984",
                Radarsat2ProductDirectory.getMapProjectionName("SSG", geographicInformation(null, null, null, "Base")));
    }

    @Test
    @STTM("SNAP-4380")
    public void radarGeometryProductHasNoMapProjection() {
        assertNull(Radarsat2ProductDirectory.getMapProjectionName("SGF", geographicInformation("UTM", "10", "N", "Fine DEM")));
        assertNull(Radarsat2ProductDirectory.getMapProjectionName("SLC", null));
        assertNull(Radarsat2ProductDirectory.getMapProjectionName(null, null));
    }
}
