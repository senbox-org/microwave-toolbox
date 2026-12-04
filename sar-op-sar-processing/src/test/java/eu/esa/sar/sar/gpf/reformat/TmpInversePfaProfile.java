package eu.esa.sar.sar.gpf.reformat;

import com.bc.ceres.core.ProgressMonitor;
import com.bc.ceres.test.LongTestRunner;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.GPF;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assume.assumeTrue;

/** TEMPORARY: times Inverse-PFA on a central output window, for profiling. Delete when done. */
@RunWith(LongTestRunner.class)
public class TmpInversePfaProfile {

    @Test
    public void profile() throws Exception {
        final String dir = System.getProperty("umbra.products.dir");
        assumeTrue(dir != null);
        final File f = new File(dir, System.getProperty("umbra.tf.sicd", "Greenbushes Mine, Australia/e83f2a27-9a46-4080-94ae-220cb6409920/"
                + "2025-01-09-02-49-58_UMBRA-09/2025-01-09-02-49-58_UMBRA-09_SICD.nitf"));
        assumeTrue(f.exists());
        final int size = Integer.getInteger("profile.size", 4096);
        javax.media.jai.JAI.getDefaultInstance().getTileScheduler().setParallelism(
                Integer.getInteger("profile.threads", Runtime.getRuntime().availableProcessors()));
        final Product sicd = ProductIO.readProduct(f);
        final com.sun.management.OperatingSystemMXBean os =
                (com.sun.management.OperatingSystemMXBean) java.lang.management.ManagementFactory.getOperatingSystemMXBean();
        final long c0 = os.getProcessCpuTime();
        final long t0 = System.nanoTime();
        final Product zd = GPF.createProduct("Inverse-PFA", new HashMap<>(), sicd);
        final long t1 = System.nanoTime();
        final int w = Math.min(size, zd.getSceneRasterWidth()), h = Math.min(size, zd.getSceneRasterHeight());
        final Map<String, Object> sp = new HashMap<>();
        sp.put("region", new java.awt.Rectangle((zd.getSceneRasterWidth() - w) / 2, (zd.getSceneRasterHeight() - h) / 2, w, h));
        sp.put("sourceBands", new String[]{zd.getBandAt(0).getName(), zd.getBandAt(1).getName()});
        final Product sub = GPF.createProduct("Subset", sp, zd);
        final File out = new File(System.getProperty("profile.out", System.getProperty("java.io.tmpdir")), "ipfa_profile.dim");
        GPF.writeProduct(sub, out, "BEAM-DIMAP", false, ProgressMonitor.NULL);
        final long t2 = System.nanoTime();
        final long c2 = os.getProcessCpuTime();
        System.out.printf("IPFAPROF CPU %.1f s (%.0f ns/px CPU), average %.1f busy threads%n", (c2 - c0) / 1e9,
                (c2 - c0) / (double) w / h, (c2 - c0) / (double) (t2 - t0));
        System.out.printf("IPFAPROF source %dx%d output %dx%d; initialize %.1f s; %dx%d window %.1f s (%.0f ns/px); threads %d%n",
                sicd.getSceneRasterWidth(), sicd.getSceneRasterHeight(), zd.getSceneRasterWidth(), zd.getSceneRasterHeight(),
                (t1 - t0) / 1e9, w, h, (t2 - t1) / 1e9, (t2 - t1) / (double) w / h, javax.media.jai.JAI.getDefaultInstance().getTileScheduler().getParallelism());
        sicd.dispose();
    }
}
