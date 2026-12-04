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
import eu.esa.sar.commons.sicd.SicdMetadata;
import eu.esa.sar.commons.sicd.SicdProjection;
import eu.esa.sar.commons.sicd.SicdRadiometric;
import eu.esa.sar.commons.sicd.Wgs84;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.dem.dataio.DEMFactory;
import org.esa.snap.dem.dataio.GeoidModel;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.awt.Rectangle;
import java.awt.image.Raster;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleBinaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * End-to-end check of the Umbra SICD chain: native reader → Inverse-PFA (DEM) → Calibration (σ0) →
 * Multilook → Range-Doppler Terrain-Correction. Images are compared by normalised cross-correlation of dB samples
 * on a local 1 m east/north grid around the scene centre.
 * <p>
 * The geolocation reference is the SICD itself, projected onto the DEM (ellipsoidal heights) with the SICD
 * image-to-scene model, which is independent of the zero-Doppler reformat and matches NGA sarpy. Umbra's GEC is
 * NOT a geolocation reference. Every GEC measured (2023 to November 2025, 11 collects) is projected onto the plane
 * through the SCP, not onto the terrain. Where the SCP HAE is near the orthometric height (Miami fixture: SCP HAE
 * +0.3 m where the terrain is at about −21 m HAE) or the terrain departs from the SCP height (Santa Barbara hills),
 * that displaces the GEC by 10–38 m from SNAP's TC; it agrees with TC to 0.5–5 m only where the terrain is near the
 * SCP height. The GEC is checked against either explanation (SICD on the SCP plane, or TC, within 2 m), which
 * validates the GEC reader's geocoding.
 * <p>
 * Run with -Dtests.data.dir=E:/TestData/s1tbx/SAR/ -Denable.long.tests=true; add -Dumbra.products.dir=folder to
 * validate every SICD there (and its sibling GEC, if any). Needs the Copernicus 30 m DEM (auto-download).
 */
@RunWith(LongTestRunner.class)
public class TestUmbraPipelineValidation {

    static final File FIXTURE_SICD = new File(TestData.inputSAR
            + "Umbra/29d01dd8-fc23-48e7-8b9e-bda685cf97d7/2023-05-08-02-50-44_UMBRA-05/"
            + "2023-05-08-02-50-44_UMBRA-05_SICD.nitf");

    static final int GRID = 300;           // grid cells per side
    static final double SPACING_M = 1.0;   // grid spacing
    static final int MAX_SHIFT = 40;       // cells
    static final double MAX_OFFSET_M = 2.0;
    /**
     * Umbra's GEC against the SICD projected on the SCP plane. Measured 2026-12-03 on 11 collects: 0.00-0.02 m for
     * 2023, 0.45-0.95 m for 2024 and January 2025, 1.03 and 1.28 m for Santa Barbara (November 2025): GEC resampling,
     * not a different geometry (the next match, against TC, is 24-38 m off there).
     */
    static final double MAX_GEC_OFFSET_M = 2.0;
    static final double MAX_LEVEL_DB = 1.0;
    static final String DEM = "Copernicus 30m Global DEM";

    /** Offset of one image relative to another. */
    static final class Comparison {
        double east, north, peak, medianDiffDb;

        @Override
        public String toString() {
            return String.format("offset east %.2f m north %.2f m (|d| %.2f m), peak corr %.3f, median diff %.2f dB",
                    east, north, Math.hypot(east, north), peak, medianDiffDb);
        }
    }

    /** Terrain correction against the SICD projected on the DEM; the GEC against the SICD on the SCP plane. */
    static final class Validation {
        String name;
        Comparison tc, gec, gecVsTc;
        double expectedSigma0Db; // TC level minus the 25-sample |DN|² reference: σ0 scale factor, or 1 uncalibrated
        boolean calibrated;

