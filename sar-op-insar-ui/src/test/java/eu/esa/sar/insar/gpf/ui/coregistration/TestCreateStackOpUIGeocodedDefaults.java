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
package eu.esa.sar.insar.gpf.ui.coregistration;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The CreateStack UI defaults to Product Geolocation offsets with resampling for a reference the
 * operator treats as geocoded (map-projected or {@code is_terrain_corrected = 1}), but not for a GSLC.
 */
public class TestCreateStackOpUIGeocodedDefaults {

    private static Product product(final String name, final boolean flagged, final boolean complex) {
        final Product p = new Product(name, "TEST", 10, 10);
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        absRoot.setAttributeInt(AbstractMetadata.is_terrain_corrected, flagged ? 1 : 0);
        if (complex) {
            addBand(p, "i_HH", Unit.REAL);
            addBand(p, "q_HH", Unit.IMAGINARY);
        } else {
            addBand(p, "Amplitude_HH", Unit.AMPLITUDE);
        }
        return p;
    }

    private static void addBand(final Product p, final String name, final String unit) {
        final Band b = p.addBand(name, ProductData.TYPE_FLOAT32);
        b.setUnit(unit);
    }

    @Test
    @STTM("SNAP-4380")
    public void testFlaggedTiePointReferenceDefaultsToGeolocationAndResampling() {
        final Product flagged = product("RS2_SSG", true, false);
        try {
            assertTrue("a flagged detected product is geocoded for the operator, so the UI must treat it so",
                    CreateStackOpUI.isGeocodedNonGslcReference(flagged));
        } finally {
            flagged.dispose();
        }
    }

    @Test
    @STTM("SNAP-4380")
    public void testMapProjectedReferenceDefaultsToGeolocationAndResampling() throws Exception {
        final Product mapProjected = product("TC", false, false);
        mapProjected.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, 10, 10, 10.0, 50.0, 0.01, 0.01));
        try {
            assertTrue(CreateStackOpUI.isGeocodedNonGslcReference(mapProjected));
        } finally {
            mapProjected.dispose();
        }
    }

    @Test
    @STTM("SNAP-4380")
    public void testRadarGeometryAndGslcReferencesKeepTheirDefaults() {
        final Product radar = product("radar", false, false);
        final Product gslc = product("scene", true, true);
        try {
            assertFalse(CreateStackOpUI.isGeocodedNonGslcReference(radar));
            assertFalse("a GSLC keeps the orbit / no-resampling InSAR defaults",
                    CreateStackOpUI.isGeocodedNonGslcReference(gslc));
            assertFalse(CreateStackOpUI.isGeocodedNonGslcReference(null));
        } finally {
            radar.dispose();
            gslc.dispose();
        }
    }
}
