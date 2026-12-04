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

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.gpf.internal.OperatorProductReader;
import org.esa.snap.core.util.SystemUtils;

import java.awt.Rectangle;
import java.io.IOException;
import java.util.Arrays;

/**
 * Finds the faded border of a complex image. Umbra SICDs roll off from full power to the noise floor over the outer
 * ~2-8% of the valid data at each edge, and some hold zero fill outside it; the calibration does not compensate
 * either, so σ⁰ there is too low by 10 to 50 dB. Each edge of the valid region (the SICD ValidData polygon, or the
 * whole image) is profiled from its boundary to the region centre, as the median over strips across the middle of
 * that edge (robust to bright targets and to dark water in part of the edge). The edge is trimmed up to the first
 * distance that is out of the dead zone and where the profile has levelled off (within the threshold of the level
 * just ahead of it). The dead zone is power well below the thermal noise level: measured power is signal plus noise,
 * so scene content, dark water included, never is, while fill and the fade tail are. Without a noise level it is
 * power {@link #DEAD_ZONE_DB_NO_NOISE} below the centre. Broad gradients across the scene are left alone.
 */
final class FadedEdges {

    /** Each edge is profiled to the region centre; the centre level is taken from its last 30% (35-50% of the region). */
    private static final int DEPTH_DIVISOR = 2;
    private static final double CENTRE_ZONE = 0.7;
    /** Power this far below the noise level is no scene content (the median of speckle at the noise level is 1.6 dB below it). */
    static final double NOISE_MARGIN_DB = 5;
    /** Without a noise level, the dead zone is power this far below the centre level. */
    static final double DEAD_ZONE_DB_NO_NOISE = 30;
    /** The level a trim end must reach is the upper quartile over this fraction of the profile just ahead (5% of the region). */
    private static final double AHEAD = 0.1;
    /** Profile samples per edge at most; longer profiles are subsampled. */
    static final int MAX_SAMPLES = 1024;
    /** Strips across each edge, and the width of each strip. */
    private static final int STRIPS = 16;
    private static final int STRIP_WIDTH = 32;
    /** Running-mean length (in profile samples) smoothing what is left of the speckle. */
    private static final int SMOOTH = 9;

    private final Band i, q;
    private boolean directRead;

    private FadedEdges(Band i, Band q) {
        this.i = i;
        this.q = q;
        final ProductReader reader = i.getProductReader();
        directRead = reader != null && !(i instanceof VirtualBand) && !(q instanceof VirtualBand)
                && !(reader instanceof OperatorProductReader);
    }

    /**
     * Trims {left, right, top, bottom} in source pixels of the faded x-low, x-high, y-low and y-high edges of the
     * region of complex bands (i, q), measured inward from the region's boundary.
     *
     * @param noisePower thermal noise power in units of |pixel|², or NaN when not known
     */
    static int[] trims(Band i, Band q, ValidRegion region, double thresholdDb, double noisePower) {
        final FadedEdges f = new FadedEdges(i, q);
        final double dead = deadLevel(noisePower);
        final int[] x = f.edges(region, true, thresholdDb, dead);
        final int[] y = f.edges(region, false, thresholdDb, dead);
        return new int[]{x[0], x[1], y[0], y[1]};
    }

