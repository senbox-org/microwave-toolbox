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
package org.csa.rstb.io.conformance;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.test.LongTestRunner;
import eu.esa.sar.commons.test.ReaderConformance;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.commons.test.TruncatedProduct;
import org.csa.rstb.io.radarsat1.RadarsatProductReaderPlugIn;
import org.csa.rstb.io.radarsat2.Radarsat2ProductReaderPlugIn;
import org.csa.rstb.io.rcm.RCMProductReaderPlugIn;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.Product;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.awt.Rectangle;
import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import static org.junit.Assume.assumeTrue;

/**
 * The {@link ReaderConformance} checks over the rstb-io readers (docs/io_modules_review.md, Phase 0
 * tasks 0.2 and 0.4). Each reader lists the checks expected to fail and the review defect behind
 * them: an unexpected failure fails the test, and so does an expected failure that now passes (the
 * defect looks fixed - remove it from the list).
 * <p>
 * X1 here means "subset on open": {@code ProductIO.readProduct(file, subsetDef)} and the Read operator
 * with a region and advanced options pass the subset to the reader and never apply it themselves.
 * The Subset operator crops after opening and is not affected.
 */
@RunWith(LongTestRunner.class)
public class TestReaderConformanceMatrix {

    private static final Logger LOG = Logger.getLogger(TestReaderConformanceMatrix.class.getName());
    private static final Path WORK = Paths.get("target");

    /** A check of one reader. */
    private interface Check {
        void run() throws Exception;
    }

    private static final class Case {
        private final String name;
        private final ProductReaderPlugIn plugIn;
        private final File input;
        private final String[] bands;
        private final Map<String, Check> checks = new LinkedHashMap<>();
        private final Map<String, String> expectedFailures = new LinkedHashMap<>();
        private Rectangle region = new Rectangle(301, 503, 64, 48);

        Case(final String name, final ProductReaderPlugIn plugIn, final String relPath, final String... bands) {
            this.name = name;
            this.plugIn = plugIn;
            this.input = new File(TestData.inputSAR + relPath);
            this.bands = bands;
        }

        Case standardChecks() {
            checks.put("regionSubset", () -> ReaderConformance.assertRegionSubset(plugIn, input, region, bands));
            checks.put("subSampling", () -> ReaderConformance.assertSubSampling(plugIn, input, region, 3, bands));
            checks.put("directReadAtEdge", () -> {
                final Product product = ReaderConformance.open(plugIn, input, null);
                try {
                    ReaderConformance.assertDirectReadMatchesImage(product, ReaderConformance.edgeRect(product), bands);
                } finally {
                    product.dispose();
                }
            });
            checks.put("steppedRead", () -> {
                final Product product = ReaderConformance.open(plugIn, input, null);
                try {
                    // origin a multiple of 3, 3x3 steps through a 64x48 window
                    ReaderConformance.assertSteppedReadMatchesFull(product, new Rectangle(300, 501, 64, 48), 3, bands);
                } finally {
                    product.dispose();
                }
            });
            checks.put("concurrentReads", () ->
                    ReaderConformance.assertConcurrentReadsConsistent(plugIn, input, 8, 256, 16, bands));
            return this;
        }

        Case cacheParity(final ReaderConformance.CacheSwitch cacheSwitch) {
            checks.put("cacheParity", () -> ReaderConformance.assertCacheParity(plugIn, input, cacheSwitch,
                    new Rectangle[]{new Rectangle(0, 0, 300, 200), region}, bands));
            return this;
        }

        /** Truncate {@code imageRelPath} (relative to the product folder) to half its size. */
        Case truncation(final String productFolderRelPath, final String imageRelPath, final String inputRelPath) {
            checks.put("truncatedImageRaises", () -> {
                final Path root = Paths.get(TestData.inputSAR + productFolderRelPath);
                try (TruncatedProduct truncated = TruncatedProduct.create(root, WORK, 0.5, root.resolve(imageRelPath))) {
                    ReaderConformance.assertTruncatedDataFails(plugIn,
                            truncated.getRoot().resolve(inputRelPath).toFile(), bands);
                }
            });
            return this;
        }

