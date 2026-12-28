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
}
