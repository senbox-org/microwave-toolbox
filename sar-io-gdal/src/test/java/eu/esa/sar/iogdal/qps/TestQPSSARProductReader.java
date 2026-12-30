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
package eu.esa.sar.iogdal.qps;

import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.datamodel.GcpGeoCoding;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.dataio.gdal.GDALLoader;
import org.esa.snap.dataio.gdal.drivers.Band;
import org.esa.snap.dataio.gdal.drivers.Dataset;
import org.esa.snap.dataio.gdal.drivers.Driver;
import org.esa.snap.dataio.gdal.drivers.GCP;
import org.esa.snap.dataio.gdal.drivers.GDAL;
import org.esa.snap.dataio.gdal.drivers.GDALConstConstants;
import org.geotools.referencing.CRS;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** QPS-SAR GeoTIFFs read tile by tile, on synthetic files: there is no QPS data to test with. */
public class TestQPSSARProductReader {

    private static final int W = 30, H = 20;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** A GeoTIFF of these bands, pixel (x, y) of band b being 100 * b + x + W * y, with 3 x 3 GCPs. */
    private File geoTiff(final String name, final int bands) throws IOException {
        GDALLoader.ensureGDALInitialised();
        final File file = new File(tmp.getRoot(), name);
        final Driver driver = GDAL.getDriverByName("GTiff");
        try (Dataset ds = driver.create(file.getPath(), W, H, bands, GDALConstConstants.gdtInt16())) {
            for (int b = 1; b <= bands; b++) {
                final short[] data = new short[W * H];
                for (int k = 0; k < data.length; k++) {
                    data[k] = (short) (100 * (b - 1) + k);
                }
                try (Band band = ds.getRasterBand(b)) {
                    band.writeRaster(0, 0, W, H, GDALConstConstants.gdtInt16(), data);
                }
            }
            final List<GCP> gcps = new ArrayList<>();
            for (int y = 0; y <= H; y += H / 2) {
                for (int x = 0; x <= W; x += W / 2) {
                    gcps.add(GCP.create(x, y, 130 + x / 1000.0, 35 - y / 1000.0, 0));
                }
            }
            ds.setGCPs(gcps, CRS.decode("EPSG:4326").toWKT());
        } catch (Exception e) {
            throw new IOException(e);
        }
        return file;
    }

    private static Product read(final File file) throws IOException {
        return new QPSSARProductReaderPlugIn().createReaderInstance().readProductNodes(file, null);
    }

    @Test
    public void slcHasItsIAndQ() throws Exception {
        final Product product = read(geoTiff("QPSSAR2_SM_SLC_20250101.tif", 2));
        try {
            final int[] i = new int[W * H], q = new int[W * H];
            product.getBand("i_VV").readPixels(0, 0, W, H, i);
            product.getBand("q_VV").readPixels(0, 0, W, H, q);
            assertEquals(0, i[0]);
            assertEquals(W * H - 1, i[W * H - 1]);
            assertEquals(100, q[0]);
            assertNotNull(product.getBand("Intensity_VV"));
            assertTrue("geocoded by its GCPs", product.getSceneGeoCoding() instanceof GcpGeoCoding);
            assertEquals(35 - 10 / 1000.0, product.getSceneGeoCoding()
                    .getGeoPos(new org.esa.snap.core.datamodel.PixelPos(15, 10), null).lat, 1e-6);
        } finally {
            product.dispose();
        }
    }

    @Test
    public void grdHasItsAmplitude() throws Exception {
        final Product product = read(geoTiff("QPSSAR2_SM_GRD_20250101.tif", 1));
        try {
            final int[] a = new int[4];
            product.getBand("Amplitude_VV").readPixels(1, 1, 2, 2, a);
            assertArrayEquals(new int[]{W + 1, W + 2, 2 * W + 1, 2 * W + 2}, a);
            assertEquals(9, product.getGcpGroup().getNodeCount());
        } finally {
            product.dispose();
        }
    }

    /** One band named SLC was opened as the amplitude of a detected product. */
    @Test
    public void slcOfOneBandRaises() throws Exception {
        try {
            read(geoTiff("QPSSAR2_SM_SLC_ONE.tif", 1)).dispose();
            fail("an SLC of one band was opened");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("bands"));
        }
    }

    @Test
    public void aNameWithoutAnExtensionIsNotClaimed() throws Exception {
        assertEquals(DecodeQualification.UNABLE, new QPSSARProductReaderPlugIn()
                .getDecodeQualification(tmp.newFile("QPSSAR2")));
    }

    /** Name tokens, not substrings: every SLC was a spotlight ("SL") and every GRD level 1.2 ("GR"). */
    @Test
    public void productInfoFromNameTokens() {
        final QPSSARProductReader.ProductInfo slc = QPSSARProductReader.parseProductInfo("QPS-SAR-6_SM_SLC_20240101.tif");
        assertEquals("SLC", slc.productType);
        assertEquals("Stripmap", slc.mode);
        assertEquals("1.1", slc.level);
        final QPSSARProductReader.ProductInfo spot = QPSSARProductReader.parseProductInfo("QPS-SAR-2_SL_GRD_20240101.tif");
        assertEquals("Spotlight", spot.mode);
        assertEquals("GRD", spot.productType);
        assertEquals("1.2", spot.level);
    }

    @Test
    public void lookSideFromTheSidecar() {
        final org.jdom2.Element root = new org.jdom2.Element("product");
        final org.jdom2.Element acquisition = new org.jdom2.Element("acquisition");
        acquisition.addContent(new org.jdom2.Element("LookDirection").setText("LEFT"));
        root.addContent(acquisition);
        assertEquals("left", QPSSARProductReader.findLookSide(root));
        assertEquals(null, QPSSARProductReader.findLookSide(new org.jdom2.Element("product")));
    }
}
