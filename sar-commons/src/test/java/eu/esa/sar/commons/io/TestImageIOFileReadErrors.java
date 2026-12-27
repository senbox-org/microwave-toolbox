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
import eu.esa.sar.commons.test.TruncatedProduct;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * {@link ImageIOFile} is how the RADARSAT-2, Sentinel-1, SAOCOM and other ImageIO-based readers open TIFFs. With
 * SNAP's plugins registered the TIFF reader is imageio-ext's, which returns zeros for a tile whose data lies past
 * the end of the file instead of raising (review N5), so ImageIOFile checks the strip/tile extents at open
 * ({@link TiffDataExtent}).
 */
public class TestImageIOFileReadErrors {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    @STTM("SNAP-4412")
    public void nonTiffHasNoDataExtent() throws Exception {
        final File f = tmp.newFile("not.tif");
        java.nio.file.Files.write(f.toPath(), new byte[]{'G', 'I', 'F', '8', '9', 'a', 0, 0});
        try (javax.imageio.stream.ImageInputStream in = ImageIO.createImageInputStream(f)) {
            assertEquals(0, TiffDataExtent.dataEnd(in));
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void tileBeyondEndOfFileRaises() throws Exception {
        final Path dir = tmp.newFolder("product").toPath();
        final BufferedImage img = new BufferedImage(64, 256, BufferedImage.TYPE_USHORT_GRAY);
        for (int y = 0; y < 256; y++) {
            for (int x = 0; x < 64; x++) {
                img.getRaster().setSample(x, y, 0, 1000 + x);
            }
        }
        final File tif = dir.resolve("image.tif").toFile();
        final ImageWriter writer = ImageIO.getImageWritersByFormatName("tiff").next();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(tif)) {
            writer.setOutput(out);
            final ImageWriteParam param = writer.getDefaultWriteParam();
            param.setTilingMode(ImageWriteParam.MODE_EXPLICIT);
            param.setTiling(64, 16, 0, 0);
            writer.write(null, new IIOImage(img, null, null), param);
        } finally {
            writer.dispose();
        }

        // intact: opens
        new ImageIOFile(tif, ImageIOFile.getIIOReader(tif), tif).close();
        try (javax.imageio.stream.ImageInputStream in = ImageIO.createImageInputStream(tif)) {
            final long end = TiffDataExtent.dataEnd(in);
            assertTrue("data end " + end, end > 0 && end <= tif.length());
            assertEquals(0, in.getStreamPosition());
        }

        try (TruncatedProduct damaged = TruncatedProduct.createWithDetachedTiffData(dir, tmp.getRoot().toPath(),
                0.5, tif.toPath())) {
            final File copy = damaged.resolve(tif.toPath()).toFile();
            // imageio-ext itself still returns zeros past EOF; ImageIOFile refuses the file at open (review N5)
            try {
                new ImageIOFile(copy, ImageIOFile.getIIOReader(copy), copy).close();
                fail("ImageIOFile opened a TIFF whose tiles lie past the end of the file");
            } catch (IOException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("truncated"));
            }
            // the refused stream is owned by ImageIOFile and must be closed: an open handle blocks the delete on Windows
            try {
                new ImageIOFile("copy", new javax.imageio.stream.FileImageInputStream(copy),
                        ImageIO.getImageReadersByFormatName("tiff").next(), 1, 1,
                        org.esa.snap.core.datamodel.ProductData.TYPE_UINT16, copy).close();
                fail("ImageIOFile opened a TIFF whose tiles lie past the end of the file");
            } catch (IOException expected) {
                // cache stream over the same bytes, as for a zip entry: no stream length, so the file length is passed
                try (java.io.FileInputStream raw = new java.io.FileInputStream(copy); // the cache stream does not close it
                     javax.imageio.stream.ImageInputStream cached = new javax.imageio.stream.MemoryCacheImageInputStream(raw)) {
                    TiffDataExtent.check(cached, "cached", -1); // unknown length: unchecked, as before
                    try {
                        TiffDataExtent.check(cached, "cached", copy.length());
                        fail("cache stream over a truncated TIFF passed with the file length known");
                    } catch (IOException truncated) {
                        assertTrue(truncated.getMessage(), truncated.getMessage().contains("truncated"));
                    }
                    // header structures past the seek limit leave the file unchecked (no full pull through the cache)
                    assertEquals(0, TiffDataExtent.dataEnd(cached, 4));
                }
                java.nio.file.Files.delete(copy.toPath());
            }
        }
    }

