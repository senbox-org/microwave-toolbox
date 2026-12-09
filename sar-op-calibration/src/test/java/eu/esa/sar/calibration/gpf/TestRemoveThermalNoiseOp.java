/*
 * Copyright (C) 2014 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.calibration.gpf;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.test.ProcessorTest;
import eu.esa.sar.commons.test.SARTests;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO;
import org.esa.snap.engine_utilities.gpf.TestProcessor;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Unit test for Sentinel1RemoveThermalNoise Operator.
 */
public class TestRemoveThermalNoiseOp extends ProcessorTest {

    private final static Path inputFile1 = TestData.inputS1_GRD;
    private final static Path inputFile2 = TestData.inputS1_StripmapSLC;

    @Before
    public void setUp() {
        // If any of the file does not exist: the test will be ignored
        assumeTrue(inputFile1 + "not found", Files.exists(inputFile1));
        assumeTrue(inputFile2 + "not found", Files.exists(inputFile2));
    }

    private final static OperatorSpi spi = new Sentinel1RemoveThermalNoiseOp.Spi();

    @Test
    public void testSpiCreatesOperator() {
        final Sentinel1RemoveThermalNoiseOp op = (Sentinel1RemoveThermalNoiseOp) spi.createOperator();
        assertNotNull(op);
    }

    private String[] productTypeExemptions = {"OCN"};
    private String[] exceptionExemptions = {"not supported", "numbands is zero",
            "not a valid mission for Sentinel1 product",
            "WV is not a valid acquisition mode from: IW,EW,SM"};

    @Test
    public void testProcessingS1_GRD() throws Exception {
        try (final Product sourceProduct = TestUtils.readSourceProduct(inputFile1)) {
            try (final Product targetProduct = process(sourceProduct)) {

                final Band band = targetProduct.getBand("Intensity_VV");
                assertNotNull(band);

                final float[] floatValues = new float[8];
                band.readPixels(0, 0, 4, 2, floatValues, ProgressMonitor.NULL);

                assertEquals(1024.0, floatValues[0], 0.0001);
                assertEquals(1024.0, floatValues[1], 0.0001);
                assertEquals(1444.0, floatValues[2], 0.0001);
            }
        }
    }

    @Test
    public void testProcessingS1_StripmapSLC() throws Exception {
        try (final Product sourceProduct = TestUtils.readSourceProduct(inputFile2)) {
            try (final Product targetProduct = process(sourceProduct)) {

                final Band band = targetProduct.getBand("Intensity_VV");
                assertNotNull(band);

                final float[] floatValues = new float[8];
                band.readPixels(0, 0, 4, 2, floatValues, ProgressMonitor.NULL);

                assertEquals(629.0, floatValues[0], 0.0001);
                assertEquals(2362.0, floatValues[1], 0.0001);
                assertEquals(6065.0, floatValues[2], 0.0001);
            }
        }
    }

    @Test
    @STTM("SNAP-3862")
    public void testProcessingS1_TOPS_SL2() throws Exception {
        int w = 10;
        int h = 148;
        try (final Product sourceProduct = createTOPSSLCProduct(w, h)) {
            try (final Product targetProduct = process(sourceProduct)) {
                final Band band = targetProduct.getBand("Intensity_IW1_VH");
                assertNotNull(band);

                final float[] floatValues = new float[8];
                band.readPixels(0, 0, 4, 2, floatValues, ProgressMonitor.NULL);

                assertEquals(0.0f, floatValues[0], 0.0001);
                assertEquals(1.4611448f, floatValues[1], 0.0001);
                assertEquals(7.4621906f, floatValues[2], 0.0001);
            }
        }
    }

    private Product createTOPSSLCProduct(final int w, final int h) throws IOException {
        Product srcProduct = TestUtils.createProduct("SLC", w, h);
        TestUtils.createBand(srcProduct, "i_IW1_VH", ProductData.TYPE_INT16, Unit.REAL, w, h, true);
        TestUtils.createBand(srcProduct, "q_IW1_VH", ProductData.TYPE_INT16, Unit.IMAGINARY, w, h, true);

        AbstractMetadataIO.Load(srcProduct, srcProduct.getMetadataRoot(), Path.of("src/test/resources/metadata.xml"));

        return srcProduct;
    }

    /**
     * Processes a product and compares it to processed product known to be correct
     *
     * @param sourceProduct the path to the input product
     * @throws Exception general exception
     */
    private static Product process(final Product sourceProduct) throws Exception {

        final Sentinel1RemoveThermalNoiseOp op = (Sentinel1RemoveThermalNoiseOp) spi.createOperator();
        assertNotNull(op);
        op.setSourceProduct(sourceProduct);

        // get targetProduct: execute initialize()
        final Product targetProduct = op.getTargetProduct();
        TestUtils.verifyProduct(targetProduct, true, true, true);
        return targetProduct;
    }

    /**
     * Test that with clipNegativeValues=true (default), negative values are clipped.
     */
    @Test
    @STTM("SNAP-4160")
    public void testClippingReplacesNegativeValues() throws Exception {
        int w = 10;
        int h = 148;
        try (final Product sourceProduct = createTOPSSLCProduct(w, h)) {
            final Sentinel1RemoveThermalNoiseOp op = (Sentinel1RemoveThermalNoiseOp) spi.createOperator();
            assertNotNull(op);
            op.setSourceProduct(sourceProduct);
            op.setParameter("clipNegativeValues", true);

            final Product targetProduct = op.getTargetProduct();
            TestUtils.verifyProduct(targetProduct, true, true, true);

            final Band band = targetProduct.getBand("Intensity_IW1_VH");
            assertNotNull(band);

            final float[] floatValues = new float[8];
            band.readPixels(0, 0, 4, 2, floatValues, ProgressMonitor.NULL);

            // With clipping enabled, all values should be >= 0
            for (int i = 0; i < floatValues.length; i++) {
                assertTrue("Expected non-negative value at index " + i + ", got " + floatValues[i],
                        floatValues[i] >= 0.0f);
            }
        }
    }

    /**
     * Test that default behavior (clipNegativeValues=true) matches the original test expectations.
     */
    @Test
    @STTM("SNAP-4160")
    public void testDefaultClippingMatchesOriginal() throws Exception {
        int w = 10;
        int h = 148;
        try (final Product sourceProduct = createTOPSSLCProduct(w, h)) {
            try (final Product targetProduct = process(sourceProduct)) {
                final Band band = targetProduct.getBand("Intensity_IW1_VH");
                assertNotNull(band);

                final float[] floatValues = new float[8];
                band.readPixels(0, 0, 4, 2, floatValues, ProgressMonitor.NULL);

                // These are the same expected values as testProcessingS1_TOPS_SL2,
                // confirming the default clipNegativeValues=true produces backward-compatible results.
                assertEquals(0.0f, floatValues[0], 0.0001);
                assertEquals(1.4611448f, floatValues[1], 0.0001);
                assertEquals(7.4621906f, floatValues[2], 0.0001);
            }
        }
    }

    @Test
    public void testProcessAllSentinel1() throws Exception {
        TestProcessor testProcessor = SARTests.createTestProcessor();
        testProcessor.testProcessAllInPath(spi, SARTests.rootPathsSentinel1, "SENTINEL-1", productTypeExemptions, exceptionExemptions);
    }
}
