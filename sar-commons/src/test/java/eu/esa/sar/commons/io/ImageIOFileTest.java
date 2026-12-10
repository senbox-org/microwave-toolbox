package eu.esa.sar.commons.io;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.ProductData;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.Assume.assumeTrue;

public class ImageIOFileTest {

  private static final long MB = 1024L * 1024L;
  private static final long GB = 1024L * MB;
  /** S1 IW GRDH band (855 MB uint16 GeoTIFF) as in the grd_tc efficiency run. */
  private static final Dimension S1_GRD_BAND = new Dimension(25571, 16717);
  /** S1 IW SLC burst-stack band (~1.13 GB complex int16). */
  private static final Dimension S1_IW_SLC_BAND = new Dimension(21000, 13500);

  @Rule
  public TemporaryFolder tmp = new TemporaryFolder();

  private ImageInputStream create(InputStream in, Dimension dims, boolean prefer, long maxMem, long availMem)
      throws IOException {
    final File dir = tmp.newFolder();
    return ImageIOFile.createImageInputStream(in, dims, "band.tiff", prefer, maxMem, availMem, () -> dir);
  }

  @Test
  public void createImageInputStreamForLargeDimension() throws IOException {
    try (ImageInputStream s = create(new ByteArrayInputStream(new byte[0]), new Dimension(60000, 60000), false,
        4 * GB, 3 * GB)) {
      Assert.assertTrue("For large files we expect a file-cached stream", s.isCachedFile());
    }
  }

  @Test
  @STTM("SNAP-4396")
  public void s1GrdBandIsFileCachedAtTheEfficiencyHeap() {
    // -Xmx3072 with plenty of heap available: the old rule (size > 15000 or free < 100 MB) kept this
    // band in a MemoryCacheImageInputStream, i.e. 104,397 byte[8192] = 817 MB of live heap per band
    Assert.assertTrue(ImageIOFile.useFileCache(S1_GRD_BAND, 3 * GB, 2 * GB));
    Assert.assertTrue(ImageIOFile.useFileCache(S1_GRD_BAND, 12 * GB, 10 * GB));
  }

  @Test
  @STTM("SNAP-4396")
  public void largeBandsAreFileCachedOnLargeHeapsToo() {
    // fixed cap: a 64 GB batch worker must not keep GRD / IW SLC bands in heap for the product's lifetime
    Assert.assertTrue(ImageIOFile.useFileCache(S1_GRD_BAND, 64 * GB, 60 * GB));
    Assert.assertTrue(ImageIOFile.useFileCache(S1_IW_SLC_BAND, 64 * GB, 60 * GB));
    final long capPixels = ImageIOFile.MAX_MEMORY_CACHE_BYTES / 4;
    Assert.assertFalse(ImageIOFile.useFileCache(new Dimension((int) capPixels, 1), 64 * GB, 60 * GB));
    Assert.assertTrue(ImageIOFile.useFileCache(new Dimension((int) capPixels + 1, 1), 64 * GB, 60 * GB));
  }

  @Test
  @STTM("SNAP-4396")
  public void smallBandsStayInMemory() {
    Assert.assertFalse(ImageIOFile.useFileCache(new Dimension(4000, 4000), 3 * GB, 2 * GB));
    Assert.assertFalse(ImageIOFile.useFileCache(null, 3 * GB, 2 * GB));
  }

  @Test
  @STTM("SNAP-4396")
  public void lowAvailableHeapForcesFileCache() {
    Assert.assertTrue(ImageIOFile.useFileCache(new Dimension(100, 100), 3 * GB, 50 * MB));
  }

  @Test
  @STTM("SNAP-4396")
  public void thresholdIsHeapFractionOnSmallHeaps() {
    final long maxHeap = 1600 * MB;   // 1/16 = 100 MB, below the fixed cap
    final long limitPixels = maxHeap / ImageIOFile.MEMORY_CACHE_HEAP_FRACTION / 4;   // 4 bytes per pixel assumed
    Assert.assertFalse(ImageIOFile.useFileCache(new Dimension((int) limitPixels, 1), maxHeap, maxHeap));
    Assert.assertTrue(ImageIOFile.useFileCache(new Dimension((int) limitPixels + 1, 1), maxHeap, maxHeap));
  }

  @Test
  @STTM("SNAP-4396")
  public void diskSpaceCheck() {
    Assert.assertTrue(ImageIOFile.enoughDiskSpace(2 * GB, GB));
    Assert.assertFalse(ImageIOFile.enoughDiskSpace(GB + 100 * MB, GB));   // margin not met
    Assert.assertFalse(ImageIOFile.enoughDiskSpace(0, 0));                 // getUsableSpace() failure
  }

