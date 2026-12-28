/*
 * Copyright (C) 2026 SkyWatch Space Applications Inc. https://www.skywatch.com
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
package eu.esa.sar.sar.gpf.reformat;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.test.LongTestRunner;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.GPF;
import org.junit.Ignore;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.awt.Rectangle;
import java.awt.image.Raster;
import java.io.File;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * Terrain-Flattening of a reformatted Umbra spotlight over hilly terrain (Greenbushes mine, Australia):
 * Inverse-PFA → Calibration (β0) → Multilook → Terrain-Flattening. TF must remove most of the terrain-illumination
 * signal: β0 (dB) correlates with TF's simulated illuminated area (dB), γ0T must not.
 * Run with -Dumbra.products.dir=E:/EO/Umbra -Denable.long.tests=true (-Dumbra.tf.sicd=relative path selects
 * another SICD). Needs the Copernicus 30 m DEM.
 * <p>
 * OPEN (2026-12-03): fails on both hilly products available. At 30 m blocks, corr(β0, simulated area) is
 * 0.26 (Greenbushes 2025-01-09) / 0.07 (Panama 2023-04-01), and γ0T is anti-correlated (−0.33 / −0.30), i.e.
 * TF over-corrects. In both, the simulated area best matches β0 when shifted ~20 multilooked pixels (−5 blocks
 * of 4) in range, although Terrain-Correction of the same products is within 0.4 m of the SICD geolocation and TF
 * uses the same Range-Doppler position code. Not yet explained; squint (9.5° on Greenbushes) is too small to
 * account for it, and the Greenbushes open pit post-dates the DEM.
 */
@RunWith(LongTestRunner.class)
public class TestUmbraTerrainFlatteningValidation {

    private static final String SICD = "Greenbushes Mine, Australia/e83f2a27-9a46-4080-94ae-220cb6409920/"
            + "2025-01-09-02-49-58_UMBRA-09/2025-01-09-02-49-58_UMBRA-09_SICD.nitf";
    private static final int WINDOW = 1200;

    @Test
    @Ignore("SNAP-4345 open: TF over-corrects on reformatted Umbra spotlights, simulated area offset ~20 px in range")
    @STTM("SNAP-4345")
    public void terrainFlatteningRemovesTerrainIllumination() throws Exception {
        final String dir = System.getProperty("umbra.products.dir");
        assumeTrue("set -Dumbra.products.dir to run", dir != null);
        final File f = new File(dir, System.getProperty("umbra.tf.sicd", SICD));
        assumeTrue(f + " not found", f.exists());

        final Product sicd = ProductIO.readProduct(f);
        try {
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

            final Band b0 = bandStartingWith(looks, "Beta0");
            final Band g0 = bandStartingWith(flat, "Gamma0");
            final Band area = bandStartingWith(flat, "simulatedImage");
            assertNotNull("beta0", b0);
            assertNotNull("gamma0", g0);
            assertNotNull("simulated image", area);
            final int w = Math.min(WINDOW, flat.getSceneRasterWidth()), h = Math.min(WINDOW, flat.getSceneRasterHeight());
            final Rectangle r = new Rectangle((flat.getSceneRasterWidth() - w) / 2, (flat.getSceneRasterHeight() - h) / 2, w, h);
            final double[] dbB = db(b0, r), dbG = db(g0, r), dbA = db(area, r);

            int valid = 0;
            for (int k = 0; k < dbG.length; k++) {
                if (!Double.isNaN(dbG[k])) {
                    valid++;
                }
            }
            // compare at DEM scale: block means of dB over ~30 m remove speckle and sub-DEM texture
            final int blk = Math.max(1, (int) Math.round(30.0 / groundPixel(flat)));
            final double cB = corr(block(dbB, w, h, blk), block(dbA, w, h, blk));
            final double cG = corr(block(dbG, w, h, blk), block(dbA, w, h, blk));
            System.out.printf("UMBRA TF %s: valid gamma0 %.3f, per-pixel corr beta0/area %.3f gamma0T/area %.3f; "
                            + "%d-px blocks corr beta0/area %.3f gamma0T/area %.3f%n",
                    f.getName(), valid / (double) dbG.length, corr(dbB, dbA), corr(dbG, dbA), blk, cB, cG);
            {   // registration of the simulated area against β0 (4-px blocks) and the β0-vs-area regression slope
                final int b4 = 4, bw = w / b4;
                final double[] B = block(dbB, w, h, b4), A = block(dbA, w, h, b4);
                final int bh = h / b4;
                double best = -2; int bx = 0, by = 0;
                for (int dy = -15; dy <= 15; dy++) for (int dx = -15; dx <= 15; dx++) {
                    final double[] As = new double[B.length];
                    java.util.Arrays.fill(As, Double.NaN);
                    for (int y = 0; y < bh; y++) for (int x = 0; x < bw; x++) {
                        final int xx = x + dx, yy = y + dy;
                        if (xx >= 0 && yy >= 0 && xx < bw && yy < bh) As[y * bw + x] = A[yy * bw + xx];
                    }
                    final double c = corr(B, As);
                    if (c > best) { best = c; bx = dx; by = dy; }
                }
                final double[] Bb = block(dbB, w, h, blk), Ab = block(dbA, w, h, blk);
                System.out.printf("UMBRA TF best shift (%d,%d) blocks of 4 px corr %.3f (0-shift %.3f); std beta0 %.2f dB area %.2f dB slope %.3f%n",
                        bx, by, best, corr(B, A), std(Bb), std(Ab), corr(Bb, Ab) * std(Bb) / std(Ab));
            }
            assertTrue("gamma0 coverage", valid > 0.9 * dbG.length);
            assertTrue("terrain signal in beta0 (hilly scene expected): " + cB, cB > 0.3);
            assertTrue("TF must remove most of the terrain signal: beta0 " + cB + " gamma0T " + cG, Math.abs(cG) < 0.5 * cB);
        } finally {
            sicd.dispose();
        }
    }

