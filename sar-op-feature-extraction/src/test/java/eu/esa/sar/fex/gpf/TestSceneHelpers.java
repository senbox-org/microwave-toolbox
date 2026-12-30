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
package eu.esa.sar.fex.gpf;

import com.bc.ceres.core.NullProgressMonitor;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Tests of {@link ScenePass} and {@link BandSelector}. */
public class TestSceneHelpers {

    private static final int COUNT = 100000;

    private static final class Monitor extends NullProgressMonitor {
        private volatile boolean canceled;
        private int total;
        private int worked;

        @Override
        public void beginTask(final String name, final int totalWork) {
            total = totalWork;
        }

        @Override
        public void worked(final int work) {
            worked += work;
        }

        @Override
        public boolean isCanceled() {
            return canceled;
        }
    }

    @Test
    public void testRunsEverythingAndReportsProgress() throws Exception {
        final Monitor monitor = new Monitor();
        final AtomicInteger sum = new AtomicInteger();
        ScenePass.run(100, monitor, sum::addAndGet);
        assertEquals(4950, sum.get());
        assertEquals(100, monitor.total);
        assertEquals(100, monitor.worked);
    }

    @Test
    public void testCancelStopsTheRemainingWork() throws Exception {
        final Monitor monitor = new Monitor();
        final AtomicInteger done = new AtomicInteger();
        try {
            ScenePass.run(COUNT, monitor, i -> {
                done.incrementAndGet();
                monitor.canceled = true;
            });
            fail("canceled");
        } catch (CancellationException e) {
            assertTrue("" + done.get(), done.get() < COUNT / 2);
        }
    }

    @Test
    public void testFailureStopsTheRemainingWork() throws Exception {
        final AtomicInteger done = new AtomicInteger();
        final OperatorException failure = new OperatorException("test");
        try {
            ScenePass.run(COUNT, ProgressMonitor.NULL, i -> {
                done.incrementAndGet();
                throw failure;
            });
            fail("failed");
        } catch (OperatorException e) {
            assertSame(failure, e);
            assertTrue("" + done.get(), done.get() < COUNT / 2);
        }
    }

    /** Readers begin tasks on the monitor of their thread. That must not reach the progress of the whole run. */
    @Test
    public void testTasksOfReadersDoNotChangeTheProgress() throws Exception {
        final Monitor monitor = new Monitor();
        ScenePass.run(50, monitor, i -> {
            final ProgressMonitor inner = eu.esa.snap.core.util.ProgressMonitorContext.getCurrentProgressMonitor();
            inner.beginTask("read", 1000);
            inner.worked(1000);
            inner.done();
        });
        assertEquals(50, monitor.total);
        assertEquals(50, monitor.worked);
    }

    @Test
    public void testInterruptStopsTheRemainingWork() throws Exception {
        final AtomicInteger done = new AtomicInteger();
        final Thread thread = new Thread(() -> {
            try {
                ScenePass.run(COUNT, ProgressMonitor.NULL, i -> {
                    done.incrementAndGet();
                    try {
                        Thread.sleep(1);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                });
            } catch (Exception e) {
                // expected
            }
        });
        thread.start();
        while (done.get() == 0) {
            Thread.sleep(1);
        }
        thread.interrupt();
        thread.join(10000);
        Thread.sleep(200);
        final int stopped = done.get();
        Thread.sleep(200);
        assertEquals(stopped, done.get());
        assertTrue("" + stopped, stopped < COUNT);
    }

    /** The valid-pixel expression and the position of the tile are respected. */
    @Test
    public void testSampleReader() throws Exception {
        final Product product = new Product("p", "GRD", 40, 30);
        final Band band = product.addBand("b", "X + 100 * Y", ProductData.TYPE_FLOAT32);
        band.setValidPixelExpression("X > 20");
        final Product[] seen = new Product[1];
        final org.esa.snap.core.gpf.Operator operator = new org.esa.snap.core.gpf.Operator() {
            @Override
            public void initialize() {
                seen[0] = getSourceProduct("source");
                setTargetProduct(new Product("t", "t", 40, 30));
            }
        };
        operator.setSourceProduct("source", product);
        operator.getTargetProduct();
        final SampleReader reader = new SampleReader(operator, seen[0].getBand("b"), new java.awt.Rectangle(15, 7, 20, 10));
        assertTrue(Double.isNaN(reader.read(18, 9)));
        assertEquals(product.getBand("b").getSampleFloat(25, 9), reader.read(25, 9), 1e-3);
    }

    private static Product createProduct(final String... names) {
        final Product product = new Product("p", "GRD", 1, 1);
        for (final String name : names) {
            final Band band = product.addBand(name, ProductData.TYPE_FLOAT32);
            band.setUnit(name.endsWith("_db") ? Unit.INTENSITY_DB : Unit.INTENSITY);
        }
        return product;
    }

    private static String select(final Product product, final String... polarizations) {
        final Band band = BandSelector.findByPolarization(product, null, polarizations);
        return band != null ? band.getName() : null;
    }

    @Test
    public void testPrefersCalibratedBands() {
        assertEquals("Sigma0_VV", select(createProduct("Intensity_VV", "Gamma0_VV", "Sigma0_VV"), "vv", "hh"));
        assertEquals("Sigma0_HH", select(createProduct("Sigma0_HH", "Sigma0_VH"), "vv", "hh"));
        assertEquals("the dB version of the same band is no conflict",
                "Sigma0_VV", select(createProduct("Sigma0_VV", "Sigma0_VV_db"), "vv"));
        assertNull(select(createProduct("Sigma0_VH"), "vv", "hh"));
    }

    @Test
    public void testRejectsAmbiguousBands() {
        try {
            select(createProduct("Sigma0_VV_01Jan2026", "Sigma0_VV_13Jan2026"), "vv");
            fail("two dates");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Sigma0_VV_13Jan2026"));
        }
    }

    @Test
    public void testIgnoresInterferogramsAndMixedPolarizations() {
        assertEquals("Intensity_VV_01Jan2026", select(createProduct("Intensity_ifg_VV_01Jan2026_13Jan2026",
                "Intensity_VV_VH", "Intensity_VV_01Jan2026"), "vv"));
    }

    /** Secondary images are numbered per polarization in a stack, so only the date tells which belong together. */
    @Test
    public void testCrossPolOfAStack() {
        final Product product = createProduct("Sigma0_HV_ref_01Jan2026", "Sigma0_HH_ref_01Jan2026",
                "Sigma0_HH_sec1_13Jan2026", "Sigma0_HV_sec2_13Jan2026");
        assertEquals("Sigma0_HV_sec2_13Jan2026",
                BandSelector.findCrossPol(product, null, product.getBandAt(2)).getName());
        final Product otherDate = createProduct("Sigma0_HH_01Jan2026", "Sigma0_HV_13Jan2026");
        assertNull(BandSelector.findCrossPol(otherDate, null, otherDate.getBandAt(0)));
    }

    @Test
    public void testUnknownNamesComeLast() {
        assertEquals("Intensity_VV", select(createProduct("Span_VV", "Intensity_VV"), "vv"));
    }

    @Test
    public void testCrossPolBelongsToCoPol() {
        final Product product = createProduct("Sigma0_VV_01Jan2026", "Sigma0_VH_13Jan2026", "Sigma0_VH_01Jan2026");
        assertEquals("Sigma0_VH_01Jan2026", BandSelector.findCrossPol(product, null, product.getBandAt(0)).getName());
    }
}
