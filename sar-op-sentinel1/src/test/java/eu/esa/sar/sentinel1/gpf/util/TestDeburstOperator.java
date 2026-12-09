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
package eu.esa.sar.sentinel1.gpf.util;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.test.LongTestRunner;
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.test.ProcessorTest;
import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.sentinel1.gpf.TOPSARDeburstOp;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.gpf.InputProductValidator;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * Unit test for TOPSARDeburst Operator.
 */
@RunWith(LongTestRunner.class)
public class TestDeburstOperator extends ProcessorTest {

    private final Path inputFile = Path.of(TestData.inputSAR, "S1/SLC/Etna-DLR/S1A_IW_SLC__1SDV_20140809T165546_20140809T165613_001866_001C20_088B.zip");

    /**
     * Processes a product and compares it to processed product known to be correct
     *
     * @throws Exception general exception
     */
    @Test
    public void testProcessing() throws Exception {
        Assume.assumeTrue("Input file does not exist - Skipping test", Files.exists(inputFile));
        try(final Product sourceProduct = TestUtils.readSourceProduct(inputFile)) {

            final TOPSARDeburstOp op = new TOPSARDeburstOp();
            assertNotNull(op);
            op.setSourceProduct(sourceProduct);

            // get targetProduct: execute initialize()
            final Product targetProduct = op.getTargetProduct();
            TestUtils.verifyProduct(targetProduct, false, false);

            final Band targetBand = targetProduct.getBandAt(0);
            assertNotNull(targetBand);

            final int bandWidth = 5000;//targetBand.getRasterWidth();
            final int bandHeight = 5000;//targetBand.getRasterHeight();

            // readPixels: execute computeTiles()
            final float[] floatValues = new float[bandWidth * bandHeight];
            targetBand.readPixels(0, 0, bandWidth, bandHeight, floatValues, ProgressMonitor.NULL);
        }
    }

    @Test
    @STTM("SNAP-3876")
    public void testProcessing2() throws Exception {
        Assume.assumeTrue("Input file does not exist - Skipping test", Files.exists(inputFile));
        final String exemption = "The selected source bands do not match the source bands in the metadata.";
        try(final Product sourceProduct = TestUtils.readSourceProduct(inputFile)) {
            sourceProduct.removeBand(sourceProduct.getBand("Intensity_IW1_VV"));

            final InputProductValidator validator = new InputProductValidator(sourceProduct);
            validator.checkIfSourceBandsMatch();
        } catch (Exception e) {
            if (e.getMessage() != null) {
                assertEquals(exemption, e.getMessage());
            }
        }
    }

    @Test
    @STTM("SNAP-4029")
    public void testTargetProductDim() throws Exception {
        Assume.assumeTrue("Input file does not exist - Skipping test", Files.exists(inputFile));
        try(final Product sourceProduct = TestUtils.readSourceProduct(inputFile)) {

            final TOPSARDeburstOp op = new TOPSARDeburstOp();
            assertNotNull(op);
            op.setSourceProduct(sourceProduct);

            // get targetProduct: execute initialize()
            final Product targetProduct = op.getTargetProduct();
            TestUtils.verifyProduct(targetProduct, false, false);

            final int expWidth = 68069; // expected target product width
            final int expHeight = 13332; // expected target product height

            assertEquals(expWidth, targetProduct.getSceneRasterWidth());
            assertEquals(expHeight, targetProduct.getSceneRasterHeight());
        }
    }
}
