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
package eu.esa.sar.commons.test;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.SyntheticReaderPlugIn.Mode;
import org.esa.snap.core.dataio.ProductIOPlugInManager;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Data-free tests for the Phase 0 test utilities: KnownDefect, TestData strict mode,
 * PixelExpectations, ProductValidator.validateBandData, TruncatedProduct and PluginSelection.
 */
public class TestTestHarnessUtilities {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private String savedStrict;

    @After
    public void restoreStrict() {
        if (savedStrict == null) {
            System.clearProperty(TestData.PROPERTY_STRICT);
        } else {
            System.setProperty(TestData.PROPERTY_STRICT, savedStrict);
        }
    }

    private void setStrict(final boolean strict) {
        savedStrict = System.getProperty(TestData.PROPERTY_STRICT);
        System.setProperty(TestData.PROPERTY_STRICT, String.valueOf(strict));
    }

    // KnownDefect

    @Test
    @STTM("SNAP-4412")
    public void knownDefectPassesWhileDefectReproduces() {
        KnownDefect.expectFailure("T1", () -> {
            throw new AssertionError("still broken");
        });
    }

    @Test
    @STTM("SNAP-4412")
    public void knownDefectFailsOnceFixed() {
        try {
            KnownDefect.expectFailure("T1", () -> { });
        } catch (AssertionError e) {
            assertTrue(e.getMessage().contains("appears fixed"));
            return;
        }
        fail("expected AssertionError");
    }

    // TestData

    @Test
    @STTM("SNAP-4412")
    public void checkAvailableSkipsWhenNotStrict() throws Exception {
        setStrict(false);
        assertFalse(TestData.checkAvailable(new File(tmp.getRoot(), "missing.zip")));
        assertTrue(TestData.checkAvailable(tmp.newFile("present.zip")));
    }

