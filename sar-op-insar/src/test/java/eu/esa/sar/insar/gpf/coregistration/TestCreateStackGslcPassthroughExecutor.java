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
import eu.esa.sar.commons.test.ProcessorTest;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.OperatorSpiRegistry;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import static eu.esa.sar.insar.gpf.coregistration.TestCreateStackTiePointGeocoded.addComplexBands;
import static eu.esa.sar.insar.gpf.coregistration.TestCreateStackTiePointGeocoded.createRadarGeometryProduct;
import static eu.esa.sar.insar.gpf.coregistration.TestCreateStackTiePointGeocoded.createTiePointGeocodedProduct;
import static eu.esa.sar.insar.gpf.coregistration.TestCreateStackTiePointGeocoded.disposeAll;
import static eu.esa.sar.insar.gpf.coregistration.TestCreateStackTiePointGeocoded.gpfExecutor;
import static org.junit.Assert.*;

/**
 * The GSLC auto-coregistration path of CreateStack chains {@code GSLC-Terrain-Correction} in memory and
 * swaps GPF's operator executor for a passthrough while it does. The real GSLC operator lives in
 * sar-op-sar-processing, which depends on this module and is therefore not on its test classpath, so a
 * stand-in operator is registered under the {@code GSLC-Terrain-Correction} alias for these tests. It
 * records the executor it sees and builds a geocoded complex product on the reference's grid.
 */
public class TestCreateStackGslcPassthroughExecutor extends ProcessorTest {

    private static final OperatorSpi createStackSpi = new CreateStackOp.Spi();

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final OperatorSpi fakeGslcSpi = new OperatorSpi(FakeGslcOp.class) {
    };

    @Before
    public void registerFakeGslcOperator() {
        FakeGslcOp.reset();
        assertNull("a real GSLC-Terrain-Correction is registered; the stand-in would not be used",
                registry().getOperatorSpi("GSLC-Terrain-Correction"));
        assertTrue(registry().addOperatorSpi(fakeGslcSpi));
    }

    @After
    public void unregisterFakeGslcOperator() {
        registry().removeOperatorSpi(fakeGslcSpi);
        // products the stand-in read from disk or built, unless the operator under test disposed them
        for (final Product p : FakeGslcOp.sources) {
            if (p.getProductReader() != null) {
                p.dispose();
            }
        }
        for (final Product p : FakeGslcOp.targets) {
            if (p.getSceneGeoCoding() != null) {
                p.dispose();
            }
        }
        FakeGslcOp.reset();
    }

    private static OperatorSpiRegistry registry() {
        return GPF.getDefaultInstance().getOperatorSpiRegistry();
    }

    /**
     * Complex geocoded reference + radar-geometry SLC secondary: the secondary is geocoded through the
     * chained GSLC operator. The passthrough executor must already be installed when that operator is
     * built, stay installed for the life of the stack, and be replaced by the original on dispose().
     */
    @Test
    @STTM("SNAP-4380")
    public void testPassthroughExecutorIsHeldUntilDispose() throws Exception {
        final Object before = gpfExecutor();
        final Product ref = createComplexGeocodedProduct("gslc_ref", null);
        final Product sec = createRadarGeometryProduct();
        addComplexBands(sec);
        final CreateStackOp op = (CreateStackOp) createStackSpi.createOperator();
        op.setSourceProducts(ref, sec);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        try {
            assertNotNull(op.getTargetProduct());

            assertEquals("the GSLC stand-in should have geocoded the secondary once", 1, FakeGslcOp.executorsSeen.size());
            final Object duringBuild = FakeGslcOp.executorsSeen.get(0);
            assertTrue("the passthrough executor must be installed before the GSLC operator is built",
                    duringBuild != null && Proxy.isProxyClass(duringBuild.getClass()));
            assertSame("the passthrough executor must be held after initialize()", duringBuild, rawGpfExecutor());

            // Object methods on the passthrough must behave, not return null (hashCode would NPE)
            assertNotNull(duringBuild.toString());
            assertTrue(duringBuild.toString().contains("passthrough"));
            assertEquals(System.identityHashCode(duringBuild), duringBuild.hashCode());
            assertTrue(duringBuild.equals(duringBuild));
            assertFalse(duringBuild.equals(before));
            assertFalse(duringBuild.equals(null));
        } finally {
            op.dispose();
            disposeAll(ref, sec);
        }
        assertSame("dispose() must restore GPF's original executor", before, gpfExecutor());
    }

