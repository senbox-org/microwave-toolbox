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
package eu.esa.sar.fex.gpf.water;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Two-threshold (hysteresis) multi-source BFS region growing over a
 * whole-scene float score surface, §2.3 of
 * {@code docs/Water-Extent-Mapping-Op-Spec.md}.
 * <p>
 * This is a separate, dedicated implementation rather than a reuse of
 * {@code eu.esa.sar.fex.gpf.RegionGrower}: that class is scoped to a single
 * tile and a single threshold (built for oil-slick clustering within a
 * tile), which would truncate flood regions at tile boundaries and cannot
 * express the seed/grow two-threshold scheme this operator needs. Operating
 * on a whole-scene array (not a {@code Tile}) also makes this class directly
 * unit-testable without any GPF scaffolding.
 */
public final class HysteresisRegionGrower {

    private HysteresisRegionGrower() {
    }

    /**
     * @param scores         row-major [height][width] score surface
     * @param width          raster width
     * @param height         raster height
     * @param seedThreshold  pixels at or above this value are seeds (must be &gt; growThreshold)
     * @param growThreshold  neighbours at or above this value are absorbed into a growing region
     * @param maxIterations  cap on the number of BFS layers grown outward from the seeds
     * @return row-major boolean mask, true where the pixel is in a grown region
     */
    public static boolean[] grow(final float[] scores, final int width, final int height,
                                  final double seedThreshold, final double growThreshold,
                                  final int maxIterations) {
        if (Double.isNaN(seedThreshold) || Double.isNaN(growThreshold)) {
            // Without this, "growThreshold >= seedThreshold" below is false for NaN either way
            // (all NaN comparisons are false in Java), silently passing a broken configuration
            // through to produce an all-false mask instead of raising.
            throw new IllegalArgumentException("seedThreshold/growThreshold must not be NaN");
        }
        if (growThreshold >= seedThreshold) {
            throw new IllegalArgumentException("growThreshold must be less than seedThreshold");
        }
        if (scores.length != width * height) {
            throw new IllegalArgumentException("scores.length (" + scores.length
                    + ") must equal width*height (" + (width * height) + ")");
        }

        final boolean[] inRegion = new boolean[scores.length];
        Deque<Integer> frontier = new ArrayDeque<>();

        for (int i = 0; i < scores.length; i++) {
            if (scores[i] >= seedThreshold) {
                inRegion[i] = true;
                frontier.add(i);
            }
        }

        final int[] dx = {-1, 0, 1, -1, 1, -1, 0, 1};
        final int[] dy = {-1, -1, -1, 0, 0, 1, 1, 1};

        int iteration = 0;
        while (!frontier.isEmpty() && iteration < maxIterations) {
            final Deque<Integer> nextFrontier = new ArrayDeque<>();
            for (final int idx : frontier) {
                final int x = idx % width;
                final int y = idx / width;
                for (int n = 0; n < 8; n++) {
                    final int nx = x + dx[n];
                    final int ny = y + dy[n];
                    if (nx < 0 || nx >= width || ny < 0 || ny >= height) {
                        continue;
                    }
                    final int nIdx = ny * width + nx;
                    if (!inRegion[nIdx] && scores[nIdx] >= growThreshold) {
                        inRegion[nIdx] = true;
                        nextFrontier.add(nIdx);
                    }
                }
            }
            frontier = nextFrontier;
            iteration++;
        }
        return inRegion;
    }
}
