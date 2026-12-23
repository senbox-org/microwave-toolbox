/*
 * Copyright (C) 2026 by Array Systems Computing Inc. http://www.array.ca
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
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.dem.ElevationModelDescriptor;
import org.esa.snap.core.dataop.dem.ElevationModelRegistry;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.OrbitStateVector;
import org.esa.snap.engine_utilities.datamodel.PosVector;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.TileGeoreferencing;
import org.jlinda.core.geom.DemReadException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.ToDoubleFunction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

/**
 * Terrain flattening and geo-reference update must stop with the reason when the DEM cannot be loaded or read, and
 * must not take the DEM's no-data value for a height.
 */
public class TestDemFailures {

    private static final int SIZE = 64;
    private static final int PIXELS_PER_DEGREE = 1200;
    private static final double NO_DATA = -32768;
    private static final double LAT = 10, LON = -68;    // scene centre
    private static final String DEM_NAME = "Failure test DEM";
    private static final String T0 = "23-JUN-2026 22:50:52.000000";

    private final AtomicInteger reads = new AtomicInteger();
    private volatile Exception failure;
    private volatile double height = 100;
    private volatile ToDoubleFunction<GeoPos> terrain;
    private final TestDem dem = new TestDem();

    @Before
    public void setUp() {
        ElevationModelRegistry.getInstance().addDescriptor(dem.descriptor);
    }

    @After
    public void tearDown() {
        ElevationModelRegistry.getInstance().removeDescriptor(dem.descriptor);
    }

    private static Operator[] operators() {
        return new Operator[]{new TerrainFlatteningOp(), new UpdateGeoRefOp()};
    }

    private static float[] read(final Operator op, final String demName, final File externalDem) throws Exception {
        op.setSourceProduct(scene());
        op.setParameter("demResamplingMethod", "BILINEAR_INTERPOLATION");
        if (externalDem != null) {
            op.setParameter("externalDEMFile", externalDem);
        }
        final Product target = op.getTargetProduct();
        // the parameter itself only takes the names in its value set
        final Field name = op.getClass().getDeclaredField("demName");
        name.setAccessible(true);
        name.set(op, demName);
        final Band band = target.getBand(
                op instanceof UpdateGeoRefOp ? UpdateGeoRefOp.LATITUDE_BAND_NAME : "Gamma0_VV");
        assertNotNull("target band", band);
        final float[] pixels = new float[SIZE * SIZE];
        try {
            band.readPixels(0, 0, SIZE, SIZE, pixels);
        } catch (DemReadException first) {
            try {   // the next tile must not go on without the DEM
                band.readPixels(0, 0, SIZE, SIZE, pixels);
                fail("the second tile was computed without the DEM");
            } catch (DemReadException expected) {
                throw first;
            }
        }
        return pixels;
    }

