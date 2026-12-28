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
package org.csa.rstb.io.rcm;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.io.ImageIOFile;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** An RCM image that cannot be read raises; it was logged and the product opened without the band. Data-free. */
public class TestRCMUnreadableBand {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    /** The image files a product names are looked up in {@code folder}. */
    private static final class Directory extends RCMProductDirectory {
        private final File folder;

        Directory(final File folder) {
            super(new File(folder, "manifest.safe"));
            this.folder = folder;
        }

        void addImage(final String name) throws IOException {
            addImage(name, 1, 0);
        }

        void addImage(final String name, final int bands, final int value) throws IOException {
            final File file = new File(folder, name);
            final java.awt.image.WritableRaster raster = java.awt.image.Raster.createInterleavedRaster(
                    java.awt.image.DataBuffer.TYPE_USHORT, 4, 4, bands, null);
            for (int k = 0; k < 16; k++) {
                for (int b = 0; b < bands; b++) {
                    raster.setSample(k % 4, k / 4, b, value + 100 * b);
                }
            }
            assertTrue(ImageIO.write(new BufferedImage(new java.awt.image.ComponentColorModel(
                    java.awt.color.ColorSpace.getInstance(java.awt.color.ColorSpace.CS_GRAY), bands == 2, false,
                    bands == 2 ? java.awt.Transparency.TRANSLUCENT : java.awt.Transparency.OPAQUE,
                    java.awt.image.DataBuffer.TYPE_USHORT), raster, false, null), "TIFF", file));
            final ImageInputStream stream = ImageIO.createImageInputStream(file);
            bandImageFileMap.put(name, new ImageIOFile(name, stream,
                    ImageIO.getImageReadersByFormatName("TIFF").next(), 1, bands, 12, file));
        }

        @Override
        public File getFile(final String path) {
            return new File(folder, path);
        }
    }

    private static Product product() {
        final Product product = new Product("rcm", "GRD", 4, 4);
        AbstractMetadata.setAttribute(AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot()),
                AbstractMetadata.num_samples_per_line, 4);
        AbstractMetadata.setAttribute(AbstractMetadata.getAbstractedMetadata(product),
                AbstractMetadata.num_output_lines, 4);
        return product;
    }

    @Test
    @STTM("SNAP-4412")
    public void readableImagesBecomeBands() throws Exception {
        final Directory directory = new Directory(tmp.getRoot());
        directory.addImage("1_hh.tif");
        directory.addImage("1_hv.tif");
        final Product product = product();
        directory.addBands(product);
        assertNotNull(product.getBand("Amplitude_HH"));
        assertNotNull(product.getBand("Amplitude_HV"));
        directory.close();
    }

    @Test
    @STTM("SNAP-4412")
    public void unreadableImageRaisesAndNamesTheFile() throws Exception {
        final Directory directory = new Directory(tmp.getRoot());
        directory.addImage("1_hh.tif");
        directory.addImage("1_hv.tif");
        Files.write(new File(tmp.getRoot(), "1_hv.tif").toPath(), new byte[]{'I', 'I', 42, 0, 1, 2});
        final Product product = product();
        try {
            directory.addBands(product);
            fail("opened with bands " + String.join(",", product.getBandNames()));
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("1_hv.tif"));
        } finally {
            directory.close();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void incompleteMLCRaisesInsteadOfOpeningWithoutBands() throws Exception {
        final Directory directory = new Directory(tmp.getRoot());
        final Field isMLC = RCMProductDirectory.class.getDeclaredField("isMLC");
        isMLC.setAccessible(true);
        isMLC.set(directory, true);
        directory.addImage("1_ch.tif");
        directory.addImage("1_cv.tif");
        final Product product = product();
        try {
            directory.addBands(product);
            fail("opened with " + product.getNumBands() + " bands");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("XC"));
        } finally {
            directory.close();
        }
        assertEquals(0, product.getNumBands());
    }

    /**
     * C11 = |xH|^2 and C22 = |xV|^2 for a circular or H transmitted wave (RCM-SP-53-0419, MLC). For V they are SNAP's
     * [VV, VH], and C12 is the conjugate of the product's XC = VH conj(VV).
     */
    @Test
    @STTM("SNAP-4412")
    public void mlcReadsCompactAndDualPol() throws Exception {
        for (String tx : new String[]{"c", "h", "v"}) {
            final Directory directory = new Directory(tmp.newFolder(tx));
            final Field isMLC = RCMProductDirectory.class.getDeclaredField("isMLC");
            isMLC.setAccessible(true);
            isMLC.set(directory, true);
            directory.addImage("1_" + tx + "h.tif", 1, 11);
            directory.addImage("1_xc.tif", 2, 12);
            directory.addImage("1_" + tx + "v.tif", 1, 22);
            final Product product = product();
            directory.addBands(product);
            org.junit.Assert.assertArrayEquals(tx, new String[]{"C11", "C12_real", "C12_imag", "C22"}, product.getBandNames());
            final int[] expected = tx.equals("v") ? new int[]{22, 12, -112, 11} : new int[]{11, 12, 112, 22};
            final int[] pixel = new int[1];
            for (int b = 0; b < 4; b++) {
                product.getBandAt(b).readPixels(1, 1, 1, 1, pixel);
                assertEquals(tx + ' ' + product.getBandAt(b).getName(), expected[b], pixel[0]);
                assertTrue(product.getBandAt(b).getDescription().contains("Calibration with complex output"));
            }
            directory.close();
        }
    }

    /** XC is no polarisation: as a third one it kept PolarimetricParametersOp from seeing the pair. */
    @Test
    @STTM("SNAP-4412")
    public void crossProductIsNotListedAsAPolarisation() throws Exception {
        final MetadataElement attributes = new MetadataElement("imageAttributes");
        for (String pol : new String[]{"VH", "XC", "VV"}) {
            final MetadataElement ipdf = new MetadataElement("ipdf");
            ipdf.setAttributeString("pole", pol);
            ipdf.setAttributeString("ipdf", "imagery/1_" + pol + ".tif");
            attributes.addElement(ipdf);
        }
        final Product product = product();
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        final Directory directory = new Directory(tmp.getRoot());
        final java.lang.reflect.Method method = RCMProductDirectory.class.getDeclaredMethod("getPolarizations",
                MetadataElement.class, MetadataElement.class);
        method.setAccessible(true);
        method.invoke(directory, abs, attributes);
        assertEquals("VH", abs.getAttributeString(AbstractMetadata.mds1_tx_rx_polar));
        assertEquals("VV", abs.getAttributeString(AbstractMetadata.mds2_tx_rx_polar));
        assertTrue(AbstractMetadata.isNoData(abs, AbstractMetadata.mds3_tx_rx_polar));
        directory.close();
    }
}
