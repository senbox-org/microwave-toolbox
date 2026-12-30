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
package eu.esa.microwave.io.generic;

import org.esa.snap.core.dataio.ProductSubsetDef;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.subset.PixelSubsetRegion;
import org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Data-free tests of the generic binary readers on files written here. */
public class TestGenericReader {

    private File dir;

    @Before
    public void setUp() throws IOException {
        dir = Files.createTempDirectory("generic-reader").toFile();
    }

    @After
    public void tearDown() {
        final File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                f.delete();
            }
        }
        dir.delete();
    }

    /** Value of sample (x, y) of band b. */
    private static int value(final int b, final int x, final int y) {
        return b * 1000 + y * 10 + x;
    }

    private File writeBsq(final String name, final int w, final int h, final int bands, final int dataType,
                          final int header, final ByteOrder order, final boolean complex) throws IOException {
        final int elem = ProductData.getElemSize(dataType);
        final ByteBuffer buf = ByteBuffer.allocate(header + w * h * bands * elem * (complex ? 2 : 1)).order(order);
        buf.position(header);
        for (int b = 0; b < bands; b++) {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    put(buf, dataType, value(b, x, y));
                    if (complex) {
                        put(buf, dataType, -value(b, x, y));
                    }
                }
            }
        }
        final File file = new File(dir, name);
        Files.write(file.toPath(), buf.array());
        return file;
    }

    private static void put(final ByteBuffer buf, final int dataType, final int v) {
        switch (dataType) {
            case ProductData.TYPE_INT8:
            case ProductData.TYPE_UINT8:
                buf.put((byte) v);
                break;
            case ProductData.TYPE_INT16:
            case ProductData.TYPE_UINT16:
                buf.putShort((short) v);
                break;
            case ProductData.TYPE_INT32:
            case ProductData.TYPE_UINT32:
                buf.putInt(v);
                break;
            case ProductData.TYPE_FLOAT32:
                buf.putFloat(v);
                break;
            case ProductData.TYPE_FLOAT64:
                buf.putDouble(v);
                break;
            default:
                throw new IllegalArgumentException();
        }
    }

    private static Product read(final GenericReader reader, final File file, final GenericBinaryParameters p)
            throws IOException {
        reader.setParameters(p);
        return reader.readProductNodes(file, null);
    }

    private static double[] readBand(final Band band, final int x, final int y, final int w, final int h)
            throws IOException {
        final double[] data = new double[w * h];
        band.readPixels(x, y, w, h, data);
        return data;
    }

    /** Every band was read at the offset of band 1. */
    @Test
    public void everyBandIsReadAtItsOwnOffset() throws IOException {
        final File file = writeBsq("multi.bin", 7, 5, 3, ProductData.TYPE_INT16, 16, ByteOrder.LITTLE_ENDIAN, false);
        final Product p = read(new GenericReader(new GenericReaderPlugIn()), file,
                new GenericBinaryParameters(7, 5, 3, ProductData.TYPE_INT16, 16, ByteOrder.LITTLE_ENDIAN));
        try {
            for (int b = 0; b < 3; b++) {
                final double[] v = readBand(p.getBandAt(b), 2, 1, 4, 3);
                assertEquals(value(b, 2, 1), v[0], 0);
                assertEquals(value(b, 5, 3), v[11], 0);
            }
        } finally {
            p.dispose();
        }
    }

    @Test
    public void everyDataTypeAndByteOrderIsDecoded() throws IOException {
        for (ByteOrder order : new ByteOrder[]{ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN}) {
            for (int type : new int[]{ProductData.TYPE_INT8, ProductData.TYPE_UINT8, ProductData.TYPE_INT16, ProductData.TYPE_UINT16,
                    ProductData.TYPE_INT32, ProductData.TYPE_UINT32, ProductData.TYPE_FLOAT32,
                    ProductData.TYPE_FLOAT64}) {
                final String name = ProductData.getTypeString(type) + order + ".bin";
                final File file = writeBsq(name, 6, 4, 1, type, 3, order, false);
                final Product p = read(new GenericReader(new GenericReaderPlugIn()), file,
                        new GenericBinaryParameters(6, 4, 1, type, 3, order));
                try {
                    final double[] v = readBand(p.getBandAt(0), 0, 0, 6, 4);
                    assertEquals(name, value(0, 5, 3), v[23], 0);
                    assertEquals(name, value(0, 1, 2), v[13], 0);
                } finally {
                    p.dispose();
                }
            }
        }
    }

    /** A uint32 sample above 2^31 needs a long. */
    @Test
    public void unsignedSamplesStayPositive() throws IOException {
        final ByteBuffer buf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(0xF0000000);
        final File file = new File(dir, "u32.bin");
        Files.write(file.toPath(), buf.array());
        final Product p = read(new GenericReader(new GenericReaderPlugIn()), file,
                new GenericBinaryParameters(1, 1, 1, ProductData.TYPE_UINT32, 0, ByteOrder.BIG_ENDIAN));
        try {
            assertEquals(0xF0000000L, (long) readBand(p.getBandAt(0), 0, 0, 1, 1)[0]);
        } finally {
            p.dispose();
        }
    }

    /** An int32 i/q pixel is 8 bytes: it was taken for 4, so line y read half-way. */
    @Test
    public void complexPairsAreDeinterleavedForEveryType() throws IOException {
        for (int type : new int[]{ProductData.TYPE_INT16, ProductData.TYPE_INT32, ProductData.TYPE_FLOAT32,
                ProductData.TYPE_FLOAT64}) {
            final File file = writeBsq("c" + type + ".cpx", 9, 6, 1, type, 8, ByteOrder.BIG_ENDIAN, true);
            final Product p = read(new GenericComplexReader(new GenericComplexReaderPlugIn()), file,
                    new GenericBinaryParameters(9, 6, 1, type, 8, ByteOrder.BIG_ENDIAN));
            try {
                assertEquals("COMPLEX", AbstractMetadata.getAbstractedMetadata(p)
                        .getAttributeString(AbstractMetadata.SAMPLE_TYPE));
                final double[] i = readBand(p.getBand("i"), 3, 4, 5, 2);
                final double[] q = readBand(p.getBand("q"), 3, 4, 5, 2);
                assertEquals(value(0, 3, 4), i[0], 0);
                assertEquals(-value(0, 7, 5), q[9], 0);
                assertEquals(value(0, 7, 5), i[9], 0);
            } finally {
                p.dispose();
            }
        }
    }

    /** With a step, every sample was its own seek, and the SLC helpers put the lines at the wrong rows. */
    @Test
    public void subsampledReadsTakeEveryStepThSample() throws IOException {
        final File file = writeBsq("step.cpx", 10, 9, 1, ProductData.TYPE_FLOAT32, 0, ByteOrder.LITTLE_ENDIAN, true);
        final GenericComplexReader reader = new GenericComplexReader(new GenericComplexReaderPlugIn());
        final Product p = read(reader, file,
                new GenericBinaryParameters(10, 9, 1, ProductData.TYPE_FLOAT32, 0, ByteOrder.LITTLE_ENDIAN));
        try {
            final ProductData stepped = ProductData.createInstance(ProductData.TYPE_FLOAT32, 3 * 3);
            reader.readBandRasterDataImpl(1, 2, 7, 7, 3, 3, p.getBand("q"), 0, 0, 3, 3, stepped,
                    com.bc.ceres.core.ProgressMonitor.NULL);
            for (int r = 0; r < 3; r++) {
                for (int c = 0; c < 3; c++) {
                    assertEquals("r" + r + " c" + c, -value(0, 1 + 3 * c, 2 + 3 * r),
                            stepped.getElemDoubleAt(r * 3 + c), 0);
                }
            }
        } finally {
            p.dispose();
        }
    }

    /** A short file failed in some tile, with an EOFException; a negative header with an index exception. */
    @Test
    public void aLayoutLargerThanTheFileIsRefused() throws IOException {
        final File file = writeBsq("short.bin", 4, 4, 1, ProductData.TYPE_INT16, 0, ByteOrder.LITTLE_ENDIAN, false);
        for (GenericBinaryParameters bad : new GenericBinaryParameters[]{
                new GenericBinaryParameters(4, 5, 1, ProductData.TYPE_INT16, 0, ByteOrder.LITTLE_ENDIAN),
                new GenericBinaryParameters(4, 4, 2, ProductData.TYPE_INT16, 0, ByteOrder.LITTLE_ENDIAN),
                new GenericBinaryParameters(4, 4, 1, ProductData.TYPE_INT16, 1, ByteOrder.LITTLE_ENDIAN),
                new GenericBinaryParameters(4, 4, 1, ProductData.TYPE_INT16, -2, ByteOrder.LITTLE_ENDIAN),
                new GenericBinaryParameters(0, 4, 1, ProductData.TYPE_INT16, 0, ByteOrder.LITTLE_ENDIAN)}) {
            try {
                read(new GenericReader(new GenericReaderPlugIn()), file, bad).dispose();
                fail("accepted " + bad.width + "x" + bad.height + "x" + bad.numBands + " header " + bad.headerBytes);
            } catch (IOException expected) {
                // the message says why
                assertTrue(expected.getMessage(), expected.getMessage().length() > 10);
            }
        }
    }

    /** close() threw a NullPointerException for the complex reader and left the file open (locked on Windows). */
    @Test
    public void disposeReleasesTheFile() throws IOException {
        final File file = writeBsq("close.cpx", 4, 4, 1, ProductData.TYPE_INT16, 0, ByteOrder.LITTLE_ENDIAN, true);
        final Product p = read(new GenericComplexReader(new GenericComplexReaderPlugIn()), file,
                new GenericBinaryParameters(4, 4, 1, ProductData.TYPE_INT16, 0, ByteOrder.LITTLE_ENDIAN));
        readBand(p.getBand("i"), 0, 0, 4, 4);
        p.dispose();
        assertTrue("the file is still open", file.delete());
    }

    /** Outside the Desktop the product was 0 x 0, without an error. */
    @Test
    public void withoutTheDesktopTheLayoutComesFromAPropertiesFile() throws IOException {
        final File file = writeBsq("side.bin", 5, 3, 2, ProductData.TYPE_FLOAT32, 4, ByteOrder.BIG_ENDIAN, false);
        try {
            new GenericReader(new GenericReaderPlugIn()).readProductNodes(file, null).dispose();
            fail("no layout");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains(".properties"));
        }
        try (OutputStream out = Files.newOutputStream(new File(dir, "side.bin.properties").toPath())) {
            out.write(("width=5\nheight=3\nbands=2\ndataType=float32\nheaderBytes=4\nbyteOrder=big\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
        }
        final Product p = new GenericReader(new GenericReaderPlugIn()).readProductNodes(file, null);
        try {
            assertEquals(5, p.getSceneRasterWidth());
            assertEquals(2, p.getNumBands());
            assertEquals(value(1, 4, 2), readBand(p.getBand("band2"), 4, 2, 1, 1)[0], 0);
        } finally {
            p.dispose();
        }
    }

    /**
     * Offsets were int products: line y of a W-wide complex float32 image is at 8 * W * y, past 2^31 here.
     * The file is sparse where the file system allows it; it is written in the build folder, not in the temp folder.
     */
    @Test
    public void offsetsPastTwoGigabytesAreReached() throws IOException {
        final int w = 100_000, h = 3_000;
        final long size = 8L * w * h; // 2.4 GB
        final File big = new File("target", "generic-reader-2gb.cpx");
        big.getParentFile().mkdirs();
        Assume.assumeTrue("not enough disk space", big.getAbsoluteFile().getParentFile().getUsableSpace() > 3 * size);
        try {
            try (RandomAccessFile raf = new RandomAccessFile(big, "rw")) {
                raf.setLength(size);
                final long last = size - 8L * w + 8L * 12; // pixel 12 of the last line
                raf.seek(last);
                raf.writeFloat(123.5f);
                raf.writeFloat(-7.25f);
            }
            final Product p = read(new GenericComplexReader(new GenericComplexReaderPlugIn()), big,
                    new GenericBinaryParameters(w, h, 1, ProductData.TYPE_FLOAT32, 0, ByteOrder.BIG_ENDIAN));
            try {
                assertEquals(123.5, readBand(p.getBand("i"), 12, h - 1, 1, 1)[0], 0);
                assertEquals(-7.25, readBand(p.getBand("q"), 12, h - 1, 1, 1)[0], 0);
            } finally {
                p.dispose();
            }
        } finally {
            big.delete();
        }
    }

    @Test
    public void propertiesFileValuesAreChecked() throws IOException {
        final File props = new File(dir, "x.properties");
        Files.write(props.toPath(), "width=4\nheight=4\ndataType=complex\n".getBytes(StandardCharsets.ISO_8859_1));
        try {
            GenericBinaryParameters.read(props);
            fail("unknown type accepted");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("data type"));
        }
    }

    /**
     * The product was full size while the base class added the subset's offset and step to every read: a region
     * (the Read operator's, Open Product's) was shifted data, its bottom rows the next band's.
     */
    @Test
    public void aSubsetReadsItsOwnSamples() throws IOException {
        final File file = writeBsq("subset.bin", 10, 8, 2, ProductData.TYPE_INT16, 4, ByteOrder.LITTLE_ENDIAN, false);
        final GenericReader reader = new GenericReader(new GenericReaderPlugIn());
        reader.setParameters(new GenericBinaryParameters(10, 8, 2, ProductData.TYPE_INT16, 4, ByteOrder.LITTLE_ENDIAN));
        // a region, with a band subset
        final ProductSubsetDef def = new ProductSubsetDef();
        def.setSubsetRegion(new PixelSubsetRegion(2, 3, 5, 4, 0));
        def.setNodeNames(new String[]{"band2"});
        Product p = reader.readProductNodes(file, def);
        try {
            assertEquals(5, p.getSceneRasterWidth());
            assertEquals(4, p.getSceneRasterHeight());
            assertEquals(1, p.getNumBands());
            final double[] v = readBand(p.getBand("band2"), 0, 0, 5, 4);
            assertEquals(value(1, 2, 3), v[0], 0);
            assertEquals(value(1, 6, 6), v[19], 0);
        } finally {
            p.dispose();
        }
        // sub-sampling (snap-core's base reader refuses a region with sub-sampling, for every reader)
        final ProductSubsetDef step = new ProductSubsetDef();
        step.setSubSampling(3, 2);
        final GenericReader stepReader = new GenericReader(new GenericReaderPlugIn());
        stepReader.setParameters(new GenericBinaryParameters(10, 8, 2, ProductData.TYPE_INT16, 4,
                ByteOrder.LITTLE_ENDIAN));
        p = stepReader.readProductNodes(file, step);
        try {
            assertEquals(4, p.getSceneRasterWidth());
            assertEquals(4, p.getSceneRasterHeight());
            final double[] v = readBand(p.getBand("band1"), 0, 0, 4, 4);
            assertEquals(value(0, 3, 0), v[1], 0);
            assertEquals(value(0, 9, 6), v[15], 0);
        } finally {
            p.dispose();
        }
        assertTrue("the full product's file is closed with the subset", file.delete());
    }

    /** The XML was loaded after the sample type was set and overwrote it. */
    @Test
    public void anXmlFileDoesNotOverrideTheSampleType() throws IOException {
        final File file = writeBsq("meta.cpx", 4, 3, 1, ProductData.TYPE_FLOAT32, 0, ByteOrder.LITTLE_ENDIAN, true);
        final Product source = new Product("other", "OTHER", 4, 3);
        final org.esa.snap.core.datamodel.MetadataElement abs =
                AbstractMetadata.addAbstractedMetadataHeader(source.getMetadataRoot());
        abs.setAttributeString(AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        abs.setAttributeString(AbstractMetadata.MISSION, "TESTSAT");
        AbstractMetadataIO.Save(source, abs, new File(dir, "meta.xml"));
        final Product p = read(new GenericComplexReader(new GenericComplexReaderPlugIn()), file,
                new GenericBinaryParameters(4, 3, 1, ProductData.TYPE_FLOAT32, 0, ByteOrder.LITTLE_ENDIAN));
        try {
            final org.esa.snap.core.datamodel.MetadataElement root = AbstractMetadata.getAbstractedMetadata(p);
            assertEquals("TESTSAT", root.getAttributeString(AbstractMetadata.MISSION));
            assertEquals("COMPLEX", root.getAttributeString(AbstractMetadata.SAMPLE_TYPE));
            assertEquals("meta.cpx", root.getAttributeString(AbstractMetadata.PRODUCT));
        } finally {
            p.dispose();
        }
    }

    /** int64 opened and then failed in every tile; a misspelled key took its default. */
    @Test
    public void unsupportedTypesAndUnknownKeysAreRefused() throws IOException {
        final File props = new File(dir, "y.properties");
        Files.write(props.toPath(), "width=4\nheight=4\ndataType=int64\n".getBytes(StandardCharsets.ISO_8859_1));
        try {
            GenericBinaryParameters.read(props);
            fail("int64 accepted");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("unsupported"));
        }
        Files.write(props.toPath(), "width=4\nheight=4\ndatatype=float32\n".getBytes(StandardCharsets.ISO_8859_1));
        try {
            GenericBinaryParameters.read(props);
            fail("misspelled key accepted");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("datatype"));
        }
        Files.write(props.toPath(), "width=4\nheight=4\nbyteOrder=littlefoo\n".getBytes(StandardCharsets.ISO_8859_1));
        try {
            GenericBinaryParameters.read(props);
            fail("byte order accepted");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("byte order"));
        }
    }

    /** Complex data is one i/q band: bands=2 failed as a short file. */
    @Test
    public void theBandsValueIsNotUsedForComplexData() throws IOException {
        final File file = writeBsq("one.cpx", 4, 3, 1, ProductData.TYPE_INT16, 0, ByteOrder.LITTLE_ENDIAN, true);
        new GenericBinaryParameters(4, 3, 2, ProductData.TYPE_INT16, 0, ByteOrder.LITTLE_ENDIAN).validate(file, true);
        new GenericBinaryParameters(4, 3, 0, ProductData.TYPE_INT16, 0, ByteOrder.LITTLE_ENDIAN).validate(file, true);
    }

    @Test
    public void thePreferencesKeepTheLayout() {
        final java.util.prefs.Preferences prefs = new MemoryPreferences();
        final GenericBinaryParameters p = new GenericBinaryParameters(7, 9, 3, ProductData.TYPE_UINT16, 12,
                ByteOrder.BIG_ENDIAN);
        p.save(prefs, "t.");
        GenericBinaryParameters back = GenericBinaryParameters.load(prefs, "t.", new GenericBinaryParameters());
        assertEquals(7, back.width);
        assertEquals(3, back.numBands);
        assertEquals(ProductData.TYPE_UINT16, back.dataType);
        assertEquals(ByteOrder.BIG_ENDIAN, back.byteOrder);
        prefs.put("t.dataType", "nonsense"); // a bad type keeps the byte order
        back = GenericBinaryParameters.load(prefs, "t.", new GenericBinaryParameters());
        assertEquals(ByteOrder.BIG_ENDIAN, back.byteOrder);
    }

    /** "1,000" was committed as 1, "1.5" as 1, 5000000000 wrapped. */
    @Test
    public void dialogNumbersAreWholeAndInRange() throws IOException {
        assertEquals(1000, eu.esa.microwave.dat.dialogs.GenericBinaryDialog.parseWhole("w", " 1000 ", 1, 10000));
        for (String bad : new String[]{"1,000", "1.5", "12abc", "", "5000000000", "0"}) {
            try {
                eu.esa.microwave.dat.dialogs.GenericBinaryDialog.parseWhole("w", bad, 1, Integer.MAX_VALUE);
                fail("accepted " + bad);
            } catch (IOException expected) {
                // the message says why
            }
        }
    }

    /** Preferences in memory: the user root is the registry on Windows. */
    private static final class MemoryPreferences extends java.util.prefs.AbstractPreferences {
        private final java.util.Map<String, String> values = new java.util.HashMap<>();

        MemoryPreferences() {
            super(null, "");
        }

        @Override
        protected void putSpi(String key, String value) {
            values.put(key, value);
        }

        @Override
        protected String getSpi(String key) {
            return values.get(key);
        }

        @Override
        protected void removeSpi(String key) {
            values.remove(key);
        }

        @Override
        protected void removeNodeSpi() {
        }

        @Override
        protected String[] keysSpi() {
            return values.keySet().toArray(new String[0]);
        }

        @Override
        protected String[] childrenNamesSpi() {
            return new String[0];
        }

        @Override
        protected java.util.prefs.AbstractPreferences childSpi(String name) {
            throw new UnsupportedOperationException();
        }

        @Override
        protected void syncSpi() {
        }

        @Override
        protected void flushSpi() {
        }
    }
}
