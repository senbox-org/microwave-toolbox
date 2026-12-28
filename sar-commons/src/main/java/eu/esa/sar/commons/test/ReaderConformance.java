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

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.dataio.ProductSubsetDef;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.subset.PixelSubsetRegion;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Reader conformance checks shared by all SAR reader tests.
 * <p>
 * Each check compares two ways of obtaining the same pixels that must agree for a correct reader:
 * a full read against a region subset, a sub-sampled subset, a direct {@code readBandRasterData} call,
 * concurrent reads, the reader's cache path, and a truncated copy of the data. Checks throw
 * {@link AssertionError}; they do not depend on JUnit so they can live on the main classpath.
 * <p>
 * Bands are compared when their raster size equals the scene size (multi-size bands are skipped).
 */
public final class ReaderConformance {

    private static final int MAX_REPORTED = 10;

    private ReaderConformance() {
    }

    // ---------------------------------------------------------------------------------------------
    // Opening

    public static Product open(final ProductReaderPlugIn plugIn, final Object input,
                               final ProductSubsetDef subsetDef) throws IOException {
        final ProductReader reader = plugIn.createReaderInstance();
        final Product product = reader.readProductNodes(input, subsetDef);
        if (product == null) {
            throw new IOException(plugIn.getClass().getSimpleName() + " returned a null product for " + input);
        }
        return product;
    }

    public static ProductSubsetDef regionSubset(final Rectangle region, final int step) {
        final ProductSubsetDef def = new ProductSubsetDef();
        def.setSubsetRegion(new PixelSubsetRegion(region, 0));
        def.setSubSampling(step, step);
        return def;
    }

    // ---------------------------------------------------------------------------------------------
    // Region subset and sub-sampling (review X1 / X2)

    /**
     * Opens the product once in full and once with a pixel-region subset, and requires the subset
     * product to have the region's size and the same pixels as the full product inside the region.
     */
    public static void assertRegionSubset(final ProductReaderPlugIn plugIn, final Object input,
                                          final Rectangle region, final String... bandNames) throws IOException {
        assertSubset(plugIn, input, region, 1, bandNames);
    }

    /**
     * Like {@link #assertRegionSubset} with sub-sampling: subset pixel (i, j) must equal full pixel
     * (region.x + i*step, region.y + j*step), and the subset size must be ceil(region / step).
     */
    public static void assertSubSampling(final ProductReaderPlugIn plugIn, final Object input,
                                         final Rectangle region, final int step,
                                         final String... bandNames) throws IOException {
        assertSubset(plugIn, input, region, step, bandNames);
    }

    private static void assertSubset(final ProductReaderPlugIn plugIn, final Object input, final Rectangle region,
                                     final int step, final String... bandNames) throws IOException {
        Product full = null;
        Product sub = null;
        try {
            full = open(plugIn, input, null);
            if (!new Rectangle(0, 0, full.getSceneRasterWidth(), full.getSceneRasterHeight()).contains(region)) {
                throw new IllegalArgumentException("region " + region + " is outside the scene "
                        + full.getSceneRasterWidth() + "x" + full.getSceneRasterHeight());
            }
            sub = open(plugIn, input, regionSubset(region, step));

            final int expW = (region.width - 1) / step + 1;
            final int expH = (region.height - 1) / step + 1;
            final String what = (step == 1 ? "region subset " : "sub-sampled (step " + step + ") subset ") + region;
            if (sub.getSceneRasterWidth() != expW || sub.getSceneRasterHeight() != expH) {
                throw new AssertionError(what + ": expected a " + expW + "x" + expH + " product but the reader returned "
                        + sub.getSceneRasterWidth() + "x" + sub.getSceneRasterHeight()
                        + " - the subset definition was ignored or mis-applied");
            }

            for (String name : sceneSizeBandNames(sub, bandNames)) {
                final Band fullBand = full.getBand(name);
                final Band subBand = sub.getBand(name);
                if (fullBand == null) {
                    throw new AssertionError("band " + name + " is in the subset product but not in the full product");
                }
                final double[] fullPixels = read(fullBand, region);
                final double[] expected = new double[expW * expH];
                for (int j = 0; j < expH; j++) {
                    for (int i = 0; i < expW; i++) {
                        expected[j * expW + i] = fullPixels[(j * step) * region.width + i * step];
                    }
                }
                final double[] actual = read(subBand, new Rectangle(0, 0, expW, expH));
                compare(name + " " + what, expected, actual, expW);
            }
            assertSubsetMetadata(what, full, sub, region, step, expW, expH);
            assertSubsetGeoCoding(what, full, sub, region, step, expW, expH);
        } finally {
            dispose(full);
            dispose(sub);
        }
    }

