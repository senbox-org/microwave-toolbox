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
package eu.esa.sar.io.snaphu;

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
import static org.junit.Assert.assertEquals;

/**
 * Complex SNAPHU (ENVI) files: q has the file's precision (it was always float32) and column sub-sampling
 * steps through the pixels.
 */
public class TestSNAPHUComplexRead {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final int W = 5, H = 2;

    private Product open() throws Exception {
        final File dir = tmp.newFolder("snaphu");
        final ByteBuffer buf = ByteBuffer.allocate(W * H * 16).order(ByteOrder.LITTLE_ENDIAN);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                buf.putDouble(10 * y + x + 0.125).putDouble(-(10 * y + x) - 1e-9);
            }
        }
        Files.write(new File(dir, "ifg.img").toPath(), buf.array());
        final File hdr = new File(dir, "ifg.img.hdr");
        Files.write(hdr.toPath(), ("ENVI\ndescription = {synthetic}\nsamples = " + W + "\nlines = " + H
                + "\nbands = 1\nheader offset = 0\nfile type = ENVI Standard\ndata type = 9\ninterleave = bsq\n"
                + "byte order = 0\n").getBytes(StandardCharsets.US_ASCII));
        return new SNAPHUProductReaderPlugIn().createReaderInstance().readProductNodes(hdr, null);
    }

    @Test
    @STTM("SNAP-4412")
    public void complexFloat64() throws Exception {
        final Product p = open();
        try {
            final Band q = p.getBand("q_band");
            assertEquals(ProductData.TYPE_FLOAT64, p.getBand("i_band").getDataType());
            assertEquals("q keeps the file's float64 precision", ProductData.TYPE_FLOAT64, q.getDataType());

            final double[] all = new double[W * H];
            ((SNAPHUReader) p.getProductReader()).readBandRasterDataImpl(0, 0, W, H, 1, 1, q, 0, 0, W, H,
                    ProductData.createInstance(all), ProgressMonitor.NULL);
            final double[] expected = new double[W * H];
            for (int y = 0, k = 0; y < H; y++) {
                for (int x = 0; x < W; x++) {
                    expected[k++] = -(10 * y + x) - 1e-9;
                }
            }
            assertArrayEquals(expected, all, 0);

            final double[] stepped = new double[3];
            ((SNAPHUReader) p.getProductReader()).readBandRasterDataImpl(0, 1, W, 1, 2, 1, q, 0, 0, 3, 1,
                    ProductData.createInstance(stepped), ProgressMonitor.NULL);
            assertArrayEquals(new double[]{-10 - 1e-9, -12 - 1e-9, -14 - 1e-9}, stepped, 0);
        } finally {
            p.dispose();
        }
    }
}