    /**
     * Trims of the low and high edge along x (alongX) or y. Strips of STRIP_WIDTH lines across the edge, each
     * profiled from the polygon boundary it meets; lines of a strip whose boundary lies further out than the strip's
     * start (a sheared boundary) begin that much into their own data, which the median offset adds back.
     */
    private int[] edges(ValidRegion region, boolean alongX, double thresholdDb, double deadLevel) {
        final int lines = alongX ? region.height() : region.width();
        int l0 = -1, l1 = -1;
        for (int k = 0; k < lines; k++) {
            if (start(region, alongX, k) <= end(region, alongX, k)) {
                l0 = l0 < 0 ? k : l0;
                l1 = k;
            }
        }
        if (l0 < 0 || l1 - l0 + 1 < 2 * STRIP_WIDTH) {
            return new int[2];
        }
        final int[] first = new int[STRIPS], lo = new int[STRIPS], hi = new int[STRIPS];
        final double[] offLo = new double[STRIPS * STRIP_WIDTH], offHi = new double[STRIPS * STRIP_WIDTH];
        int depth = Integer.MAX_VALUE;
        for (int s = 0; s < STRIPS; s++) {
            // strips spread over the middle 60% of the edge, away from the corners where both directions fade
            first[s] = l0 + stripStart(l1 - l0 + 1, s);
            int a = Integer.MIN_VALUE, b = Integer.MAX_VALUE;
            for (int k = 0; k < STRIP_WIDTH; k++) {
                a = Math.max(a, start(region, alongX, first[s] + k));
                b = Math.min(b, end(region, alongX, first[s] + k));
            }
            lo[s] = a;
            hi[s] = b;
            depth = Math.min(depth, (b - a + 1) / DEPTH_DIVISOR);
            for (int k = 0; k < STRIP_WIDTH; k++) {
                offLo[s * STRIP_WIDTH + k] = a - start(region, alongX, first[s] + k);
                offHi[s * STRIP_WIDTH + k] = end(region, alongX, first[s] + k) - b;
            }
        }
        if (depth < 4 * SMOOTH) {
            return new int[2];
        }
        final int step = (depth + MAX_SAMPLES - 1) / MAX_SAMPLES, n = depth / step;
        final int lanes = STRIPS * STRIP_WIDTH;
        final float[][] pLo = new float[n][lanes], pHi = new float[n][lanes];
        for (int s = 0; s < STRIPS; s++) {
            final int lane = s * STRIP_WIDTH;
            if (alongX) {
                for (int d = 0; d < n; d++) {
                    // one source column per sample: a SICD reader reads it as one SICD row segment
                    column(lo[s] + d * step, first[s], pLo[d], lane);
                    column(hi[s] - d * step, first[s], pHi[d], lane);
                }
            } else {
                rows(new Rectangle(first[s], lo[s], STRIP_WIDTH, n * step), step, pLo, lane, false);
                rows(new Rectangle(first[s], hi[s] - n * step + 1, STRIP_WIDTH, n * step), step, pHi, lane, true);
            }
        }
        return new int[]{trim(pLo, step, offLo, thresholdDb, deadLevel), trim(pHi, step, offHi, thresholdDb, deadLevel)};
    }

    private static int trim(float[][] profile, int step, double[] offsets, double thresholdDb, double deadLevel) {
        final int t = step * trimDistance(medians(profile), thresholdDb, deadLevel);
        return t == 0 ? 0 : t + (int) Math.round(median(offsets));
    }

    private static int start(ValidRegion r, boolean alongX, int line) {
        return alongX ? r.rowStart(line) : r.colStart(line);
    }

    private static int end(ValidRegion r, boolean alongX, int line) {
        return alongX ? r.rowEnd(line) : r.colEnd(line);
    }

    private static int stripStart(int size, int k) {
        final double f = 0.2 + 0.6 * k / (STRIPS - 1.0);
        return Math.min(size - STRIP_WIDTH, (int) (f * (size - STRIP_WIDTH)));
    }

    /** Power of source column x, rows y .. y + STRIP_WIDTH - 1, into out[lane ..]. */
    private void column(int x, int y, float[] out, int lane) {
        final Rectangle r = new Rectangle(x, y, 1, STRIP_WIDTH);
        final double[] si = read(i, r), sq = read(q, r);
        for (int k = 0; k < STRIP_WIDTH; k++) {
            out[lane + k] = (float) (si[k] * si[k] + sq[k] * sq[k]);
        }
    }

    /** Power of every step-th row of r (counted from the far end when fromFar) into profile[d][lane ..]. */
    private void rows(Rectangle r, int step, float[][] profile, int lane, boolean fromFar) {
        final double[] si = read(i, r), sq = read(q, r);
        for (int d = 0; d < profile.length; d++) {
            final int row = fromFar ? r.height - 1 - d * step : d * step;
            for (int k = 0; k < r.width; k++) {
                final int o = row * r.width + k;
                profile[d][lane + k] = (float) (si[o] * si[o] + sq[o] * sq[o]);
            }
        }
    }

