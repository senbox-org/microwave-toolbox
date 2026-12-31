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
 * Water depth from the change of the whole swell spectrum between deep and shallow water, §2.3/2.4 of
 * {@code docs/SAR-Bathymetry-Op-Spec.md}. Immutable, so that tiles can be matched concurrently.
 * <p>
 * The spectrum of deep water in the same scene is transformed to what it would be at each depth. The depth whose
 * spectrum fits the local one best is the result.
 */
public final class SpectrumMatcher {

    public static final double GRAVITY = 9.81; // m/s^2

    /** Smallest depth that is tried, meters. */
    public static final double MIN_DEPTH = 3.0;

    /** A tile must hold this many of the longest waves. */
    public static final int MIN_WAVES_PER_TILE = 3;

    /** Fewer rings of wavenumbers cannot tell a depth from a contrast. */
    public static final int MIN_RINGS = 8;

    // Log-likelihood that the best depth must gain over a sea without swell. Speckle alone gains about 1.
    private static final double MIN_GAIN = 10.0;

    // A spread of ln(depth) above this means that the spectrum does not single out a depth.
    private static final double MAX_SPREAD = 0.7;

    // Share of the peak power that a tile spreads to longer waves, because it is only a few waves wide
    private static final double LEAKAGE = 0.25;

    private static final double SWELL_SECTOR = Math.toRadians(45.0);      // on both sides of the swell direction
    private static final double BACKGROUND_SECTOR = Math.toRadians(60.0); // farther away than this

    // brightness of the waves relative to deep water; wind and viewing angle change it
    private static final double[] CONTRASTS = {0.25, 0.35, 0.5, 0.7, 1.0, 1.4, 2.0, 2.8, 4.0};
    private static final double[] DEPTHS = createDepths();

    private final int size;          // of the spectra
    private final int[] ringOfBin;   // of the swell sector, index into the rings that are compared, -1: not used
    private final double[] weights;  // independent bins in each ring
    private final double weightSum;
    private final double[][] weightOverModel; // [depth * contrasts + contrast][ring]
    private final double[] logModel;          // sum over the rings of weight * log(model)
    private final double[] weightOverBackground; // the model without swell
    private final double logBackground;

    /** Number of rings of wavenumbers that a tile can tell apart in a range of wavelengths. */
    public static int countRings(final double tileSize, final double minWavelength, final double maxWavelength) {
        return (int) (tileSize / minWavelength) - (int) Math.ceil(tileSize / maxWavelength) + 1;
    }

    /** The result for one spectrum. */
    public static final class Match {
        /** Meters. Values beyond the validity range of the method only mean "deep". */
        public final double depth;
        /** 0.5 to 1: how sharply the spectrum singles out this depth. */
        public final double quality;
        /** How much better the best depth explains the spectrum than no swell at all, as a log-likelihood. */
        final double gain;

        private Match(final double depth, final double quality, final double gain) {
            this.depth = depth;
            this.quality = quality;
            this.gain = gain;
        }
    }

