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
package eu.esa.sar.insar.gpf.coregistration;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.test.ProcessorTest;
import org.esa.snap.engine_utilities.datamodel.PosVector;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.dem.dataio.FileElevationModel;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.geotools.geometry.DirectPosition2D;
import org.geotools.referencing.CRS;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.opengis.referencing.crs.CoordinateReferenceSystem;

import java.awt.Rectangle;
import java.io.File;
import java.util.Arrays;
import java.util.function.ToDoubleFunction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit test for DEMAssistedCoregistrationOp.
 */
public class TestDEMAssistedCoregistrationOp extends ProcessorTest {

    private final static OperatorSpi spi = new DEMAssistedCoregistrationOp.Spi();

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void testSpiCreatesOperator() {
        final DEMAssistedCoregistrationOp op = (DEMAssistedCoregistrationOp) spi.createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = DEMAssistedCoregistrationOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("DEM-Assisted-Coregistration", md.alias());
    }

    @Test
    public void testDEMAssistedCoregistration() throws Exception {

        final DEMAssistedCoregistrationOp op = (DEMAssistedCoregistrationOp) spi.createOperator();
        assertNotNull(op);

        int refW = 30, refH = 30;
        final Product refProduct = createTestProduct(refW, refH);
        final Product secProduct1 = createTestProduct(refW+10, refH+10);

        op.setSourceProducts(refProduct, secProduct1);
        op.setParameter("resamplingType", ResamplingFactory.BICUBIC_INTERPOLATION_NAME);

        // get targetProduct gets initialize to be executed
        final Product targetProduct = op.getTargetProduct();
        assertNotNull(targetProduct);
        assertEquals("getSceneRasterWidth", 30, targetProduct.getSceneRasterWidth());
        assertEquals("getSceneRasterHeight", 30, targetProduct.getSceneRasterHeight());

        final Band band = targetProduct.getBandAt(0);
        assertNotNull(band);

        // readPixels gets computeTiles to be executed
        float[] pixels = new float[refW*refH];
        band.readPixels(0, 0, refW, refH, pixels, ProgressMonitor.NULL);

        assertEquals("pixels[0]", 1.5f, pixels[0], 0.0001f);
        assertEquals("pixels[10]", 11.5f, pixels[10], 0.0001f);
        assertEquals("pixels[100]", 101.5f, pixels[100], 0.0001f);
    }

    private static Product createTestProduct(final int w, final int h) {

        Product product = TestUtils.createProduct("ASA_IMP_1P", w, h);
        MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        absRoot.setAttributeDouble(AbstractMetadata.radar_frequency, 0.05623564240544047);
        absRoot.setAttributeDouble(AbstractMetadata.first_line_time, 1551.8375983581714);
        absRoot.setAttributeDouble(AbstractMetadata.last_line_time, 1551.8376221729052);
        absRoot.setAttributeDouble(AbstractMetadata.line_time_interval, 7.004336006944444E-9);
        absRoot.setAttributeDouble(AbstractMetadata.slant_range_to_first_pixel, 841839.6713948989);

        absRoot.setAttributeDouble(AbstractMetadata.range_spacing, 7.80397367);
        absRoot.setAttributeDouble(AbstractMetadata.azimuth_spacing, 4.04733086);

        TestUtils.createBand(product, "amplitude", ProductData.TYPE_FLOAT32, Unit.AMPLITUDE, w, h, true);
        return product;
    }

    private static final int SIZE = 200;
    /** The first line and sample need a DEM cell before the image, which SARPosition does not give. */
    private static final double EDGE = 0.06;

    /**
     * A scene on a 3000 m plateau lies about 5 km further from the satellite than the tie points at height 0
     * say. The tile is 0.4 km wide, so an extension of 50 % of its size never reached the terrain that is
     * in it, and the secondary was left empty without a word.
     */
    @Test
    public void testHighTerrainIsFilled() throws Exception {
        assertEquals(1.0, filledShare(3000, 50), EDGE);
        assertEquals("the extension is a margin only", 1.0, filledShare(3000, 0), EDGE);
    }

