/*
 * Copyright (C) 2026 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.fex.gpf.oceantools.bathymetry;

/**
 * Sparse samples sorted into square cells of the search radius, so that a query only looks at the samples of the
 * surrounding cells. Immutable, so that tiles can be interpolated concurrently.
 */
public final class SampleIndex {

    private final int[] sampleX;
    private final int[] sampleY;
    private final double searchRadius;
    private final double spacingX;
    private final double spacingY;
    private final double cellWidth;  // pixels, at least the search radius
    private final double cellHeight;
    private final int numCellsX;
    private final int numCellsY;
    private final int[] cellStart; // samples of cell c are order[cellStart[c]] to order[cellStart[c + 1] - 1]
    private final int[] order;

    private static final int MAX_CELLS_PER_AXIS = 2000;

    /** Square pixels, search radius in pixels. */
    public SampleIndex(final int width, final int height, final int[] sampleX, final int[] sampleY,
                       final double searchRadius) {
        this(width, height, sampleX, sampleY, 1.0, 1.0, searchRadius);
    }

    /**
     * @param width        raster width; all samples must be inside the raster
     * @param height       raster height
     * @param spacingX     pixel spacing in x, in the unit of the search radius
     * @param spacingY     pixel spacing in y
     * @param searchRadius samples farther away than this are ignored
     */
    public SampleIndex(final int width, final int height, final int[] sampleX, final int[] sampleY,
                       final double spacingX, final double spacingY, final double searchRadius) {
        if (sampleX.length != sampleY.length) {
            throw new IllegalArgumentException("sampleX and sampleY must have the same length");
        }
        if (!(searchRadius > 0.0)) {
            throw new IllegalArgumentException("searchRadius must be > 0");
        }
        this.sampleX = sampleX;
        this.sampleY = sampleY;
        this.searchRadius = searchRadius;
        this.spacingX = spacingX;
        this.spacingY = spacingY;
        this.cellWidth = Math.max(searchRadius / spacingX, Math.max(1.0, (double) width / MAX_CELLS_PER_AXIS));
        this.cellHeight = Math.max(searchRadius / spacingY, Math.max(1.0, (double) height / MAX_CELLS_PER_AXIS));
        this.numCellsX = cellX(width - 1) + 1;
        this.numCellsY = cellY(height - 1) + 1;

        cellStart = new int[numCellsX * numCellsY + 1];
        for (int i = 0; i < sampleX.length; i++) {
            cellStart[cellOf(i) + 1]++;
        }
        for (int c = 0; c < cellStart.length - 1; c++) {
            cellStart[c + 1] += cellStart[c];
        }
        order = new int[sampleX.length];
        final int[] next = cellStart.clone();
        for (int i = 0; i < sampleX.length; i++) {
            order[next[cellOf(i)]++] = i;
        }
    }

    private int cellX(final int x) {
        return (int) (x / cellWidth);
    }

    private int cellY(final int y) {
        return (int) (y / cellHeight);
    }

    private int cellOf(final int sample) {
        return cellY(sampleY[sample]) * numCellsX + cellX(sampleX[sample]);
    }

    /**
     * Inverse-distance-weighted values at a pixel, for several value sets given at the same samples.
     *
     * @param power  IDW power
     * @param values value sets, each with one value per sample
     * @param result receives one value per value set, NaN if there is no sample within the search radius
     */
    public void interpolate(final int x, final int y, final double power, final float[][] values,
                            final double[] result) {
        final double radius2 = searchRadius * searchRadius;
        double weightSum = 0.0;
        java.util.Arrays.fill(result, 0.0);

        for (int cy = Math.max(0, cellY(y) - 1); cy <= Math.min(numCellsY - 1, cellY(y) + 1); cy++) {
            for (int cx = Math.max(0, cellX(x) - 1); cx <= Math.min(numCellsX - 1, cellX(x) + 1); cx++) {
                final int c = cy * numCellsX + cx;
                for (int i = cellStart[c]; i < cellStart[c + 1]; i++) {
                    final int s = order[i];
                    final double dist2 = distance2(x, y, s);
                    if (dist2 > radius2) {
                        continue;
                    }
                    if (dist2 == 0.0) {
                        for (int v = 0; v < values.length; v++) {
                            result[v] = values[v][s];
                        }
                        return;
                    }
                    final double weight = power == 2.0 ? 1.0 / dist2 : Math.pow(dist2, -0.5 * power);
                    weightSum += weight;
                    for (int v = 0; v < values.length; v++) {
                        result[v] += weight * values[v][s];
                    }
                }
            }
        }
        for (int v = 0; v < values.length; v++) {
            result[v] = weightSum > 0.0 ? result[v] / weightSum : Double.NaN;
        }
    }

    /** The sample nearest to a pixel (the first one if several are equally near), or -1 if none is within the search radius. */
    public int findNearest(final int x, final int y) {
        double best = searchRadius * searchRadius;
        int nearest = -1;
        for (int cy = Math.max(0, cellY(y) - 1); cy <= Math.min(numCellsY - 1, cellY(y) + 1); cy++) {
            for (int cx = Math.max(0, cellX(x) - 1); cx <= Math.min(numCellsX - 1, cellX(x) + 1); cx++) {
                final int c = cy * numCellsX + cx;
                for (int i = cellStart[c]; i < cellStart[c + 1]; i++) {
                    final int s = order[i];
                    final double dist2 = distance2(x, y, s);
                    if (dist2 < best || (dist2 == best && (nearest < 0 || s < nearest))) {
                        best = dist2;
                        nearest = s;
                    }
                }
            }
        }
        return nearest;
    }

    private double distance2(final int x, final int y, final int sample) {
        final double dx = (x - sampleX[sample]) * spacingX;
        final double dy = (y - sampleY[sample]) * spacingY;
        return dx * dx + dy * dy;
    }
}
