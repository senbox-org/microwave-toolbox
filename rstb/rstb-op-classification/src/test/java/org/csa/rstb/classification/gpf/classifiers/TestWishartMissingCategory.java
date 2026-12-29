/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package org.csa.rstb.classification.gpf.classifiers;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.polsar.PolBandUtils;
import org.csa.rstb.classification.gpf.PolarimetricClassificationOp;
import org.csa.rstb.polarimetric.gpf.PolarimetricDecompositionOp;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Scenes that lack one scattering mechanism, such as open water without double bounce, for the classifiers that
 * start from the dominant mechanism of each pixel. The image is surface scattering on the left, a mixture of
 * surface and volume in the middle and volume scattering on the right.
 */
public class TestWishartMissingCategory {

    private static final int REGION = 60;
    private static final int WIDTH = 3 * REGION;
    private static final int HEIGHT = 64;
    private static final int CLUSTERS = 30;     // per category
    private static final double THRESHOLD = 0.6;

    private static final String FREEMAN = PolarimetricClassificationOp.UNSUPERVISED_FREEMAN_DURDEN_CLASSIFICATION;
    private static final String GENERAL = PolarimetricClassificationOp.UNSUPERVISED_GENERAL_WISHART_CLASSIFICATION;

    @Test
    public void testFreemanDurdenWithoutDoubleBounce() throws Exception {
        // surface, volume, double bounce
        assertSurfaceAndVolume(classify(FREEMAN, THRESHOLD, false), 0, 1);
    }

    @Test
    public void testGeneralWishartWithoutDoubleBounce() throws Exception {
        // volume, double bounce, surface
        assertSurfaceAndVolume(classify(GENERAL, THRESHOLD, false), 2, 0);
    }

    @Test
    public void testFreemanDurdenInvalidPixels() throws Exception {
        assertInvalidPixelsAreNoData(classify(FREEMAN, THRESHOLD, true));
    }

    @Test
    public void testGeneralWishartInvalidPixels() throws Exception {
        assertInvalidPixelsAreNoData(classify(GENERAL, THRESHOLD, true));
    }

    @Test
    public void testNoPixelWithDominantMechanism() {
        for (String classifier : new String[]{FREEMAN, GENERAL}) {
            // no share of the total power exceeds 2
            final Exception e = assertThrows(classifier, OperatorException.class, () -> classify(classifier, 2, false));
            assertTrue(e.getMessage(), e.getMessage().contains("Threshold for Mixed Category"));
        }
    }

    private static void assertSurfaceAndVolume(final int[] classes, final int surface, final int volume) {
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                final int c = classes[y * WIDTH + x];
                final String at = "class " + c + " at " + x + "," + y;
                assertTrue(at, c >= 1 && c <= 3 * CLUSTERS);
                final int category = (c - 1) / CLUSTERS;
                assertTrue(at, category == surface || category == volume);
                if (x < REGION - 3) {
                    assertEquals(at, surface, category);
                } else if (x > 2 * REGION + 3) {
                    assertEquals(at, volume, category);
                }
            }
        }
    }

    private static void assertInvalidPixelsAreNoData(final int[] classes) {
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                final int c = classes[y * WIDTH + x];
                // the 5x5 window spreads the invalid block by two pixels
                assertEquals("class " + c + " at " + x + "," + y, x < 12 && y < 12, c == PolClassifierBase.NODATACLASS);
            }
        }
    }

    private static int[] classify(final String classifier, final double threshold, final boolean invalidBlock)
            throws Exception {
        final String[] names = PolBandUtils.getT3BandNames();
        final float[][] data = new float[names.length][WIDTH * HEIGHT];
        final double c = Math.cos(Math.toRadians(20)), s = Math.sin(Math.toRadians(20));
        for (int i = 0; i < WIDTH * HEIGHT; i++) {
            final int x = i % WIDTH, y = i / WIDTH;
            final double power = 1 + 0.05 * y;
            final double ps = power * (x < REGION ? 0.95 : x < 2 * REGION ? 0.55 : 0.05), pv = power - ps;
            final double[] t3 = {ps * c * c + pv / 2, ps * c * s, 0, 0, 0, ps * s * s + pv / 4, 0, 0, pv / 4};
            for (int b = 0; b < t3.length; b++) {
                data[b][i] = invalidBlock && x < 10 && y < 10 ? Float.NaN : (float) t3[b];
            }
        }

        final Product source = new Product("t3", "SLC", WIDTH, HEIGHT);
        for (int b = 0; b < names.length; b++) {
            source.addBand(names[b], ProductData.TYPE_FLOAT32).setData(ProductData.createInstance(data[b]));
        }
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(source.getMetadataRoot());
        absRoot.setAttributeDouble(AbstractMetadata.radar_frequency, 5405.0);
        absRoot.setAttributeString(AbstractMetadata.SAMPLE_TYPE, "COMPLEX");

        final Operator op = new PolarimetricClassificationOp.Spi().createOperator();
        op.setSourceProduct(source);
        op.setParameter("classification", classifier);
        op.setParameter("decomposition", PolarimetricDecompositionOp.FREEMAN_DURDEN_DECOMPOSITION);
        op.setParameter("mixedCategoryThreshold", threshold);
        op.setParameter("numInitialClasses", 3 * CLUSTERS);
        final int[] classes = new int[WIDTH * HEIGHT];
        op.getTargetProduct().getBandAt(0).readPixels(0, 0, WIDTH, HEIGHT, classes, ProgressMonitor.NULL);
        return classes;
    }
}
