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
import com.bc.ceres.test.LongTestRunner;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GcpDescriptor;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Placemark;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.ProductNodeGroup;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.jlinda.core.coregistration.SimpleLUT;
import org.junit.Test;
import org.junit.runner.RunWith;

import javax.media.jai.JAI;
import java.awt.Dimension;
import java.awt.image.RenderedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Times WarpOp's plain-Java path against the JAI path on a synthetic 2048x2048 complex stack (CC6P, order 1,
 * 512-px tiles), single-threaded and on all cores. Run with {@code -Denable.long.tests=true}.
 */
@RunWith(LongTestRunner.class)
public class WarpJavaPathTimingLongTest {

    static {
        TestUtils.initTestEnvironment();
    }

    private static final int N = 2048;
    private static final int TILE = 512;
    private static final int CORES = Runtime.getRuntime().availableProcessors();
    private static final String SEC_I = "i_VV_sec1_13Jan2020";
    private static final String SEC_Q = "q_VV_sec1_13Jan2020";

    private static Band addBand(Product p, String name, String unit, long seed) {
        final Random r = new Random(seed);
        final float[] data = new float[N * N];
        for (int i = 0; i < data.length; i++) {
            data[i] = (float) (r.nextGaussian() * 300.0);
        }
        final Band b = new Band(name, ProductData.TYPE_FLOAT32, N, N);
        b.setUnit(unit);
        b.setRasterData(ProductData.createInstance(data));
        p.addBand(b);
        return b;
    }

    private static Product stack() {
        final Product p = new Product("stack", "SLC", N, N);
        p.setPreferredTileSize(new Dimension(TILE, TILE));
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        absRoot.setAttributeInt(AbstractMetadata.coregistered_stack, 1);
        absRoot.setAttributeString("processed_slave", SEC_I);
        final Band refI = addBand(p, "i_VV_ref_01Jan2020", Unit.REAL, 1);
        addBand(p, "q_VV_ref_01Jan2020", Unit.IMAGINARY, 2);
        final Band secI = addBand(p, SEC_I, Unit.REAL, 3);
        addBand(p, SEC_Q, Unit.IMAGINARY, 4);
        final ProductNodeGroup<Placemark> refGcps = GCPManager.instance().getGcpGroup(refI);
        final ProductNodeGroup<Placemark> secGcps = GCPManager.instance().getGcpGroup(secI);
        int k = 0;
        for (int i = 0; i < 7; i++) {
            for (int j = 0; j < 7; j++) {
                final double x = 40 + j * (N - 80) / 6.0;
                final double y = 40 + i * (N - 80) / 6.0;
                final String name = "gcp_" + k++;
                refGcps.add(Placemark.createPointPlacemark(GcpDescriptor.getInstance(), name, name, "",
                        new PixelPos(x, y), null, null));
                secGcps.add(Placemark.createPointPlacemark(GcpDescriptor.getInstance(), name, name, "",
                        new PixelPos(x * 1.0005 + 1.37, y - 0.81), null, null));
            }
        }
        return p;
    }

    /** WarpOp on a fresh stack: all tiles of both secondary bands from {@code parallelism} threads. */
    private static long time(boolean useJai, int parallelism, long[] javaTiles) throws Exception {
        if (useJai) {
            System.setProperty(WarpOp.USE_JAI_PROPERTY, "true");
        } else {
            System.clearProperty(WarpOp.USE_JAI_PROPERTY);
        }
        JAI.getDefaultInstance().getTileCache().flush();
        JAI.getDefaultInstance().getTileScheduler().setParallelism(parallelism);
        final Product source = stack();
        final WarpOp op = (WarpOp) new WarpOp.Spi().createOperator();
        op.setSourceProduct(source);
        op.setParameter("interpolationMethod", SimpleLUT.CC6P);
        op.setParameter("warpPolynomialOrder", 1);
        op.setParameter("rmsThreshold", 0.05f);
        try {
            final Product target = op.getTargetProduct();
            final RenderedImage imageI = target.getBand(SEC_I).getSourceImage();
            final RenderedImage imageQ = target.getBand(SEC_Q).getSourceImage();
            imageI.getTile(0, 0);       // fits the warp model outside the timed region
            final long t0 = System.nanoTime();
            computeAllTiles(imageI, parallelism);
            computeAllTiles(imageQ, parallelism);
            final long millis = (System.nanoTime() - t0) / 1_000_000L;
            javaTiles[0] = op.javaWarpTiles();
            return millis;
        } finally {
            op.dispose();
            source.dispose();
            GCPManager.instance().removeAllGcpGroups();
            JAI.getDefaultInstance().getTileCache().flush();
            System.clearProperty(WarpOp.USE_JAI_PROPERTY);
        }
    }

    private static void computeAllTiles(RenderedImage image, int threads) throws Exception {
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            final List<Future<?>> futures = new ArrayList<>();
            for (int ty = 0; ty < image.getNumYTiles(); ty++) {
                for (int tx = 0; tx < image.getNumXTiles(); tx++) {
                    final int x = tx;
                    final int y = ty;
                    futures.add(pool.submit(() -> image.getTile(x, y)));
                }
            }
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdown();
        }
    }

    @Test
    @STTM("SNAP-4403")
    public void javaPathIsMuchFasterThanJai() throws Exception {
        final long[] tiles = new long[1];
        time(false, CORES, tiles);                                          // warm-up
        final int perBand = (N / TILE) * (N / TILE);
        for (int parallelism : new int[]{1, CORES}) {
            final long jai = time(true, parallelism, tiles);
            assertEquals(0, tiles[0]);
            final long java = time(false, parallelism, tiles);
            // the timed tiles plus tile (0,0) of i computed before the timer
            assertEquals("every tile on the Java path", 2 * perBand, tiles[0]);
            System.out.printf("Warp 2 x %dx%d CC6P, parallelism %2d: JAI %6d ms | Java %5d ms | %.1fx%n",
                              N, N, parallelism, jai, java, jai / (double) Math.max(1, java));
            assertTrue("the Java path should be at least 5x faster than JAI (JAI " + jai + " ms, Java " + java
                       + " ms)", java * 5 < jai);
        }
    }
}