    @Test
    public void testLowTerrainIsFilled() throws Exception {
        assertEquals(1.0, filledShare(10, 50), EDGE);
    }

    /**
     * In a polar stereographic DEM (ArcticDEM, REMA) the north-west corner of a tile need not have the smallest
     * indices. Taking two corners for the extent gave a rectangle of negative size and an empty secondary.
     */
    @Test
    public void testDemInPolarProjection() throws Exception {
        for (double height : new double[]{10, 3000}) {
            final File dem = createDem(height, "EPSG:3413", 40, SyntheticScene.groundPoint(SIZE / 2.0, SIZE / 2.0 * SyntheticScene.LINE_TIME));
            assertEquals("at " + height + " m", 1.0, filledShare(coregister(50, dem, scene(0), scene(0)), "_sec1"), EDGE);
        }
    }

    /** The scene straddles the 180 degree meridian: the DEM area must not run around the globe. */
    @Test(timeout = 60000)
    public void testSceneAcrossTheAntimeridian() throws Exception {
        final double[] centre = SyntheticScene.groundPoint(SIZE / 2.0, SIZE / 2.0 * SyntheticScene.LINE_TIME);
        final double meridian = 180 - centre[1];
        final File dem = createDem(500, null, 1.0 / 3600, new double[]{centre[0], 180});
        assertEquals(1.0, filledShare(coregister(50, dem, scene(meridian), scene(meridian)), "_sec1"), EDGE);
    }

    /** What is read of the DEM to find the scene's height range is the footprint, not half a scene more. */
    @Test
    public void testDemAreaWithoutExtension() throws Exception {
        final int size = 20000;
        final Product product = SyntheticScene.create(size, size, SyntheticScene.LINE_TIME);
        final DEMAssistedCoregistrationOp.Metadata metadata = new DEMAssistedCoregistrationOp.Metadata();
        DEMAssistedCoregistrationOp.getProductMetadata(product, metadata);
        final double[] centre = SyntheticScene.groundPoint(size / 2.0, size / 2.0 * SyntheticScene.LINE_TIME);
        final FileElevationModel dem = new FileElevationModel(createDem(0, null, 1.0 / 900, centre),
                ResamplingFactory.BILINEAR_INTERPOLATION_NAME, -32768.0, false);
        try {
            final Rectangle area = DEMAssistedCoregistrationOp.getDEMRectangle(dem, product.getSceneGeoCoding(), metadata,
                    0, 0, size, size, new double[]{0}, 0);
            final double[] first = SyntheticScene.groundPoint(0, 0);
            final double[] last = SyntheticScene.groundPoint(0, size * SyntheticScene.LINE_TIME);
            final double cells = (last[0] - first[0]) * 900;
            assertEquals(cells + 10, area.height, 0.05 * cells);
            final Rectangle extended = DEMAssistedCoregistrationOp.getDEMRectangle(dem, product.getSceneGeoCoding(), metadata,
                    0, 0, size, size, new double[]{0}, 50);
            assertEquals(2 * cells + 10, extended.height, 0.1 * cells);
        } finally {
            dem.dispose();
        }
    }

    /**
     * Terrain that rises and falls by 400 m along the track, seen from two orbits 3 km apart. Both orbits are
     * circles in the plane y = 0, so the line and the range of a ground point have a closed form.
     */
    @Test
    public void testPositionsOverRelief() throws Exception {
        final double[] centre = SyntheticScene.groundPoint(SIZE / 2.0, SIZE / 2.0 * SyntheticScene.LINE_TIME);
        checkPositionsOverRelief(createDem(TestDEMAssistedCoregistrationOp::relief, null, 1.0 / 3600, centre));
        checkPositionsOverRelief(createDem(TestDEMAssistedCoregistrationOp::relief, "EPSG:32631", 30, centre));
    }

    private static double relief(final GeoPos geoPos) {
        return 1000 + 200 * Math.sin(geoPos.lat * 111000 / 200);
    }