    /** Little-endian BigTIFF with LONG8 strip tables, as SAOCOM GTC: a bulk typed read decoded them wrongly. */
    @Test
    @STTM("SNAP-4412")
    public void bigTiffLong8TablesLittleAndBigEndian() throws Exception {
        for (java.nio.ByteOrder order : new java.nio.ByteOrder[]{java.nio.ByteOrder.LITTLE_ENDIAN, java.nio.ByteOrder.BIG_ENDIAN}) {
            final java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(200).order(order);
            b.put(order == java.nio.ByteOrder.LITTLE_ENDIAN ? (byte) 'I' : (byte) 'M');
            b.put(order == java.nio.ByteOrder.LITTLE_ENDIAN ? (byte) 'I' : (byte) 'M');
            b.putShort((short) 43).putShort((short) 8).putShort((short) 0).putLong(16); // header, IFD at 16
            b.putLong(2);                                                                // 2 entries
            b.putShort((short) 273).putShort((short) 16).putLong(2).putLong(80);         // offsets table at 80
            b.putShort((short) 279).putShort((short) 16).putLong(2).putLong(96);         // counts table at 96
            b.putLong(0);                                                                // no next IFD
            b.position(80);
            b.putLong(112).putLong(150);  // strip offsets
            b.putLong(10).putLong(40);    // strip byte counts: data ends at 190
            final File f = tmp.newFile("big-" + order + ".tif");
            java.nio.file.Files.write(f.toPath(), b.array());
            try (javax.imageio.stream.ImageInputStream in = ImageIO.createImageInputStream(f)) {
                assertEquals(String.valueOf(order), 190, TiffDataExtent.dataEnd(in));
                TiffDataExtent.check(in, f.getName()); // 200 bytes: intact
            }
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void streamIsClosedWhenReaderSetupFails() throws Exception {
        final File f = tmp.newFile("unreadable.tif");
        // a valid header with an empty IFD passes the extent check (no data); the reader then fails to set up
        java.nio.file.Files.write(f.toPath(), new byte[]{'I', 'I', 42, 0, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0});
        try (javax.imageio.stream.ImageInputStream probe = ImageIO.createImageInputStream(f)) {
            assertEquals("must get past the extent check", 0, TiffDataExtent.dataEnd(probe));
        }
        final javax.imageio.ImageReader failing = new javax.imageio.ImageReader(null) {
            @Override public int getNumImages(boolean allowSearch) throws IOException { throw new javax.imageio.IIOException("broken"); }
            @Override public int getWidth(int imageIndex) { return 0; }
            @Override public int getHeight(int imageIndex) { return 0; }
            @Override public java.util.Iterator<javax.imageio.ImageTypeSpecifier> getImageTypes(int imageIndex) { return null; }
            @Override public javax.imageio.metadata.IIOMetadata getStreamMetadata() { return null; }
            @Override public javax.imageio.metadata.IIOMetadata getImageMetadata(int imageIndex) { return null; }
            @Override public BufferedImage read(int imageIndex, javax.imageio.ImageReadParam param) { return null; }
        };
        final javax.imageio.stream.FileImageInputStream stream = new javax.imageio.stream.FileImageInputStream(f);
        try {
            new ImageIOFile("unreadable", stream, failing, f).close();
            fail("opened although the reader could not be set up");
        } catch (IOException expected) {
            assertEquals("broken", expected.getMessage());
        }
        try {
            stream.read();
            fail("stream left open after the reader setup failed");
        } catch (IOException closed) {
            // closed by ImageIOFile
        }
        java.nio.file.Files.delete(f.toPath()); // an open handle blocks the delete on Windows
    }

    @Test
    @STTM("SNAP-4412")
    public void unpackErrorRaisesInsteadOfZeroFilling() throws Exception {
        final BufferedImage img = new BufferedImage(8, 4, BufferedImage.TYPE_USHORT_GRAY);
        img.getRaster().setSample(1, 1, 0, 77);
        final File tif = tmp.newFile("one-band.tif");
        ImageIO.write(img, "tiff", tif);

        final ImageIOFile file = new ImageIOFile(tif, ImageIOFile.getIIOReader(tif), tif);
        try {
            final org.esa.snap.core.datamodel.ProductData buf =
                    org.esa.snap.core.datamodel.ProductData.createInstance(org.esa.snap.core.datamodel.ProductData.TYPE_INT32, 32);
            file.readImageIORasterBand(0, 0, 1, 1, buf, 0, 0, 8, 4, 0, 0);
            assertEquals(77, buf.getElemIntAt(1 * 8 + 1));
            try {
                // band sample 1 of a one-band image: was a warning and a zero-filled tile
                file.readImageIORasterBand(0, 0, 1, 1, buf, 0, 0, 8, 4, 0, 1);
                fail("reading a band the image does not have returned data");
            } catch (IOException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("band sample 1"));
            }
        } finally {
            file.close();
        }
    }

    /** Uncompressed 16-bit 10 x 8 TIFF in strips of 5 lines (100 and 60 bytes), pixels at the end of the file. */
    private static byte[] stripTiff(final int compression, final int lastCount, final int nextIfd, final int missing) {
        final int[][] tags = {{256, 10}, {257, 8}, {258, 16}, {259, compression}, {262, 1}, {273, 0}, {277, 1}, {278, 5},
                {279, 0}};
        final int tables = 8 + 2 + tags.length * 12 + 4, data = tables + 16;
        final java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(data + 160).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8).putShort((short) tags.length);
        for (int[] tag : tags) {
            final boolean table = tag[0] == 273 || tag[0] == 279;
            b.putShort((short) tag[0]).putShort((short) 4).putInt(table ? 2 : 1)
                    .putInt(tag[0] == 273 ? tables : tag[0] == 279 ? tables + 8 : tag[1]);
        }
        b.putInt(nextIfd).putInt(data).putInt(data + 100).putInt(100).putInt(lastCount);
        return java.util.Arrays.copyOf(b.array(), data + 160 - missing);
    }

