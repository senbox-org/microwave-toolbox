package eu.esa.sar.io.sentinel1;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Dimension;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Image stream handling of {@link Sentinel1Level1Directory#addImageFile}. */
public class TestSentinel1Level1DirectoryImageStreams {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** Exposes the protected band image map. */
    private static final class Dir extends Sentinel1Level1Directory {
        Dir(File inputFile) {
            super(inputFile);
        }

        int imageCount() {
            return bandImageFileMap.size();
        }
    }

    @Test
    @STTM("SNAP-4396")
    public void unreadableMeasurementReleasesItsStream() throws IOException {
        final File safe = tmp.newFolder("S1A_IW_GRDH_TEST.SAFE");
        final File manifest = new File(safe, "manifest.safe");
        Files.write(manifest.toPath(), "<xml/>".getBytes());
        final File measurement = new File(safe, "measurement");
        assertTrue(measurement.mkdir());
        final File tiff = new File(measurement, "s1a-iw-grd-vv-test-001.tiff");
        Files.write(tiff.toPath(), "this is not a TIFF file at all".getBytes());

        final Dir dir = new Dir(manifest);
        try {
            dir.addImageFile("measurement/s1a-iw-grd-vv-test-001.tiff", new MetadataElement("root"));
            fail("an unreadable measurement TIFF must raise, not silently drop its band (X3)");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("s1a-iw-grd-vv-test-001.tiff"));
        }
        assertEquals("a band that cannot be opened is not added", 0, dir.imageCount());
        // the FileImageInputStream opened on the file must have been closed: on Windows an open
        // handle makes the delete fail
        Files.delete(tiff.toPath());
        dir.close();
    }

    @Test
    @STTM("SNAP-4396")
    public void slcOnSmallHeapIsFileCached() throws IOException {
        assumeTrue(Runtime.getRuntime().maxMemory() < 8192L * 1024 * 1024);
        try (ImageInputStream s = Sentinel1Level1Directory.createImageInputStream(
                new ByteArrayInputStream(new byte[]{1, 2}), new Dimension(100, 100), true, "slc.tiff")) {
            assertTrue("SLC below 8 GB heap must use the temporary-file cache", s.isCachedFile());
            assertEquals(1, s.read());
        }
    }

    @Test
    @STTM("SNAP-4396")
    public void smallGrdBandStaysInMemory() throws IOException {
        try (ImageInputStream s = Sentinel1Level1Directory.createImageInputStream(
                new ByteArrayInputStream(new byte[]{3}), new Dimension(100, 100), false)) {
            assertTrue(s instanceof MemoryCacheImageInputStream);
            assertEquals(3, s.read());
        }
    }
}
