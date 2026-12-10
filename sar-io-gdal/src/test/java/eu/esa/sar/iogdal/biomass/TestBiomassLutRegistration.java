/*
 * Copyright (C) 2025 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.iogdal.biomass;

import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

/**
 * Review B8: BIOMASS LUT tie-point grids are registered to the image through the LUT's own azimuth-time and
 * slant-range-time axes (the LUT extends ~2 s before the first line; spreading its nodes evenly over the image
 * put line 0 ~14 km off). Expected values: bilinear interpolation of the LUT in its axes (h5py), at the pixel's
 * zero-Doppler time and slant range time.
 */
public class TestBiomassLutRegistration {

    @Test
    public void scsFirstPixelTakesTheLutValueAtTheFirstLine() throws Exception {
        final Product p = open(TestBiomassProductReader.input_L1A_SCS);
        try {
            // first line = referenceAzimuthTime, first sample 0.004824448270315294 s
            assertEquals(10.954998331944285, tpg(p, OperatorUtils.TPG_LATITUDE).getPixelDouble(0.5, 0.5), 1e-5);
            assertEquals(-4.7163284187250465, tpg(p, OperatorUtils.TPG_LONGITUDE).getPixelDouble(0.5, 0.5), 1e-5);
            assertEquals(20.786677563324375, tpg(p, OperatorUtils.TPG_INCIDENT_ANGLE).getPixelDouble(0.5, 0.5), 1e-4);
            assertEquals(0.42639297430844997, tpg(p, "gammaNought").getPixelDouble(0.5, 0.5), 1e-6);
        } finally {
            p.dispose();
        }
    }

    @Test
    public void dgmNodesFollowTheGroundToSlantRelation() throws Exception {
        final Product p = open(TestBiomassProductReader.input_L1B_DGM);
        try {
            final TiePointGrid lat = tpg(p, OperatorUtils.TPG_LATITUDE);
            assertEquals(10.957097525350726, lat.getPixelDouble(0.5, 0.5), 1e-5);
            // node (32, 32) of the 64 x 64 grid: column 32*2138/63, row 32*6320/63
            final double col = 32 * 2138 / 63.0 + 0.5, row = 32 * 6320 / 63.0 + 0.5;
            assertEquals(11.542545367395643, lat.getPixelDouble(col, row), 2e-4);
            assertEquals(22.76933712819806, tpg(p, OperatorUtils.TPG_INCIDENT_ANGLE).getPixelDouble(col, row), 5e-3);
        } finally {
            p.dispose();
        }
    }

    @Test
    public void srgrCoefficientsAreConvertedFromTimeToMetres() {
        final double halfC = 299792458.0 / 2;
        assertArrayEquals(new double[]{0.00483912052827258 * halfC, 2.62715529602902e-09 * halfC},
                BiomassProductDirectory.srgrCoefficientsInMetres("0.00483912052827258 2.62715529602902e-09"), 1e-9);
        assertArrayEquals(new double[]{725000.0, 0.39},
                BiomassProductDirectory.srgrCoefficientsInMetres("725000.0 0.39"), 0);
    }

    @Test
    public void fractionalIndexAndBilinear() {
        final double[] axis = {-2.0, -1.0, 0.0, 1.0};
        assertEquals(0, LutRegistration.fractionalIndex(axis, -5), 0);
        assertEquals(1.5, LutRegistration.fractionalIndex(axis, -0.5), 1e-12);
        assertEquals(3, LutRegistration.fractionalIndex(axis, 7), 0);
        final float[] grid = {0, 1, 10, 11};
        assertEquals(5.5, LutRegistration.bilinear(grid, 2, 2, 0.5, 0.5), 1e-12);
    }

    private static Product open(final File file) throws Exception {
        assumeTrue(file + " not found", TestData.checkAvailable(file));
        return new BiomassProductReaderPlugIn().createReaderInstance().readProductNodes(file, null);
    }

    private static TiePointGrid tpg(final Product p, final String name) {
        final TiePointGrid g = p.getTiePointGrid(name);
        assertEquals(name, true, g != null);
        return g;
    }
}
