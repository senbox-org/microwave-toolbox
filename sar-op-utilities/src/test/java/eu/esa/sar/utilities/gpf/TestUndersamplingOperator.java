/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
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
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.FilterWindow;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.junit.Test;

import java.awt.Dimension;
import java.awt.RenderingHints;
import java.util.HashMap;
import java.util.Map;

import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit test for UndersamplingOperator.
 */
public class TestUndersamplingOperator {

    private final static OperatorSpi spi = new UndersamplingOp.Spi();

    @Test
    public void testSpiCreatesOperator() {
        final UndersamplingOp op = (UndersamplingOp) spi.createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = UndersamplingOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Undersample", md.alias());
    }

    /**
     * Tests sub-sampling method in undersampling operator with a 6x12 "DETECTED" test product.
     *
     * @throws Exception general exception
     */
    @Test
    public void testUndersamplingWithSubSampling() throws Exception {

        Product sourceProduct = createTestProduct(12, 6);

        UndersamplingOp op = (UndersamplingOp) spi.createOperator();
        assertNotNull(op);
        op.setSourceProduct(sourceProduct);

        op.setUndersamplingMethod(op.SUB_SAMPLING);
        op.setSubSamplingRate(3, 3);

        // get targetProduct: execute initialize()
        Product targetProduct = op.getTargetProduct();
        TestUtils.verifyProduct(targetProduct, true, true);

        Band band = targetProduct.getBandAt(0);
        assertNotNull(band);

        // readPixels: execute computeTiles()
        float[] floatValues = new float[8];
        band.readPixels(0, 0, 4, 2, floatValues, ProgressMonitor.NULL);

        // compare with expected outputs:
        float[] expectedValues = {1.0f, 4.0f, 7.0f, 10.0f, 37.0f, 40.0f, 43.0f, 46.0f};
        assertArrayEquals(Arrays.toString(floatValues), expectedValues, floatValues, 0.0001f);

        // compare updated metadata
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(targetProduct);
        TestUtils.attributeEquals(abs, AbstractMetadata.azimuth_spacing, 4.5);
        TestUtils.attributeEquals(abs, AbstractMetadata.range_spacing, 6.0);
        TestUtils.attributeEquals(abs, AbstractMetadata.line_time_interval, 0.03);

        TestUtils.attributeEquals(abs, AbstractMetadata.first_line_time, "10-MAY-2008 20:30:46.890683");
    }

    /**
     * Tests low pass kernel filtering in undersampling operator with a 6x12 "DETECTED" test product.
     *
     * @throws Exception general exception
     */
    @Test
    public void testUndersamplingWithLowPassKernel() throws Exception {

        Product sourceProduct = createTestProduct(12, 6);

        UndersamplingOp op = (UndersamplingOp) spi.createOperator();
        assertNotNull(op);
        op.setSourceProduct(sourceProduct);

        op.setUndersamplingMethod(op.KERNEL_FILTERING);
        op.setFilterSize(FilterWindow.SIZE_3x3);
        op.setOutputImageBy(op.IMAGE_SIZE);
        op.setOutputImageSize(2, 4);

        // get targetProduct: execute initialize()
        Product targetProduct = op.getTargetProduct();
        TestUtils.verifyProduct(targetProduct, true, true);

        Band band = targetProduct.getBandAt(0);
        assertNotNull(band);

        // readPixels: execute computeTiles()
        float[] floatValues = new float[8];
        band.readPixels(0, 0, 4, 2, floatValues, ProgressMonitor.NULL);

        // compare with expected outputs:
        float[] expectedValues = {14.0f, 17.0f, 20.0f, 23.0f, 50.0f, 53.0f, 56.0f, 59.0f};
        assertArrayEquals(Arrays.toString(floatValues), expectedValues, floatValues, 0.0001f);

        // compare updated metadata
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(targetProduct);
        TestUtils.attributeEquals(abs, AbstractMetadata.azimuth_spacing, 4.5);
        TestUtils.attributeEquals(abs, AbstractMetadata.range_spacing, 6.0);
        TestUtils.attributeEquals(abs, AbstractMetadata.line_time_interval, 0.03);
        TestUtils.attributeEquals(abs, AbstractMetadata.first_line_time, "10-MAY-2008 20:30:46.900683");
    }

