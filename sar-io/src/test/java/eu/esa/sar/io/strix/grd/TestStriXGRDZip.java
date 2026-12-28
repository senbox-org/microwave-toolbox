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
package eu.esa.sar.io.strix.grd;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ReaderConformance;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.datamodel.Product;
import eu.esa.sar.commons.io.ImageIOFile;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.awt.Rectangle;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/** The GRD image is resampled to a map: its size is the TIFF's, not the XML's, in a zip as in a folder. */
public class TestStriXGRDZip {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    @STTM("SNAP-4412")
    public void zipReadsAsTheFolder() throws Exception {
        assertZipReadsAsTheFolder("");
    }

    /** The usual delivery: names below a folder come back in lower case. */
    @Test
    @STTM("SNAP-4412")
    public void zipWithARootFolderReadsAsTheFolder() throws Exception {
        assertZipReadsAsTheFolder("STRIX-A_SL/");
    }

    private void assertZipReadsAsTheFolder(final String root) throws Exception {
        final File folder = new File(TestData.inputSAR
                + "Synspective/GRD/STRIX-A_SL_GRD_GeoTIFF_202202-00075_2022-02-15T143911Z");
        assumeTrue(folder + " not found", TestData.checkAvailable(folder));
        final File zip = new File(tmp.getRoot(), "PAR-20220215143910_SLGRD.zip");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            out.setLevel(1);
            for (File f : folder.listFiles()) {
                out.putNextEntry(new ZipEntry(root + f.getName()));
                Files.copy(f.toPath(), out);
                out.closeEntry();
            }
        }
        final StriXGRDProductReaderPlugIn plugIn = new StriXGRDProductReaderPlugIn();
        assertEquals(DecodeQualification.INTENDED, plugIn.getDecodeQualification(zip));
        final Product expected = plugIn.createReaderInstance().readProductNodes(
                new File(folder, "PAR-20220215143910_SLGRD.xml"), null);
        final Product actual = plugIn.createReaderInstance().readProductNodes(zip, null);
        try {
            final int w = expected.getSceneRasterWidth(), h = expected.getSceneRasterHeight();
            assertEquals(w, actual.getBand("Amplitude_VV").getRasterWidth());
            assertEquals(h, actual.getBand("Amplitude_VV").getRasterHeight());
            for (Rectangle r : new Rectangle[]{new Rectangle(w / 2, h / 2, 40, 30), new Rectangle(w - 40, h - 30, 40, 30)}) {
                assertArrayEquals(ReaderConformance.read(expected.getBand("Amplitude_VV"), r),
                        ReaderConformance.read(actual.getBand("Amplitude_VV"), r), 0);
            }
        } finally {
            expected.dispose();
            actual.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void theImageIsReleasedBeforeTheDirectoryDeletesIt() throws Exception {
        final StringBuilder order = new StringBuilder();
        final File tif = tmp.newFile("x.tif");
        assertTrue(javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2,
                java.awt.image.BufferedImage.TYPE_USHORT_GRAY), "TIFF", tif));
        final javax.imageio.stream.ImageInputStream stream = javax.imageio.ImageIO.createImageInputStream(tif);
        final StriXGRDProductDirectory directory = new StriXGRDProductDirectory(tmp.newFile("PAR-1_SLGRD.xml")) {
            {
                bandImageFileMap.put("x", new ImageIOFile("x", stream,
                        javax.imageio.ImageIO.getImageReadersByFormatName("TIFF").next(), 1, 1, 12, tif) {
                    @Override
                    public void close() throws java.io.IOException {
                        order.append("directory");
                        super.close();
                    }
                });
            }
        };
        directory.bandProduct = new Product("image", "TIFF", 2, 2) {
            @Override
            public void dispose() {
                order.append("image,");
                super.dispose();
            }
        };
        directory.close();
        assertEquals("image,directory", order.toString());
    }
}
