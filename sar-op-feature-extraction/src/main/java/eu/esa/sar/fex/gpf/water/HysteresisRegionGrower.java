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

import java.util.Arrays;

/**
 * Two-threshold (hysteresis) region growing over a whole scene, §2.3 of
 * {@code docs/Water-Extent-Mapping-Op-Spec.md}.
 * <p>
 * The scene is a state map with one byte per pixel. {@code eu.esa.sar.fex.gpf.RegionGrower} is not used because it
 * works within one tile and with one threshold, which would cut regions at tile borders.
 */
public final class HysteresisRegionGrower {

    private HysteresisRegionGrower() {
    }

    /**
     * Grows regions outward from the seed pixels through 8-connected candidate pixels.
     *
     * @param states        row-major state per pixel; reached candidates are changed to {@code grownState}
     * @param width         raster width
     * @param height        raster height
     * @param seedState     state of the pixels to start from
     * @param candidateState state of the pixels that may be absorbed
     * @param grownState    state given to absorbed pixels (may equal {@code seedState})
     * @param maxIterations cap on the number of pixel layers grown outward from the seeds
     */
    public static void grow(final byte[] states, final int width, final int height, final byte seedState,
                            final byte candidateState, final byte grownState, final int maxIterations) {
        if (states.length != width * height) {
            throw new IllegalArgumentException("states.length (" + states.length
                    + ") must equal width*height (" + (width * height) + ")");
        }
        if (candidateState == seedState || candidateState == grownState) {
            throw new IllegalArgumentException("candidateState must differ from seedState and grownState");
        }

        if (maxIterations < 1) {
            return;
        }

        // First layer: directly from the seeds, so that only absorbed pixels are ever queued.
        IntQueue frontier = new IntQueue();
        for (int i = 0; i < states.length; i++) {
            if (states[i] == candidateState && hasNeighbour(states, width, height, i, seedState)) {
                frontier.add(i);
            }
        }
        for (int i = 0; i < frontier.size; i++) {
            states[frontier.values[i]] = grownState;
        }

        for (int iteration = 1; frontier.size > 0 && iteration < maxIterations; iteration++) {
            final IntQueue next = new IntQueue();
            for (int i = 0; i < frontier.size; i++) {
                final int x = frontier.values[i] % width;
                final int y = frontier.values[i] / width;
                for (int ny = Math.max(0, y - 1); ny <= Math.min(height - 1, y + 1); ny++) {
                    for (int nx = Math.max(0, x - 1); nx <= Math.min(width - 1, x + 1); nx++) {
                        final int index = ny * width + nx;
                        if (states[index] == candidateState) {
                            states[index] = grownState;
                            next.add(index);
                        }
                    }
                }
            }
            frontier = next;
        }
    }

    private static boolean hasNeighbour(final byte[] states, final int width, final int height, final int index,
                                        final byte state) {
        final int x = index % width;
        final int y = index / width;
        for (int ny = Math.max(0, y - 1); ny <= Math.min(height - 1, y + 1); ny++) {
            for (int nx = Math.max(0, x - 1); nx <= Math.min(width - 1, x + 1); nx++) {
                if (states[ny * width + nx] == state) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Convenience form for a score surface: seeds are at or above {@code seedThreshold}, candidates at or above
     * {@code growThreshold}. NaN scores are neither.
     *
     * @return row-major boolean mask, true where the pixel is in a grown region
     */
    public static boolean[] grow(final float[] scores, final int width, final int height,
                                 final double seedThreshold, final double growThreshold,
                                 final int maxIterations) {
        if (Double.isNaN(seedThreshold) || Double.isNaN(growThreshold)) {
            throw new IllegalArgumentException("seedThreshold/growThreshold must not be NaN");
        }
        if (growThreshold >= seedThreshold) {
            throw new IllegalArgumentException("growThreshold must be less than seedThreshold");
        }
        if (scores.length != width * height) {
            throw new IllegalArgumentException("scores.length (" + scores.length
                    + ") must equal width*height (" + (width * height) + ")");
        }

        final byte candidate = 1;
        final byte grown = 2;
        final byte[] states = new byte[scores.length];
        for (int i = 0; i < scores.length; i++) {
            states[i] = scores[i] >= seedThreshold ? grown : scores[i] >= growThreshold ? candidate : 0;
        }
        grow(states, width, height, grown, candidate, grown, maxIterations);

        final boolean[] inRegion = new boolean[scores.length];
        for (int i = 0; i < scores.length; i++) {
            inRegion[i] = states[i] == grown;
        }
        return inRegion;
    }

    private static final class IntQueue {
        private int[] values = new int[1024];
        private int size = 0;

        void add(final int value) {
            if (size == values.length) {
                values = Arrays.copyOf(values, (int) Math.min(Integer.MAX_VALUE - 8L, values.length * 2L));
            }
            values[size++] = value;
        }
    }
}
