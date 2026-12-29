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
package eu.esa.sar.iogdal.sentinel1;

import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.io.sentinel1.Sentinel1ProductReaderPlugIn;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.util.io.FileUtils;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

/**
 * The reader reads its measurements tile by tile, as the main Sentinel-1 reader reads them, and refuses a product whose
 * annotated measurement is missing. On a real GRD product (named without "cog", so it is opened by the reader itself).
 */
public class TestSentinel1GDALTileReading {

    private static final File SAFE = new File(TestData.inputSAR
            + "S1/AWS/S1A_IW_GRDH_1SDV_20180719T002854_20180719T002919_022856_027A78_042A");

    @Test
    public void pixelsAreThoseOfTheMainReader() throws Exception {
        final File manifest = new File(SAFE, "manifest.safe");
        assumeTrue(manifest + " not found", TestData.checkAvailable(manifest));

        final Product gdal = new Sentinel1GDALProductReaderPlugIn().createReaderInstance().readProductNodes(manifest, null);
        final Product main = new Sentinel1ProductReaderPlugIn().createReaderInstance().readProductNodes(manifest, null);
        try {
            assertEquals(main.getSceneRasterWidth(), gdal.getSceneRasterWidth());
            assertEquals(main.getSceneRasterHeight(), gdal.getSceneRasterHeight());
            assertArrayEquals("bands in the main reader's order", main.getBandNames(), gdal.getBandNames());
            for (String name : new String[]{"Amplitude_VH", "Amplitude_VV"}) {
                final Band g = gdal.getBand(name), m = main.getBand(name);
                for (int[] at : new int[][]{{0, 0}, {gdal.getSceneRasterWidth() / 2, gdal.getSceneRasterHeight() / 2},
                        {gdal.getSceneRasterWidth() - 100, gdal.getSceneRasterHeight() - 100}}) {
                    final int[] e = new int[100 * 100], a = new int[100 * 100];
                    m.readPixels(at[0], at[1], 100, 100, e);
                    g.readPixels(at[0], at[1], 100, 100, a);
                    assertArrayEquals(name + " at " + at[0] + ", " + at[1], e, a);
                }
            }
        } finally {
            gdal.dispose();
            main.dispose();
        }
    }

    /** Without its VH measurement the product opened as single polarisation, VH still in the metadata. */
    @Test
    public void aMissingMeasurementRaises() throws Exception {
        final File manifest = new File(SAFE, "manifest.safe");
        assumeTrue(manifest + " not found", TestData.checkAvailable(manifest));

        // beside the data, so the measurement can be a hard link rather than a 600 MB copy
        final File copy = new File(SAFE.getParentFile(), "target-test-" + System.nanoTime() + "_" + SAFE.getName());
        try {
            try (Stream<Path> files = Files.walk(SAFE.toPath())) {
                for (Path p : (Iterable<Path>) files::iterator) {
                    final Path target = copy.toPath().resolve(SAFE.toPath().relativize(p).toString());
                    if (Files.isDirectory(p)) {
                        Files.createDirectories(target);
                    } else if (p.getFileName().toString().equals("iw-vv.tiff")) {
                        Files.createLink(target, p);
                    } else if (!p.getFileName().toString().endsWith(".tiff")) {
                        Files.copy(p, target);
                    }
                }
            }
            final Product product;
            try {
                product = new Sentinel1GDALProductReaderPlugIn().createReaderInstance()
                        .readProductNodes(new File(copy, "manifest.safe"), null);
                product.dispose();
                fail("a product without its VH measurement was opened");
            } catch (IOException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("missing"));
            }
        } finally {
            FileUtils.deleteTree(copy);
        }
    }
}
