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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Patches a TIFF file in place so that the trailing image segments (strips or tiles) point past the
 * end of the file. Used by {@link TruncatedProduct#createWithDetachedTiffData}; never call it on a
 * shared test-data file.
 */
final class TiffDamage {

    private static final int TAG_PLANAR_CONFIGURATION = 284;
    private static final int TAG_SAMPLES_PER_PIXEL = 277;
    private static final int TAG_STRIP_OFFSETS = 273;
    private static final int TAG_TILE_OFFSETS = 324;

    private TiffDamage() {
    }

    /** @return number of segment offsets redirected past the end of the file */
    static int detachTrailingSegments(final Path tiff, final double keepFraction) throws IOException {
        if (keepFraction < 0 || keepFraction >= 1) {
            throw new IllegalArgumentException("keepFraction must be in [0, 1): " + keepFraction);
        }
        int patched = 0;
        try (FileChannel ch = FileChannel.open(tiff, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            final long fileSize = ch.size();
            final ByteBuffer head = read(ch, 0, 16, ByteOrder.BIG_ENDIAN);
            final ByteOrder order;
            if (head.get(0) == 'I' && head.get(1) == 'I') {
                order = ByteOrder.LITTLE_ENDIAN;
            } else if (head.get(0) == 'M' && head.get(1) == 'M') {
                order = ByteOrder.BIG_ENDIAN;
            } else {
                throw new IOException("not a TIFF file: " + tiff);
            }
            head.order(order);
            final int version = head.getShort(2) & 0xFFFF;
            final boolean big = version == 43;
            if (!big && version != 42) {
                throw new IOException("unknown TIFF version " + version + ": " + tiff);
            }
            final long beyond = fileSize + (1L << 20);
            long ifd = big ? head.getLong(8) : head.getInt(4) & 0xFFFFFFFFL;
            int guard = 0;
            while (ifd != 0 && guard++ < 1000) {
                final long countBytes = big ? 8 : 2;
                final ByteBuffer cnt = read(ch, ifd, (int) countBytes, order);
                final long n = big ? cnt.getLong(0) : cnt.getShort(0) & 0xFFFF;
                final int entrySize = big ? 20 : 12;
                final ByteBuffer entries = read(ch, ifd + countBytes, (int) (n * entrySize), order);

                int samples = 1;
                int planar = 1;
                for (int i = 0; i < n; i++) {
                    final int tag = entries.getShort(i * entrySize) & 0xFFFF;
                    if (tag == TAG_SAMPLES_PER_PIXEL) {
                        samples = entries.getShort(i * entrySize + (big ? 12 : 8)) & 0xFFFF;
                    } else if (tag == TAG_PLANAR_CONFIGURATION) {
                        planar = entries.getShort(i * entrySize + (big ? 12 : 8)) & 0xFFFF;
                    }
                }
                final int planes = planar == 2 ? Math.max(1, samples) : 1;

                for (int i = 0; i < n; i++) {
                    final int base = i * entrySize;
                    final int tag = entries.getShort(base) & 0xFFFF;
                    if (tag != TAG_STRIP_OFFSETS && tag != TAG_TILE_OFFSETS) {
                        continue;
                    }
                    final int type = entries.getShort(base + 2) & 0xFFFF;
                    final long count = big ? entries.getLong(base + 4) : entries.getInt(base + 4) & 0xFFFFFFFFL;
                    final int size = type == 16 ? 8 : type == 4 ? 4 : type == 3 ? 2 : -1;
                    if (size < 0 || (size == 2 && beyond > 0xFFFF) || (size == 4 && beyond > 0xFFFFFFFFL)) {
                        throw new IOException("cannot redirect offsets of type " + type + " past " + beyond);
                    }
                    final int inlineBytes = big ? 8 : 4;
                    final long valuePos = ifd + countBytes + base + (big ? 12 : 8);
                    final long arrayPos;
                    if (count * size <= inlineBytes) {
                        arrayPos = valuePos;
                    } else {
                        final ByteBuffer v = read(ch, valuePos, inlineBytes, order);
                        arrayPos = big ? v.getLong(0) : v.getInt(0) & 0xFFFFFFFFL;
                    }
                    final long perPlane = count / planes;
                    final long keep = (long) Math.ceil(perPlane * keepFraction);
                    final ByteBuffer value = ByteBuffer.allocate(size).order(order);
                    for (int plane = 0; plane < planes; plane++) {
                        for (long k = keep; k < perPlane; k++) {
                            value.clear();
                            if (size == 8) {
                                value.putLong(beyond);
                            } else if (size == 4) {
                                value.putInt((int) beyond);
                            } else {
                                value.putShort((short) beyond);
                            }
                            value.flip();
                            ch.write(value, arrayPos + (plane * perPlane + k) * size);
                            patched++;
                        }
                    }
                }
                final ByteBuffer next = read(ch, ifd + countBytes + n * entrySize, big ? 8 : 4, order);
                ifd = big ? next.getLong(0) : next.getInt(0) & 0xFFFFFFFFL;
            }
        }
        if (patched == 0) {
            throw new IOException("no strip or tile offsets found in " + tiff);
        }
        return patched;
    }

    private static ByteBuffer read(final FileChannel ch, final long pos, final int len, final ByteOrder order)
            throws IOException {
        final ByteBuffer b = ByteBuffer.allocate(len).order(order);
        while (b.hasRemaining()) {
            if (ch.read(b, pos + b.position()) < 0) {
                throw new IOException("unexpected end of TIFF at " + (pos + b.position()));
            }
        }
        b.flip();
        return b;
    }
}
