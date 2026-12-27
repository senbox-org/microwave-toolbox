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
package eu.esa.sar.iogdal.iceye;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.multilevel.MultiLevelImage;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.dataio.gdal.reader.plugins.GTiffDriverProductReaderPlugIn;
import org.junit.Test;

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

    private static void assertSameImages(final File file) throws Exception {
        final Product gdal = new GTiffDriverProductReaderPlugIn().createReaderInstance().readProductNodes(file, null);
        try (GDALTileImages images = new GDALTileImages(file)) {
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
}
