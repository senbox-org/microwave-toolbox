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
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.geotools.referencing.CRS;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Mosaics across the antimeridian, and wide ones that do not cross it, must hold every source pixel at its place.
 * The source pixels hold their own position, so that a shift or a gap is noticed, not only a missing product.
 */
public class TestMosaicAntimeridian {

    private static final int SIZE = 100;
    private static final double OFFSET = 1000;   // 0 is the no-data value

    /** 0..360 */
    private static double normalise(final double lon) {
        return (lon % 360 + 360) % 360;
    }

    private static Product fill(final Product product) {
        final int w = product.getSceneRasterWidth();
        final int h = product.getSceneRasterHeight();
        final double[] lons = new double[w * h];
        final double[] lats = new double[w * h];
        final GeoPos geoPos = new GeoPos();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                product.getSceneGeoCoding().getGeoPos(new PixelPos(x + 0.5, y + 0.5), geoPos);
                lons[y * w + x] = OFFSET + normalise(geoPos.lon);
                lats[y * w + x] = OFFSET + geoPos.lat;
            }
        }
        addBand(product, "lon", lons);
        addBand(product, "lat", lats);
        AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        return product;
    }

    private static void addBand(final Product product, final String name, final double[] data) {
        final Band band = product.addBand(name, ProductData.TYPE_FLOAT64);
        band.setUnit("intensity");
        band.setNoDataValueUsed(true);
        band.setRasterData(ProductData.createInstance(data));
    }

    private static Product geographic(final double west, final double north, final double width, final double height,
                                      final int w, final int h) throws Exception {
        final Product product = new Product("geo" + west, "t", w, h);
        product.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, w, h, west, north, width / w, height / h));
        return fill(product);
    }

    /** 1 x 1 degree */
    private static Product geographic(final double west) throws Exception {
        return geographic(west, 10, 1, 1, SIZE, SIZE);
    }

    /** 1 x 1 degree */
    private static Product tiePoints(final double west) {
        final int grid = 11;
        final float[] lats = new float[grid * grid];
        final float[] lons = new float[grid * grid];
        for (int i = 0; i < grid; i++) {
            for (int j = 0; j < grid; j++) {
                final double lon = west + j / 10.0;
                lats[i * grid + j] = (float) (10 - i / 10.0);
                lons[i * grid + j] = (float) (lon > 180 ? lon - 360 : lon);
            }
        }
        final Product product = new Product("tp" + west, "t", SIZE, SIZE);
        final double step = (SIZE - 1) / 10.0;
        final TiePointGrid lat = new TiePointGrid("latitude", grid, grid, 0.5, 0.5, step, step, lats);
        final TiePointGrid lon = new TiePointGrid("longitude", grid, grid, 0.5, 0.5, step, step, lons,
                TiePointGrid.DISCONT_AT_180);
        product.addTiePointGrid(lat);
        product.addTiePointGrid(lon);
        product.setSceneGeoCoding(new TiePointGeoCoding(lat, lon));
        return fill(product);
    }

    private static Product projected(final String crs, final double easting, final double northing, final double pixelSize,
                                     final int w, final int h) throws Exception {
        final Product product = new Product(crs + easting, "t", w, h);
        product.setSceneGeoCoding(new CrsGeoCoding(CRS.decode(crs, true), w, h, easting, northing, pixelSize, pixelSize));
        return fill(product);
    }

    /**
     * @param tolerance the largest accepted position error in degrees
     */
    private static void assertComplete(final double pixelSize, final double tolerance, final Product... products) throws Exception {
        for (String resampling : new String[]{ResamplingFactory.NEAREST_NEIGHBOUR_NAME,
                ResamplingFactory.BILINEAR_INTERPOLATION_NAME}) {
            final MosaicOp op = new MosaicOp();
            op.setSourceProducts(products);
            op.setParameterDefaultValues();
            op.setParameter("pixelSize", pixelSize);
            op.setParameter("feather", 0);
            op.setParameter("normalizeByMean", false);
            op.setParameter("gradientDomainMosaic", false);
            op.setParameter("resamplingMethod", resampling);
            final Product target = op.getTargetProduct();
            final int w = target.getSceneRasterWidth();
            final int h = target.getSceneRasterHeight();
            assertTrue("size " + w + " x " + h, (long) w * h < 4_000_000);
            final double[] lons = new double[w * h];
            final double[] lats = new double[w * h];
            target.getBand("lon").readPixels(0, 0, w, h, lons, ProgressMonitor.NULL);
            target.getBand("lat").readPixels(0, 0, w, h, lats, ProgressMonitor.NULL);

            // what is there is at its place
            final GeoCoding targetCoding = target.getSceneGeoCoding();
            final GeoPos geoPos = new GeoPos();
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    final int i = y * w + x;
                    if (lons[i] == 0) {
                        continue;
                    }
                    targetCoding.getGeoPos(new PixelPos(x + 0.5, y + 0.5), geoPos);
                    final double dLon = Math.abs(normalise(lons[i] - OFFSET - geoPos.lon + 180) - 180);
                    // bilinear between 359 and 0 degrees: the test pattern, not the mosaic
                    if (normalise(geoPos.lon + 2) > 4) {
                        assertEquals(resampling + " longitude at " + x + "," + y + " " + geoPos, 0, dLon, tolerance);
                    }
                    assertEquals(resampling + " latitude at " + x + "," + y, geoPos.lat, lats[i] - OFFSET, tolerance);
                }
            }

            // and everything is there
            final PixelPos pixelPos = new PixelPos();
            for (Product product : products) {
                int missing = 0;
                for (int y = 2; y < product.getSceneRasterHeight() - 2; y += 2) {
                    for (int x = 2; x < product.getSceneRasterWidth() - 2; x += 2) {
                        product.getSceneGeoCoding().getGeoPos(new PixelPos(x + 0.5, y + 0.5), geoPos);
                        boolean found = false;
                        for (int turn = -360; turn <= 360 && !found; turn += 360) {
                            targetCoding.getPixelPos(new GeoPos(geoPos.lat, geoPos.lon + turn), pixelPos);
                            final int tx = (int) Math.floor(pixelPos.x);
                            final int ty = (int) Math.floor(pixelPos.y);
                            found = tx >= 0 && ty >= 0 && tx < w && ty < h && lons[ty * w + tx] != 0;
                        }
                        if (!found) {
                            missing++;
                        }
                    }
                }
                assertEquals(resampling + ' ' + product.getName() + " missing pixels in " + w + " x " + h, 0, missing);
            }
        }
    }

    private static final double DEGREE_PIXEL = 1100;    // m, about 0.01 degrees
    private static final double FINE = 0.0075;

    @Test
    @STTM("SNAP-4407")
    public void testAwayFromTheAntimeridian() throws Exception {
        assertComplete(DEGREE_PIXEL, FINE, tiePoints(78.8), tiePoints(80.1));
        assertComplete(DEGREE_PIXEL, FINE, geographic(-60), geographic(-58.9));
    }

    @Test
    @STTM("SNAP-4407")
    public void testProductsOnBothSides() throws Exception {
        assertComplete(DEGREE_PIXEL, FINE, tiePoints(178.8), tiePoints(-179.9));
        assertComplete(DEGREE_PIXEL, FINE, geographic(178.8), geographic(-179.9));
        assertComplete(DEGREE_PIXEL, FINE, geographic(179), geographic(-180));
    }

    @Test
    @STTM("SNAP-4407")
    public void testProductCrossing() throws Exception {
        assertComplete(DEGREE_PIXEL, FINE, tiePoints(179.5), tiePoints(178.3), tiePoints(-179.6));
        assertComplete(DEGREE_PIXEL, FINE, geographic(179.5), geographic(178.3), geographic(-179.6));
    }

    @Test
    @STTM("SNAP-4407")
    public void testSourceGeoCodingBeyond180() throws Exception {
        // -180.5 .. -179.5 in the source, 179.5 .. 180.5 in the mosaic
        assertComplete(DEGREE_PIXEL, FINE, geographic(-180.5), geographic(178.3));
        // the UTM grid of the first product gives longitudes in -180 .. 180, the second one wants 179.5 .. 180.5
        assertComplete(1000, 0.012, projected("EPSG:32601", 100000, 1100000, 1000, 120, 100), geographic(179.5));
    }

    @Test
    @STTM("SNAP-4407")
    public void testWideMosaicsThatDoNotCross() throws Exception {
        final double pixel = 30000;     // m, about 0.27 degrees; source pixels of 0.5 degrees
        final Product global = geographic(-180, 80, 360, 160, 720, 320);
        assertComplete(pixel, 0.4, global);
        assertComplete(pixel, 0.4, global, geographic(10, 50, 20, 20, 40, 40));
        assertComplete(pixel, 0.4, geographic(-180, 80, 180, 160, 360, 320), geographic(0, 80, 180, 160, 360, 320));
        assertComplete(pixel, 0.4, geographic(-95, 20, 190, 20, 380, 40));
        assertComplete(pixel, 0.4, geographic(-80, 20, 10, 10, 20, 20), geographic(-5, 20, 10, 10, 20, 20),
                geographic(115, 20, 10, 10, 20, 20));
    }

    @Test
    @STTM("SNAP-4407")
    public void testWideMosaicsThatCross() throws Exception {
        final double pixel = 30000;
        assertComplete(pixel, 0.4, geographic(-105, 20, 10, 10, 20, 20), geographic(95, 20, 10, 10, 20, 20));
        assertComplete(pixel, 0.4, geographic(175, 20, 10, 10, 20, 20), geographic(-5, 20, 10, 10, 20, 20));
        assertComplete(pixel, 0.4, geographic(-180, 80, 360, 160, 720, 320), geographic(175, 20, 10, 10, 20, 20));
    }

    @Test
    @STTM("SNAP-4407")
    public void testPolarProjection() throws Exception {
        assertComplete(1000, 0.05, projected("EPSG:3995", -100000, 1500000, 1000, 90, 100),
                projected("EPSG:3995", 10000, 1500000, 1000, 90, 100));
        assertComplete(10000, 1.5, projected("EPSG:3995", -2000000, 0, 10000, 50, 50),
                projected("EPSG:3995", 1500000, 0, 10000, 50, 50));
    }
}
