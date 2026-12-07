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
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * Unit test for PolarimetricMatricesOp
 */
public class TestPolarimetricMatricesOp {

    static {
        TestUtils.initTestEnvironment();
    }

    private final static OperatorSpi spi = new PolarimetricMatricesOp.Spi();

    private static final Map<String, Product> PRODUCT_CACHE = new ConcurrentHashMap<>();

    private static Product loadCached(final Path file) throws Exception {
        final String key = file.toAbsolutePath().toString();
        Product p = PRODUCT_CACHE.get(key);
        if (p == null) {
            p = TestUtils.readSourceProduct(file);
            PRODUCT_CACHE.put(key, p);
        }
        return p;
    }

    @AfterClass
    public static void disposeProducts() {
        for (Product p : PRODUCT_CACHE.values()) {
            if (p != null) {
                p.dispose();
            }
        }
        PRODUCT_CACHE.clear();
    }

    @Test
    public void testSpiCreatesOperator() {
        final PolarimetricMatricesOp op = (PolarimetricMatricesOp) spi.createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = PolarimetricMatricesOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Polarimetric-Matrices", md.alias());
    }

    private final static String quadInputPath = TestData.inputSAR + "/QuadPol/QuadPol_subset_0_of_RS2-SLC-PDS_00058900.dim";
    private final static String inputQuadFullStack = TestData.inputSAR + "/QuadPolStack/RS2-Quad_Pol_Stack.dim";

    private final static String expectedPathC3 = TestUtils.TESTDATA_ROOT + "/expected/QuadPol/QuadPol_subset_0_of_RS2-SLC-PDS_00058900_C3.dim";
    private final static String expectedPathT3 = TestUtils.TESTDATA_ROOT + "/expected/QuadPol/QuadPol_subset_0_of_RS2-SLC-PDS_00058900_T3.dim";

    @Before
    public void setUp() {
        // If any of the file does not exist: the test will be ignored
        assumeTrue(quadInputPath + "not found", Files.exists(Path.of(quadInputPath)));
        assumeTrue(inputQuadFullStack + "not found", Files.exists(Path.of(inputQuadFullStack)));

        assumeTrue(expectedPathC3 + " not found", Files.exists(Path.of(expectedPathC3)));
        assumeTrue(expectedPathT3 + " not found", Files.exists(Path.of(expectedPathT3)));
    }

    private Product runMatrix(final PolarimetricMatricesOp op,
                              final String decompositionName, final String path) throws Exception {
        final Path inputFile = Path.of(path);
        final Product sourceProduct = loadCached(inputFile);

        assertNotNull(op);
        op.setSourceProduct(sourceProduct);
        op.SetMatrixType(decompositionName);

        // get targetProduct: execute initialize()
        final Product targetProduct = op.getTargetProduct();
        TestUtils.verifyProduct(targetProduct, false, false);
        return targetProduct;
    }

    /**
     * Compute covariance matrix C3 from a Radarsat-2 product and compares it to processed product known to be correct
     *
     * @throws Exception general exception
     */
    @Test
    public void testComputeC3() throws Exception {

        final PolarimetricMatricesOp op = (PolarimetricMatricesOp) spi.createOperator();
        final Product targetProduct = runMatrix(op, PolarimetricMatricesOp.C3, quadInputPath);
        if (targetProduct != null)
            TestUtils.compareProducts(targetProduct, expectedPathC3, null);
    }

    /**
     * Compute coherency matrix T3 from a Radarsat-2 product and compares it to processed product known to be correct
     *
     * @throws Exception general exception
     */
    @Test
    public void testComputeT3() throws Exception {

        final PolarimetricMatricesOp op = (PolarimetricMatricesOp) spi.createOperator();
        final Product targetProduct = runMatrix(op, PolarimetricMatricesOp.T3, quadInputPath);
        if (targetProduct != null)
            TestUtils.compareProducts(targetProduct, expectedPathT3, null);
    }

    /**
     * Compute covariance matrix C4 from a Radarsat-2 product and compares it to processed product known to be correct
     *
     * @throws Exception general exception
     */
    @Test
    public void testComputeC4() throws Exception {

        final PolarimetricMatricesOp op = (PolarimetricMatricesOp) spi.createOperator();
        final Product targetProduct = runMatrix(op, PolarimetricMatricesOp.C4, quadInputPath);
    }

    /**
     * Compute coherency matrix T4 from a Radarsat-2 product and compares it to processed product known to be correct
     *
     * @throws Exception general exception
     */
    @Test
    public void testComputeT4() throws Exception {

        final PolarimetricMatricesOp op = (PolarimetricMatricesOp) spi.createOperator();
        final Product targetProduct = runMatrix(op, PolarimetricMatricesOp.T4, quadInputPath);
    }

    /**
     * Compute coherency matrix T3 from a stack of Quad Pol Radarsat-2 products
     *
     * @throws Exception general exception
     */
    @Test
    public void testQuadPolStack() throws Exception {

        runMatrix((PolarimetricMatricesOp) spi.createOperator(), PolarimetricMatricesOp.T3, inputQuadFullStack);
        runMatrix((PolarimetricMatricesOp) spi.createOperator(), PolarimetricMatricesOp.C3, inputQuadFullStack);
        runMatrix((PolarimetricMatricesOp) spi.createOperator(), PolarimetricMatricesOp.T4, inputQuadFullStack);
        runMatrix((PolarimetricMatricesOp) spi.createOperator(), PolarimetricMatricesOp.C4, inputQuadFullStack);
    }
}
