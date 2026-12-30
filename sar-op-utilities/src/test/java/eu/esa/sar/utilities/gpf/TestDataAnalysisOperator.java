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
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit test for SingleTileOperator.
 */
public class TestDataAnalysisOperator {

    private final static OperatorSpi spi = new DataAnalysisOp.Spi();

    @Test
    public void testSpiCreatesOperator() {
        final DataAnalysisOp op = (DataAnalysisOp) spi.createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = DataAnalysisOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Data-Analysis", md.alias());
    }

    private static DataAnalysisOp run(Product sourceProduct) {
        DataAnalysisOp op = (DataAnalysisOp) spi.createOperator();
        op.setSourceProduct(sourceProduct);
        op.setParameter("writeToFile", false);
        assertNotNull(op.getTargetProduct());
        op.execute(ProgressMonitor.NULL);
        return op;
    }

    /** Values 1..16, no unit: treated as intensity. CV is std / mean (it was of the squares). */
    @Test
    public void testSampleOperator() throws Exception {
        DataAnalysisOp op = run(createTestProduct(4, 4, null));

        assertEquals(1, op.getNumOfBands());
        assertEquals(16, op.getNumOfValidPixels(0));
        assertEquals(1.0, op.getMin(0), 0);
        assertEquals(16.0, op.getMax(0), 0);
        assertEquals(8.5, op.getMean(0), 1e-12);
        assertEquals(4.6097722286464435, op.getStd(0), 1e-12);
        assertEquals(4.6097722286464435 / 8.5, op.getVarCoef(0), 1e-12);
        assertEquals(8.5 * 8.5 / 21.25, op.getENL(0), 1e-12);
    }

    /** For amplitude the looks are of the intensity, the squares: the formula the operator had for every band. */
    @Test
    public void amplitudeLooksAreOfTheSquares() throws Exception {
        DataAnalysisOp op = run(createTestProduct(4, 4, Unit.AMPLITUDE));
        assertEquals(1.3453237410071943, op.getENL(0), 1e-12);
        assertEquals(8.5, op.getMean(0), 1e-12);
    }

    /** Many tiles, negative values (max started at 0), no-data and NaN excluded, statistics in the metadata. */
    @Test
    public void manyTilesNegativeValuesAndNoData() throws Exception {
        final int w = 300, h = 200;
        Product product = new Product("p", "t", w, h);
        product.setPreferredTileSize(64, 64);
        Band band = product.addBand("Sigma0_VV_db", ProductData.TYPE_FLOAT32);
        band.setUnit(Unit.INTENSITY_DB);
        band.setNoDataValue(-999);
        band.setNoDataValueUsed(true);
        float[] values = new float[w * h];
        double sum = 0;
        long n = 0;
        for (int i = 0; i < values.length; i++) {
            values[i] = i % 97 == 0 ? -999f : i % 89 == 0 ? Float.NaN : -30f + (i % 23);
            if (values[i] != -999f && !Float.isNaN(values[i])) {
                sum += values[i];
                n++;
            }
        }
        band.setData(ProductData.createInstance(values));

        DataAnalysisOp op = run(product);

        assertEquals(n, op.getNumOfValidPixels(0));
        assertEquals(-30.0, op.getMin(0), 0);
        assertEquals(-8.0, op.getMax(0), 0);
        assertEquals(sum / n, op.getMean(0), 1e-9);
        assertTrue("looks are not defined in dB", Double.isNaN(op.getENL(0)));
        MetadataElement stats = op.getTargetProduct().getMetadataRoot().getElement("Statistics");
        assertEquals(sum / n, stats.getElement("Sigma0_VV_db").getAttributeDouble("mean"), 1e-9);
    }

    /** The merge of moments keeps the variance of a large constant offset: the sums of x^2 lost it. */
    @Test
    public void varianceSurvivesALargeOffset() {
        DataAnalysisOp.Stats total = new DataAnalysisOp.Stats(Unit.UnitType.INTENSITY, false);
        for (int part = 0; part < 10; part++) {
            DataAnalysisOp.Stats s = new DataAnalysisOp.Stats(Unit.UnitType.INTENSITY, false);
            for (int i = 0; i < 1000; i++) {
                s.add(1e9 + (i % 2 == 0 ? -1 : 1));
            }
            total.merge(s);
        }
        assertEquals(1.0, total.std(), 1e-6);
    }

    /** A band in metres has no looks; infinities are left out; the getters compute when not executed. */
    @Test
    public void unitsWithoutLooksInfinitiesAndLazyGetters() {
        Product product = createTestProduct(4, 4, "m");
        Band f = product.addBand("f", ProductData.TYPE_FLOAT32);
        f.setData(ProductData.createInstance(new float[]{1, 2, Float.POSITIVE_INFINITY, 3, 1, 2, 3, 1, 2, 3, 1, 2, 3, 1, 2, 3}));
        DataAnalysisOp op = (DataAnalysisOp) spi.createOperator();
        op.setSourceProduct(product);
        op.setParameter("writeToFile", false);
        op.getTargetProduct();
        assertTrue(Double.isNaN(op.getENL(0)));
        assertEquals(15, op.getNumOfValidPixels(1));
        assertEquals(3.0, op.getMax(1), 0);
    }

    /** Each run writes its own report file, named in the metadata: products of one name overwrote each other's. */
    @Test
    public void eachRunWritesItsOwnReport() {
        final String name = "dataAnalysisReportTest_" + System.nanoTime();
        java.io.File first = null, second = null;
        try {
            for (int run = 0; run < 2; run++) {
                Product product = createTestProduct(4, 4, null);
                product.setName(name);
                DataAnalysisOp op = (DataAnalysisOp) spi.createOperator();
                op.setSourceProduct(product);
                op.getTargetProduct();
                op.execute(ProgressMonitor.NULL);
                java.io.File file = new java.io.File(op.getTargetProduct().getMetadataRoot().getElement("Statistics")
                        .getAttributeString("report_file"));
                assertTrue(file.exists());
                if (run == 0) {
                    first = file;
                } else {
                    second = file;
                }
            }
            assertNotEquals(first, second);
        } finally {
            if (first != null) {
                first.delete();
            }
            if (second != null) {
                second.delete();
            }
        }
    }

    private static Product createTestProduct(int w, int h, String unit) {

        Product testProduct = new Product("p", "t", w, h);

        // create a Band: band1
        Band band1 = testProduct.addBand("band1", ProductData.TYPE_INT32);
        band1.setUnit(unit);
        int[] intValues = new int[w * h];
        for (int i = 0; i < w * h; i++) {
            intValues[i] = i + 1;
        }
        band1.setData(ProductData.createInstance(intValues));

        // create SPH MetadataElement with attributes: sample_type and mds1_tx_rx_polar
        MetadataElement sph = new MetadataElement("SPH");
        sph.addAttribute(new MetadataAttribute("sample_type",
                ProductData.createInstance("DETECTED"), false));
        AbstractMetadata.getOriginalProductMetadata(testProduct).addElement(sph);
        return testProduct;
    }
}
