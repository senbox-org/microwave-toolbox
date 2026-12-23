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
package eu.esa.sar.insar.gpf.coregistration;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.OperatorSpiRegistry;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.SourceProducts;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.jlinda.core.geom.DemReadException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * The bias estimation of geocoded secondaries is optional and its failures are tolerated, but not a DEM that cannot
 * be read or a cancellation: the stack would silently be made without the bias.
 */
public class TestCreateStackDemFailure {

    private static RuntimeException backGeocodingFailure, terrainCorrectionFailure;
    private static double shift;

    private final Map<String, OperatorSpi> replaced = new HashMap<>();

    @Before
    public void setUp() {
        backGeocodingFailure = null;
        terrainCorrectionFailure = null;
        shift = 0;
        final OperatorSpiRegistry registry = GPF.getDefaultInstance().getOperatorSpiRegistry();
        register(registry, "Back-Geocoding", new BackGeocoding.Spi());
        register(registry, "Enhanced-Spectral-Diversity", new SpectralDiversity.Spi());
        register(registry, "GSLC-Terrain-Correction", new TerrainCorrection.Spi());
    }

    private void register(final OperatorSpiRegistry registry, final String alias, final OperatorSpi spi) {
        replaced.put(alias, registry.getOperatorSpi(alias));
        registry.addOperatorSpi(alias, spi);
    }

    @After
    public void tearDown() {
        final OperatorSpiRegistry registry = GPF.getDefaultInstance().getOperatorSpiRegistry();
        for (final Map.Entry<String, OperatorSpi> e : replaced.entrySet()) {
            registry.removeOperatorSpi(registry.getOperatorSpi(e.getKey()));
            if (e.getValue() != null) {
                registry.addOperatorSpi(e.getKey(), e.getValue());
            }
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testDemFailureDuringBiasEstimation() throws Exception {
        final DemReadException failure = new DemReadException(new IOException("tile download failed"));
        backGeocodingFailure = new OperatorException("Back-Geocoding", failure);
        final CreateStackOp op = stack();
        try {
            op.doExecute(ProgressMonitor.NULL);
            fail("the DEM failure was hidden");
        } catch (DemReadException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("tile download failed"));
            assertTrue(e.getMessage(), e.getMessage().contains("Copernicus 30m Global DEM"));
            assertTrue(e.getMessage(), e.getMessage().contains("skipBiasEstimation"));
            assertSame(failure, e.getCause());
        }
        assertFalse(done(op));
        assertEquals(1, ((List<?>) field("pendingBiasJobs").get(op)).size());
        op.dispose();       // frees the products still queued
        assertEquals(0, ((List<?>) field("pendingBiasJobs").get(op)).size());

        // the way out that the message gives
        final CreateStackOp geometryOnly = stack();
        field("skipBiasEstimation").set(geometryOnly, true);
        geometryOnly.doExecute(ProgressMonitor.NULL);
        assertTrue(done(geometryOnly));
    }

    @Test
    @STTM("SNAP-4411")
    public void testCancellationDuringBiasEstimation() throws Exception {
        final CancellationException cancellation = new CancellationException();
        backGeocodingFailure = new OperatorException("Back-Geocoding", cancellation);
        final CreateStackOp op = stack();
        try {
            op.doExecute(ProgressMonitor.NULL);
            fail("the cancellation was hidden");
        } catch (CancellationException e) {
            assertSame(cancellation, e);
        }
        assertFalse(done(op));
    }

    @Test
    @STTM("SNAP-4411")
    public void testDemFailureWhileGeocodingWithTheBias() throws Exception {
        shift = 1.5;
        terrainCorrectionFailure = new DemReadException(new IOException("tile download failed"));
        final CreateStackOp op = stack();
        try {
            op.doExecute(ProgressMonitor.NULL);
            fail("the DEM failure was hidden");
        } catch (DemReadException e) {
            assertSame(terrainCorrectionFailure, e);
        }
        assertFalse(done(op));
    }

    /** A single burst has no overlaps to estimate from, for example. */
    @Test
    @STTM("SNAP-4411")
    public void testOtherFailuresAreTolerated() throws Exception {
        backGeocodingFailure = new OperatorException("no burst overlaps");
        final CreateStackOp op = stack();
        op.doExecute(ProgressMonitor.NULL);
        assertTrue(done(op));

        backGeocodingFailure = null;
        shift = 1.5;
        terrainCorrectionFailure = new OperatorException("cannot geocode");
        final CreateStackOp op2 = stack();
        op2.doExecute(ProgressMonitor.NULL);
        assertTrue(done(op2));
    }

    @SuppressWarnings("unchecked")
    private static CreateStackOp stack() throws Exception {
        final CreateStackOp op = new CreateStackOp();
        final Product reference = burstProduct("reference"), secondary = burstProduct("secondary");
        field("sourceProduct").set(op, new Product[]{reference, secondary});
        field("referenceProduct").set(op, reference);
        field("reloadedMasterSlcForBias").set(op, burstProduct("reference_slc"));
        final Constructor<?> job = Class.forName(CreateStackOp.class.getName() + "$PendingBiasJob")
                .getDeclaredConstructor(int.class, Product.class, boolean.class, Product.class);
        job.setAccessible(true);
        ((List<Object>) field("pendingBiasJobs").get(op)).add(job.newInstance(1, secondary, false, secondary));
        return op;
    }

    private static Product burstProduct(final String name) {
        final Product p = new Product(name, "SLC", 8, 8);
        p.addBand("i_IW1_VV", ProductData.TYPE_FLOAT32);
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        abs.setAttributeString(AbstractMetadata.MISSION, "SENTINEL-1A");
        MetadataElement e = AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot());
        for (final String child : new String[]{"annotation", "s1a-iw1", "product", "swathTiming", "burstList"}) {
            final MetadataElement c = new MetadataElement(child);
            e.addElement(c);
            e = c;
        }
        e.setAttributeString("count", "2");
        return p;
    }

