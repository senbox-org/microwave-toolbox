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
import org.junit.Test;

import java.awt.Rectangle;
import java.util.Random;

import static org.junit.Assert.*;

public class TestSincKernel {

    /** Knab-windowed sinc, evaluated directly. */
    static double knab(double x, int hw) {
        final double ax = Math.abs(x);
        if (ax >= hw) {
            return 0.0;
        }
        if (ax < 1e-12) {
            return 1.0;
        }
        final double px = Math.PI * x, r = x / hw;
        return Math.sin(px) / px * Math.cosh(Math.PI * Math.sqrt(1.0 - r * r)) / Math.cosh(Math.PI);
    }

    /** Reference: windowed-sinc interpolation with directly evaluated weights, normalised over the taps inside sr. */
    static float[] reference(float[] si, float[] sq, Rectangle sr, double sx, double sy, int hw, int srcW, int srcH) {
        if (sx < 0 || sy < 0 || sx > srcW - 1 || sy > srcH - 1) {
            return new float[]{0, 0};
        }
        final int ix = (int) Math.floor(sx), iy = (int) Math.floor(sy);
        double accI = 0, accQ = 0, wSum = 0;
        for (int b = 0; b < 2 * hw; b++) {
            final int y = iy - hw + 1 + b;
            if (y < sr.y || y >= sr.y + sr.height) {
                continue;
            }
            for (int a = 0; a < 2 * hw; a++) {
                final int x = ix - hw + 1 + a;
                if (x < sr.x || x >= sr.x + sr.width) {
                    continue;
                }
                final double w = knab(x - sx, hw) * knab(y - sy, hw);
                final int idx = (y - sr.y) * sr.width + (x - sr.x);
                accI += w * si[idx];
                accQ += w * sq[idx];
                wSum += w;
            }
        }
        return wSum != 0 ? new float[]{(float) (accI / wSum), (float) (accQ / wSum)} : new float[]{0, 0};
    }

    /** The tabulated kernel reproduces direct evaluation inside the tile, at tile and image edges, and outside. */
    @Test
    @STTM("SNAP-4345")
    public void matchesDirectlyEvaluatedKnabInterpolation() {
        final Random rnd = new Random(4345);
        final int srcW = 60, srcH = 50;
        final Rectangle sr = new Rectangle(5, 3, 40, 35);   // source tile inside a 60 x 50 image
        final float[] si = new float[sr.width * sr.height], sq = new float[si.length];
        for (int k = 0; k < si.length; k++) {
            si[k] = (float) rnd.nextGaussian();
            sq[k] = (float) rnd.nextGaussian();
        }
        for (int hw : new int[]{3, 4, 6, 8}) {
            final SincKernel kernel = new SincKernel(hw);
            final float[] out = new float[2];
            double worst = 0;
            for (int n = 0; n < 5000; n++) {
                final double sx = sr.x - 3 + rnd.nextDouble() * (sr.width + 6);
                final double sy = sr.y - 3 + rnd.nextDouble() * (sr.height + 6);
                kernel.interpolate(si, sq, sr, sx, sy, srcW, srcH, out);
                final float[] ref = reference(si, sq, sr, sx, sy, hw, srcW, srcH);
                worst = Math.max(worst, Math.max(Math.abs(out[0] - ref[0]), Math.abs(out[1] - ref[1])));
            }
            assertTrue("half-width " + hw + ": worst deviation from direct evaluation " + worst, worst < 2e-3);
        }
    }

    /** Integer positions return the sample itself; positions outside the image return zero. */
    @Test
    @STTM("SNAP-4345")
    public void samplesAtIntegerPositionsAndZeroOutside() {
        final Rectangle sr = new Rectangle(0, 0, 20, 20);
        final float[] si = new float[400], sq = new float[400];
        for (int k = 0; k < 400; k++) {
            si[k] = k;
            sq[k] = -k;
        }
        final SincKernel kernel = new SincKernel(4);
        final float[] out = new float[2];
        kernel.interpolate(si, sq, sr, 7, 11, 20, 20, out);
        assertEquals(11 * 20 + 7, out[0], 1e-3);
        assertEquals(-(11 * 20 + 7), out[1], 1e-3);
        kernel.interpolate(si, sq, sr, -0.5, 4, 20, 20, out);
        assertEquals(0, out[0], 0);
        assertEquals(0, out[1], 0);
    }
}
