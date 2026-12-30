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
import eu.esa.sar.commons.test.ProcessorTest;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.junit.Test;

import java.awt.Dimension;
import java.awt.RenderingHints;
import java.util.HashMap;
import java.util.Map;

import java.io.File;
import java.util.Arrays;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * Unit test for OversamplingOperator.
 */
public class TestOversamplingOperator extends ProcessorTest {

    private final static File inputFile = TestData.inputStackIMS;

    private final OperatorSpi spi = new OversamplingOp.Spi();

    @Test
    public void testSpiCreatesOperator() {
        final OversamplingOp op = (OversamplingOp) spi.createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = OversamplingOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Oversample", md.alias());
    }

    private OversamplingOp op(Product source, float widthRatio, float heightRatio) {
        OversamplingOp op = (OversamplingOp) spi.createOperator();
        op.setSourceProduct(source);
        op.setParameter("widthRatio", widthRatio);
        op.setParameter("heightRatio", heightRatio);
        return op;
    }

    private static float[] read(Band band) throws Exception {
        final float[] values = new float[band.getRasterWidth() * band.getRasterHeight()];
        band.readPixels(0, 0, band.getRasterWidth(), band.getRasterHeight(), values, ProgressMonitor.NULL);
        return values;
    }

    /**
     * Every second sample is the source sample, and a real band stays real: the magnitude was written, which made
     * the samples between the source samples positive and wrong.
     */
    @Test
    public void testOversampling() throws Exception {
        Product sourceProduct = createTestProduct(12, 6);
        Product targetProduct = op(sourceProduct, 2, 2).getTargetProduct();
        TestUtils.verifyProduct(targetProduct, true, true);
        assertEquals(24, targetProduct.getSceneRasterWidth());
        assertEquals(12, targetProduct.getSceneRasterHeight());

        float[] values = read(targetProduct.getBand("band1"));
        for (int y = 0; y < 6; y++) {
            for (int x = 0; x < 12; x++) {
                assertEquals("source pixel " + x + ", " + y, y * 12 + x + 1, values[2 * y * 24 + 2 * x], 1e-3);
            }
        }
        // a linear ramp: the midpoints are near the mean of the neighbours inside the image
        // target pixel 11 of row 4 is source position 5.5 of row 2
        assertEquals((2 * 12 + 6 + 2 * 12 + 7) / 2.0, values[4 * 24 + 11], 0.1);
    }

