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
package eu.esa.sar.io.capella;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.test.LongTestRunner;
import eu.esa.sar.commons.io.GeoTiffCacheSupport;
import eu.esa.sar.commons.test.PixelExpectations;
import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderConformance;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.commons.test.TruncatedProduct;
import org.esa.snap.core.datamodel.Product;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.awt.Rectangle;
import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assume.assumeTrue;

/**
 * Reader conformance for the Capella SM SLC (docs/io_modules_review.md, Phase 0).
 */
@RunWith(LongTestRunner.class)
public class TestCapellaConformance {

    private static final File SLC_FOLDER = new File(TestData.inputSAR + "Capella/Strip/SLC");
    private static final File SLC_TIF = new File(SLC_FOLDER,
            "CAPELLA_C02_SM_SLC_HH_20201118185123_20201118185127.tif");
    private static final String[] SLC_BANDS = {"i_HH", "q_HH"};
    private static final Rectangle REGION = new Rectangle(1001, 2003, 64, 48);

    private final CapellaProductReaderPlugIn plugIn = new CapellaProductReaderPlugIn();

    @Before
    public void setUp() {
        assumeTrue(TestData.checkAvailable(SLC_TIF));
    }

    @Test
    @STTM("SNAP-4412")
    public void slcPixelsMatchIndependentDecode() throws Exception {
        final PixelExpectations expected = PixelExpectations.fromResource(getClass(), "capella_sm_slc_pixels.json");
        final Product product = ReaderConformance.open(plugIn, SLC_TIF, null);
        try {
            new ProductValidator(product).validatePixels(expected);
        } finally {
            product.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void regionSubset() throws Exception {
        ReaderConformance.assertRegionSubset(plugIn, SLC_TIF, REGION, SLC_BANDS);
    }

    @Test
    @STTM("SNAP-4412")
    public void subSampling() throws Exception {
        ReaderConformance.assertSubSampling(plugIn, SLC_TIF, REGION, 3, SLC_BANDS);
    }

    @Test
    @STTM("SNAP-4412")
    public void directReadMatchesImage() throws Exception {
        final Product product = ReaderConformance.open(plugIn, SLC_TIF, null);
        try {
            ReaderConformance.assertDirectReadMatchesImage(product, ReaderConformance.edgeRect(product), SLC_BANDS);
            ReaderConformance.assertDirectReadMatchesImage(product, new Rectangle(517, 1203, 37, 29), SLC_BANDS);
        } finally {
            product.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void concurrentReads() throws Exception {
        ReaderConformance.assertConcurrentReadsConsistent(plugIn, SLC_TIF, 8, 256, 16, SLC_BANDS);
    }

    @Test
    @STTM("SNAP-4412")
    public void cacheParity() throws Exception {
        ReaderConformance.assertCacheParity(plugIn, SLC_TIF, new ReaderConformance.CacheSwitch() {
            @Override
            public boolean get() {
                return GeoTiffCacheSupport.USE_PRODUCT_CACHE;
            }

            @Override
            public void set(final boolean useCache) {
                GeoTiffCacheSupport.USE_PRODUCT_CACHE = useCache;
            }
        }, new Rectangle[]{new Rectangle(0, 0, 300, 200), REGION}, SLC_BANDS);
    }

    @Test
    @STTM("SNAP-4412")
    public void truncatedImageRaises() throws Exception {
        try (TruncatedProduct truncated = TruncatedProduct.create(SLC_FOLDER.toPath(), Paths.get("target"), 0.5,
                SLC_TIF.toPath())) {
            final Path input = truncated.resolve(SLC_TIF.toPath());
            ReaderConformance.assertTruncatedDataFails(plugIn, input.toFile(), SLC_BANDS);
        }
    }

    /** Two stepped reads of the same rectangle with different steps: the tile cache returned the first for both. */
    @Test
    @STTM("SNAP-4412")
    public void steppedReadsAreNotMixedUp() throws Exception {
        final Product product = ReaderConformance.open(plugIn, SLC_TIF, null);
        try {
            final org.esa.snap.core.datamodel.Band band = product.getBand("i_HH");
            final CapellaProductReader reader = (CapellaProductReader) product.getProductReader();
            final int n = 32;
            for (int step : new int[]{2, 3}) {
                final float[] stepped = new float[n];
                reader.readBandRasterDataImpl(600 * step, 900 * step, n * step, step, step, step, band, 600, 900, n, 1,
                        org.esa.snap.core.datamodel.ProductData.createInstance(stepped),
                        com.bc.ceres.core.ProgressMonitor.NULL);
                final double[] full = ReaderConformance.read(band, new Rectangle(600 * step, 900 * step, n * step, 1));
                for (int i = 0; i < n; i++) {
                    org.junit.Assert.assertEquals("step " + step + " pixel " + i, full[i * step], stepped[i], 1e-6);
                }
            }
        } finally {
            product.dispose();
        }
    }
}
