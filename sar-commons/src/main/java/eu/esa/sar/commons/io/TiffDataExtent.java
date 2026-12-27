/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.commons.io;

import javax.imageio.stream.ImageInputStream;
import java.io.IOException;
import java.nio.ByteOrder;

/**
 * Checks, before any pixel is read, that every strip or tile of a TIFF lies inside the file (review N5). imageio-ext's
 * TIFF reader, the one SNAP uses, returns zeros for image data past the end of the file instead of raising, so a
 * truncated download otherwise reads as a valid image with a black bottom whatever the SAR reader does with errors.
 */
public final class TiffDataExtent {

    private static final int MAX_IFDS = 64;
    /** Larger IFD entry or value counts mean a corrupt header: the check stands aside for the TIFF reader to refuse. */
    private static final long MAX_ENTRIES = 4096;
    private static final long MAX_VALUES = 1L << 24;
    /**
     * On a cache stream a seek pulls every byte before the target through the cache: header structures past this
     * offset (an IFD at the end of the file, as in Sentinel-1 measurement TIFFs) leave the file unchecked rather than
     * decompress the whole band at open.
     */
    static final long CACHE_STREAM_SEEK_LIMIT = 16L << 20;

    private TiffDataExtent() {
    }

    /**
     * Throws when the TIFF's image data extends past the end of the stream. Does nothing when the stream is not a
     * TIFF or its length is unknown. The stream position is restored.
     */
    public static void check(final ImageInputStream stream, final String name) throws IOException {
        check(stream, name, -1);
    }

    /**
     * As {@link #check(ImageInputStream, String)}, with the file's length when the stream cannot give it: a memory or
     * temporary-file cache over a zip entry or input stream reports -1, so it was never checked (adversarial review).
     *
     * @param knownLength the length of the file the stream reads, or a negative value if unknown
     */
    public static void check(final ImageInputStream stream, final String name, final long knownLength)
            throws IOException {
        final long streamLength = stream.length();
        final long length = streamLength > 0 ? streamLength : knownLength;
        if (length <= 0) {
            return;
        }
        final long end = dataEnd(stream, streamLength > 0 ? Long.MAX_VALUE : CACHE_STREAM_SEEK_LIMIT);
        if (end > length) {
            throw new IOException("TIFF " + name + " is truncated: its image data needs " + end
                    + " bytes, the file has " + length);
        }
    }

    /** One past the last byte of image data over all IFDs; 0 when the stream is not a TIFF. */
    static long dataEnd(final ImageInputStream stream) throws IOException {
        return dataEnd(stream, Long.MAX_VALUE);
    }

    /** As {@link #dataEnd(ImageInputStream)}; 0 (unchecked) when a header structure lies past {@code seekLimit}. */
    static long dataEnd(final ImageInputStream stream, final long seekLimit) throws IOException {
        final long pos = stream.getStreamPosition();
        final ByteOrder order = stream.getByteOrder();
        try {
            stream.seek(0);
            final int b0 = stream.read(), b1 = stream.read();
            if (b0 == 'I' && b1 == 'I') {
                stream.setByteOrder(ByteOrder.LITTLE_ENDIAN);
            } else if (b0 == 'M' && b1 == 'M') {
                stream.setByteOrder(ByteOrder.BIG_ENDIAN);
            } else {
                return 0;
            }
            final int magic = stream.readUnsignedShort();
            final boolean big;
            if (magic == 42) {
                big = false;
            } else if (magic == 43) {
                big = true;
                if (stream.readUnsignedShort() != 8) {
                    return 0;
                }
                stream.readUnsignedShort();
            } else {
                return 0;
            }
            long ifd = big ? stream.readLong() : stream.readUnsignedInt();
            final long known = stream.length();
            // tables are read only up to here: the file end (a table past it is a truncated file) or the seek limit
            final long readLimit = known > 0 ? Math.min(seekLimit, known) : seekLimit;
            long end = 0;
            for (int n = 0; ifd != 0 && n < MAX_IFDS; n++) {
                if (ifd > seekLimit || (n > 0 && (ifd < 0 || known > 0 && ifd >= known))) {
                    break; // later IFDs (e.g. overviews at the end) unchecked; the data end found so far stands
                }
                stream.seek(ifd);
                final long entries;
                try {
                    entries = big ? stream.readLong() : stream.readUnsignedShort();
                } catch (java.io.EOFException e) {
                    if (n > 0) {
                        break; // a stray next-IFD offset, as below, on a stream that does not know its length
                    }
                    throw e;
                }
                if (entries < 0 || entries > MAX_ENTRIES) {
                    if (n > 0) {
                        break; // a stray next-IFD offset does not touch the image: its data end stands
                    }
                    return 0; // corrupt: a 2^63 BigTIFF count looped for ever
                }
                long[] offsets = null, counts = null;
                final Layout layout = new Layout();
                try {
                    for (long e = 0; e < entries; e++) {
                        final long entryPos = ifd + (big ? 8 : 2) + e * (big ? 20 : 12);
                        stream.seek(entryPos);
                        final int tag = stream.readUnsignedShort();
                        if (tag == 273 || tag == 324) {
                            offsets = readValues(stream, big, readLimit, known);
                        } else if (tag == 279 || tag == 325) {
                            counts = readValues(stream, big, readLimit, known);
                        } else if (Layout.isTag(tag)) {
                            layout.set(tag, readValues(stream, big, readLimit, known));
                        }
                    }
                } catch (BeyondSeekLimit e) {
                    break; // as above
                } catch (java.io.EOFException e) {
                    if (n > 0) {
                        break; // an unreadable later IFD, as above
                    }
                    throw e;
                }
                stream.seek(ifd + (big ? 8 : 2) + entries * (big ? 20 : 12));
                long next;
                try {
                    next = big ? stream.readLong() : stream.readUnsignedInt();
                } catch (java.io.EOFException e) {
                    next = 0; // the last IFD ends the file without its terminating offset
                }
                if (offsets != null && counts != null) {
                    for (int i = 0; i < Math.min(offsets.length, counts.length); i++) {
                        if (counts[i] > 0) {
                            end = Math.max(end, offsets[i] + Math.min(counts[i], layout.bytesNeeded(i)));
                        }
                    }
                }
                ifd = next;
            }
            return end;
        } finally {
            stream.setByteOrder(order);
            stream.seek(pos);
        }
    }

