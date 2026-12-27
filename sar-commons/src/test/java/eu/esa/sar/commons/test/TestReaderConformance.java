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
package eu.esa.sar.commons.test;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.SyntheticReaderPlugIn.Mode;
import org.esa.snap.core.datamodel.Product;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.awt.Rectangle;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Shows that each {@link ReaderConformance} check passes for a correct reader and catches the
 * defect class it targets.
 */
public class TestReaderConformance {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final Rectangle REGION = new Rectangle(31, 17, 50, 40);

    private Path syntheticInput(final long bytes) throws Exception {
        final Path dir = tmp.newFolder().toPath();
        final Path file = dir.resolve("synthetic.syn");
        Files.write(file, new byte[(int) bytes]);
        return file;
    }

    private Path fullInput() throws Exception {
        return syntheticInput((long) SyntheticReaderPlugIn.HEIGHT * SyntheticReaderPlugIn.ROW_BYTES);
    }

    private static void assertFailsWith(final Runnable check, final String fragment) {
        try {
            check.run();
        } catch (AssertionError e) {
            assertTrue("message should mention '" + fragment + "': " + e.getMessage(), e.getMessage().contains(fragment));
            return;
        }
        fail("expected the check to fail with '" + fragment + "'");
    }

    private interface IoCheck {
        void run() throws Exception;
    }

    private static Runnable unchecked(final IoCheck check) {
        return () -> {
            try {
                check.run();
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
    }

    @Test
    @STTM("SNAP-4412")
    public void regionSubsetPassesForCorrectReader() throws Exception {
        ReaderConformance.assertRegionSubset(new SyntheticReaderPlugIn(Mode.CORRECT), fullInput(), REGION);
    }

    @Test
    @STTM("SNAP-4412")
    public void regionSubsetCatchesIgnoredSubset() throws Exception {
        final Path input = fullInput();
        assertFailsWith(unchecked(() -> ReaderConformance.assertRegionSubset(
                new SyntheticReaderPlugIn(Mode.IGNORE_SUBSET), input, REGION)), "subset definition was ignored");
    }

    @Test
    @STTM("SNAP-4412")
    public void subSamplingPassesForCorrectReader() throws Exception {
        ReaderConformance.assertSubSampling(new SyntheticReaderPlugIn(Mode.CORRECT), fullInput(), REGION, 3);
    }

    @Test
    @STTM("SNAP-4412")
    public void subSamplingCatchesIgnoredSubset() throws Exception {
        final Path input = fullInput();
        assertFailsWith(unchecked(() -> ReaderConformance.assertSubSampling(
                new SyntheticReaderPlugIn(Mode.IGNORE_SUBSET), input, REGION, 2)), "sub-sampled");
    }

    @Test
    @STTM("SNAP-4412")
    public void directReadMatchesImageAtEdge() throws Exception {
        final Product product = ReaderConformance.open(new SyntheticReaderPlugIn(Mode.CORRECT), fullInput(), null);
        try {
            ReaderConformance.assertDirectReadMatchesImage(product, ReaderConformance.edgeRect(product), "data");
            ReaderConformance.assertDirectReadMatchesImage(product, new Rectangle(7, 11, 13, 9), "data");
        } finally {
            product.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void concurrentReadsConsistent() throws Exception {
        ReaderConformance.assertConcurrentReadsConsistent(new SyntheticReaderPlugIn(Mode.CORRECT), fullInput(),
                8, 32, 9);
    }

    @Test
    @STTM("SNAP-4412")
    public void spreadTilesCoverCorners() throws Exception {
        final Product product = ReaderConformance.open(new SyntheticReaderPlugIn(Mode.CORRECT), fullInput(), null);
        try {
            final java.util.List<Rectangle> tiles = ReaderConformance.spreadTiles(product, 32, 9);
            assertEquals(9, tiles.size());
            assertEquals(new Rectangle(0, 0, 32, 32), tiles.get(0));
            assertEquals(new Rectangle(SyntheticReaderPlugIn.WIDTH - 32, SyntheticReaderPlugIn.HEIGHT - 32, 32, 32),
                    tiles.get(8));
        } finally {
            product.dispose();
        }
    }

    private static ReaderConformance.CacheSwitch syntheticCache() {
        return new ReaderConformance.CacheSwitch() {
            @Override
            public boolean get() {
                return SyntheticReaderPlugIn.cacheOn;
            }

            @Override
            public void set(final boolean useCache) {
                SyntheticReaderPlugIn.cacheOn = useCache;
            }
        };
    }

    @Test
    @STTM("SNAP-4412")
    public void cacheParityPassesForCorrectReader() throws Exception {
        ReaderConformance.assertCacheParity(new SyntheticReaderPlugIn(Mode.CORRECT), fullInput(), syntheticCache(),
                new Rectangle[]{new Rectangle(0, 0, 20, 20)});
        assertEquals(false, SyntheticReaderPlugIn.cacheOn);
    }

    @Test
    @STTM("SNAP-4412")
    public void cacheParityCatchesCacheBug() throws Exception {
        final Path input = fullInput();
        assertFailsWith(unchecked(() -> ReaderConformance.assertCacheParity(new SyntheticReaderPlugIn(Mode.CACHE_BUG),
                input, syntheticCache(), new Rectangle[]{new Rectangle(0, 0, 20, 20)})), "cache-on vs cache-off");
        assertEquals("switch restored", false, SyntheticReaderPlugIn.cacheOn);
    }

    @Test
    @STTM("SNAP-4412")
    public void truncatedDataPassesWhenReaderRaises() throws Exception {
        final Path input = syntheticInput(SyntheticReaderPlugIn.ROW_BYTES * 50L);
        ReaderConformance.assertTruncatedDataFails(new SyntheticReaderPlugIn(Mode.CORRECT), input);
    }

    @Test
    @STTM("SNAP-4412")
    public void truncatedDataCatchesSwallowedErrors() throws Exception {
        final Path input = syntheticInput(SyntheticReaderPlugIn.ROW_BYTES * 50L);
        assertFailsWith(() -> ReaderConformance.assertTruncatedDataFails(
                new SyntheticReaderPlugIn(Mode.SWALLOW_ERRORS), input), "no error raised");
    }

    @Test
    @STTM("SNAP-4412")
    public void compareReportsZeroedPixels() {
        assertFailsWith(() -> ReaderConformance.compare("x", new double[]{1, 2, 3}, new double[]{1, 0, 0}, 3),
                "2 returned as zero");
    }

    @Test
    @STTM("SNAP-4412")
    public void compareTreatsNaNAsEqual() {
        ReaderConformance.compare("x", new double[]{Double.NaN, 2}, new double[]{Double.NaN, 2}, 2);
    }
}