        List<String> failures() {
            final List<String> f = new ArrayList<>();
            if (!matches(tc, MAX_OFFSET_M)) {
                f.add(name + " TC vs SICD-on-DEM: " + tc);
            }
            if (!(Math.abs(tc.medianDiffDb - expectedSigma0Db) < MAX_LEVEL_DB)) {
                f.add(name + String.format(" TC sigma0 level %.2f dB, expected %.2f dB", tc.medianDiffDb, expectedSigma0Db));
            }
            // every GEC measured so far (2023-2025) is the SICD projected on the SCP plane, not terrain corrected:
            // it agrees with TC only where the terrain is near the SCP height. A terrain-corrected GEC must match TC
            if (gec != null && !(matches(gec, MAX_GEC_OFFSET_M) || matches(gecVsTc, MAX_OFFSET_M))) {
                f.add(name + " GEC matches neither the SICD on the SCP plane (" + gec + ") nor TC (" + gecVsTc + ")");
            }
            return f;
        }

        private static boolean matches(Comparison c, double maxOffset) {
            return c.peak > 0.3 && Math.hypot(c.east, c.north) < maxOffset;
        }
    }

    /** σ0 (or uncalibrated intensity when the SICD has no Radiometric block) terrain corrected. */
    static Product terrainCorrected(Product sicd, boolean calibrate) {
        final Product zd = GPF.createProduct("Inverse-PFA", new HashMap<>(), sicd);
        final Map<String, Object> cal = new HashMap<>();
        cal.put("outputSigmaBand", true);
        final Product sigma = calibrate ? GPF.createProduct("Calibration", cal, zd) : zd;
        final Map<String, Object> ml = new HashMap<>();
        ml.put("nRgLooks", 3);
        ml.put("nAzLooks", 3);
        ml.put("grSquarePixel", false);
        ml.put("outputIntensity", true);
        final Product looks = GPF.createProduct("Multilook", ml, sigma);
        final Map<String, Object> tc = new HashMap<>();
        tc.put("demName", DEM);
        tc.put("pixelSpacingInMeter", 1.0);
        tc.put("nodataValueAtSea", false);
        return GPF.createProduct("Terrain-Correction", tc, looks);
    }

    /** Offset of image b relative to image a, both sampled on the same east/north grid. */
    static Comparison compare(double[] a, double[] b) {
        final Comparison c = new Comparison();
        final double[][] corr = new double[2 * MAX_SHIFT + 1][2 * MAX_SHIFT + 1];
        int bi = 0, bj = 0;
        c.peak = -2;
        for (int dy = -MAX_SHIFT; dy <= MAX_SHIFT; dy++) {
            for (int dx = -MAX_SHIFT; dx <= MAX_SHIFT; dx++) {
                final double v = ncc(a, b, dx, dy);
                corr[dy + MAX_SHIFT][dx + MAX_SHIFT] = v;
                if (v > c.peak) {
                    c.peak = v;
                    bi = dx;
                    bj = dy;
                }
            }
        }
        double fx = bi, fy = bj;
        if (Math.abs(bi) < MAX_SHIFT && Math.abs(bj) < MAX_SHIFT) {
            final int ix = bi + MAX_SHIFT, iy = bj + MAX_SHIFT;
            fx += parabola(corr[iy][ix - 1], corr[iy][ix], corr[iy][ix + 1]);
            fy += parabola(corr[iy - 1][ix], corr[iy][ix], corr[iy + 1][ix]);
        } else {
            c.peak = -1; // peak on the search boundary: no reliable offset
        }
        // shift (dx, dy) aligns b cell (i+dx, j+dy) with a cell (i, j): b content sits at +dx east, -dy north
        c.east = fx * SPACING_M;
        c.north = -fy * SPACING_M;
        final List<Double> diffs = new ArrayList<>();
        for (int k = 0; k < a.length; k++) {
            if (!Double.isNaN(a[k]) && !Double.isNaN(b[k])) {
                diffs.add(b[k] - a[k]);
            }
        }
        diffs.sort(Double::compare);
        c.medianDiffDb = diffs.isEmpty() ? Double.NaN : diffs.get(diffs.size() / 2);
        return c;
    }

