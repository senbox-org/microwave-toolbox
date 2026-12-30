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
package eu.esa.sar.fex.gpf.oceantools;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.fex.gpf.NullParameter;
import eu.esa.sar.fex.gpf.oceantools.bathymetry.SimulatedSwell;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.geotools.referencing.CRS;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tests for {@link BathymetryRetrievalOp} on simulated scenes, {@code docs/SAR-Bathymetry-Op-Spec.md} §7. The tests
 * with real scenes need external data and are not run here.
 * <p>
 * The scenes have an exact {@link CrsGeoCoding}: the tie-point geocoding of {@code TestUtils.createProduct} spans
 * about 150 km whatever the raster size, and its pixels are longer than the waves.
 */
public class TestBathymetryRetrievalOp {

    private static final int ZONE = 420; // width of the deep and of the shallow part, pixels
    private static final int WIDTH = 2 * ZONE;
    private static final int HEIGHT = 400;

    @Test
    public void testSpiCreatesOperator() {
        assertNotNull(new BathymetryRetrievalOp.Spi().createOperator());
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = BathymetryRetrievalOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("SAR-Bathymetry", md.alias());
    }

    @Test
    public void testDefaultsRecoverDepth() throws Exception {
        final int zone = 800, height = 700;
        final Product product = createScene(new SimulatedSwell(1, 15.0, 0.25), zone, height, 10.0, 20.0);
        final BathymetryRetrievalOp op = new BathymetryRetrievalOp();
        op.setSourceProduct(product);
        op.setParameter("coastalMaskBandName", "coastal_mask");
        op.setParameter("deepWaterRegionBandName", "deep");
        final Product target = op.getTargetProduct();
        final float[] depth = readAll(target.getBand(BathymetryRetrievalOp.BATHYMETRY_BAND_NAME));
        final float[] quality = readAll(target.getBand(BathymetryRetrievalOp.BATHYMETRY_QUALITY_BAND_NAME));
        final int shallow = height / 2 * 2 * zone + zone + 500;
        assertEquals(20.0, depth[shallow], 4.0);
        assertTrue("quality " + quality[shallow], quality[shallow] > 0.0f && quality[shallow] <= 1.0f);
        assertTrue("deep water: " + depth[height / 2 * 2 * zone + 250], Float.isNaN(depth[height / 2 * 2 * zone + 250]));
    }

    /** Smaller tiles for a shorter swell, as the other tests use them. */
    @Test
    public void testDepthsAndDeepWater() throws Exception {
        for (final double expected : new double[]{8.0, 15.0}) {
            final Product target = createOp(createScene(swell(), ZONE, HEIGHT, 10.0, expected)).getTargetProduct();
            final float[] depth = readAll(target.getBand(BathymetryRetrievalOp.BATHYMETRY_BAND_NAME));
            assertEquals(expected, depth[center(ZONE + 250)], 0.2 * expected);
            for (int x = 70; x < ZONE - 150; x += 10) {
                assertTrue("deep water at " + x + ": " + depth[center(x)], Float.isNaN(depth[center(x)]));
            }
        }
    }

    /** The period is reported and compared, but does not change the depths. */
    @Test
    public void testWavePeriodCheck() throws Exception {
        final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 12.0);
        final Product unchecked = createOp(product).getTargetProduct();
        final BathymetryRetrievalOp op = createOp(product);
        op.setParameter("wavePeriodCheck", 12.0);
        final Product target = op.getTargetProduct();
        assertEquals(readAll(unchecked.getBand("bathymetry"))[center(ZONE + 250)],
                readAll(target.getBand("bathymetry"))[center(ZONE + 250)], 0.0f);
        final MetadataElement root = target.getMetadataRoot();
        assertEquals(10.0, Double.parseDouble(root.getAttributeString("wave_period")), 0.6);
        assertEquals("12.0", root.getAttributeString("wave_period_check"));
        assertEquals(-16.7, Double.parseDouble(root.getAttributeString("wave_period_difference_percent")), 5.0);
        assertNull(unchecked.getMetadataRoot().getAttribute("wave_period_check"));

