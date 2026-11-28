package eu.esa.sar.sar.gpf.geometric;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.common.SubsetOp;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import java.awt.Rectangle;
import java.io.File;
import java.nio.ByteBuffer;
import java.security.MessageDigest;

import static org.junit.Assume.assumeTrue;

/**
 * Opt-in output fingerprint of Range-Doppler terrain correction on a 1500x1500 subset of the
 * Rosamond S1A GRD (S1A_IW_GRDH_1SDV_20250427T135223_..._3768), asserted against the digests
 * produced by the code before the per-pixel buffer reuse (master e1d446eae), so it fails on any
 * change of output. Run with {@code -Dmtbx.test.grdZip=<that SAFE zip>}; Copernicus 30 m DEM tiles
 * are downloaded on demand. A different input, DEM tile version or an intended output change needs
 * the table below regenerated from the printed lines.
 */
public class TestRangeDopplerOutputDigest {

    private static final String EXPECTED_PRODUCT = "S1A_IW_GRDH_1SDV_20250427T135223_20250427T135248_058943_074EF3_3768";
    /** "norm/band" -> first 8 bytes of the SHA-256 of the big-endian float32 band, from master. */
    private static final java.util.Map<String, String> EXPECTED = new java.util.HashMap<>();

    static {
        EXPECTED.put("false/Amplitude_VH", "0f60177a5d899924");
        EXPECTED.put("false/Amplitude_VV", "1da961a1bbfe266f");
        EXPECTED.put("true/Sigma0_VH", "b87e6a725445060e");
        EXPECTED.put("true/Sigma0_VV", "2d7826c47ac0f8c6");
        EXPECTED.put("true/elevation", "ddc67dec4380292e");
        EXPECTED.put("true/localIncidenceAngle", "4c9f47cf98e85ee7");
        EXPECTED.put("true/projectedLocalIncidenceAngle", "6cffca787e433c35");
    }

    @Test
    @STTM("SNAP-4396")
    public void printOutputDigests() throws Exception {
        final String path = System.getProperty("mtbx.test.grdZip");
        assumeTrue("set -Dmtbx.test.grdZip to run", path != null && new File(path).isFile());
        assumeTrue("expected digests are for " + EXPECTED_PRODUCT, new File(path).getName().startsWith(EXPECTED_PRODUCT));
        final java.util.Map<String, String> actual = new java.util.HashMap<>();
        digest(path, false, actual);
        digest(path, true, actual);
        org.junit.Assert.assertEquals(EXPECTED, actual);
    }

    private static void digest(String path, boolean radiometricNormalization, java.util.Map<String, String> out)
            throws Exception {
        try (Product source = TestUtils.readSourceProduct(new File(path))) {
            final SubsetOp subset = new SubsetOp();
            subset.setSourceProduct(source);
            subset.setRegion(new Rectangle(12000, 7000, 1500, 1500));
            subset.setCopyMetadata(true);
            final Product sub = subset.getTargetProduct();

            final RangeDopplerGeocodingOp op = new RangeDopplerGeocodingOp();
            op.setSourceProduct(sub);
            op.setParameter("demName", "Copernicus 30m Global DEM");
            if (radiometricNormalization) {
                op.setApplyRadiometricCalibration(true);
                op.setParameter("saveLocalIncidenceAngle", true);
                op.setParameter("saveProjectedLocalIncidenceAngle", true);
                op.setParameter("saveDEM", true);
            }
            final Product target = op.getTargetProduct();
            final int w = target.getSceneRasterWidth(), h = target.getSceneRasterHeight();
            final long t0 = System.nanoTime();
            for (Band band : target.getBands()) {
                final float[] data = new float[w * h];
                band.readPixels(0, 0, w, h, data, ProgressMonitor.NULL);
                final ByteBuffer bb = ByteBuffer.allocate(data.length * 4);
                bb.asFloatBuffer().put(data);
                final byte[] sha = MessageDigest.getInstance("SHA-256").digest(bb.array());
                final StringBuilder hex = new StringBuilder();
                for (int i = 0; i < 8; i++) {
                    hex.append(String.format("%02x", sha[i]));
                }
                int valid = 0;
                for (float v : data) {
                    if (v != 0 && !Float.isNaN(v)) {
                        valid++;
                    }
                }
                System.out.printf("RD-DIGEST norm=%s %s %dx%d valid=%d sha256=%s%n", radiometricNormalization,
                        band.getName(), w, h, valid, hex);
                out.put(radiometricNormalization + "/" + band.getName(), hex.toString());
            }
            System.out.printf("RD-DIGEST norm=%s computed in %.1f s%n", radiometricNormalization, (System.nanoTime() - t0) / 1e9);
        }
    }
}