    /** Line/sample counts, first line time and line interval of the subset follow the region (abstracted metadata). */
    private static void assertSubsetMetadata(final String what, final Product full, final Product sub,
                                             final Rectangle region, final int step, final int expW, final int expH) {
        final MetadataElement fullAbs = full.getMetadataRoot().getElement("Abstracted_Metadata");
        if (fullAbs == null) {
            return;
        }
        final MetadataElement subAbs = sub.getMetadataRoot().getElement("Abstracted_Metadata");
        if (subAbs == null) {
            throw new AssertionError(what + ": the subset product has no Abstracted_Metadata");
        }
        final List<String> problems = new ArrayList<>();
        final int lines = subAbs.getAttributeInt("num_output_lines", -1);
        final int samples = subAbs.getAttributeInt("num_samples_per_line", -1);
        if (lines != expH) {
            problems.add("num_output_lines " + lines + ", expected " + expH);
        }
        if (samples != expW) {
            problems.add("num_samples_per_line " + samples + ", expected " + expW);
        }
        final double lti = fullAbs.getAttributeDouble("line_time_interval", 0);
        final ProductData.UTC fullFirst = fullAbs.getAttributeUTC("first_line_time", null);
        final ProductData.UTC fullLast = fullAbs.getAttributeUTC("last_line_time", null);
        final ProductData.UTC subFirst = subAbs.getAttributeUTC("first_line_time", null);
        if (lti > 0 && fullFirst != null && subFirst != null) {
            // time may run backwards down the image (RADARSAT-1 "DECREASE": first_line_time is the latest line)
            final double direction = fullLast != null && fullLast.getMJD() < fullFirst.getMJD() ? -1.0 : 1.0;
            final double expected = fullFirst.getMJD() * 86400.0 + direction * region.y * lti;
            final double actual = subFirst.getMJD() * 86400.0;
            if (Math.abs(actual - expected) > Math.max(1e-6, 0.01 * lti)) {
                problems.add("first_line_time off by " + (actual - expected) + " s (line interval " + lti + " s)");
            }
            final double subLti = subAbs.getAttributeDouble("line_time_interval", 0);
            if (Math.abs(subLti - lti * step) > 1e-9 * step + 1e-12) {
                problems.add("line_time_interval " + subLti + ", expected " + lti * step);
            }
        }
        if (!problems.isEmpty()) {
            throw new AssertionError(what + ": abstracted metadata not updated for the subset: " + problems);
        }
    }