    private static double parabola(double m, double c, double p) {
        final double d = m - 2 * c + p;
        return d == 0 ? 0 : 0.5 * (m - p) / d;
    }

    private static double ncc(double[] a, double[] b, int dx, int dy) {
        double sa = 0, sb = 0, saa = 0, sbb = 0, sab = 0;
        int n = 0;
        for (int j = Math.max(0, -dy); j < GRID - Math.max(0, dy); j++) {
            for (int i = Math.max(0, -dx); i < GRID - Math.max(0, dx); i++) {
                final double va = a[j * GRID + i], vb = b[(j + dy) * GRID + i + dx];
                if (Double.isNaN(va) || Double.isNaN(vb)) {
                    continue;
                }
                sa += va;
                sb += vb;
                saa += va * va;
                sbb += vb * vb;
                sab += va * vb;
                n++;
            }
        }
        if (n < GRID * GRID / 4) {
            return -1;
        }
        final double cov = sab / n - sa / n * sb / n;
        return cov / Math.sqrt((saa / n - sa / n * sa / n) * (sbb / n - sb / n * sb / n));
    }

    private static double metresPerDegLat(double lat0) {
        return 111132.92 - 559.82 * Math.cos(2 * Math.toRadians(lat0));
    }

    private static double metresPerDegLon(double lat0) {
        return 111412.84 * Math.cos(Math.toRadians(lat0));
    }

    /** dB samples of a geocoded band on a GRID×GRID east/north grid (row 0 = north) centred on (lat0, lon0). */
    static double[] sampleDb(Product p, Band band, double lat0, double lon0, boolean amplitude) {
        assertNotNull(p.getName() + ": band", band);
        final GeoCoding gc = p.getSceneGeoCoding();
        final double[] px = new double[GRID * GRID], py = new double[GRID * GRID];
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (int j = 0; j < GRID; j++) {
            for (int i = 0; i < GRID; i++) {
                final double north = (GRID / 2.0 - j) * SPACING_M, east = (i - GRID / 2.0) * SPACING_M;
                final PixelPos pp = gc.getPixelPos(new GeoPos(lat0 + north / metresPerDegLat(lat0),
                        lon0 + east / metresPerDegLon(lat0)), null);
                final int k = j * GRID + i;
                px[k] = pp.x - 0.5;
                py[k] = pp.y - 0.5;
                if (pp.isValid()) {
                    minX = Math.min(minX, px[k]);
                    maxX = Math.max(maxX, px[k]);
                    minY = Math.min(minY, py[k]);
                    maxY = Math.max(maxY, py[k]);
                }
            }
        }
        final Rectangle rect = new Rectangle((int) Math.floor(minX) - 1, (int) Math.floor(minY) - 1,
                (int) Math.ceil(maxX - minX) + 3, (int) Math.ceil(maxY - minY) + 3)
                .intersection(new Rectangle(0, 0, p.getSceneRasterWidth(), p.getSceneRasterHeight()));
        assertFalse(p.getName() + ": validation grid outside the product", rect.isEmpty());
        final Raster r = band.getSourceImage().getData(rect);
        final double noData = band.isNoDataValueUsed() ? band.getNoDataValue() : Double.NaN;
        final double[] out = new double[GRID * GRID];
        for (int k = 0; k < out.length; k++) {
            final int x = (int) Math.floor(px[k]), y = (int) Math.floor(py[k]);
            if (Double.isNaN(px[k]) || x < rect.x || y < rect.y || x + 1 >= rect.x + rect.width || y + 1 >= rect.y + rect.height) {
                out[k] = Double.NaN;
                continue;
            }
            final double fx = px[k] - x, fy = py[k] - y;
            final double v00 = r.getSampleDouble(x, y, 0), v10 = r.getSampleDouble(x + 1, y, 0);
            final double v01 = r.getSampleDouble(x, y + 1, 0), v11 = r.getSampleDouble(x + 1, y + 1, 0);
            if (v00 == noData || v10 == noData || v01 == noData || v11 == noData) {
                out[k] = Double.NaN;
                continue;
            }
            double v = (v00 * (1 - fx) + v10 * fx) * (1 - fy) + (v01 * (1 - fx) + v11 * fx) * fy;
            if (amplitude) {
                v = v * v;
            }
            out[k] = v > 0 ? 10 * Math.log10(v) : Double.NaN;
        }
        return out;
    }

