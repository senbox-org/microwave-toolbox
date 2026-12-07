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
package org.csa.rstb.polarimetric.gpf;

import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * Unit test for OrientationAngleOp.
 */
public class TestOrientationAngleOp {


    static {
        TestUtils.initTestEnvironment();
    }

    private final static OperatorSpi spi = new OrientationAngleCorrectionOp.Spi();

    @Test
    public void testSpiCreatesOperator() {
        final OrientationAngleCorrectionOp op = (OrientationAngleCorrectionOp) spi.createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = OrientationAngleCorrectionOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Orientation-Angle-Correction", md.alias());
    }

    private final static String inputPathQuad = TestData.inputSAR + "/QuadPol/QuadPol_subset_0_of_RS2-SLC-PDS_00058900.dim";
    private final static String inputQuadFullStack = TestData.inputSAR + "/QuadPolStack/RS2-Quad_Pol_Stack.dim";
    private final static String inputC3Stack = TestData.inputSAR + "/QuadPolStack/RS2-C3-Stack.dim";
    private final static String inputT3Stack = TestData.inputSAR + "/QuadPolStack/RS2-T3-Stack.dim";


    @Before
    public void setUp() {
        // If any of the file does not exist: the test will be ignored
        assumeTrue(inputPathQuad + "not found", Files.exists(Path.of(inputPathQuad)));
        assumeTrue(inputQuadFullStack + "not found", Files.exists(Path.of(inputQuadFullStack)));
        assumeTrue(inputC3Stack + " not found", Files.exists(Path.of(inputC3Stack)));
        assumeTrue(inputT3Stack + " not found", Files.exists(Path.of(inputT3Stack)));
    }


    private Product runOrientation(final OrientationAngleCorrectionOp op, final String path) throws Exception {
        final Path inputFile = Path.of(path);
        final Product sourceProduct = TestUtils.readSourceProduct(inputFile);

        assertNotNull(op);
        op.setSourceProduct(sourceProduct);

        // get targetProduct: execute initialize()
        final Product targetProduct = op.getTargetProduct();
        TestUtils.verifyProduct(targetProduct, false, false);
        return targetProduct;
    }

    @Test
    public void testOrientationAngle() throws Exception {

        runOrientation((OrientationAngleCorrectionOp) spi.createOperator(), inputPathQuad);
        runOrientation((OrientationAngleCorrectionOp) spi.createOperator(), inputQuadFullStack);
        runOrientation((OrientationAngleCorrectionOp) spi.createOperator(), inputC3Stack);
        runOrientation((OrientationAngleCorrectionOp) spi.createOperator(), inputT3Stack);
    }
}