    /**
     * When initialize() fails after the chained GSLC products were built, the bias=0 placeholder, the
     * reloaded reference SLC and the reloaded secondary SLC must be disposed, and the executor restored.
     */
    @Test
    @STTM("SNAP-4380")
    public void testFailedInitializeDisposesChainedProducts() throws Exception {
        final Object before = gpfExecutor();
        final File slcFile = writeRadarSlc();
        final Product ref = createComplexGeocodedProduct("gslc_ref", slcFile);
        // a geocoded secondary that is not co-lattice with the reference (tie-point geo-coding), stamped
        // with its source SLC, so CreateStack reloads that SLC and re-geocodes it
        final Product sec = createComplexGeocodedProduct("gslc_sec", slcFile);
        final CreateStackOp op = (CreateStackOp) createStackSpi.createOperator();
        op.setSourceProducts(ref, sec);
        FakeGslcOp.createStack = op;
        // fails after the placeholder is built: only Master extents are allowed without resampling
        op.setTestParameters(CreateStackOp.MIN_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        try {
            op.getTargetProduct();
            fail("MIN_EXTENT without resampling must be refused");
        } catch (OperatorException expected) {
            assertTrue(String.valueOf(expected.getMessage()).contains("Master extents"));
        } finally {
            disposeAll(ref, sec);
        }

        assertEquals("the secondary should have been re-geocoded from its reloaded SLC",
                1, FakeGslcOp.targets.size());
        final Product placeholder = FakeGslcOp.targets.get(0);
        assertNull("the placeholder GSLC must be disposed when initialize() fails", placeholder.getSceneGeoCoding());
        final Product reloadedSecondarySlc = FakeGslcOp.sources.get(0);
        assertNull("the reloaded secondary SLC must be disposed when initialize() fails",
                reloadedSecondarySlc.getProductReader());
        assertNull("the reloaded reference SLC must be released when initialize() fails",
                readField(op, "reloadedMasterSlcForBias"));
        assertEquals("the reference SLC should have been reloaded while the secondary was geocoded",
                1, FakeGslcOp.reloadedReferencesSeen.size());
        final Product reloadedReferenceSlc = FakeGslcOp.reloadedReferencesSeen.get(0);
        assertNotNull(reloadedReferenceSlc);
        assertNull("the reloaded reference SLC must be disposed when initialize() fails",
                reloadedReferenceSlc.getProductReader());
        assertSame("a failed initialize() must restore GPF's executor", before, gpfExecutor());
    }

    /**
     * When the passthrough executor cannot be installed, CreateStack must remember it: one warning,
     * not one install attempt and warning per secondary.
     */
    @Test
    @STTM("SNAP-4380")
    public void testFailedExecutorSwapIsNotRetriedPerSecondary() throws Exception {
        final Object before = gpfExecutor();
        final List<String> warnings = new ArrayList<>();
        final Handler handler = new Handler() {
            @Override
            public void publish(final LogRecord r) {
                if (r.getLevel().intValue() >= Level.WARNING.intValue()) {
                    warnings.add(r.getMessage());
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
        final String fieldName = CreateStackOp.gpfExecutorFieldName;
        CreateStackOp.gpfExecutorFieldName = "noSuchExecutorField";
        final Product ref = createComplexGeocodedProduct("gslc_ref", null);
        final Product sec1 = createRadarGeometryProduct();
        addComplexBands(sec1);
        final Product sec2 = createRadarGeometryProduct();
        sec2.setName("radar_slc_2");
        addComplexBands(sec2);
        final CreateStackOp op = (CreateStackOp) createStackSpi.createOperator();
        op.setSourceProducts(ref, sec1, sec2);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        try {
            try {
                op.getTargetProduct();
            } catch (OperatorException e) {
                // only the executor swap is under test here
            }
            assertEquals("both secondaries should have been geocoded", 2, FakeGslcOp.executorsSeen.size());
        } finally {
            op.dispose();
            CreateStackOp.gpfExecutorFieldName = fieldName;
            SystemUtils.LOG.removeHandler(handler);
            disposeAll(ref, sec1, sec2);
        }
        long swapWarnings = 0;
        for (final String w : warnings) {
            if (String.valueOf(w).contains("failed to install passthrough GPF executor")) {
                swapWarnings++;
            }
        }
        assertEquals("the failed swap must be reported once: " + warnings, 1, swapWarnings);
        assertSame(before, gpfExecutor());
    }

    private File writeRadarSlc() throws Exception {
        final Product slc = createRadarGeometryProduct();
        addComplexBands(slc);
        final File file = new File(tmp.getRoot(), "radar_slc.dim");
        try {
            ProductIO.writeProduct(slc, file, "BEAM-DIMAP", false);
        } finally {
            slc.dispose();
        }
        return file;
    }

    private static Product createComplexGeocodedProduct(final String name, final File sourceSlc) {
        final Product p = createTiePointGeocodedProduct(name, 10.0, 50.0, true);
        addComplexBands(p);
        if (sourceSlc != null) {
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(p);
            abs.setAttributeString("gslc_source_slc_path", sourceSlc.getAbsolutePath());
        }
        return p;
    }

    private static Object rawGpfExecutor() throws Exception {
        final Field f = GPF.class.getDeclaredField("operatorExecutor");
        f.setAccessible(true);
        return f.get(GPF.getDefaultInstance());
    }

    private static Object readField(final Object target, final String name) throws Exception {
        final Field f = CreateStackOp.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    /** Stand-in for GSLC-Terrain-Correction: a geocoded complex product on the reference's grid. */
    @OperatorMetadata(alias = "GSLC-Terrain-Correction", internal = true)
    public static class FakeGslcOp extends Operator {

        static final List<Object> executorsSeen = new ArrayList<>();
        static final List<Product> sources = new ArrayList<>();
        static final List<Product> targets = new ArrayList<>();
        /** CreateStack's reloaded reference SLC as it was while this operator was built. */
        static final List<Product> reloadedReferencesSeen = new ArrayList<>();
        /** The CreateStack under test, when a test wants its reloaded reference SLC recorded. */
        static CreateStackOp createStack;

        @SourceProduct
        private Product sourceProduct;

        static void reset() {
            executorsSeen.clear();
            sources.clear();
            targets.clear();
            reloadedReferencesSeen.clear();
            createStack = null;
        }

        @Override
        public void initialize() throws OperatorException {
            try {
                executorsSeen.add(rawGpfExecutor());
                if (createStack != null) {
                    reloadedReferencesSeen.add((Product) readField(createStack, "reloadedMasterSlcForBias"));
                }
            } catch (Exception e) {
                throw new OperatorException(e);
            }
            sources.add(sourceProduct);
            final Product target = createComplexGeocodedProduct(sourceProduct.getName() + "_GSLC", null);
            targets.add(target);
            setTargetProduct(target);
        }
    }
}