    private void checkPositionsOverRelief(final File demFile) throws Exception {
        final double higher = 3000;
        final Product secondary = SyntheticScene.create(SIZE, SIZE, SyntheticScene.LINE_TIME, 0, higher);
        // so that a point in the middle of the reference image is in the middle of the secondary
        final double range = SyntheticScene.NEAR_RANGE + SIZE / 2.0, geocentric = 6373900 + 1000;
        final double cosine = (SyntheticScene.ORBIT_RADIUS * SyntheticScene.ORBIT_RADIUS + range * range - geocentric * geocentric)
                / (2 * SyntheticScene.ORBIT_RADIUS * range);
        final double secondaryNear = Math.sqrt(range * range + higher * higher + 2 * range * higher * cosine) - SIZE / 2.0;
        AbstractMetadata.getAbstractedMetadata(secondary)
                .setAttributeDouble(AbstractMetadata.slant_range_to_first_pixel, secondaryNear);
        final Band columns = TestUtils.createBand(secondary, "amplitude", ProductData.TYPE_FLOAT32, Unit.AMPLITUDE, SIZE, SIZE, true);
        final float[] values = new float[SIZE * SIZE];
        for (int i = 0; i < values.length; i++) {
            values[i] = 1000 + i % SIZE;
        }
        columns.setData(ProductData.createInstance(values));

        final Product target = coregister(50, demFile, scene(0), secondary);
        float[] found = null;
        for (Band band : target.getBands()) {
            if (band.getName().contains("_sec1")) {
                found = new float[SIZE * SIZE];
                band.readPixels(0, 0, SIZE, SIZE, found, ProgressMonitor.NULL);
            }
        }

        final FileElevationModel dem = new FileElevationModel(demFile, ResamplingFactory.BILINEAR_INTERPOLATION_NAME, -32768.0);
        final PosVector p = new PosVector();
        int checked = 0;
        double lowest = Double.MAX_VALUE, highest = -Double.MAX_VALUE;
        try {
            for (int row = 0; row < dem.getHeight(); row++) {
                for (int column = 0; column < dem.getWidth(); column++) {
                    final GeoPos geoPos = dem.getGeoPos(new PixelPos(column, row));
                    GeoUtils.geo2xyzWGS84(geoPos.lat, geoPos.lon, dem.getElevation(geoPos), p);
                    final double inPlane = Math.hypot(p.x, p.z);
                    final double line = (Math.atan2(p.z, p.x) - SyntheticScene.START_LATITUDE)
                            / SyntheticScene.ANGULAR_RATE / SyntheticScene.LINE_TIME;
                    final double pixel = Math.hypot(inPlane - SyntheticScene.ORBIT_RADIUS, p.y) - SyntheticScene.NEAR_RANGE;
                    final double inSecondary = Math.hypot(inPlane - SyntheticScene.ORBIT_RADIUS - higher, p.y) - secondaryNear;
                    final int x = (int) Math.round(pixel), y = (int) Math.round(line);
                    if (y < 10 || y > SIZE - 10 || x < 10 || x > SIZE - 10 || inSecondary < 3 || inSecondary > SIZE - 3) {
                        continue;
                    }
                    final double shift = inSecondary - pixel;
                    assertEquals("shift at " + x + ", " + y, shift, found[y * SIZE + x] - 1000 - x, 0.15);
                    lowest = Math.min(lowest, shift);
                    highest = Math.max(highest, shift);
                    checked++;
                }
            }
        } finally {
            dem.dispose();
        }
        assertTrue(checked + " points", checked > 100);
        assertTrue("the terrain moves the image by " + (highest - lowest), highest - lowest > 1);
    }

