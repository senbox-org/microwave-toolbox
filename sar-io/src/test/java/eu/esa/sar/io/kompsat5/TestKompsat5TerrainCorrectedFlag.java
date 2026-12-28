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
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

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

    @Test
    @STTM("SNAP-4412")
    public void wideSwathTypesFollowTheirStripMapForms() {
        assertTrue(K5Format.isTerrainCorrectedProductType("WTC_B"));
        assertFalse(K5Format.isTerrainCorrectedProductType("WEC_B"));
        assertEquals("UNIVERSAL TRANSVERSE MERCATOR",
                K5Format.getMapProjectionName("WTC_B", "UNIVERSAL TRANSVERSE MERCATOR"));
        assertEquals("WEC_B map grid", K5Format.getMapProjectionName("WEC_B", null));
    }

    private static String bandElement(final String mode, final String type, final boolean sbi, final boolean mbi) {
        final Product p = new Product("k5", type, 10, 10);
        final MetadataElement root = new MetadataElement("Root"), aux = new MetadataElement("Auxiliary");
        AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot()).addElement(aux);
        aux.addElement(root);
        root.setAttributeString("AcquisitionMode", mode);
        root.setAttributeString("ProductType", type);
        final MetadataElement swaths = new MetadataElement("SubSwaths"), swath = new MetadataElement("SubSwath");
        root.addElement(swaths);
        swaths.addElement(swath);
        if (sbi) {
            swath.addElement(new MetadataElement("SBI"));
        }
        if (mbi) {
            root.addElement(new MetadataElement("MBI"));
        }
        return K5Format.getBandElement(p).getName();
    }

    @Test
    @STTM("SNAP-4412")
    public void mapProjectedWideSwathIsDescribedByItsMosaic() {
        for (String type : new String[]{"GEC_B", "GTC_B", "WEC_B", "WTC_B"}) {
            assertEquals(type, "MBI", bandElement("WIDE SWATH", type, true, true));
            assertEquals(type, "SBI", bandElement("STANDARD", type, true, true));
            assertEquals(type, "MBI", bandElement("STANDARD", type, false, true)); // only the other one is there
        }
        assertEquals("SBI", bandElement("WIDE SWATH", "SCS_B", true, true));
        assertEquals("SBI", bandElement("WIDE SWATH", "GEC_B", true, false));
        try {
            bandElement("WIDE SWATH", "WEC_B", false, false);
            fail("no image description");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("SBI or MBI"));
        }
    }
}