    @Test
    @STTM("SNAP-4412")
    public void checkAvailableFailsWhenStrict() {
        setStrict(true);
        try {
            TestData.checkAvailable(new File(tmp.getRoot(), "missing.zip"));
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("missing.zip"));
            return;
        }
        fail("expected IllegalStateException in strict mode");
    }

    // PixelExpectations

    private Path writeExpectations(final String bandsJson) throws Exception {
        final Path file = tmp.newFile("expected.json").toPath();
        Files.write(file, ("{\"description\":\"synthetic\",\"tolerance\":1e-9,\"bands\":" + bandsJson + "}")
                .getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private Product syntheticProduct() throws Exception {
        return ReaderConformance.open(new SyntheticReaderPlugIn(Mode.CORRECT), tmp.getRoot().toPath().resolve("synthetic.syn"), null);
    }

    @Test
    @STTM("SNAP-4412")
    public void pixelExpectationsMatch() throws Exception {
        final PixelExpectations exp = PixelExpectations.fromFile(writeExpectations(
                "{\"data\":[[0,0," + SyntheticReaderPlugIn.value(0, 0) + "],[12,7," + SyntheticReaderPlugIn.value(12, 7) + "]]}"));
        final Product product = syntheticProduct();
        try {
            new ProductValidator(product).validatePixels(exp);
        } finally {
            product.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void pixelExpectationsReportMismatch() throws Exception {
        final PixelExpectations exp = PixelExpectations.fromFile(writeExpectations("{\"data\":[[3,4,-1]]}"));
        final Product product = syntheticProduct();
        try {
            exp.assertMatches(product);
            fail("expected mismatch");
        } catch (AssertionError e) {
            assertTrue(e.getMessage(), e.getMessage().contains("data(3,4) expected -1.0"));
        } finally {
            product.dispose();
        }
    }

    // ProductValidator.validateBandData

    @Test
    @STTM("SNAP-4412")
    public void validateBandDataAcceptsRealData() throws Exception {
        final Product product = syntheticProduct();
        try {
            new ProductValidator(product).validateBandData();
        } finally {
            product.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void validateBandDataRejectsAllZeroBand() throws Exception {
        final Product product = new Product("p", "t", 40, 30);
        final Band band = product.addBand("zeros", ProductData.TYPE_FLOAT32);
        band.setRasterData(ProductData.createInstance(ProductData.TYPE_FLOAT32, 40 * 30));
        try {
            new ProductValidator(product).validateBandData();
            fail("an all-zero band must be rejected");
        } catch (Exception e) {
            assertTrue(e.getMessage(), e.getMessage().contains("no valid pixels"));
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void validateBandDataAllowsZeroMask() throws Exception {
        final Product product = new Product("p", "t", 40, 30);
        final Band band = product.addBand("layover_mask", ProductData.TYPE_INT8);
        band.setRasterData(ProductData.createInstance(ProductData.TYPE_INT8, 40 * 30));
        new ProductValidator(product).validateBandData();
    }

    @Test
    @STTM("SNAP-4412")
    public void validateBandDataChecksVirtualBands() throws Exception {
        final Product product = syntheticProduct();
        try {
            product.addBand("broken", "band_1 * 2", ProductData.TYPE_FLOAT32);
            new ProductValidator(product).validateBandData();
            fail("an unevaluable virtual band must be rejected");
        } catch (Exception e) {
            assertTrue(e.getMessage(), e.getMessage().contains("broken"));
        } finally {
            product.dispose();
        }
    }

    // TruncatedProduct

    @Test
    @STTM("SNAP-4412")
    public void truncatedProductMirrorsAndTruncates() throws Exception {
        final Path root = tmp.newFolder("product").toPath();
        Files.createDirectories(root.resolve("measurement"));
        final Path image = root.resolve("measurement/image.tif");
        Files.write(image, new byte[1000]);
        Files.write(root.resolve("product.xml"), "<xml/>".getBytes(StandardCharsets.UTF_8));

        final Path work = tmp.newFolder("work").toPath();
        try (TruncatedProduct truncated = TruncatedProduct.create(root, work, 0.25, Path.of("measurement/image.tif"))) {
            assertEquals(250, Files.size(truncated.resolve(image)));
            assertEquals("<xml/>", new String(Files.readAllBytes(truncated.resolve(root.resolve("product.xml"))),
                    StandardCharsets.UTF_8));
            assertEquals(1000, Files.size(image));
        }
        try (java.util.stream.Stream<Path> left = Files.list(work)) {
            assertEquals("mirror removed on close", 0, left.count());
        }
    }

    // PluginSelection

    @Test
    @STTM("SNAP-4412")
    public void pluginSelectionFindsRegisteredReader() throws Exception {
        final SyntheticReaderPlugIn plugIn = new SyntheticReaderPlugIn(Mode.CORRECT);
        final ProductIOPlugInManager manager = ProductIOPlugInManager.getInstance();
        manager.addReaderPlugIn(plugIn);
        try {
            final Path input = tmp.getRoot().toPath().resolve("synthetic.syn");
            PluginSelection.assertSelected(input, "SyntheticReaderPlugIn");
            assertEquals(SyntheticReaderPlugIn.class.getName(), PluginSelection.selected(input));
        } finally {
            manager.removeReaderPlugIn(plugIn);
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void pluginSelectionReportsAmbiguity() {
        final SyntheticReaderPlugIn a = new SyntheticReaderPlugIn(Mode.CORRECT);
        final SyntheticReaderPlugIn b = new SyntheticReaderPlugIn(Mode.SWALLOW_ERRORS) {
        };
        final ProductIOPlugInManager manager = ProductIOPlugInManager.getInstance();
        manager.addReaderPlugIn(a);
        manager.addReaderPlugIn(b);
        try {
            PluginSelection.assertSelected(tmp.getRoot().toPath().resolve("synthetic.syn"), "SyntheticReaderPlugIn");
            fail("two INTENDED readers must be reported");
        } catch (AssertionError e) {
            assertTrue(e.getMessage(), e.getMessage().contains("exactly one INTENDED"));
        } finally {
            manager.removeReaderPlugIn(a);
            manager.removeReaderPlugIn(b);
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void detachedTiffDataOpensButFailsOnTrailingStrips() throws Exception {
        final Path dir = tmp.newFolder("tiffproduct").toPath();
        final java.awt.image.BufferedImage img =
                new java.awt.image.BufferedImage(64, 256, java.awt.image.BufferedImage.TYPE_USHORT_GRAY);
        for (int y = 0; y < 256; y++) {
            for (int x = 0; x < 64; x++) {
                img.getRaster().setSample(x, y, 0, 1 + x + y);
            }
        }
        final Path tif = dir.resolve("image.tif");
        final javax.imageio.ImageWriter writer = javax.imageio.ImageIO.getImageWritersByFormatName("tiff").next();
        try (javax.imageio.stream.ImageOutputStream out = javax.imageio.ImageIO.createImageOutputStream(tif.toFile())) {
            writer.setOutput(out);
            final javax.imageio.ImageWriteParam param = writer.getDefaultWriteParam();
            param.setTilingMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);
            param.setTiling(64, 16, 0, 0); // 16 tiles of 64x16
            writer.write(null, new javax.imageio.IIOImage(img, null, null), param);
        } finally {
            writer.dispose();
        }
        Files.write(dir.resolve("meta.xml"), "<x/>".getBytes(StandardCharsets.UTF_8));
        final long originalSize = Files.size(tif);

        try (TruncatedProduct damaged = TruncatedProduct.createWithDetachedTiffData(dir, tmp.getRoot().toPath(),
                0.5, tif)) {
            final File copy = damaged.resolve(tif).toFile();
            assertEquals("the damaged copy keeps its size", originalSize, copy.length());
            assertEquals("the original is untouched", originalSize, Files.size(tif));
            // the damage must take effect for every registered TIFF reader: either it raises, or (imageio-ext,
            // see detachedTiffTileRaisesInDefaultReader) it has no data and returns zeros
            final java.util.Iterator<javax.imageio.ImageReader> readers = javax.imageio.ImageIO.getImageReadersByFormatName("tiff");
            assertTrue("no TIFF reader registered", readers.hasNext());
            while (readers.hasNext()) {
                final javax.imageio.ImageReader reader = readers.next();
                final String name = reader.getClass().getName();
                try (javax.imageio.stream.ImageInputStream in = javax.imageio.ImageIO.createImageInputStream(copy)) {
                    reader.setInput(in);
                    assertEquals(name, 1, readRegion(reader, 0).getSample(0, 0, 0));
                    try {
                        final java.awt.image.Raster bottom = readRegion(reader, 240);
                        for (int y = 0; y < 16; y++) {
                            for (int x = 0; x < 64; x++) {
                                assertEquals(name + " returned data from a detached tile", 0, bottom.getSample(x, y, 0));
                            }
                        }
                    } catch (java.io.IOException | RuntimeException expected) {
                        // end of file
                    }
                } finally {
                    reader.dispose();
                }
            }
        }
        // the original still reads in full
        assertEquals(1 + 63 + 255, javax.imageio.ImageIO.read(tif.toFile()).getRaster().getSample(63, 255, 0));
    }

    private static java.awt.image.Raster readRegion(final javax.imageio.ImageReader reader, final int y) throws java.io.IOException {
        final javax.imageio.ImageReadParam param = reader.getDefaultReadParam();
        param.setSourceRegion(new java.awt.Rectangle(0, y, 64, 16));
        return reader.read(0, param).getRaster();
    }
}