  @Test
  @STTM("SNAP-4396")
  public void insufficientDiskFallsBackToMemory() throws IOException {
    final File dir = tmp.newFolder();
    final long usable = dir.getUsableSpace();
    assumeTrue(usable > 0 && usable < Long.MAX_VALUE / 8);
    // a band "larger" than the disk: dimensions chosen so the estimate exceeds the usable space
    final Dimension huge = new Dimension(Integer.MAX_VALUE, (int) Math.min(Integer.MAX_VALUE, usable / Integer.MAX_VALUE + 2));
    try (ImageInputStream s = ImageIOFile.createImageInputStream(new ByteArrayInputStream(new byte[4]), huge,
        "huge.tiff", true, 4 * GB, 3 * GB, () -> dir)) {
      Assert.assertTrue(s instanceof MemoryCacheImageInputStream);
    }
    Assert.assertEquals(0, dir.listFiles().length);
  }

  @Test
  @STTM("SNAP-4396")
  public void cacheDirFailureFallsBackToMemory() throws IOException {
    try (ImageInputStream s = ImageIOFile.createImageInputStream(new ByteArrayInputStream(new byte[]{1, 2, 3}),
        S1_GRD_BAND, "band.tiff", false, 3 * GB, 2 * GB, () -> {
          throw new IOException("no cache dir");
        })) {
      Assert.assertTrue(s instanceof MemoryCacheImageInputStream);
      Assert.assertEquals(3, s.read() + s.read());
    }
  }

  @Test
  @STTM("SNAP-4396")
  public void cacheDirThatIsARegularFileFallsBackToMemory() throws IOException {
    // provider returning a file (not a directory): TempFileImageInputStream throws IllegalArgumentException
    final File notADir = tmp.newFile("temp");
    try (ImageInputStream s = ImageIOFile.createImageInputStream(new ByteArrayInputStream(new byte[]{7}),
        S1_GRD_BAND, "band.tiff", false, 3 * GB, 2 * GB, () -> notADir)) {
      Assert.assertTrue(s instanceof MemoryCacheImageInputStream);
      Assert.assertEquals(7, s.read());
    }
  }

  @Test
  @STTM("SNAP-4396")
  public void createCacheDirRejectsRegularFile() throws IOException {
    final File notADir = tmp.newFile("cache");
    try {
      ImageIOFile.createCacheDir(notADir);
      Assert.fail("expected IOException");
    } catch (IOException expected) {
      Assert.assertTrue(expected.getMessage().contains("a file of that name exists"));
    }
  }

  @Test
  @STTM("SNAP-4396")
  public void createCacheDirCreatesDirectoryAndSweepsStaleFilesOnce() throws IOException {
    final File dir = new File(tmp.getRoot(), "cache/temp");
    Assert.assertEquals(dir, ImageIOFile.createCacheDir(dir));
    Assert.assertTrue(dir.isDirectory());

    final File other = new File(tmp.getRoot(), "cache2");
    Assert.assertTrue(other.mkdirs());
    final File stale = new File(other, "imageio123.tmp");
    Files.write(stale.toPath(), new byte[10]);
    Assert.assertTrue(stale.setLastModified(System.currentTimeMillis() - 2 * ImageIOFile.STALE_CACHE_FILE_AGE_MS));
    ImageIOFile.createCacheDir(other);
    Assert.assertFalse(stale.exists());
  }

  /**
   * A uint16 TIFF in a DEFLATED zip entry (the S1 GRD SAFE layout that StoredZipImageInputStream
   * cannot serve), file-cached because of its size relative to the heap, reads the same samples
   * as through the in-memory stream.
   */
  @Test
  @STTM("SNAP-4396")
  public void fileCachedZipEntryReadsSameSamplesAsMemoryCache() throws Exception {
    final int w = 1500, h = 700;   // estimate 4.2 MB > 32 MB heap / 16
    final File zip = writeDeflatedTiffZip(w, h);

    final int[][] tiles = {{0, 0, 256, 256}, {w - 300, h - 200, 300, 200}, {700, 300, 512, 128}, {0, h - 1, w, 1}};
    try (ZipFile zf = new ZipFile(zip)) {
      final ZipEntry entry = zf.getEntry("measurement/band.tiff");
      try (InputStream in1 = zf.getInputStream(entry); InputStream in2 = zf.getInputStream(entry)) {
        final ImageInputStream fileStream = create(in1, new Dimension(w, h), false, 32 * MB, 4 * GB);
        Assert.assertTrue(fileStream instanceof TempFileImageInputStream);
        final ImageIOFile fileImg = newImageIOFile(fileStream);
        final ImageIOFile memImg = newImageIOFile(new MemoryCacheImageInputStream(in2));
        try {
          for (int[] t : tiles) {
            final int[] a = readTile(fileImg, t);
            final int[] b = readTile(memImg, t);
            Assert.assertArrayEquals(b, a);
            for (int i = 0; i < a.length; i++) {
              final int x = t[0] + i % t[2], y = t[1] + i / t[2];
              Assert.assertEquals(expectedSample(x, y), a[i]);
            }
          }
        } finally {
          fileImg.close();
          memImg.close();
        }
        Assert.assertFalse(((TempFileImageInputStream) fileStream).getCacheFile().exists());
      }
    }
  }

