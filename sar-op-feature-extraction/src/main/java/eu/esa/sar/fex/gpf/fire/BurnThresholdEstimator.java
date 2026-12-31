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
 * Background statistics and the thresholds derived from them, eq. 5 of
 * {@code docs/Burned-Area-Mapping-Op-Spec.md} §2.4 ({@code thresholdMode=autoKSigma}).
 */
public final class BurnThresholdEstimator {

    private BurnThresholdEstimator() {
    }

    /** Running count, mean, variance and range. Partial results of several tiles can be merged. */
    public static final class Statistics {
        private long count = 0;
        private double mean = 0.0;
        private double sumSquaredDeviations = 0.0;
        private double min = Double.POSITIVE_INFINITY;
        private double max = Double.NEGATIVE_INFINITY;

        public void add(final double value) {
            count++;
            final double delta = value - mean;
            mean += delta / count;
            sumSquaredDeviations += delta * (value - mean);
            min = Math.min(min, value);
            max = Math.max(max, value);
        }

        public void merge(final Statistics other) {
            if (other.count == 0) {
                return;
            }
            if (count == 0) { // exact copy, the formulas below would round
                mean = other.mean;
                sumSquaredDeviations = other.sumSquaredDeviations;
                count = other.count;
                min = other.min;
                max = other.max;
                return;
            }
            final long total = count + other.count;
            final double delta = other.mean - mean;
            sumSquaredDeviations += other.sumSquaredDeviations + delta * delta * count * other.count / total;
            mean += delta * other.count / total;
            count = total;
            min = Math.min(min, other.min);
            max = Math.max(max, other.max);
        }

        public long getCount() {
            return count;
        }

        public double getMean() {
            return count > 0 ? mean : Double.NaN;
        }

        /** Sample standard deviation, exactly 0 if all values are equal. */
        public double getStdDev() {
            return count > 1 && max > min ? Math.sqrt(sumSquaredDeviations / (count - 1)) : 0.0;
        }

        public double getMin() {
            return min;
        }

        public double getMax() {
            return max;
        }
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
     * Seed/grow thresholds at {@code kSigmaSeed}/{@code kSigmaGrow} standard deviations above the background mean.
     *
     * @throws IllegalArgumentException if the statistics contain no pixels
     */
    public static Thresholds estimate(final Statistics background, final double kSigmaSeed, final double kSigmaGrow) {
        if (background.getCount() == 0) {
            throw new IllegalArgumentException(
                    "No valid, non-hotspot background pixels available to estimate a threshold from.");
        }
        final double mean = background.getMean();
        final double stdDev = background.getStdDev();
        return new Thresholds(mean, stdDev, mean + kSigmaSeed * stdDev, mean + kSigmaGrow * stdDev);
    }

    /**
     * As above, from arrays. Hotspot pixels are left out so that the fire signal does not inflate the statistics it
     * is measured against.
     *
     * @param hotspot hotspot mask, or {@code null} if none is supplied
     */
    public static Thresholds estimate(final double[] burnScore, final boolean[] valid, final boolean[] hotspot,
                                       final double kSigmaSeed, final double kSigmaGrow) {
        final Statistics background = new Statistics();
        for (int i = 0; i < burnScore.length; i++) {
            if (valid[i] && (hotspot == null || !hotspot[i])) {
                background.add(burnScore[i]);
            }
        }
        return estimate(background, kSigmaSeed, kSigmaGrow);
    }
}
