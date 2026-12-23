/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc.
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
package eu.esa.sar.insar.gpf;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.insar.gpf.coregistration.DEMAssistedCoregistrationOp;
import eu.esa.sar.insar.gpf.coregistration.GCPManager;
import eu.esa.sar.insar.gpf.coregistration.WarpOp;
import eu.esa.sar.insar.gpf.support.ProjectedDEM;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GcpDescriptor;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Placemark;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.dem.ElevationModelDescriptor;
import org.esa.snap.core.dataop.dem.ElevationModelRegistry;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.StackUtils;
import org.esa.snap.engine_utilities.gpf.TileGeoreferencing;
import org.esa.snap.dem.dataio.DEMFactory;
import org.jlinda.core.Orbit;
import org.jlinda.core.SLCImage;
import org.jlinda.core.Window;
import org.jlinda.core.geom.DemReadException;
import org.jlinda.core.geom.DemTile;
import org.jlinda.core.geom.TopoPhase;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

/**
 * A DEM tile that cannot be fetched or read must stop the run. It used to be taken as "height 0", "no
 * correction" or "no data", which gave a plausible but wrong product. Positions where the DEM has no elevation
 * (sea, outside its coverage) are not failures and must still be processed.
 */
public class TestDemReadFailure {

    private static final int SIZE = 64;
    private static final float NO_DATA = -32768f;

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private final TestDem dem = new TestDem();

    @Before
    public void setUp() {
        ElevationModelRegistry.getInstance().addDescriptor(dem);
    }

    @After
    public void tearDown() {
        ElevationModelRegistry.getInstance().removeDescriptor(dem);
        GCPManager.instance().removeAllGcpGroups();
    }

    private InterferogramOp interferogram() throws Exception {
        final InterferogramOp op = new InterferogramOp();
        op.setSourceProduct(TestGslcFlattenedStack.newStack(false, false, false));
        op.setParameter("includeCoherence", false);
        op.setParameter("subtractTopographicPhase", true);
        op.setParameter("demName", dem.name);
        return op;
    }

    private static float[] readIfg(final Product target) throws IOException {
        for (final Band b : target.getBands()) {
            if (b.getName().startsWith("i_ifg")) {
                final float[] v = new float[SIZE * SIZE];
                b.readPixels(0, 0, SIZE, SIZE, v);
                return v;
            }
        }
        throw new AssertionError("i_ifg missing");
    }

    private void assertIfgFails() throws Exception {
        final Product target = interferogram().getTargetProduct();
        assertFails(() -> readIfg(target));
    }

    private interface Run {
        void run() throws Exception;
    }

    /** The failure must come out as the reason of the DEM read, once, and a cancellation as a cancellation. */
    private void assertFails(final Run run) throws Exception {
        dem.failure = new IOException(TestDem.FAILURE);
        dem.reads.set(0);
        try {
            run.run();
            fail("the DEM failure was hidden");
        } catch (DemReadException e) {
            assertEquals("The DEM could not be read: " + TestDem.FAILURE, e.getMessage());
            assertSame(dem.failure, e.getCause());
        }
        dem.failure = new CancellationException();
        dem.reads.set(0);
        try {
            run.run();
            fail("the cancellation was hidden");
        } catch (CancellationException e) {
            assertSame(dem.failure, e);
        }
    }