    /** Voids that the no-data parameter does not name must not count as terrain 32 km below the ground. */
    @Test
    public void testHeightRangeIgnoresUndeclaredVoids() throws Exception {
        final double[] centre = SyntheticScene.groundPoint(SIZE / 2.0, SIZE / 2.0 * SyntheticScene.LINE_TIME);
        final File dem = createDem(g -> g.lat > centre[0] ? 500.0 : -32768.0, null, 1.0 / 3600, centre);
        final DEMAssistedCoregistrationOp op = createOp(50, dem, scene(0), scene(0));
        op.setParameter("externalDEMNoDataValue", 0.0);
        countNonZero(op.getTargetProduct().getBandAt(1));
        final double[] range = op.getHeightRange(new Rectangle(100, 100, 700, 700), null);
        assertTrue("lowest " + range[0], range[0] > -1000);
        assertTrue("highest " + range[1], range[1] > 400 && range[1] < 1000);
    }

    private static Product scene(final double meridian) throws Exception {
        final Product product = SyntheticScene.create(SIZE, SIZE, SyntheticScene.LINE_TIME, meridian);
        TestUtils.createBand(product, "amplitude", ProductData.TYPE_FLOAT32, Unit.AMPLITUDE, SIZE, SIZE, true);
        return product;
    }

    /** One secondary that does not see the tile must not empty the secondaries after it. */
    @Test
    public void testSecondaryElsewhereDoesNotEmptyTheOthers() throws Exception {
        final Product elsewhere = amplitudeScene(SIZE, SIZE, SyntheticScene.LINE_TIME);
        AbstractMetadata.getAbstractedMetadata(elsewhere)
                .setAttributeDouble(AbstractMetadata.slant_range_to_first_pixel, SyntheticScene.NEAR_RANGE + 50000);
        final Product target = coregister(50, 100, amplitudeScene(SIZE, SIZE, SyntheticScene.LINE_TIME), elsewhere, amplitudeScene(SIZE, SIZE, SyntheticScene.LINE_TIME));
        int filled = 0;
        for (Band band : target.getBands()) {
            if (band.getName().contains("_sec2")) {
                filled += countNonZero(band);
            }
        }
        assertEquals(1.0, filled / (double) (SIZE * SIZE), EDGE);
    }

    /**
     * Readers of amplitude and phase products offer i and q as virtual bands. A phase cannot be resampled:
     * the stack needs i and q, as CreateStack writes them.
     */
    @Test
    public void testVirtualComplexBandsAreStacked() throws Exception {
        final Product target = coregister(50, 100, withVirtualComplexBands(amplitudeScene(SIZE, SIZE, SyntheticScene.LINE_TIME)),
                withVirtualComplexBands(amplitudeScene(SIZE, SIZE, SyntheticScene.LINE_TIME)));
        int real = 0, imaginary = 0;
        for (Band band : target.getBands()) {
            assertNotEquals("phase band " + band.getName(), Unit.PHASE, band.getUnit());
            if (Unit.REAL.equals(band.getUnit()) || Unit.IMAGINARY.equals(band.getUnit())) {
                assertFalse(band.getName(), band instanceof VirtualBand);
                assertTrue(band.getName(), countNonZero(band) > (1 - EDGE) * SIZE * SIZE);
                if (Unit.REAL.equals(band.getUnit())) real++; else imaginary++;
            }
        }
        assertEquals(2, real);
        assertEquals(2, imaginary);
    }

    private static Product withVirtualComplexBands(final Product product) {
        product.getBand("amplitude").setName("Amplitude_VV");
        final Band phase = TestUtils.createBand(product, "Phase_VV", ProductData.TYPE_FLOAT32, Unit.PHASE, SIZE, SIZE, true);
        final float[] constant = new float[SIZE * SIZE];
        Arrays.fill(constant, 0.7f);
        phase.setData(ProductData.createInstance(constant));
        final Band i = new VirtualBand("i_VV", ProductData.TYPE_FLOAT32, SIZE, SIZE, "Amplitude_VV * cos(Phase_VV)");
        i.setUnit(Unit.REAL);
        product.addBand(i);
        final Band q = new VirtualBand("q_VV", ProductData.TYPE_FLOAT32, SIZE, SIZE, "Amplitude_VV * sin(Phase_VV)");
        q.setUnit(Unit.IMAGINARY);
        product.addBand(q);
        return product;
    }