    /**
     * SICD intensity (5×5 sample box) in dB on the validation grid, each grid point projected into the SICD at the
     * geodetic height {@code height(lat, lon)} with the SICD image-to-scene model.
     */
    static double[] sicdReferenceDb(Product sicd, SicdMetadata s, double lat0, double lon0, DoubleBinaryOperator height) {
        final SicdProjection proj = new SicdProjection(s);
        final boolean flip = s.colReversedInTime();
        final double[] px = new double[GRID * GRID], py = new double[GRID * GRID];
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (int j = 0; j < GRID; j++) {
            for (int i = 0; i < GRID; i++) {
                final double lat = lat0 + (GRID / 2.0 - j) * SPACING_M / metresPerDegLat(lat0);
                final double lon = lon0 + (i - GRID / 2.0) * SPACING_M / metresPerDegLon(lat0);
                final double[] rc = proj.sceneToImage(Wgs84.ecef(lat, lon, height.applyAsDouble(lat, lon)));
                final int k = j * GRID + i;
                px[k] = rc[0];
                py[k] = flip ? s.numCols() - 1 - rc[1] : rc[1];
                minX = Math.min(minX, px[k]);
                maxX = Math.max(maxX, px[k]);
                minY = Math.min(minY, py[k]);
                maxY = Math.max(maxY, py[k]);
            }
        }
        final Rectangle rect = new Rectangle((int) minX - 4, (int) minY - 4, (int) (maxX - minX) + 9, (int) (maxY - minY) + 9)
                .intersection(new Rectangle(0, 0, sicd.getSceneRasterWidth(), sicd.getSceneRasterHeight()));
        assertFalse(sicd.getName() + ": validation grid outside the SICD", rect.isEmpty());
        final Raster ri = firstBandWithUnit(sicd, Unit.REAL).getSourceImage().getData(rect);
        final Raster rq = firstBandWithUnit(sicd, Unit.IMAGINARY).getSourceImage().getData(rect);
        final double[] out = new double[GRID * GRID];
        for (int k = 0; k < out.length; k++) {
            final int x = (int) Math.round(px[k]), y = (int) Math.round(py[k]);
            double acc = 0;
            for (int dy = -2; dy <= 2; dy++) {
                for (int dx = -2; dx <= 2; dx++) {
                    if (rect.contains(x + dx, y + dy)) {
                        final double a = ri.getSampleDouble(x + dx, y + dy, 0), b = rq.getSampleDouble(x + dx, y + dy, 0);
                        acc += a * a + b * b;
                    }
                }
            }
            out[k] = acc > 0 ? 10 * Math.log10(acc) : Double.NaN;
        }
        return out;
    }