    /** The fixture as a stack in radar geometry: both images carry the same date, as the classic path pairs them. */
    private static Product slcStack() throws Exception {
        final Product p = TestGslcFlattenedStack.newStack(false, false, false);
        p.setProductType("SLC");
        final MetadataElement sec = p.getMetadataRoot().getElement(AbstractMetadata.SECONDARY_METADATA_ROOT).getElementAt(0);
        for (final MetadataElement e : new MetadataElement[]{AbstractMetadata.getAbstractedMetadata(p), sec}) {
            e.setAttributeInt(AbstractMetadata.is_terrain_corrected, 0);
            e.setAttributeInt(AbstractMetadata.coregistered_stack, 1);
            e.setAttributeString(AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
            e.setAttributeString(AbstractMetadata.PRODUCT_TYPE, "SLC");
            e.setAttributeString(AbstractMetadata.ACQUISITION_MODE, "SM");
        }
        p.getBand("i_VV_sec1_24Jun2026").setName("i_VV_sec1_23Jun2026");
        p.getBand("q_VV_sec1_24Jun2026").setName("q_VV_sec1_23Jun2026");
        sec.setAttributeInt(AbstractMetadata.ABS_ORBIT, 77);
        sec.setAttributeString(AbstractMetadata.SECONDARY_BANDS, "i_VV_sec1_23Jun2026 q_VV_sec1_23Jun2026");
        return p;
    }

    private void readClassic(final Operator op, final String prefix) throws Exception {
        op.setSourceProduct(slcStack());
        op.setParameter("demName", dem.name);
        op.setParameter("subtractTopographicPhase", true);
        op.setParameter("tileExtensionPercent", "100");
        final Product target = op.getTargetProduct();
        op.doExecute(ProgressMonitor.NULL);
        for (final Band b : target.getBands()) {
            if (b.getName().startsWith(prefix) && !(b instanceof VirtualBand)) {
                b.readPixels(0, 0, SIZE, SIZE, new float[SIZE * SIZE]);
                return;
            }
        }
        fail(prefix + " missing");
    }

    @Test
    @STTM("SNAP-4411")
    public void testClassicInterferogramFailsWithTheDem() throws Exception {
        readClassic(new InterferogramOp(), "i_ifg");
        assertTrue(dem.reads.get() > 0);
        dem.failAtRead = 1;
        assertFails(() -> readClassic(new InterferogramOp(), "i_ifg"));
    }

    @Test
    @STTM("SNAP-4411")
    public void testClassicCoherenceFailsWithTheDem() throws Exception {
        readClassic(new CoherenceOp(), "coh");
        assertTrue(dem.reads.get() > 0);
        dem.failAtRead = 1;
        assertFails(() -> readClassic(new CoherenceOp(), "coh"));
    }

    /** The burst path, on a real single-burst Sentinel-1 stack. */
    @Test
    @STTM("SNAP-4411")
    public void testBurstInterferogramAndCoherenceFailWithTheDem() throws Exception {
        assumeTrue(TestData.inputStackS1 + " not found", TestData.inputStackS1.exists());
        for (final String prefix : new String[]{"i_ifg", "coh"}) {
            final Run run = () -> {
                final Operator op = prefix.equals("coh") ? new CoherenceOp() : new InterferogramOp();
                final Product src = ProductIO.readProduct(TestData.inputStackS1);
                try {
                    for (final Band b : src.getBands()) {   // CoherenceOp does not know the former tags
                        b.setName(b.getName().replace("_mst_", "_ref_").replace("_slv1_", "_sec1_"));
                    }
                    for (final MetadataElement e : StackUtils.findSecondaryMetadataRoot(src).getElements()) {
                        final String names = e.getAttributeString(AbstractMetadata.SECONDARY_BANDS,
                                e.getAttributeString(AbstractMetadata.LEGACY_SLAVE_BANDS, ""));
                        if (!names.isEmpty()) {
                            e.setAttributeString(AbstractMetadata.SECONDARY_BANDS, names.replace("_slv1_", "_sec1_"));
                        }
                    }
                    op.setSourceProduct(src);
                    op.setParameter("demName", dem.name);
                    op.setParameter("subtractTopographicPhase", true);
                    op.setParameter("tileExtensionPercent", "100");
                    final Product target = op.getTargetProduct();
                    op.doExecute(ProgressMonitor.NULL);
                    for (final Band b : target.getBands()) {
                        if (b.getName().startsWith(prefix) && !(b instanceof VirtualBand)) {
                            b.readPixels(0, 0, 32, 32, new float[32 * 32]);
                            return;
                        }
                    }
                    fail(prefix + " missing in " + java.util.Arrays.toString(target.getBandNames()));
                } finally {
                    src.dispose();
                }
            };
            dem.failAtRead = -1;
            dem.reads.set(0);
            run.run();
            assertTrue(prefix + " reads the DEM", dem.reads.get() > 0);
            dem.failAtRead = 1;
            assertFails(run);
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testDemWithoutPositionsIsNamedAsTheProblem() throws Exception {
        dem.invalidPositions = true;
        for (final Run run : new Run[]{() -> readClassic(new InterferogramOp(), "i_ifg"),
                () -> readClassic(new CoherenceOp(), "coh")}) {
            try {
                run.run();
                fail("a DEM tile without a position was used");
            } catch (OperatorException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("The selected DEM has no overlap with the image"));
            }
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testReferencePhaseNodesFailWithTheDem() throws Exception {
        dem.failAtRead = 1;
        assertIfgFails();
    }

    @Test
    @STTM("SNAP-4411")
    public void testPerPixelTopoCorrectionFailsWithTheDem() throws Exception {
        readIfg(interferogram().getTargetProduct());
        final int reads = dem.reads.getAndSet(0);
        assertTrue("one read per pixel after the node grid: " + reads, reads > SIZE * SIZE);
        dem.failAtRead = reads;     // the very last read is a pixel's
        assertIfgFails();
    }

    @Test
    @STTM("SNAP-4411")
    public void testNoElevationIsHeightZero() throws Exception {
        dem.height = 0;
        final float[] sea = readIfg(interferogram().getTargetProduct());
        dem.height = NO_DATA;
        assertArrayEquals(sea, readIfg(interferogram().getTargetProduct()), 0f);
        dem.height = Double.NaN;
        assertArrayEquals(sea, readIfg(interferogram().getTargetProduct()), 0f);
    }

    /** The optional seam measurement skips what it cannot measure, but not a DEM that cannot be read. */
    @Test
    @STTM("SNAP-4411")
    public void testSeamMeasurementFailsWithTheDem() throws Exception {
        // 1: pass orientation; 3: search of the seam row, inside a measurement window
        for (final int failAt : new int[]{1, 3}) {
            dem.failAtRead = failAt;
            final InterferogramOp op = seamOperator();
            assertFails(() -> invoke(op, "estimateGslcSeamStepsOnce"));
            // the next tile must not go on without the correction
            assertFalse((Boolean) field(op, "gslcSeamStepsEstimated").get(op));
            assertFails(() -> invoke(op, "estimateGslcSeamStepsOnce"));
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testSeamMeasurementStaysOptional() throws Exception {
        // the bands are smaller than the scene given below: every window fails and is skipped
        final InterferogramOp op = seamOperator();
        invoke(op, "estimateGslcSeamStepsOnce");
        assertTrue("the seam rows were searched: " + dem.reads, dem.reads.get() > 3);
        assertTrue((Boolean) field(op, "gslcSeamStepsEstimated").get(op));
    }

    private InterferogramOp seamOperator() throws Exception {
        final InterferogramOp op = interferogram();
        op.getTargetProduct();
        // a scene wide enough to be measured, with the burst boundary half way down
        set(op, "sourceProduct", new Product("wide", "GSLC", 800, 400));
        final double seam = 82265.66;
        set(op, "gslcBurstStartSod", new double[]{seam - 3, seam});
        set(op, "gslcBurstEndSod", new double[]{seam, seam + 3});
        dem.reads.set(0);
        return op;
    }

    /** Any no-data value must mark the missing part of the DEM, not only whole numbers. */
    @Test
    @STTM("SNAP-4411")
    public void testTopoPhaseIgnoresMissingElevation() throws Exception {
        dem.hills = true;
        topoPhase(NO_DATA);
        dem.eastEdge = (dem.minX + dem.maxX) / 2;       // no elevation in the eastern half of the tile
        final double[][] expected = topoPhase(NO_DATA);
        assertTrue("topographic phase in the half with elevation", maxAbs(expected) > 0.01);
        for (final double noData : new double[]{-9999.9, -3.4028234663852886E38, -1e20, Double.NaN}) {
            final double[][] actual = topoPhase(noData);
            for (int i = 0; i < expected.length; i++) {
                assertArrayEquals("no-data " + noData + ", line " + i, expected[i], actual[i], 1e-9);
            }
        }
    }

    private static double maxAbs(final double[][] data) {
        double max = 0;
        for (final double[] row : data) {
            for (final double v : row) {
                max = Math.max(max, Math.abs(v));
            }
        }
        return max;
    }

    private double[][] topoPhase(final double noData) throws Exception {
        final Product p = TestGslcFlattenedStack.newStack(false, false, false);
        final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(p);
        final MetadataElement sec = p.getMetadataRoot().getElement(AbstractMetadata.SECONDARY_METADATA_ROOT).getElementAt(0);
        final SLCImage meta = new SLCImage(abs, p);
        final Orbit orbit = new Orbit(abs, 3);
        final double sampling = Math.toRadians(1.0 / TestDem.PIXELS_PER_DEGREE);
        final Window window = new Window(0, 63, 0, 2047);
        final DemTile tile = TopoPhase.getDEMTile(window, meta, orbit, dem.model, noData, sampling, sampling, "100");
        if (!Double.isInfinite(dem.eastEdge)) {
            final double[] row = tile.getData()[tile.getData().length / 2];
            assertEquals("missing in the east", noData, row[row.length - 1], 0);
            assertEquals("present in the west", 100, row[0], 51);
        }
        return TopoPhase.computeTopoPhase(meta, orbit, new SLCImage(sec, p), new Orbit(sec, 3), window, tile, false).demPhase;
    }

    private DemTile demTile() throws Exception {
        final Product p = TestGslcFlattenedStack.newStack(false, false, false);
        final SLCImage meta = new SLCImage(AbstractMetadata.getAbstractedMetadata(p), p);
        final Orbit orbit = new Orbit(AbstractMetadata.getAbstractedMetadata(p), 3);
        final double sampling = Math.toRadians(1.0 / TestDem.PIXELS_PER_DEGREE);
        return TopoPhase.getDEMTile(new Window(0, SIZE - 1, 0, SIZE - 1), meta, orbit, dem.model, NO_DATA,
                sampling, sampling, "100");
    }

    @Test
    @STTM("SNAP-4411")
    public void testTopoPhaseDemTileFailsWithTheDem() throws Exception {
        assertNotNull(demTile());
        final int reads = dem.reads.get();
        for (final int failAt : new int[]{1, reads}) {      // height statistics; the DEM tile itself
            dem.failAtRead = failAt;
            assertFails(this::demTile);
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testTopoPhaseDemTileWithoutElevation() throws Exception {
        dem.height = Double.NaN;
        final DemTile tile = demTile();
        assertNotNull(tile);
        for (final double[] row : tile.getData()) {
            for (final double h : row) {
                assertEquals(NO_DATA, h, 0.0);
            }
        }
    }

    /** The CPM may fall back to a plain polynomial, but not because the DEM cannot be read. */
    @Test
    @STTM("SNAP-4411")
    public void testWarpDemRefinementFailsWithTheDem() throws Exception {
        dem.failAtRead = 1;
        assertFails(() -> warp(12, 0));
    }

    /** GCPs without elevation are not refined: the DEM's no-data value is not a height. */
    @Test
    @STTM("SNAP-4411")
    public void testWarpWithoutElevationIsNotRefined() throws Exception {
        dem.height = 0;
        final float[] unrefined = warp(12, 0);
        dem.height = 3000;
        assertFalse("the refinement must matter", java.util.Arrays.equals(unrefined, warp(12, 0)));
        dem.height = Double.NaN;
        assertArrayEquals(unrefined, warp(12, 0), 0f);
        assertEquals("CPM", warpMethod);
    }

    /** With the DEM readable, a CPM that fails for another reason still falls back. */
    @Test
    @STTM("SNAP-4411")
    public void testWarpStillFallsBackForOtherFailures() throws Exception {
        warp(7, 7);
        assertEquals("Polynomial", warpMethod);
    }

    private String warpMethod;

    private float[] warp(final int numGcps, final double outlier) throws Exception {
        GCPManager.instance().removeAllGcpGroups();
        final Product src = TestGslcFlattenedStack.newStack(false, false, false);
        AbstractMetadata.getAbstractedMetadata(src).setAttributeInt(AbstractMetadata.coregistered_stack, 1);
        AbstractMetadata.getAbstractedMetadata(src).setAttributeString("processed_slave", "i_VV_sec1_24Jun2026");
        final double[][] pos = {{10, 10}, {50, 12}, {30, 30}, {12, 52}, {52, 50}, {31, 8},
                {20, 40}, {44, 22}, {8, 30}, {56, 34}, {26, 56}, {40, 46}};
        for (int k = 0; k < numGcps; k++) {
            addGcp(src.getBand("i_VV_ref_23Jun2026"), "gcp_" + k, pos[k]);
            addGcp(src.getBand("i_VV_sec1_24Jun2026"), "gcp_" + k,
                    new double[]{pos[k][0] + 1.5 + (k == 3 ? outlier : 0), pos[k][1] - 1.5});
        }
        final WarpOp op = new WarpOp();
        op.setSourceProduct(src);
        op.setParameter("rmsThreshold", 0.05f);
        op.setParameter("demRefinement", true);
        op.setParameter("demName", dem.name);
        final Product target = op.getTargetProduct();
        final float[] pixels = new float[SIZE * SIZE];
        target.getBand("i_VV_sec1_24Jun2026").readPixels(0, 0, SIZE, SIZE, pixels);
        warpMethod = AbstractMetadata.getBandAbsMetadata(AbstractMetadata.getAbstractedMetadata(target),
                "i_VV_sec1_24Jun2026", false).getElement("WarpData").getAttributeString("warpMethod");
        return pixels;
    }

    /** DEMFactory.getLocalDEM of snap-engine turned read failures into no-data before its own dem-fixes. */
    private boolean localDemReportsFailures() throws Exception {
        final Product p = TestGslcFlattenedStack.newStack(false, false, false);
        dem.reads.set(0);
        try {
            DEMFactory.getLocalDEM(dem.model, NO_DATA, null, new TileGeoreferencing(p, 0, 0, 4, 4), 1, 1, 2, 2, p,
                    true, new double[4][4]);
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    /** The StaMPS export must not report success without its DEM. */
    @Test
    @STTM("SNAP-4411")
    public void testStampsExportFailsWithTheDem() throws Exception {
        final Product src = slcStack();
        final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(src);
        abs.setAttributeDouble(AbstractMetadata.range_spacing, 200);
        abs.setAttributeDouble(AbstractMetadata.azimuth_spacing, 200);
        src.addTiePointGrid(new TiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE, 2, 2, 0, 0, SIZE, SIZE,
                new float[]{35, 35, 35, 35}));
        final ProjectedDEM projected = new ProjectedDEM("projected_dem", src);
        set(projected, "dem", dem.model);
        set(projected, "demNoDataValue", (double) NO_DATA);
        set(projected, "isElevationModelAvailable", true);

        final StampsExportOp op = new StampsExportOp();
        final File folder = temp.newFolder();
        set(op, "targetFolder", folder);
        set(op, "projectedDEM", projected);
        final Constructor<?> info = Class.forName(StampsExportOp.class.getName() + "$WriterInfo")
                .getDeclaredConstructor(String.class, String.class, Product.class);
        info.setAccessible(true);
        set(op, "projectedDEMInfo", info.newInstance("dem", "projected_dem", projected.getTargetProduct()));
        try {
            dem.failAtRead = 1;
            dem.failure = new CancellationException();
            for (int tile = 0; tile < 2; tile++) {
                dem.reads.set(0);
                try {
                    invoke(op, "writeProjectedDEM");
                    fail("the cancellation was hidden");
                } catch (CancellationException e) {
                    assertSame(dem.failure, e);
                }
                assertFalse((Boolean) field(op, "projectedDEMWritten").get(op));
            }

            dem.failure = new IOException(TestDem.FAILURE);
            if (localDemReportsFailures()) {
                dem.reads.set(0);
                try {
                    invoke(op, "writeProjectedDEM");
                    fail("the DEM failure was hidden");
                } catch (OperatorException e) {
                    assertTrue(e.getMessage(), e.getMessage().contains(TestDem.FAILURE));
                }
            }
            dem.failAtRead = -1;

            // no elevation model at all
            set(projected, "isElevationModelAvailable", false);
            final ElevationModelRegistry registry = ElevationModelRegistry.getInstance();
            final String demName = (String) field(projected, "demName").get(projected);
            final ElevationModelDescriptor descriptor = registry.getDescriptor(demName);
            if (descriptor != null) {
                registry.removeDescriptor(descriptor);
            }
            try {
                invoke(op, "writeProjectedDEM");
                fail("the missing DEM was hidden");
            } catch (OperatorException e) {
                assertTrue(e.getMessage(), e.getMessage().contains(demName));
            } finally {
                if (descriptor != null) {
                    registry.addDescriptor(descriptor);
                }
            }
            assertFalse((Boolean) field(op, "projectedDEMWritten").get(op));

            set(projected, "dem", dem.model);
            set(projected, "isElevationModelAvailable", true);
            invoke(op, "writeProjectedDEM");
            assertTrue((Boolean) field(op, "projectedDEMWritten").get(op));
        } finally {
            op.dispose();
        }
        final Band band = projected.getElevationBand();
        assertEquals(100, band.getData().getElemDoubleAt(band.getData().getNumElems() / 2), 1e-3);
        boolean written = false;
        for (final File f : new File(folder, "dem").listFiles()) {
            written |= !f.getName().endsWith(".par") && f.length() == 4L * band.getData().getNumElems();
        }
        assertTrue("float samples of the whole DEM", written);
    }

    /** How tolerant code, such as the bias estimation of a stack, tells a DEM failure from its own. */
    @Test
    @STTM("SNAP-4411")
    public void testDemFailureIsFoundInTheCauses() {
        DemReadException.rethrow(new OperatorException("ESD failed", new RuntimeException("no overlap")));
        final DemReadException failure = new DemReadException(new IOException(TestDem.FAILURE));
        try {
            DemReadException.rethrow(new OperatorException("ESD", new RuntimeException(new OperatorException(failure))));
            fail("the DEM failure was hidden");
        } catch (DemReadException e) {
            assertSame(failure, e);
        }
    }

    private static void addGcp(final Band band, final String name, final double[] pos) {
        GCPManager.instance().getGcpGroup(band).add(Placemark.createPointPlacemark(GcpDescriptor.getInstance(),
                name, name, "", new PixelPos(pos[0], pos[1]), null, null));
    }

    /** Every tile must fail, naming the DEM that was asked for. */
    @Test
    @STTM("SNAP-4411")
    public void testCoregistrationFailsWithoutElevationModel() throws Exception {
        final File missing = new File(temp.getRoot(), "missing_dem.tif");
        for (final boolean external : new boolean[]{false, true}) {
            final DEMAssistedCoregistrationOp op = new DEMAssistedCoregistrationOp();
            final Product[] sources = {slcStack(), slcStack()};
            for (final Product p : sources) {
                final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(p);
                abs.setAttributeString(AbstractMetadata.MISSION, "TSX1");
                abs.setAttributeDouble(AbstractMetadata.range_spacing, 200);
                abs.setAttributeDouble(AbstractMetadata.azimuth_spacing, 200);
            }
            op.setSourceProducts(sources);
            op.setParameter("demName", external ? dem.name : "no such DEM");
            if (external) {
                op.setParameter("externalDEMFile", missing);
            }
            final Product target = op.getTargetProduct();
            final Band band = target.getBandAt(target.getNumBands() - 1);     // of the secondary
            for (int tile = 0; tile < 2; tile++) {
                try {
                    band.readPixels(0, 0, SIZE, SIZE, new float[SIZE * SIZE]);
                    fail("the missing DEM was hidden");
                } catch (DemReadException e) {
                    assertTrue(e.getMessage(), e.getMessage().startsWith("Unable to load elevation model '" +
                            (external ? missing.getPath() : "no such DEM") + "'"));
                    assertNotNull(e.getCause());
                }
            }
        }
    }

    private static Field field(final Object op, final String name) throws Exception {
        final Field f = op.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static void set(final Object op, final String name, final Object value) throws Exception {
        field(op, name).set(op, value);
    }

    private static void invoke(final Operator op, final String name) throws Exception {
        final Method m = op.getClass().getDeclaredMethod(name);
        m.setAccessible(true);
        try {
            m.invoke(op);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException) {
                throw (RuntimeException) e.getCause();
            }
            throw e;
        }
    }

    /** A global DEM of constant height whose n-th read can be made to fail. */
    private static class TestDem implements ElevationModelDescriptor {

        static final String FAILURE = "tile download failed";
        static final int PIXELS_PER_DEGREE = 1200;

        final AtomicInteger reads = new AtomicInteger();
        final String name = "Read failure test DEM";
        double height = 100;
        boolean hills;              // so that the topographic phase varies
        double eastEdge = Double.POSITIVE_INFINITY;     // no elevation beyond
        double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;    // of the samples read
        boolean invalidPositions;
        int failAtRead = -1;
        Exception failure = new IOException(FAILURE);

        final ElevationModel model = new ElevationModel() {
            @Override
            public ElevationModelDescriptor getDescriptor() {
                return TestDem.this;
            }

            private double read() throws Exception {
                if (reads.incrementAndGet() == failAtRead) {
                    throw failure;
                }
                return height;
            }

            @Override
            public double getElevation(final GeoPos geoPos) throws Exception {
                return read();
            }

            @Override
            public double getSample(final double x, final double y) throws Exception {
                final double h = read();
                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x);
                return x > eastEdge ? Double.NaN : hills ? h + 50 * Math.sin(x) * Math.cos(y) : h;
            }

            @Override
            public boolean getSamples(final int[] x, final int[] y, final double[][] samples) {
                throw new UnsupportedOperationException();
            }

            @Override
            public PixelPos getIndex(final GeoPos g) {
                if (invalidPositions) {
                    return new PixelPos(Double.NaN, Double.NaN);
                }
                return new PixelPos((g.lon + 180) * PIXELS_PER_DEGREE, (90 - g.lat) * PIXELS_PER_DEGREE);
            }

            @Override
            public GeoPos getGeoPos(final PixelPos p) {
                return new GeoPos(90 - p.y / PIXELS_PER_DEGREE, p.x / PIXELS_PER_DEGREE - 180);
            }

            @Override
            public Resampling getResampling() {
                return Resampling.BILINEAR_INTERPOLATION;
            }

            @Override
            public void dispose() {
            }
        };

        @Override
        public ElevationModel createDem(final Resampling resampling) {
            return model;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public float getNoDataValue() {
            return NO_DATA;
        }

        @Override
        public int getRasterWidth() {
            return 360 * PIXELS_PER_DEGREE;
        }

        @Override
        public int getRasterHeight() {
            return 180 * PIXELS_PER_DEGREE;
        }

        @Override
        public int getTileWidthInDegrees() {
            return 1;
        }

        @Override
        public int getTileWidth() {
            return PIXELS_PER_DEGREE;
        }

        @Override
        public int getNumXTiles() {
            return 360;
        }

        @Override
        public int getNumYTiles() {
            return 180;
        }

        @Override
        public boolean canBeDownloaded() {
            return false;
        }

        @Override
        public File getDemInstallDir() {
            return null;
        }
    }
}
