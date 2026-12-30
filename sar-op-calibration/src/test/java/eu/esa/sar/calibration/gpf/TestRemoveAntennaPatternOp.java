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

import eu.esa.sar.commons.test.ProcessorTest;
import eu.esa.sar.commons.test.SARTests;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.engine_utilities.gpf.TestProcessor;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Before;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * Unit test for RemoveAntennaPattern Operator.
 */
public class TestRemoveAntennaPatternOp extends ProcessorTest {

    private final static File inputFile1 = TestData.inputASAR_WSM;
    private final static File inputFile2 = TestData.inputERS_IMP;
    private final static File inputFile3 = TestData.inputERS_IMS;

    @Before
    public void setUp() {
        // If any of the file does not exist: the test will be ignored
        assumeTrue(inputFile1 + "not found", inputFile1.exists());
        assumeTrue(inputFile2 + "not found", inputFile2.exists());
        assumeTrue(inputFile3 + "not found", inputFile3.exists());
    }

    private final static OperatorSpi spi = new RemoveAntennaPatternOp.Spi();

    @Test
    public void testSpiCreatesOperator() {
        final RemoveAntennaPatternOp op = (RemoveAntennaPatternOp) spi.createOperator();
        assertNotNull(op);
    }

    private String[] productTypeExemptions = {"_BP", "XCA", "WVW", "WVI", "WVS", "WSS", "DOR", "GeoTIFF", "SCS_U"};
    // the refusals of products the operator cannot correct (slant range, calibrated, pattern removed or not applied)
    private String[] exceptionExemptions = {"not supported",
            "is not a valid ASAR product type for the operator",
            "calibration has already been applied",
            "Cannot apply calibration to coregistered product",
            "The product is calibrated",
            "has been removed from the product already",
            "The antenna pattern was not applied",
            "Cannot apply the operator to multilooked product"};

    @Test
    public void testProcessingASAR_WSM() throws Exception {
        processFile(inputFile1);
    }

    @Test
    public void testProcessingERS_IMP() throws Exception {
        processFile(inputFile2);
    }

    @Test
    public void testProcessingERS_IMS() throws Exception {
        processFile(inputFile3);
    }

    /**
     * Processes a product and compares it to processed product known to be correct
     *
     * @param inputFile    the path to the input product
     * @throws Exception general exception
     */
    private void processFile(final File inputFile) throws Exception {

        try(final Product sourceProduct = TestUtils.readSourceProduct(inputFile)) {

            final RemoveAntennaPatternOp op = (RemoveAntennaPatternOp) spi.createOperator();
            assertNotNull(op);
            op.setSourceProduct(sourceProduct);

            // get targetProduct: execute initialize()
            final Product targetProduct = op.getTargetProduct();
            TestUtils.verifyProduct(targetProduct, true, true, true);
        }
    }

    @Test
    public void testProcessAllASAR() throws Exception {
        TestProcessor testProcessor = SARTests.createTestProcessor();
        testProcessor.testProcessAllInPath(spi, SARTests.rootPathsASAR, "ENVISAT", productTypeExemptions, exceptionExemptions);
    }

    //@Test
    public void testProcessAllERS() throws Exception {
        TestProcessor testProcessor = SARTests.createTestProcessor();
        testProcessor.testProcessAllInPath(spi, SARTests.rootPathsERS, "ERS CEOS", productTypeExemptions, exceptionExemptions);
    }
}
