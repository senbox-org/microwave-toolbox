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
package eu.esa.sar.commons.io;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * {@link AbstractProductDirectory#openImageStream}: an empty image is refused (it was dropped, the product opened with
 * a band missing), and a truncated TIFF inside a zip is refused although its cache stream has no length (the file
 * length is taken from the zip entry). Data-free.
 */
public class TestOpenImageStream {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final class Dir extends AbstractProductDirectory {
        Dir(final File input) {
            super(input);
        }

        ImageInputStream open(final String path) throws IOException {
            return openImageStream(path, new Dimension(64, 64));
        }

        @Override public void readProductDirectory() { }
        @Override protected void addImageFile(String imgPath, MetadataElement newRoot) { }
        @Override protected void addBands(Product product) { }
        @Override protected void addGeoCoding(Product product) { }
        @Override protected void addTiePointGrids(Product product) { }
        @Override protected void addAbstractedMetadataHeader(MetadataElement root) { }
        @Override protected String getProductName() { return "test"; }
        @Override protected String getProductType() { return "test"; }
        @Override protected MetadataElement addMetaData() { return null; }
    }

    /** An uncompressed TIFF whose IFD precedes its image data, so a cut keeps the header. */
    private static byte[] tiff() throws IOException {
        final BufferedImage img = new BufferedImage(64, 64, BufferedImage.TYPE_USHORT_GRAY);
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final ImageWriter writer = ImageIO.getImageWritersByFormatName("tiff").next();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            writer.write(new IIOImage(img, null, null));
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    private File zip(final byte[] tiff, final byte[] cut) throws IOException {
        final File zip = tmp.newFile("product.zip");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            for (Object[] e : new Object[][]{{"product/empty.tif", new byte[0]}, {"product/good.tif", tiff},
                    {"product/cut.tif", cut}}) {
                out.putNextEntry(new ZipEntry((String) e[0]));
                out.write((byte[]) e[1]);
                out.closeEntry();
            }
        }
        return zip;
    }

    @Test
    @STTM("SNAP-4412")
    public void zipEntries() throws Exception {
        final byte[] tiff = tiff();
        final long ifd = ByteBuffer.wrap(tiff, 4, 4).order(tiff[0] == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN)
                .getInt() & 0xFFFFFFFFL;
        final byte[] cut = Arrays.copyOf(tiff, tiff.length - 1000);
        Assume.assumeTrue("the writer put the IFD after the data", ifd + 200 < cut.length);

        final Dir dir = new Dir(zip(tiff, cut));
        try {
            assertTrue(dir.isCompressed());
            try (ImageInputStream good = dir.open("product/good.tif")) {
                assertEquals(-1, good.length()); // a cache stream: the extent check needs the entry size
            }
            assertEquals(tiff.length, dir.imageFileLength("product/good.tif"));
            try {
                dir.open("product/empty.tif").close();
                fail("an empty image was accepted");
            } catch (IOException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("is empty"));
            }
            try {
                dir.open("product/cut.tif").close();
                fail("a truncated TIFF in a zip was accepted");
            } catch (IOException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("truncated"));
            }
        } finally {
            dir.close();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void emptyFileInAFolder() throws Exception {
        final File folder = tmp.newFolder("product");
        Files.write(new File(folder, "good.tif").toPath(), tiff());
        Files.write(new File(folder, "empty.tif").toPath(), new byte[0]);
        final Dir dir = new Dir(new File(folder, "good.tif"));
        try {
            try {
                dir.open("empty.tif").close();
                fail("an empty image was accepted");
            } catch (IOException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("is empty"));
            }
            dir.open("good.tif").close();
        } finally {
            dir.close();
        }
    }
}
