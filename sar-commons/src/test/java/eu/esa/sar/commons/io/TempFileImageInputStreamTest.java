package eu.esa.sar.commons.io;

import com.bc.ceres.annotation.STTM;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.stream.FileCacheImageInputStream;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Random;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class TempFileImageInputStreamTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static byte[] data(int n) {
        final byte[] b = new byte[n];
        new Random(11).nextBytes(b);
        return b;
    }

    /** Random seeks / reads of every kind give the same results as the JDK FileCacheImageInputStream. */
    @Test
    @STTM("SNAP-4396")
    public void matchesFileCacheImageInputStream() throws IOException {
        final byte[] src = data(1_300_000);   // several cache chunks, not a multiple of the chunk size
        final File dir = tmp.newFolder();
        try (ImageInputStream ref = new FileCacheImageInputStream(new ByteArrayInputStream(src), dir);
             ImageInputStream s = new TempFileImageInputStream(new ByteArrayInputStream(src), dir)) {
            final Random rnd = new Random(5);
            for (int i = 0; i < 3000; i++) {
                final int op = rnd.nextInt(6);
                if (op == 0) {
                    final long pos = rnd.nextInt(src.length + 10);
                    ref.seek(pos);
                    s.seek(pos);
                } else if (op == 1) {
                    assertEquals(ref.read(), s.read());
                } else if (op == 2) {
                    final int len = rnd.nextInt(70_000);
                    final byte[] a = new byte[len + 3], b = new byte[len + 3];
                    assertEquals(ref.read(a, 3, len), s.read(b, 3, len));
                    assertArrayEquals(a, b);
                } else if (op == 3) {
                    final ByteOrder bo = rnd.nextBoolean() ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN;
                    ref.setByteOrder(bo);
                    s.setByteOrder(bo);
                    if (ref.getStreamPosition() + 8 <= src.length) {
                        assertEquals(ref.readLong(), s.readLong());
                    }
                } else if (op == 4) {
                    if (ref.getStreamPosition() + 4 <= src.length) {
                        assertEquals(ref.readInt(), s.readInt());
                    }
                } else if (ref.getStreamPosition() < src.length) {
                    assertEquals(ref.readBit(), s.readBit());
                }
                assertEquals(ref.getStreamPosition(), s.getStreamPosition());
            }
        }
    }

    @Test
    @STTM("SNAP-4396")
    public void readsTailFirstThenHead() throws IOException {
        final byte[] src = data(700_001);
        try (ImageInputStream s = new TempFileImageInputStream(new ByteArrayInputStream(src), tmp.newFolder())) {
            s.seek(src.length - 5);
            final byte[] tail = new byte[10];
            assertEquals(5, s.read(tail, 0, 10));
            assertArrayEquals(Arrays.copyOfRange(src, src.length - 5, src.length), Arrays.copyOf(tail, 5));
            assertEquals(-1, s.read());
            assertEquals(-1, s.read(tail, 0, 1));
            s.seek(0);
            final byte[] all = new byte[src.length];
            s.readFully(all);
            assertArrayEquals(src, all);
            assertEquals(0, s.read(all, 0, 0));
        }
    }

    @Test
    @STTM("SNAP-4396")
    public void closeDeletesCacheFileButNotSource() throws IOException {
        final File dir = tmp.newFolder();
        final boolean[] sourceClosed = {false};
        final ByteArrayInputStream src = new ByteArrayInputStream(data(1000)) {
            @Override
            public void close() {
                sourceClosed[0] = true;
            }
        };
        final ImageInputStream s = new TempFileImageInputStream(src, dir);
        s.read();
        assertEquals(1, dir.listFiles().length);
        assertTrue(s.isCached());
        assertTrue(s.isCachedFile());
        assertFalse(s.isCachedMemory());
        s.close();
        assertEquals(0, dir.listFiles().length);
        assertFalse(sourceClosed[0]);
        try {
            s.read();
            fail("read after close");
        } catch (IOException expected) {
            // closed
        }
    }

    @Test(expected = IllegalArgumentException.class)
    @STTM("SNAP-4396")
    public void rejectsMissingCacheDir() throws IOException {
        new TempFileImageInputStream(new ByteArrayInputStream(new byte[1]), new File(tmp.getRoot(), "missing"));
    }

    /** RandomAccessFile whose writes fail after the first {@code okWrites}: a disk filling up. */
    private static final class FailingWriteFile extends RandomAccessFile {
        private int writes;
        private final int okWrites;

        FailingWriteFile(File f, int okWrites) throws FileNotFoundException {
            super(f, "rw");
            this.okWrites = okWrites;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (++writes > okWrites) {
                throw new IOException("No space left on device");
            }
            super.write(b, off, len);
        }
    }

    private static void assertReadFails(ImageInputStream s) {
        try {
            s.seek(0);
            s.read();
            fail("read after a failed cache fill must throw");
        } catch (IOException expected) {
            // poisoned
        }
        try {
            s.read(new byte[10], 0, 10);
            fail("read after a failed cache fill must throw");
        } catch (IOException expected) {
            // poisoned
        }
    }

    private static int readAt(ImageInputStream s, long pos) throws IOException {
        s.seek(pos);
        return s.read();
    }

    @Test
    @STTM("SNAP-4396")
    public void cacheWriteFailurePoisonsStream() throws IOException {
        final byte[] src = data(1_300_000);
        final File dir = tmp.newFolder();
        try (ImageInputStream s = new TempFileImageInputStream(new ByteArrayInputStream(src), dir,
                f -> new FailingWriteFile(f, 1))) {
            assertEquals(src[10] & 0xFF, readAt(s, 10));      // first 256 KiB chunk cached
            try {
                readAt(s, 600_000);                           // second chunk: write fails
                fail("expected IOException");
            } catch (IOException expected) {
                assertEquals("No space left on device", expected.getMessage());
            }
            // without the poison flag the next fill would cache source bytes 512K.. at offset 256K
            assertReadFails(s);
            try {
                readAt(s, 700_000);
                fail("expected IOException");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("incomplete"));
            }
        }
        assertEquals(0, dir.listFiles().length);
    }

    @Test
    @STTM("SNAP-4396")
    public void sourceFailurePoisonsStream() throws IOException {
        final byte[] src = data(1_000_000);
        final InputStream failing = new ByteArrayInputStream(src) {
            @Override
            public synchronized int read(byte[] b, int off, int len) {
                if (pos > 300_000) {
                    throw new IllegalStateException("zip entry corrupt");
                }
                return super.read(b, off, len);
            }
        };
        try (ImageInputStream s = new TempFileImageInputStream(failing, tmp.newFolder())) {
            assertEquals(src[5] & 0xFF, readAt(s, 5));
            try {
                readAt(s, 900_000);
                fail("expected IOException");
            } catch (IOException expected) {
                assertTrue(expected.getCause() instanceof IllegalStateException);
            }
            assertReadFails(s);
        }
    }

    @Test
    @STTM("SNAP-4396")
    public void openerFailureDeletesCacheFile() throws IOException {
        final File dir = tmp.newFolder();
        try {
            new TempFileImageInputStream(new ByteArrayInputStream(new byte[1]), dir, f -> {
                throw new IOException("cannot open");
            });
            fail("expected IOException");
        } catch (IOException expected) {
            assertEquals("cannot open", expected.getMessage());
        }
        assertEquals(0, dir.listFiles().length);
    }

    @Test
    @STTM("SNAP-4396")
    public void markResetAndFlushMatchFileCacheImageInputStream() throws IOException {
        final byte[] src = data(600_000);
        final File dir = tmp.newFolder();
        try (ImageInputStream ref = new FileCacheImageInputStream(new ByteArrayInputStream(src), dir);
             ImageInputStream s = new TempFileImageInputStream(new ByteArrayInputStream(src), dir)) {
            for (ImageInputStream x : new ImageInputStream[]{ref, s}) {
                x.seek(1000);
                x.mark();
                x.seek(400_000);
                x.mark();
                x.skipBytes(70_000);
            }
            ref.reset();
            s.reset();
            assertEquals(400_000, s.getStreamPosition());
            assertEquals(ref.getStreamPosition(), s.getStreamPosition());
            assertEquals(ref.read(), s.read());
            ref.reset();
            s.reset();
            assertEquals(1000, s.getStreamPosition());
            assertEquals(ref.getStreamPosition(), s.getStreamPosition());

            ref.seek(6000);
            s.seek(6000);
            ref.flushBefore(5000);
            s.flushBefore(5000);
            assertEquals(5000, s.getFlushedPosition());
            assertEquals(ref.getFlushedPosition(), s.getFlushedPosition());
            try {
                s.seek(4999);
                fail("seek before the flushed position");
            } catch (IndexOutOfBoundsException expected) {
                // as ImageInputStreamImpl
            }
            s.seek(5000);
            ref.seek(5000);
            assertEquals(ref.readInt(), s.readInt());
            ref.flush();
            s.flush();
            assertEquals(ref.getFlushedPosition(), s.getFlushedPosition());
        }
    }

    @Test
    @STTM("SNAP-4396")
    public void shutdownReleaseDeletesOpenCacheFiles() throws IOException {
        final TempFileImageInputStream s = new TempFileImageInputStream(new ByteArrayInputStream(data(1000)), tmp.newFolder());
        final File f = s.getCacheFile();
        s.read();
        assertTrue(f.exists());
        assertTrue(TempFileImageInputStream.openCacheFileCount() >= 1);
        TempFileImageInputStream.releaseAll();   // what the shutdown hook runs
        assertFalse(f.exists());
        s.close();                                 // no error, no double release
    }

    @Test
    @STTM("SNAP-4396")
    public void closeUnregistersFromShutdownRelease() throws IOException {
        final int before = TempFileImageInputStream.openCacheFileCount();
        final ImageInputStream s = new TempFileImageInputStream(new ByteArrayInputStream(data(10)), tmp.newFolder());
        assertEquals(before + 1, TempFileImageInputStream.openCacheFileCount());
        s.close();
        assertEquals(before, TempFileImageInputStream.openCacheFileCount());
    }

    private File openAndAbandon(File dir) throws IOException {
        final TempFileImageInputStream s = new TempFileImageInputStream(new ByteArrayInputStream(data(5000)), dir);
        s.read();
        return s.getCacheFile();
    }

    @Test
    @STTM("SNAP-4396")
    public void unclosedUnreachableStreamIsCleanedAfterGc() throws Exception {
        final File f = openAndAbandon(tmp.newFolder());
        assertTrue(f.exists());
        final long deadline = System.currentTimeMillis() + 15_000;
        while (f.exists() && System.currentTimeMillis() < deadline) {
            System.gc();
            Thread.sleep(50);
        }
        assertFalse("Cleaner should delete the cache file of an unreachable stream", f.exists());
    }

    @Test
    @STTM("SNAP-4396")
    public void staleCacheFileSweep() throws IOException {
        final File dir = tmp.newFolder();
        final long now = System.currentTimeMillis(), day = 24L * 3600 * 1000;
        final File old = touch(new File(dir, "imageio111.tmp"), now - 2 * day);
        final File fresh = touch(new File(dir, "imageio222.tmp"), now - day / 2);
        final File otherName = touch(new File(dir, "keep111.tmp"), now - 2 * day);
        final File oldDir = new File(dir, "imageio333.tmp");
        assertTrue(oldDir.mkdir());
        assertTrue(oldDir.setLastModified(now - 2 * day));
        assertEquals(1, TempFileImageInputStream.deleteStaleCacheFiles(dir, day, now));
        assertFalse(old.exists());
        assertTrue(fresh.exists());
        assertTrue(otherName.exists());
        assertTrue(oldDir.exists());
        assertEquals(0, TempFileImageInputStream.deleteStaleCacheFiles(new File(dir, "missing"), day, now));
    }

    private static File touch(File f, long lastModified) throws IOException {
        Files.write(f.toPath(), new byte[3]);
        assertTrue(f.setLastModified(lastModified));
        return f;
    }

    @Test
    @STTM("SNAP-4396")
    public void deleteOrWarnReportsLockedFile() throws IOException {
        assumeTrue("open files block deletion only on Windows",
                System.getProperty("os.name").toLowerCase().contains("win"));
        final File f = tmp.newFile("imageio999.tmp");
        try (FileInputStream lock = new FileInputStream(f)) {
            assertFalse(TempFileImageInputStream.deleteOrWarn(f));
            assertTrue(f.exists());
        }
        assertTrue(TempFileImageInputStream.deleteOrWarn(f));
        assertFalse(f.exists());
    }
}
