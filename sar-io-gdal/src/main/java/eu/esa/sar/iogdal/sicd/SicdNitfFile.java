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

import javax.imageio.stream.FileImageInputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java reader for SICD NITF 2.1 files: uncompressed, pixel-interleaved I/Q image
 * segments stacked by rows, plus the SICD XML in a DES. GDAL maps complex pixels to a single
 * real band, losing Q, hence this reader.
 */
public final class SicdNitfFile implements Closeable {

    private static final String MAGIC = "NITF02.10";
    /** Offset of FL in the file header: FHDR..OPHONE. */
    private static final int FL_OFFSET = 9 + 2 + 4 + 10 + 14 + 80 + 167 + 5 + 5 + 1 + 3 + 24 + 18;
    /** Offset of FTITLE in the file header. */
    private static final int FTITLE_OFFSET = 9 + 2 + 4 + 10 + 14;
    /** Offset of ISORCE in an image subheader. */
    private static final int ISORCE_OFFSET = 2 + 10 + 14 + 17 + 80 + 167 + 1;

    private static final class Segment {
        final int firstRow;
        final int numRows;
        final long dataStart;

        Segment(int firstRow, int numRows, long dataStart) {
            this.firstRow = firstRow;
            this.numRows = numRows;
            this.dataStart = dataStart;
        }
    }

    private final FileImageInputStream stream;
    private final List<Segment> segments = new ArrayList<>();
    private final int numRows;
    private final int numCols;
    private final int bytesPerPixel;
    private final boolean float32;
    private final String sicdXml;
    private byte[] rowBuffer = new byte[0];

    public SicdNitfFile(File file) throws IOException {
        stream = new FileImageInputStream(file);
        stream.setByteOrder(ByteOrder.BIG_ENDIAN);
        try {
            if (!MAGIC.equals(readString(0, 9))) {
                throw new IOException("Not a NITF 2.1 file: " + file);
            }
            final Cursor c = new Cursor(FL_OFFSET);
            c.skip(12);                       // FL
            final long hl = c.num(6);
            final int numi = (int) c.num(3);
            final long[][] img = new long[numi][2];
            for (int i = 0; i < numi; i++) {
                img[i][0] = c.num(6);
                img[i][1] = c.num(10);
            }
            final long graphicsLen = segmentTotal(c, (int) c.num(3), 4, 6);
            c.skip(3);                        // NUMX
            final long textLen = segmentTotal(c, (int) c.num(3), 4, 5);
            final int numdes = (int) c.num(3);
            final long[][] des = new long[numdes][2];
            for (int i = 0; i < numdes; i++) {
                des[i][0] = c.num(4);
                des[i][1] = c.num(9);
            }

            long offset = hl;
            int rows = 0;
            int cols = -1;
            int bpp = -1;
            boolean f32 = false;
            for (int i = 0; i < numi; i++) {
                final SegmentInfo info = parseImageSubheader(offset);
                if (cols >= 0 && info.cols != cols) {
                    throw new IOException("Unsupported SICD NITF image segment: NCOLS=" + info.cols
                            + " differs from first segment NCOLS=" + cols);
                }
                cols = info.cols;
                bpp = info.bytesPerPixel;
                f32 = info.float32;
                segments.add(new Segment(rows, info.rows, offset + img[i][0]));
                rows += info.rows;
                offset += img[i][0] + img[i][1];
            }
            if (segments.isEmpty()) {
                throw new IOException("NITF file has no image segments: " + file);
            }
            offset += graphicsLen + textLen;

            String xml = null;
            for (int i = 0; i < numdes && xml == null; i++) {
                final String payload = readString(offset + des[i][0], (int) des[i][1], StandardCharsets.UTF_8);
                if (payload.contains("<SICD")) {
                    xml = payload;
                }
                offset += des[i][0] + des[i][1];
            }
            if (xml == null) {
                throw new IOException("No SICD XML DES found");
            }
            this.numRows = rows;
            this.numCols = cols;
            this.bytesPerPixel = bpp;
            this.float32 = f32;
            this.sicdXml = xml;
        } catch (IOException | RuntimeException e) {
            stream.close();
            throw e;
        }
    }

