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
package org.csa.rstb.io.radarsat1;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** The histogram record gives the number of lines only when the image file does not. Data-free. */
public class TestRadarsatImageFile {

    private static final int DESCRIPTOR = 16252;

    private static MemoryCacheImageInputStream imageFile(final int lines) {
        final byte[] b = new byte[DESCRIPTOR + 20000];
        Arrays.fill(b, 0, DESCRIPTOR, (byte) ' ');
        ByteBuffer.wrap(b).putInt(8, DESCRIPTOR).putInt(DESCRIPTOR + 8, 20000);
        // "Number of lines per data set" (I8) and "Number of pixels per line per SAR channel" (I8)
        System.arraycopy(String.format("%8d%4d%8d", lines, 0, 100).getBytes(StandardCharsets.US_ASCII), 0, b, 236, 20);
        return new MemoryCacheImageInputStream(new ByteArrayInputStream(b));
    }

    @Test
    @STTM("SNAP-4412")
    public void histogramIsNotNeededWhenTheImageGivesItsLines() throws Exception {
        assertEquals(7, new RadarsatImageFile(imageFile(7), null).getRasterHeight());
    }

    @Test
    @STTM("SNAP-4412")
    public void missingLinesAndHistogramRaise() {
        try {
            new RadarsatImageFile(imageFile(0), null);
            fail("no number of lines");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("histogram"));
        }
    }
}
