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
package org.csa.rstb.classification.gpf;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.polsar.PolBandUtils;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.PrintWriter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * Unit tests for {@link SupervisedWishartClassificationOp}.
 */
public class TestSupervisedWishartClassificationOp {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void testSpiCreatesOperator() {
        final SupervisedWishartClassificationOp op =
                (SupervisedWishartClassificationOp) new SupervisedWishartClassificationOp.Spi().createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = SupervisedWishartClassificationOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Supervised-Wishart-Classification", md.alias());
    }

    // ---------- classification of a synthetic T3 image ----------

    private static final int WIDTH = 176;
    private static final int HEIGHT = 90;

    /**
     * The averaging window of the last tiles must end at the image border. Bands held in memory failed there
     * with an ArrayIndexOutOfBoundsException.
     */
    @Test
    public void testTilesAtTheRightAndBottomEdge() throws Exception {
        final double[] weak = t3(1, 1, 1, 0, 0, 0, 0, 0, 0), strong = t3(9, 9, 9, 0, 0, 0, 0, 0, 0);
        final int[] classes = classify(weak, strong, weak, strong);
        assertEquals("top left", 0, classes[0]);
        assertEquals("bottom right", 1, classes[WIDTH * HEIGHT - 1]);
    }

    /**
     * The two classes differ in nothing but the correlation of the first and third channel.
     */
    @Test
    public void testClassesThatDifferOnlyInT13() throws Exception {
        final double[] a = t3(1, 1, 1, 0, 0, 0.6, 0.3, 0, 0), b = t3(1, 1, 1, 0, 0, -0.6, -0.3, 0, 0);
        assertHalves(classify(a, b, a, b), 0, 1);
        assertHalves(classify(a, b, b, a), 1, 0);
    }

    /**
     * An almost uncorrelated pixel is much closer to an uncorrelated centre than to a strongly correlated one:
     * tr(inv(A) T) + ln|A| = 5.1 against 3. With only the upper half of the centres filled in, the distances
     * come out as 2.8 and 3.
     */
    @Test
    public void testCentresAreFullHermitianMatrices() throws Exception {
        final double[] correlated = t3(1, 1, 1, 0, 0, 0, 0.8, 0, 0), plain = t3(1, 1, 1, 0, 0, 0, 0, 0, 0);
        final double[] pixel = t3(1, 1, 1, 0, 0, 0, 0.1, 0, 0);
        assertHalves(classify(correlated, plain, pixel, pixel), 1, 1);
    }

    /** In the order of the T3 bands. */
    private static double[] t3(final double t11, final double t22, final double t33, final double t12Re,
                               final double t12Im, final double t13Re, final double t13Im,
                               final double t23Re, final double t23Im) {
        return new double[]{t11, t12Re, t12Im, t13Re, t13Im, t22, t23Re, t23Im, t33};
    }

    /** Classes away from the border between the left and the right half, where the window mixes both. */
    private static void assertHalves(final int[] classes, final int left, final int right) {
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                if (Math.abs(x - WIDTH / 2) > 3) {
                    assertEquals("class at " + x + "," + y, x < WIDTH / 2 ? left : right, classes[y * WIDTH + x]);
                }
            }
        }
    }

    private int[] classify(final double[] centre0, final double[] centre1,
                           final double[] leftHalf, final double[] rightHalf) throws Exception {
        final String[] names = PolBandUtils.getT3BandNames();
        final Product source = new Product("t3", "SLC", WIDTH, HEIGHT);
        source.setPreferredTileSize(64, 64);
        for (int b = 0; b < names.length; b++) {
            final float[] data = new float[WIDTH * HEIGHT];
            for (int i = 0; i < data.length; i++) {
                data[i] = (float) (i % WIDTH < WIDTH / 2 ? leftHalf[b] : rightHalf[b]);
            }
            source.addBand(names[b], ProductData.TYPE_FLOAT32).setData(ProductData.createInstance(data));
        }
        AbstractMetadata.addAbstractedMetadataHeader(source.getMetadataRoot());

        final File training = folder.newFile();
        try (PrintWriter out = new PrintWriter(training)) {
            out.println("number_of_clusters = 2");
            for (int c = 0; c < 2; c++) {
                out.println("cluster" + c + " = class" + c + "_1");
                for (int b = 0; b < names.length; b++) {
                    out.println("cluster" + c + '_' + names[b] + " = " + (c == 0 ? centre0 : centre1)[b]);
                }
            }
        }

        final Operator op = new SupervisedWishartClassificationOp.Spi().createOperator();
        op.setSourceProduct(source);
        op.setParameter("trainingDataSet", training);
        final int[] classes = new int[WIDTH * HEIGHT];
        op.getTargetProduct().getBand("supervised_wishart_class")
                .readPixels(0, 0, WIDTH, HEIGHT, classes, ProgressMonitor.NULL);
        return classes;
    }
}