    /** {FTITLE, IID1 of the first image segment ("" if none), ISORCE}; null if not a readable NITF 2.1 file. */
    public static String[] sniff(File f) {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            final byte[] head = new byte[FL_OFFSET + 12 + 6 + 3 + 6];
            if (raf.length() < head.length) {
                return null;
            }
            raf.readFully(head);
            final String s = new String(head, StandardCharsets.ISO_8859_1);
            if (!s.startsWith(MAGIC)) {
                return null;
            }
            final String ftitle = s.substring(FTITLE_OFFSET, FTITLE_OFFSET + 80).trim();
            final long hl = Long.parseLong(s.substring(FL_OFFSET + 12, FL_OFFSET + 18).trim());
            final int numi = Integer.parseInt(s.substring(FL_OFFSET + 18, FL_OFFSET + 21).trim());
            if (numi == 0) {
                return new String[]{ftitle, "", ""};
            }
            final byte[] sub = new byte[ISORCE_OFFSET + 42];
            raf.seek(hl);
            raf.readFully(sub);
            final String sh = new String(sub, StandardCharsets.ISO_8859_1);
            return new String[]{ftitle, sh.substring(2, 12).trim(), sh.substring(ISORCE_OFFSET, ISORCE_OFFSET + 42).trim()};
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    public int getNumRows() { return numRows; }
    public int getNumCols() { return numCols; }
    public int getBytesPerPixel() { return bytesPerPixel; }
    public String getSicdXml() { return sicdXml; }

    static long byteOffset(long segmentDataStart, int numCols, int bytesPerPixel, int rowInSegment, int col) {
        return segmentDataStart + ((long) rowInSegment * numCols + col) * bytesPerPixel;
    }

    /** Reads numCols pixels of one SICD row starting at col0; either output array may be null. */
    public synchronized void readRow(int row, int col0, int count, float[] iOut, float[] qOut) throws IOException {
        if (row < 0 || row >= numRows || col0 < 0 || count < 0 || col0 + count > numCols) {
            throw new IOException("SICD read out of range: row " + row + " cols " + col0 + "+" + count
                    + " in " + numRows + "x" + numCols);
        }
        Segment seg = segments.get(0);
        for (Segment s : segments) {
            if (row >= s.firstRow && row < s.firstRow + s.numRows) {
                seg = s;
                break;
            }
        }
        final int len = count * bytesPerPixel;
        if (rowBuffer.length < len) {
            rowBuffer = new byte[len];
        }
        stream.seek(byteOffset(seg.dataStart, numCols, bytesPerPixel, row - seg.firstRow, col0));
        stream.readFully(rowBuffer, 0, len);
        final ByteBuffer bb = ByteBuffer.wrap(rowBuffer, 0, len).order(ByteOrder.BIG_ENDIAN);
        for (int k = 0; k < count; k++) {
            final float i = float32 ? bb.getFloat() : bb.getShort();
            final float q = float32 ? bb.getFloat() : bb.getShort();
            if (iOut != null) iOut[k] = i;
            if (qOut != null) qOut[k] = q;
        }
    }

    @Override
    public synchronized void close() throws IOException {
        stream.close();
    }

    // ---- parsing ----

    private static final class SegmentInfo {
        int rows, cols, bytesPerPixel;
        boolean float32;
    }

    private SegmentInfo parseImageSubheader(long start) throws IOException {
        final Cursor c = new Cursor(start + ISORCE_OFFSET + 42);
        final SegmentInfo info = new SegmentInfo();
        info.rows = (int) c.num(8);
        info.cols = (int) c.num(8);
        final String pvtype = c.str(3).trim();
        c.skip(8 + 8 + 2 + 1);               // IREP, ICAT, ABPP, PJUST
        final String icords = c.str(1);
        if (!icords.trim().isEmpty()) {
            c.skip(60);                       // IGEOLO
        }
        final int nicom = (int) c.num(1);
        c.skip(80L * nicom);
        final String ic = c.str(2).trim();
        if (!"NC".equals(ic)) {
            throw unsupported("IC", ic);
        }
        int nbands = (int) c.num(1);
        if (nbands == 0) {
            nbands = (int) c.num(5);
        }
        if (nbands != 2) {
            throw unsupported("NBANDS", String.valueOf(nbands));
        }
        for (int b = 0; b < nbands; b++) {
            c.skip(2 + 6 + 1 + 3);            // IREPBAND, ISUBCAT, IFC, IMFLT
            final int nluts = (int) c.num(1);
            if (nluts > 0) {
                final int nelut = (int) c.num(5);
                c.skip((long) nluts * nelut);
            }
        }
        c.skip(1);                            // ISYNC
        final String imode = c.str(1);
        if (!"P".equals(imode)) {
            throw unsupported("IMODE", imode);
        }
        final long nbpr = c.num(4), nbpc = c.num(4);
        if (nbpr != 1 || nbpc != 1) {
            throw unsupported("NBPRxNBPC", nbpr + "x" + nbpc);
        }
        c.skip(4 + 4);                        // NPPBH, NPPBV
        final int nbpp = (int) c.num(2);
        if ("R".equals(pvtype) && nbpp == 32) {
            info.float32 = true;
            info.bytesPerPixel = 8;
        } else if ("SI".equals(pvtype) && nbpp == 16) {
            info.float32 = false;
            info.bytesPerPixel = 4;
        } else {
            throw unsupported("PVTYPE/NBPP", pvtype + "/" + nbpp);
        }
        return info;
    }

    private static IOException unsupported(String field, String value) {
        return new IOException("Unsupported SICD NITF image segment: " + field + "=" + value);
    }

    private long segmentTotal(Cursor c, int count, int shLen, int dataLen) throws IOException {
        long total = 0;
        for (int i = 0; i < count; i++) {
            total += c.num(shLen) + c.num(dataLen);
        }
        return total;
    }

    private String readString(long pos, int len) throws IOException {
        return readString(pos, len, StandardCharsets.ISO_8859_1);
    }

    private String readString(long pos, int len, java.nio.charset.Charset cs) throws IOException {
        final byte[] b = new byte[len];
        stream.seek(pos);
        stream.readFully(b);
        return new String(b, cs);
    }

    /** Sequential fixed-width field reader. */
    private final class Cursor {
        private long pos;

        Cursor(long pos) {
            this.pos = pos;
        }

        String str(int len) throws IOException {
            final String s = readString(pos, len);
            pos += len;
            return s;
        }

        long num(int len) throws IOException {
            final String s = str(len).trim();
            try {
                return Long.parseLong(s);
            } catch (NumberFormatException e) {
                throw new IOException("Malformed NITF numeric field at byte " + (pos - len) + ": '" + s + "'");
            }
        }

        void skip(long len) {
            pos += len;
        }
    }
}
