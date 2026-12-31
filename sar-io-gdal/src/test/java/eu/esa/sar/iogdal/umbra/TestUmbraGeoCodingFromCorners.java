/*
 * Copyright (C) 2026 SkyWatch Space Applications Inc. https://www.skywatch.com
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
package eu.esa.sar.iogdal.umbra;

import eu.esa.sar.iogdal.support.GDALTileImages;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.dataio.gdal.GDALLoader;
import org.esa.snap.dataio.gdal.drivers.Dataset;
import org.esa.snap.dataio.gdal.drivers.GCP;
import org.esa.snap.dataio.gdal.drivers.GDAL;
import org.esa.snap.dataio.gdal.drivers.GDALConstConstants;
import org.geotools.referencing.CRS;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * A SIDD NITF states its four corners in whole arc seconds. They do not fit an affine grid exactly, so GDAL gives
 * them as ground control points and no geotransform.
 */
public class TestUmbraGeoCodingFromCorners {

    private static final int SIZE = 9820;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void cornersGeocodeARasterWithoutGeotransform() throws Exception {
        // the corners of the Miami SIDD of 2023-05-08, in GDAL's order
        final File file = raster("corners.tif", List.of(
                GCP.create(0.5, 0.5, -80.1822222222222, 25.7561111111111, 0),
                GCP.create(SIZE - 0.5, 0.5, -80.2144444444445, 25.7775, 0),
                GCP.create(SIZE - 0.5, SIZE - 0.5, -80.1905555555556, 25.8066666666667, 0),
                GCP.create(0.5, SIZE - 0.5, -80.1586111111111, 25.7852777777778, 0)));
        try (GDALTileImages images = new GDALTileImages(file)) {
            final GeoCoding gc = UmbraGeoCoding.fromGdalOrCorners(file, images);
            assertNotNull(gc);
            assertPos(gc, SIZE / 2.0, SIZE / 2.0, 25.781397505106774, -80.18650839666049);
            // a mirrored or transposed grid would keep the centre
            assertPos(gc, 0.5, 0.5, 25.7561111, -80.1822222);
            assertPos(gc, SIZE - 0.5, 0.5, 25.7775, -80.2144444);
        }
    }

    @Test
    public void noGeoreferencingGivesNoGeocoding() throws Exception {
        final File file = raster("plain.tif", List.of());
        try (GDALTileImages images = new GDALTileImages(file)) {
            assertNull(UmbraGeoCoding.fromGdalOrCorners(file, images));
        }
    }

    /** within 0.0005 degrees: the corners are rounded to 1 arc second, 0.00028 degrees */
    private static void assertPos(final GeoCoding gc, final double x, final double y, final double lat, final double lon) {
        final GeoPos pos = gc.getGeoPos(new PixelPos(x, y), null);
        assertEquals(lat, pos.lat, 5e-4);
        assertEquals(lon, pos.lon, 5e-4);
    }

    private File raster(final String name, final List<GCP> gcps) throws Exception {
        final File file = new File(tmp.getRoot(), name);
        try (Dataset ds = GDAL.getDriverByName("GTiff").create(file.getPath(), SIZE, SIZE, 1,
                GDALConstConstants.gdtByte(), new String[]{"SPARSE_OK=TRUE"})) {
            if (!gcps.isEmpty()) {
                ds.setGCPs(gcps, CRS.decode("EPSG:4326").toWKT());
            }
        }
        return file;
    }

    static {
        GDALLoader.ensureGDALInitialised();   // before GDAL's first call (see GDALTileImages)
    }
}
