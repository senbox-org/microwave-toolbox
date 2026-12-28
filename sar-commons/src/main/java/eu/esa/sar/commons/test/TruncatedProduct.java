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
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * A disposable mirror of a product folder in which selected image files are truncated, for
 * error-propagation tests ({@link ReaderConformance#assertTruncatedDataFails}).
 * <p>
 * Every other file is hard-linked when possible (same volume) and copied otherwise, so large
 * products cost little. The mirror is created under {@code workDir} (use the module's
 * {@code target} folder, never the shared test-data tree) and deleted by {@link #close()}.
 * Zipped products are not supported: truncating a zip removes its central directory, which only
 * tests the zip layer.
 * <p>
 * Limitation: a file whose header sits at its end (GeoTIFFs with the IFD after the image data, as
 * RADARSAT-2, RCM and RADARSAT-1 write them; HDF5 with late metadata) becomes unreadable as a whole, so
 * the reader fails at open time and its read-error handling is not exercised. Use
 * {@link #createWithDetachedTiffData} for such TIFFs.
 */
public final class TruncatedProduct implements AutoCloseable {

    private final Path sourceRoot;
    private final Path mirrorRoot;

    private TruncatedProduct(final Path sourceRoot, final Path mirrorRoot) {
        this.sourceRoot = sourceRoot;
        this.mirrorRoot = mirrorRoot;
    }

    /**
     * @param productRoot  folder holding the product
     * @param workDir      parent for the mirror (e.g. {@code Paths.get("target")})
     * @param keepFraction fraction of each truncated file to keep, 0..1
     * @param imageFiles   files under {@code productRoot} to truncate
     */
    public static TruncatedProduct create(final Path productRoot, final Path workDir, final double keepFraction,
                                          final Path... imageFiles) throws IOException {
        return mirror(productRoot, workDir, imageFiles,
                (from, to, size) -> copyPrefix(from, to, (long) (size * keepFraction)));
    }

    /**
     * Like {@link #create}, for TIFF images whose header (IFD) sits after the image data: each named
     * GeoTIFF is copied whole, then the strip/tile offsets of its trailing {@code 1 - keepFraction} of
     * segments (per sample plane) are pointed past the end of the file. The product still opens, and
     * reading the bottom of the image hits end-of-file - the same failure as a truncated download,
     * but reachable for RADARSAT-2, RCM and similar layouts. Classic TIFF and BigTIFF; all IFDs.
     */
    public static TruncatedProduct createWithDetachedTiffData(final Path productRoot, final Path workDir,
                                                              final double keepFraction,
                                                              final Path... tiffFiles) throws IOException {
        return mirror(productRoot, workDir, tiffFiles, (from, to, size) -> {
            Files.copy(from, to); // never a hard link: the copy is patched in place
            TiffDamage.detachTrailingSegments(to, keepFraction);
        });
    }

    /**
     * An undamaged mirror of {@code productRoot}, for file-release checks ({@link #assertNoOpenFiles()}) that must
     * not touch the shared test-data tree.
     */
    public static TruncatedProduct mirrorOf(final Path productRoot, final Path workDir) throws IOException {
        return mirror(productRoot, workDir, new Path[0], (from, to, size) -> {
            throw new IllegalStateException("nothing to damage");
        });
    }

    private interface Damage {
        void apply(Path from, Path to, long size) throws IOException;
    }

    private static TruncatedProduct mirror(final Path productRoot, final Path workDir, final Path[] imageFiles,
                                           final Damage damage) throws IOException {
        if (!Files.isDirectory(productRoot)) {
            throw new IllegalArgumentException("productRoot must be a folder: " + productRoot);
        }
        final Path source = productRoot.toAbsolutePath().normalize();
        final Path mirror = workDir.toAbsolutePath().normalize()
                .resolve("truncated-" + UUID.randomUUID()).resolve(source.getFileName());
        Files.createDirectories(mirror);

        final java.util.Set<Path> toTruncate = new java.util.HashSet<>();
        for (Path image : imageFiles) {
            final Path abs = image.isAbsolute() ? image.normalize() : source.resolve(image).normalize();
            if (!abs.startsWith(source) || !Files.isRegularFile(abs)) {
                throw new IllegalArgumentException("not a file inside " + source + ": " + image);
            }
            toTruncate.add(abs);
        }

        Files.walkFileTree(source, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(final Path dir, final BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(mirror.resolve(source.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(final Path file, final BasicFileAttributes attrs) throws IOException {
                final Path target = mirror.resolve(source.relativize(file).toString());
                if (toTruncate.contains(file.normalize())) {
                    damage.apply(file, target, attrs.size());
                } else {
                    try {
                        Files.createLink(target, file);
                    } catch (IOException | UnsupportedOperationException e) {
                        Files.copy(file, target);
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return new TruncatedProduct(source, mirror);
    }

    private static void copyPrefix(final Path from, final Path to, final long bytes) throws IOException {
        try (InputStream in = Files.newInputStream(from); OutputStream out = Files.newOutputStream(to)) {
            final byte[] buffer = new byte[1 << 20];
            long remaining = bytes;
            while (remaining > 0) {
                final int n = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (n < 0) {
                    break;
                }
                out.write(buffer, 0, n);
                remaining -= n;
            }
        }
    }

    /** Root of the mirrored product folder. */
    public Path getRoot() {
        return mirrorRoot;
    }

    /** Maps a path inside the original product folder to its mirror. */
    public Path resolve(final Path originalPath) {
        final Path abs = originalPath.toAbsolutePath().normalize();
        if (!abs.startsWith(sourceRoot)) {
            throw new IllegalArgumentException(originalPath + " is not inside " + sourceRoot);
        }
        return mirrorRoot.resolve(sourceRoot.relativize(abs).toString());
    }

    /**
     * Fails if a file under the mirror is still open. Windows refuses to rename a folder while any file below it is
     * open, whichever way it was opened (NIO channels share delete, so deleting a file proves nothing). Elsewhere the
     * check cannot be made and passes. Call after the product is disposed, or after a failed open.
     */
    public void assertNoOpenFiles() throws IOException {
        if (!canCheckOpenFiles()) {
            return; // callers assume canCheckOpenFiles(), so the test reports skipped rather than passed
        }
        final Path moved = mirrorRoot.resolveSibling(mirrorRoot.getFileName() + ".released");
        try {
            Files.move(mirrorRoot, moved);
        } catch (IOException e) {
            throw new AssertionError("files are still open under " + mirrorRoot + ": " + lockedFiles(), e);
        }
        Files.move(moved, mirrorRoot);
    }

    /**
     * Whether {@link #assertNoOpenFiles()} can detect an open file: only Windows refuses to rename a folder with an
     * open handle below it. Tests that rely on it should {@code Assume.assumeTrue(canCheckOpenFiles())}.
     */
    public static boolean canCheckOpenFiles() {
        return System.getProperty("os.name", "").toLowerCase().startsWith("windows");
    }

    /** Files that cannot be renamed in place: opened without share-delete (RandomAccessFile, FileInputStream). */
    private java.util.List<String> lockedFiles() throws IOException {
        final java.util.List<String> locked = new java.util.ArrayList<>();
        try (Stream<Path> paths = Files.walk(mirrorRoot)) {
            paths.filter(Files::isRegularFile).forEach(f -> {
                final Path probe = f.resolveSibling(f.getFileName() + ".probe");
                try {
                    Files.move(f, probe);
                    Files.move(probe, f);
                } catch (IOException e) {
                    locked.add(mirrorRoot.relativize(f).toString());
                }
            });
        }
        return locked.isEmpty() ? java.util.Collections.singletonList("(held through a share-delete handle or a mapping)")
                : locked;
    }

    @Override
    public void close() throws IOException {
        final Path container = mirrorRoot.getParent();
        try (Stream<Path> paths = Files.walk(container)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignore) {
                    // a reader that leaked a handle keeps the file locked on Windows; leave it for target cleanup
                }
            });
        }
    }
}
