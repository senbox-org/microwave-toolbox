package eu.esa.sar.sar.gpf.reformat;

import com.bc.ceres.test.LongTestRunner;
import eu.esa.sar.commons.sicd.SicdMetadata;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.dem.dataio.DEMFactory;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.awt.Rectangle;
import java.awt.image.Raster;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.function.DoubleBinaryOperator;

import static org.junit.Assume.assumeTrue;

/** TEMPORARY diagnostic for the TF over-correction (SNAP-4345). Delete when done. */
@RunWith(LongTestRunner.class)
public class TmpTfDiagnostic {

    static final int N = 400;
    static final double SP = 5.0;
    static final int SMOOTH = 3; // half-width of the box filter (cells)
    static final int MAXS = 20;

    @Test
    public void diagnose() throws Exception {
        final String dir = System.getProperty("umbra.products.dir");
        assumeTrue(dir != null);
        final String rel = System.getProperty("umbra.tf.sicd", "Greenbushes Mine, Australia/e83f2a27-9a46-4080-94ae-220cb6409920/"
                + "2025-01-09-02-49-58_UMBRA-09/2025-01-09-02-49-58_UMBRA-09_SICD.nitf");
        final File f = new File(dir, rel);
        assumeTrue(f.exists());
        final Product sicd = ProductIO.readProduct(f);
        final ElevationModel dem = DEMFactory.createElevationModel(TestUmbraPipelineValidation.DEM, "BILINEAR_INTERPOLATION");
        final SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(sicd).getElement("SICD"));
        final double[] llh = s.scpLlh();
        final double lat0 = llh[0], lon0 = llh[1];
        final DoubleBinaryOperator terrain = TestUmbraPipelineValidation.demHeight(dem);
        gLat0 = lat0;
        gLon0 = lon0;

        final Product zd = GPF.createProduct("Inverse-PFA", new HashMap<>(), sicd);
        final Map<String, Object> cal = new HashMap<>();
        cal.put("outputBetaBand", true);
        cal.put("outputSigmaBand", false);
        final Product beta = GPF.createProduct("Calibration", cal, zd);
        final Map<String, Object> ml = new HashMap<>();
        ml.put("nRgLooks", 4);
        ml.put("nAzLooks", 4);
        ml.put("grSquarePixel", false);
        ml.put("outputIntensity", true);
        final Product looks = GPF.createProduct("Multilook", ml, beta);
        final Map<String, Object> tf = new HashMap<>();
        tf.put("demName", TestUmbraPipelineValidation.DEM);
        tf.put("outputSimulatedImage", true);
        tf.put("nodataValueAtSea", false);
        final Product flat = GPF.createProduct("Terrain-Flattening", tf, looks);

        final MetadataDump d = new MetadataDump();
        d.dump("zd", zd);
        d.dump("looks", looks);
        d.dump("flat", flat);

        final Product tcB = tc(looks);
        final Product tcF = tc(flat);
        final double[] B = smooth(sample(tcB, band(tcB, "Beta0")));
        final double[] S = smooth(sample(tcF, band(tcF, "simulatedImage")));
        final double[] G = smooth(sample(tcF, band(tcF, "Gamma0")));

        // DEM illumination: cos(local incidence) for the COA and the zero-Doppler look vectors
        final double tCoa = s.scpTime();
        final double tZd = zeroDopplerTime(s, ecf(lat0, lon0, terrain.applyAsDouble(lat0, lon0)), tCoa);
        final double[] Icoa = smooth(illumination(s.arpPos(tCoa), lat0, lon0, terrain));
        final double[] Izd = smooth(illumination(s.arpPos(tZd), lat0, lon0, terrain));
        final double[] g = ecf(lat0, lon0, llh[2]);
        System.out.printf("TFDIAG %s: tCOA %.3f s, tZD %.3f s; range dir (E,N) COA %s ZD %s%n", f.getName(), tCoa, tZd,
                fmt(rangeDir(s.arpPos(tCoa), lat0, lon0, g)), fmt(rangeDir(s.arpPos(tZd), lat0, lon0, g)));

