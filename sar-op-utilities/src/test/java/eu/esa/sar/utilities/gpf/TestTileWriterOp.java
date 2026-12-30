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
package eu.esa.sar.utilities.gpf;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.awt.Rectangle;
import java.io.File;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link TileWriterOp}.
 */
public class TestTileWriterOp {

    @Test
    public void testSpiCreatesOperator() {
        final TileWriterOp op = (TileWriterOp) new TileWriterOp.Spi().createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = TileWriterOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("TileWriter", md.alias());
        assertEquals("Tools", md.category());
        assertTrue("TileWriterOp must opt out of auto-write because it writes its own tiles",
                md.autoWriteDisabled());
    }

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static Product source(int w, int h) {
        final Product product = new Product("src", "type", w, h);
        final Band band = product.addBand("b", ProductData.TYPE_INT32);
        final int[] values = new int[w * h];
        for (int i = 0; i < values.length; i++) {
            values[i] = i;
        }
        band.setData(ProductData.createInstance(values));
        product.addMask("positive", "b > 0", "", java.awt.Color.RED, 0.5);
        return product;
    }

    private static TileWriterOp op(Product source, File file, Object... params) {
        final TileWriterOp op = new TileWriterOp();
        op.setParameterDefaultValues();
        op.setSourceProduct("source", source);
        op.setParameter("file", file);
        for (int i = 0; i < params.length; i += 2) {
            op.setParameter((String) params[i], params[i + 1]);
        }
        return op;
    }

    private static List<Rectangle> regions(Product source, Object... params) {
        final TileWriterOp op = op(source, new File("out.dim"), params);
        op.getTargetProduct();
        return op.regions(source.getSceneRasterWidth(), source.getSceneRasterHeight());
    }

    private static long area(List<Rectangle> regions) {
        return regions.stream().mapToLong(r -> (long) r.width * r.height).sum();
    }

    /** "2" was offered but made a 1 x 1 grid and crashed on the second, empty piece. */
    @Test
    public void twoTilesAreTwoHalves() {
        final List<Rectangle> regions = regions(source(101, 50), "numberOfTiles", "2");
        assertEquals(Arrays.asList(new Rectangle(0, 0, 50, 50), new Rectangle(50, 0, 51, 50)), regions);
    }

    /** The integer division dropped the last columns and rows. */
    @Test
    public void thePiecesCoverTheWholeScene() {
        assertEquals(103L * 77, area(regions(source(103, 77), "numberOfTiles", "9")));
        final List<Rectangle> pixels = regions(source(103, 77), "divisionBy", "Pixels", "pixelSizeX", 50, "pixelSizeY", 40);
        assertEquals(6, pixels.size());
        assertEquals(103L * 77, area(pixels));
        assertEquals(new Rectangle(100, 40, 3, 37), pixels.get(5));
        assertEquals(1, regions(source(30, 30), "divisionBy", "Pixels", "pixelSizeX", 500, "pixelSizeY", 500).size());
    }

    /** The overlap reaches that far into each neighbour, cut at the scene; the first piece had twice that. */
    @Test
    public void theOverlapIsSymmetricAndInsideTheScene() {
        final List<Rectangle> regions = regions(source(100, 100), "numberOfTiles", "4", "overlap", 5);
        assertEquals(new Rectangle(0, 0, 55, 55), regions.get(0));
        assertEquals(new Rectangle(45, 45, 55, 55), regions.get(3));
    }

    @Test
    public void badParametersAreErrors() {
        for (Object[] params : new Object[][]{{"overlap", -1}, {"divisionBy", "Pixels", "pixelSizeX", 0}}) {
            try {
                regions(source(10, 10), params);
                fail(Arrays.toString(params));
            } catch (OperatorException expected) {
                // reported
            }
        }
        try {
            regions(source(1, 1), "numberOfTiles", "4");
            fail("a 1 x 1 product has no 4 tiles");
        } catch (OperatorException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("cannot be divided"));
        }
    }

    /** No extension gave out_1null; one of another format is replaced by the format's. */
    @Test
    public void piecesHaveTheFormatsExtension() {
        assertEquals(".dim", TileWriterOp.extension(new File("out"), new String[]{".dim"}));
        assertEquals(".dim", TileWriterOp.extension(new File("out.dim"), new String[]{".dim"}));
        assertEquals(".tif", TileWriterOp.extension(new File("out.dim"), new String[]{".tif", ".tiff"}));
        assertEquals(".TIFF", TileWriterOp.extension(new File("out.TIFF"), new String[]{".tif", ".tiff"}));
    }

    /** A dot in the name is kept; the extension of a format, this one or another, is not. */
    @Test
    public void piecesKeepTheDotsOfTheName() {
        assertEquals("scene.v2", TileWriterOp.baseName(new File("scene.v2"), new String[]{".dim"}));
        assertEquals("out", TileWriterOp.baseName(new File("out.dim"), new String[]{".tif", ".tiff"}));
        assertEquals("out", TileWriterOp.baseName(new File("out.znap.zip"), new String[]{".znap.zip"}));
    }

    /** One pixel region cut every band: a smaller band of a multi-size product came whole into every piece. */
    @Test
    public void aMultiSizeProductIsAnError() {
        final Product source = source(100, 100);
        source.addBand(new Band("small", ProductData.TYPE_FLOAT32, 50, 50));
        try {
            op(source, new File("out.dim")).getTargetProduct();
            fail();
        } catch (OperatorException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("sizes"));
        }
    }

    /** A huge pixel size overflowed to no pieces; a tiny one would make millions; a huge overlap overflowed. */
    @Test
    public void extremeSizesAreHandled() {
        assertEquals(1, regions(source(30, 20), "divisionBy", "Pixels", "pixelSizeX", Integer.MAX_VALUE,
                "pixelSizeY", Integer.MAX_VALUE).size());
        for (Object[] params : new Object[][]{
                {"divisionBy", "Pixels", "pixelSizeX", 1, "pixelSizeY", 1},
                {"overlap", Integer.MAX_VALUE}}) {
            try {
                regions(source(300, 200), params);
                fail(Arrays.toString(params));
            } catch (OperatorException expected) {
                // reported
            }
        }
    }

    /** Each piece is written whole, with its pixels and masks, into a folder made for it. */
    @Test
    public void thePiecesAreWritten() throws Exception {
        final File file = new File(folder.getRoot(), "sub/out");
        final Product source = source(30, 20);
        final TileWriterOp op = op(source, file, "numberOfTiles", "4", "formatName", "BEAM-DIMAP");
        assertNotNull(op.getTargetProduct());
        op.execute(ProgressMonitor.NULL);

        for (int n = 1; n <= 4; n++) {
            assertTrue("piece " + n, new File(folder.getRoot(), "sub/out_" + n + ".dim").exists());
        }
        final Product last = ProductIO.readProduct(new File(folder.getRoot(), "sub/out_4.dim"));
        try {
            assertEquals(15, last.getSceneRasterWidth());
            assertEquals(10, last.getSceneRasterHeight());
            final int[] pixels = last.getBand("b").readPixels(0, 0, 15, 10, (int[]) null);
            assertEquals(10 * 30 + 15, pixels[0]);
            assertEquals(19 * 30 + 29, pixels[pixels.length - 1]);
            assertTrue(last.getMaskGroup().contains("positive"));
        } finally {
            last.dispose();
        }
        assertNotNull("the source is passed through", op.getTargetProduct().getBand("b"));
    }
}
