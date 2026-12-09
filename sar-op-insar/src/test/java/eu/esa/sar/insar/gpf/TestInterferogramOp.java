/*
 * Copyright (C) 20123 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.insar.gpf;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * Unit test for Calibration Operator.
 */
public class TestInterferogramOp {

    private final static Path inputFile1 = TestData.inputStackS1;

    @Before
    public void setUp() {
        // If the file does not exist: the test will be ignored
        assumeTrue(inputFile1 + " not found", Files.exists(inputFile1));
    }

    static {
        TestUtils.initTestEnvironment();
    }

    private final static OperatorSpi spi = new InterferogramOp.Spi();

    private final static Map<String, Product> productCache = new HashMap<>();

    private static synchronized Product loadCached(final Path file) throws IOException {
        final String key = file.toAbsolutePath().toString();
        Product product = productCache.get(key);
        if (product == null) {
            product = TestUtils.readSourceProduct(file);
            productCache.put(key, product);
        }
        return product;
    }

    @AfterClass
    public static void tearDownClass() {
        for (Product p : productCache.values()) {
            if (p != null) {
                p.dispose();
            }
        }
        productCache.clear();
    }

    @Test
    public void testSpiCreatesOperator() {
        final InterferogramOp op = (InterferogramOp) spi.createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = InterferogramOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Interferogram", md.alias());
    }

    @Test
    @STTM("SNAP-3687")
    public void testProcessingInterferogram() throws Exception {
        final Product sourceProduct = loadCached(inputFile1);

        final InterferogramOp op = (InterferogramOp) spi.createOperator();
        assertNotNull(op);
        op.setSourceProduct(sourceProduct);

        // get targetProduct: execute initialize()
        final Product targetProduct = op.getTargetProduct();
        final float[] expected = new float[] { -0.56316f,-3.09884f,-2.96232f };
        TestUtils.comparePixels(targetProduct, "Phase_ifg_IW1_VH_25Feb2018_09Mar2018", expected);
    }

    @Test
    @STTM("SNAP-3723")
    public void testProcessingInterferogramFlatEarthPhase() throws Exception {
        final Product sourceProduct = loadCached(inputFile1);

        final InterferogramOp op = (InterferogramOp) spi.createOperator();
        assertNotNull(op);
        op.setSourceProduct(sourceProduct);
        op.setParameter("outputFlatEarthPhase", true);

        // get targetProduct: execute initialize()
        final Product targetProduct = op.getTargetProduct();
        assumeTrue(targetProduct.containsBand("fep_IW1_VH_25Feb2018_09Mar2018"));
    }

    @Test
    @STTM("SNAP-3780")
    public void testComputeETADPhaseWithHeightCompensation() {

        final InterferogramOp op = (InterferogramOp) spi.createOperator();
        assertNotNull(op);

        final int burstIndex0 = op.getBurstIndex(754, 1509);
        final int burstIndex1 = op.getBurstIndex(2263, 1509);
        final int burstIndex2 = op.getBurstIndex(3772, 1509);
        final int burstIndex3 = op.getBurstIndex(5281, 1509);
        final int burstIndex4 = op.getBurstIndex(6790, 1509);
        final int burstIndex5 = op.getBurstIndex(8299, 1509);
        final int burstIndex6 = op.getBurstIndex(9808, 1509);
        final int burstIndex7 = op.getBurstIndex(11317, 1509);
        final int burstIndex8 = op.getBurstIndex(12826, 1509);

        Assert.assertEquals(0, burstIndex0, 0);
        Assert.assertEquals(1, burstIndex1, 0);
        Assert.assertEquals(2, burstIndex2, 0);
        Assert.assertEquals(3, burstIndex3, 0);
        Assert.assertEquals(4, burstIndex4, 0);
        Assert.assertEquals(5, burstIndex5, 0);
        Assert.assertEquals(6, burstIndex6, 0);
        Assert.assertEquals(7, burstIndex7, 0);
        Assert.assertEquals(8, burstIndex8, 0);
    }

    @Test
    @STTM("SNAP-3919")
    public void testGetETADBurst() throws Exception {
        final Product sourceProduct = createStackProduct();
        InterferogramOp op = new InterferogramOp();
        op.setSourceProduct(sourceProduct);
        InterferogramOp.Burst burst = InterferogramOp.getETADBurst(6.534198937788434E8, "IW2", sourceProduct);
        Assert.assertEquals(18, burst.bIndex, 0);
    }

    private Product createStackProduct() throws IOException {
        int size = 10;
        Product srcProduct = TestUtils.createProduct("stackProduct", size, size);
        TestUtils.createBand(srcProduct, "i_IW2_VV_ref_14Sep2020", size, size);
        TestUtils.createBand(srcProduct, "q_IW2_VV_ref_14Sep2020", size, size);
        TestUtils.createBand(srcProduct, "i_IW2_VV_sec1_27Aug2020", size, size);
        TestUtils.createBand(srcProduct, "q_IW2_VV_sec1_27Aug2020", size, size);

        MetadataElement elem = new MetadataElement("ETAD_Product_Metadata");
        srcProduct.getMetadataRoot().addElement(elem);
        AbstractMetadataIO.Load(srcProduct, elem, Path.of("src/test/resources/ETAD_Stack_metadata.xml"),
                "ETAD_Product_Metadata");

        return srcProduct;
    }
}
