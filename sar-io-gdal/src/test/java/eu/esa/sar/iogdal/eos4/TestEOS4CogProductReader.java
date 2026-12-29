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
package eu.esa.sar.iogdal.eos4;

import org.esa.snap.core.datamodel.GcpGeoCoding;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.dataio.gdal.GDALLoader;
import org.esa.snap.dataio.gdal.drivers.Band;
import org.esa.snap.dataio.gdal.drivers.Dataset;
import org.esa.snap.dataio.gdal.drivers.GCP;
import org.esa.snap.dataio.gdal.drivers.GDAL;
import org.esa.snap.dataio.gdal.drivers.GDALConstConstants;
import org.geotools.referencing.CRS;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** EOS-04 products read tile by tile, on synthetic products: there is no EOS-04 data to test with. */
public class TestEOS4CogProductReader {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File product(final String productType, final int bands, final int... sizes) throws Exception {
        GDALLoader.ensureGDALInitialised();
        final File dir = tmp.newFolder();
        Files.write(new File(dir, EOS4CogProductReaderPlugIn.BAND_HEADER_NAME).toPath(), String.join("\n",
                "SatID=EOS-04", "ProductType=" + productType, "Node=Ascending",
                "SceneStartTime=01-JAN-2025 10:00:00.000", "SceneEndTime=01-JAN-2025 10:00:05.000").getBytes(
                StandardCharsets.US_ASCII));
        final String[] pols = {"HH", "HV"};
        for (int p = 0; p < sizes.length / 2; p++) {
            final int w = sizes[2 * p], h = sizes[2 * p + 1];
            final File scene = new File(dir, "scene_" + pols[p]);
            assertTrue(scene.mkdir());
            try (Dataset ds = GDAL.getDriverByName("GTiff").create(new File(scene, "imagery_" + pols[p] + ".tif")
                    .getPath(), w, h, bands, GDALConstConstants.gdtInt16())) {
                for (int b = 1; b <= bands; b++) {
                    final short[] data = new short[w * h];
                    for (int k = 0; k < data.length; k++) {
                        data[k] = (short) (1000 * p + 100 * (b - 1) + k);
                    }
                    try (Band band = ds.getRasterBand(b)) {
                        band.writeRaster(0, 0, w, h, GDALConstConstants.gdtInt16(), data);
                    }
                }
                final List<GCP> gcps = new ArrayList<>();
                for (int y = 0; y <= h; y += h / 2) {
                    for (int x = 0; x <= w; x += w / 2) {
                        gcps.add(GCP.create(x, y, 77 + x / 1000.0, 13 - y / 1000.0, 0));
                    }
                }
                ds.setGCPs(gcps, CRS.decode("EPSG:4326").toWKT());
            }
        }
        return new File(dir, EOS4CogProductReaderPlugIn.BAND_HEADER_NAME);
    }

    private static Product read(final File file) throws IOException {
        return new EOS4CogProductReaderPlugIn().createReaderInstance().readProductNodes(file, null);
    }

    @Test
    public void grdIsReadAndGeocodedByItsGcps() throws Exception {
        final Product product = read(product("GROUND_RANGE", 1, 20, 10, 20, 10));
        try {
            final int[] hh = new int[2], hv = new int[2];
            product.getBand("Amplitude_HH").readPixels(1, 1, 2, 1, hh);
            product.getBand("Amplitude_HV").readPixels(1, 1, 2, 1, hv);
            assertArrayEquals(new int[]{21, 22}, hh);
            assertArrayEquals(new int[]{1021, 1022}, hv);
            assertTrue(product.getSceneGeoCoding() instanceof GcpGeoCoding);
            assertEquals(13 - 5 / 1000.0, product.getSceneGeoCoding().getGeoPos(new PixelPos(10, 5), null).lat, 1e-6);
        } finally {
            product.dispose();
        }
    }

    /** The plug-in claims an imagery file in scene_<pol>/: its BAND_META.txt was looked for beside it. */
    @Test
    public void anImageryFileOpensTheProduct() throws Exception {
        final File header = product("GROUND_RANGE", 1, 20, 10, 20, 10);
        final File imagery = new File(header.getParentFile(), "scene_HH/imagery_HH.tif");
        assertEquals(org.esa.snap.core.dataio.DecodeQualification.INTENDED,
                new EOS4CogProductReaderPlugIn().getDecodeQualification(imagery));
        final Product product = read(imagery);
        try {
            org.junit.Assert.assertNotNull(product.getBand("Amplitude_HH"));
            org.junit.Assert.assertNotNull(product.getBand("Amplitude_HV"));
        } finally {
            product.dispose();
        }
    }

    @Test
    public void slcOfOneBandRaises() throws Exception {
        try {
            read(product("SLANT_RANGE", 1, 20, 10)).dispose();
            fail("an SLC of one band was opened");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("bands"));
        }
    }

    @Test
    public void imagesOfDifferentSizesRaise() throws Exception {
        try {
            read(product("GROUND_RANGE", 1, 20, 10, 18, 10)).dispose();
            fail("images of different sizes were opened as one product");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("size"));
        }
    }

    @Test
    public void onlyEos04SatIds() {
        assertTrue(EOS4CogProductReaderPlugIn.isEOS04SatId("EOS-04"));
        assertTrue(EOS4CogProductReaderPlugIn.isEOS04SatId("EOS04"));
        assertFalse("claimed by the RISAT-1 reader too", EOS4CogProductReaderPlugIn.isEOS04SatId("RISAT-1A"));
        assertFalse("X-band", EOS4CogProductReaderPlugIn.isEOS04SatId("EOS-01"));
        assertFalse(EOS4CogProductReaderPlugIn.isEOS04SatId("RISAT-1"));
        assertFalse("another ISRO mission", EOS4CogProductReaderPlugIn.isEOS04SatId("OCEANSAT-3"));
        assertFalse(EOS4CogProductReaderPlugIn.isEOS04SatId(null));
    }
}
