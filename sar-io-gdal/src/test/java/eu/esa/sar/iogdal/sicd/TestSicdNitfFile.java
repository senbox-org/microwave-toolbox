/*
 * Copyright (C) 2026 SkyWatch Space Applications Inc. https://www.skywatch.com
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
package eu.esa.sar.iogdal.sicd;

import com.bc.ceres.annotation.STTM;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.*;

public class TestSicdNitfFile {

    static final String XML = "<SICD xmlns=\"urn:SICD:1.2.1\"><ImageData/></SICD>";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File write(int[] segRows, int cols, String pixelType, String ic) throws IOException {
        File f = tmp.newFile("x_UMBRA-05_SICD.nitf");
        SyntheticSicdNitf.write(f, "SICD000", "Umbra-05", "SICD: test_Umbra-05", segRows, cols, pixelType, ic, XML);
        return f;
    }

    @Test
    @STTM("SNAP-4345")
    public void parsesSingleSegmentAndReadsPixels() throws Exception {
        try (SicdNitfFile n = new SicdNitfFile(write(new int[]{3}, 4, "RE32F_IM32F", "NC"))) {
            assertEquals(3, n.getNumRows());
            assertEquals(4, n.getNumCols());
            assertEquals(8, n.getBytesPerPixel());
            assertEquals(XML, n.getSicdXml());
            float[] i = new float[3], q = new float[3];
            n.readRow(2, 1, 3, i, q);
            assertArrayEquals(new float[]{2001, 2002, 2003}, i, 0f);
            assertArrayEquals(new float[]{-2001, -2002, -2003}, q, 0f);
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void readsAcrossTwoStackedSegments() throws Exception {
        try (SicdNitfFile n = new SicdNitfFile(write(new int[]{2, 3}, 4, "RE32F_IM32F", "NC"))) {
            assertEquals(5, n.getNumRows());
            float[] i = new float[4], q = new float[4];
            n.readRow(3, 0, 4, i, q);
            assertArrayEquals(new float[]{3000, 3001, 3002, 3003}, i, 0f);
            n.readRow(1, 0, 4, i, q);
            assertArrayEquals(new float[]{1000, 1001, 1002, 1003}, i, 0f);
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void readsRe16iIm16i() throws Exception {
        try (SicdNitfFile n = new SicdNitfFile(write(new int[]{2}, 2, "RE16I_IM16I", "NC"))) {
            assertEquals(4, n.getBytesPerPixel());
            float[] i = new float[2], q = new float[2];
            n.readRow(1, 0, 2, i, q);
            assertArrayEquals(new float[]{1000, 1001}, i, 0f);
            assertArrayEquals(new float[]{-1000, -1001}, q, 0f);
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void rejectsCompressedSegment() throws Exception {
        File f = write(new int[]{2}, 2, "RE32F_IM32F", "C8");
        try {
            new SicdNitfFile(f).close();
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("IC=C8"));
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void byteOffsetUsesLongArithmetic() {
        assertEquals(12_800_000_921L, SicdNitfFile.byteOffset(929, 40000, 8, 39999, 39999));
    }

    @Test
    @STTM("SNAP-4345")
    public void concurrentReadsReturnCorrectValues() throws Exception {
        try (SicdNitfFile n = new SicdNitfFile(write(new int[]{64}, 64, "RE32F_IM32F", "NC"))) {
            ExecutorService pool = Executors.newFixedThreadPool(8);
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                final long seed = t;
                futures.add(pool.submit(() -> {
                    Random rnd = new Random(seed);
                    for (int k = 0; k < 500; k++) {
                        int row = rnd.nextInt(64), col0 = rnd.nextInt(60), len = 1 + rnd.nextInt(64 - col0);
                        float[] i = new float[len], q = new float[len];
                        n.readRow(row, col0, len, i, q);
                        for (int c = 0; c < len; c++) {
                            float v = row * 1000 + col0 + c;
                            if (i[c] != v || q[c] != -v) {
                                throw new AssertionError("row " + row + " col " + (col0 + c) + ": " + i[c] + "," + q[c]);
                            }
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) f.get();
            pool.shutdown();
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void sniffReturnsTitleIidAndSource() throws Exception {
        File f = write(new int[]{2}, 2, "RE32F_IM32F", "NC");
        assertArrayEquals(new String[]{"SICD: test_Umbra-05", "SICD000", "Umbra-05"}, SicdNitfFile.sniff(f));
        File junk = tmp.newFile("junk.nitf");
        Files.write(junk.toPath(), "CPHD/1.0.1\nnot a nitf file".getBytes());
        assertNull(SicdNitfFile.sniff(junk));
    }
}
