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
package eu.esa.sar.io.uavsar;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.ProductData;
import org.junit.Test;

import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.Assert.assertArrayEquals;

/**
 * UAVSAR complex (interleaved real, imaginary float) block reads, without product data: column sub-sampling
 * advanced the buffer by one value per pixel instead of two (review X2), so stepped reads mixed real and
 * imaginary parts.
 */
public class TestUAVSARComplexRead {

    private static final int W = 8, H = 3;

    private static float[] read(boolean real, int x0, int y0, int w, int h, int step) throws Exception {
        final ByteBuffer buf = ByteBuffer.allocate(W * H * 8).order(ByteOrder.LITTLE_ENDIAN);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                buf.putFloat(10 * y + x).putFloat(-(10 * y + x) - 0.5f);
            }
        }
        final MemoryCacheImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(buf.array()));
        in.setByteOrder(ByteOrder.LITTLE_ENDIAN);
        final int dw = (w - 1) / step + 1, dh = (h - 1) / step + 1;
        final float[] out = new float[dw * dh];
        final Method m = UAVSARReader.class.getDeclaredMethod("readBandRasterDataComplex", int.class, int.class,
                int.class, int.class, int.class, int.class, long.class, javax.imageio.stream.ImageInputStream.class,
                Band.class, int.class, ProductData.class, boolean.class);
        m.setAccessible(true);
        m.invoke(null, x0, y0, w, h, step, step, 0L, in, new Band("b", ProductData.TYPE_FLOAT32, W, H), dw,
                ProductData.createInstance(out), real);
        return out;
    }

    @Test
    @STTM("SNAP-4412")
    public void fullResolution() throws Exception {
        assertArrayEquals(new float[]{11, 12, 13, 21, 22, 23}, read(true, 1, 1, 3, 2, 1), 0f);
        assertArrayEquals(new float[]{-11.5f, -12.5f, -13.5f, -21.5f, -22.5f, -23.5f}, read(false, 1, 1, 3, 2, 1), 0f);
    }

    @Test
    @STTM("SNAP-4412")
    public void subSampled() throws Exception {
        // columns 0, 2, 4, 6 of rows 0 and 2
        assertArrayEquals(new float[]{0, 2, 4, 6, 20, 22, 24, 26}, read(true, 0, 0, 7, 3, 2), 0f);
        assertArrayEquals(new float[]{-0.5f, -2.5f, -4.5f, -6.5f, -20.5f, -22.5f, -24.5f, -26.5f},
                read(false, 0, 0, 7, 3, 2), 0f);
    }
}