    private static UndersamplingOp kernelOp(Product source, int rows, int cols) {
        UndersamplingOp op = (UndersamplingOp) spi.createOperator();
        op.setSourceProduct(source);
        op.setUndersamplingMethod(UndersamplingOp.KERNEL_FILTERING);
        op.setFilterSize(FilterWindow.SIZE_3x3);
        op.setOutputImageBy(UndersamplingOp.IMAGE_SIZE);
        op.setOutputImageSize(rows, cols);
        return op;
    }

    private static float[] read(Band band) throws Exception {
        final float[] values = new float[band.getRasterWidth() * band.getRasterHeight()];
        band.readPixels(0, 0, band.getRasterWidth(), band.getRasterHeight(), values, ProgressMonitor.NULL);
        return values;
    }

    private static void assertGeoEquals(GeoCoding expected, double ex, double ey, GeoCoding actual, double ax, double ay) {
        final GeoPos e = expected.getGeoPos(new PixelPos(ex, ey), null);
        final GeoPos a = actual.getGeoPos(new PixelPos(ax, ay), null);
        assertEquals(e.lat, a.lat, 1e-4);
        assertEquals(e.lon, a.lon, 1e-4);
    }

    /** Sub-sampling replaced the geocoding with grids that all sampled source pixel (0, 0). */
    @Test
    public void subSamplingKeepsTheGeoCoding() throws Exception {
        Product source = createTestProduct(12, 6);
        UndersamplingOp op = (UndersamplingOp) spi.createOperator();
        op.setSourceProduct(source);
        op.setUndersamplingMethod(UndersamplingOp.SUB_SAMPLING);
        op.setSubSamplingRate(3, 3);
        Product target = op.getTargetProduct();

        // target pixel i is source pixel 3 i
        assertGeoEquals(source.getSceneGeoCoding(), 9.5, 3.5, target.getSceneGeoCoding(), 3.5, 1.5);
        assertNotEquals(target.getSceneGeoCoding().getGeoPos(new PixelPos(0.5, 0.5), null).lon,
                target.getSceneGeoCoding().getGeoPos(new PixelPos(3.5, 0.5), null).lon, 1e-3);
        assertEquals("the metadata is copied once", 1, countElements(target.getMetadataRoot(), AbstractMetadata.ABSTRACT_METADATA_ROOT));
    }

    private static int countElements(MetadataElement root, String name) {
        int n = 0;
        for (MetadataElement e : root.getElements()) {
            n += e.getName().equals(name) ? 1 : 0;
        }
        return n;
    }

    /** A spacing of a step that does not divide the size: it was src * W / Wt, not src * step. */
    @Test
    public void subSamplingSpacingIsTheStepsWhenTheSizeDoesNotDivide() throws Exception {
        UndersamplingOp op = (UndersamplingOp) spi.createOperator();
        op.setSourceProduct(createTestProduct(13, 7));
        op.setUndersamplingMethod(UndersamplingOp.SUB_SAMPLING);
        op.setSubSamplingRate(3, 3);
        Product target = op.getTargetProduct();
        assertEquals(5, target.getSceneRasterWidth());
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(target);
        assertEquals(6.0, abs.getAttributeDouble(AbstractMetadata.range_spacing), 1e-6);
        assertEquals(4.5, abs.getAttributeDouble(AbstractMetadata.azimuth_spacing), 1e-6);
    }

    /** The width follows the range spacing and the height the azimuth spacing: they were swapped. */
    @Test
    public void pixelSpacingSizesRangeAcrossAndAzimuthDown() throws Exception {
        Product source = createTestProduct(40, 30);
        UndersamplingOp op = (UndersamplingOp) spi.createOperator();
        op.setSourceProduct(source);
        op.setParameter("method", UndersamplingOp.KERNEL_FILTERING);
        op.setParameter("outputImageBy", UndersamplingOp.PIXEL_SPACING);
        op.setParameter("rangeSpacing", 8.0f);   // source 2 m: 40 -> 10
        op.setParameter("azimuthSpacing", 4.5f); // source 1.5 m: 30 -> 10
        Product target = op.getTargetProduct();
        assertEquals(10, target.getSceneRasterWidth());
        assertEquals(10, target.getSceneRasterHeight());
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(target);
        assertEquals(8.0, abs.getAttributeDouble(AbstractMetadata.range_spacing), 1e-6);
        assertEquals(4.5, abs.getAttributeDouble(AbstractMetadata.azimuth_spacing), 1e-6);
    }