    /** A sinusoid oversampled by 3/2 in range and 2 in azimuth is the sinusoid at the target positions. */
    @Test
    public void bandLimitedSignalIsInterpolated() throws Exception {
        final int w = 128, h = 96;
        Product source = createProduct(w, h);
        Band band = source.addBand("band1", ProductData.TYPE_FLOAT32);
        band.setUnit(Unit.AMPLITUDE);
        final float[] data = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                data[y * w + x] = (float) (10 + Math.cos(2 * Math.PI * 0.11 * x) * Math.sin(2 * Math.PI * 0.07 * y));
            }
        }
        band.setData(ProductData.createInstance(data));
        Product target = op(source, 1.5f, 2).getTargetProduct();
        assertEquals(192, target.getSceneRasterWidth());
        float[] values = read(target.getBand("band1"));
        for (int t = 60; t < 130; t += 7) {
            for (int s = 60; s < 130; s += 5) {
                final double x = s * 2.0 / 3, y = t / 2.0;
                final double expected = 10 + Math.cos(2 * Math.PI * 0.11 * x) * Math.sin(2 * Math.PI * 0.07 * y);
                assertEquals(s + ", " + t, expected, values[t * 192 + s], 0.03);
            }
        }
    }

    /**
     * An azimuth signal at Doppler + 0.4 PRF is interpolated around the Doppler centroid: around zero it would
     * alias. The Doppler came from the range frequency bin, not the range pixel, and was zero for other missions.
     */
    @Test
    public void complexDataIsOversampledAroundItsDopplerCentroid() throws Exception {
        final int w = 16, h = 128;
        final double prf = 1000, fdc = 400, f = fdc + 0.4 * prf; // 800 Hz: above prf / 2
        Product source = createProduct(w, h);
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(source);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.line_time_interval, 1 / prf);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.last_line_time, new ProductData.UTC(
                abs.getAttributeUTC(AbstractMetadata.first_line_time).getMJD() + (h - 1) / prf / 86400));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.slant_range_to_first_pixel, 800000.0);
        AbstractMetadata.setDopplerCentroidCoefficients(abs, new AbstractMetadata.DopplerCentroidCoefficientList[]{
                doppler(abs.getAttributeUTC(AbstractMetadata.first_line_time), fdc)});
        final float[] i = new float[w * h], q = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                i[y * w + x] = (float) Math.cos(2 * Math.PI * f * y / prf);
                q[y * w + x] = (float) Math.sin(2 * Math.PI * f * y / prf);
            }
        }
        Band bi = source.addBand("i_VV", ProductData.TYPE_FLOAT32);
        bi.setUnit(Unit.REAL);
        bi.setData(ProductData.createInstance(i));
        Band bq = source.addBand("q_VV", ProductData.TYPE_FLOAT32);
        bq.setUnit(Unit.IMAGINARY);
        bq.setData(ProductData.createInstance(q));

        Product target = op(source, 1, 2).getTargetProduct();
        assertNotNull(target.getBand("Intensity_VV"));
        float[] ti = read(target.getBand("i_VV")), tq = read(target.getBand("q_VV"));
        for (int t = 101; t < 160; t += 2) { // between source lines
            final double phase = 2 * Math.PI * f * (t / 2.0) / prf;
            assertEquals("line " + t, Math.cos(phase), ti[t * w + 5], 0.05);
            assertEquals("line " + t, Math.sin(phase), tq[t * w + 5], 0.05);
        }
        MetadataElement absTgt = AbstractMetadata.getAbstractedMetadata(target);
        assertEquals(0.0005, absTgt.getAttributeDouble(AbstractMetadata.line_time_interval), 1e-12);
    }

    private static AbstractMetadata.DopplerCentroidCoefficientList doppler(ProductData.UTC time, double fdc) {
        AbstractMetadata.DopplerCentroidCoefficientList list = new AbstractMetadata.DopplerCentroidCoefficientList();
        list.time = time;
        list.timeMJD = time.getMJD();
        list.slant_range_time = 5e6;
        list.coefficients = new double[]{fdc};
        return list;
    }

    /** Rendered with tile size hints, which do take effect, the output does not depend on the tiling. */
    @Test
    public void tilingDoesNotChangeTheOutput() throws Exception {
        final int w = 300, h = 260;
        float[][] results = new float[3][];
        final Dimension[] tiles = {new Dimension(47, 33), new Dimension(2048, 2048), new Dimension(512, 97)};
        for (int run = 0; run < 3; run++) {
            Product source = createProduct(w, h);
            Band band = source.addBand("band1", ProductData.TYPE_FLOAT32);
            band.setUnit(Unit.INTENSITY);
            final float[] data = new float[w * h];
            final java.util.Random random = new java.util.Random(3);
            for (int k = 0; k < data.length; k++) {
                data[k] = random.nextFloat();
            }
            band.setData(ProductData.createInstance(data));
            Map<String, Object> params = new HashMap<>();
            params.put("widthRatio", 2.5f);
            params.put("heightRatio", 1.5f);
            Product target = GPF.createProduct("Oversample", params, source, new RenderingHints(GPF.KEY_TILE_SIZE, tiles[run]));
            assertEquals(tiles[run].width, target.getPreferredTileSize().width);
            results[run] = read(target.getBand("band1"));
        }
        assertArrayEquals(results[1], results[0], 0f);
        assertArrayEquals(results[1], results[2], 0f);
    }

    private static Product complexProduct(int w, int h, double prf, String i, String q) {
        Product source = createProduct(w, h);
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(source);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.line_time_interval, 1 / prf);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.last_line_time, new ProductData.UTC(
                abs.getAttributeUTC(AbstractMetadata.first_line_time).getMJD() + (h - 1) / prf / 86400));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.slant_range_to_first_pixel, 800000.0);
        source.addBand(i, ProductData.TYPE_FLOAT32).setUnit(Unit.REAL);
        source.addBand(q, ProductData.TYPE_FLOAT32).setUnit(Unit.IMAGINARY);
        return source;
    }

    /** An azimuth tone in every column of a complex pair. */
    private static void tone(Product source, String i, String q, double f, double prf) {
        final int w = source.getSceneRasterWidth(), h = source.getSceneRasterHeight();
        final float[] re = new float[w * h], im = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                re[y * w + x] = (float) Math.cos(2 * Math.PI * f * y / prf);
                im[y * w + x] = (float) Math.sin(2 * Math.PI * f * y / prf);
            }
        }
        source.getBand(i).setData(ProductData.createInstance(re));
        source.getBand(q).setData(ProductData.createInstance(im));
    }

    private void assertTone(Product target, String i, String q, double f, double prf, int column) throws Exception {
        final int w = target.getSceneRasterWidth();
        float[] ti = read(target.getBand(i)), tq = read(target.getBand(q));
        for (int t = 101; t < 160; t += 2) {
            final double phase = 2 * Math.PI * f * (t / 2.0) / prf;
            assertEquals("line " + t, Math.cos(phase), ti[t * w + column], 0.05);
            assertEquals("line " + t, Math.sin(phase), tq[t * w + column], 0.05);
        }
    }

    /**
     * A Doppler polynomial whose reference time is 0 (CEOS, ICEYE, KOMPSAT-5) is referenced to the first range
     * sample: at the absolute range time it gave a centroid of tens of kHz.
     */
    @Test
    public void aZeroDopplerReferenceIsTheFirstRangeSample() throws Exception {
        final double prf = 1000, fdc = 400, f = fdc + 0.4 * prf;
        Product source = complexProduct(4, 128, prf, "i_VV", "q_VV");
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(source);
        AbstractMetadata.DopplerCentroidCoefficientList list = doppler(abs.getAttributeUTC(AbstractMetadata.first_line_time), fdc);
        list.slant_range_time = 0;
        list.coefficients = new double[]{fdc, 1e5}; // 1e5 Hz/s: 530 Hz more at the absolute range time
        AbstractMetadata.setDopplerCentroidCoefficients(abs, new AbstractMetadata.DopplerCentroidCoefficientList[]{list});
        tone(source, "i_VV", "q_VV", f, prf);
        assertTone(op(source, 1, 2).getTargetProduct(), "i_VV", "q_VV", f, prf, 0);
    }

    /** PolSAR matrix elements are base band: oversampled around zero, not the Doppler centroid. */
    @Test
    public void polsarPairsAreBaseBand() throws Exception {
        final double prf = 1000, f = -0.4 * prf;
        Product source = complexProduct(4, 128, prf, "T12_real", "T12_imag");
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(source);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.polsarData, 1);
        AbstractMetadata.setDopplerCentroidCoefficients(abs, new AbstractMetadata.DopplerCentroidCoefficientList[]{
                doppler(abs.getAttributeUTC(AbstractMetadata.first_line_time), 400)});
        tone(source, "T12_real", "T12_imag", f, prf);
        assertTone(op(source, 1, 2).getTargetProduct(), "T12_real", "T12_imag", f, prf, 1);
    }

    /** An int16 SLC sample with one part 0 is a sample: no-data is both parts at no-data. */
    @Test
    public void aComplexSampleWithOnePartZeroIsNotNoData() throws Exception {
        Product source = createProduct(8, 8);
        Band i = source.addBand("i_VV", ProductData.TYPE_INT16);
        i.setUnit(Unit.REAL);
        Band q = source.addBand("q_VV", ProductData.TYPE_INT16);
        q.setUnit(Unit.IMAGINARY);
        for (Band b : new Band[]{i, q}) {
            b.setNoDataValue(0);
            b.setNoDataValueUsed(true);
        }
        final short[] re = new short[64], im = new short[64];
        Arrays.fill(re, (short) 30);
        Arrays.fill(im, (short) 40);
        re[3 * 8 + 3] = 0;
        re[5 * 8 + 5] = 0;
        im[5 * 8 + 5] = 0;
        i.setData(ProductData.createInstance(re));
        q.setData(ProductData.createInstance(im));
        Product target = op(source, 2, 2).getTargetProduct();
        float[] ti = read(target.getBand("i_VV")), tq = read(target.getBand("q_VV"));
        assertEquals(40f, tq[6 * 16 + 6], 1e-3);
        assertEquals(0f, ti[6 * 16 + 6], 1e-3);
        assertEquals("both parts 0: no-data", 0f, tq[10 * 16 + 10], 0);
    }

    @Test
    public void pairsAreMatchedByName() throws Exception {
        Product source = complexProduct(8, 8, 1000, "i_HH", "q_HH");
        source.addBand("i_VV", ProductData.TYPE_FLOAT32).setUnit(Unit.REAL);
        source.addBand("q_VV", ProductData.TYPE_FLOAT32).setUnit(Unit.IMAGINARY);
        OversamplingOp op = op(source, 2, 1);
        op.setParameter("sourceBands", new String[]{"i_HH", "i_VV", "q_HH", "q_VV"});
        Product target = op.getTargetProduct();
        assertNotNull(target.getBand("Intensity_HH"));
        assertNotNull(target.getBand("Intensity_VV"));

        OversamplingOp mismatched = op(complexProduct(8, 8, 1000, "i_HH", "q_VV"), 2, 1);
        try {
            mismatched.getTargetProduct();
            fail();
        } catch (OperatorException expected) {
            // i_HH has no imaginary band
        }
    }

    /** An intensity band selected before its pair did not get a second band of that name. */
    @Test
    public void anIntensityBandSelectedFirstIsOversampled() throws Exception {
        Product source = complexProduct(8, 8, 1000, "i_VV", "q_VV");
        ReaderUtils.createVirtualIntensityBand(source, source.getBand("i_VV"), source.getBand("q_VV"), "_VV");
        OversamplingOp op = op(source, 2, 1);
        op.setParameter("sourceBands", new String[]{"Intensity_VV", "i_VV", "q_VV"});
        assertNotNull(op.getTargetProduct().getBand("Intensity_VV"));
    }

    @Test
    public void anUnknownBandIsAnError() {
        OversamplingOp op = op(createTestProduct(12, 6), 2, 2);
        try {
            op.setParameter("sourceBands", new String[]{"band2"});
            op.getTargetProduct();
            fail();
        } catch (OperatorException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("band2"));
        }
    }

    /** Spotlight is refused in azimuth; TOPS may be oversampled in range only. */
    @Test
    public void steeredModesAreRefusedInAzimuthOnly() throws Exception {
        Product spot = complexProduct(8, 8, 1000, "i_HH", "q_HH");
        AbstractMetadata.setAttribute(AbstractMetadata.getAbstractedMetadata(spot), AbstractMetadata.ACQUISITION_MODE, "Spotlight");
        try {
            op(spot, 1, 2).getTargetProduct();
            fail();
        } catch (OperatorException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("Spotlight"));
        }
        Product tops = complexProduct(8, 8, 1000, "i_IW1_VV", "q_IW1_VV");
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(tops);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.MISSION, "SENTINEL-1A");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.ACQUISITION_MODE, "IW");
        assertEquals(16, op(tops, 2, 1).getTargetProduct().getSceneRasterWidth());
    }

    /** With the near range on the right, the near range is that of the last target column. */
    @Test
    public void nearRangeOnTheRightMoves() throws Exception {
        Product source = createTestProduct(12, 6);
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(source);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.slant_range_to_first_pixel, 800000.0);
        source.addTiePointGrid(new TiePointGrid("incident_angle", 2, 2, 0, 0, 12, 6, new float[]{40, 30, 40, 30}));
        assertFalse(eu.esa.sar.commons.io.SARReader.isNearRangeOnLeftOf(source));
        Product target = op(source, 2, 1).getTargetProduct();
        final double near = AbstractMetadata.getAbstractedMetadata(target).getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel);
        // 24 columns: the last is at source column 11.5, half a column (2 m) past the last source column
        assertEquals(800000.0 + 0.5 * 2.0, near, 1e-6);
    }

    /** The PRF tile size is bounded: an unknown PRF made the whole image one tile. */
    @Test
    public void prfTilesAreBounded() throws Exception {
        Product source = createTestProduct(12, 6);
        AbstractMetadata.setAttribute(AbstractMetadata.getAbstractedMetadata(source),
                AbstractMetadata.pulse_repetition_frequency, 1700.0);
        OversamplingOp op = op(source, 2, 2);
        op.setParameter("usePRFTileSize", true);
        Dimension tile = op.getTargetProduct().getPreferredTileSize();
        assertTrue(tile.toString(), (long) tile.width * tile.height <= OversamplingOp.MAX_TILE_PIXELS);
    }

    /** A no-data sample stays no-data, and dB is oversampled as linear values; class bands take the nearest. */
    @Test
    public void noDataDbAndClasses() throws Exception {
        Product source = createProduct(8, 8);
        Band db = source.addBand("Sigma0_dB", ProductData.TYPE_FLOAT32);
        db.setUnit(Unit.INTENSITY_DB);
        db.setNoDataValue(-999);
        db.setNoDataValueUsed(true);
        final float[] data = new float[64];
        Arrays.fill(data, -10);
        data[3 * 8 + 3] = -999;
        db.setData(ProductData.createInstance(data));
        Band classes = source.addBand("class", ProductData.TYPE_UINT8);
        classes.setUnit(Unit.CLASS);
        final byte[] c = new byte[64];
        for (int k = 0; k < 64; k++) {
            c[k] = (byte) (k % 8 < 4 ? 1 : 7);
        }
        classes.setData(ProductData.createUnsignedInstance(c));

        Product target = op(source, 2, 2).getTargetProduct();
        float[] values = read(target.getBand("Sigma0_dB"));
        assertEquals(-999f, values[6 * 16 + 6], 0);
        assertEquals(-10f, values[12 * 16 + 12], 1e-3);
        float[] t = read(target.getBand("class"));
        for (float v : t) {
            assertTrue(v == 1 || v == 7);
        }
    }

    /** Metadata follows the exact ratio; the last line time and range sampling rate were not updated. */
    @Test
    public void metadataFollowsTheRatio() throws Exception {
        Product source = createTestProduct(12, 6);
        MetadataElement absSrc = AbstractMetadata.getAbstractedMetadata(source);
        AbstractMetadata.setAttribute(absSrc, AbstractMetadata.range_sampling_rate, 20.0);
        Product target = op(source, 1.5f, 2).getTargetProduct();
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(target);
        assertEquals(18, target.getSceneRasterWidth());
        assertEquals(2.0 / 1.5, abs.getAttributeDouble(AbstractMetadata.range_spacing), 1e-6);
        assertEquals(0.75, abs.getAttributeDouble(AbstractMetadata.azimuth_spacing), 1e-6);
        assertEquals(30.0, abs.getAttributeDouble(AbstractMetadata.range_sampling_rate), 1e-9);
        assertEquals(0.005, abs.getAttributeDouble(AbstractMetadata.line_time_interval), 1e-9);
        final double first = abs.getAttributeUTC(AbstractMetadata.first_line_time).getMJD();
        assertEquals(first + 11 * 0.005 / 86400, abs.getAttributeUTC(AbstractMetadata.last_line_time).getMJD(), 1e-11);
        // target pixel 2 x is source pixel x, so the geocoding agrees there
        GeoPos s = source.getSceneGeoCoding().getGeoPos(new PixelPos(6.5, 3.5), null);
        GeoPos t = target.getSceneGeoCoding().getGeoPos(new PixelPos(9.5, 6.5), null);
        assertEquals(s.lat, t.lat, 1e-4);
        assertEquals(s.lon, t.lon, 1e-4);
    }

    @Test
    public void ratiosAreExactFractions() {
        assertArrayEquals(new int[]{1, 2}, OversamplingOp.rational(2.0));
        assertArrayEquals(new int[]{2, 3}, OversamplingOp.rational(1.5));
        assertArrayEquals(new int[]{3, 4}, OversamplingOp.rational(4.0 / 3));
    }

    @Test
    public void badParametersAreErrors() {
        for (Object[] params : new Object[][]{
                {"widthRatio", Float.NaN},
                {"widthRatio", 0.5f},
                {"widthRatio", 100f},
                {"outputImageBy", UndersamplingOp.PIXEL_SPACING, "rangeSpacing", 5f}}) {
            OversamplingOp op = (OversamplingOp) spi.createOperator();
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

    @Test
    public void topsSlcIsRefused() {
        Product source = createProduct(8, 8);
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(source);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.MISSION, "SENTINEL-1A");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.ACQUISITION_MODE, "IW");
        source.addBand("i_IW1_VV", ProductData.TYPE_FLOAT32).setUnit(Unit.REAL);
        source.addBand("q_IW1_VV", ProductData.TYPE_FLOAT32).setUnit(Unit.IMAGINARY);
        try {
            op(source, 2, 2).getTargetProduct();
            fail();
        } catch (OperatorException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("TOPS"));
        }
    }

    private static Product createProduct(int w, int h) {
        Product product = TestUtils.createProduct("ASA_APG_1P", w, h);
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(product);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.range_spacing, 2.0);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.azimuth_spacing, 1.5);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.line_time_interval, 0.01);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.last_line_time, new ProductData.UTC(
                abs.getAttributeUTC(AbstractMetadata.first_line_time).getMJD() + (h - 1) * 0.01 / 86400));
        return product;
    }

    /**
     * Creates a 6-by-12 test product with values 1 to 72, row by row.
     */
    private static Product createTestProduct(int w, int h) {

        Product testProduct = createProduct(w, h);

        Band band1 = testProduct.addBand("band1", ProductData.TYPE_FLOAT32);
        band1.setUnit(Unit.AMPLITUDE);
        float[] values = new float[w * h];
        for (int i = 0; i < w * h; i++) {
            values[i] = i + 1.0f;
        }
        band1.setData(ProductData.createInstance(values));

        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(testProduct);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        return testProduct;
    }

    /** A real SLC: the source samples are kept at every second target sample. */
    @Test
    public void testIMS() throws Exception {
        assumeTrue(inputFile + " not found", inputFile.exists());
        try (final Product sourceProduct = TestUtils.readSourceProduct(inputFile)) {
            final Product targetProduct = op(sourceProduct, 2, 2).getTargetProduct();
            TestUtils.verifyProduct(targetProduct, true, true, true);

            final Band target = targetProduct.getBandAt(0);
            final Band source = sourceProduct.getBand(target.getName());
            final float[] t = new float[4 * 4];
            target.readPixels(100, 100, 4, 4, t, ProgressMonitor.NULL);
            final float[] s = new float[2 * 2];
            source.readPixels(50, 50, 2, 2, s, ProgressMonitor.NULL);
            assertEquals(s[0], t[0], 1e-2 * Math.max(1, Math.abs(s[0])));
            assertEquals(s[3], t[2 * 4 + 2], 1e-2 * Math.max(1, Math.abs(s[3])));
        }
    }
}