    @Test
    @STTM("SNAP-4411")
    public void testMissingElevationModelIsNamed() throws Exception {
        final File missing = new File("target/missing_dem.tif");
        for (final File external : new File[]{null, missing}) {
            for (final Operator op : operators()) {
                final String name = external == null ? "no such DEM" : missing.getPath();
                try {
                    read(op, external == null ? name : DEM_NAME, external);
                    fail(op.getClass().getSimpleName() + " hid the missing DEM");
                } catch (DemReadException e) {
                    assertTrue(e.getMessage(), e.getMessage().startsWith("Unable to load elevation model '" + name + "'"));
                    assertNotNull(e.getCause());
                }
            }
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testFailedReadAndCancellation() throws Exception {
        for (final Operator op : operators()) {
            failure = new IOException("tile download failed");
            try {
                read(op, DEM_NAME, null);
                fail(op.getClass().getSimpleName() + " hid the DEM failure");
            } catch (OperatorException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("tile download failed"));
            }
        }
        for (final Operator op : operators()) {
            failure = new CancellationException();
            try {
                read(op, DEM_NAME, null);
                fail(op.getClass().getSimpleName() + " hid the cancellation");
            } catch (CancellationException e) {
                assertSame(failure, e);
            }
        }
    }

    /** Pixels without elevation, such as open sea, must be no-data and not the position 0 N, 0 E. */
    @Test(timeout = 60000)
    @STTM("SNAP-4411")
    public void testGeoReferenceWithoutElevation() throws Exception {
        final float[] onLand = read(new UpdateGeoRefOp(), DEM_NAME, null);
        assertEquals(LAT, onLand[SIZE * SIZE / 2 + SIZE / 2], 0.1);

        for (final double none : new double[]{NO_DATA, Double.NaN}) {
            height = none;
            reads.set(0);
            final UpdateGeoRefOp op = new UpdateGeoRefOp();
            final float[] lat = read(op, DEM_NAME, null);
            assertTrue(reads.get() > 0);
            for (final float v : lat) {
                assertEquals(-999f, v, 0f);
            }
            for (final String name : new String[]{UpdateGeoRefOp.LATITUDE_BAND_NAME, UpdateGeoRefOp.LONGITUDE_BAND_NAME}) {
                final Band band = op.getTargetProduct().getBand(name);
                band.readPixels(0, 0, SIZE, SIZE, lat);
                assertEquals(-999f, lat[0], 0f);
                assertTrue(band.isNoDataValueUsed());
                assertEquals(-999, band.getNoDataValue(), 0);
            }
        }
    }

    /** The overlap of the tiles is searched with DEM heights: its no-data value is not one of them. */
    @Test
    @STTM("SNAP-4411")
    public void testFlatteningOverlapSkipsMissingElevation() throws Exception {
        final TerrainFlatteningOp op = new TerrainFlatteningOp();
        read(op, DEM_NAME, null);
        final Method m = TerrainFlatteningOp.class.getDeclaredMethod("computeError", PixelPos.class, GeoPos.class,
                PixelPos.class, org.esa.snap.core.datamodel.GeoCoding.class, double.class, double.class);
        m.setAccessible(true);
        for (final double h : new double[]{100, 0, NO_DATA, Double.NaN}) {
            height = h;
            final double error = (Double) m.invoke(op, new PixelPos(30, 30), new GeoPos(), new PixelPos(),
                    op.getSourceProduct().getSceneGeoCoding(), 30.0, 30.0);
            if (h == NO_DATA || Double.isNaN(h)) {
                assertEquals("no height at " + h, -1, error, 0);
            } else {
                assertTrue("height " + h + " is one: " + error, error >= 0);
            }
        }
    }

    /** At a steep coast the search steps over the shore into the sea: it must step back and find the land position. */
    @Test(timeout = 60000)
    @STTM("SNAP-4411")
    public void testFlatteningOverlapStepsBackFromTheSea() throws Exception {
        final TerrainFlatteningOp op = new TerrainFlatteningOp();
        read(op, DEM_NAME, null);
        final org.esa.snap.core.datamodel.GeoCoding geoCoding = op.getSourceProduct().getSceneGeoCoding();
        terrain = g -> {
            final double x = geoCoding.getPixelPos(g, null).x;
            return x < 40 ? 3000 : x < 50 ? 1000 : NO_DATA;
        };
        final Method m = TerrainFlatteningOp.class.getDeclaredMethod("getTruePixelPos", double.class, double.class,
                PixelPos.class, org.esa.snap.core.datamodel.GeoCoding.class);
        m.setAccessible(true);
        final PixelPos position = new PixelPos();
        assertTrue("found", (Boolean) m.invoke(op, 35.0, 30.0, position, geoCoding));
        assertTrue("on the lower land: " + position, position.x > 40 && position.x < 50);
    }

    /** Operators that read a geocoded SLC tolerate some failures, but must recognise one of the DEM. */
    @Test
    @STTM("SNAP-4411")
    public void testGslcReportsDemFailures() throws Exception {
        final Product scene = scene();
        final GSLCGeocodingOp op = new GSLCGeocodingOp();
        final Method load = GSLCGeocodingOp.class.getDeclaredMethod("getElevationModel");
        load.setAccessible(true);
        set(op, "demName", "no such DEM");
        try {
            load.invoke(op);
            fail("the missing DEM was hidden");
        } catch (InvocationTargetException e) {
            assertTrue(String.valueOf(e.getCause()), e.getCause() instanceof DemReadException);
            assertTrue(e.getCause().getMessage(), e.getCause().getMessage().contains("'no such DEM'"));
        }
        set(op, "demName", DEM_NAME);
        load.invoke(op);
        set(op, "sourceProduct", scene);
        final Method read = GSLCGeocodingOp.class.getDeclaredMethod("readLocalDEM", TileGeoreferencing.class,
                int.class, int.class, int.class, int.class, double[][].class);
        read.setAccessible(true);
        final Object[] args = {new TileGeoreferencing(scene, 0, 0, 4, 4), 1, 1, 2, 2, new double[4][4]};
        assertEquals(true, read.invoke(op, args));
        failure = new CancellationException();
        try {
            read.invoke(op, args);
            fail("the cancellation was hidden");
        } catch (InvocationTargetException e) {
            assertSame(failure, e.getCause());
        }
        failure = new IOException("tile download failed");
        try {
            read.invoke(op, args);
            assumeTrue("DEMFactory.getLocalDEM of this snap-engine still hides read failures", false);
        } catch (InvocationTargetException e) {
            assertTrue(String.valueOf(e.getCause()), e.getCause() instanceof DemReadException);
            assertTrue(e.getCause().getMessage(), e.getCause().getMessage().contains("tile download failed"));
        }
    }

    private static void set(final Operator op, final String name, final Object value) throws Exception {
        final Field f = op.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(op, value);
    }

    /** Beta0 in radar geometry: straight orbit northwards, 700 km up and 400 km west of the scene. */
    private static Product scene() throws Exception {
        final Product p = new Product("scene", "SLC", SIZE, SIZE);
        final ProductData.UTC t0 = AbstractMetadata.parseUTC(T0);
        final double lineTime = 0.03, v = 7000, centre = lineTime * SIZE / 2;
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        abs.setAttributeString(AbstractMetadata.MISSION, "TSX1");
        abs.setAttributeString(AbstractMetadata.PRODUCT_TYPE, "SLC");
        abs.setAttributeString(AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        abs.setAttributeString(AbstractMetadata.PASS, "ASCENDING");
        abs.setAttributeInt(AbstractMetadata.abs_calibration_flag, 1);
        abs.setAttributeInt(AbstractMetadata.srgr_flag, 0);
        abs.setAttributeInt(AbstractMetadata.is_terrain_corrected, 0);
        abs.setAttributeInt(AbstractMetadata.bistatic_correction_applied, 1);
        abs.setAttributeDouble(AbstractMetadata.radar_frequency, 5405);
        abs.setAttributeDouble(AbstractMetadata.range_spacing, 100);
        abs.setAttributeDouble(AbstractMetadata.azimuth_spacing, v * lineTime);
        abs.setAttributeDouble(AbstractMetadata.range_looks, 1);
        abs.setAttributeDouble(AbstractMetadata.azimuth_looks, 1);
        abs.setAttributeDouble(AbstractMetadata.line_time_interval, lineTime);
        abs.setAttributeInt(AbstractMetadata.num_samples_per_line, SIZE);
        abs.setAttributeInt(AbstractMetadata.num_output_lines, SIZE);
        abs.setAttributeUTC(AbstractMetadata.first_line_time, t0);
        abs.setAttributeUTC(AbstractMetadata.last_line_time, new ProductData.UTC(t0.getMJD() + lineTime * (SIZE - 1) / 86400));

        final double lat = Math.toRadians(LAT), lon = Math.toRadians(LON);
        final double[] up = {Math.cos(lat) * Math.cos(lon), Math.cos(lat) * Math.sin(lon), Math.sin(lat)};
        final double[] east = {-Math.sin(lon), Math.cos(lon), 0};
        final double[] north = {-Math.sin(lat) * Math.cos(lon), -Math.sin(lat) * Math.sin(lon), Math.cos(lat)};
        final PosVector p0 = new PosVector();
        GeoUtils.geo2xyzWGS84(LAT, LON, 0, p0);
        final double[] ground = {p0.x, p0.y, p0.z};
        final OrbitStateVector[] orbit = new OrbitStateVector[8];
        for (int k = 0; k < orbit.length; k++) {
            final double dt = 10.0 * (k - 3);
            final double[] s = new double[3];
            for (int c = 0; c < 3; c++) {
                s[c] = ground[c] + 700e3 * up[c] - 400e3 * east[c] + v * (dt - centre) * north[c];
            }
            orbit[k] = new OrbitStateVector(new ProductData.UTC(t0.getMJD() + dt / 86400), s[0], s[1], s[2],
                    v * north[0], v * north[1], v * north[2]);
        }
        AbstractMetadata.setOrbitStateVectors(abs, orbit);
        abs.setAttributeDouble(AbstractMetadata.slant_range_to_first_pixel, Math.hypot(700e3, 400e3) - 100 * SIZE / 2.0);

        // ground range is slant range / sin(incidence); a line is 210 m
        final double dLat = v * lineTime * SIZE / 2 / 111e3;
        final double dLon = 100 * SIZE / 2.0 / (400 / Math.hypot(700, 400)) / (111e3 * Math.cos(lat));
        final TiePointGrid latGrid = new TiePointGrid(OperatorUtils.TPG_LATITUDE, 2, 2, 0, 0, SIZE, SIZE,
                new float[]{(float) (LAT - dLat), (float) (LAT - dLat), (float) (LAT + dLat), (float) (LAT + dLat)});
        final TiePointGrid lonGrid = new TiePointGrid(OperatorUtils.TPG_LONGITUDE, 2, 2, 0, 0, SIZE, SIZE,
                new float[]{(float) (LON - dLon), (float) (LON + dLon), (float) (LON - dLon), (float) (LON + dLon)});
        p.addTiePointGrid(latGrid);
        p.addTiePointGrid(lonGrid);
        p.addTiePointGrid(new TiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE, 2, 2, 0, 0, SIZE, SIZE,
                new float[]{29, 31, 29, 31}));
        p.setSceneGeoCoding(new TiePointGeoCoding(latGrid, lonGrid));

        final Band band = new Band("Beta0_VV", ProductData.TYPE_FLOAT32, SIZE, SIZE);
        band.setUnit(Unit.INTENSITY);
        final float[] ones = new float[SIZE * SIZE];
        java.util.Arrays.fill(ones, 1);
        band.setRasterData(ProductData.createInstance(ones));
        p.addBand(band);
        return p;
    }

    /** A global DEM whose reads can be made to fail. */
    private final class TestDem implements InvocationHandler {
        final ElevationModelDescriptor descriptor = proxy(ElevationModelDescriptor.class);
        final ElevationModel model = proxy(ElevationModel.class);

        private <T> T proxy(final Class<T> type) {
            return type.cast(Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{type}, this));
        }

        @Override
        public Object invoke(final Object proxy, final Method m, final Object[] args) throws Throwable {
            switch (m.getName()) {
                case "createDem": return model;
                case "getDescriptor": return descriptor;
                case "getName": return DEM_NAME;
                case "getNoDataValue": return (float) NO_DATA;
                case "getTileWidthInDegrees": return 1;
                case "getTileWidth": case "getTileHeight": return PIXELS_PER_DEGREE;
                case "getNumXTiles": return 360;
                case "getNumYTiles": return 180;
                case "getRasterWidth": return 360 * PIXELS_PER_DEGREE;
                case "getRasterHeight": return 180 * PIXELS_PER_DEGREE;
                case "canBeDownloaded": return false;
                case "getResampling": return Resampling.BILINEAR_INTERPOLATION;
                case "getIndex": {
                    final GeoPos g = (GeoPos) args[0];
                    return new PixelPos((g.lon + 180) * PIXELS_PER_DEGREE, (90 - g.lat) * PIXELS_PER_DEGREE);
                }
                case "getGeoPos": {
                    final PixelPos p = (PixelPos) args[0];
                    return new GeoPos(90 - p.y / PIXELS_PER_DEGREE, p.x / PIXELS_PER_DEGREE - 180);
                }
                case "getElevation": case "getSample": {
                    reads.incrementAndGet();
                    if (failure != null) {
                        throw failure;
                    }
                    return terrain != null && args[0] instanceof GeoPos
                            ? terrain.applyAsDouble((GeoPos) args[0]) : height;
                }
                case "equals": return proxy == args[0];
                case "hashCode": return System.identityHashCode(proxy);
                case "toString": return DEM_NAME;
                default: return null;
            }
        }
    }
}
