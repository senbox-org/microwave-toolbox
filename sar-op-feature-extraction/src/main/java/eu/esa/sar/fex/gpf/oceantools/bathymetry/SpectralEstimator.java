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

import edu.emory.mathcs.jtransforms.fft.DoubleFFT_1D;

/**
 * Per-tile dominant-swell wavenumber/direction estimation, §2.1/2.2 of
 * {@code docs/SAR-Bathymetry-Op-Spec.md}. Pure, GPF-free, directly
 * unit-testable.
 * <p>
 * The 2-D FFT (two passes of a 1-D FFT, interleaved-complex-array
 * convention, fftshift to center the zero-frequency bin) follows the same
 * proven pattern {@code WindFieldEstimationOp.perform2DFFT} already uses in
 * this module — re-implemented here rather than called directly, since this
 * class's downstream processing (azimuth-cutoff compensation, annulus peak
 * search, an SNR-style quality metric) is specific to bathymetry and
 * unrelated to that operator's own direction-via-quadratic-fit approach.
 */
public final class SpectralEstimator {

    // Caps the Gaussian boost at LARGE |k_azimuth| (the Gaussian grows without bound as ky increases;
    // near k_azimuth -> 0 it is ~1, i.e. no boost at all). Note this cap does not by itself prevent a
    // noise-driven peak at high ky from winning the search - see the raw-vs-compensated-power split
    // in findDominantWave, which scores confidence on raw (uncompensated) power for exactly that reason.
    private static final double MAX_AZIMUTH_COMPENSATION = 100.0;

    private SpectralEstimator() {
    }

    /** The dominant-wave estimate for one tile, or an explicit "nothing usable found" flag. */
    public static final class PeakResult {
        public final double wavenumber;  // k = 2*pi/wavelength, 1/m
        public final double direction;   // radians, atan2(ky, kx)
        public final double quality;     // [0,1], peak-to-background ratio, not a calibrated probability
        public final boolean valid;

        private PeakResult(final double wavenumber, final double direction, final double quality,
                            final boolean valid) {
            this.wavenumber = wavenumber;
            this.direction = direction;
            this.quality = quality;
            this.valid = valid;
        }

        static PeakResult of(final double wavenumber, final double direction, final double quality) {
            return new PeakResult(wavenumber, direction, quality, true);
        }

        static PeakResult invalid() {
            return new PeakResult(Double.NaN, Double.NaN, 0.0, false);
        }
    }

    /**
     * Finds the dominant ocean-swell wavenumber/direction in one square tile, treating every pixel
     * as valid. Prefer {@link #findDominantWave(double[][], boolean[][], double, double, double,
     * double, double)} when the tile may contain invalid/no-data samples (e.g. a tile straddling a
     * coastal mask boundary) - without a validity mask, an invalid sample's raw value (commonly a
     * no-data fill such as 0) pollutes the tile mean and is windowed/FFT'd like real data.
     *
     * @param tile                   square pixel intensity array, {@code tile[y][x]}; any size
     *                               (padded internally to the next power of two for FFT efficiency,
     *                               per §2.1 — zero-padding only changes spectral resolution, not the
     *                               peak location, so this is safe for peak-picking)
     * @param pixelSpacingX          meters/pixel in x
     * @param pixelSpacingY          meters/pixel in y
     * @param minWavelength          meters, lower bound of the search annulus
     * @param maxWavelength          meters, upper bound of the search annulus
     * @param azimuthCutoffWavelength meters; a simplified, fixed (not per-scene-estimated) Gaussian
     *                               azimuth-cutoff compensation per Kerbaol, Chapron & Vachon (1998) -
     *                               boosts high-azimuth-wavenumber power that SAR imaging smears via
     *                               velocity bunching, so a dominant wave traveling near the azimuth
     *                               direction isn't missed. {@code <= 0} disables compensation entirely.
     */
    public static PeakResult findDominantWave(final double[][] tile, final double pixelSpacingX,
                                               final double pixelSpacingY, final double minWavelength,
                                               final double maxWavelength, final double azimuthCutoffWavelength) {
        return findDominantWave(tile, null, pixelSpacingX, pixelSpacingY, minWavelength, maxWavelength,
                azimuthCutoffWavelength);
    }

