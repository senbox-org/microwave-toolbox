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
package org.jlinda.core.coregistration.warp;

/**
 * Plain-Java version of JAI's warp with an {@code InterpolationTable} (jai-core 1.1.4
 * {@code WarpGeneralOpImage.computeRectFloat} + {@code Interpolation.interpolate(float[][], float, float)}
 * with {@code InterpolationTable.interpolateH/V(float[], float)}), in the same order of float operations,
 * so its output is bit-identical to JAI's, without JAI's per-tile and per-pixel overhead.
 */
public final class WarpTableMath {

    private WarpTableMath() {
    }

    /** JAI's floor: note that it maps negative whole numbers one lower (JAI behaviour, kept). */
    static int jaiFloor(float f) {
        return f >= 0.0f ? (int) f : (int) f - 1;
    }

    /**
     * The warped value at source position {@code (sx, sy)}, or 0 (the background) when the window does not
     * fit inside the source image bounds {@code [minX, maxX) x [minY, maxY)}.
     */
    public static float warpPixel(float sx, float sy, float[] src, int srcX0, int srcY0, int srcW,
                                  int minX, int maxX, int minY, int maxY, int width, int lpad, int tpad,
                                  int subsampleBits, float[] tableH, float[] tableV) {
        final int xi = jaiFloor(sx);
        final int yi = jaiFloor(sy);
        final float xf = sx - (float) xi;
        final float yf = sy - (float) yi;
        final int rpad = width - lpad - 1;
        final int bpad = width - tpad - 1;
        if (xi < minX + lpad || xi >= maxX - rpad || yi < minY + tpad || yi >= maxY - bpad) {
            return 0.0f;
        }
        final int subsamples = 1 << subsampleBits;
        final int hOff = width * (int) (xf * (float) subsamples);
        final int vOff = width * (int) (yf * (float) subsamples);
        final int x = xi - lpad - srcX0;
        final int y = yi - tpad - srcY0;
        float sum = 0.0f;
        for (int k = 0; k < width; k++) {
            final int row = (y + k) * srcW + x;
            float h = 0.0f;
            for (int j = 0; j < width; j++) {
                h += tableH[hOff + j] * src[row + j];
            }
            sum += tableV[vOff + k] * h;
        }
        return sum;
    }

    /**
     * The magnitude at which float rounding of {@link #warpPixel} happens:
     * {@code S = sum_k |wV_k| * sum_j |wH_j * s_kj|}; 0 for a background pixel.
     */
    public static float scale(float sx, float sy, float[] src, int srcX0, int srcY0, int srcW,
                              int minX, int maxX, int minY, int maxY, int width, int lpad, int tpad,
                              int subsampleBits, float[] tableH, float[] tableV) {
        final int xi = jaiFloor(sx);
        final int yi = jaiFloor(sy);
        final float xf = sx - (float) xi;
        final float yf = sy - (float) yi;
        final int rpad = width - lpad - 1;
        final int bpad = width - tpad - 1;
        if (xi < minX + lpad || xi >= maxX - rpad || yi < minY + tpad || yi >= maxY - bpad) {
            return 0.0f;
        }
        final int subsamples = 1 << subsampleBits;
        final int hOff = width * (int) (xf * (float) subsamples);
        final int vOff = width * (int) (yf * (float) subsamples);
        final int x = xi - lpad - srcX0;
        final int y = yi - tpad - srcY0;
        double sum = 0.0;
        for (int k = 0; k < width; k++) {
            final int row = (y + k) * srcW + x;
            double h = 0.0;
            for (int j = 0; j < width; j++) {
                h += Math.abs((double) tableH[hOff + j] * src[row + j]);
            }
            sum += Math.abs((double) tableV[vOff + k]) * h;
        }
        return (float) sum;
    }

    /** Value of target pixel {@code i} (row-major) of the request. */
    public static float warpPixel(WarpTile r, int i) {
        return warpPixel(r.positions()[2 * i], r.positions()[2 * i + 1], r.source(), r.srcX0(), r.srcY0(),
                         r.srcW(), r.minX(), r.maxX(), r.minY(), r.maxY(), r.tableWidth(), r.lpad(), r.tpad(),
                         r.subsampleBits(), r.tableH(), r.tableV());
    }

    /** {@link #scale} of target pixel {@code i} (row-major) of the request. */
    public static float scale(WarpTile r, int i) {
        return scale(r.positions()[2 * i], r.positions()[2 * i + 1], r.source(), r.srcX0(), r.srcY0(),
                     r.srcW(), r.minX(), r.maxX(), r.minY(), r.maxY(), r.tableWidth(), r.lpad(), r.tpad(),
                     r.subsampleBits(), r.tableH(), r.tableV());
    }

    /** Fills {@code r.output()}: the whole tile. */
    public static void run(WarpTile r) {
        final float[] out = r.output();
        for (int i = 0; i < out.length; i++) {
            out[i] = warpPixel(r, i);
        }
    }
}
