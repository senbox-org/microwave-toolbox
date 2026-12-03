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
package eu.esa.sar.commons;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;

import static org.junit.Assert.*;

public class TestSARGeometryValidator {

    private static Product product(final String name, final Integer terrainCorrectedFlag) {
        final Product p = new Product(name, "TEST", 10, 10);
        if (terrainCorrectedFlag != null) {
            final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
            absRoot.setAttributeInt(AbstractMetadata.is_terrain_corrected, terrainCorrectedFlag);
        }
        return p;
    }

    @Test
    @STTM("SNAP-4380")
    public void testIsTerrainCorrectedReadsTheFlag() {
        assertTrue(SARGeometryValidator.isTerrainCorrected(product("flagged", 1)));
        assertFalse(SARGeometryValidator.isTerrainCorrected(product("unflagged", 0)));
        final Product bare = product("bare", null);
        assertFalse("no abstracted metadata means no flag", SARGeometryValidator.isTerrainCorrected(bare));
        assertFalse("reading the flag must not add an abstracted metadata header",
                AbstractMetadata.hasAbstractedMetadata(bare));
    }

    @Test
    @STTM("SNAP-4380")
    public void testLegacyAbstractedMetadataElementIsRead() {
        final Product p = new Product("legacy", "TEST", 10, 10);
        final MetadataElement legacy = new MetadataElement("Abstracted Metadata");
        legacy.setAttributeInt(AbstractMetadata.is_terrain_corrected, 1);
        p.getMetadataRoot().addElement(legacy);
        assertTrue(SARGeometryValidator.isTerrainCorrected(p));
    }

    @Test
    @STTM("SNAP-4380")
    public void testIsGeocodedWhenMapProjectionIsSetOnATiePointProduct() {
        // RADARSAT-2 SSG/SPG and RCM GCD/GCC geocoded at a base elevation: map grid, tie-point
        // geo-coding, not flagged terrain corrected, map_projection names the projection
        final Product ssg = product("ellipsoid_ssg", 0);
        AbstractMetadata.getAbstractedMetadata(ssg).setAttributeString(AbstractMetadata.map_projection,
                "UTM Zone 10 N / WGS 1984");
        assertTrue(SARGeometryValidator.isGeocoded(ssg));
        assertTrue(SARGeometryValidator.isMapProjected(ssg));
        assertFalse(SARGeometryValidator.isTerrainCorrected(ssg));

        assertFalse("an empty map_projection is radar geometry", SARGeometryValidator.isMapProjected(product("radar", 0)));
        final Product bare = product("bare", null);
        assertFalse(SARGeometryValidator.isGeocoded(bare));
        assertFalse("the check must not add an abstracted metadata header", AbstractMetadata.hasAbstractedMetadata(bare));
    }

    @Test
    @STTM("SNAP-4380")
    public void testIsGeocodedIsFlagOrCrsGeoCoding() throws Exception {
        assertTrue(SARGeometryValidator.isGeocoded(product("flagged", 1)));
        assertFalse(SARGeometryValidator.isGeocoded(product("radar", 0)));

        final Product crs = product("crs", 0);
        crs.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, 10, 10, 10.0, 50.0, 0.01, 0.01));
        assertTrue("a CrsGeoCoding is map-projected even without the flag", SARGeometryValidator.isGeocoded(crs));
    }

    @Test
    @STTM("SNAP-4380")
    public void testCheckIfTerrainCorrectedRefusesAFlaggedProduct() {
        try {
            SARGeometryValidator.checkIfTerrainCorrected(product("RS2_SSG_scene", 1), "Terrain-Flattening");
            fail("a product flagged is_terrain_corrected = 1 must be refused");
        } catch (OperatorException expected) {
            final String m = expected.getMessage();
            assertTrue("message should start with the operator, was: " + m, m.startsWith("Terrain-Flattening: "));
            assertTrue("message should say what is required, was: " + m, m.contains("must be in radar geometry"));
            assertFalse("message must not name other operators, was: " + m, m.contains("terrain flattened"));
            assertTrue("message should name the product, was: " + m, m.contains("'RS2_SSG_scene'"));
            assertTrue("message should say it is already terrain corrected, was: " + m,
                    m.contains("already terrain corrected"));
            assertTrue("message should name the flag, was: " + m, m.contains("is_terrain_corrected = 1"));
        }
    }

    @Test
    @STTM("SNAP-4380")
    public void testCheckIfTerrainCorrectedAcceptsRadarGeometry() {
        SARGeometryValidator.checkIfTerrainCorrected(product("radar", 0), "Terrain-Correction");
        final Product bare = product("bare", null);
        SARGeometryValidator.checkIfTerrainCorrected(bare, "Terrain-Correction");
        assertFalse("the check must not add an abstracted metadata header", AbstractMetadata.hasAbstractedMetadata(bare));
    }
}