    private static Band bandStartingWith(Product p, String prefix) {
        for (Band b : p.getBands()) {
            if (b.getName().startsWith(prefix)) {
                return b;
            }
        }
        return null;
    }

    private static double[] db(Band b, Rectangle r) {
        final Raster raster = b.getSourceImage().getData(r);
        final double noData = b.isNoDataValueUsed() ? b.getNoDataValue() : Double.NaN;
        final double[] out = new double[r.width * r.height];
        for (int y = 0; y < r.height; y++) {
            for (int x = 0; x < r.width; x++) {
                final double v = raster.getSampleDouble(r.x + x, r.y + y, 0);
                out[y * r.width + x] = v > 0 && v != noData ? 10 * Math.log10(v) : Double.NaN;
            }
        }
        return out;
    }

    /** Coarser of the range (ground) and azimuth pixel sizes, from the abstracted metadata. */
    private static double groundPixel(Product p) {
        final org.esa.snap.core.datamodel.MetadataElement abs =
                org.esa.snap.engine_utilities.datamodel.AbstractMetadata.getAbstractedMetadata(p);
        final double rg = abs.getAttributeDouble("range_spacing") / Math.sin(Math.toRadians(
                abs.getAttributeDouble("incidence_near")));
        return Math.max(rg, abs.getAttributeDouble("azimuth_spacing"));
    }

    private static double[] block(double[] v, int w, int h, int b) {
        final int bw = w / b, bh = h / b;
        final double[] out = new double[bw * bh];
        for (int by = 0; by < bh; by++) {
            for (int bx = 0; bx < bw; bx++) {
                double s = 0;
                int n = 0;
                for (int y = by * b; y < (by + 1) * b; y++) {
                    for (int x = bx * b; x < (bx + 1) * b; x++) {
                        final double d = v[y * w + x];
                        if (!Double.isNaN(d)) {
                            s += d;
                            n++;
                        }
                    }
                }
                out[by * bw + bx] = n > b * b / 2 ? s / n : Double.NaN;
            }
        }
        return out;
    }

    private static double std(double[] a) {
        double s = 0, ss = 0; int n = 0;
        for (double v : a) if (!Double.isNaN(v)) { s += v; ss += v * v; n++; }
        return Math.sqrt(ss / n - (s / n) * (s / n));
    }

    private static double corr(double[] a, double[] b) {
        double sa = 0, sb = 0, saa = 0, sbb = 0, sab = 0;
        int n = 0;
        for (int k = 0; k < a.length; k++) {
            if (Double.isNaN(a[k]) || Double.isNaN(b[k])) {
                continue;
            }
            sa += a[k];
            sb += b[k];
            saa += a[k] * a[k];
            sbb += b[k] * b[k];
            sab += a[k] * b[k];
            n++;
        }
        final double cov = sab / n - sa / n * sb / n;
        return cov / Math.sqrt((saa / n - sa / n * sa / n) * (sbb / n - sb / n * sb / n));
    }
}
