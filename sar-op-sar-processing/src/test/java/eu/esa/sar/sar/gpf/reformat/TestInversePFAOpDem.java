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
import eu.esa.sar.commons.sicd.EcefOrbitPropagator;
import eu.esa.sar.commons.sicd.SicdMetadata;
import eu.esa.sar.commons.sicd.SicdOrbit;
import eu.esa.sar.commons.sicd.SicdProjection;
import eu.esa.sar.commons.sicd.Wgs84;
import eu.esa.sar.commons.sicd.ZeroDopplerGeometry;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.dem.dataio.FileElevationModel;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/** Inverse-PFA over rough terrain, from an external DEM. */
public class TestInversePFAOpDem {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final double DEM_PIXEL_DEG = 0.0003;   // ~30 m

    /** Hills of ±40 m around 60 m (never 0, the no-data value), a few hundred metres across. */
    static double hill(double lat, double lon) {
        final double n = lat * 111_000, e = lon * 111_000 * Math.cos(Math.toRadians(lat));
        return 60 + 40 * Math.sin(2 * Math.PI * e / 260) * Math.cos(2 * Math.PI * n / 330);
    }

    /** DIMAP DEM on a lat/lon grid covering the SICD footprint with a margin. */
    File hillyDem(SicdMetadata s) throws Exception {
        double latMin = 90, latMax = -90, lonMin = 180, lonMax = -180;
        for (double[] c : s.imageCorners()) {
            latMin = Math.min(latMin, c[0]);
            latMax = Math.max(latMax, c[0]);
            lonMin = Math.min(lonMin, c[1]);
            lonMax = Math.max(lonMax, c[1]);
        }
        latMin -= 0.02; latMax += 0.02; lonMin -= 0.02; lonMax += 0.02;
        final int w = (int) Math.ceil((lonMax - lonMin) / DEM_PIXEL_DEG), h = (int) Math.ceil((latMax - latMin) / DEM_PIXEL_DEG);
        final Product dem = new Product("dem", "DEM", w, h);
        final Band b = dem.addBand("elevation", ProductData.TYPE_FLOAT32);
        final float[] data = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                data[y * w + x] = (float) hill(latMax - (y + 0.5) * DEM_PIXEL_DEG, lonMin + (x + 0.5) * DEM_PIXEL_DEG);
            }
        }
        b.setRasterData(ProductData.createInstance(data));
        dem.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, w, h, lonMin, latMax,
                DEM_PIXEL_DEG, DEM_PIXEL_DEG, 0.0, 0.0));
        final File f = new File(tmp.getRoot(), "hills.dim");
        ProductIO.writeProduct(dem, f, "BEAM-DIMAP", false);
        dem.dispose();
        return f;
    }

    static Product reformatWithDem(Product src, File dem) {
        final InversePFAOp op = new InversePFAOp();
        op.setSourceProduct(src);
        op.setParameter("demName", "External DEM");
        op.setParameter("externalDEMFile", dem);
        op.setParameter("externalDEMNoDataValue", 0.0);
        op.setParameter("trimFadedEdges", false);
        return op.getTargetProduct();
    }

    /**
     * Every terrain point imaged at zero-Doppler time t and slant range r: the heights h where the DEM meets the
     * zero-Doppler circle, found by a dense scan of h and bisection (independent of the operator's height search).
     */
    static List<double[]> terrainPoints(ElevationModel dem, double[] st, double r, double hMin, double hMax, double[] near)
            throws Exception {
        final List<double[]> roots = new ArrayList<>();
        final double dh = 0.25;
        double[] guess = ZeroDopplerGeometry.groundPoint(st, r, hMin, near);
        double hPrev = hMin, gPrev = dem.getElevation(geo(guess)) - hMin;
        for (double h = hMin + dh; h <= hMax; h += dh) {
            final double[] p = ZeroDopplerGeometry.groundPoint(st, r, h, guess);
            guess = p;
            final double g = dem.getElevation(geo(p)) - h;
            if (gPrev == 0 || gPrev * g < 0) {
                double lo = hPrev, hi = h, glo = gPrev;
                for (int k = 0; k < 40; k++) {
                    final double mid = 0.5 * (lo + hi);
                    final double gm = dem.getElevation(geo(ZeroDopplerGeometry.groundPoint(st, r, mid, p))) - mid;
                    if (gm * glo > 0) {
                        lo = mid;
                        glo = gm;
                    } else {
                        hi = mid;
                    }
                }
                roots.add(ZeroDopplerGeometry.groundPoint(st, r, 0.5 * (lo + hi), p));
            }
            hPrev = h;
            gPrev = g;
        }
        return roots;
    }

    private static GeoPos geo(double[] ecef) {
        final double[] llh = Wgs84.geodetic(ecef);
        return new GeoPos(llh[0], llh[1]);
    }

    /**
     * Over hills steeper than the incidence angle (the range slope of these reaches 44 degrees against ~36 degrees of
     * incidence), each output pixel must still come from where its zero-Doppler circle meets the DEM. A fixed-point
     * height iteration diverges there. Checked at anchor pixels, where the operator's geometry is exact.
     */
    @Test
    @STTM("SNAP-4345")
    public void geometryFollowsTheTerrainOverSteepHills() throws Exception {
        final Product src = TestInversePFAOp.coordinateSource(TestInversePFAOp.R_LOOKING);
        final SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(src).getElement("SICD"));
        final File demFile = hillyDem(s);
        final Product tgt = reformatWithDem(src, demFile);
        final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(tgt);
        final double rFirst = abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel);
        final double dR = abs.getAttributeDouble(AbstractMetadata.range_spacing);
        final double tFirst = TestInversePFAOp.sec(abs.getAttributeUTC(AbstractMetadata.first_line_time), s);
        final double dt = abs.getAttributeDouble(AbstractMetadata.line_time_interval);
        final EcefOrbitPropagator orbit = SicdOrbit.propagator(s);
        final SicdProjection proj = new SicdProjection(s);
        final ElevationModel dem = new FileElevationModel(demFile, ResamplingFactory.BILINEAR_INTERPOLATION_NAME, 0.0);
        final Band i = tgt.getBand("i_VV"), q = tgt.getBand("q_VV");
        final int step = 16, w = tgt.getSceneRasterWidth(), h = tgt.getSceneRasterHeight();
        int checked = 0, layover = 0;
        try {
            for (int jy = 0; jy < 20; jy++) {
                for (int ix = 0; ix < 20; ix++) {
                    final int x = (w / 2 / step - 40 + 4 * ix) * step, y = (h / 2 / step - 40 + 4 * jy) * step;
                    final float sx = TestInversePFAOp.sample(i, x, y), sy = TestInversePFAOp.sample(q, x, y);
                    if (sx == 0 && sy == 0) {
                        continue;   // outside the SICD's valid data
                    }
                    final List<double[]> roots = terrainPoints(dem, orbit.state(tFirst + y * dt), rFirst + x * dR, -150, 250,
                            s.scpEcf());
                    assertFalse("no terrain point at " + x + "," + y, roots.isEmpty());
                    layover += roots.size() > 1 ? 1 : 0;
                    double best = Double.MAX_VALUE;
                    for (double[] root : roots) {
                        final double[] rc = proj.sceneToImage(root);
                        final double ry = s.colReversedInTime() ? s.numCols() - 1 - rc[1] : rc[1];
                        best = Math.min(best, Math.hypot(rc[0] - sx, ry - sy));
                    }
                    assertEquals("target " + x + "," + y + " (" + roots.size() + " terrain points)", 0, best, 0.05);
                    checked++;
                }
            }
        } finally {
            dem.dispose();
            tgt.dispose();
            src.dispose();
        }
        assertTrue("checked " + checked, checked > 300);
        System.out.println("steep hills: " + checked + " anchors checked, " + layover + " in layover");
    }

    /**
     * The product geo-coding must invert: lat/lon → pixel must return to the pixel the lat/lon came from. A
     * tie-point grid that follows the terrain at 1 m pixels is too irregular for TiePointGeoCoding's
     * lat/lon → pixel polynomials (tens of pixels off in range, degenerate fits in SNAP Desktop).
     */
    @Test
    @STTM("SNAP-4345")
    public void geoCodingRoundTripsOverRoughTerrain() throws Exception {
        final Product src = TestInversePFAOp.coordinateSource(TestInversePFAOp.R_LOOKING);
        final SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(src).getElement("SICD"));
        final Product tgt = reformatWithDem(src, hillyDem(s));
        final GeoCoding gc = tgt.getSceneGeoCoding();
        assertTrue("geo-coding must support lat/lon to pixel", gc.canGetPixelPos());
        final int w = tgt.getSceneRasterWidth(), h = tgt.getSceneRasterHeight();
        double worst = 0;
        String where = "";
        for (int j = 1; j < 8; j++) {
            for (int i = 1; i < 8; i++) {
                final PixelPos p = new PixelPos(i * w / 8.0 + 0.5, j * h / 8.0 + 0.5);
                final GeoPos g = gc.getGeoPos(p, null);
                final PixelPos back = gc.getPixelPos(g, null);
                final double d = Math.hypot(back.x - p.x, back.y - p.y);
                if (!(d <= worst)) {
                    worst = d;
                    where = p + " -> " + back;
                }
            }
        }
        // ~1.4 px is the price of a coarse grid (see coarseLatLonGrid); TC and TF do not use this inverse
        assertTrue("worst geo-coding round trip " + worst + " px at " + where, worst < 2.0);
        tgt.dispose();
        src.dispose();
    }

    /**
     * SNAP Desktop builds the TiePointGeoCoding lat/lon -> pixel fits on the UI thread when the product is selected,
     * one fit per ~10 grid points. An 81 x 78 grid took 1.2 s (and 1.2 MB of degenerate-fit traces in debug mode),
     * which hung SNAP Desktop; ~21 points per side takes ~40 ms with the same lat/lon accuracy.
     */
    @Test
    @STTM("SNAP-4345")
    public void coarseLatLonGrid() throws Exception {
        final Product src = TestInversePFAOp.coordinateSource(TestInversePFAOp.R_LOOKING);
        final Product tgt = TestInversePFAOp.reformat(src);
        final org.esa.snap.core.datamodel.TiePointGrid lat = tgt.getTiePointGrid("latitude");
        assertTrue("latitude grid " + lat.getGridWidth() + " x " + lat.getGridHeight(),
                lat.getGridWidth() <= 22 && lat.getGridHeight() <= 22);
        tgt.dispose();
        src.dispose();
    }
}