        report("beta0 vs sim", B, S);
        report("beta0 vs DEM-illum COA", B, Icoa);
        report("beta0 vs DEM-illum ZD", B, Izd);
        report("sim vs DEM-illum COA", S, Icoa);
        report("sim vs DEM-illum ZD", S, Izd);
        report("gamma0 vs DEM-illum COA", G, Icoa);
        report("gamma0 vs sim", G, S);
        System.out.printf("TFDIAG std (dB) beta0 %.2f sim %.2f gamma0 %.2f; slope beta0/sim %.3f, gamma0/sim %.3f%n",
                std(B), std(S), std(G), corr(B, S, 0, 0) * std(B) / std(S), corr(G, S, 0, 0) * std(G) / std(S));
        dem.dispose();
        sicd.dispose();
    }

    static final class MetadataDump {
        void dump(String tag, Product p) {
            final org.esa.snap.core.datamodel.MetadataElement a = AbstractMetadata.getAbstractedMetadata(p);
            System.out.printf("TFDIAG %s %dx%d first %s last %s lti %.6g srfirst %.3f rgsp %.4f azsp %.4f srgr %d pass %s look %s bistatic %d inc %.2f/%.2f%n",
                    tag, p.getSceneRasterWidth(), p.getSceneRasterHeight(), a.getAttributeString("first_line_time"),
                    a.getAttributeString("last_line_time"), a.getAttributeDouble("line_time_interval"),
                    a.getAttributeDouble("slant_range_to_first_pixel"), a.getAttributeDouble("range_spacing"),
                    a.getAttributeDouble("azimuth_spacing"), a.getAttributeInt("srgr_flag"), a.getAttributeString("PASS"),
                    a.getAttributeString("antenna_pointing"), a.getAttributeInt("bistatic_correction_applied", -1),
                    a.getAttributeDouble("incidence_near"), a.getAttributeDouble("incidence_far"));
        }
    }

    static Product tc(Product src) {
        final Map<String, Object> p = new HashMap<>();
        p.put("demName", TestUmbraPipelineValidation.DEM);
        p.put("pixelSpacingInMeter", 2.0);
        p.put("nodataValueAtSea", false);
        return GPF.createProduct("Terrain-Correction", p, src);
    }

    static Band band(Product p, String prefix) {
        for (Band b : p.getBands()) if (b.getName().startsWith(prefix)) return b;
        throw new IllegalStateException(prefix + " not in " + String.join(",", p.getBandNames()));
    }

    static double mLat(double lat) { return 111132.92 - 559.82 * Math.cos(2 * Math.toRadians(lat)); }
    static double mLon(double lat) { return 111412.84 * Math.cos(Math.toRadians(lat)); }
    static double latOf(double lat0, int j) { return lat0 + (N / 2.0 - j) * SP / mLat(lat0); }
    static double lonOf(double lat0, double lon0, int i) { return lon0 + (i - N / 2.0) * SP / mLon(lat0); }

    static double[] sample(Product p, Band b) {
        final GeoCoding gc = p.getSceneGeoCoding();
        return sampleImpl(p, b, gc);
    }

    static double gLat0, gLon0;

    static double[] sampleImpl(Product p, Band b, GeoCoding gc) {
        final double[] px = new double[N * N], py = new double[N * N];
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        for (int j = 0; j < N; j++) for (int i = 0; i < N; i++) {
            final PixelPos pp = gc.getPixelPos(new GeoPos(latOf(gLat0, j), lonOf(gLat0, gLon0, i)), null);
            final int k = j * N + i;
            px[k] = pp.isValid() ? pp.x : Double.NaN;
            py[k] = pp.isValid() ? pp.y : Double.NaN;
            if (pp.isValid()) {
                minX = Math.min(minX, (int) pp.x); maxX = Math.max(maxX, (int) pp.x);
                minY = Math.min(minY, (int) pp.y); maxY = Math.max(maxY, (int) pp.y);
            }
        }
        final Rectangle r = new Rectangle(minX, minY, maxX - minX + 1, maxY - minY + 1)
                .intersection(new Rectangle(0, 0, p.getSceneRasterWidth(), p.getSceneRasterHeight()));
        final Raster ras = b.getSourceImage().getData(r);
        final double nd = b.isNoDataValueUsed() ? b.getNoDataValue() : Double.NaN;
        final double[] out = new double[N * N];
        for (int k = 0; k < out.length; k++) {
            final int x = (int) px[k], y = (int) py[k];
            if (Double.isNaN(px[k]) || !r.contains(x, y)) { out[k] = Double.NaN; continue; }
            final double v = ras.getSampleDouble(x, y, 0);
            out[k] = v > 0 && v != nd ? 10 * Math.log10(v) : Double.NaN;
        }
        return out;
    }

    static double[] ecf(double lat, double lon, double h) {
        final double a = 6378137.0, e2 = 6.69437999014e-3;
        final double sl = Math.sin(Math.toRadians(lat)), cl = Math.cos(Math.toRadians(lat));
        final double n = a / Math.sqrt(1 - e2 * sl * sl);
        return new double[]{(n + h) * cl * Math.cos(Math.toRadians(lon)), (n + h) * cl * Math.sin(Math.toRadians(lon)),
                (n * (1 - e2) + h) * sl};
    }

    /** ENU unit vectors at (lat, lon). */
    static double[][] enu(double lat, double lon) {
        final double sl = Math.sin(Math.toRadians(lat)), cl = Math.cos(Math.toRadians(lat));
        final double so = Math.sin(Math.toRadians(lon)), co = Math.cos(Math.toRadians(lon));
        return new double[][]{{-so, co, 0}, {-sl * co, -sl * so, cl}, {cl * co, cl * so, sl}};
    }

    static double dot(double[] a, double[] b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }

    static double zeroDopplerTime(SicdMetadata s, double[] g, double t) {
        for (int it = 0; it < 50; it++) {
            final double h = 1e-3;
            final double f0 = fd(s, g, t), f1 = fd(s, g, t + h);
            final double nt = t - f0 * h / (f1 - f0);
            if (Math.abs(nt - t) < 1e-7) return nt;
            t = nt;
        }
        return t;
    }

    static double fd(SicdMetadata s, double[] g, double t) {
        final double[] p = s.arpPos(t), v = s.arpVel(t);
        return dot(v, new double[]{p[0] - g[0], p[1] - g[1], p[2] - g[2]});
    }

    /** Horizontal unit vector (E, N) pointing away from the sensor. */
    static double[] rangeDir(double[] arp, double lat, double lon, double[] g) {
        final double[][] e = enu(lat, lon);
        final double[] l = {g[0] - arp[0], g[1] - arp[1], g[2] - arp[2]};
        final double de = dot(l, e[0]), dn = dot(l, e[1]), n = Math.hypot(de, dn);
        return new double[]{de / n, dn / n};
    }

    static String fmt(double[] v) { return String.format("(%.3f, %.3f)", v[0], v[1]); }

    static double[] illumination(double[] arp, double lat0, double lon0, DoubleBinaryOperator h) {
        final double[] out = new double[N * N];
        final double step = 15.0;
        for (int j = 0; j < N; j++) for (int i = 0; i < N; i++) {
            final double lat = latOf(lat0, j), lon = lonOf(lat0, lon0, i);
            final double dLat = step / mLat(lat0), dLon = step / mLon(lat0);
            final double dzdE = (h.applyAsDouble(lat, lon + dLon) - h.applyAsDouble(lat, lon - dLon)) / (2 * step);
            final double dzdN = (h.applyAsDouble(lat + dLat, lon) - h.applyAsDouble(lat - dLat, lon)) / (2 * step);
            final double[][] e = enu(lat, lon);
            final double[] nrm = new double[3];
            for (int c = 0; c < 3; c++) nrm[c] = -dzdE * e[0][c] - dzdN * e[1][c] + e[2][c];
            final double nn = Math.sqrt(dot(nrm, nrm));
            final double[] g = ecf(lat, lon, h.applyAsDouble(lat, lon));
            final double[] toSensor = {arp[0] - g[0], arp[1] - g[1], arp[2] - g[2]};
            final double ls = Math.sqrt(dot(toSensor, toSensor));
            final double c = dot(nrm, toSensor) / nn / ls;
            out[j * N + i] = c > 0.02 ? 10 * Math.log10(c) : Double.NaN;
        }
        return out;
    }

    static double[] smooth(double[] v) {
        final double[] o = new double[v.length];
        for (int j = 0; j < N; j++) for (int i = 0; i < N; i++) {
            double sm = 0; int n = 0;
            for (int y = Math.max(0, j - SMOOTH); y <= Math.min(N - 1, j + SMOOTH); y++)
                for (int x = Math.max(0, i - SMOOTH); x <= Math.min(N - 1, i + SMOOTH); x++) {
                    final double d = v[y * N + x];
                    if (!Double.isNaN(d)) { sm += d; n++; }
                }
            o[j * N + i] = n > (2 * SMOOTH + 1) * (2 * SMOOTH + 1) / 2 ? sm / n : Double.NaN;
        }
        return o;
    }

    /** corr(a(x, y), b(x + dx, y + dy)); dx east, dy south in cells. */
    static double corr(double[] a, double[] b, int dx, int dy) {
        double sa = 0, sb = 0, saa = 0, sbb = 0, sab = 0; int n = 0;
        for (int j = 0; j < N; j++) for (int i = 0; i < N; i++) {
            final int ii = i + dx, jj = j + dy;
            if (ii < 0 || jj < 0 || ii >= N || jj >= N) continue;
            final double x = a[j * N + i], y = b[jj * N + ii];
            if (Double.isNaN(x) || Double.isNaN(y)) continue;
            sa += x; sb += y; saa += x * x; sbb += y * y; sab += x * y; n++;
        }
        final double cov = sab / n - sa / n * sb / n;
        return cov / Math.sqrt((saa / n - sa / n * sa / n) * (sbb / n - sb / n * sb / n));
    }

    static void report(String name, double[] a, double[] b) {
        double best = -2, worst = 2; int bx = 0, by = 0, wx = 0, wy = 0;
        for (int dy = -MAXS; dy <= MAXS; dy++) for (int dx = -MAXS; dx <= MAXS; dx++) {
            final double c = corr(a, b, dx, dy);
            if (c > best) { best = c; bx = dx; by = dy; }
            if (c < worst) { worst = c; wx = dx; wy = dy; }
        }
        System.out.printf("TFDIAG %-26s corr0 %.3f | max %.3f with b offset E %.0f m N %.0f m | min %.3f at E %.0f m N %.0f m%n",
                name, corr(a, b, 0, 0), best, bx * SP, -by * SP, worst, wx * SP, -wy * SP);
    }

    static double std(double[] a) {
        double s = 0, ss = 0; int n = 0;
        for (double v : a) if (!Double.isNaN(v)) { s += v; ss += v * v; n++; }
        return Math.sqrt(ss / n - (s / n) * (s / n));
    }
}
