/*
 * Copyright (C) 2023 SkyWatch Space Applications Inc. https://www.skywatch.com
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
import org.esa.snap.core.datamodel.FlagCoding;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import java.awt.Color;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit test for SetNoDataValueOp Operator.
 */
public class TestSetNoDataValueOp {

    private final static OperatorSpi spi = new SetNoDataValueOp.Spi();

    @Test
    public void testSpiCreatesOperator() {
        final SetNoDataValueOp op = (SetNoDataValueOp) spi.createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = SetNoDataValueOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("SetNoDataValue", md.alias());
    }

    @Test
    public void testSetNoData() throws Exception {

        final Product sourceProduct = TestUtils.createProduct("type", 10, 10);
        TestUtils.createBand(sourceProduct, "band", 10, 10);

        final SetNoDataValueOp op = (SetNoDataValueOp) spi.createOperator();
        assertNotNull(op);
        op.setSourceProduct(sourceProduct);
        op.setParameter("noDataValue", 5.0);

        // get targetProduct: execute initialize()
        final Product targetProduct = op.getTargetProduct();
        TestUtils.verifyProduct(targetProduct, true, true, true);

        final Band band = targetProduct.getBandAt(0);
        assertNotNull(band);
        assertEquals(5.0, band.getNoDataValue(), 0.0f);

        // readPixels gets computeTiles to be executed
        final float[] floatValues = new float[4];
        band.readPixels(0, 0, 2, 2, floatValues, ProgressMonitor.NULL);

        // compare with expected outputs:
        final float[] expected = new float[] { 1.0f, 2.0f, 11.0f, 12.0f };
        assertArrayEquals(Arrays.toString(floatValues), expected, floatValues, 0.0001f);
    }

    private static Product run(Product source, Object... params) {
        final SetNoDataValueOp op = (SetNoDataValueOp) spi.createOperator();
        op.setSourceProduct(source);
        for (int i = 0; i < params.length; i += 2) {
            op.setParameter((String) params[i], params[i + 1]);
        }
        return op.getTargetProduct();
    }

    private static Product withFlagsAndMask() {
        final Product source = new Product("p", "type", 10, 10);
        source.addBand("Amplitude_VV", ProductData.TYPE_FLOAT32);
        final FlagCoding coding = new FlagCoding("flags");
        coding.addFlag("land", 1, "land");
        source.getFlagCodingGroup().add(coding);
        source.addBand("flags", ProductData.TYPE_UINT8).setSampleCoding(coding);
        source.addMask("low", "Amplitude_VV < 1", "low", Color.RED, 0.5);
        return source;
    }

    /** copyProductNodes copies the flag bands: copying every band after it failed with "already contains a band". */
    @Test
    public void aProductWithFlagBandsKeepsItsFlagsAndMasks() {
        final Product target = run(withFlagsAndMask(), "noDataValue", -1.0);
        assertEquals(-1.0, target.getBand("Amplitude_VV").getNoDataValue(), 0);
        assertTrue(target.getBand("Amplitude_VV").isNoDataValueUsed());
        assertFalse("a flag value is not missing data", target.getBand("flags").isNoDataValueUsed());
        assertTrue(target.getMaskGroup().contains("low"));
    }

    @Test
    public void onlyTheNamedBandsAreSet() {
        final Product source = withFlagsAndMask();
        source.addBand("Sigma0_VV", ProductData.TYPE_FLOAT32);
        final Product target = run(source, "sourceBands", new String[]{"Sigma0_VV"}, "noDataValue", 7.0);
        assertEquals(7.0, target.getBand("Sigma0_VV").getNoDataValue(), 0);
        assertFalse(target.getBand("Amplitude_VV").isNoDataValueUsed());
    }

    /** NaN used to become 0 on an integer band, -9999 to wrap in an unsigned one. */
    @Test
    public void aValueAnIntegerBandCannotHoldIsRefused() {
        final Product source = new Product("p", "type", 10, 10);
        source.addBand("i_VV", ProductData.TYPE_INT16);
        for (double value : new double[]{Double.NaN, 0.5, 40000}) {
            try {
                run(source, "noDataValue", value);
                fail("no-data value " + value + " must not be stored in an int16 band");
            } catch (OperatorException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("i_VV"));
            }
        }
        assertEquals(-9999.0, run(source, "noDataValue", -9999.0).getBand("i_VV").getNoDataValue(), 0);
    }

    /** Unsigned bands cannot hold a negative value; a scaled band takes the raw value as it is. */
    @Test
    public void unsignedAndScaledBands() {
        for (int type : new int[]{ProductData.TYPE_UINT8, ProductData.TYPE_UINT16, ProductData.TYPE_UINT32}) {
            final Product source = new Product("p", "type", 10, 10);
            source.addBand("u", type);
            try {
                run(source, "noDataValue", -1.0);
                fail(ProductData.getTypeString(type));
            } catch (OperatorException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("u"));
            }
        }
        final Product source = new Product("p", "type", 10, 10);
        final Band scaled = source.addBand("s", ProductData.TYPE_UINT16);
        scaled.setScalingFactor(0.01);
        final Band target = run(source, "noDataValue", 65535.0).getBand("s");
        assertEquals(65535.0, target.getNoDataValue(), 0);
        assertEquals(655.35, target.getGeophysicalNoDataValue(), 1e-9);
    }

    @Test
    public void notUsedLeavesTheValueAlone() {
        final Product source = new Product("p", "type", 10, 10);
        final Band band = source.addBand("b", ProductData.TYPE_FLOAT32);
        band.setNoDataValue(3.0);
        band.setNoDataValueUsed(true);
        final Product target = run(source, "noDataValueUsed", false);
        assertFalse(target.getBand("b").isNoDataValueUsed());
        assertEquals(3.0, target.getBand("b").getNoDataValue(), 0);
    }
}
