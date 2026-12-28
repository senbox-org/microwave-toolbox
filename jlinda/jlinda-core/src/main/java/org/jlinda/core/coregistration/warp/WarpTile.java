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
 * One target tile of a warp with a look-up-table interpolation: the source position of every target pixel
 * (computed exactly as JAI does), the source box those positions read, the interpolation table, and the
 * output. Built by {@link WarpTablePlanner}, filled by {@link WarpTableMath#run(WarpTile)}.
 */
public final class WarpTile {

    private final int x0;
    private final int y0;
    private final int width;
    private final int height;
    private final float[] positions;
    private final float[] source;
    private final int srcX0;
    private final int srcY0;
    private final int srcW;
    private final int srcH;
    private final int minX;
    private final int maxX;
    private final int minY;
    private final int maxY;
    private final int tableWidth;
    private final int lpad;
    private final int tpad;
    private final int subsampleBits;
    private final float[] tableH;
    private final float[] tableV;
    private final float[] output;

    public WarpTile(int x0, int y0, int width, int height, float[] positions,
                    float[] source, int srcX0, int srcY0, int srcW, int srcH,
                    int minX, int maxX, int minY, int maxY,
                    int tableWidth, int lpad, int tpad, int subsampleBits, float[] tableH, float[] tableV) {
        this.x0 = x0;
        this.y0 = y0;
        this.width = width;
        this.height = height;
        this.positions = positions;
        this.source = source;
        this.srcX0 = srcX0;
        this.srcY0 = srcY0;
        this.srcW = srcW;
        this.srcH = srcH;
        this.minX = minX;
        this.maxX = maxX;
        this.minY = minY;
        this.maxY = maxY;
        this.tableWidth = tableWidth;
        this.lpad = lpad;
        this.tpad = tpad;
        this.subsampleBits = subsampleBits;
        this.tableH = tableH;
        this.tableV = tableV;
        this.output = new float[width * height];
    }

    public int x0() {
        return x0;
    }

    public int y0() {
        return y0;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    /** {@code 2 * width * height} floats, interleaved sx, sy, row-major. */
    public float[] positions() {
        return positions;
    }

    /** The source box, row-major {@code srcW * srcH}; empty when no target pixel reads the source. */
    public float[] source() {
        return source;
    }

    public int srcX0() {
        return srcX0;
    }

    public int srcY0() {
        return srcY0;
    }

    public int srcW() {
        return srcW;
    }

    public int srcH() {
        return srcH;
    }

    /** Source image bounds; max exclusive. */
    public int minX() {
        return minX;
    }

    public int maxX() {
        return maxX;
    }

    public int minY() {
        return minY;
    }

    public int maxY() {
        return maxY;
    }

    public int tableWidth() {
        return tableWidth;
    }

    public int lpad() {
        return lpad;
    }

    public int tpad() {
        return tpad;
    }

    public int subsampleBits() {
        return subsampleBits;
    }

    public float[] tableH() {
        return tableH;
    }

    public float[] tableV() {
        return tableV;
    }

    /** The warped tile, row-major {@code width * height}; zeros until {@link WarpTableMath#run} fills it. */
    public float[] output() {
        return output;
    }

    public int pixelCount() {
        return width * height;
    }
}
