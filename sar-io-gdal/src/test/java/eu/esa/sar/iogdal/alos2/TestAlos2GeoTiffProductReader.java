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
import static org.junit.Assert.assertTrue;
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

    /**
     * The metadata that was made up or missing: no calibration factor (ALOS calibration gave Infinity), right looking
     * for this left-looking scene, no pass, and the GeoTIFF's map grid read without writing a .ovr beside it.
     */
    @Test
    public void testCalibrationLookSidePassAndGeoCoding() throws Exception {
        final File overview = new File(level15.getParentFile(), "IMG-HH-ALOS2004060740-140620-UBDL1.5GUA.tif.ovr");
        final long overviewModified = overview.exists() ? overview.lastModified() : -1;

        final Product prod = testReader(level15.toPath());
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(prod);
        assertEquals(-83.0, absRoot.getAttributeDouble(AbstractMetadata.calibration_factor), 1e-6);
        assertEquals("left", absRoot.getAttributeString(AbstractMetadata.antenna_pointing));
        assertEquals("ASCENDING", absRoot.getAttributeString(AbstractMetadata.PASS));
        assertEquals("HH", absRoot.getAttributeString(AbstractMetadata.mds1_tx_rx_polar));
        assertEquals("HV", absRoot.getAttributeString(AbstractMetadata.mds2_tx_rx_polar));
        assertEquals(27233, prod.getSceneRasterWidth());
        assertEquals(32294, prod.getSceneRasterHeight());

        // the map grid: summary corners are within a pixel or so of the CRS geocoding
        final org.esa.snap.core.datamodel.GeoCoding gc = prod.getSceneGeoCoding();
        assertNotNull(gc);
        assertTrue(gc instanceof org.esa.snap.core.datamodel.CrsGeoCoding);
        final org.esa.snap.core.datamodel.GeoPos centre = gc.getGeoPos(
                new org.esa.snap.core.datamodel.PixelPos(prod.getSceneRasterWidth() / 2.0,
                        prod.getSceneRasterHeight() / 2.0), null);
        assertEquals(35.458, centre.lat, 0.05);
        assertEquals(138.738, centre.lon, 0.05);

        // pixels are read, and from the band's own corner
        final org.esa.snap.core.datamodel.Band band = prod.getBand("Amplitude_HH");
        final int[] pixels = new int[64 * 64];
        band.readPixels(prod.getSceneRasterWidth() / 2, prod.getSceneRasterHeight() / 2, 64, 64, pixels);
        assertTrue(java.util.Arrays.stream(pixels).anyMatch(v -> v != 0));

        assertEquals("no overview may be written into the product", overviewModified,
                overview.exists() ? overview.lastModified() : -1);
    }

    /** Disposes every product read with testReader, also when a test fails. */
    @After
    public void tearDown() throws IOException {
        close();
    }
}
