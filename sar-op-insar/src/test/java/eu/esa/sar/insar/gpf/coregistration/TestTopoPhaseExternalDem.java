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
package eu.esa.sar.insar.gpf.coregistration;

import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.dem.ElevationModelDescriptor;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.dem.dataio.FileElevationModel;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.jlinda.core.Orbit;
import org.jlinda.core.SLCImage;
import org.jlinda.core.Window;
import org.jlinda.core.geom.DemTile;
import org.jlinda.core.geom.TopoPhase;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Proxy;

import static org.junit.Assert.assertEquals;

/** The terrain that the topographic phase is computed from, for a DEM read from a file. */
public class TestTopoPhaseExternalDem {

    private static final int SIZE = 400;
    private static final double STEP = 1.0 / 3600;
    private static final double METRES_PER_CELL = 5.0;
    private static final double NO_DATA = -32768.0;

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    /** A cell's height belongs to the cell's centre, not to its upper left corner. */
    @Test
    public void testFileHeightsAreAtTheirPositions() throws Exception {
        checkHeights(false);
    }

    /** The index of a built-in DEM is that of the sample itself. */
    @Test
    public void testBuiltInHeightsAreAtTheirPositions() throws Exception {
        checkHeights(true);
    }

    private void checkHeights(final boolean builtIn) throws Exception {
        final double[] centre = SyntheticScene.groundPoint(SIZE / 2.0, SIZE / 2.0 * SyntheticScene.LINE_TIME);
        final Product scene = SyntheticScene.create(SIZE, SIZE, SyntheticScene.LINE_TIME);
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(scene);
        absRoot.setAttributeDouble(AbstractMetadata.azimuth_looks, 1);
        absRoot.setAttributeDouble(AbstractMetadata.range_looks, 1);
        final SLCImage image = new SLCImage(absRoot, scene);
        final Orbit orbit = new Orbit(absRoot, 3);
        final Window window = new Window(0, SIZE - 1, 0, SIZE - 1);

        final FileElevationModel file = new FileElevationModel(createSlope(centre),
                ResamplingFactory.BILINEAR_INTERPOLATION_NAME, NO_DATA, false);
        try {
            final ElevationModel dem = builtIn ? countingFromSampleToSample(file) : file;
            final double step = Math.toRadians(STEP);
            final DemTile tile = TopoPhase.getDEMTile(window, image, orbit, dem, NO_DATA, step, step, "100");
            final TopoPhase heights = TopoPhase.computeTopoPhase(image, orbit, image, orbit, window, tile, true, false);
            final TopoPhase positions = TopoPhase.computeTopoPhase(image, orbit, image, orbit, window, tile, false, true);

            for (int y = 10; y < SIZE; y += 40) {
                for (int x = 10; x < SIZE; x += 40) {
                    final double lat = Math.toDegrees(positions.latitude[y][x]);
                    assertEquals("at " + x + "," + y, slope(lat, centre), heights.elevation[y][x], 0.05 * METRES_PER_CELL);
                }
            }
        } finally {
            file.dispose();
        }
    }

    private static ElevationModel countingFromSampleToSample(final FileElevationModel file) {
        final ElevationModelDescriptor descriptor = (ElevationModelDescriptor) Proxy.newProxyInstance(
                TestTopoPhaseExternalDem.class.getClassLoader(), new Class<?>[]{ElevationModelDescriptor.class},
                (proxy, method, args) -> null);
        return (ElevationModel) Proxy.newProxyInstance(
                TestTopoPhaseExternalDem.class.getClassLoader(), new Class<?>[]{ElevationModel.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getDescriptor":
                            return descriptor;
                        case "getIndex":
                            final PixelPos index = file.getIndex((GeoPos) args[0]);
                            return new PixelPos(index.x - 0.5, index.y - 0.5);
                        case "getGeoPos":
                            final PixelPos pos = (PixelPos) args[0];
                            return file.getGeoPos(new PixelPos(pos.x + 0.5, pos.y + 0.5));
                        default:
                            return method.invoke(file, args);
                    }
                });
    }

    /** Rises towards the north. */
    private static double slope(final double lat, final double[] centre) {
        return 500 + (lat - centre[0]) / STEP * METRES_PER_CELL;
    }

    private File createSlope(final double[] centre) throws Exception {
        final int cells = 1000;
        final double west = centre[1] - cells / 2 * STEP;
        final double north = centre[0] + cells / 2 * STEP;
        final Product dem = new Product("dem", "dem", cells, cells);
        dem.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, cells, cells, west, north, STEP, STEP, 0, 0));
        final Band band = dem.addBand("elevation", ProductData.TYPE_FLOAT32);
        final float[] data = new float[cells * cells];
        for (int y = 0; y < cells; y++) {
            for (int x = 0; x < cells; x++) {
                data[y * cells + x] = (float) slope(north - (y + 0.5) * STEP, centre);
            }
        }
        band.setData(ProductData.createInstance(data));
        final File file = new File(folder.getRoot(), "dem.dim");
        ProductIO.writeProduct(dem, file, "BEAM-DIMAP", false);
        dem.dispose();
        return file;
    }
}
