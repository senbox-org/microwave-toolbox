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

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.test.ProcessorTest;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import static org.junit.Assert.*;

/**
 * CreateStack with products that readers flag {@code is_terrain_corrected = 1} but that carry a
 * {@link TiePointGeoCoding} rather than a CrsGeoCoding (RADARSAT-2 SSG/SPG with a DEM, CSK/K5 GTC,
 * ...). Such products are on a geographic grid, so CreateStack must take the geocoded offsets path,
 * and must refuse to mix them with radar-geometry products.
 */
public class TestCreateStackTiePointGeocoded extends ProcessorTest {

    private static final OperatorSpi spi = new CreateStackOp.Spi();
    static final int W = 50, H = 50;
    static final double PIXEL_SIZE = 0.001;

    @Test
    @STTM("SNAP-4380")
    public void testFlaggedTiePointProductIsGeocoded() {
        final Product flagged = createTiePointGeocodedProduct("flagged", 10.0, 50.0, true);
        final Product unflagged = createTiePointGeocodedProduct("unflagged", 10.0, 50.0, false);
        try {
            assertTrue(CreateStackOp.isGeocoded(flagged));
            assertFalse("a tie-point product without the flag is in radar geometry",
                    CreateStackOp.isGeocoded(unflagged));
        } finally {
            disposeAll(flagged, unflagged);
        }
    }

    /**
     * RADARSAT-2 SSG/SPG and RCM GCD/GCC geocoded at a base elevation are on a map grid with a
     * tie-point geo-coding and no flag; the reader names the projection in map_projection, which
     * makes them geocoded for CreateStack too, so mixing them with radar geometry is refused.
     */
    @Test
    @STTM("SNAP-4380")
    public void testMapProjectionTiePointProductIsGeocoded() {
        final Product ellipsoidSsg = createTiePointGeocodedProduct("flagged_ssg", 10.0, 50.0, false);
        AbstractMetadata.getAbstractedMetadata(ellipsoidSsg).setAttributeString(AbstractMetadata.map_projection,
                "UTM Zone 10 N / WGS 1984");
        assertTrue(CreateStackOp.isGeocoded(ellipsoidSsg));
        assertMixRefused(ellipsoidSsg, createRadarGeometryProduct());
    }

    /**
     * Two overlapping flagged tie-point products whose grids differ by (+3 px east, +7 px south)
     * must be stacked through the geocoded offsets path: the recorded offset is (-3, -7) and the
     * secondary's pixels are actually shifted by it.
     */
    @Test
    @STTM("SNAP-4380")
    public void testFlaggedTiePointProductsUseGeocodedOffsets() throws Exception {
        final double refEasting = 10.000, refNorthing = 50.000;
        final Product ref = createTiePointGeocodedProduct("ref", refEasting, refNorthing, true);
        final Product sec = createTiePointGeocodedProduct("sec",
                refEasting + 3 * PIXEL_SIZE, refNorthing - 7 * PIXEL_SIZE, true);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        try {
            op.setSourceProducts(ref, sec);
            // Default ORBIT method: without the geocoded path the offset would come from Orbit.lp2xyz
            // on a product with no orbit state vectors.
            op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
            assertShiftedSecondaryIsStacked(op.getTargetProduct(), sec);
        } finally {
            op.dispose();
            disposeAll(ref, sec);
        }
    }

    private static void assertShiftedSecondaryIsStacked(final Product target, final Product sec) throws Exception {
        assertNotNull(target);
        assertEquals(W, target.getSceneRasterWidth());
        assertEquals(H, target.getSceneRasterHeight());

        final MetadataElement orbitOffsets =
                AbstractMetadata.getAbstractedMetadata(target).getElement("Orbit_Offsets");
        assertNotNull("Orbit_Offsets element missing", orbitOffsets);
        final MetadataElement[] children = orbitOffsets.getElements();
        assertTrue("expected an init_offsets entry for the secondary", children.length >= 1);
        assertEquals("offsetX must match the grid shift", -3, children[0].getAttributeInt("init_offset_X"));
        assertEquals("offsetY must match the grid shift", -7, children[0].getAttributeInt("init_offset_Y"));

        Band stackSec = null;
        for (final Band b : target.getBands()) {
            final String n = b.getName();
            if (n.startsWith("amplitude") && (n.contains("_sec") || n.contains("_slv"))) {
                stackSec = b;
                break;
            }
        }
        assertNotNull("stack secondary band not found in " + String.join(",", target.getBandNames()), stackSec);
        final Band srcSec = sec.getBand("amplitude");

        final float[] got = new float[1];
        final float[] exp = new float[1];
        for (final int[] xy : new int[][]{{10, 10}, {30, 20}, {44, 48}}) {
            stackSec.readPixels(xy[0], xy[1], 1, 1, got, ProgressMonitor.NULL);
            srcSec.readPixels(xy[0] - 3, xy[1] - 7, 1, 1, exp, ProgressMonitor.NULL);
            assertEquals("pixel (" + xy[0] + "," + xy[1] + ") must come from the shifted source",
                    exp[0], got[0], 1e-6f);
        }
    }

