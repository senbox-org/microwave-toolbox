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

import java.awt.Rectangle;

/**
 * Knab-windowed sinc interpolation of complex samples with tabulated weights. The 2·hw weights of a tap set depend
 * only on the fractional sample position, so they are tabulated at {@link #PHASES} fractions per sample and linearly
 * interpolated in between (weight error ~1e-7): evaluating sin/cosh/sqrt per tap took ~75% of the reformat time.
 * Thread-safe; one instance per half-width.
 */
final class SincKernel {

    static final int PHASES = 2048;

    private final int hw;
    private final int taps;
    /** weights[p * taps + k] = knab(k - hw + 1 - p / PHASES), p = 0..PHASES */
    private final double[] weights;

    SincKernel(int halfWidth) {
        hw = halfWidth;
        taps = 2 * halfWidth;
        weights = new double[(PHASES + 1) * taps];
        for (int p = 0; p <= PHASES; p++) {
            final double frac = p / (double) PHASES;
            for (int k = 0; k < taps; k++) {
                weights[p * taps + k] = knab(k - hw + 1 - frac, hw);
            }
        }
    }

    /** Knab-windowed sinc. */
    static double knab(double x, int halfWidth) {
        final double ax = Math.abs(x);
        if (ax >= halfWidth) {
            return 0.0;
        }
        if (ax < 1e-12) {
            return 1.0;
        }
        final double px = Math.PI * x;
        final double r = x / halfWidth;
        return Math.sin(px) / px * Math.cosh(Math.PI * Math.sqrt(1.0 - r * r)) / Math.cosh(Math.PI);
    }

    /** Weights of the taps at offsets -hw+1 .. hw from floor(position), for fractional part {@code frac}, into w[off..]. */
    private void weightsAt(double frac, double[] w, int off) {
        final double f = frac * PHASES;
        final int p = Math.min((int) f, PHASES - 1);
        final double t = f - p;
        final int o0 = p * taps, o1 = o0 + taps;
        for (int k = 0; k < taps; k++) {
            w[off + k] = weights[o0 + k] + t * (weights[o1 + k] - weights[o0 + k]);
        }
    }

    /** Length of the scratch array {@link #interpolate(float[], float[], Rectangle, double, double, int, int, float[], double[])} needs. */
    int scratchLength() {
        return 2 * taps;
    }

    /**
     * Interpolates (si, sq), the samples of source rectangle {@code sr}, at source position (sx, sy); taps outside
     * {@code sr} are left out and the remaining weights renormalised. Zero outside the srcW x srcH image.
     */
    void interpolate(float[] si, float[] sq, Rectangle sr, double sx, double sy, int srcW, int srcH, float[] out) {
        interpolate(si, sq, sr, sx, sy, srcW, srcH, out, new double[scratchLength()]);
    }

    /** As above, with caller-owned scratch of length {@link #scratchLength()}, not shared between threads. */
    void interpolate(float[] si, float[] sq, Rectangle sr, double sx, double sy, int srcW, int srcH, float[] out,
                     double[] w) {
        out[0] = 0f;
        out[1] = 0f;
        if (!(sx >= 0 && sy >= 0 && sx <= srcW - 1 && sy <= srcH - 1)) {
            return;
        }
        final int ix = (int) sx, iy = (int) sy;   // floor: positions are non-negative here
        weightsAt(sx - ix, w, 0);       // x weights in w[0, taps), y weights in w[taps, 2 taps)
        weightsAt(sy - iy, w, taps);
        final int x0 = ix - hw + 1, y0 = iy - hw + 1;
        double accI = 0, accQ = 0, wSum = 0;
        if (x0 >= sr.x && y0 >= sr.y && x0 + taps <= sr.x + sr.width && y0 + taps <= sr.y + sr.height) {
            double sumX = 0;
            for (int a = 0; a < taps; a++) {
                sumX += w[a];
            }
            int rowOff = (y0 - sr.y) * sr.width + (x0 - sr.x);
            for (int b = 0; b < taps; b++, rowOff += sr.width) {
                double rowI = 0, rowQ = 0;
                for (int a = 0; a < taps; a++) {
                    rowI += w[a] * si[rowOff + a];
                    rowQ += w[a] * sq[rowOff + a];
                }
                final double wy = w[taps + b];
                accI += wy * rowI;
                accQ += wy * rowQ;
                wSum += wy * sumX;
            }
        } else {
            for (int b = 0; b < taps; b++) {
                final int y = y0 + b;
                if (y < sr.y || y >= sr.y + sr.height) {
                    continue;
                }
                final int rowOff = (y - sr.y) * sr.width;
                for (int a = 0; a < taps; a++) {
                    final int x = x0 + a;
                    if (x < sr.x || x >= sr.x + sr.width) {
                        continue;
                    }
                    final double wgt = w[a] * w[taps + b];
                    accI += wgt * si[rowOff + x - sr.x];
                    accQ += wgt * sq[rowOff + x - sr.x];
                    wSum += wgt;
                }
            }
        }
        if (wSum != 0) {
            out[0] = (float) (accI / wSum);
            out[1] = (float) (accQ / wSum);
        }
    }
}