    /**
     * @param deepSpectrum  mean of the normalized spectra of deep water, see {@link SpectralEstimator#normalizedSpectrum}
     * @param tileSize      meters, of the tiles before padding
     * @param peak          the swell in deep water
     * @param minWavelength meters, at least two pixels
     * @param maxWavelength meters, at most tileSize / {@link #MIN_WAVES_PER_TILE}
     */
    public SpectrumMatcher(final double[][] deepSpectrum, final double pixelSpacingX, final double pixelSpacingY,
                           final double tileSize, final SpectralEstimator.Peak peak,
                           final double minWavelength, final double maxWavelength) {
        final double direction = peak.direction;
        size = deepSpectrum.length;
        final double ringWidth = 2.0 * Math.PI / tileSize; // the resolution of a tile
        final int first = (int) Math.ceil(tileSize / maxWavelength);
        final int last = (int) (tileSize / minWavelength);
        if (countRings(tileSize, minWavelength, maxWavelength) < MIN_RINGS) {
            throw new IllegalArgumentException("the wavelength range is too narrow for the tile size");
        }

        // the rings from MIN_WAVES_PER_TILE on: the template reaches to longer waves than those that are compared
        final double[] swell = new double[last + 1];
        final double[] background = new double[last + 1];
        final int[] swellCount = new int[last + 1];
        final int[] backgroundCount = new int[last + 1];
        ringOfBin = new int[size * size];
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                ringOfBin[r * size + c] = -1;
                final int ring = (int) Math.round(
                        SpectralEstimator.wavenumberAt(r, c, size, pixelSpacingX, pixelSpacingY) / ringWidth);
                if (ring < MIN_WAVES_PER_TILE || ring > last) {
                    continue;
                }
                final double angle = Math.atan2((r - size / 2) / pixelSpacingY, (c - size / 2) / pixelSpacingX);
                final double turn = Math.abs(Math.IEEEremainder(angle - direction, Math.PI));
                if (turn <= SWELL_SECTOR) {
                    swell[ring] += deepSpectrum[r][c];
                    swellCount[ring]++;
                    ringOfBin[r * size + c] = ring - first; // negative for the longer waves
                } else if (turn >= BACKGROUND_SECTOR) {
                    background[ring] += deepSpectrum[r][c];
                    backgroundCount[ring]++;
                }
            }
        }
        final double[] template = new double[last + 1];
        int strongest = MIN_WAVES_PER_TILE;
        for (int ring = MIN_WAVES_PER_TILE; ring <= last; ring++) {
            background[ring] /= Math.max(1, backgroundCount[ring]);
            template[ring] = Math.max(0.0, swell[ring] / Math.max(1, swellCount[ring]) - background[ring]);
            strongest = template[ring] > template[strongest] ? ring : strongest;
        }
        // the direction comes from the swell in the range, but still longer swell may be the strongest
        final double peakRing = peak.beyondRange ? strongest : peak.wavenumber / ringWidth;
        limitLongWaves(template, peakRing);

        // padding gives more bins but no more information, and each bin has a twin in the opposite direction
        final double independent = 0.5 * tileSize / (size * pixelSpacingX) * tileSize / (size * pixelSpacingY);
        weights = new double[last - first + 1];
        double sum = 0.0;
        for (int i = 0; i < weights.length; i++) {
            weights[i] = independent * swellCount[first + i];
            sum += weights[i];
        }
        weightSum = sum;

        weightOverModel = new double[DEPTHS.length * CONTRASTS.length][weights.length];
        logModel = new double[weightOverModel.length];
        weightOverBackground = new double[weights.length];
        double logSum = 0.0;
        for (int i = 0; i < weights.length; i++) {
            final double model = Math.max(background[first + i], Double.MIN_NORMAL);
            weightOverBackground[i] = weights[i] / model;
            logSum += weights[i] * Math.log(model);
        }
        logBackground = logSum;
        for (int d = 0; d < DEPTHS.length; d++) {
            for (int i = 0; i < weights.length; i++) {
                final double predicted = predict(template, peakRing, ringWidth, (first + i) * ringWidth, DEPTHS[d]);
                for (int a = 0; a < CONTRASTS.length; a++) {
                    final int m = d * CONTRASTS.length + a;
                    final double model = Math.max(CONTRASTS[a] * predicted + background[first + i], Double.MIN_NORMAL);
                    weightOverModel[m][i] = weights[i] / model;
                    logModel[m] += weights[i] * Math.log(model);
                }
            }
        }
    }

    /**
     * Swell has hardly any waves longer than its peak. Stronger ones in the image are something else, such as wind
     * streaks, and do not change with the depth like waves. On the longest ring, the background may also hide the swell.
     */
    static void limitLongWaves(final double[] template, final double peakRing) {
        final int below = (int) Math.min(peakRing, template.length - 1);
        final double peakPower = interpolate(template, Math.min(peakRing, template.length - 1));
        for (int ring = MIN_WAVES_PER_TILE; ring <= below; ring++) {
            template[ring] = Math.min(template[ring], peakPower * (longWaveShape(ring, peakRing) + LEAKAGE));
        }
        template[MIN_WAVES_PER_TILE] = Math.max(template[MIN_WAVES_PER_TILE],
                peakPower * longWaveShape(MIN_WAVES_PER_TILE, peakRing));
    }

    /** Power of waves longer than the peak, relative to the peak: the low-frequency side of the JONSWAP spectrum. */
    private static double longWaveShape(final double ring, final double peakRing) {
        final double ratio = peakRing / Math.max(ring, 1e-3); // the square of the ratio of the frequencies
        return Math.min(1.0, Math.exp(-1.25 * (ratio * ratio - 1.0)));
    }

    private static double interpolate(final double[] values, final double position) {
        final int i = (int) position;
        return i + 1 < values.length ? values[i] + (position - i) * (values[i + 1] - values[i]) : values[values.length - 1];
    }

    /**
     * Power density of the swell image at wavenumber k in water of the given depth. A wave keeps its period, so it was
     * the wave k*tanh(k*depth) in deep water. The changes of its height, of its slope and of the area in the wavenumber
     * plane multiply to 1/tanh(k*depth), see §2.3 of the specification.
     *
     * @param template power density in deep water for whole multiples of the ring width
     * @param peakRing of the swell in deep water, in ring widths
     */
    static double predict(final double[] template, final double peakRing, final double ringWidth, final double k,
                          final double depth) {
        final double tanh = Math.tanh(k * depth);
        final double position = k * tanh / ringWidth;
        // A tile is too small to measure the longest waves. The shape of a swell spectrum continues the template there.
        final double deepPower = position >= MIN_WAVES_PER_TILE ? interpolate(template, position)
                : template[MIN_WAVES_PER_TILE] * longWaveShape(position, peakRing) / longWaveShape(MIN_WAVES_PER_TILE, peakRing);
        return deepPower / tanh;
    }

    /** The mean power in the swell sector for each ring of wavenumbers. Only these are needed for {@link #match}. */
    public float[] reduce(final double[][] spectrum) {
        final double[] sums = new double[weights.length];
        final int[] counts = new int[weights.length];
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                final int ring = ringOfBin[r * size + c];
                if (ring >= 0) {
                    sums[ring] += spectrum[r][c];
                    counts[ring]++;
                }
            }
        }
        final float[] result = new float[sums.length];
        for (int i = 0; i < result.length; i++) {
            result[i] = (float) (sums[i] / Math.max(1, counts[i]));
        }
        return result;
    }

    /**
     * The best depth for a reduced spectrum, or the mean of several. Its total power has no influence.
     *
     * @return null if the spectrum shows no swell, does not single out a depth, or fits best at {@link #MIN_DEPTH},
     * where the water may be of any smaller depth
     */
    public Match match(final float[] reduced) {
        final double[] logLikelihood = new double[DEPTHS.length];
        int best = 0;
        for (int d = 0; d < DEPTHS.length; d++) {
            logLikelihood[d] = Double.NEGATIVE_INFINITY;
            for (int m = d * CONTRASTS.length; m < (d + 1) * CONTRASTS.length; m++) {
                logLikelihood[d] = Math.max(logLikelihood[d], logLikelihood(reduced, weightOverModel[m], logModel[m]));
            }
            if (logLikelihood[d] > logLikelihood[best]) {
                best = d;
            }
        }
        final double gain = logLikelihood[best] - logLikelihood(reduced, weightOverBackground, logBackground);
        if (best == 0 || !(gain >= MIN_GAIN) || Double.isInfinite(gain)) { // also if a value is NaN
            return null;
        }
        final double spread = spread(logLikelihood, logLikelihood[best]);
        return spread <= MAX_SPREAD ? new Match(DEPTHS[best], Math.exp(-spread), gain) : null;
    }

    /** For the best scale of the model. */
    private double logLikelihood(final float[] reduced, final double[] weightOverModel, final double logModel) {
        double ratio = 0.0;
        for (int i = 0; i < reduced.length; i++) {
            ratio += reduced[i] * weightOverModel[i];
        }
        return -weightSum * Math.log(ratio / weightSum) - logModel;
    }

    /** Standard deviation of the logarithm of the depth, weighted by the likelihood. */
    private static double spread(final double[] logLikelihood, final double maximum) {
        double sum = 0.0, sumLog = 0.0, sumLog2 = 0.0;
        for (int d = 0; d < DEPTHS.length; d++) {
            final double step = 0.5 * (DEPTHS[Math.min(d + 1, DEPTHS.length - 1)] - DEPTHS[Math.max(d - 1, 0)]);
            final double weight = step * Math.exp(logLikelihood[d] - maximum);
            final double log = Math.log(DEPTHS[d]);
            sum += weight;
            sumLog += weight * log;
            sumLog2 += weight * log * log;
        }
        final double mean = sumLog / sum;
        return Math.sqrt(Math.max(0.0, sumLog2 / sum - mean * mean));
    }

    private static double[] createDepths() {
        final java.util.stream.DoubleStream.Builder depths = java.util.stream.DoubleStream.builder();
        for (double d = MIN_DEPTH; d < 30.0; d += 0.5) {
            depths.add(d);
        }
        for (double d = 30.0; d < 60.0; d += 1.0) {
            depths.add(d);
        }
        for (double d = 60.0; d < 130.0; d += 4.0) {
            depths.add(d);
        }
        return depths.add(150.0).add(200.0).add(300.0).add(1000.0).build().toArray();
    }
}