    /** A flagged (geographic-grid) product and a radar-geometry product must not be stacked. */
    @Test
    @STTM("SNAP-4380")
    public void testMixingFlaggedAndRadarGeometryProductIsRefused() {
        assertMixRefused(createTiePointGeocodedProduct("flagged_ssg", 10.0, 50.0, true),
                createRadarGeometryProduct());
        assertMixRefused(createRadarGeometryProduct(),
                createTiePointGeocodedProduct("flagged_ssg", 10.0, 50.0, true));
    }

    /**
     * A refused mixed stack must leave GPF's global operator executor exactly as it found it.
     * OperatorContext does not dispose an operator whose initialize() failed, so anything the
     * operator swapped in during initialize() must be put back before the exception escapes.
     */
    @Test
    @STTM("SNAP-4380")
    public void testRefusedMixedStackLeavesGpfExecutorUnchanged() throws Exception {
        final Object before = gpfExecutor();
        assertMixRefused(createTiePointGeocodedProduct("flagged_ssg", 10.0, 50.0, true),
                createRadarGeometryProduct());
        assertSame("a refused stack must not leave the passthrough executor installed",
                before, gpfExecutor());
    }

    /**
     * A complex (i/q) geocoded reference with a radar-geometry SLC secondary does need the chained
     * GSLC pipeline, so the passthrough executor is installed; when building that pipeline fails
     * the original executor must be restored before the failure is reported.
     */
    @Test
    @STTM("SNAP-4380")
    public void testFailedGslcAutoCoregistrationRestoresGpfExecutor() throws Exception {
        final Object before = gpfExecutor();
        final Product complexRef = createTiePointGeocodedProduct("gslc_ref", 10.0, 50.0, true);
        addComplexBands(complexRef);
        final Product radar = createRadarGeometryProduct();
        addComplexBands(radar);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(complexRef, radar);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        try {
            op.getTargetProduct();
            fail("auto-geocoding 'radar_slc' cannot succeed in this test set-up");
        } catch (OperatorException expected) {
            // the failure itself is not under test
        } finally {
            disposeAll(complexRef, radar);
        }
        assertSame("a failed initialize() must restore GPF's executor", before, gpfExecutor());
    }

    /**
     * Detected terrain-corrected tie-point products (RADARSAT-2 SSG/SPG, CSK/K5/SAOCOM GTC, TSX EEC)
     * never run the chained GSLC pipeline, so CreateStack must not touch GPF's global executor.
     */
    @Test
    @STTM("SNAP-4380")
    public void testFlaggedDetectedStackDoesNotSwapGpfExecutor() throws Exception {
        final Object before = gpfExecutor();
        final Product ref = createTiePointGeocodedProduct("ref", 10.0, 50.0, true);
        final Product sec = createTiePointGeocodedProduct("sec", 10.0 + 3 * PIXEL_SIZE, 50.0 - 7 * PIXEL_SIZE, true);
        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(ref, sec);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        try {
            assertNotNull(op.getTargetProduct());
            assertSame("a detected geocoded stack must not swap GPF's executor", before, gpfExecutor());
        } finally {
            op.dispose();
            disposeAll(ref, sec);
        }
        assertSame(before, gpfExecutor());
    }