    /** Subset pixel (i, j) geolocates where full pixel (region.x + i*step, region.y + j*step) does. */
    private static void assertSubsetGeoCoding(final String what, final Product full, final Product sub,
                                              final Rectangle region, final int step, final int expW, final int expH) {
        final GeoCoding fullGc = full.getSceneGeoCoding();
        if (fullGc == null || !fullGc.canGetGeoPos()) {
            return;
        }
        final GeoCoding subGc = sub.getSceneGeoCoding();
        if (subGc == null || !subGc.canGetGeoPos()) {
            throw new AssertionError(what + ": the full product is geocoded but the subset is not");
        }
        final int[][] samples = {{0, 0}, {expW - 1, 0}, {0, expH - 1}, {expW - 1, expH - 1}, {expW / 2, expH / 2}};
        final double tolDeg = 1e-4; // ~10 m: tie-point grids are re-gridded for the subset
        for (int[] ij : samples) {
            final GeoPos g1 = fullGc.getGeoPos(new PixelPos(region.x + ij[0] * step + 0.5, region.y + ij[1] * step + 0.5), null);
            final GeoPos g2 = subGc.getGeoPos(new PixelPos(ij[0] + 0.5, ij[1] + 0.5), null);
            final double dLon = Math.abs(((g2.lon - g1.lon) + 540.0) % 360.0 - 180.0);
            if (Math.abs(g2.lat - g1.lat) > tolDeg || dLon > tolDeg) {
                throw new AssertionError(what + ": subset pixel (" + ij[0] + "," + ij[1] + ") geolocates at " + g2
                        + ", the full product's matching pixel at " + g1);
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Direct reader path vs image path (edge tiles, odd offsets)

    /**
     * Reads {@code rect} directly through {@code ProductReader.readBandRasterData} and through the band's
     * source image, and requires the same values. Exercises the reader's own offset, clamping and stride
     * logic (use an edge rectangle and an odd-offset interior rectangle). Bands that are not backed by the
     * product's reader ({@code !isProductReaderDirectlyUsable()}) are skipped.
     */
    public static void assertDirectReadMatchesImage(final Product product, final Rectangle rect,
                                                    final String... bandNames) throws IOException {
        final ProductReader reader = product.getProductReader();
        int compared = 0;
        for (String name : sceneSizeBandNames(product, bandNames)) {
            final Band band = product.getBand(name);
            // reading through the image first also creates the source image, which
            // isProductReaderDirectlyUsable() needs to see
            final double[] viaImage = read(band, rect);
            if (!band.isProductReaderDirectlyUsable()) {
                continue;
            }
            final ProductData buffer = ProductData.createInstance(band.getDataType(), rect.width * rect.height);
            reader.readBandRasterData(band, rect.x, rect.y, rect.width, rect.height, buffer, ProgressMonitor.NULL);
            final double[] direct = new double[rect.width * rect.height];
            for (int i = 0; i < direct.length; i++) {
                direct[i] = band.scale(buffer.getElemDoubleAt(i));
            }
            compare(name + " direct readBandRasterData vs image at " + rect, viaImage, direct, rect.width);
            compared++;
        }
        if (compared == 0 && bandNames.length > 0) {
            throw new AssertionError("none of the requested bands is read directly by the product reader");
        }
    }

    /** Bottom-right edge rectangle of odd size, the usual place for clamping and stride bugs. */
    public static Rectangle edgeRect(final Product product) {
        final int w = Math.min(37, product.getSceneRasterWidth());
        final int h = Math.min(29, product.getSceneRasterHeight());
        return new Rectangle(product.getSceneRasterWidth() - w, product.getSceneRasterHeight() - h, w, h);
    }

    // ---------------------------------------------------------------------------------------------
    // Concurrency

    /**
     * Reads {@code numTiles} tiles serially from one product instance, then reads the same tiles from a
     * second instance on {@code numThreads} threads in shuffled order (twice each), and requires identical
     * pixels.
     */
    public static void assertConcurrentReadsConsistent(final ProductReaderPlugIn plugIn, final Object input,
                                                       final int numThreads, final int tileSize, final int numTiles,
                                                       final String... bandNames) throws Exception {
        Product reference = null;
        Product concurrent = null;
        final ExecutorService pool = Executors.newFixedThreadPool(numThreads);
        try {
            reference = open(plugIn, input, null);
            final List<Rectangle> tiles = spreadTiles(reference, tileSize, numTiles);
            final List<String> names = sceneSizeBandNames(reference, bandNames);

            final List<double[]> expected = new ArrayList<>();
            for (String name : names) {
                for (Rectangle tile : tiles) {
                    expected.add(read(reference.getBand(name), tile));
                }
            }

            concurrent = open(plugIn, input, null);
            final Product target = concurrent;
            final List<int[]> jobs = new ArrayList<>();
            for (int b = 0; b < names.size(); b++) {
                for (int t = 0; t < tiles.size(); t++) {
                    jobs.add(new int[]{b, t});
                    jobs.add(new int[]{b, t});
                }
            }
            Collections.shuffle(jobs, new Random(42));

            final List<Future<String>> results = new ArrayList<>();
            for (int[] job : jobs) {
                results.add(pool.submit(() -> {
                    final String name = names.get(job[0]);
                    final Rectangle tile = tiles.get(job[1]);
                    final double[] actual = read(target.getBand(name), tile);
                    try {
                        compare(name + " tile " + tile, expected.get(job[0] * tiles.size() + job[1]), actual, tile.width);
                        return null;
                    } catch (AssertionError e) {
                        return e.getMessage();
                    }
                }));
            }
            final List<String> failures = new ArrayList<>();
            for (Future<String> result : results) {
                final String failure = result.get(10, TimeUnit.MINUTES);
                if (failure != null) {
                    failures.add(failure);
                }
            }
            if (!failures.isEmpty()) {
                throw new AssertionError(failures.size() + " of " + jobs.size()
                        + " concurrent tile reads differ from serial reads; first: " + failures.get(0));
            }
        } finally {
            pool.shutdownNow();
            dispose(reference);
            dispose(concurrent);
        }
    }

    static List<Rectangle> spreadTiles(final Product product, final int tileSize, final int numTiles) {
        final int w = product.getSceneRasterWidth();
        final int h = product.getSceneRasterHeight();
        final int tw = Math.min(tileSize, w);
        final int th = Math.min(tileSize, h);
        final int n = Math.max(1, (int) Math.ceil(Math.sqrt(numTiles)));
        final List<Rectangle> tiles = new ArrayList<>();
        for (int j = 0; j < n && tiles.size() < numTiles; j++) {
            for (int i = 0; i < n && tiles.size() < numTiles; i++) {
                final int x = n == 1 ? 0 : (int) ((long) (w - tw) * i / (n - 1));
                final int y = n == 1 ? 0 : (int) ((long) (h - th) * j / (n - 1));
                tiles.add(new Rectangle(x, y, tw, th));
            }
        }
        return tiles;
    }

    // ---------------------------------------------------------------------------------------------
    // Cache on/off parity

    /** Accessor for a reader's process-wide cache switch, e.g. {@code GeoTiffCacheSupport.USE_PRODUCT_CACHE}. */
    public interface CacheSwitch {
        boolean get();

        void set(boolean useCache);
    }

    /**
     * Opens the product with the cache switched on and off and requires identical pixels in every
     * rectangle. The switch is restored afterwards.
     */
    public static void assertCacheParity(final ProductReaderPlugIn plugIn, final Object input,
                                         final CacheSwitch cacheSwitch, final Rectangle[] rects,
                                         final String... bandNames) throws IOException {
        final boolean original = cacheSwitch.get();
        Product cached = null;
        Product direct = null;
        try {
            cacheSwitch.set(true);
            cached = open(plugIn, input, null);
            cacheSwitch.set(false);
            direct = open(plugIn, input, null);
            for (String name : sceneSizeBandNames(cached, bandNames)) {
                for (Rectangle rect : rects) {
                    cacheSwitch.set(true);
                    final double[] withCache = read(cached.getBand(name), rect);
                    cacheSwitch.set(false);
                    final double[] withoutCache = read(direct.getBand(name), rect);
                    compare(name + " cache-on vs cache-off at " + rect, withoutCache, withCache, rect.width);
                }
            }
        } finally {
            cacheSwitch.set(original);
            dispose(cached);
            dispose(direct);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Error propagation (review X3)

    /**
     * Opens a product whose image data has been truncated (see {@link TruncatedProduct}) and reads a
     * strip near the bottom of every band. A correct reader throws, either on open or on read.
     * A reader that returns the strip without error fails this check: with an explicit message when the
     * strip is all zero/NaN (the read error was swallowed).
     */
    /**
     * Sub-sampled reads straight through the reader (review X2), independent of subset-on-open (X1): calls the
     * reader's {@code readBandRasterDataImpl} with steps {@code step x step} over {@code region}, following
     * SNAP's contract (source offset = dest offset * step; the region origin must be a multiple of the step),
     * and compares every pixel with the full-resolution read of the band.
     */
    public static void assertSteppedReadMatchesFull(final Product product, final Rectangle region, final int step,
                                                    final String... bandNames) throws Exception {
        if (region.x % step != 0 || region.y % step != 0) {
            throw new IllegalArgumentException("region origin must be a multiple of the step: " + region);
        }
        final ProductReader reader = product.getProductReader();
        final java.lang.reflect.Method impl = findReadImpl(reader.getClass());
        impl.setAccessible(true);
        final int dw = (region.width - 1) / step + 1;
        final int dh = (region.height - 1) / step + 1;
        final List<String> problems = new ArrayList<>();
        int checked = 0;
        for (String name : sceneSizeBandNames(product, bandNames)) {
            final Band band = product.getBand(name);
            if (band instanceof org.esa.snap.core.datamodel.VirtualBand || band.isSourceImageSet()) {
                // the reader set an image of its own (e.g. a GeoTIFF band's): SNAP reads through it, never
                // through readBandRasterDataImpl
                continue;
            }
            checked++;
            final double[] full = read(band, region);
            final ProductData stepped = ProductData.createInstance(band.getDataType(), dw * dh);
            try {
                impl.invoke(reader, region.x, region.y, region.width, region.height, step, step, band,
                        region.x / step, region.y / step, dw, dh, stepped, ProgressMonitor.NULL);
            } catch (java.lang.reflect.InvocationTargetException e) {
                problems.add(name + ": stepped read threw " + e.getCause());
                continue;
            }
            int bad = 0;
            String first = null;
            for (int j = 0; j < dh; j++) {
                for (int i = 0; i < dw; i++) {
                    final double expected = full[(j * step) * region.width + i * step];
                    final double actual = stepped.getElemDoubleAt(j * dw + i);
                    if (!(Double.compare(expected, actual) == 0 || Math.abs(expected - actual) <= 1e-6 * Math.abs(expected))) {
                        if (bad++ == 0) {
                            first = "(" + i + "," + j + ") expected " + expected + " (source " + (region.x + i * step)
                                    + "," + (region.y + j * step) + ") but was " + actual;
                        }
                    }
                }
            }
            if (bad > 0) {
                problems.add(name + ": " + bad + " of " + (dw * dh) + " stepped pixels differ, first " + first);
            }
        }
        if (!problems.isEmpty()) {
            throw new AssertionError("step " + step + " read of " + region + ": " + problems);
        }
        if (checked == 0) {
            System.out.println("steppedRead: every band of " + product.getName()
                    + " reads through its own source image; nothing to check");
        }
    }

    private static java.lang.reflect.Method findReadImpl(Class<?> type) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredMethod("readBandRasterDataImpl", int.class, int.class, int.class, int.class,
                        int.class, int.class, Band.class, int.class, int.class, int.class, int.class,
                        ProductData.class, ProgressMonitor.class);
            } catch (NoSuchMethodException ignore) {
                // look further up
            }
        }
        throw new IllegalArgumentException(type + " has no readBandRasterDataImpl");
    }

    public static void assertTruncatedDataFails(final ProductReaderPlugIn plugIn, final Object truncatedInput,
                                                final String... bandNames) {
        final Product product;
        try {
            product = open(plugIn, truncatedInput, null);
        } catch (IOException expected) {
            // acceptable, but the read path was not exercised (e.g. a TIFF whose IFD sits at the end)
            java.util.logging.Logger.getLogger(ReaderConformance.class.getName()).warning(
                    "truncated product failed to open, read-error handling not exercised: " + expected);
            return;
        } catch (Exception e) {
            // any exception used to pass: an NPE from a reader bug or a wrong path is not "refused a damaged product"
            throw new AssertionError("truncated product failed to open with a non-IO error (a reader bug, not a "
                    + "refusal): " + e, e);
        }
        try {
            final List<String> names = sceneSizeBandNames(product, bandNames);
            final int w = product.getSceneRasterWidth();
            final int h = product.getSceneRasterHeight();
            final int stripH = Math.min(16, h);
            final Rectangle strip = new Rectangle(0, Math.max(0, h - h / 20 - stripH), w, stripH);
            final List<String> silent = new ArrayList<>();
            for (String name : names) {
                final double[] pixels;
                try {
                    pixels = read(product.getBand(name), strip);
                } catch (Exception | Error expected) {
                    continue;
                }
                boolean empty = true;
                for (double v : pixels) {
                    if (v != 0.0 && !Double.isNaN(v)) {
                        empty = false;
                        break;
                    }
                }
                silent.add(name + (empty ? " (returned all zero/NaN, no error raised)" : " (returned data)"));
            }
            if (!silent.isEmpty()) {
                throw new AssertionError("Reading truncated data did not raise an error for " + silent.size()
                        + " band(s): " + silent + " at " + strip);
            }
        } finally {
            dispose(product);
        }
    }

    /**
     * Opens {@code input} (inside {@code mirror}), reads a corner of every scene-size band, disposes the product and
     * checks that no file of the mirror is left open (review X6: Windows file locks).
     */
    public static void assertReleasesFiles(final ProductReaderPlugIn plugIn, final TruncatedProduct mirror,
                                           final Path input, final String... bandNames) throws IOException {
        final Product product = open(plugIn, input.toFile(), null);
        try {
            for (String name : sceneSizeBandNames(product, bandNames)) {
                read(product.getBand(name), new Rectangle(0, 0, Math.min(8, product.getSceneRasterWidth()),
                        Math.min(8, product.getSceneRasterHeight())));
            }
        } finally {
            dispose(product);
        }
        mirror.assertNoOpenFiles();
    }

    /**
     * Opens {@code input} inside a damaged mirror and reads it, accepting any failure, then checks that no file is
     * left open: a reader that fails part-way must close what it opened (review X6).
     */
    public static void assertFailureReleasesFiles(final ProductReaderPlugIn plugIn, final TruncatedProduct mirror,
                                                  final Path input, final String... bandNames) throws IOException {
        Product product = null;
        boolean failed = false;
        try {
            product = open(plugIn, input.toFile(), null);
            final int w = product.getSceneRasterWidth();
            final int h = product.getSceneRasterHeight();
            for (String name : sceneSizeBandNames(product, bandNames)) {
                try {
                    read(product.getBand(name), new Rectangle(0, Math.max(0, h - 16), Math.min(w, 64), Math.min(h, 16)));
                } catch (Exception | Error expected) {
                    failed = true; // the read is meant to fail
                }
            }
        } catch (Exception expected) {
            failed = true; // a failed open must still release its files
        } finally {
            if (product != null) {
                dispose(product);
            }
        }
        if (!failed) {
            // otherwise this only repeats assertReleasesFiles: the damage did not reach the reader
            throw new AssertionError("the damaged product " + input + " opened and read without error; the failure "
                    + "path was not exercised");
        }
        mirror.assertNoOpenFiles();
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers

    public static double[] read(final Band band, final Rectangle rect) throws IOException {
        final double[] pixels = new double[rect.width * rect.height];
        band.readPixels(rect.x, rect.y, rect.width, rect.height, pixels, ProgressMonitor.NULL);
        return pixels;
    }

    static List<String> sceneSizeBandNames(final Product product, final String... bandNames) {
        final List<String> names = new ArrayList<>();
        if (bandNames != null && bandNames.length > 0) {
            for (String name : bandNames) {
                if (product.getBand(name) == null) {
                    throw new AssertionError("band " + name + " not found in " + product.getName());
                }
                names.add(name);
            }
            return names;
        }
        for (Band band : product.getBands()) {
            if (band.getRasterWidth() == product.getSceneRasterWidth()
                    && band.getRasterHeight() == product.getSceneRasterHeight()) {
                names.add(band.getName());
            }
        }
        return names;
    }

    /** Exact comparison (NaN equals NaN); reports up to 10 mismatches and how many were zero. */
    static void compare(final String what, final double[] expected, final double[] actual, final int width) {
        if (expected.length != actual.length) {
            throw new AssertionError(what + ": expected " + expected.length + " pixels but got " + actual.length);
        }
        int mismatches = 0;
        int zeroed = 0;
        final StringBuilder detail = new StringBuilder();
        for (int i = 0; i < expected.length; i++) {
            final double e = expected[i];
            final double a = actual[i];
            if (e == a || (Double.isNaN(e) && Double.isNaN(a))) {
                continue;
            }
            mismatches++;
            if (a == 0.0) {
                zeroed++;
            }
            if (mismatches <= MAX_REPORTED) {
                detail.append(" (").append(i % width).append(',').append(i / width).append(") expected ")
                        .append(e).append(" got ").append(a).append(';');
            }
        }
        if (mismatches > 0) {
            throw new AssertionError(what + ": " + mismatches + " of " + expected.length + " pixels differ"
                    + (zeroed > 0 ? " (" + zeroed + " returned as zero)" : "") + ":" + detail);
        }
    }

    public static void dispose(final Product product) {
        if (product != null) {
            product.dispose();
        }
    }
}
