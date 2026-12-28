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
import org.esa.snap.core.dataio.AbstractProductReader;
import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.dataio.ProductSubsetDef;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.subset.PixelSubsetRegion;
import org.esa.snap.core.util.io.SnapFileFilter;

import java.awt.Rectangle;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Test reader producing a synthetic product whose pixel (x, y) is {@code 1 + x + 10000 * y}.
 * A {@link Mode} reproduces one of the defect classes from the IO review, so the conformance
 * checks can be shown to catch them. Input: a {@link File} or {@link Path} whose name starts
 * with "synthetic" (the file content holds the bytes the reader "streams"; reads past its end fail).
 */
public class SyntheticReaderPlugIn implements ProductReaderPlugIn {

    public enum Mode {
        /** Honours region and sub-sampling, raises read errors. */
        CORRECT,
        /** Ignores the subset definition and reads with destination offsets (review X1). */
        IGNORE_SUBSET,
        /** Read errors are swallowed and the tile is returned as zeros (review X3). */
        SWALLOW_ERRORS,
        /** With the cache switched on, one pixel per tile comes back wrong. */
        CACHE_BUG
    }

    public static final int WIDTH = 300;
    public static final int HEIGHT = 200;
    /** Bytes per synthetic row: a read of row y needs {@code (y + 1) * ROW_BYTES} bytes of input. */
    public static final int ROW_BYTES = 10;

    public static volatile boolean cacheOn = false;

    private final Mode mode;

    public SyntheticReaderPlugIn(final Mode mode) {
        this.mode = mode;
    }

    public static double value(final int x, final int y) {
        return 1 + x + 10000.0 * y;
    }

    @Override
    public DecodeQualification getDecodeQualification(final Object input) {
        final Path path = toPath(input);
        return path != null && path.getFileName().toString().startsWith("synthetic")
                ? DecodeQualification.INTENDED : DecodeQualification.UNABLE;
    }

    static Path toPath(final Object input) {
        if (input instanceof Path) {
            return (Path) input;
        }
        if (input instanceof File) {
            return ((File) input).toPath();
        }
        return null;
    }

    @Override
    public Class[] getInputTypes() {
        return new Class[]{Path.class, File.class};
    }

    @Override
    public ProductReader createReaderInstance() {
        return new Reader(this);
    }

    @Override
    public String[] getFormatNames() {
        return new String[]{"SYNTHETIC-" + mode};
    }

    @Override
    public String[] getDefaultFileExtensions() {
        return new String[]{".syn"};
    }

    @Override
    public String getDescription(final Locale locale) {
        return "Synthetic test reader " + mode;
    }

    @Override
    public SnapFileFilter getProductFileFilter() {
        return new SnapFileFilter(getFormatNames()[0], getDefaultFileExtensions(), getDescription(null));
    }

    private static final class Reader extends AbstractProductReader {

        private final Mode mode;
        private Rectangle region;
        private int step;
        private long availableBytes;

        Reader(final SyntheticReaderPlugIn plugIn) {
            super(plugIn);
            this.mode = plugIn.mode;
        }

        @Override
        protected Product readProductNodesImpl() throws IOException {
            final Path path = toPath(getInput());
            availableBytes = path != null && Files.exists(path) ? Files.size(path) : Long.MAX_VALUE;

            region = new Rectangle(0, 0, WIDTH, HEIGHT);
            step = 1;
            final ProductSubsetDef def = getSubsetDef();
            if (mode != Mode.IGNORE_SUBSET && def != null) {
                if (def.getSubsetRegion() instanceof PixelSubsetRegion) {
                    region = ((PixelSubsetRegion) def.getSubsetRegion()).getPixelRegion();
                }
                step = def.getSubSamplingX();
            }
            final int w = (region.width - 1) / step + 1;
            final int h = (region.height - 1) / step + 1;
            final Product product = new Product("synthetic", "SYN", w, h, this);
            final Band band = product.addBand("data", ProductData.TYPE_FLOAT64);
            band.setNoDataValue(0);
            band.setNoDataValueUsed(true);
            band.setUnit("dn");
            return product;
        }

        @Override
        public void readBandRasterData(final Band destBand, final int destOffsetX, final int destOffsetY,
                                       final int destWidth, final int destHeight, final ProductData destBuffer,
                                       final ProgressMonitor pm) throws IOException {
            // The base class cannot map sub-sampled regions (its PixelSubsetRegion check rejects a product
            // smaller than the region), so this reader maps destination to source coordinates itself.
            final boolean useDest = mode == Mode.IGNORE_SUBSET;
            final int x0 = useDest ? destOffsetX : region.x + step * destOffsetX;
            final int y0 = useDest ? destOffsetY : region.y + step * destOffsetY;
            readBandRasterDataImpl(x0, y0, 0, 0, step, step, destBand, destOffsetX, destOffsetY,
                    destWidth, destHeight, destBuffer, pm);
        }

        @Override
        protected void readBandRasterDataImpl(final int sourceOffsetX, final int sourceOffsetY, final int sourceWidth,
                                              final int sourceHeight, final int sourceStepX, final int sourceStepY,
                                              final Band destBand, final int destOffsetX, final int destOffsetY,
                                              final int destWidth, final int destHeight, final ProductData destBuffer,
                                              final ProgressMonitor pm) throws IOException {
            try {
                int i = 0;
                for (int j = 0; j < destHeight; j++) {
                    final int y = sourceOffsetY + j * sourceStepY;
                    if ((long) (y + 1) * ROW_BYTES > availableBytes) {
                        throw new IOException("unexpected end of data at row " + y);
                    }
                    for (int k = 0; k < destWidth; k++) {
                        final int x = sourceOffsetX + k * sourceStepX;
                        double v = value(x, y);
                        if (mode == Mode.CACHE_BUG && cacheOn && j == 0 && k == 0) {
                            v += 1;
                        }
                        destBuffer.setElemDoubleAt(i++, v);
                    }
                }
            } catch (IOException e) {
                if (mode != Mode.SWALLOW_ERRORS) {
                    throw e;
                }
                for (int i = 0; i < destBuffer.getNumElems(); i++) {
                    destBuffer.setElemDoubleAt(i, 0);
                }
            }
        }
    }
}
