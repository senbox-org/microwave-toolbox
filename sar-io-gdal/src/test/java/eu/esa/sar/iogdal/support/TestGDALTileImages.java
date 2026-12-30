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
package eu.esa.sar.iogdal.support;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.multilevel.MultiLevelImage;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.iogdal.iceye.IceyeCOGReaderPlugIn;
import eu.esa.sar.iogdal.iceye.IceyeOpenDataFixtures;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.dataio.gdal.reader.plugins.GTiffDriverProductReaderPlugIn;
import org.geotools.referencing.CRS;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.awt.Rectangle;
import java.awt.image.Raster;
import java.awt.image.RenderedImage;
import java.io.File;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/** The direct tile images hold what the GDAL reader's own images hold, without their cost per tile. */
public class TestGDALTileImages {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private static void assertSameImages(final File file) throws Exception {
        final Product gdal = new GTiffDriverProductReaderPlugIn().createReaderInstance().readProductNodes(file, null);
        try (GDALTileImages images = new GDALTileImages(file)) {
            assertEquals(gdal.getSceneRasterWidth(), images.getWidth());
            assertEquals(gdal.getSceneRasterHeight(), images.getHeight());
            for (int b = 0; b < gdal.getNumBands(); b++) {
                final Band band = gdal.getBandAt(b);
                final MultiLevelImage expected = band.getSourceImage();
                final MultiLevelImage actual = images.getImage(b);
                assertEquals(band.getDataType(), images.getDataType(b));
                assertEquals(band.getNoDataValue(), images.getNoDataValue(b), 0.0);
                assertEquals(expected.getModel().getLevelCount(), actual.getModel().getLevelCount());
                for (int level = 0; level < expected.getModel().getLevelCount(); level++) {
                    final String at = file.getName() + ' ' + band.getName() + " level " + level;
                    final RenderedImage e = expected.getImage(level), a = actual.getImage(level);
                    assertEquals(at, e.getWidth(), a.getWidth());
                    assertEquals(at, e.getHeight(), a.getHeight());
                    assertEquals(at, e.getSampleModel().getDataType(), a.getSampleModel().getDataType());
                    final Raster er = e.getData(), ar = a.getData();
                    assertArrayEquals(at,
                            er.getSamples(0, 0, e.getWidth(), e.getHeight(), 0, (double[]) null),
                            ar.getSamples(0, 0, e.getWidth(), e.getHeight(), 0, (double[]) null), 0.0);
                }
            }
        } finally {
            gdal.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void grdMatchesTheGdalReaderAtEveryLevel() throws Exception {
        assertSameImages(IceyeOpenDataFixtures.grdCog());
    }

    @Test
    @STTM("SNAP-4412")
    public void slcMatchesTheGdalReaderAtEveryLevel() throws Exception {
        assertSameImages(IceyeOpenDataFixtures.slcCog());
    }

    /**
     * The overviews of this file decimate by 4, 8 and 16. Level 1 has none and comes from full resolution; it is
     * checked against that, because the GDAL reader fills it from the wrong area of the image.
     */
    @Test
    @STTM("SNAP-4412")
    public void overviewLevelsMatchTheGdalReader() throws Exception {
        final File file = IceyeOpenDataFixtures.fullGrdCog();
        assumeTrue(file + " not found", TestData.checkAvailable(file));
        final Product gdal = new GTiffDriverProductReaderPlugIn().createReaderInstance().readProductNodes(file, null);
        try (GDALTileImages images = new GDALTileImages(file)) {
            final MultiLevelImage expected = gdal.getBandAt(0).getSourceImage(), actual = images.getImage(0);
            assertEquals(4, expected.getModel().getLevelCount());
            assertEquals(4, actual.getModel().getLevelCount());
            for (int level = 2; level < 4; level++) {
                final RenderedImage e = expected.getImage(level), a = actual.getImage(level);
                final int w = e.getWidth(), h = e.getHeight();
                assertEquals(w, a.getWidth());
                assertEquals(h, a.getHeight());
                for (Rectangle r : new Rectangle[]{new Rectangle(w / 2, h / 2, 100, 100),
                        new Rectangle(w - 100, h - 100, 100, 100)}) {
                    assertArrayEquals("level " + level + ' ' + r,
                            e.getData(r).getSamples(r.x, r.y, r.width, r.height, 0, (double[]) null),
                            a.getData(r).getSamples(r.x, r.y, r.width, r.height, 0, (double[]) null), 0.0);
                }
            }
            final Raster half = actual.getImage(1).getData(new Rectangle(5000, 4000, 100, 100));
            final Raster full = actual.getImage(0).getData(new Rectangle(10_000, 8000, 200, 200));
            for (int y = 0; y < 100; y++) {
                for (int x = 0; x < 100; x++) {
                    assertEquals(full.getSampleDouble(10_001 + 2 * x, 8001 + 2 * y, 0),
                            half.getSampleDouble(5000 + x, 4000 + y, 0), 0.0);
                }
            }
        } finally {
            gdal.dispose();
        }
    }

    /** 32 tiles of the 15.8 GB SLC took about five minutes through the mosaic. */
    @Test(timeout = 60_000)
    @STTM("SNAP-4412")
    public void fullSlcTilesAndOverviewAreRead() throws Exception {
        final File file = IceyeOpenDataFixtures.fullSlcCog();
        assumeTrue(file + " not found", TestData.checkAvailable(file));
        final Product product = new IceyeCOGReaderPlugIn().createReaderInstance().readProductNodes(file, null);
        try {
            final Band amplitude = product.getBand("Amplitude_VV");
            final float[] tile = new float[512 * 512];
            double sum = 0;
            final long start = System.nanoTime();
            for (int k = 0; k < 32; k++) {
                amplitude.readPixels(512 * (k % 8), 50_000 + 512 * (k / 8), 512, 512, tile);
                sum += tile[k];
            }
            final double seconds = (System.nanoTime() - start) / 1e9;
            assertTrue("no signal", sum > 0);
            assertTrue("32 tiles took " + seconds + " s", seconds < 20);

            final int level = amplitude.getSourceImage().getModel().getLevelCount() - 1;
            final Raster overview = amplitude.getSourceImage().getImage(level).getData();
            assertTrue(overview.getSampleFloat(overview.getWidth() / 2, overview.getHeight() / 2, 0) > 0);
        } finally {
            product.dispose();
        }
    }

    /** COSMO-SkyMed GEC and GTC take their geocoding from the file, in map or geographic coordinates. */
    @Test
    @STTM("SNAP-4412")
    public void theMapGridIsTheGdalReaders() throws Exception {
        final Object[][] grids = {{"EPSG:4326", 16.5, 41.2, 1e-4}, {"EPSG:32633", 500_000.0, 4_600_000.0, 10.0}};
        for (Object[] grid : grids) {
            final Product written = new Product("map", "t", 70, 40);
            written.setSceneGeoCoding(new CrsGeoCoding(CRS.decode((String) grid[0], true), 70, 40, (double) grid[1],
                    (double) grid[2], (double) grid[3], (double) grid[3]));
            final short[] data = new short[70 * 40];
            for (int k = 0; k < data.length; k++) {
                data[k] = (short) k;
            }
            written.addBand("b", ProductData.TYPE_INT16).setData(ProductData.createInstance(data));
            final File file = new File(tmp.getRoot(), ((String) grid[0]).substring(5) + ".tif");
            ProductIO.writeProduct(written, file, "GeoTIFF", false);
            assertSameImages(file);

            final Product gdal = new GTiffDriverProductReaderPlugIn().createReaderInstance().readProductNodes(file, null);
            try (GDALTileImages images = new GDALTileImages(file)) {
                final GeoCoding expected = gdal.getSceneGeoCoding(), actual = images.getMapGeoCoding();
                final MultiLevelImage image = images.getImage(0, actual), stock = gdal.getBandAt(0).getSourceImage();
                for (int level = 0; level < stock.getModel().getLevelCount(); level++) { // masks and overlays go by it
                    final double[] e = new double[6], a = new double[6];
                    stock.getModel().getImageToModelTransform(level).getMatrix(e);
                    image.getModel().getImageToModelTransform(level).getMatrix(a);
                    assertArrayEquals(file.getName(), e, a, 1e-9);
                }
                for (double[] at : new double[][]{{0.5, 0.5}, {69.5, 0.5}, {35, 39.5}}) {
                    final PixelPos pixel = new PixelPos(at[0], at[1]);
                    final GeoPos e = expected.getGeoPos(pixel, null), a = actual.getGeoPos(pixel, null);
                    assertEquals(file.getName(), e.lat, a.lat, 1e-9);
                    assertEquals(file.getName(), e.lon, a.lon, 1e-9);
                    final GeoPos w = written.getSceneGeoCoding().getGeoPos(pixel, null);
                    assertEquals(file.getName(), w.lat, a.lat, 1e-7);
                    assertEquals(file.getName(), w.lon, a.lon, 1e-7);
                }
            } finally {
                gdal.dispose();
                written.dispose();
            }
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void tileOfAClosedProductRaises() throws Exception {
        final GDALTileImages images = new GDALTileImages(IceyeOpenDataFixtures.grdCog());
        final RenderedImage image = images.getImage(0).getImage(0);
        images.close();
        try {
            image.getData(new Rectangle(0, 0, 8, 8));
            org.junit.Assert.fail("a closed product gave an empty tile");
        } catch (RuntimeException expected) {
            final java.io.StringWriter trace = new java.io.StringWriter();
            expected.printStackTrace(new java.io.PrintWriter(trace));
            assertTrue(trace.toString(), trace.toString().contains("closed"));
        }
    }

    /** A GeoTIFF with this geotransform, or none, on a UTM CRS. */
    private File mapFile(final String name, final double[] geoTransform) throws Exception {
        final File file = new File(tmp.getRoot(), name);
        org.esa.snap.dataio.gdal.GDALLoader.ensureGDALInitialised();   // GDAL's first call (see GDALTileImages)
        final org.esa.snap.dataio.gdal.drivers.Driver driver = org.esa.snap.dataio.gdal.drivers.GDAL.getDriverByName("GTiff");
        try (org.esa.snap.dataio.gdal.drivers.Dataset ds = driver.create(file.getPath(), 20, 10, 1,
                org.esa.snap.dataio.gdal.drivers.GDALConstConstants.gdtInt16())) {
            ds.setProjection(CRS.decode("EPSG:32633").toWKT());
            if (geoTransform != null) {
                ds.setGeoTransform(geoTransform);
            }
        }
        return file;
    }

    /** abs(transform[5]) mirrored a south-up grid; a CRS without a geotransform gave pixel coordinates as metres. */
    @Test
    public void onlyANorthUpMapGridIsGeocoded() throws Exception {
        try (GDALTileImages images = new GDALTileImages(mapFile("north.tif",
                new double[]{500_000, 10, 0, 4_600_000, 0, -10}))) {
            assertTrue(images.getMapGeoCoding() != null);
        }
        try (GDALTileImages images = new GDALTileImages(mapFile("south.tif",
                new double[]{500_000, 10, 0, 4_600_000, 0, 10}))) {
            org.junit.Assert.assertNull(images.getMapGeoCoding());
        }
        try (GDALTileImages images = new GDALTileImages(mapFile("none.tif", null))) {
            org.junit.Assert.assertNull(images.getMapGeoCoding());
        }
    }

    /** A radar-geometry GeoTIFF is georeferenced by its GCPs, as the GDAL product reader read them. */
    @Test
    public void gcpGeoCodingFromGroundControlPoints() throws Exception {
        final File file = new File(tmp.getRoot(), "gcps.tif");
        org.esa.snap.dataio.gdal.GDALLoader.ensureGDALInitialised();   // GDAL's first call (see GDALTileImages)
        final org.esa.snap.dataio.gdal.drivers.Driver driver = org.esa.snap.dataio.gdal.drivers.GDAL.getDriverByName("GTiff");
        try (org.esa.snap.dataio.gdal.drivers.Dataset ds = driver.create(file.getPath(), 20, 10, 1,
                org.esa.snap.dataio.gdal.drivers.GDALConstConstants.gdtInt16())) {
            final java.util.List<org.esa.snap.dataio.gdal.drivers.GCP> gcps = new java.util.ArrayList<>();
            for (int line = 0; line <= 10; line += 5) {
                for (int pixel = 0; pixel <= 20; pixel += 10) {
                    // lon 10 + pixel / 100, lat 45 - line / 100
                    gcps.add(org.esa.snap.dataio.gdal.drivers.GCP.create(pixel, line, 10 + pixel / 100.0,
                            45 - line / 100.0, 0));
                }
            }
            ds.setGCPs(gcps, CRS.decode("EPSG:4326").toWKT());
        }
        try (GDALTileImages images = new GDALTileImages(file)) {
            org.junit.Assert.assertNull(images.getMapGeoCoding());
            final org.esa.snap.core.datamodel.Product product = new org.esa.snap.core.datamodel.Product("p", "t", 20, 10);
            final org.esa.snap.core.datamodel.GeoCoding geoCoding = images.getGcpGeoCoding(product);
            assertTrue(geoCoding instanceof org.esa.snap.core.datamodel.GcpGeoCoding);
            assertEquals(9, product.getGcpGroup().getNodeCount());
            final org.esa.snap.core.datamodel.GeoPos at = geoCoding.getGeoPos(
                    new org.esa.snap.core.datamodel.PixelPos(10, 5), null);
            assertEquals(44.95, at.lat, 1e-6);
            assertEquals(10.10, at.lon, 1e-6);
        }
        try (GDALTileImages images = new GDALTileImages(mapFile("plain.tif", null))) {
            org.junit.Assert.assertNull("no GCPs", images.getGcpGeoCoding(null));
        }
    }

    /** A zip entry read in place through GDAL's /vsizip/, as the Sentinel-1 COG reader reads a zipped product. */
    @Test
    public void readsAZipEntryInPlace() throws Exception {
        final File tif = mapFile("inzip.tif", new double[]{500_000, 10, 0, 4_600_000, 0, -10});
        final File zip = new File(tmp.getRoot(), "product.zip");
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(zip))) {
            out.putNextEntry(new java.util.zip.ZipEntry("measurement/inzip.tif"));
            java.nio.file.Files.copy(tif.toPath(), out);
            out.closeEntry();
        }
        try (GDALTileImages images = new GDALTileImages(
                "/vsizip/" + zip.getAbsolutePath().replace('\\', '/') + "/measurement/inzip.tif", zip)) {
            assertEquals(20, images.getWidth());
            assertEquals(10, images.getHeight());
            assertTrue(images.getMapGeoCoding() != null);
        }
    }

    /** Tiles read by many threads at once, through the pool of datasets, are those read by one. */
    @Test
    public void parallelReadsMatchSerialReads() throws Exception {
        try (GDALTileImages images = new GDALTileImages(IceyeOpenDataFixtures.slcCog())) {
            final RenderedImage image = images.getImage(0).getImage(0);
            final double[] serial = image.getData().getSamples(0, 0, image.getWidth(), image.getHeight(), 0,
                    (double[]) null);
            for (int round = 0; round < 4; round++) {
                final RenderedImage fresh = images.getImage(0).getImage(0);   // its own tiles, not cached ones
                final int tw = 32;
                final java.util.List<java.util.concurrent.Callable<Void>> reads = new java.util.ArrayList<>();
                for (int y = 0; y < fresh.getHeight(); y += tw) {
                    for (int x = 0; x < fresh.getWidth(); x += tw) {
                        final Rectangle r = new Rectangle(x, y, Math.min(tw, fresh.getWidth() - x),
                                Math.min(tw, fresh.getHeight() - y));
                        reads.add(() -> {
                            final double[] got = fresh.getData(r).getSamples(r.x, r.y, r.width, r.height, 0,
                                    (double[]) null);
                            for (int j = 0; j < r.height; j++) {
                                for (int i = 0; i < r.width; i++) {
                                    assertEquals(serial[(r.y + j) * fresh.getWidth() + r.x + i],
                                            got[j * r.width + i], 0.0);
                                }
                            }
                            return null;
                        });
                    }
                }
                final java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
                try {
                    for (java.util.concurrent.Future<Void> f : pool.invokeAll(reads)) {
                        f.get();
                    }
                } finally {
                    pool.shutdown();
                }
            }
        }
    }

    /** Whole rows for a strip-organised file: a 512 x 512 tile of a 27000-pixel-wide image read 50 times its size. */
    @Test
    public void stripFilesGetTilesOfWholeRows() {
        assertEquals(new java.awt.Dimension(256, 256), GDALTileImages.tileSize(256, 256, 30000));
        assertEquals(new java.awt.Dimension(27233, 16), GDALTileImages.tileSize(27233, 1, 27233));
        assertEquals(new java.awt.Dimension(2048, 128), GDALTileImages.tileSize(2048, 1, 2048));
        assertEquals("narrow strips keep square tiles", new java.awt.Dimension(512, 512),
                GDALTileImages.tileSize(300, 1, 300));
        assertEquals("too wide for a row tile", new java.awt.Dimension(512, 512),
                GDALTileImages.tileSize(100000, 1, 100000));
    }

    @Test
    public void tileBufferIsReusedPerThread() {
        final java.nio.ByteBuffer a = GDALTileImages.tileBuffer(1000);
        assertEquals(1000, a.limit());
        final java.nio.ByteBuffer b = GDALTileImages.tileBuffer(500);
        assertTrue(a == b);
        assertEquals(500, b.limit());
        assertEquals(0, b.position());
        assertTrue(GDALTileImages.tileBuffer(5000).capacity() >= 5000);
    }
}