    /** Ellipsoidal terrain height from the DEM (the geoid where the DEM has no data), as the SNAP geocoders use it. */
    static DoubleBinaryOperator demHeight(ElevationModel dem) throws java.io.IOException {
        final double noData = dem.getDescriptor().getNoDataValue();
        final GeoidModel geoid = DEMFactory.getGeoidModel(dem);
        return (lat, lon) -> {
            try {
                final double h = dem.getElevation(new GeoPos(lat, lon));
                return h == noData || Double.isNaN(h) ? geoid.getEGM(lat, lon) : h;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
    }

    static Band firstBandWithUnit(Product p, String unit) {
        for (Band b : p.getBands()) {
            if (unit.equals(b.getUnit())) {
                return b;
            }
        }
        return null;
    }

    static Validation validate(File sicdFile, File gecFile) throws Exception {
        final Product sicd = ProductIO.readProduct(sicdFile);
        final Product gec = gecFile.exists() ? ProductIO.readProduct(gecFile.getParentFile()) : null;
        final ElevationModel dem = DEMFactory.createElevationModel(DEM, "BILINEAR_INTERPOLATION");
        try {
            final SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(sicd).getElement("SICD"));
            final double[] llh = s.scpLlh();
            final DoubleBinaryOperator terrain = demHeight(dem);
            final Validation v = new Validation();
            v.name = sicdFile.getName();

            final SicdRadiometric rad = new SicdRadiometric(s);
            v.calibrated = rad.isAvailable();
            final Product tc = terrainCorrected(sicd, v.calibrated);
            final double[] tcDb = sampleDb(tc, firstBandWithUnit(tc, Unit.INTENSITY), llh[0], llh[1], false);
            v.tc = compare(sicdReferenceDb(sicd, s, llh[0], llh[1], terrain), tcDb);
            v.expectedSigma0Db = v.calibrated ? 10 * Math.log10(rad.sigma0(0, 0) / 25.0) : 10 * Math.log10(1 / 25.0);
            System.out.printf("UMBRA %s TC vs SICD-on-DEM: %s (expected sigma0 level %.2f dB)%n", v.name, v.tc, v.expectedSigma0Db);
            if (gec != null) {
                final double[] gecDb = sampleDb(gec, firstBandWithUnit(gec, Unit.AMPLITUDE), llh[0], llh[1], true);
                v.gec = compare(sicdReferenceDb(sicd, s, llh[0], llh[1], (lat, lon) -> llh[2]), gecDb);
                v.gecVsTc = compare(tcDb, gecDb);
                System.out.println("UMBRA " + v.name + " GEC vs SICD-on-SCP-plane: " + v.gec);
                System.out.printf("UMBRA %s GEC vs TC: %s (SCP HAE %.1f m, DEM HAE at SCP %.1f m)%n",
                        v.name, v.gecVsTc, llh[2], terrain.applyAsDouble(llh[0], llh[1]));
            }
            tc.dispose();
            return v;
        } finally {
            dem.dispose();
            if (gec != null) {
                gec.dispose();
            }
            sicd.dispose();
        }
    }

    private static File gecOf(File sicd) {
        return new File(sicd.getParentFile(), sicd.getName().replace("_SICD.nitf", "_GEC.tif"));
    }

    @Test
    @STTM("SNAP-4345")
    public void fixtureTerrainCorrectionMatchesSicdGeolocation() throws Exception {
        assumeTrue(FIXTURE_SICD + " not found", FIXTURE_SICD.exists());
        final Validation v = validate(FIXTURE_SICD, gecOf(FIXTURE_SICD));
        assertNotNull("fixture GEC", v.gec);
        assertTrue(String.join("\n", v.failures()), v.failures().isEmpty());
    }

    @Test
    @STTM("SNAP-4345")
    public void allProductsTerrainCorrectionMatchesSicdGeolocation() throws Exception {
        final String dir = System.getProperty("umbra.products.dir");
        assumeTrue("set -Dumbra.products.dir to run", dir != null);
        final List<Path> sicds;
        try (Stream<Path> st = Files.walk(Paths.get(dir))) {
            sicds = st.filter(x -> x.getFileName().toString().endsWith("_SICD.nitf")).sorted().collect(Collectors.toList());
        }
        assertFalse("no SICDs under " + dir, sicds.isEmpty());
        final List<String> failures = new ArrayList<>();
        for (Path p : sicds) {
            try {
                failures.addAll(validate(p.toFile(), gecOf(p.toFile())).failures());
            } catch (Exception | AssertionError e) {
                failures.add(p.getFileName() + ": " + e);
            }
        }
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }
}