    /** Median over the lanes at each distance; non-finite samples sort last and count as bright. */
    private static double[] medians(float[][] profile) {
        final double[] m = new double[profile.length];
        for (int d = 0; d < profile.length; d++) {
            final float[] v = profile[d].clone();
            Arrays.sort(v);
            m[d] = v[v.length / 2];
        }
        return m;
    }

    private static double median(double[] v) {
        final double[] c = v.clone();
        Arrays.sort(c);
        return c[c.length / 2];
    }

    /**
     * Samples of band b in rectangle r. Bands with a product reader are read straight from it: through the source
     * image, each thin strip would pull in whole image tiles, which for a SICD made the profile read a large part of
     * the image. After a failed direct read the rest goes through the source image.
     */
    private double[] read(Band b, Rectangle r) {
        final int n = r.width * r.height;
        final double[] out = new double[n];
        if (directRead) {
            final ProductData d = ProductData.createInstance(b.getDataType(), n);
            try {
                b.getProductReader().readBandRasterData(b, r.x, r.y, r.width, r.height, d, ProgressMonitor.NULL);
                for (int k = 0; k < n; k++) {
                    out[k] = d.getElemDoubleAt(k);
                }
                return out;
            } catch (IOException e) {
                directRead = false;
                SystemUtils.LOG.warning("Edge profile: reading " + b.getName() + " from its product reader failed ("
                        + e.getMessage() + "); reading through its image instead, which is slower");
            }
        }
        return b.getSourceImage().getData(r).getSamples(r.x, r.y, r.width, r.height, 0, out);
    }

    /** Power below which a profile is dead zone, given the thermal noise power (NaN when not known: NaN). */
    static double deadLevel(double noisePower) {
        return Double.isNaN(noisePower) ? Double.NaN : noisePower * Math.pow(10, -NOISE_MARGIN_DB / 10);
    }

    /** As {@link #trimDistance(double[], double, double)} without a noise level. */
    static int trimDistance(double[] power, double thresholdDb) {
        return trimDistance(power, thresholdDb, Double.NaN);
    }

    /**
     * Distance from the edge to trim, in profile samples, given the power {@code power[d]} at distance d along a
     * profile from the edge to the region centre: the first d that is out of the dead zone (power below
     * {@code deadLevel}, or {@link #DEAD_ZONE_DB_NO_NOISE} below the centre level when it is NaN) and where the
     * smoothed profile is within {@code thresholdDb} of the level just ahead of it (the upper quartile over the next
     * {@link #AHEAD} of the profile, which is the plateau once the window reaches it). Never into the centre zone.
     * Searching outward from the edge, so a dark feature further in does not extend the trim.
     */
    static int trimDistance(double[] power, double thresholdDb, double deadLevel) {
        final int n = power.length, centre = (int) (CENTRE_ZONE * n);
        final double[] s = smooth(power);
        final double gate = Double.isNaN(deadLevel)
                ? quantile(s, centre, n, 0.5) * Math.pow(10, -DEAD_ZONE_DB_NO_NOISE / 10) : deadLevel;
        final double f = Math.pow(10, -thresholdDb / 10);
        final int ahead = Math.max(SMOOTH, (int) (AHEAD * n));
        for (int d = 0; d < centre; d++) {
            if (s[d] >= gate && s[d] >= f * quantile(s, d, Math.min(n, d + ahead), 0.75)) {
                return d;
            }
        }
        return centre;
    }

    private static double quantile(double[] v, int from, int to, double q) {
        final double[] c = Arrays.copyOfRange(v, from, to);
        Arrays.sort(c);
        return c[(int) (q * (c.length - 1))];
    }

    /** Running mean of length SMOOTH, shortened at the ends. */
    private static double[] smooth(double[] p) {
        final int n = p.length, hw = SMOOTH / 2;
        final double[] cum = new double[n + 1];
        for (int k = 0; k < n; k++) {
            cum[k + 1] = cum[k] + p[k];
        }
        final double[] s = new double[n];
        for (int k = 0; k < n; k++) {
            final int a = Math.max(0, k - hw), b = Math.min(n, k + hw + 1);
            s[k] = (cum[b] - cum[a]) / (b - a);
        }
        return s;
    }
}
