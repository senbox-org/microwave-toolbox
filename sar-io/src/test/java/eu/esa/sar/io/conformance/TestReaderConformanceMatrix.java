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
package eu.esa.sar.io.conformance;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.test.LongTestRunner;
import eu.esa.sar.commons.test.ReaderConformance;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.commons.test.TruncatedProduct;
import eu.esa.sar.io.ceos.ers.ERSProductReaderPlugIn;
import eu.esa.sar.io.cosmo.CosmoSkymedReaderPlugIn;
import eu.esa.sar.io.netcdf.NetCDFCacheSupport;
import eu.esa.sar.io.nisar.NisarProductReaderPlugIn;
import eu.esa.sar.io.nisar.subreaders.NisarSubReader;
import eu.esa.sar.io.sentinel1.Sentinel1ProductReaderPlugIn;
import eu.esa.sar.io.terrasarx.TerraSarXProductReaderPlugIn;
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
 * The {@link ReaderConformance} checks over the sar-io readers (docs/io_modules_review.md, Phase 0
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

    private static ReaderConformance.CacheSwitch netcdfCache() {
        return new ReaderConformance.CacheSwitch() {
            @Override
            public boolean get() {
                return NetCDFCacheSupport.USE_PRODUCT_CACHE;
            }

            @Override
            public void set(final boolean useCache) {
                NetCDFCacheSupport.USE_PRODUCT_CACHE = useCache;
            }
        };
    }

    private static ReaderConformance.CacheSwitch nisarCache() {
        return new ReaderConformance.CacheSwitch() {
            @Override
            public boolean get() {
                return NisarSubReader.USE_PRODUCT_CACHE;
            }

            @Override
            public void set(final boolean useCache) {
                NisarSubReader.USE_PRODUCT_CACHE = useCache;
            }
        };
    }

    @Test
    @STTM("SNAP-4412")
    public void sentinel1StripmapSlc() {
        final String safe = "S1/Stripmap/S1A_S1_SLC__1SSV_20140807T142342_20140807T142411_001835_001BC1_05AA.SAFE";
        new Case("S1 SM SLC", new Sentinel1ProductReaderPlugIn(), safe + "/manifest.safe", "i_VV", "q_VV")
                .standardChecks()
                .truncation(safe, "measurement/s1a-s1-slc-vv-20140807t142342-20140807t142411-001835-001bc1-001.tiff",
                        "manifest.safe")
                .run();
    }

    @Test
    @STTM("SNAP-4412")
    public void cosmoSkymedScs() {
        new Case("CSK SCS", new CosmoSkymedReaderPlugIn(),
                "Cosmo/level1B/hdf5/EL20100624_102783_1129476.6.2/CSKS2_SCS_B_S2_01_VV_RA_SF_20100623045532_20100623045540.h5",
                "i_VV", "q_VV")
                .standardChecks()
                .cacheParity(netcdfCache())
                // no truncation check: a truncated HDF5 file fails at open, so read-error handling is not reached
                .run();
    }

    @Test
    @STTM("SNAP-4412")
    public void nisarRslc() {
        final String file = "NISAR_L1_PR_RSLC_036_083_D_080_2005_SHSH_A_20261122T231741_20261122T231746_P05036_N_P_J_001.h5";
        new Case("NISAR RSLC", new NisarProductReaderPlugIn(), "NISAR/" + file, "i_HH", "q_HH")
                .standardChecks()
                .cacheParity(nisarCache())
                .run();
    }

    @Test
    @STTM("SNAP-4412")
    public void terraSarXSsc() {
        final String folder = "TerraSAR-X/Uluru_SlidingSpotlight/TSX1_SAR__SSC______HS_S_SRA_20090212T204239_20090212T204240";
        new Case("TSX SSC", new TerraSarXProductReaderPlugIn(),
                folder + "/TSX1_SAR__SSC______HS_S_SRA_20090212T204239_20090212T204240.xml", "i_HH", "q_HH")
                .standardChecks()
                .truncation(folder, "IMAGEDATA/IMAGE_HH_SRA_spot_068.cos",
                        "TSX1_SAR__SSC______HS_S_SRA_20090212T204239_20090212T204240.xml")
                .run();
    }

    @Test
    @STTM("SNAP-4412")
    public void ersCeosSlc() {
        final String scene = "ERS/ERS_Tandem_Etna/ERS1_SLCI_VMP_CEOS_01081995_orbit_21159_frame_0747_IPAF/SCENE1";
        new Case("ERS CEOS SLC", new ERSProductReaderPlugIn(), scene + "/VDF_DAT.001", "i", "q")
                .standardChecks()
                .truncation(scene, "DAT_01.001", "VDF_DAT.001")
                .run();
    }
}