    private static void check(final byte[] tiff) throws IOException {
        TiffDataExtent.check(new javax.imageio.stream.MemoryCacheImageInputStream(new java.io.ByteArrayInputStream(tiff)),
                "test", tiff.length);
    }

    private static void assertTruncated(final byte[] tiff) {
        try {
            check(tiff);
            fail("a truncated TIFF passed");
        } catch (IOException expected) {
            // refused
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void roundedUpStripCountIsNotATruncation() throws Exception {
        check(stripTiff(1, 60, 0, 0));
        check(stripTiff(1, 100, 0, 0)); // the last strip's count for 5 lines although it has 3: every pixel is there
        assertTruncated(stripTiff(1, 100, 0, 1)); // the last pixel is not
        assertTruncated(stripTiff(5, 100, 0, 0)); // compressed: only the count tells
    }

    @Test
    @STTM("SNAP-4412")
    public void strayNextIfdOffsetDoesNotRefuseTheImage() throws Exception {
        final byte[] stray = stripTiff(1, 60, 1_000_000, 0);
        check(stray);
        final File f = tmp.newFile("stray.tif");
        java.nio.file.Files.write(f.toPath(), stray);
        try (javax.imageio.stream.ImageInputStream in = new javax.imageio.stream.FileImageInputStream(f)) {
            assertEquals(stray.length, TiffDataExtent.dataEnd(in));
        }
        assertTruncated(stripTiff(1, 60, 1_000_000, 10)); // the image itself is still checked
    }
}