  /**
   * Opt-in retained-heap benchmark on a real S1 GRD SAFE zip (DEFLATED measurement entries), e.g.
   * {@code -Dmtbx.test.grdZip=E:\TestData\s1tbx\SAR\S1\corner_reflectors\JPL\Rosamond\S1A_IW_GRDH_1SDV_20250427T135223_20250427T135248_058943_074EF3_3768.SAFE.zip}.
   * Reads one band in 512x512 tiles spread over the scene through the old in-memory stream and
   * through createImageInputStream at -Xmx3072, and reports the heap each keeps reachable.
   */
  @Test
  @STTM("SNAP-4396")
  public void grdBandRetainedHeapBenchmark() throws Exception {
    final String path = System.getProperty("mtbx.test.grdZip");
    assumeTrue("set -Dmtbx.test.grdZip to run", path != null && new File(path).isFile());
    try (ZipFile zf = new ZipFile(path)) {
      ZipEntry entry = null;
      for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
        final ZipEntry e = en.nextElement();
        if (e.getName().contains("/measurement/") && e.getName().endsWith(".tiff")) {
          entry = e;
          break;
        }
      }
      Assert.assertNotNull(entry);
      final long oldBytes = retainedAfterTiledRead(zf, entry, false);
      final long newBytes = retainedAfterTiledRead(zf, entry, true);
      System.out.printf("GRD band %s (%d MB, zip method %d): retained heap old MemoryCache %d MB, new %d MB%n",
          entry.getName(), entry.getSize() / MB, entry.getMethod(), oldBytes / MB, newBytes / MB);
      Assert.assertTrue("file-cached stream should keep < 64 MB reachable, kept " + newBytes / MB + " MB",
          newBytes < 64 * MB);
    }
  }

  private long retainedAfterTiledRead(ZipFile zf, ZipEntry entry, boolean useNewPath) throws Exception {
    final long before = usedHeapAfterGc();
    final long t0 = System.nanoTime();
    try (InputStream in = zf.getInputStream(entry)) {
      final ImageInputStream stream = useNewPath
          ? create(in, S1_GRD_BAND, false, 3072 * MB, 2 * GB)
          : new MemoryCacheImageInputStream(in);
      final ImageIOFile img = newImageIOFile(stream);
      try {
        final int w = img.getSceneWidth(), h = img.getSceneHeight();
        int tiles = 0;
        for (int y = 0; y + 512 <= h; y += 4096) {
          for (int x = 0; x + 512 <= w; x += 4096) {
            readTile(img, new int[]{x, y, 512, 512});
            tiles++;
          }
        }
        final long retained = usedHeapAfterGc() - before;
        System.out.printf("  %s: %s, %d tiles of %dx%d, read %.1f s, retained %d MB%n", useNewPath ? "new" : "old",
            stream.getClass().getSimpleName(), tiles, w, h, (System.nanoTime() - t0) / 1e9, retained / MB);
        return retained;
      } finally {
        img.close();
      }
    }
  }

  private static long usedHeapAfterGc() throws InterruptedException {
    final Runtime rt = Runtime.getRuntime();
    for (int i = 0; i < 4; i++) {
      System.gc();
      Thread.sleep(50);
    }
    return rt.totalMemory() - rt.freeMemory();
  }

  private static ImageIOFile newImageIOFile(ImageInputStream stream) throws IOException {
    final Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
    Assert.assertTrue(readers.hasNext());
    return new ImageIOFile("band.tiff", stream, readers.next(), 1, 1, ProductData.TYPE_INT32, null);
  }

  private static int[] readTile(ImageIOFile img, int[] t) throws IOException {
    final ProductData dest = ProductData.createInstance(ProductData.TYPE_INT32, t[2] * t[3]);
    // SNAP contract at step 1 without subset: source offset = destination offset
    img.readImageIORasterBand(t[0], t[1], 1, 1, dest, t[0], t[1], t[2], t[3], 0, 0);
    return (int[]) dest.getElems();
  }

  private static int expectedSample(int x, int y) {
    return (x * 31 + y * 17) & 0xFFFF;
  }

  private File writeDeflatedTiffZip(int w, int h) throws IOException {
    final BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_USHORT_GRAY);
    final WritableRaster r = img.getRaster();
    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        r.setSample(x, y, 0, expectedSample(x, y));
      }
    }
    final File tif = tmp.newFile("band.tiff");
    final ImageWriter writer = ImageIO.getImageWritersByFormatName("tiff").next();
    try (ImageOutputStream out = ImageIO.createImageOutputStream(tif)) {
      writer.setOutput(out);
      writer.write(img);
    } finally {
      writer.dispose();
    }
    final File zip = tmp.newFile("product.zip");
    try (OutputStream os = Files.newOutputStream(zip.toPath()); ZipOutputStream zos = new ZipOutputStream(os)) {
      final ZipEntry e = new ZipEntry("measurement/band.tiff");
      e.setMethod(ZipEntry.DEFLATED);
      zos.putNextEntry(e);
      Files.copy(tif.toPath(), zos);
      zos.closeEntry();
    }
    return zip;
  }
}
