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
 * Inverse-distance-weighted interpolation of sparse tile-center estimates
 * onto the full-resolution AOI grid, §2.5 of
 * {@code docs/SAR-Bathymetry-Op-Spec.md}. Pure, GPF-free, directly
 * unit-testable.
 * <p>
 * Naive O(validPixels * numSamples): acceptable for v1 since the coastal
 * AOI and the sparse sample count are both expected to be modest (a
 * nearshore mask, not a full scene; one sample per surviving tile) - not
 * optimized with a spatial index. True kriging is explicitly out of scope
 * (spec §9).
 */
public final class IDWInterpolator {

    private IDWInterpolator() {
    }

    /**
     * @param width            raster width
     * @param height           raster height
     * @param sampleX          sample pixel x-coordinates
     * @param sampleY          sample pixel y-coordinates (same length as {@code sampleX})
     * @param sampleValue      sample values (same length)
     * @param outputMask       true where a pixel is inside the AOI and should be interpolated;
     *                         pixels outside it are left as NaN regardless of nearby samples
     * @param searchRadius     pixels; samples farther than this from a pixel are ignored
     * @param power            IDW power (spec default 2.0)
     * @return row-major array, NaN where outside {@code outputMask} or no sample was within
     *         {@code searchRadius}
     */
    public static float[] interpolate(final int width, final int height,
                                       final int[] sampleX, final int[] sampleY, final float[] sampleValue,
                                       final boolean[] outputMask, final double searchRadius, final double power) {
        if (sampleX.length != sampleY.length || sampleX.length != sampleValue.length) {
            throw new IllegalArgumentException("sampleX/sampleY/sampleValue must have the same length");
        }

        final float[] result = new float[width * height];
        java.util.Arrays.fill(result, Float.NaN);
        if (sampleX.length == 0) {
            return result;
        }

        final double searchRadius2 = searchRadius * searchRadius;

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                final int idx = y * width + x;
                if (!outputMask[idx]) {
                    continue;
                }

                double weightSum = 0.0;
                double weightedValueSum = 0.0;
                boolean exact = false;
                double exactValue = 0.0;

                for (int s = 0; s < sampleX.length; s++) {
                    final double dx = x - sampleX[s];
                    final double dy = y - sampleY[s];
                    final double dist2 = dx * dx + dy * dy;
                    if (dist2 > searchRadius2) {
                        continue;
                    }
                    if (dist2 < 1e-9) {
                        exact = true;
                        exactValue = sampleValue[s];
                        break;
                    }
                    final double w = 1.0 / Math.pow(dist2, power / 2.0);
                    weightSum += w;
                    weightedValueSum += w * sampleValue[s];
                }

                if (exact) {
                    result[idx] = (float) exactValue;
                } else if (weightSum > 0.0) {
                    result[idx] = (float) (weightedValueSum / weightSum);
                }
            }
        }
        return result;
    }

    /**
     * Nearest-sample "interpolation" — the spec's cheap fallback alternative to IDW. A dedicated
     * method rather than an extreme IDW power, since a very large power is an approximation with
     * its own numerical edge cases (huge exponents, tie-breaking by floating-point noise) where
     * a direct nearest-sample pick has none.
     */
    public static float[] interpolateNearest(final int width, final int height,
                                              final int[] sampleX, final int[] sampleY, final float[] sampleValue,
                                              final boolean[] outputMask, final double searchRadius) {
        if (sampleX.length != sampleY.length || sampleX.length != sampleValue.length) {
            throw new IllegalArgumentException("sampleX/sampleY/sampleValue must have the same length");
        }

        final float[] result = new float[width * height];
        java.util.Arrays.fill(result, Float.NaN);
        if (sampleX.length == 0) {
            return result;
        }

        final double searchRadius2 = searchRadius * searchRadius;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                final int idx = y * width + x;
                if (!outputMask[idx]) {
                    continue;
                }
                double bestDist2 = Double.POSITIVE_INFINITY;
                int bestSample = -1;
                for (int s = 0; s < sampleX.length; s++) {
                    final double dx = x - sampleX[s];
                    final double dy = y - sampleY[s];
                    final double dist2 = dx * dx + dy * dy;
                    if (dist2 <= searchRadius2 && dist2 < bestDist2) {
                        bestDist2 = dist2;
                        bestSample = s;
                    }
                }
                if (bestSample >= 0) {
                    result[idx] = sampleValue[bestSample];
                }
            }
        }
        return result;
    }
}
