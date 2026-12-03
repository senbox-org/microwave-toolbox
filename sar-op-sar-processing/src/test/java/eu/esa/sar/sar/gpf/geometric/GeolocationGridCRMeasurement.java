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
package eu.esa.sar.sar.gpf.geometric;

import com.bc.ceres.core.ProgressMonitor;
import com.bc.ceres.test.LongTestRunner;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assume.assumeTrue;

/**
 * MEASUREMENT: along-track error of the JPL Rosamond corner reflectors (13..27) after Ellipsoid-Correction-GG
 * on the Rosamond IW GRD. The CR peak is located in the GG map output (window around the reflector, sub-pixel
 * parabolic refinement), converted to lat/lon and the displacement from the surveyed position is projected on
 * the along-track direction (increasing source row, so positive = later in azimuth). Ellipsoid correction leaves a large height-induced error across
 * track, so only the along-track component is meaningful.
 */
@RunWith(LongTestRunner.class)
public class GeolocationGridCRMeasurement {

    private static final String CR_DIR = TestData.inputSAR + "S1/corner_reflectors/JPL/";
    private static final File GRD = new File(CR_DIR
            + "Rosamond/S1A_IW_GRDH_1SDV_20250427T135223_20250427T135248_058943_074EF3_3768.SAFE.zip");
    private static final File CSV = new File(CR_DIR + "2025-05-22_0000_Rosamond-corner-reflectors_with_plate_motion.csv");

    @Test
    public void measureAlongTrackError() throws Exception {
        assumeTrue(GRD.exists() && CSV.exists());
        final List<double[]> crs = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new FileReader(CSV))) {
            r.readLine();
            String line;
            while ((line = r.readLine()) != null) {
                final String[] t = line.split(",");
                final int id = Integer.parseInt(t[0].trim());
                if (id >= 13 && id <= 27) {
                    crs.add(new double[]{id, Double.parseDouble(t[1]), Double.parseDouble(t[2])});
                }
            }
        }
        final Product src = ProductIO.readProduct(GRD);
        try {
            final GeolocationGridGeocodingOp op = new GeolocationGridGeocodingOp();
            op.setSourceProduct(src);
            op.setParameter("sourceBands", new String[]{"Amplitude_VV"});
            final Product tgt = op.getTargetProduct();
            final Band band = tgt.getBand("Amplitude_VV");
            // along-track unit vector: direction of increasing source row at scene centre (positive = later)
            final int cw = src.getSceneRasterWidth() / 2;
            final int ch = src.getSceneRasterHeight() / 2;
            final GeoPos a0 = src.getSceneGeoCoding().getGeoPos(new PixelPos(cw, ch), null);
            final GeoPos a1 = src.getSceneGeoCoding().getGeoPos(new PixelPos(cw, ch + 100), null);
            final double hr = Math.atan2((a1.lon - a0.lon) * Math.cos(Math.toRadians(a0.lat)), a1.lat - a0.lat);
            final double heading = Math.toDegrees(hr);
            final int half = 20;
            final double azSpacing = org.esa.snap.engine_utilities.datamodel.AbstractMetadata.getAbstractedMetadata(src)
                    .getAttributeDouble(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.azimuth_spacing);
            final List<Double> alongs = new ArrayList<>();
            for (double[] cr : crs) {
                final PixelPos p = tgt.getSceneGeoCoding().getPixelPos(new GeoPos(cr[1], cr[2]), null);
                final int x0 = (int) p.x - half;
                final int y0 = (int) p.y - half;
                final int sz = 2 * half + 1;
                final float[] v = new float[sz * sz];
                band.readPixels(x0, y0, sz, sz, v, ProgressMonitor.NULL);
                int best = 0;
                for (int k = 1; k < v.length; k++) {
                    if (v[k] > v[best]) {
                        best = k;
                    }
                }
                final int bx = best % sz;
                final int by = best / sz;
                if (bx == 0 || by == 0 || bx == sz - 1 || by == sz - 1) {
                    System.out.println("GGCR | " + (int) cr[0] + " | peak on window edge");
                    continue;
                }
                final double fx = bx + parabola(v[by * sz + bx - 1], v[by * sz + bx], v[by * sz + bx + 1]);
                final double fy = by + parabola(v[(by - 1) * sz + bx], v[by * sz + bx], v[(by + 1) * sz + bx]);
                final GeoPos g = tgt.getSceneGeoCoding().getGeoPos(new PixelPos(x0 + fx + 0.5, y0 + fy + 0.5), null);
                final double dn = (g.lat - cr[1]) * 111320.0;
                final double de = (g.lon - cr[2]) * 111320.0 * Math.cos(Math.toRadians(cr[1]));
                final double alongMap = dn * Math.cos(hr) + de * Math.sin(hr);
                final double across = -dn * Math.sin(hr) + de * Math.cos(hr);
                // radar-row metric, free of the ~100 m height-induced cross-track error: source row (via the
                // product's own geocoding) of the CR's position in the GG output minus that of its survey position
                final double rowMap = src.getSceneGeoCoding().getPixelPos(g, null).y;
                final double rowTruth = src.getSceneGeoCoding().getPixelPos(new GeoPos(cr[1], cr[2]), null).y;
                final double along = (rowMap - rowTruth) * azSpacing;
                System.out.printf("GGCR | %d | along(rows) %+.2f m | along(map proj) %+.2f m | across %+.2f m%n",
                        (int) cr[0], along, alongMap, across);
                alongs.add(along);
            }
            final double[] stats = robustMean(alongs);
            System.out.printf("GGCR | along-track (rows): median %+.2f m, mean %+.2f m (sd %.2f) over %d of %d reflectors"
                    + " within 20 m of the median (others are neighbouring reflectors' peaks); heading %.2f deg%n",
                    stats[0], stats[1], stats[2], (int) stats[3], alongs.size(), heading);
        } finally {
            src.dispose();
        }
    }

    /** {median, mean, sd, n} of the values within 20 m of the median. */
    static double[] robustMean(final List<Double> v) {
        final double[] a = v.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        final double med = a.length % 2 == 1 ? a[a.length / 2] : 0.5 * (a[a.length / 2 - 1] + a[a.length / 2]);
        double s = 0, s2 = 0;
        int n = 0;
        for (double x : a) {
            if (Math.abs(x - med) <= 20) {
                s += x;
                s2 += x * x;
                n++;
            }
        }
        final double mean = s / n;
        return new double[]{med, mean, Math.sqrt(Math.max(0, s2 / n - mean * mean)), n};
    }

    private static double parabola(final double a, final double b, final double c) {
        final double d = a - 2 * b + c;
        return d == 0 ? 0 : 0.5 * (a - c) / d;
    }
}