        /** As {@link #truncation}, for GeoTIFFs whose IFD follows the image data (see TruncatedProduct). */
        Case detachedTiffData(final String productFolderRelPath, final String imageRelPath, final String inputRelPath) {
            checks.put("detachedImageDataRaises", () -> {
                final Path root = Paths.get(TestData.inputSAR + productFolderRelPath);
                try (TruncatedProduct damaged = TruncatedProduct.createWithDetachedTiffData(root, WORK, 0.5,
                        root.resolve(imageRelPath))) {
                    ReaderConformance.assertTruncatedDataFails(plugIn,
                            damaged.getRoot().resolve(inputRelPath).toFile(), bands);
                }
            });
            return this;
        }

        /** Drop a check that does not apply to this reader. */
        Case without(final String check) {
            checks.remove(check);
            return this;
        }

        Case expectFailure(final String check, final String defectId) {
            expectedFailures.put(check, defectId);
            return this;
        }

        void run() {
            assumeTrue(TestData.checkAvailable(input));
            final List<String> problems = new ArrayList<>();
            for (Map.Entry<String, Check> entry : checks.entrySet()) {
                final String check = entry.getKey();
                final String defect = expectedFailures.get(check);
                Throwable failure = null;
                try {
                    entry.getValue().run();
                } catch (VirtualMachineError e) {
                    throw e;
                } catch (Throwable t) {
                    failure = t;
                }
                if (failure != null && defect == null) {
                    problems.add(check + " failed: " + failure);
                } else if (failure == null && defect != null) {
                    problems.add(check + " passes although known defect " + defect + " was expected - it appears"
                            + " fixed; remove expectFailure(\"" + check + "\", \"" + defect + "\")");
                } else if (failure != null) {
                    LOG.info(name + ": known defect " + defect + " still present in " + check + ": " + failure.getMessage());
                }
            }
            if (!problems.isEmpty()) {
                throw new AssertionError(name + ":\n  " + String.join("\n  ", problems));
            }
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void radarsat2SlcDescending() {
        final String folder = "RS2/RS2_OK76385_PK678063_DK606752_FQ2_20080415_143807_HH_VV_HV_VH_SLC";
        new Case("RS2 SLC descending", new Radarsat2ProductReaderPlugIn(), folder + "/product.xml", "i_HH", "q_HH")
                .standardChecks()
                // RS2 GeoTIFFs keep the IFD at the end, so plain truncation fails at open: detach the data instead.
                // imageio-ext returns zeros past EOF; the reader must refuse the file at open (N5, TiffDataExtent)
                .detachedTiffData(folder, "imagery_HH.tif", "product.xml")
                .run();
    }

    @Test
    @STTM("SNAP-4412")
    public void radarsat2SlcAscending() {
        final String folder = "RS2/RS2_OK2084_PK24911_DK25857_FQ14_20080802_225909_HH_VV_HV_VH_SLC";
        new Case("RS2 SLC ascending", new Radarsat2ProductReaderPlugIn(), folder + "/product.xml", "i_HH", "q_HH")
                .standardChecks()
                // RS2 GeoTIFFs keep the IFD at the end, so plain truncation fails at open: detach the data instead.
                // imageio-ext returns zeros past EOF; the reader must refuse the file at open (N5, TiffDataExtent)
                .detachedTiffData(folder, "imagery_HH.tif", "product.xml")
                .run();
    }

    @Test
    @STTM("SNAP-4412")
    public void rcmSlc() {
        final String folder = "RCM/OpenData/Winnipeg/RCM1_OK1050595_PK1051816_1_3MCP24_20200219_123901_CH_CV_SLC";
        new Case("RCM SLC", new RCMProductReaderPlugIn(), folder + "/manifest.safe", "i_RCH", "q_RCH")
                .standardChecks()
                .detachedTiffData(folder, "imagery/1051816_1_CH.tif", "manifest.safe")
                // RCM bands are not served by the reader's own BandOpImage: no direct-read path to compare
                .without("directReadAtEdge")
                .run();
    }

    @Test
    @STTM("SNAP-4412")
    public void radarsat1Sgf() {
        final String folder = "RS1/RS1_m0700850_S7_20121103_232202_HH_SGF";
        new Case("RS1 SGF", new RadarsatProductReaderPlugIn(), folder + "/RS1_m0700850_S7_20121103_232202_HH_SGF.vol",
                "Amplitude_HH")
                .standardChecks()
                .truncation(folder, "RS1_m0700850_S7_20121103_232202_HH_SGF.sard", "RS1_m0700850_S7_20121103_232202_HH_SGF.vol")
                .run();
    }
}