        assertEquals(1, getWarnings("Wave Period Check is", createOp(product, 12.0)).size());
        assertTrue(getWarnings("Wave Period Check is", createOp(product, 10.0)).isEmpty());
    }

    /** Wind streaks offshore are stronger than the swell, but longer than any swell. The swell is still found. */
    @Test
    public void testWindStreaksInDeepWater() throws Exception {
        for (double direction : new double[]{0.4, 2.0}) {
            final Product product = createScene(SimulatedSwell.broad(7, 8.5, 0.3), 600, 600, 10.0, 12.0);
            final float[] intensity = (float[]) product.getBand("Sigma0_VV").getData().getElems();
            final float[] streaks = new float[intensity.length];
            Arrays.fill(streaks, 1.0f);
            SimulatedSwell.addStreaks(streaks, 1200, 10.0, 400.0, 0.5, direction);
            for (int i = 0; i < intensity.length; i++) {
                intensity[i] *= i % 1200 < 600 ? streaks[i] : 1.0f;
            }
            final Product target = createOp(product).getTargetProduct();
            final float[] depth = readAll(target.getBand("bathymetry"));
            assertTrue("direction " + direction, target.getMetadataRoot().containsAttribute("wave_period"));
            assertEquals(8.5, Double.parseDouble(target.getMetadataRoot().getAttributeString("wave_period")), 0.5);
            assertEquals("direction " + direction, 12.0, depth[300 * 1200 + 900], 2.5);
        }
    }

    /** The template reaches beyond Max Wavelength, so the depths do not need the period. */
    @Test
    public void testSwellLongerThanMaxWavelength() throws Exception {
        final BathymetryRetrievalOp op = createOp(createScene(swell(), ZONE, HEIGHT, 10.0, 12.0));
        op.setParameter("maxWavelength", 130.0);
        final Product target = op.getTargetProduct();
        assertEquals(12.0, readAll(target.getBand("bathymetry"))[center(ZONE + 250)], 3.0);
        assertFalse(target.getMetadataRoot().containsAttribute("wave_period"));

        // it may also be something else than swell, and a period that fits other waves shows that
        for (double period : new double[]{8.0, 10.0}) {
            final BathymetryRetrievalOp checked = createOp(createScene(swell(), ZONE, HEIGHT, 10.0, 12.0));
            checked.setParameter("maxWavelength", 130.0);
            checked.setParameter("wavePeriodCheck", period);
            final List<String> warnings = getWarnings("wind streaks", checked.getTargetProduct());
            assertEquals(1, warnings.size());
            assertEquals(period == 8.0, warnings.get(0).contains("does not fit"));
        }
    }

    @Test
    public void testSceneWithoutSwell() throws Exception {
        assertFails("no swell", createOp(createScene(new SimulatedSwell(5, 10.0, 0.0), ZONE, HEIGHT, 10.0, 15.0)));
    }

    /** Bright land and undeclared NaN do not disturb the depths of the water. */
    @Test
    public void testLandAndNaN() throws Exception {
        final Product product = createScene(swell(), ZONE, HEIGHT + 100, 10.0, 12.0);
        final float[] intensity = (float[]) product.getBand("Sigma0_VV").getData().getElems();
        final float[] mask = (float[]) product.getBand("coastal_mask").getData().getElems();
        final float[] deep = (float[]) product.getBand("deep").getData().getElems();
        for (int i = 0; i < intensity.length; i++) {
            if (i / WIDTH >= HEIGHT) {
                intensity[i] = 5.0f; // 20 dB above the sea
                mask[i] = 0.0f;
                deep[i] = 0.0f;
            } else if (i % 997 == 0) {
                intensity[i] = Float.NaN;
            }
        }
        final float[] depth = readAll(createOp(product).getTargetProduct().getBand("bathymetry"));
        assertEquals(12.0, depth[center(ZONE + 250)], 2.5);
        assertEquals(12.0, depth[(HEIGHT - 60) * WIDTH + ZONE + 250], 3.0);
        for (int i = HEIGHT * WIDTH; i < depth.length; i++) {
            assertTrue("land", Float.isNaN(depth[i]));
        }
    }

    /** A band in dB gives the same depths as the linear band. */
    @Test
    public void testDecibelBand() throws Exception {
        final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 12.0);
        final float expected = readAll(createOp(product).getTargetProduct().getBand("bathymetry"))[center(ZONE + 250)];
        final float[] db = ((float[]) product.getBand("Sigma0_VV").getData().getElems()).clone();
        for (int i = 0; i < db.length; i++) {
            db[i] = (float) (10.0 * Math.log10(db[i]));
        }
        addBand(product, "Sigma0_VV_db", Unit.INTENSITY_DB, db);
        final BathymetryRetrievalOp op = createOp(product);
        op.setParameter("sourceBandName", "Sigma0_VV_db");
        assertEquals(expected, readAll(op.getTargetProduct().getBand("bathymetry"))[center(ZONE + 250)], 0.0f);
    }

    /** Pixels much finer than the waves are averaged first. */
    @Test
    public void testFinePixels() throws Exception {
        final int zone = 3 * ZONE, height = 3 * HEIGHT;
        final BathymetryRetrievalOp op = createOp(createScene(swell(), zone, height, 10.0 / 3.0, 12.0));
        op.setParameter("minWavelength", 70.0); // 2 x 2 pixels are averaged
        assertEquals(12.0, readAll(op.getTargetProduct().getBand("bathymetry"))[height / 2 * 2 * zone + zone + 750], 2.5);
    }

    @Test
    public void testNearestInterpolationAndNoQuality() throws Exception {
        final BathymetryRetrievalOp op = createOp(createScene(swell(), ZONE, HEIGHT, 10.0, 12.0));
        op.setParameter("interpolationMethod", "nearest");
        op.setParameter("outputQuality", false);
        final Product target = op.getTargetProduct();
        assertEquals(12.0, readAll(target.getBand("bathymetry"))[center(ZONE + 250)], 2.5);
        assertNull(target.getBand(BathymetryRetrievalOp.BATHYMETRY_QUALITY_BAND_NAME));
    }

    @Test
    public void testBothMasksAreRequired() throws Exception {
        final Product product = createScene(new SimulatedSwell(1, 10.0, 0.0), 32, 32, 10.0, 15.0);
        for (final String name : new String[]{"coastalMaskBandName", "deepWaterRegionBandName"}) {
            final String label = name.startsWith("coastal") ? "Coastal Mask Band" : "Deep Water Region Band";
            BathymetryRetrievalOp op = createOp(product);
            op.setParameter(name, "");
            assertFails(label, op);
            op = createOp(product);
            NullParameter.set(op, name); // what the parameter dialogs hand over for an empty field
            assertFails(label, op);
        }
    }

    @Test
    public void testRejectsInvalidParameters() throws Exception {
        final Product product = createScene(new SimulatedSwell(1, 10.0, 0.0), 32, 32, 10.0, 15.0);
        final Object[][] cases = {{"wavePeriodCheck", 0.0, "Wave Period Check"}, {"tileSize", 0.0, "Tile Size"},
                {"maxWavelength", 500.0, "Tile Size"}, {"minWavelength", 15.0, "Min Wavelength"},
                {"minWavelength", 900.0, "Min Wavelength"}, {"minWavelength", 399.0, "Min Wavelength"},
                {"depthMax", 3.0, "Depth Max"}, {"depthMax", 150.0, "Depth Max"}, {"tileOverlap", 0.95, "Tile Overlap"},
                {"deepWaterRegionBandName", "coastal_mask", "same band"}, {"sourceBandName", "deep", "amplitude or intensity"}};
        for (final Object[] c : cases) {
            final BathymetryRetrievalOp op = createOp(product);
            try {
                op.setParameter((String) c[0], c[1]); // checks the interval, if there is one
            } catch (OperatorException e) {
                assertTrue(e.getMessage(), e.getMessage().contains((String) c[2]));
                continue;
            }
            assertFails((String) c[2], op);
        }
    }

    /** Without enough tiles there is nothing to average. */
    @Test
    public void testMaskThatIsTooSmall() throws Exception {
        final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 12.0);
        final float[] mask = (float[]) product.getBand("coastal_mask").getData().getElems();
        for (int i = 0; i < mask.length; i++) {
            mask[i] = i % WIDTH >= ZONE && i % WIDTH < ZONE + 100 ? 1.0f : 0.0f;
        }
        assertFails("Coastal Mask Band is too small", createOp(product));
    }

    /** Four tiles that overlap by 75 % are not enough to average the speckle. */
    @Test
    public void testFewTilesOfWater() throws Exception {
        final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 12.0);
        keep(product, "coastal_mask", 512, 96, 160, 160);
        assertFails("Coastal Mask Band is too small", createOp(product));
    }

    @Test
    public void testSceneSmallerThanTile() throws Exception {
        assertFails("Deep Water Region Band is too small", createOp(createScene(swell(), 60, 100, 10.0, 12.0)));
    }

    /** The area is large enough, but it has no image. */
    @Test
    public void testZeroFillIsNoData() throws Exception {
        final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 12.0);
        final float[] intensity = (float[]) product.getBand("Sigma0_VV").getData().getElems();
        for (int i = 0; i < intensity.length; i++) {
            intensity[i] = i % 7 == 0 || i % 7 == 3 ? 0.0f : intensity[i];
        }
        assertFails("no data", createOp(product));
    }

    /** Without waves there is no depth, and the pixels do not get that of a tile farther away. */
    @Test
    public void testShelteredWater() throws Exception {
        final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 500.0);
        final Product calm = createScene(new SimulatedSwell(8, 10.0, 0.0), ZONE, HEIGHT, 10.0, 12.0);
        final float[] intensity = (float[]) product.getBand("Sigma0_VV").getData().getElems();
        final float[] calmIntensity = (float[]) calm.getBand("Sigma0_VV").getData().getElems();
        for (int i = 0; i < intensity.length; i++) {
            intensity[i] = i % WIDTH >= ZONE ? calmIntensity[i] : intensity[i];
        }
        assertFails("Band, 0 tiles are deeper than Depth Max", createOp(product));
        assertFails("no visible swell", createOp(product));
    }

    /** Two separate polygons, and no usable image in the second one. The mask is large enough. */
    @Test
    public void testNoImageInSeparateMask() throws Exception {
        for (float fill : new float[]{0.0f, Float.NaN, 0.001f}) {
            final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 12.0);
            separateMasks(product);
            fill(product, ZONE, WIDTH, fill);
            assertFails("no data in the area of the Coastal Mask Band", createOp(product));
        }
        final Product mostly = createScene(swell(), ZONE, HEIGHT, 10.0, 12.0);
        separateMasks(mostly);
        fill(mostly, ZONE + 140, WIDTH, 0.0f);
        assertFails("no data in the area of the Coastal Mask Band", createOp(mostly));
    }

    /** The second run of an operator does not use the counts of the first one. */
    @Test
    public void testNoImageInSecondRun() throws Exception {
        final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 12.0);
        final BathymetryRetrievalOp op = createOp(product);
        readAll(op.getTargetProduct().getBand("bathymetry"));
        fill(product, 0, ZONE, 0.0f);
        op.update();
        assertFails("no data in the area of the Deep Water Region Band", op);
    }

    /** Pixels without a depth look the same, whatever the reason is. The metadata and the log tell. */
    @Test
    public void testSwellMissingInPartOfTheWater() throws Exception {
        final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 12.0);
        separateMasks(product);
        final Product good = createOp(product).getTargetProduct();
        assertTrue(getWarnings("no clear swell", good).isEmpty());
        assertEquals(100.0, good.getMetadataRoot().getAttributeDouble("coastal_tiles_with_depth_percent"), 1.0);
        assertEquals(0.0, good.getMetadataRoot().getAttributeDouble("coastal_tiles_too_deep_percent"), 1.0);
        assertEquals(0.0, good.getMetadataRoot().getAttributeDouble("coastal_tiles_unclear_percent"), 1.0);

        final Product calm = createScene(new SimulatedSwell(8, 10.0, 0.0), ZONE, HEIGHT, 10.0, 12.0);
        final float[] intensity = (float[]) product.getBand("Sigma0_VV").getData().getElems();
        final float[] calmIntensity = (float[]) calm.getBand("Sigma0_VV").getData().getElems();
        for (int i = 0; i < intensity.length; i++) {
            intensity[i] = i % WIDTH >= ZONE + 150 ? calmIntensity[i] : intensity[i];
        }
        final Product sheltered = createOp(product).getTargetProduct();
        assertEquals(1, getWarnings("no clear swell", sheltered).size());
        final double withDepth = sheltered.getMetadataRoot().getAttributeDouble("coastal_tiles_with_depth_percent");
        final double unclear = sheltered.getMetadataRoot().getAttributeDouble("coastal_tiles_unclear_percent");
        assertTrue(withDepth + " " + unclear, withDepth > 10.0 && unclear > withDepth);
        assertEquals(100.0, withDepth + unclear
                + sheltered.getMetadataRoot().getAttributeDouble("coastal_tiles_too_deep_percent"), 1e-6);
    }

    /** One row of tiles cannot be averaged like the others, so the region cannot be checked. */
    @Test
    public void testNarrowDeepRegion() throws Exception {
        final Product product = createScene(swell(), 600, 600, 10.0, 12.0);
        keep(product, "deep", 0, 0, 600, 140);
        final Product target = createOp(product).getTargetProduct();
        assertEquals(1, getWarnings("too narrow", target).size());
        assertFalse(target.getMetadataRoot().containsAttribute("deep_region_with_depth_percent"));
    }

    /** Blocks of pixels: the mean of the valid ones, at least half of them, and no block that is cut off. */
    @Test
    public void testAveragingOfPixels() {
        final BathymetryRetrievalOp.Samples s = new BathymetryRetrievalOp.Samples(5, 4, 2, 2);
        s.add(0, 0, 1.0);
        s.add(1, 0, 2.0);
        s.add(0, 1, 6.0);
        s.add(2, 0, 4.0); // one of four
        s.add(4, 0, 9.0); // the fifth column fills no block
        for (int i = 0; i < 4; i++) {
            s.add(2 + i % 2, 2 + i / 2, 5.0);
        }
        s.finish();
        assertArrayEquals(new boolean[]{true, false}, s.valid[0]);
        assertArrayEquals(new boolean[]{false, true}, s.valid[1]);
        assertEquals(3.0, s.values[0][0], 1e-12);
        assertEquals(5.0, s.values[1][1], 1e-12);
    }

    /** A region that is partly shallow gives a wrong template. The depths found inside the region reveal it. */
    @Test
    public void testDeepRegionWithShallowPart() throws Exception {
        final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 8.0);
        final Product good = createOp(product).getTargetProduct();
        assertTrue(getWarnings("shallower than Depth Max", good).isEmpty());
        assertTrue(good.getMetadataRoot().getAttributeDouble("deep_region_with_depth_percent") < 1.0);
        final float[] deep = (float[]) product.getBand("deep").getData().getElems();
        for (int i = 0; i < deep.length; i++) {
            deep[i] = i % WIDTH < ZONE + 200 ? 1.0f : 0.0f;
        }
        final Product bad = createOp(product).getTargetProduct();
        assertEquals(1, getWarnings("shallower than Depth Max", bad).size());
        assertTrue(bad.getMetadataRoot().getAttributeDouble("deep_region_with_depth_percent") > 5.0);

        // two separate polygons, as the help page describes them
        final float[] water = (float[]) product.getBand("coastal_mask").getData().getElems();
        for (int i = 0; i < water.length; i++) {
            water[i] = 1.0f - deep[i];
        }
        final Product separate = createOp(product).getTargetProduct();
        readAll(separate.getBand("bathymetry"));
        assertTrue(separate.getMetadataRoot().getAttributeDouble("deep_region_with_depth_percent") > 5.0);
    }

    /** A few tiles do not give a reliable spectrum. The size is in the metadata, and a small one gives a warning. */
    @Test
    public void testSizeOfDeepRegion() throws Exception {
        final Product scene = createScene(swell(), 600, 600, 10.0, 12.0);
        final Product large = createOp(scene).getTargetProduct();
        assertTrue(getWarnings("Deep Water Region Band is small", large).isEmpty());
        assertTrue(large.getMetadataRoot().getAttributeDouble("deep_region_independent_tiles") > 10.0);

        // the size that the message recommends, four tiles, at any position and with any overlap
        keep(scene, "deep", 20, 20, 512, 512);
        for (double overlap : new double[]{0.0, 0.5, 0.75, 0.9}) {
            final BathymetryRetrievalOp op = createOp(scene);
            op.setParameter("tileOverlap", overlap);
            assertTrue("overlap " + overlap, getWarnings("Deep Water Region Band is small", op.getTargetProduct()).isEmpty());
        }

        final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 12.0);
        final Product medium = createOp(product).getTargetProduct();
        assertEquals(1, getWarnings("Deep Water Region Band is small", medium).size());
        assertEquals(10 * 10 / 16.0, medium.getMetadataRoot().getAttributeDouble("deep_region_independent_tiles"), 1.0);

        keep(product, "deep", 64, 64, 192, 192);
        final Product small = createOp(product).getTargetProduct();
        assertEquals(1, getWarnings("Deep Water Region Band is small", small).size());
        assertEquals(1.0, small.getMetadataRoot().getAttributeDouble("deep_region_independent_tiles"), 0.6);
    }

    /** Swell is visible, but the water is too shallow to tell the depth. */
    @Test
    public void testVeryShallowWaterIsNotCalledCalm() throws Exception {
        final Product product = createScene(new SimulatedSwell(7, 12.0, 0.08), ZONE, HEIGHT, 10.0, 1.8);
        assertFails("shallower than 3", createOp(product));
    }

    /** One bad tile does not hide that the mask is too small. */
    @Test
    public void testSmallMaskAndOneTileWithoutImage() throws Exception {
        final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 12.0);
        final float[] mask = (float[]) product.getBand("coastal_mask").getData().getElems();
        final float[] intensity = (float[]) product.getBand("Sigma0_VV").getData().getElems();
        for (int i = 0; i < mask.length; i++) {
            final int x = i % WIDTH, y = i / WIDTH;
            final boolean first = x >= 448 && x < 576 && y < 128, second = x >= 640 && x < 768 && y >= 256 && y < 384;
            mask[i] = first || second ? 1.0f : 0.0f;
            intensity[i] = second ? 0.0f : intensity[i];
        }
        assertFails("Coastal Mask Band is too small", createOp(product));
    }

    @Test
    public void testPixelsThatAreNotSquare() throws Exception {
        final Product square = createScene(SimulatedSwell.inDirection(7, 10.0, 0.25, 1.2), ZONE, 2 * HEIGHT,
                10.0, 12.0);
        final Product product = new Product("test", "GRD", WIDTH, HEIGHT);
        AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        product.setSceneGeoCoding(new CrsGeoCoding(CRS.decode("EPSG:32632", true), WIDTH, HEIGHT, 500000.0, 5000000.0,
                10.0, 20.0));
        for (final Band band : square.getBands()) {
            final float[] all = (float[]) band.getData().getElems();
            final float[] rows = new float[WIDTH * HEIGHT];
            for (int y = 0; y < HEIGHT; y++) {
                System.arraycopy(all, 2 * y * WIDTH, rows, y * WIDTH, WIDTH);
            }
            addBand(product, band.getName(), band.getUnit(), rows);
        }
        assertEquals(12.0, readAll(createOp(product).getTargetProduct().getBand("bathymetry"))[center(ZONE + 250)], 2.5);
    }

    /** As in slant range or in degrees over many latitudes: one tile size in pixels would not fit everywhere. */
    @Test
    public void testPixelSpacingThatChanges() throws Exception {
        final Product product = createScene(new SimulatedSwell(1, 10.0, 0.0), 32, 32, 10.0, 15.0);
        product.setSceneGeoCoding(new CrsGeoCoding(CRS.decode("EPSG:4326", true), 64, 32, 5.0, 60.0, 0.5, 0.5));
        assertFails("pixel spacing", createOp(product));
    }

    @Test
    public void testAmplitudeBand() throws Exception {
        final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 12.0);
        final float expected = readAll(createOp(product).getTargetProduct().getBand("bathymetry"))[center(ZONE + 250)];
        final float[] amplitude = ((float[]) product.getBand("Sigma0_VV").getData().getElems()).clone();
        for (int i = 0; i < amplitude.length; i++) {
            amplitude[i] = (float) Math.sqrt(amplitude[i]);
        }
        addBand(product, "Amplitude_VV", Unit.AMPLITUDE, amplitude);
        final BathymetryRetrievalOp op = createOp(product);
        op.setParameter("sourceBandName", "Amplitude_VV");
        assertEquals(expected, readAll(op.getTargetProduct().getBand("bathymetry"))[center(ZONE + 250)], 0.01f);
    }

    /** The tiles run in parallel. */
    @Test
    public void testSameResultTwice() throws Exception {
        final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 12.0);
        for (final String band : new String[]{"bathymetry", "bathymetry_quality"}) {
            assertTrue(Arrays.equals(readAll(createOp(product).getTargetProduct().getBand(band)),
                    readAll(createOp(product).getTargetProduct().getBand(band))));
        }
    }

    /** Up to the border of the scene, but not far into a channel narrower than a tile. */
    @Test
    public void testBorderAndNarrowChannel() throws Exception {
        final Product product = createScene(swell(), ZONE, HEIGHT, 10.0, 12.0);
        assertFalse(Float.isNaN(readAll(createOp(product).getTargetProduct().getBand("bathymetry"))[center(WIDTH - 2)]));
        final float[] mask = (float[]) product.getBand("coastal_mask").getData().getElems();
        for (int i = 0; i < mask.length; i++) {
            mask[i] = i % WIDTH < WIDTH - 150 || Math.abs(i / WIDTH - HEIGHT / 2) < 20 ? 1.0f : 0.0f;
        }
        final float[] depth = readAll(createOp(product).getTargetProduct().getBand("bathymetry"));
        assertFalse(Float.isNaN(depth[center(WIDTH - 180)]));
        assertTrue(Float.isNaN(depth[center(WIDTH - 60)]));
    }

    @Test
    public void testWithoutAndWithHighOverlap() throws Exception {
        for (final double overlap : new double[]{0.0, 0.5, 0.9}) {
            final BathymetryRetrievalOp op = createOp(createScene(swell(), ZONE, HEIGHT, 10.0, 12.0));
            op.setParameter("tileOverlap", overlap);
            assertEquals("overlap " + overlap, 12.0,
                    readAll(op.getTargetProduct().getBand("bathymetry"))[center(ZONE + 250)], 3.0);
        }
    }

    @org.junit.Rule
    public final org.junit.rules.TemporaryFolder folder = new org.junit.rules.TemporaryFolder();

    /** The attributes are added while the product is processed. They must get into the file. */
    @Test
    public void testMetadataIsWritten() throws Exception {
        final java.io.File file = new java.io.File(folder.getRoot(), "test.dim");
        org.esa.snap.core.gpf.GPF.writeProduct(createOp(createScene(swell(), ZONE, HEIGHT, 10.0, 12.0)).getTargetProduct(),
                    file, "BEAM-DIMAP", false, ProgressMonitor.NULL);
        final Product written = org.esa.snap.core.dataio.ProductIO.readProduct(file);
        assertEquals(10.0, Double.parseDouble(written.getMetadataRoot().getAttributeString("wave_period")), 0.6);
        written.dispose();
    }

    private static void keep(final Product product, final String mask, final int x0, final int y0, final int w, final int h) {
        final float[] data = (float[]) product.getBand(mask).getData().getElems();
        for (int i = 0; i < data.length; i++) {
            final int x = i % product.getSceneRasterWidth() - x0, y = i / product.getSceneRasterWidth() - y0;
            data[i] = x >= 0 && x < w && y >= 0 && y < h ? data[i] : 0.0f;
        }
    }

    @Test
    public void testCancel() throws Exception {
        final BathymetryRetrievalOp op = createOp(createScene(swell(), ZONE, HEIGHT, 10.0, 12.0));
        op.getTargetProduct();
        try {
            op.execute(new com.bc.ceres.core.NullProgressMonitor() {
                @Override
                public boolean isCanceled() {
                    return true;
                }
            });
            fail("canceled");
        } catch (java.util.concurrent.CancellationException e) {
            // the type that the dialogs do not report as an error
        }
    }

    private static SimulatedSwell swell() {
        return new SimulatedSwell(7, 10.0, 0.25);
    }

    private static BathymetryRetrievalOp createOp(final Product product) {
        final BathymetryRetrievalOp op = new BathymetryRetrievalOp();
        op.setSourceProduct(product);
        op.setParameter("coastalMaskBandName", "coastal_mask");
        op.setParameter("deepWaterRegionBandName", "deep");
        op.setParameter("tileSize", 1280.0);
        op.setParameter("maxWavelength", 400.0);
        return op;
    }

    private static Product createOp(final Product product, final double wavePeriodCheck) {
        final BathymetryRetrievalOp op = createOp(product);
        op.setParameter("wavePeriodCheck", wavePeriodCheck);
        return op.getTargetProduct();
    }

    private static void assertFails(final String message, final BathymetryRetrievalOp op) throws Exception {
        try {
            readAll(op.getTargetProduct().getBand("bathymetry"));
        } catch (Exception e) {
            assertTrue(String.valueOf(e), String.valueOf(e).contains(message));
            return;
        }
        fail("expected: " + message);
    }

    /** Runs the operator and returns the messages it logs that contain the text. */
    private static List<String> getWarnings(final String text, final Product target) throws Exception {
        final List<String> warnings = Collections.synchronizedList(new ArrayList<>());
        final Handler handler = new Handler() {
            @Override
            public void publish(final LogRecord record) {
                if (record.getLevel() == Level.WARNING && record.getMessage().contains(text)) {
                    warnings.add(record.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        SystemUtils.LOG.addHandler(handler);
        try {
            readAll(target.getBand("bathymetry"));
        } finally {
            SystemUtils.LOG.removeHandler(handler);
        }
        return warnings;
    }

    /** The coastal mask without the deep-water region, like two polygons side by side. */
    private static void separateMasks(final Product product) {
        final float[] deep = (float[]) product.getBand("deep").getData().getElems();
        final float[] water = (float[]) product.getBand("coastal_mask").getData().getElems();
        for (int i = 0; i < water.length; i++) {
            water[i] = 1.0f - deep[i];
        }
    }

    private static void fill(final Product product, final int fromColumn, final int toColumn, final float value) {
        final float[] intensity = (float[]) product.getBand("Sigma0_VV").getData().getElems();
        for (int i = 0; i < intensity.length; i++) {
            intensity[i] = i % WIDTH >= fromColumn && i % WIDTH < toColumn ? value : intensity[i];
        }
    }

    private static int center(final int x) {
        return HEIGHT / 2 * WIDTH + x;
    }

    private static float[] readAll(final Band band) throws Exception {
        final float[] data = new float[band.getRasterWidth() * band.getRasterHeight()];
        band.readPixels(0, 0, band.getRasterWidth(), band.getRasterHeight(), data, ProgressMonitor.NULL);
        return data;
    }

    /** Deep water (500 m) in the left half and water of the given depth in the right half, with a mask of each. */
    private static Product createScene(final SimulatedSwell swell, final int zone, final int height,
                                       final double spacing, final double depth) throws Exception {
        final int width = 2 * zone;
        final Product product = new Product("test", "GRD", width, height);
        AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        product.setSceneGeoCoding(new CrsGeoCoding(CRS.decode("EPSG:32632", true), width, height, 500000.0, 5000000.0,
                spacing, spacing));

        final float[] left = swell.createImage(zone, height, spacing, 500.0);
        final float[] right = swell.createImage(zone, height, spacing, depth);
        final float[] intensity = new float[width * height];
        final float[] deep = new float[width * height];
        final float[] water = new float[width * height];
        Arrays.fill(water, 1.0f);
        for (int y = 0; y < height; y++) {
            System.arraycopy(left, y * zone, intensity, y * width, zone);
            System.arraycopy(right, y * zone, intensity, y * width + zone, zone);
            Arrays.fill(deep, y * width, y * width + zone, 1.0f);
        }
        addBand(product, "Sigma0_VV", Unit.INTENSITY, intensity);
        addBand(product, "coastal_mask", Unit.INDEX, water);
        addBand(product, "deep", Unit.INDEX, deep);
        return product;
    }

    private static void addBand(final Product product, final String name, final String unit, final float[] data) {
        final Band band = new Band(name, ProductData.TYPE_FLOAT32, product.getSceneRasterWidth(),
                product.getSceneRasterHeight());
        band.setUnit(unit);
        product.addBand(band);
        band.setData(ProductData.createInstance(data));
    }
}