    /**
     * As {@link #findDominantWave(double[][], double, double, double, double, double)}, but with an
     * explicit per-pixel validity mask: an invalid sample contributes to neither the tile mean nor
     * the windowed signal (it is zero-filled post-detrend, the neutral "no deviation from the mean"
     * value), instead of letting its raw value - often a no-data fill such as 0 - create a spurious
     * internal step at a mask boundary that a Hann window (which only tapers the tile's outer edge)
     * cannot suppress.
     *
     * @param valid per-pixel validity, same shape as {@code tile}, or {@code null} to treat every
     *              pixel as valid
     */
    public static PeakResult findDominantWave(final double[][] tile, final boolean[][] valid,
                                               final double pixelSpacingX, final double pixelSpacingY,
                                               final double minWavelength, final double maxWavelength,
                                               final double azimuthCutoffWavelength) {
        final int n = nextPowerOfTwo(Math.max(tile.length, tile.length > 0 ? tile[0].length : 0));
        if (n < 8) {
            return PeakResult.invalid(); // tile too small to say anything meaningful
        }

        final double[][] padded = detrendWindowAndPad(tile, valid, n);
        final double[][] rawPower = powerSpectrum(padded, n);
        final double[][] compensatedPower = copyOf(rawPower, n);
        applyAzimuthCutoffCompensation(compensatedPower, n, pixelSpacingY, azimuthCutoffWavelength);

        final double kMin = 2.0 * Math.PI / maxWavelength;
        final double kMax = 2.0 * Math.PI / minWavelength;

        int bestR = -1, bestC = -1;
        double bestCompensatedPower = -1.0;
        double sumRawInAnnulus = 0.0;
        int countInAnnulus = 0;
        final int half = n / 2;

        for (int r = 0; r < n; r++) {
            final double ky = 2.0 * Math.PI * (r - half) / (n * pixelSpacingY);
            for (int c = 0; c < n; c++) {
                final double kx = 2.0 * Math.PI * (c - half) / (n * pixelSpacingX);
                final double k = Math.sqrt(kx * kx + ky * ky);
                if (k < kMin || k > kMax) {
                    continue;
                }
                sumRawInAnnulus += rawPower[r][c];
                countInAnnulus++;
                // Peak LOCATION is chosen on compensated power (restoring real signal the azimuth
                // MTF suppressed), but CONFIDENCE (below) is scored on raw power only - compensation
                // can amplify noise exactly as much as a real signal at the same wavenumber, so a
                // compensation-only quality score would be fooled by amplified noise into reporting
                // high confidence for what might be an edge artifact (see class javadoc).
                if (compensatedPower[r][c] > bestCompensatedPower) {
                    bestCompensatedPower = compensatedPower[r][c];
                    bestR = r;
                    bestC = c;
                }
            }
        }

        if (bestR < 0 || countInAnnulus < 2) {
            return PeakResult.invalid(); // annulus empty or degenerate for this tile size/spacing
        }

        final double bestPowerRaw = rawPower[bestR][bestC];
        final double meanBackgroundRaw = (sumRawInAnnulus - bestPowerRaw) / (countInAnnulus - 1);
        final double quality = (bestPowerRaw > 0.0)
                ? Math.max(0.0, Math.min(1.0, 1.0 - meanBackgroundRaw / bestPowerRaw))
                : 0.0;

        final double kxPeak = 2.0 * Math.PI * (bestC - half) / (n * pixelSpacingX);
        final double kyPeak = 2.0 * Math.PI * (bestR - half) / (n * pixelSpacingY);
        final double kPeak = Math.sqrt(kxPeak * kxPeak + kyPeak * kyPeak);

        return PeakResult.of(kPeak, Math.atan2(kyPeak, kxPeak), quality);
    }

    private static double[][] copyOf(final double[][] source, final int n) {
        final double[][] copy = new double[n][];
        for (int r = 0; r < n; r++) {
            copy[r] = source[r].clone();
        }
        return copy;
    }

