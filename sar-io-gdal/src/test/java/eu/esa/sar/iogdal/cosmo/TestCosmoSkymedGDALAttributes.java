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
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** Missing or malformed attributes do not abort the open (review 3f). Data-free. */
public class TestCosmoSkymedGDALAttributes {

    @Test
    @STTM("SNAP-4412")
    public void presentMissingAndMalformedAttributes() {
        final MetadataElement elem = new MetadataElement("attribs");
        elem.setAttributeString("Orbit Number", " 1234 ");
        elem.setAttributeString("PRF", "3000.5");
        elem.setAttributeString("Broken", "n/a");

        assertEquals(1234, CosmoSkymedGDALProductDirectory.getInt(elem, "Orbit Number"));
        assertEquals(3000.5, CosmoSkymedGDALProductDirectory.getDouble(elem, "PRF"), 0);
        assertEquals(AbstractMetadata.NO_METADATA, CosmoSkymedGDALProductDirectory.getInt(elem, "Track Number"));
        assertEquals(AbstractMetadata.NO_METADATA, CosmoSkymedGDALProductDirectory.getDouble(elem, "Broken"), 0);
        assertEquals(AbstractMetadata.NO_METADATA, CosmoSkymedGDALProductDirectory.getDouble(null, "PRF"), 0);
    }

    @Test
    @STTM("SNAP-4412")
    public void noMetadataSurvivesUnitConversion() {
        assertEquals(AbstractMetadata.NO_METADATA, CosmoSkymedGDALProductDirectory.perMillion(AbstractMetadata.NO_METADATA), 0);
        assertEquals(3.0, CosmoSkymedGDALProductDirectory.perMillion(3e6), 0);
    }

    @Test
    @STTM("SNAP-4412")
    public void requiredAttributeRaises() throws Exception {
        final MetadataElement elem = new MetadataElement("attribs");
        elem.setAttributeString("Rescaling Factor", "2.5");
        assertEquals(2.5, CosmoSkymedGDALProductDirectory.getRequiredDouble(elem, "Rescaling Factor"), 0);
        try {
            CosmoSkymedGDALProductDirectory.getRequiredDouble(elem, "Radar Frequency");
            org.junit.Assert.fail("missing required attribute must raise");
        } catch (java.io.IOException expected) {
            org.junit.Assert.assertTrue(expected.getMessage().contains("Radar Frequency"));
        }
    }
}