    /** The spacing, line interval and geocoding follow the step that is used, also when it is not a whole number. */
    @Test
    public void kernelGeometryFollowsTheStep() throws Exception {
        Product source = createTestProduct(100, 40);
        UndersamplingOp op = kernelOp(source, 10, 30);
        Product target = op.getTargetProduct();
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(target);
        final double step = 100.0 / 30;
        assertEquals(2.0 * step, abs.getAttributeDouble(AbstractMetadata.range_spacing), 1e-6);
        assertEquals(1.5 * 4, abs.getAttributeDouble(AbstractMetadata.azimuth_spacing), 1e-6);
        assertEquals(0.04, abs.getAttributeDouble(AbstractMetadata.line_time_interval), 1e-9);
        // target pixel centre t + 0.5 is source position (t + 0.5) * step
        assertGeoEquals(source.getSceneGeoCoding(), 17.5 * step, 6.5 * 4, target.getSceneGeoCoding(), 17.5, 6.5);
        // the first line is centred 1.5 source lines in, the last 1.5 lines before the end
        final double first = source.getStartTime().getMJD() + 1.5 * 0.01 / 86400;
        assertEquals(first, abs.getAttributeUTC(AbstractMetadata.first_line_time).getMJD(), 1e-11);
        assertEquals(first + 36 * 0.01 / 86400, abs.getAttributeUTC(AbstractMetadata.last_line_time).getMJD(), 1e-11);
        // the near range moves by (step - 1) / 2 source pixels
        assertEquals(800000 + (step - 1) / 2 * 2.0,
                abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel), 1e-6);
    }

    /** A map projection is scaled by the steps; it used to be replaced by tie-point geocoding. */
    @Test
    public void aMapProjectionIsScaled() throws Exception {
        Product source = createTestProduct(40, 20);
        source.setSceneGeoCoding(new CrsGeoCoding(org.geotools.referencing.CRS.decode("EPSG:32611", true),
                40, 20, 500000, 4000000, 10, 10, 0.5, 0.5));
        Product target = kernelOp(source, 10, 20).getTargetProduct();
        assertTrue(target.getSceneGeoCoding() instanceof CrsGeoCoding);
        assertGeoEquals(source.getSceneGeoCoding(), 3.0, 3.0, target.getSceneGeoCoding(), 1.5, 1.5);
    }

    /** dB is averaged as intensity, no-data and NaN are left out, a window of no data gives no data. */
    @Test
    public void dbNoDataAndNaN() throws Exception {
        Product source = createTestProduct(6, 3);
        Band db = source.addBand("Sigma0_db", ProductData.TYPE_FLOAT32);
        db.setUnit(Unit.INTENSITY_DB);
        db.setNoDataValue(-999);
        db.setNoDataValueUsed(true);
        db.setData(ProductData.createInstance(new float[]{
                0, 10, 0, -999, -999, -999,
                0, 0, 0, -999, -999, -999,
                Float.NaN, 0, 0, -999, -999, -999}));
        UndersamplingOp op = kernelOp(source, 1, 2);
        op.setParameter("sourceBands", "Sigma0_db");
        float[] values = read(op.getTargetProduct().getBand("Sigma0_db"));
        assertEquals(10 * Math.log10((10 + 7) / 8.0), values[0], 1e-5);
        assertEquals(-999f, values[1], 0);
    }

    /** A complex pair is filtered as intensity, as the help says; i and q were filtered apart. */
    @Test
    public void complexBandsBecomeIntensity() throws Exception {
        Product source = createTestProduct(3, 3);
        Band i = source.addBand("i_VV", ProductData.TYPE_FLOAT32);
        i.setUnit(Unit.REAL);
        i.setData(ProductData.createInstance(new float[]{1, -1, 1, -1, 1, -1, 1, -1, 1}));
        Band q = source.addBand("q_VV", ProductData.TYPE_FLOAT32);
        q.setUnit(Unit.IMAGINARY);
        q.setData(ProductData.createInstance(new float[9]));
        UndersamplingOp op = kernelOp(source, 1, 1);
        op.setParameter("sourceBands", new String[]{"i_VV", "q_VV"});
        Product target = op.getTargetProduct();
        assertEquals(Unit.INTENSITY, target.getBand("Intensity_VV").getUnit());
        assertEquals(1.0, read(target.getBand("Intensity_VV"))[0], 1e-6);
    }

    /** Phase is averaged on the circle: -pi and pi do not average to 0. */
    @Test
    public void phaseHasItsCircularMean() throws Exception {
        Product source = createTestProduct(2, 2);
        Band phase = source.addBand("Phase", ProductData.TYPE_FLOAT32);
        phase.setUnit(Unit.PHASE);
        phase.setData(ProductData.createInstance(new float[]{3.1f, -3.1f, 3.1f, -3.1f}));
        UndersamplingOp op = kernelOp(source, 1, 1);
        op.setParameter("sourceBands", "Phase");
        assertEquals(Math.PI, Math.abs(read(op.getTargetProduct().getBand("Phase"))[0]), 1e-6);
    }

    /** Rendered with tile size hints, which do take effect, the output does not depend on the tiling. */
    @Test
    public void manyTilesGiveTheSameAsOne() throws Exception {
        final int w = 700, h = 600;
        float[][] results = new float[2][];
        for (int run = 0; run < 2; run++) {
            Map<String, Object> params = new HashMap<>();
            params.put("outputImageBy", UndersamplingOp.IMAGE_SIZE);
            params.put("targetImageHeight", 210);
            params.put("targetImageWidth", 230);
            Product target = GPF.createProduct("Undersample", params, createTestProduct(w, h),
                    new RenderingHints(GPF.KEY_TILE_SIZE, run == 0 ? new Dimension(37, 41) : new Dimension(230, 210)));
            assertEquals(run == 0 ? 37 : 230, target.getPreferredTileSize().width);
            results[run] = read(target.getBand("band1"));
        }
        assertArrayEquals(results[1], results[0], 0f);
        // inside the image the source is linear, value = y * w + x + 1, so the box mean is the value at the centre
        final double sx = (double) w / 230, sy = (double) h / 210;
        for (int t : new int[]{57, 120}) {
            for (int s = 100; s <= 150; s += 50) {
                final double cx = (s + 0.5) * sx - 0.5, cy = (t + 0.5) * sy - 0.5;
                assertEquals("pixel " + s + ", " + t, cy * w + cx + 1, results[0][t * 230 + s], 0.01);
            }
        }
    }

    /** A flag band keeps its type, coding and centre values: a float band could not take the coding and failed. */
    @Test
    public void aFlagBandKeepsItsTypeAndCoding() throws Exception {
        Product source = createTestProduct(6, 6);
        Band flags = source.addBand("flags", ProductData.TYPE_UINT8);
        FlagCoding coding = new FlagCoding("flags");
        coding.addFlag("LAND", 1, "land");
        source.getFlagCodingGroup().add(coding);
        flags.setSampleCoding(coding);
        final byte[] data = new byte[36];
        for (int k = 0; k < 36; k++) {
            data[k] = (byte) ((k % 6) / 3);
        }
        flags.setData(ProductData.createUnsignedInstance(data));
        Product target = kernelOp(source, 2, 2).getTargetProduct();
        Band band = target.getBand("flags");
        assertEquals(ProductData.TYPE_UINT8, band.getDataType());
        assertNotNull(band.getFlagCoding());
        float[] values = read(band);
        assertArrayEquals(new float[]{0, 1, 0, 1}, values, 0f);
    }

    /** A band with its own geocoding, as every GeoTIFF band has, gets the target scene's, not the source grid's. */
    @Test
    public void bandsTakeTheTargetGeoCoding() throws Exception {
        Product source = createTestProduct(40, 20);
        CrsGeoCoding crs = new CrsGeoCoding(org.geotools.referencing.CRS.decode("EPSG:32611", true),
                40, 20, 500000, 4000000, 10, 10, 0.5, 0.5);
        source.setSceneGeoCoding(crs);
        source.getBand("band1").setGeoCoding(crs);
        Product target = kernelOp(source, 10, 20).getTargetProduct();
        assertSame(target.getSceneGeoCoding(), target.getBand("band1").getGeoCoding());
        assertNotNull("the grids are kept", target.getTiePointGrid(OperatorUtils.TPG_LATITUDE));
    }

    /** A strong reduction reads a bounded source per tile, not the whole scene for one tile. */
    @Test
    public void aStrongReductionHasSmallTiles() throws Exception {
        Product source = createTestProduct(20000, 300);
        Product target = kernelOp(source, 3, 200).getTargetProduct();
        assertTrue(target.getPreferredTileSize().width * 100 <= UndersamplingOp.MAX_SOURCE_TILE);
    }

    @Test
    public void aBandOfAnotherSizeIsAnError() {
        Product source = createTestProduct(12, 6);
        source.addBand(new Band("small", ProductData.TYPE_FLOAT32, 6, 3));
        try {
            kernelOp(source, 3, 6).getTargetProduct();
            fail();
        } catch (OperatorException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("size"));
        }
    }

    @Test
    public void badParametersAreErrors() {
        for (Object[] params : new Object[][]{
                {"outputImageBy", UndersamplingOp.RATIO, "widthRatio", Float.NaN},
                {"outputImageBy", UndersamplingOp.RATIO, "widthRatio", 1.5f},
                {"outputImageBy", UndersamplingOp.PIXEL_SPACING, "rangeSpacing", 1.0f},
                {"method", UndersamplingOp.SUB_SAMPLING, "subSamplingX", 0}}) {
            UndersamplingOp op = (UndersamplingOp) spi.createOperator();
            op.setSourceProduct(createTestProduct(12, 6));
            try {
                for (int i = 0; i < params.length; i += 2) {
                    op.setParameter((String) params[i], params[i + 1]);
                }
                op.getTargetProduct();
                fail(Arrays.toString(params));
            } catch (OperatorException expected) {
                // reported
            }
        }
    }

    /**
     * Creates a 6-by-12 test product as shown below:
     * 1  2  3  4  5  6  7  8  9 10 11 12
     * 13 14 15 16 17 18 19 20 21 22 23 24
     * 25 26 27 28 29 30 31 32 33 34 35 36
     * 37 38 39 40 41 42 43 44 45 46 47 48
     * 49 50 51 52 53 54 55 56 57 58 59 60
     * 61 62 63 64 65 66 67 68 69 70 71 72
     *
     * @param w width
     * @param h height
     * @return the created product
     */
    private static Product createTestProduct(int w, int h) {

        Product testProduct = TestUtils.createProduct("ASA_APG_1P", w, h);

        // create a Band: band1
        Band band1 = testProduct.addBand("band1", ProductData.TYPE_INT32);
        band1.setUnit(Unit.AMPLITUDE);
        int[] intValues = new int[w * h];
        for (int i = 0; i < w * h; i++) {
            intValues[i] = i + 1;
        }
        band1.setData(ProductData.createInstance(intValues));

        // create abstracted metadata
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(testProduct);

        AbstractMetadata.setAttribute(abs, AbstractMetadata.range_spacing, 2.0F);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.azimuth_spacing, 1.5F);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.line_time_interval, 0.01F);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.first_line_time,
                AbstractMetadata.parseUTC("10-MAY-2008 20:30:46.890683"));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.last_line_time, new ProductData.UTC(
                AbstractMetadata.parseUTC("10-MAY-2008 20:30:46.890683").getMJD() + (h - 1) * 0.01 / 86400));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.slant_range_to_first_pixel, 800000.0);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.radar_frequency, 5300.0);
        testProduct.setStartTime(abs.getAttributeUTC(AbstractMetadata.first_line_time));

        return testProduct;
    }

}
