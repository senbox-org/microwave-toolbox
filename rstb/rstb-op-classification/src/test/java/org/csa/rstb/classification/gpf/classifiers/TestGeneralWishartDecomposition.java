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

import eu.esa.sar.commons.polsar.PolBandUtils;
import org.csa.rstb.classification.gpf.PolarimetricClassificationOp;
import org.csa.rstb.polarimetric.gpf.PolarimetricDecompositionOp;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.engine_utilities.gpf.TileIndex;
import org.junit.Test;

import java.awt.Rectangle;
import java.util.Arrays;
import java.util.HashMap;

import static org.junit.Assert.assertArrayEquals;

/**
 * The powers General Wishart starts from must be those of the chosen decomposition.
 */
public class TestGeneralWishartDecomposition {

    private static final int SIZE = 9;

    @Test
    public void testGeneralizedFreemanDurdenGetsTheCoherencyMatrix() {
        // surface 0.25 (alpha 20 deg), orthogonal double bounce 1.5, random dipole volume 0.4, as T3
        final double c = Math.cos(Math.toRadians(20)), s = Math.sin(Math.toRadians(20));
        final double ps = 0.25, pd = 1.5, pv = 0.4;
        final double t11 = ps * c * c + pd * s * s + pv / 2, t22 = ps * s * s + pd * c * c + pv / 4;
        final double t12 = (ps - pd) * c * s;
        // the same matrix as C3
        final double[] c3 = {(t11 + t22) / 2 + t12, 0, 0, (t11 - t22) / 2, 0, pv / 4, 0, 0, (t11 + t22) / 2 - t12};
        final String[] names = {"C11", "C12_real", "C12_imag", "C13_real", "C13_imag", "C22", "C23_real",
                "C23_imag", "C33"};

        final Product product = new Product("c3", "SLC", SIZE, SIZE);
        final PolarimetricClassificationOp op = new PolarimetricClassificationOp();
        final Rectangle all = new Rectangle(0, 0, SIZE, SIZE);
        final Tile[] tiles = new Tile[names.length];
        final ProductData[] buffers = new ProductData[names.length];
        for (int i = 0; i < names.length; i++) {
            final Band b = product.addBand(names[i], ProductData.TYPE_FLOAT32);
            final float[] v = new float[SIZE * SIZE];
            Arrays.fill(v, (float) c3[i]);
            b.setData(ProductData.createInstance(v));
            tiles[i] = op.getSourceTile(b, all);
            buffers[i] = tiles[i].getDataBuffer();
        }

        final GeneralWishart wishart = new GeneralWishart(PolBandUtils.MATRIX.C3, SIZE, SIZE, 5, new HashMap<>(),
                3, 90, 15, 0.5, PolarimetricDecompositionOp.GENERALIZED_FREEMAN_DURDEN_DECOMPOSITION, op);
        final TileIndex index = new TileIndex(tiles[0]);
        index.calculateStride(SIZE / 2);
        assertArrayEquals("volume, double bounce, surface", new double[]{pv, pd, ps},
                wishart.getDecompositionPower(SIZE / 2, SIZE / 2, index, tiles, buffers), 1e-6);
    }
}