    private static Product amplitudeScene(final int w, final int h, final double lineTime) throws Exception {
        final Product product = SyntheticScene.create(w, h, lineTime);
        TestUtils.createBand(product, "amplitude", ProductData.TYPE_FLOAT32, Unit.AMPLITUDE, w, h, true);
        return product;
    }

    private double filledShare(final double height, final int tileExtension) throws Exception {
        return filledShare(coregister(tileExtension, height, amplitudeScene(SIZE, SIZE, SyntheticScene.LINE_TIME),
                amplitudeScene(SIZE, SIZE, SyntheticScene.LINE_TIME)), "_sec1");
    }

    private static double filledShare(final Product target, final String tag) throws Exception {
        for (Band band : target.getBands()) {
            if (band.getName().contains(tag)) {
                return countNonZero(band) / (double) (SIZE * SIZE);
            }
        }
        throw new AssertionError("no secondary band");
    }

    private static int countNonZero(final Band band) throws Exception {
        final float[] pixels = new float[SIZE * SIZE];
        band.readPixels(0, 0, SIZE, SIZE, pixels, ProgressMonitor.NULL);
        int count = 0;
        for (float pixel : pixels) {
            if (pixel != 0) count++;
        }
        return count;
    }

    private Product coregister(final int tileExtension, final double height, final Product... sources) throws Exception {
        final double[] centre = SyntheticScene.groundPoint(SIZE / 2.0, SIZE / 2.0 * SyntheticScene.LINE_TIME);
        return coregister(tileExtension, createDem(height, null, 1.0 / 3600, centre), sources);
    }

    private Product coregister(final int tileExtension, final File dem, final Product... sources) {
        return createOp(tileExtension, dem, sources).getTargetProduct();
    }

    private static DEMAssistedCoregistrationOp createOp(final int tileExtension, final File dem, final Product... sources) {
        final DEMAssistedCoregistrationOp op = (DEMAssistedCoregistrationOp) spi.createOperator();
        op.setSourceProducts(sources);
        op.setParameter("resamplingType", ResamplingFactory.BILINEAR_INTERPOLATION_NAME);
        op.setParameter("externalDEMFile", dem);
        op.setParameter("externalDEMNoDataValue", -32768.0);
        op.setParameter("tileExtensionPercent", tileExtension);
        return op;
    }

    private File createDem(final double height, final String crs, final double step, final double[] centre) throws Exception {
        return createDem(geoPos -> height, crs, step, centre);
    }

    /**
     * @param height of a place
     * @param crs    null for latitude and longitude
     * @param step   of the grid, in units of the CRS
     * @param centre latitude and longitude
     */
    private File createDem(final ToDoubleFunction<GeoPos> height, final String crs, final double step, final double[] centre) throws Exception {
        final int size = 900;
        final Product dem = new Product("dem", "dem", size, size);
        final CoordinateReferenceSystem target = crs == null ? DefaultGeographicCRS.WGS84 : CRS.decode(crs, true);
        final DirectPosition2D c = new DirectPosition2D();
        CRS.findMathTransform(DefaultGeographicCRS.WGS84, target, true).transform(new DirectPosition2D(centre[1], centre[0]), c);
        dem.setSceneGeoCoding(new CrsGeoCoding(target, size, size, c.x - size * step / 2, c.y + size * step / 2, step, step));
        final Band band = dem.addBand("elevation", ProductData.TYPE_FLOAT32);
        final float[] heights = new float[size * size];
        for (int i = 0; i < heights.length; i++) {
            heights[i] = (float) height.applyAsDouble(
                    dem.getSceneGeoCoding().getGeoPos(new PixelPos(i % size + 0.5, i / size + 0.5), null));
        }
        band.setData(ProductData.createInstance(heights));
        final File file = new File(folder.newFolder(), "dem.dim");
        ProductIO.writeProduct(dem, file, "BEAM-DIMAP", false);
        dem.dispose();
        return file;
    }
}
