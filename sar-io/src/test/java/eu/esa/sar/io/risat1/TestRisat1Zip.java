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
package eu.esa.sar.io.risat1;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ReaderConformance;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import java.awt.Rectangle;
import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Zipped RISAT-1 products. An SLC with GeoTIFF images had its bands named starting with Q, so the first intensity had
 * no real band. Built from the metadata of a real product and small synthetic images.
 */
public class TestRisat1Zip {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final int W = 40, H = 30;

    @Test
    @STTM("SNAP-4412")
    public void bandsAreRealThenImaginary() throws Exception {
        final File folder = new File(TestData.inputSAR + "RISAT1/CP/CFRS1_LEVEL1_SINGLE_LOOK_COMPLEX");
        assumeTrue(folder + " not found", TestData.checkAvailable(folder));
        final String meta = new String(Files.readAllBytes(new File(folder, "BAND_META.txt").toPath()),
                StandardCharsets.US_ASCII).replaceAll("NoScans=\\d+", "NoScans=" + H)
                .replaceAll("NoPixels=\\d+", "NoPixels=" + W).replace("ImageFormat=CEOS", "ImageFormat=GEOTIFF");

        final WritableRaster raster = Raster.createInterleavedRaster(DataBuffer.TYPE_USHORT, W, H, 2, null);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                raster.setSample(x, y, 0, 1000 + 100 * y + x);
                raster.setSample(x, y, 1, 9000 + 100 * y + x);
            }
        }
        final ByteArrayOutputStream tif = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_GRAY), true, false,
                Transparency.TRANSLUCENT, DataBuffer.TYPE_USHORT), raster, false, null), "tiff", tif);

        final File zip = new File(tmp.getRoot(), "risat.zip");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("product/BAND_META.txt"));
            out.write(meta.getBytes(StandardCharsets.US_ASCII));
            out.closeEntry();
            for (String pol : new String[]{"RH", "RV"}) {
                out.putNextEntry(new ZipEntry("product/scene_" + pol + "/imagery_" + pol + ".tif"));
                out.write(tif.toByteArray());
                out.closeEntry();
            }
        }
        final Product p = new Risat1ProductReaderPlugIn().createReaderInstance().readProductNodes(zip, null);
        try {
            for (String pol : new String[]{"RCH", "RCV"}) {
                final Band i = p.getBand("i_" + pol), q = p.getBand("q_" + pol);
                assertNotNull("i_" + pol, i);
                assertNotNull("q_" + pol, q);
                assertEquals("real", i.getUnit());
                assertEquals("imaginary", q.getUnit());
                assertTrue(i.isNoDataValueUsed() && q.isNoDataValueUsed());
                assertNotNull(p.getBand("Intensity_" + pol));
                assertEquals(1000 + 507, ReaderConformance.read(i, new Rectangle(7, 5, 1, 1))[0], 0);
                assertEquals(9000 + 507, ReaderConformance.read(q, new Rectangle(7, 5, 1, 1))[0], 0);
            }
        } finally {
            p.dispose();
        }
    }

    /** As delivered: CEOS files, zipped with their folder. Opened without any band before. */
    @Test
    @STTM("SNAP-4412")
    public void zippedCeosProductReadsAsTheFolder() throws Exception {
        final File folder = new File(TestData.inputSAR + "RISAT1/MRS/1382msd1_s7_GroundRange");
        assumeTrue(folder + " not found", TestData.checkAvailable(folder));
        final File zip = new File(tmp.getRoot(), "ceos.zip");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip));
             java.util.stream.Stream<java.nio.file.Path> files = Files.walk(folder.toPath())) {
            out.setLevel(1);
            for (java.nio.file.Path f : (Iterable<java.nio.file.Path>) files.filter(Files::isRegularFile)::iterator) {
                out.putNextEntry(new ZipEntry(folder.getName() + '/' + folder.toPath().relativize(f).toString().replace('\\', '/')));
                Files.copy(f, out);
                out.closeEntry();
            }
        }
        final Risat1ProductReaderPlugIn plugIn = new Risat1ProductReaderPlugIn();
        final Product expected = plugIn.createReaderInstance().readProductNodes(new File(folder, "BAND_META.txt"), null);
        final Product actual = plugIn.createReaderInstance().readProductNodes(zip, null);
        try {
            org.junit.Assert.assertArrayEquals(expected.getBandNames(), actual.getBandNames());
            org.junit.Assert.assertArrayEquals(expected.getTiePointGridNames(), actual.getTiePointGridNames());
            final Rectangle r = new Rectangle(expected.getSceneRasterWidth() / 2, expected.getSceneRasterHeight() / 2, 30, 20);
            for (String name : new String[]{"Amplitude_HH", "Amplitude_HV"}) {
                org.junit.Assert.assertArrayEquals(name, ReaderConformance.read(expected.getBand(name), r),
                        ReaderConformance.read(actual.getBand(name), r), 0);
            }
        } finally {
            expected.dispose();
            actual.dispose();
        }
    }
}