    /**
     * How many bytes the rows of a strip or tile take when the data is not compressed. Some writers round StripByteCounts
     * up (whole last strip, page padding): such a file ends before offset + count with every pixel present.
     */
    private static final class Layout {
        private long width, height, samples = 1, bits = 1, compression = 1, planar = 1;
        private long rowsPerStrip = Long.MAX_VALUE, tileWidth, tileHeight;

        static boolean isTag(final int tag) {
            return tag == 256 || tag == 257 || tag == 258 || tag == 259 || tag == 277 || tag == 278 || tag == 284
                    || tag == 322 || tag == 323;
        }

        void set(final int tag, final long[] values) {
            if (values == null) {
                return;
            }
            final long v = values[0];
            switch (tag) {
                case 256: width = v; break;
                case 257: height = v; break;
                case 258: bits = java.util.Arrays.stream(values).max().getAsLong(); break;
                case 259: compression = v; break;
                case 277: samples = v; break;
                case 278: rowsPerStrip = v; break;
                case 284: planar = v; break;
                case 322: tileWidth = v; break;
                default: tileHeight = v;
            }
        }

        /** Long.MAX_VALUE when the count has to be taken as it is: compressed data or an unusable header. */
        long bytesNeeded(final int index) {
            if (compression != 1 || width <= 0 || height <= 0 || samples <= 0 || bits <= 0) {
                return Long.MAX_VALUE;
            }
            final boolean tiled = tileWidth > 0 && tileHeight > 0;
            final long rows = tiled ? tileHeight : Math.min(rowsPerStrip, height);
            if (rows <= 0) {
                return Long.MAX_VALUE;
            }
            final long across = tiled ? (width + tileWidth - 1) / tileWidth : 1;
            final long perPlane = across * ((height + rows - 1) / rows);
            final long firstRow = index % perPlane / across * rows;
            final long bitsPerRow = (tiled ? tileWidth : width) * bits * (planar == 2 ? 1 : samples);
            return (bitsPerRow + 7) / 8 * Math.min(rows, height - firstRow);
        }
    }

    /** A strip/tile table past the seek limit: the file is left unchecked. */
    private static final class BeyondSeekLimit extends RuntimeException {
        BeyondSeekLimit() {
            super(null, null, false, false);
        }
    }

    /** Values of the IFD entry whose tag has just been read (the stream is at its type field). */
    private static long[] readValues(final ImageInputStream stream, final boolean big, final long readLimit,
                                     final long known) throws IOException {
        final int type = stream.readUnsignedShort();
        final long count = big ? stream.readLong() : stream.readUnsignedInt();
        final int size = type == 3 ? 2 : type == 4 ? 4 : type == 16 ? 8 : 0;
        if (size == 0 || count <= 0 || count > MAX_VALUES) { // a corrupt count allocated up to 16 GB
            return null;
        }
        final int inline = big ? 8 : 4;
        if (count * size > inline) {
            final long at = big ? stream.readLong() : stream.readUnsignedInt();
            if (at + count * size > readLimit) { // checked before allocating: a corrupt count allocated up to 128 MB
                if (known > 0 && at + count * size > known) {
                    throw new java.io.EOFException("TIFF strip/tile table runs past the end of the file");
                }
                throw new BeyondSeekLimit();
            }
            stream.seek(at);
        }
        final int n = (int) count;
        final long[] v = new long[n];
        // one bulk read of raw bytes, decoded here in the stream's byte order: per-value reads are a system call each
        // on an unbuffered FileImageInputStream (the stream's typed readFully(long[]) gave wrong LONG8 values)
        final byte[] raw = new byte[n * size];
        stream.readFully(raw);
        final java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(raw).order(stream.getByteOrder());
        for (int i = 0; i < n; i++) {
            v[i] = size == 2 ? buf.getShort() & 0xFFFFL : size == 4 ? buf.getInt() & 0xFFFFFFFFL : buf.getLong();
        }
        return v;
    }
}
