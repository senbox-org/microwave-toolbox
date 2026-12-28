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
package eu.esa.sar.iogdal.alos2;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Before;
import org.junit.Test;
import org.junit.After;

import java.io.File;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * ALOS-2 PALSAR-2 GeoTIFF reader on a real Level 1.5 product.
 */
public class TestAlos2GeoTiffProductReader extends ReaderTest {

    /** summary.txt has Lbi_ProcessLevel="1.5": map-projected on the ellipsoid, no DEM. */
    private final static File level15 = new File(TestData.inputSAR +
            "ALOS2/GeoTiff/0000021461_001001_ALOS2004060740-140620/summary.txt");

    public TestAlos2GeoTiffProductReader() {
        super(new Alos2GeoTiffProductReaderPlugIn());
    }

    @Before
    public void setUp() {
        // If the file does not exist: the test will be ignored
        assumeTrue(level15 + " not found", TestData.checkAvailable(level15));
    }

    @Test
    @STTM("SNAP-4380")
    public void testLevel15IsNotFlaggedTerrainCorrected() throws Exception {
        final Product prod = testReader(level15.toPath());
        assertNotNull(prod);
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(prod);
        assertEquals("ALOS2", absRoot.getAttributeString(AbstractMetadata.MISSION));
        assertEquals(0, absRoot.getAttributeInt(AbstractMetadata.is_terrain_corrected));
    }

    /** Disposes every product read with testReader, also when a test fails. */
    @After
    public void tearDown() throws IOException {
        close();
    }
}
