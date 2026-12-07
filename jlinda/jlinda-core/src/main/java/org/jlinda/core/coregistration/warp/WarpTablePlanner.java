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

import org.esa.snap.core.datamodel.ProductData;

import javax.media.jai.InterpolationTable;
import javax.media.jai.Warp;
import java.awt.Rectangle;
import java.awt.image.RenderedImage;
import java.util.Arrays;
import java.util.function.Function;

/**
 * Builds a {@link WarpTile} for one target tile so that {@link WarpTableMath} reproduces the JAI warp
 * ({@code JAI.create("warp", ...)} with an {@code InterpolationTable} on a float-formatted source) bit for bit:
 * <ul>
 * <li>JAI computes each of its own tiles separately and calls {@code warp.warpRect} from the start of the
 * tile's row segment; {@code WarpAffine} and {@code WarpQuadratic} then add a step per pixel, so the float
 * bits of a position depend on where the segment starts. The planner splits each target row at the JAI
 * image's tile columns and calls {@code warpRect} from each segment's start.</li>
 * <li>Pixels outside the JAI image's bounds are left at 0 by {@code getData}: they get the position
 * {@link #OUTSIDE}, which fails the validity rule.</li>
 * </ul>
 */
public final class WarpTablePlanner {

    /** Position of a target pixel outside the JAI warp image's bounds (always background). */
    public static final float OUTSIDE = -1.0e9f;

    /**
     * System property: {@code true} makes the operators that use this planner compute their look-up-table warps
     * with JAI again (for comparisons).
     */
    public static final String USE_JAI_PROPERTY = "sar.warp.useJai";

    /** True unless {@value #USE_JAI_PROPERTY} is set. */
    public static boolean enabled() {
        return !Boolean.getBoolean(USE_JAI_PROPERTY);
    }

    /**
     * Source types for which {@link #castToFloat} gives the value JAI's {@code format} operation sees. Not INT8
     * (JAI reads the bytes unsigned), UINT32 (JAI reads them signed) or FLOAT64 (no float32 path): those must
     * stay on JAI to remain bit-identical.
     */
    public static boolean castsLikeJai(int productDataType) {
        switch (productDataType) {
            case ProductData.TYPE_UINT8:
            case ProductData.TYPE_INT16:
            case ProductData.TYPE_UINT16:
            case ProductData.TYPE_INT32:
            case ProductData.TYPE_FLOAT32:
                return true;
            default:
                return false;
        }
    }

    /** The first {@code n} samples cast to float, as JAI's {@code format} operation does for the types above. */
    public static float[] castToFloat(ProductData raw, int n) {
        final float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            out[i] = raw.getElemFloatAt(i);
        }
        return out;
    }

    private WarpTablePlanner() {
    }

    /**
     * @param warp          the warp the JAI path uses
     * @param jaiWarpImage  the JAI warp image the JAI path builds for this source band (only its bounds and
     *                      tile grid are used)
     * @param sourceBounds  the source image bounds
     * @param table         the interpolation table
     * @param target        the target tile
     * @param sourceReader  reads a box of the source band cast to float exactly as JAI's {@code format}
     *                      operation does (not called if no pixel is valid)
     * @throws IllegalArgumentException if the table is not square with the same padding and subsampling on
     *                                  both axes (SNAP's look-up tables always are)
     */
    public static WarpTile plan(Warp warp, RenderedImage jaiWarpImage, Rectangle sourceBounds,
                                InterpolationTable table, Rectangle target,
                                Function<Rectangle, float[]> sourceReader) {
        if (table.getHeight() != table.getWidth() || table.getTopPadding() != table.getLeftPadding()
            || table.getSubsampleBitsV() != table.getSubsampleBitsH()) {
            // the math indexes both axes with the horizontal width, padding and subsampling
            throw new IllegalArgumentException("plain-Java warp needs a square table with equal subsampling, got "
                                               + table.getWidth() + "x" + table.getHeight() + ", padding "
                                               + table.getLeftPadding() + "/" + table.getTopPadding()
                                               + ", subsample bits " + table.getSubsampleBitsH() + "/"
                                               + table.getSubsampleBitsV());
        }
        final int w = target.width;
        final int h = target.height;
        final float[] positions = new float[2 * w * h];
        Arrays.fill(positions, OUTSIDE);

        final int jMinX = jaiWarpImage.getMinX();
        final int jMaxX = jMinX + jaiWarpImage.getWidth();
        final int jMinY = jaiWarpImage.getMinY();
        final int jMaxY = jMinY + jaiWarpImage.getHeight();
        final int tileW = jaiWarpImage.getTileWidth();
        final int gridX = jaiWarpImage.getTileGridXOffset();

        final int a = Math.max(target.x, jMinX);
        final int b = Math.min(target.x + w, jMaxX);
        float[] buf = new float[0];
        if (a < b) {
            final int c0 = Math.floorDiv(a - gridX, tileW);
            final int c1 = Math.floorDiv(b - 1 - gridX, tileW);
            for (int row = 0; row < h; row++) {
                final int y = target.y + row;
                if (y < jMinY || y >= jMaxY) {
                    continue;
                }
                for (int c = c0; c <= c1; c++) {
                    final int segStart = Math.max(gridX + c * tileW, jMinX);
                    final int segEnd = Math.min(gridX + (c + 1) * tileW, jMaxX);
                    final int segW = segEnd - segStart;
                    if (buf.length < 2 * segW) {
                        buf = new float[2 * segW];
                    }
                    warp.warpRect(segStart, y, segW, 1, buf);
                    final int from = Math.max(segStart, a);
                    final int to = Math.min(segEnd, b);
                    System.arraycopy(buf, 2 * (from - segStart), positions, 2 * (row * w + from - target.x),
                                     2 * (to - from));
                }
            }
        }

        final int width = table.getWidth();
        final int lpad = table.getLeftPadding();
        final int tpad = table.getTopPadding();
        final int rpad = width - lpad - 1;
        final int bpad = width - tpad - 1;
        final int minX = sourceBounds.x;
        final int maxX = sourceBounds.x + sourceBounds.width;
        final int minY = sourceBounds.y;
        final int maxY = sourceBounds.y + sourceBounds.height;

        int bx0 = Integer.MAX_VALUE;
        int by0 = Integer.MAX_VALUE;
        int bx1 = Integer.MIN_VALUE;
        int by1 = Integer.MIN_VALUE;
        for (int i = 0; i < w * h; i++) {
            final int xi = WarpTableMath.jaiFloor(positions[2 * i]);
            final int yi = WarpTableMath.jaiFloor(positions[2 * i + 1]);
            if (xi < minX + lpad || xi >= maxX - rpad || yi < minY + tpad || yi >= maxY - bpad) {
                continue;
            }
            bx0 = Math.min(bx0, xi);
            bx1 = Math.max(bx1, xi);
            by0 = Math.min(by0, yi);
            by1 = Math.max(by1, yi);
        }

        final float[] source;
        final Rectangle box;
        if (bx0 > bx1) {
            source = new float[0];
            box = new Rectangle(0, 0, 0, 0);
        } else {
            // valid positions keep the whole window inside the source bounds, so no clipping is needed
            box = new Rectangle(bx0 - lpad, by0 - tpad, bx1 - bx0 + width, by1 - by0 + width);
            source = sourceReader.apply(box);
        }

        return new WarpTile(target.x, target.y, w, h, positions, source, box.x, box.y, box.width, box.height,
                            minX, maxX, minY, maxY, width, lpad, tpad, table.getSubsampleBitsH(),
                            table.getHorizontalTableDataFloat(), table.getVerticalTableDataFloat());
    }
}
