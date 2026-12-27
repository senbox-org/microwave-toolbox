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
package eu.esa.sar.io.polsarpro;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNotNull;

/**
 * Complex PolSARpro (ENVI complex float) bands: q must hold the imaginary parts (review B17: the reader always
 * took the real part) and column sub-sampling must step through the pixels.
 */
public class TestPolsarProComplexRead {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final int W = 6, H = 3;

    private static float re(int x, int y) {
        return 100 * y + x;
    }

    private static float im(int x, int y) {
        return -(100 * y + x) - 0.5f;
    }

    private Product open() throws Exception {
        final File dir = tmp.newFolder("S2");
        final ByteBuffer buf = ByteBuffer.allocate(W * H * 8).order(ByteOrder.LITTLE_ENDIAN);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                buf.putFloat(re(x, y)).putFloat(im(x, y));
            }
        }
        Files.write(new File(dir, "s11.bin").toPath(), buf.array());
        Files.write(new File(dir, "s11.bin.hdr").toPath(), ("ENVI\n"
                + "description = {synthetic}\n"
                + "samples = " + W + "\nlines = " + H + "\nbands = 1\n"
                + "header offset = 0\nfile type = ENVI Standard\ndata type = 6\n"
                + "interleave = bsq\nbyte order = 0\nband names = { s11.bin }\n").getBytes(StandardCharsets.US_ASCII));
        return new PolsarProProductReaderPlugIn().createReaderInstance()
                .readProductNodes(new File(dir, "s11.bin.hdr"), null);
    }

    private static Band band(Product p, String unit) {
        for (Band b : p.getBands()) {
            if (unit.equals(b.getUnit())) {
                return b;
            }
        }
        return null;
    }

    private static float[] read(Product p, Band b, int x, int y, int w, int h, int stepX) throws Exception {
        final int dw = (w - 1) / stepX + 1;
        final float[] out = new float[dw * h];
        ((PolsarProProductReader) p.getProductReader()).readBandRasterDataImpl(x, y, w, h, stepX, 1, b, 0, 0, dw, h,
                ProductData.createInstance(out), ProgressMonitor.NULL);
        return out;
    }

    @Test
    @STTM("SNAP-4412")
    public void imaginaryBandHoldsImaginaryParts() throws Exception {
        final Product p = open();
        try {
            final Band q = band(p, "imaginary");
            final Band i = band(p, "real");
            assertNotNull(q);
            assertNotNull(i);
            final float[] expectedQ = new float[W * H], expectedI = new float[W * H];
            for (int y = 0, k = 0; y < H; y++) {
                for (int x = 0; x < W; x++, k++) {
                    expectedQ[k] = im(x, y);
                    expectedI[k] = re(x, y);
                }
            }
            assertArrayEquals(expectedI, read(p, i, 0, 0, W, H, 1), 0f);
            assertArrayEquals(expectedQ, read(p, q, 0, 0, W, H, 1), 0f);
        } finally {
            p.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void columnSubSamplingStepsThroughPixels() throws Exception {
        final Product p = open();
        try {
            final Band q = band(p, "imaginary");
            // columns 1, 3, 5 of row 2
            assertArrayEquals(new float[]{im(1, 2), im(3, 2), im(5, 2)}, read(p, q, 1, 2, 5, 1, 2), 0f);
        } finally {
            p.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void disposingReleasesTheComplexFiles() throws Exception {
        final Product p = open();
        final File file = new File(p.getFileLocation().getParentFile(), "s11.bin");
        read(p, band(p, "real"), 0, 0, W, H, 1);
        p.dispose();
        Files.delete(file.toPath()); // an open handle blocks the delete on Windows
        org.junit.Assert.assertFalse(file.exists());
    }
}
