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

import java.util.ArrayList;
import java.util.List;

/**
 * Source pixels that hold valid data: the SICD ValidData polygon (or the whole image), less a trim at each edge. The
 * polygon is kept as its extent along every source row and every source column, so a pixel test is four array
 * look-ups. A pixel is valid when it stays inside the polygon moved by the trim towards each edge: x - left and
 * x + right on its row, y - top and y + bottom on its column. For the convex polygons of SICD products that is the
 * polygon shrunk by each trim along its axis, following a sheared boundary.
 */
final class ValidRegion {

    private final int w, h;
    /** Polygon extent along source row y: x from xs[y] to xe[y]; along source column x: y from ys[x] to ye[x]. */
    private final int[] xs, xe, ys, ye;
    private final int left, right, top, bottom;

    private ValidRegion(int w, int h, int[] xs, int[] xe, int[] ys, int[] ye, int left, int right, int top, int bottom) {
        this.w = w;
        this.h = h;
        this.xs = xs;
        this.xe = xe;
        this.ys = ys;
        this.ye = ye;
        this.left = left;
        this.right = right;
        this.top = top;
        this.bottom = bottom;
    }

    static ValidRegion whole(int w, int h) {
        final int[] xs = new int[h], xe = new int[h], ys = new int[w], ye = new int[w];
        java.util.Arrays.fill(xe, w - 1);
        java.util.Arrays.fill(ye, h - 1);
        return new ValidRegion(w, h, xs, xe, ys, ye, 0, 0, 0, 0);
    }

    /** Region inside the polygon with vertices {x, y} in source pixel coordinates (pixel centres at integers). */
    static ValidRegion polygon(double[][] xy, int w, int h) {
        final int[] xs = new int[h], xe = new int[h], ys = new int[w], ye = new int[w];
        span(xy, 1, 0, h, w, xs, xe);
        span(xy, 0, 1, w, h, ys, ye);
        return new ValidRegion(w, h, xs, xe, ys, ye, 0, 0, 0, 0);
    }

    /**
     * For each line {@code coord[along] = k} (k = 0 .. lines-1): the integer extent [start, end] of the polygon in
     * {@code coord[across]}, clipped to [0, size - 1]; start > end where the line misses the polygon.
     */
    private static void span(double[][] xy, int along, int across, int lines, int size, int[] start, int[] end) {
        final int n = xy.length;
        for (int k = 0; k < lines; k++) {
            double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
            for (int e = 0; e < n; e++) {
                final double[] a = xy[e], b = xy[(e + 1) % n];
                final double a0 = a[along], b0 = b[along];
                if (k < Math.min(a0, b0) || k > Math.max(a0, b0)) {
                    continue;
                }
                if (a0 == b0) {
                    lo = Math.min(lo, Math.min(a[across], b[across]));
                    hi = Math.max(hi, Math.max(a[across], b[across]));
                } else {
                    final double c = a[across] + (k - a0) * (b[across] - a[across]) / (b0 - a0);
                    lo = Math.min(lo, c);
                    hi = Math.max(hi, c);
                }
            }
            start[k] = lo > hi ? size : Math.max(0, (int) Math.ceil(lo - 1e-9));
            end[k] = lo > hi ? -1 : Math.min(size - 1, (int) Math.floor(hi + 1e-9));
        }
    }

    /** This region less {@code left}, {@code right}, {@code top} and {@code bottom} pixels at the x-low, x-high, y-low and y-high edges. */
    ValidRegion trimmed(int left, int right, int top, int bottom) {
        return new ValidRegion(w, h, xs, xe, ys, ye, left, right, top, bottom);
    }

    int width() {
        return w;
    }

    int height() {
        return h;
    }

    /** Untrimmed polygon extent along source row y (start > end where the row misses it). */
    int rowStart(int y) {
        return xs[y];
    }

    int rowEnd(int y) {
        return xe[y];
    }

    /** Untrimmed polygon extent along source column x. */
    int colStart(int x) {
        return ys[x];
    }

    int colEnd(int x) {
        return ye[x];
    }

    boolean isWholeImage() {
        if (left != 0 || right != 0 || top != 0 || bottom != 0) {
            return false;
        }
        for (int y = 0; y < h; y++) {
            if (xs[y] != 0 || xe[y] != w - 1) {
                return false;
            }
        }
        for (int x = 0; x < w; x++) {
            if (ys[x] != 0 || ye[x] != h - 1) {
                return false;
            }
        }
        return true;
    }

    /** True when the source pixel nearest (x, y) holds valid data. */
    boolean contains(double x, double y) {
        if (!(x > -0.5 && x < w - 0.5 && y > -0.5 && y < h - 0.5)) {
            return false;
        }
        final int xi = (int) Math.floor(x + 0.5), yi = (int) Math.floor(y + 0.5);
        return xi - left >= xs[yi] && xi + right <= xe[yi] && yi - top >= ys[xi] && yi + bottom <= ye[xi];
    }

    /** True when no valid pixel is left (checked along 257 rows and columns, enough for SICD polygons). */
    boolean isEmpty() {
        return outline(256).isEmpty();
    }

    /**
     * Points on the boundary of the region: the first and last valid pixel of {@code n + 1} rows and of {@code n + 1}
     * columns spread over its extent, which bound everything the region maps to.
     */
    List<double[]> outline(int n) {
        int yLo = h, yHi = -1, xLo = w, xHi = -1;
        for (int x = 0; x < w; x++) {
            if (ys[x] <= ye[x]) {
                yLo = Math.min(yLo, ys[x] + top);
                yHi = Math.max(yHi, ye[x] - bottom);
            }
        }
        for (int y = 0; y < h; y++) {
            if (xs[y] <= xe[y]) {
                xLo = Math.min(xLo, xs[y] + left);
                xHi = Math.max(xHi, xe[y] - right);
            }
        }
        final List<double[]> pts = new ArrayList<>();
        for (int k = 0; k <= n && yLo <= yHi; k++) {
            final int y = yLo + (int) Math.round(k * (yHi - yLo) / (double) n);
            final int a = Math.max(0, xs[y] + left), b = Math.min(w - 1, xe[y] - right);
            for (int x = a; x <= b; x++) {
                if (contains(x, y)) {
                    pts.add(new double[]{x, y});
                    break;
                }
            }
            for (int x = b; x >= a; x--) {
                if (contains(x, y)) {
                    pts.add(new double[]{x, y});
                    break;
                }
            }
        }
        for (int k = 0; k <= n && xLo <= xHi; k++) {
            final int x = xLo + (int) Math.round(k * (xHi - xLo) / (double) n);
            final int a = Math.max(0, ys[x] + top), b = Math.min(h - 1, ye[x] - bottom);
            for (int y = a; y <= b; y++) {
                if (contains(x, y)) {
                    pts.add(new double[]{x, y});
                    break;
                }
            }
            for (int y = b; y >= a; y--) {
                if (contains(x, y)) {
                    pts.add(new double[]{x, y});
                    break;
                }
            }
        }
        return pts;
    }
}