    private static boolean done(final CreateStackOp op) throws Exception {
        return (Boolean) field("biasJobsRan").get(op);
    }

    private static Field field(final String name) throws Exception {
        final Field f = CreateStackOp.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    @OperatorMetadata(alias = "Back-Geocoding")
    public static class BackGeocoding extends Operator {
        @SourceProducts
        private Product[] sourceProducts;
        @TargetProduct
        private Product targetProduct;
        @Parameter
        private String demName;
        @Parameter
        private String resamplingType;

        @Override
        public void initialize() {
            assertEquals("Copernicus 30m Global DEM", demName);
            if (backGeocodingFailure != null) {
                throw backGeocodingFailure;
            }
            targetProduct = burstProduct("stack");
        }

        public static class Spi extends OperatorSpi {
            public Spi() {
                super(BackGeocoding.class);
            }
        }
    }

    @OperatorMetadata(alias = "Enhanced-Spectral-Diversity")
    public static class SpectralDiversity extends Operator {
        @SourceProduct
        private Product sourceProduct;
        @TargetProduct
        private Product targetProduct;
        @Parameter
        private boolean doNotWriteTargetBands;

        @Override
        public void initialize() {
            targetProduct = burstProduct("esd");
            MetadataElement e = AbstractMetadata.getAbstractedMetadata(targetProduct);
            for (final String child : new String[]{"ESD Measurement", "pair", "Overall_Range_Azimuth_Shift", "IW1"}) {
                final MetadataElement c = new MetadataElement(child);
                e.addElement(c);
                e = c;
            }
            e.setAttributeDouble("rangeShift", shift);
            e.setAttributeDouble("azimuthShift", shift);
        }

        public static class Spi extends OperatorSpi {
            public Spi() {
                super(SpectralDiversity.class);
            }
        }
    }

    @OperatorMetadata(alias = "GSLC-Terrain-Correction")
    public static class TerrainCorrection extends Operator {
        @SourceProduct
        private Product sourceProduct;
        @TargetProduct
        private Product targetProduct;

        @Override
        public void initialize() {
            throw terrainCorrectionFailure;
        }

        public static class Spi extends OperatorSpi {
            public Spi() {
                super(TerrainCorrection.class);
            }
        }
    }
}