    /** The Product Geolocation offset method gives an integer offset too: mixing must be refused there as well. */
    @Test
    @STTM("SNAP-4380")
    public void testMixingIsRefusedWithGeolocationOffsets() {
        final Product flagged = createTiePointGeocodedProduct("flagged_ssg", 10.0, 50.0, true);
        final Product radar = createRadarGeometryProduct();
        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(flagged, radar);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);
        try {
            op.getTargetProduct();
            fail("mixing geometries with integer geolocation offsets must be refused");
        } catch (OperatorException expected) {
            final String m = String.valueOf(expected.getMessage());
            assertTrue("message should say the geometries cannot be mixed, was: " + m, m.contains("cannot mix"));
        } finally {
            disposeAll(flagged, radar);
        }
    }

    /**
     * With a resampling method the secondary is collocated pixel by pixel through its geo-coding,
     * as the Collocate operator does, so detected products in different geometries can be stacked.
     */
    @Test
    @STTM("SNAP-4380")
    public void testDetectedMixIsCollocatedWhenResampling() {
        final Product flagged = createTiePointGeocodedProduct("flagged_ssg", 10.0, 50.0, true);
        final Product radar = createRadarGeometryProduct();
        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        try {
            op.setSourceProducts(flagged, radar);
            op.setParameter("resamplingType", "BILINEAR_INTERPOLATION");
            op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
            assertHasSecondaryBand(op.getTargetProduct(), "amplitude");
        } finally {
            op.dispose();
            disposeAll(flagged, radar);
        }
    }

    /**
     * Only the secondaries are resampled. A complex radar-geometry reference with a detected
     * geocoded secondary is collocated like any detected mix: the reference's phase is untouched.
     */
    @Test
    @STTM("SNAP-4380")
    public void testComplexRadarReferenceWithDetectedGeocodedSecondaryIsCollocated() {
        final Product radarRef = createRadarGeometryProduct();
        addComplexBands(radarRef);
        final Product flagged = createTiePointGeocodedProduct("flagged_ssg", 10.0, 50.0, true);
        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        try {
            op.setSourceProducts(radarRef, flagged);
            // the detected secondary is matched to a detected reference band of the complex product
            op.setParameter("masterBands", new String[]{"amplitude"});
            op.setParameter("resamplingType", "BILINEAR_INTERPOLATION");
            op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
            assertHasSecondaryBand(op.getTargetProduct(), "amplitude");
        } finally {
            op.dispose();
            disposeAll(radarRef, flagged);
        }
    }

    private static void assertHasSecondaryBand(final Product target, final String prefix) {
        assertNotNull(target);
        assertEquals(W, target.getSceneRasterWidth());
        boolean hasSecondary = false;
        for (final String n : target.getBandNames()) {
            hasSecondary |= n.startsWith(prefix) && (n.contains("_sec") || n.contains("_slv"));
        }
        assertTrue("the collocated secondary band is missing: " + String.join(",", target.getBandNames()),
                hasSecondary);
    }

    /** Resampling complex i/q across geometries through geolocation alone yields meaningless phase. */
    @Test
    @STTM("SNAP-4380")
    public void testComplexMixIsRefusedWhenResampling() {
        final Product radar = createRadarGeometryProduct();
        addComplexBands(radar);
        final Product flagged = createTiePointGeocodedProduct("flagged_ssg", 10.0, 50.0, true);
        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(flagged, radar);
        op.setParameter("resamplingType", "BILINEAR_INTERPOLATION");
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        try {
            op.getTargetProduct();
            fail("resampling complex data across geometries must be refused");
        } catch (OperatorException expected) {
            final String m = String.valueOf(expected.getMessage());
            assertTrue("message should say the geometries cannot be mixed, was: " + m, m.contains("cannot mix"));
            assertTrue("message should name the complex secondary that would be resampled, was: " + m,
                    m.contains("complex (i/q) secondary 'radar_slc' (i_HH, q_HH)"));
        } finally {
            disposeAll(flagged, radar);
        }
    }

    /**
     * Polarimetric matrix elements (C12_real, C12_imag, ...) carry the real/imaginary units but are
     * second-order statistics, not i/q samples: like detected data they can be collocated across
     * geometries, so a mix with such a secondary is not refused as complex.
     */
    @Test
    @STTM("SNAP-4380")
    public void testPolarimetricMatrixSecondaryIsNotTakenForComplexData() {
        final Product flagged = createTiePointGeocodedProduct("flagged_ssg", 10.0, 50.0, true);
        final Product c2 = createRadarGeometryProduct();
        c2.setName("radar_c2");
        TestUtils.createBand(c2, "C11", ProductData.TYPE_FLOAT32, Unit.INTENSITY, W, H, true);
        TestUtils.createBand(c2, "C12_real", ProductData.TYPE_FLOAT32, Unit.REAL, W, H, true);
        TestUtils.createBand(c2, "C12_imag", ProductData.TYPE_FLOAT32, Unit.IMAGINARY, W, H, true);
        TestUtils.createBand(c2, "C22", ProductData.TYPE_FLOAT32, Unit.INTENSITY, W, H, true);
        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        try {
            op.setSourceProducts(flagged, c2);
            op.setParameter("resamplingType", "BILINEAR_INTERPOLATION");
            op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
            try {
                op.getTargetProduct();
            } catch (OperatorException e) {
                final String m = String.valueOf(e.getMessage());
                assertFalse("a polarimetric matrix secondary was refused as complex i/q data: " + m,
                        m.contains("complex"));
                throw e;
            }
        } finally {
            op.dispose();
            disposeAll(flagged, c2);
        }
    }

    /**
     * A flagged detected stack is stacked with geocoded offsets: the log must say so, and must not
     * describe the reference as an amplitude-only TC product or the offsets as orbit-derived.
     */
    @Test
    @STTM("SNAP-4380")
    public void testFlaggedDetectedStackLogsAreAccurate() {
        final List<String> messages = new ArrayList<>();
        final Handler handler = new Handler() {
            @Override
            public void publish(final LogRecord r) {
                messages.add(r.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        handler.setLevel(Level.ALL);
        final Level oldLevel = SystemUtils.LOG.getLevel();
        SystemUtils.LOG.addHandler(handler);
        SystemUtils.LOG.setLevel(Level.INFO);
        final Product ref = createTiePointGeocodedProduct("ref", 10.0, 50.0, true);
        final Product sec = createTiePointGeocodedProduct("sec", 10.0 + 3 * PIXEL_SIZE, 50.0 - 7 * PIXEL_SIZE, true);
        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        try {
            op.setSourceProducts(ref, sec);
            op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
            assertNotNull(op.getTargetProduct());
        } finally {
            op.dispose();
            disposeAll(ref, sec);
            SystemUtils.LOG.removeHandler(handler);
            SystemUtils.LOG.setLevel(oldLevel);
        }
        final String all = String.join("\n", messages);
        assertFalse("detected flagged product described as an amplitude-only TC product:\n" + all,
                all.contains("amplitude-only"));
        assertFalse("geocoded offsets logged as orbit offsets:\n" + all, all.contains("'sec' (Orbit)"));
        assertTrue("the offset log should say it is geocoded:\n" + all,
                all.contains("initial offset for 'sec' (geocoded)"));
    }

    /**
     * Flagged products that overlap by 15 of 50 columns, with the overlap east of the reference
     * centre. The geocoded offset is anchored at the reference centre, which a tie-point geo-coding
     * cannot locate outside its own raster, so the stack is refused with a message that names both
     * products and says how to proceed.
     */
    @Test
    @STTM("SNAP-4380")
    public void testSecondaryNotCoveringReferenceCentreIsRefused() throws Exception {
        final Object before = gpfExecutor();
        final Product ref = createTiePointGeocodedProduct("ref", 10.0, 50.0, true);
        final Product secEast = createTiePointGeocodedProduct("sec_east", 10.0 + 35 * PIXEL_SIZE, 50.0, true);
        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(ref, secEast);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        try {
            op.getTargetProduct();
            fail("a secondary that does not cover the reference centre must be refused");
        } catch (OperatorException expected) {
            final String m = String.valueOf(expected.getMessage());
            assertTrue("message should name the secondary, was: " + m, m.contains("'sec_east'"));
            assertTrue("message should name the reference, was: " + m, m.contains("'ref'"));
            assertTrue("message should say the centre is not covered, was: " + m,
                    m.contains("does not cover the centre"));
            assertTrue("message should point to resampling, was: " + m, m.contains("resampling"));
        } finally {
            disposeAll(ref, secEast);
        }
        assertSame(before, gpfExecutor());
    }

    /**
     * GPF's current operator executor. CreateStack's passthrough is a {@link Proxy}; seeing one here
     * means an earlier CreateStack leaked its swap, so that is asserted too.
     */
    static Object gpfExecutor() throws Exception {
        final Field f = GPF.class.getDeclaredField("operatorExecutor");
        f.setAccessible(true);
        final Object executor = f.get(GPF.getDefaultInstance());
        assertFalse("GPF's executor is CreateStack's passthrough proxy, leaked by an earlier stack",
                executor != null && Proxy.isProxyClass(executor.getClass()));
        return executor;
    }

    static void addComplexBands(final Product p) {
        TestUtils.createBand(p, "i_HH", ProductData.TYPE_FLOAT32, Unit.REAL, W, H, true);
        TestUtils.createBand(p, "q_HH", ProductData.TYPE_FLOAT32, Unit.IMAGINARY, W, H, true);
    }

    private static void assertMixRefused(final Product first, final Product second) {
        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(first, second);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        try {
            op.getTargetProduct();
            fail("mixing a terrain-corrected product with a radar-geometry product must be refused");
        } catch (OperatorException expected) {
            final String m = String.valueOf(expected.getMessage());
            assertTrue("message should say the geometries cannot be mixed, was: " + m,
                    m.contains("cannot mix"));
            assertTrue("message should name the terrain-corrected product, was: " + m,
                    m.contains("flagged_ssg"));
            assertTrue("message should name the radar-geometry product, was: " + m,
                    m.contains("radar_slc"));
        } finally {
            disposeAll(first, second);
        }
    }

    static void disposeAll(final Product... products) {
        for (final Product p : products) {
            if (p != null) {
                p.dispose();
            }
        }
    }

    static Product createRadarGeometryProduct() {
        final Product p = TestUtils.createProduct("ASA_IMP_1P", W, H);
        p.setName("radar_slc");
        TestUtils.createBand(p, "amplitude", ProductData.TYPE_FLOAT32, Unit.AMPLITUDE, W, H, true);
        return p;
    }

    /**
     * A detected product on a regular lat/lon grid with a {@link TiePointGeoCoding}. Pixel x has
     * longitude {@code easting + x * PIXEL_SIZE} (continuous pixel coordinates, centres at +0.5),
     * the same convention as a CrsGeoCoding anchored at the upper-left corner.
     */
    static Product createTiePointGeocodedProduct(final String name, final double easting,
                                                         final double northing, final boolean flagged) {
        final Product p = new Product(name, "SSG", W, H);
        final ProductData.UTC startTime;
        final ProductData.UTC endTime;
        try {
            startTime = AbstractMetadata.parseUTC("10-MAY-2008 20:30:46.890683");
            endTime = AbstractMetadata.parseUTC("10-MAY-2008 20:35:46.890683");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        p.setStartTime(startTime);
        p.setEndTime(endTime);

        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        absRoot.setAttributeUTC(AbstractMetadata.first_line_time, startTime);
        absRoot.setAttributeUTC(AbstractMetadata.last_line_time, endTime);
        absRoot.setAttributeInt(AbstractMetadata.is_terrain_corrected, flagged ? 1 : 0);
        absRoot.setAttributeInt(AbstractMetadata.num_output_lines, H);
        absRoot.setAttributeInt(AbstractMetadata.num_samples_per_line, W);

        final int sub = 5;
        final int gw = W / sub + 1, gh = H / sub + 1;
        final float[] lats = new float[gw * gh];
        final float[] lons = new float[gw * gh];
        for (int j = 0; j < gh; j++) {
            for (int i = 0; i < gw; i++) {
                final double px = 0.5 + i * sub;
                final double py = 0.5 + j * sub;
                lats[j * gw + i] = (float) (northing - py * PIXEL_SIZE);
                lons[j * gw + i] = (float) (easting + px * PIXEL_SIZE);
            }
        }
        final TiePointGrid latGrid = new TiePointGrid("latitude", gw, gh, 0.5, 0.5, sub, sub, lats);
        final TiePointGrid lonGrid = new TiePointGrid("longitude", gw, gh, 0.5, 0.5, sub, sub, lons);
        p.addTiePointGrid(latGrid);
        p.addTiePointGrid(lonGrid);
        p.setSceneGeoCoding(new TiePointGeoCoding(latGrid, lonGrid));

        TestUtils.createBand(p, "amplitude", ProductData.TYPE_FLOAT32, Unit.AMPLITUDE, W, H, true);
        return p;
    }
}
