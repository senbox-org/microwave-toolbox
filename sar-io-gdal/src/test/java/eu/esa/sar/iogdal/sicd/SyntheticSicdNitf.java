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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Test helper: writes a minimal NITF 2.1 SICD file. Pixel at global (row r, col c) has
 * I = r*1000 + c and Q = -(r*1000 + c).
 */
public final class SyntheticSicdNitf {

    private static final String SECURITY = pad("U", 167);

    private SyntheticSicdNitf() {
    }

    public static void write(File out, String iid1, String isorce, String ftitle, int[] segmentRows, int numCols,
                             String pixelType, String ic, String desXml) throws IOException {
        final boolean f32 = "RE32F_IM32F".equals(pixelType);
        final int bytesPerSample = f32 ? 4 : 2;

        final String[] imgHeaders = new String[segmentRows.length];
        final byte[][] imgData = new byte[segmentRows.length][];
        int rowStart = 0;
        for (int s = 0; s < segmentRows.length; s++) {
            imgHeaders[s] = imageSubheader(iid1, isorce, segmentRows[s], numCols, f32, ic, s,
                    s == 0 ? 0 : segmentRows[s - 1]);
            imgData[s] = pixels(rowStart, segmentRows[s], numCols, f32, bytesPerSample);
            rowStart += segmentRows[s];
        }
        final String desHeader = "DE" + pad("XML_DATA_CONTENT", 25) + "01" + SECURITY + "0000";
        final byte[] desData = desXml.getBytes(StandardCharsets.UTF_8);

        final StringBuilder lens = new StringBuilder();
        lens.append(num(segmentRows.length, 3));
        for (int s = 0; s < segmentRows.length; s++) {
            lens.append(num(imgHeaders[s].length(), 6)).append(num(imgData[s].length, 10));
        }
        lens.append("000").append("000").append("000");
        lens.append("001").append(num(desHeader.length(), 4)).append(num(desData.length, 9));
        lens.append("000").append("00000").append("00000");

        final String pre = "NITF02.10" + "03" + "BF01" + pad("Synthetic", 10) + "20260101000000"
                + pad(ftitle, 80) + SECURITY + "00000" + "00000" + "0" + "\0\0\0" + pad("Test", 24) + pad("", 18);
        final int hl = pre.length() + 12 + 6 + lens.length();
        long fl = hl + desHeader.length() + desData.length;
        for (int s = 0; s < segmentRows.length; s++) {
            fl += imgHeaders[s].length() + imgData[s].length;
        }
        final String fileHeader = pre + num(fl, 12) + num(hl, 6) + lens;

        try (OutputStream os = new FileOutputStream(out)) {
            os.write(fileHeader.getBytes(StandardCharsets.ISO_8859_1));
            for (int s = 0; s < segmentRows.length; s++) {
                os.write(imgHeaders[s].getBytes(StandardCharsets.ISO_8859_1));
                os.write(imgData[s]);
            }
            os.write(desHeader.getBytes(StandardCharsets.ISO_8859_1));
            os.write(desData);
        }
    }

    private static String imageSubheader(String iid1, String isorce, int rows, int cols, boolean f32, String ic,
                                         int segIndex, int prevRows) {
        final StringBuilder sb = new StringBuilder();
        sb.append("IM").append(pad(iid1, 10)).append("20260101000000").append(pad("", 17)).append(pad("", 80));
        sb.append(SECURITY).append("0").append(pad(isorce, 42));
        sb.append(num(rows, 8)).append(num(cols, 8));
        sb.append(f32 ? "R  " : "SI ").append(pad("NODISPLY", 8)).append(pad("SAR", 8));
        sb.append(f32 ? "32" : "16").append("R").append(" ");   // ABPP, PJUST, ICORDS=' '
        sb.append("0").append(pad(ic, 2)).append("2");          // NICOM, IC, NBANDS
        sb.append("  ").append(pad("I", 6)).append("N").append("   ").append("0");
        sb.append("  ").append(pad("Q", 6)).append("N").append("   ").append("0");
        sb.append("0").append("P").append("0001").append("0001").append("0000").append("0000");
        sb.append(f32 ? "32" : "16");
        sb.append(num(segIndex + 1, 3)).append(num(segIndex, 3));
        sb.append(num(prevRows, 5)).append("00000");
        sb.append("1.0 ").append("00000").append("00000");
        return sb.toString();
    }

    private static byte[] pixels(int rowStart, int rows, int cols, boolean f32, int bytesPerSample) {
        final ByteBuffer bb = ByteBuffer.allocate(rows * cols * 2 * bytesPerSample).order(ByteOrder.BIG_ENDIAN);
        for (int r = rowStart; r < rowStart + rows; r++) {
            for (int c = 0; c < cols; c++) {
                final int v = r * 1000 + c;
                if (f32) {
                    bb.putFloat(v).putFloat(-v);
                } else {
                    bb.putShort((short) v).putShort((short) -v);
                }
            }
        }
        return bb.array();
    }

    static String pad(String s, int n) {
        final StringBuilder sb = new StringBuilder(s.length() > n ? s.substring(0, n) : s);
        while (sb.length() < n) sb.append(' ');
        return sb.toString();
    }

    static String num(long v, int n) {
        return String.format("%0" + n + "d", v);
    }
}
