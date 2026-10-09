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
package eu.esa.sar.fex.gpf.fire;

/**
 * Pure background-statistics-to-threshold computation, eq. 5 of
 * {@code docs/Burned-Area-Mapping-Op-Spec.md} §2.4 ({@code thresholdMode=autoKSigma}). Kept
 * separate from {@link BurnedAreaMappingOp} so it is independently unit-testable without any
 * GPF/Tile scaffolding.
 */
public final class BurnThresholdEstimator {

    private BurnThresholdEstimator() {
    }

    /** The background statistics and the two thresholds derived from them. */
    public static final class Thresholds {
        public final double backgroundMean;
        public final double backgroundStdDev;
        public final double seedThreshold;
        public final double growThreshold;

        private Thresholds(final double backgroundMean, final double backgroundStdDev,
                            final double seedThreshold, final double growThreshold) {
            this.backgroundMean = backgroundMean;
            this.backgroundStdDev = backgroundStdDev;
            this.seedThreshold = seedThreshold;
            this.growThreshold = growThreshold;
        }
    }

    /**
     * eq. 5: background mean/sample-stddev of {@code burnScore} over every valid, non-hotspot
     * pixel, then seed/grow thresholds at {@code kSigmaSeed}/{@code kSigmaGrow} standard
     * deviations above that mean. Hotspot pixels are excluded from the background statistics so
     * the fire signal itself doesn't inflate the mean/stddev it's being measured against.
     *
     * @param burnScore row-major whole-scene burn-index array
     * @param valid     row-major validity mask, same length as {@code burnScore}
     * @param hotspot   row-major hotspot mask, same length, or {@code null} if none supplied
     *                  (then every valid pixel contributes to the background)
     * @throws IllegalArgumentException if there are no valid, non-hotspot pixels to estimate from
     */
    public static Thresholds estimate(final double[] burnScore, final boolean[] valid, final boolean[] hotspot,
                                       final double kSigmaSeed, final double kSigmaGrow) {
        double sum = 0.0;
        int count = 0;
        for (int i = 0; i < burnScore.length; i++) {
            if (valid[i] && (hotspot == null || !hotspot[i])) {
                sum += burnScore[i];
                count++;
            }
        }
        if (count == 0) {
            throw new IllegalArgumentException(
                    "No valid, non-hotspot background pixels available to estimate a threshold from.");
        }
        final double mean = sum / count;

        double sumSq = 0.0;
        for (int i = 0; i < burnScore.length; i++) {
            if (valid[i] && (hotspot == null || !hotspot[i])) {
                final double d = burnScore[i] - mean;
                sumSq += d * d;
            }
        }
        final double stdDev = (count > 1) ? Math.sqrt(sumSq / (count - 1)) : 0.0;

        return new Thresholds(mean, stdDev, mean + kSigmaSeed * stdDev, mean + kSigmaGrow * stdDev);
    }
}
