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
package eu.esa.sar.commons.io;

import org.esa.snap.core.util.SystemUtils;

import javax.imageio.stream.FileCacheImageInputStream;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageInputStreamImpl;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.lang.ref.Cleaner;
import java.nio.file.Files;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Seekable {@link ImageInputStream} over a sequential {@code InputStream}, caching what has been
 * read in a temporary file: the same contract as {@link FileCacheImageInputStream}, but filling
 * the cache in 256 KiB chunks instead of 1 KiB ones.
 * <p>
 * SAR GeoTIFFs keep their IFD at the end of the file, so the first access pulls the whole entry
 * through the cache. For an 855 MB S1 GRD band from a DEFLATED zip, FileCacheImageInputStream's
 * 1 KiB writes cost ~22 s on top of the ~11 s inflate; this stream adds only the disk write.
 * <p>
 * Cache file lifetime: {@link #close()} deletes it (the source stream is not closed, as with
 * FileCacheImageInputStream); an unclosed, unreachable instance is released by a {@link Cleaner};
 * whatever is still open at JVM exit is released by a shutdown hook; and files orphaned by a
 * killed JVM are removed by {@link #deleteStaleCacheFiles(File, long, long)}.
 * <p>
 * A failure while filling the cache (e.g. disk full) poisons the stream: every later read throws,
 * instead of serving bytes shifted by the chunk that was taken from the source but not cached
 * (the JDK FileCacheImageInputStream has that bug).
 * NOT thread-safe (same contract as every {@link ImageInputStreamImpl}).
 */
public final class TempFileImageInputStream extends ImageInputStreamImpl {

    static final String CACHE_FILE_PREFIX = "imageio";
    static final String CACHE_FILE_SUFFIX = ".tmp";
    private static final int BUFFER_LENGTH = 256 * 1024;
    private static final Cleaner CLEANER = Cleaner.create();
    /** Releasers of every cache file not yet released, for the shutdown hook. */
    private static final Set<CacheFileReleaser> OPEN = ConcurrentHashMap.newKeySet();

    static {
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(TempFileImageInputStream::releaseAll,
                    "TempFileImageInputStream-cleanup"));
        } catch (IllegalStateException | SecurityException e) {
            // JVM already shutting down / hooks not permitted: close() and the Cleaner still apply
        }
    }

    /** Opens the cache file; package-private so tests can inject a failing cache. */
    interface CacheFileOpener {
        RandomAccessFile open(File file) throws IOException;
    }

    private final InputStream stream;
    private final File cacheFile;
    private final RandomAccessFile cache;
    private final Cleaner.Cleanable cleanable;
    private final byte[] buf = new byte[BUFFER_LENGTH];
    /** Number of source bytes copied to the cache file so far. */
    private long length = 0L;
    private boolean foundEOF = false;
    private boolean closeSource = false;
    private IOException fillFailure = null;

    public TempFileImageInputStream(final InputStream stream, final File cacheDir) throws IOException {
        this(stream, cacheDir, f -> new RandomAccessFile(f, "rw"));
    }

    TempFileImageInputStream(final InputStream stream, final File cacheDir, final CacheFileOpener opener)
            throws IOException {
        if (stream == null) {
            throw new IllegalArgumentException("stream == null");
        }
        if (cacheDir != null && !cacheDir.isDirectory()) {
            throw new IllegalArgumentException("Not a directory: " + cacheDir);
        }
        this.stream = stream;
        cacheFile = cacheDir == null
                ? Files.createTempFile(CACHE_FILE_PREFIX, CACHE_FILE_SUFFIX).toFile()
                : Files.createTempFile(cacheDir.toPath(), CACHE_FILE_PREFIX, CACHE_FILE_SUFFIX).toFile();
        final RandomAccessFile raf;
        try {
            raf = opener.open(cacheFile);
        } catch (IOException | RuntimeException e) {
            deleteOrWarn(cacheFile);
            throw e;
        }
        this.cache = raf;
        final CacheFileReleaser releaser = new CacheFileReleaser(raf, cacheFile);
        OPEN.add(releaser);
        this.cleanable = CLEANER.register(this, releaser);
    }

    /** The temporary file backing this stream. */
    public File getCacheFile() {
        return cacheFile;
    }

    /**
     * Ensure the cache holds bytes up to {@code pos} (exclusive), reading the source as needed.
     *
     * @return {@code pos}, or the source length if it ends before that
     */
    private long readUntil(final long pos) throws IOException {
        if (fillFailure != null) {
            throw new IOException("Image cache file " + cacheFile + " is incomplete after an earlier failure",
                    fillFailure);
        }
        if (pos <= length) {
            return pos;
        }
        if (foundEOF) {
            return length;
        }
        try {
            cache.seek(length);
            while (length < pos) {
                final int n = stream.read(buf, 0, BUFFER_LENGTH);
                if (n == -1) {
                    foundEOF = true;
                    return length;
                }
                cache.write(buf, 0, n);
                length += n;
            }
            return pos;
        } catch (IOException | RuntimeException e) {
            // bytes taken from the source may be missing from the cache: never serve from it again
            fillFailure = e instanceof IOException ? (IOException) e
                    : new IOException("Failed to fill image cache file " + cacheFile, e);
            throw fillFailure;
        }
    }

    @Override
    public int read() throws IOException {
        checkClosed();
        bitOffset = 0;
        final long next = streamPos + 1;
        if (readUntil(next) < next) {
            return -1;
        }
        cache.seek(streamPos++);
        return cache.read();
    }

    @Override
    public int read(final byte[] b, final int off, int len) throws IOException {
        checkClosed();
        if (b == null) {
            throw new NullPointerException("b == null");
        }
        if (off < 0 || len < 0 || off + len > b.length || off + len < 0) {
            throw new IndexOutOfBoundsException("off < 0 || len < 0 || off+len > b.length || off+len < 0");
        }
        bitOffset = 0;
        if (len == 0) {
            return 0;
        }
        final long pos = readUntil(streamPos + len);
        len = (int) Math.min(len, pos - streamPos);
        if (len <= 0) {
            return -1;
        }
        cache.seek(streamPos);
        cache.readFully(b, off, len);
        streamPos += len;
        return len;
    }

    @Override
    public boolean isCached() {
        return true;
    }

    @Override
    public boolean isCachedFile() {
        return true;
    }

    @Override
    public boolean isCachedMemory() {
        return false;
    }

    @Override
    public void close() throws IOException {
        try {
            super.close();
            cleanable.clean();
        } finally {
            if (closeSource) {
                stream.close();
            }
        }
    }

    /**
     * Also close the source stream on {@link #close()}. Off by default, as for the JDK cache streams; the image
     * readers' factory turns it on, as it owns the stream (a zip entry or file stream was left open until GC).
     */
    public TempFileImageInputStream closingSource() {
        closeSource = true;
        return this;
    }

    /** Release every cache file still open (the shutdown hook); package-private for tests. */
    static void releaseAll() {
        for (CacheFileReleaser r : OPEN.toArray(new CacheFileReleaser[0])) {
            r.run();
        }
    }

    /** Number of cache files not yet released (for tests). */
    static int openCacheFileCount() {
        return OPEN.size();
    }

    /**
     * Delete cache files ({@code imageio*.tmp}, which are also the JDK FileCacheImageInputStream's
     * names) in {@code dir} last modified more than {@code maxAgeMillis} before {@code nowMillis}:
     * leftovers of JVMs that were killed. A file another process still has open cannot be deleted on
     * Windows and stays readable through its open handle on POSIX systems, so live caches survive.
     *
     * @return the number of files deleted
     */
    static int deleteStaleCacheFiles(final File dir, final long maxAgeMillis, final long nowMillis) {
        final File[] files = dir == null ? null : dir.listFiles((d, name) ->
                name.startsWith(CACHE_FILE_PREFIX) && name.endsWith(CACHE_FILE_SUFFIX));
        if (files == null) {
            return 0;
        }
        int deleted = 0;
        for (File f : files) {
            if (f.isFile() && nowMillis - f.lastModified() > maxAgeMillis && f.delete()) {
                deleted++;
            }
        }
        if (deleted > 0) {
            SystemUtils.LOG.info("Deleted " + deleted + " stale image cache file(s) older than "
                    + TimeUnit.MILLISECONDS.toHours(maxAgeMillis) + " h in " + dir);
        }
        return deleted;
    }

    /** Delete {@code file}, logging a WARNING if it stays behind (e.g. a Windows AV/indexer lock). */
    static boolean deleteOrWarn(final File file) {
        if (!file.delete() && file.exists()) {
            SystemUtils.LOG.warning("Could not delete temporary image cache file " + file + " ("
                    + file.length() / (1024 * 1024) + " MB); a later stale-file sweep removes it");
            return false;
        }
        return true;
    }

    /** Closes the cache file and deletes it; holds no reference to the stream itself. Idempotent. */
    private static final class CacheFileReleaser implements Runnable {
        private final RandomAccessFile raf;
        private final File file;

        CacheFileReleaser(final RandomAccessFile raf, final File file) {
            this.raf = raf;
            this.file = file;
        }

        @Override
        public void run() {
            if (!OPEN.remove(this)) {
                return;   // already released: close(), the Cleaner and the shutdown hook may all get here
            }
            try {
                raf.close();
            } catch (IOException ignored) {
                // best effort: deleteOrWarn reports a file that stays behind
            }
            deleteOrWarn(file);
        }
    }
}