    /**
     * Pads to n x n (zero fill), subtracts the tile mean computed over valid pixels only, and
     * applies a 2-D Hanning window; an invalid pixel (per {@code valid}, or none if {@code null})
     * is forced to exactly 0 post-detrend rather than windowing its raw (often no-data-fill) value.
     */
    private static double[][] detrendWindowAndPad(final double[][] tile, final boolean[][] valid, final int n) {
        final int h = tile.length;
        final int w = (h > 0) ? tile[0].length : 0;

        double sum = 0.0;
        int count = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (valid == null || valid[y][x]) {
                    sum += tile[y][x];
                    count++;
                }
            }
        }
        final double mean = (count > 0) ? sum / count : 0.0;

        final double[][] result = new double[n][n];
        for (int y = 0; y < h; y++) {
            final double wy = hann(y, h);
            for (int x = 0; x < w; x++) {
                if (valid == null || valid[y][x]) {
                    result[y][x] = (tile[y][x] - mean) * wy * hann(x, w);
                }
            }
        }
        return result;
    }

    private static double hann(final int i, final int size) {
        if (size <= 1) {
            return 1.0;
        }
        return 0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / (size - 1));
    }

    /** Two-pass separable 2-D FFT (interleaved-complex-array convention) -> fftshifted power spectrum. */
    private static double[][] powerSpectrum(final double[][] padded, final int n) {
        final double[][] real = new double[n][n];
        final double[][] imag = new double[n][n];

        final DoubleFFT_1D rowFft = new DoubleFFT_1D(n);
        final double[] rowBuf = new double[2 * n];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                rowBuf[2 * x] = padded[y][x];
                rowBuf[2 * x + 1] = 0.0;
            }
            rowFft.complexForward(rowBuf);
            for (int x = 0; x < n; x++) {
                real[y][x] = rowBuf[2 * x];
                imag[y][x] = rowBuf[2 * x + 1];
            }
        }

        final DoubleFFT_1D colFft = new DoubleFFT_1D(n);
        final double[] colBuf = new double[2 * n];
        for (int x = 0; x < n; x++) {
            for (int y = 0; y < n; y++) {
                colBuf[2 * y] = real[y][x];
                colBuf[2 * y + 1] = imag[y][x];
            }
            colFft.complexForward(colBuf);
            for (int y = 0; y < n; y++) {
                real[y][x] = colBuf[2 * y];
                imag[y][x] = colBuf[2 * y + 1];
            }
        }

        // fftshift: move the zero-frequency bin to the center, same convention as
        // WindFieldEstimationOp.perform2DFFT, so index n/2 is DC in both dimensions.
        final double[][] power = new double[n][n];
        final int half = n / 2;
        final int firstHalf = n - half;
        for (int y = 0; y < n; y++) {
            final int ry = (y < firstHalf) ? y + half : y - firstHalf;
            for (int x = 0; x < n; x++) {
                final int rx = (x < firstHalf) ? x + half : x - firstHalf;
                power[ry][rx] = real[y][x] * real[y][x] + imag[y][x] * imag[y][x];
            }
        }
        return power;
    }

    /**
     * Simplified, fixed Gaussian azimuth-cutoff compensation (Kerbaol, Chapron & Vachon, 1998):
     * boosts power at high azimuth wavenumber {@code ky} by the inverse of the Gaussian MTF the
     * velocity-bunching smearing mechanism imposes. This is a per-scene-FIXED approximation
     * ({@code azimuthCutoffWavelength} is a user parameter, not estimated from the data) - a
     * documented v1 simplification, not a full per-scene cutoff estimation.
     */
    private static void applyAzimuthCutoffCompensation(final double[][] power, final int n,
                                                         final double pixelSpacingY,
                                                         final double azimuthCutoffWavelength) {
        if (!(azimuthCutoffWavelength > 0.0)) {
            return;
        }
        final double beta = azimuthCutoffWavelength / (2.0 * Math.PI);
        final int half = n / 2;
        for (int r = 0; r < n; r++) {
            final double ky = 2.0 * Math.PI * (r - half) / (n * pixelSpacingY);
            final double compensation = Math.min(MAX_AZIMUTH_COMPENSATION, Math.exp(ky * ky * beta * beta));
            for (int c = 0; c < n; c++) {
                power[r][c] *= compensation;
            }
        }
    }

    private static int nextPowerOfTwo(final int n) {
        int p = 1;
        while (p < n) {
            p <<= 1;
        }
        return p;
    }
}
