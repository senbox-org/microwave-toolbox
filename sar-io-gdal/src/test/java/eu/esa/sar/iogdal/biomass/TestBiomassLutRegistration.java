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

import com.bc.ceres.annotation.STTM;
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
    @STTM("SNAP-4412")
    public void scsFirstPixelTakesTheLutValueAtTheFirstLine() throws Exception {
        final Product p = open(TestBiomassProductReader.input_L1A_SCS);
        try {
            // first line = referenceAzimuthTime, first sample 0.0048379308685237935 s
            assertEquals(-3.9495838345379877, tpg(p, OperatorUtils.TPG_LATITUDE).getPixelDouble(0.5, 0.5), 1e-5);
            assertEquals(-60.8969326627596, tpg(p, OperatorUtils.TPG_LONGITUDE).getPixelDouble(0.5, 0.5), 1e-5);
            assertEquals(23.132720152295846, tpg(p, OperatorUtils.TPG_INCIDENT_ANGLE).getPixelDouble(0.5, 0.5), 1e-4);
            assertEquals(0.4483980261496274, tpg(p, "gammaNought").getPixelDouble(0.5, 0.5), 1e-6);
        } finally {
            p.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void dgmNodesFollowTheGroundToSlantRelation() throws Exception {
        final Product p = open(TestBiomassProductReader.input_L1B_DGM);
        try {
            final TiePointGrid lat = tpg(p, OperatorUtils.TPG_LATITUDE);
            assertEquals(-3.94744932945639, lat.getPixelDouble(0.5, 0.5), 1e-5);
            // mid-scene pixel (1237, 3160): ground range 1237 * 25 m through groundToSlantCoefficients
            final double col = 1237.5, row = 3160.5;
            assertEquals(-3.3757322771060543, lat.getPixelDouble(col, row), 2e-4);
            assertEquals(25.6755468224936, tpg(p, OperatorUtils.TPG_INCIDENT_ANGLE).getPixelDouble(col, row), 5e-3);
        } finally {
            p.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void srgrCoefficientsAreConvertedFromTimeToMetres() {
        final double halfC = 299792458.0 / 2;
        assertArrayEquals(new double[]{0.00483912052827258 * halfC, 2.62715529602902e-09 * halfC},
                BiomassProductDirectory.srgrCoefficientsInMetres("0.00483912052827258 2.62715529602902e-09"), 1e-9);
        assertArrayEquals(new double[]{725000.0, 0.39},
                BiomassProductDirectory.srgrCoefficientsInMetres("725000.0 0.39"), 0);
    }

    @Test
    @STTM("SNAP-4412")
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

    /**
     * Every LUT node inside the image has a grid node: with 64 x 64 nodes a LUT that follows the terrain was smoothed.
     * Data-free: a LUT of 401 x 301 nodes with 20-node waves, the image covering its middle.
     */
    @Test
    @STTM("SNAP-4412")
    public void gridFollowsTheLutsOwnSpacing() throws Exception {
        final int nt = 401, nr = 301, w = 1000, h = 1600;
        final double t0 = 0.0048, dt = 1e-6, line = 0.0005; // axes: 2.5 ms and 1 us steps
        final double[] time = new double[nt], range = new double[nr];
        final float[] lut = new float[nt * nr];
        for (int j = 0; j < nt; j++) {
            time[j] = -0.1 + 0.0025 * j;
            for (int i = 0; i < nr; i++) {
                range[i] = t0 - 25 * dt + dt * i;
                lut[j * nr + i] = (float) (1 + 0.5 * Math.sin(2 * Math.PI * i / 20) * Math.sin(2 * Math.PI * j / 20));
            }
        }
        final File file = java.nio.file.Files.createTempFile("lut", ".nc").toFile();
        try {
            final ucar.nc2.NetcdfFileWriter writer = ucar.nc2.NetcdfFileWriter.createNew(
                    ucar.nc2.NetcdfFileWriter.Version.netcdf3, file.getPath());
            writer.addGlobalAttribute("referenceAzimuthTime", "2026-01-01T00:00:00.000000");
            writer.addDimension("relativeAzimuthTime", nt);
            writer.addDimension("slantRangeTime", nr);
            final ucar.nc2.Variable vt = writer.addVariable("relativeAzimuthTime", ucar.ma2.DataType.DOUBLE, "relativeAzimuthTime");
            final ucar.nc2.Variable vr = writer.addVariable("slantRangeTime", ucar.ma2.DataType.DOUBLE, "slantRangeTime");
            final ucar.nc2.Variable vl = writer.addVariable("gammaNought", ucar.ma2.DataType.FLOAT, "relativeAzimuthTime slantRangeTime");
            writer.create();
            writer.write(vt, ucar.ma2.Array.factory(ucar.ma2.DataType.DOUBLE, new int[]{nt}, time));
            writer.write(vr, ucar.ma2.Array.factory(ucar.ma2.DataType.DOUBLE, new int[]{nr}, range));
            writer.write(vl, ucar.ma2.Array.factory(ucar.ma2.DataType.FLOAT, new int[]{nt, nr}, lut));
            writer.close();

            final Product image = new Product("image", "SCS", w, h);
            final org.esa.snap.core.datamodel.MetadataElement abs = org.esa.snap.engine_utilities.datamodel.AbstractMetadata
                    .addAbstractedMetadataHeader(image.getMetadataRoot());
            org.esa.snap.engine_utilities.datamodel.AbstractMetadata.setAttribute(abs,
                    org.esa.snap.engine_utilities.datamodel.AbstractMetadata.first_line_time,
                    org.esa.snap.core.datamodel.ProductData.UTC.parse("01-JAN-2026 00:00:00"));
            org.esa.snap.engine_utilities.datamodel.AbstractMetadata.setAttribute(abs,
                    org.esa.snap.engine_utilities.datamodel.AbstractMetadata.line_time_interval, line);
            final double tLast = t0 + 250.4 * dt;
            final float[] grid;
            final LutRegistration registration;
            try (ucar.nc2.NetcdfFile nc = ucar.nc2.NetcdfFile.open(file.getPath())) {
                registration = LutRegistration.create(nc, image, true, t0, tLast);
                grid = registration.resample(nc.findVariable("gammaNought"), lut, nr, nt, false);
            }
            final TiePointGrid tpg = new TiePointGrid("gammaNought", registration.gridWidth, registration.gridHeight,
                    0.5, 0.5, registration.subSamplingX, registration.subSamplingY, grid);
            double max = 0;
            for (int y = 3; y < h; y += 37) {
                for (int x = 5; x < w; x += 29) {
                    final double truth = LutRegistration.bilinear(lut, nr, nt,
                            LutRegistration.fractionalIndex(range, t0 + x / (w - 1.0) * (tLast - t0)),
                            LutRegistration.fractionalIndex(time, y * line));
                    max = Math.max(max, Math.abs(truth - tpg.getPixelDouble(x + 0.5, y + 0.5)));
                }
            }
            org.junit.Assert.assertTrue("largest error " + max, max < 0.03); // 0.24 with 64 x 64 nodes
        } finally {
            java.nio.file.Files.delete(file.toPath());
        }
    }
}
