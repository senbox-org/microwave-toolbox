/*
 * Copyright (C) 2021 SkyWatch. https://www.skywatch.com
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
package eu.esa.sar.sar.gpf.geometric;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** The overlap of two products, with and without averaging. */
public class TestMosaicOverlap {

    private static final int SIZE = 100;

    /** 1 x 1 degree, filled with the value */
    private static Product createProduct(final double west, final float value) throws Exception {
        final Product product = new Product("p" + value, "t", SIZE, SIZE);
        product.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, SIZE, SIZE, west, 10, 0.01, 0.01));
        final Band band = product.addBand("Sigma0_VV", ProductData.TYPE_FLOAT32);
        band.setUnit("intensity");
        band.setNoDataValueUsed(true);
        final float[] data = new float[SIZE * SIZE];
        Arrays.fill(data, value);
        band.setRasterData(ProductData.createInstance(data));
        AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        return product;
    }

    /** @return the values at 10.25 (first product only), 10.75 (both) and 11.25 degrees (second product only) */
    private static float[] mosaic(final boolean average, final float first, final float second) throws Exception {
        final MosaicOp op = new MosaicOp();
        op.setSourceProducts(createProduct(10, first), createProduct(10.5, second));
        op.setParameterDefaultValues();
        op.setParameter("pixelSize", 1100.0);
        op.setParameter("average", average);
        op.setParameter("normalizeByMean", false);
        op.setParameter("gradientDomainMosaic", false);
        op.setParameter("resamplingMethod", ResamplingFactory.NEAREST_NEIGHBOUR_NAME);
        final Product target = op.getTargetProduct();
        final int w = target.getSceneRasterWidth();
        final float[] line = new float[w];
        target.getBandAt(0).readPixels(0, target.getSceneRasterHeight() / 2, w, 1, line, ProgressMonitor.NULL);
        return new float[]{line[w / 6], line[w / 2], line[5 * w / 6]};
    }

    @Test
    @STTM("SNAP-4407")
    public void testWithoutAverageTheLaterProductIsOnTop() throws Exception {
        // several times: the order used to depend on the hash codes of the products
        for (int i = 1; i <= 10; i++) {
            final float[] values = mosaic(false, i, i + 100);
            assertEquals("used to be empty", i, values[0], 0);
            assertEquals("overlap", i + 100, values[1], 0);
            assertEquals(i + 100, values[2], 0);
        }
    }

    @Test
    @STTM("SNAP-4407")
    public void testAverage() throws Exception {
        final float[] values = mosaic(true, 1, 3);
        assertEquals(1, values[0], 0);
        assertTrue("weighted average: " + values[1], values[1] > 1.5 && values[1] < 2.5);
        assertEquals(3, values[2], 0);
    }

    /** the VV line of a mosaic of a product without VV at 10 degrees and one with it at 10.5 degrees */
    private static float[] mosaicWithMissingBand(final boolean average, final boolean gradient) throws Exception {
        final Product first = createProduct(10, 1);
        first.getBandAt(0).setName("Sigma0_HH");
        final Product second = createProduct(10.5, 2);
        second.getBandAt(0).setName("Sigma0_HH");
        final Band vv = second.addBand("Sigma0_VV", ProductData.TYPE_FLOAT32);
        vv.setUnit("intensity");
        vv.setNoDataValueUsed(true);
        final float[] data = new float[SIZE * SIZE];
        Arrays.fill(data, 7);
        vv.setRasterData(ProductData.createInstance(data));
        final MosaicOp op = new MosaicOp();
        op.setSourceProducts(first, second);
        op.setParameterDefaultValues();
        op.setParameter("pixelSize", 1100.0);
        op.setParameter("average", average);
        op.setParameter("normalizeByMean", false);
        op.setParameter("gradientDomainMosaic", gradient);
        op.setParameter("resamplingMethod", ResamplingFactory.BILINEAR_INTERPOLATION_NAME);
        final Product target = op.getTargetProduct();
        final int w = target.getSceneRasterWidth();
        final float[] line = new float[w];
        target.getBand("Sigma0_VV").readPixels(0, target.getSceneRasterHeight() / 2, w, 1, line, ProgressMonitor.NULL);
        return new float[]{line[w / 6], line[w / 2], line[5 * w / 6]};
    }

    @Test
    @STTM("SNAP-4407")
    public void testProductWithoutTheBandDoesNotShiftTheOthers() throws Exception {
        for (boolean average : new boolean[]{true, false}) {
            final float[] values = mosaicWithMissingBand(average, false);
            assertEquals("only the first product, which has no VV", 0, values[0], 0);
            assertEquals(7, values[1], 0);
            assertEquals(7, values[2], 0);
        }
    }

    @Test
    @STTM("SNAP-4407")
    public void testProductWithoutTheBandInAGradientDomainMosaic() throws Exception {
        final float[] values = mosaicWithMissingBand(false, true);
        assertEquals("only the first product, which has no VV", 0, values[0], 0);
        assertEquals(7, values[2], 0.01);
    }
}
