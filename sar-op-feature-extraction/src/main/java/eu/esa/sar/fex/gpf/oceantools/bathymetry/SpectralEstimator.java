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

import java.util.ArrayDeque;
import java.util.Arrays;

/**
 * Power spectra of image tiles and the swell peak in their mean, §2.1/2.2 of {@code docs/SAR-Bathymetry-Op-Spec.md}.
 */
public final class SpectralEstimator {

    // Speckle power is exponentially distributed: about one noise bin in 20000 of a single spectrum passes. A tile has
    // thousands of bins, so the threshold is higher for a single one.
    private static final double MIN_PEAK_TO_NOISE = 10.0;
    private static final double MORE_FOR_SINGLE_TILE = 3.0;

    // Between two peaks the power falls at least by this share of the lower one, and by more if the noise is stronger.
    private static final double MIN_DIP = 0.3;
    private static final double MAX_DIP = 0.8;

    private static final double MAX_BRIGHTNESS = 5.0; // x mean of the sea; ships and breakers are clipped

    private static final double MIN_VARIANCE = 1e-10; // x squared mean; less is the rounding of a constant

    private SpectralEstimator() {
    }

    /** The strongest wave of a spectrum. */
    public static final class Peak {
        public final double wavenumber; // 2*pi/wavelength, 1/m
        public final double direction;  // radians, atan2(ky, kx); a spectrum does not tell it from its opposite
        public final boolean beyondRange; // no peak: the power rises towards waves longer than the range

        Peak(final double wavenumber, final double direction, final boolean beyondRange) {
            this.wavenumber = wavenumber;
            this.direction = direction;
            this.beyondRange = beyondRange;
        }
    }

    /**
     * The power spectrum of a tile of linear intensity, scaled to a sum of 1 in the wavelength range, so that spectra
     * of differently bright tiles can be averaged. Bin n/2 is the zero frequency on both axes. The tile is padded to
     * the next power of two.
     *
     * @param valid pixels to use, or null for all
     * @return null if the tile is too small or constant
     */
    public static double[][] normalizedSpectrum(final double[][] tile, final boolean[][] valid,
                                                final double pixelSpacingX, final double pixelSpacingY,
                                                final double minWavelength, final double maxWavelength) {
        final int n = nextPowerOfTwo(Math.max(tile.length, tile[0].length));
        if (n < 8) {
            return null;
        }
        final double[][] clipped = clip(tile, valid);
        if (clipped == null) {
            return null;
        }
        final double[][] power = powerSpectrum(detrendWindowAndPad(clipped, valid, n), n);
        double sum = 0.0;
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                final double k = wavenumberAt(r, c, n, pixelSpacingX, pixelSpacingY);
                if (k >= 2.0 * Math.PI / maxWavelength && k <= 2.0 * Math.PI / minWavelength) {
                    sum += power[r][c];
                }
            }
        }
        if (!(sum > 0.0)) {
            return null;
        }
        for (final double[] row : power) {
            for (int c = 0; c < n; c++) {
                row[c] /= sum;
            }
        }
        return power;
    }

    /**
     * The peak of a mean spectrum. The strongest bin of a single tile is often a speckle peak at a shorter wavelength,
     * because there are more bins there. In the mean of many tiles only the swell remains.
     *
     * @param numIndependent number of independent spectra in the mean; tiles that overlap count less
     * @return null if no peak stands out from the noise
     */
    public static Peak findPeak(final double[][] spectrum, final double numIndependent, final double pixelSpacingX,
                                final double pixelSpacingY, final double minWavelength, final double maxWavelength) {
        final int n = spectrum.length;
        final double kMin = 2.0 * Math.PI / maxWavelength;
        final double kMax = 2.0 * Math.PI / minWavelength;
        final double[] values = new double[n * n];
        int count = 0;
        int bestR = -1, bestC = -1;
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                final double k = wavenumberAt(r, c, n, pixelSpacingX, pixelSpacingY);
                if (k >= kMin && k <= kMax) {
                    values[count++] = spectrum[r][c];
                    if (bestR < 0 || spectrum[r][c] > spectrum[bestR][bestC]) {
                        bestR = r;
                        bestC = c;
                    }
                }
            }
        }
        if (count == 0) {
            return null;
        }
        Arrays.sort(values, 0, count);
        final double noise = values[count / 2]; // the median, which a few strong wave bins do not change
        final double single = (MIN_PEAK_TO_NOISE + MORE_FOR_SINGLE_TILE / numIndependent) / Math.log(2.0);
        final double minPeakToNoise = 1.0 + (single - 1.0) / Math.sqrt(numIndependent);
        if (!(spectrum[bestR][bestC] > minPeakToNoise * noise)) {
            return null;
        }
        // Wind streaks are longer than swell and can be stronger. The swell is then a peak of its own.
        final boolean rising = isBesideStrongerBin(spectrum, bestR, bestC);
        final int[] swell = !rising ? null : findSeparatePeak(spectrum, minPeakToNoise * noise,
                1.0 - Math.min(MAX_DIP, Math.max(MIN_DIP, 2.0 / Math.sqrt(numIndependent))),
                pixelSpacingX, pixelSpacingY, kMin, kMax);
        if (swell != null) {
            bestR = swell[0];
            bestC = swell[1];
        }
        final boolean beyondRange = rising && swell == null;
        final double column = bestC + (beyondRange ? 0.0 : peakOffset(spectrum, bestR, bestC, 0, 1));
        final double row = bestR + (beyondRange ? 0.0 : peakOffset(spectrum, bestR, bestC, 1, 0));
        final double kx = 2.0 * Math.PI * (column - n / 2) / (n * pixelSpacingX);
        final double ky = 2.0 * Math.PI * (row - n / 2) / (n * pixelSpacingY);
        return new Peak(Math.hypot(kx, ky), Math.atan2(ky, kx), beyondRange);
    }

    private static boolean isBesideStrongerBin(final double[][] power, final int row, final int column) {
        for (int r = Math.max(0, row - 1); r <= Math.min(power.length - 1, row + 1); r++) {
            for (int c = Math.max(0, column - 1); c <= Math.min(power.length - 1, column + 1); c++) {
                if (power[r][c] > power[row][column]) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The strongest peak in the range that is not just a bump on the slope of a stronger one.
     *
     * @param level the power between the peak and any stronger bin must fall below this share of the peak
     * @return row and column, or null
     */
    private static int[] findSeparatePeak(final double[][] power, final double minPower, final double level,
                                          final double pixelSpacingX, final double pixelSpacingY, final double kMin,
                                          final double kMax) {
        int[] best = null;
        for (int r = 0; r < power.length; r++) {
            for (int c = 0; c < power.length; c++) {
                final double k = wavenumberAt(r, c, power.length, pixelSpacingX, pixelSpacingY);
                if (k >= kMin && k <= kMax && power[r][c] > minPower && (best == null || power[r][c] > power[best[0]][best[1]])
                        && !isBesideStrongerBin(power, r, c) && !isConnectedToStrongerBin(power, r, c, level * power[r][c])) {
                    best = new int[]{r, c};
                }
            }
        }
        return best;
    }

    /** Whether a path of bins above the given power leads to a stronger bin. */
    private static boolean isConnectedToStrongerBin(final double[][] power, final int row, final int column,
                                                    final double minPower) {
        final int n = power.length;
        final boolean[] seen = new boolean[n * n];
        final ArrayDeque<Integer> bins = new ArrayDeque<>();
        bins.add(row * n + column);
        seen[row * n + column] = true;
        while (!bins.isEmpty()) {
            final int bin = bins.remove();
            for (int r = Math.max(0, bin / n - 1); r <= Math.min(n - 1, bin / n + 1); r++) {
                for (int c = Math.max(0, bin % n - 1); c <= Math.min(n - 1, bin % n + 1); c++) {
                    if (!seen[r * n + c] && power[r][c] > minPower) {
                        if (power[r][c] > power[row][column]) {
                            return true;
                        }
                        seen[r * n + c] = true;
                        bins.add(r * n + c);
                    }
                }
            }
        }
        return false;
    }

    /** Offset of the peak from its bin along one axis, in bins: the vertex of a parabola through the log power. */
    private static double peakOffset(final double[][] power, final int r, final int c, final int dr, final int dc) {
        if (r - dr < 0 || c - dc < 0 || r + dr >= power.length || c + dc >= power.length) {
            return 0.0;
        }
        final double before = Math.log(power[r - dr][c - dc]);
        final double center = Math.log(power[r][c]);
        final double after = Math.log(power[r + dr][c + dc]);
        final double curvature = before - 2.0 * center + after;
        final double offset = 0.5 * (before - after) / curvature;
        return curvature < 0.0 && Math.abs(offset) <= 1.0 ? offset : 0.0; // also if a power is 0
    }

    static double wavenumberAt(final int r, final int c, final int n, final double pixelSpacingX,
                               final double pixelSpacingY) {
        final double x = (c - n / 2) / (n * pixelSpacingX);
        final double y = (r - n / 2) / (n * pixelSpacingY);
        return 2.0 * Math.PI * Math.sqrt(x * x + y * y); // hypot is much slower
    }

    /** Null if all pixels have the same brightness. */
    private static double[][] clip(final double[][] tile, final boolean[][] valid) {
        // the bright targets raise the first mean, so the second is without them
        final double limit = MAX_BRIGHTNESS * meanUpTo(MAX_BRIGHTNESS * meanUpTo(Double.MAX_VALUE, tile, valid), tile, valid);
        final double mean = Math.min(limit, meanUpTo(limit, tile, valid));
        double variance = 0.0;
        int count = 0;
        final double[][] result = new double[tile.length][];
        for (int y = 0; y < tile.length; y++) {
            result[y] = tile[y].clone();
            for (int x = 0; x < result[y].length; x++) {
                result[y][x] = Math.min(result[y][x], limit);
                if (valid == null || valid[y][x]) {
                    variance += (result[y][x] - mean) * (result[y][x] - mean);
                    count++;
                }
            }
        }
        return variance > MIN_VARIANCE * mean * mean * count ? result : null;
    }

    private static double meanUpTo(final double limit, final double[][] tile, final boolean[][] valid) {
        double sum = 0.0;
        int count = 0;
        for (int y = 0; y < tile.length; y++) {
            for (int x = 0; x < tile[y].length; x++) {
                if ((valid == null || valid[y][x]) && tile[y][x] <= limit) {
                    sum += tile[y][x];
                    count++;
                }
            }
        }
        return count > 0 ? sum / count : 0.0;
    }

    /** Subtracts the plane fitted to the valid pixels, applies a Hann window and pads with zeros; invalid pixels are 0. */
    private static double[][] detrendWindowAndPad(final double[][] tile, final boolean[][] valid, final int n) {
        final int h = tile.length;
        final int w = tile[0].length;
        final double[] plane = fitPlane(tile, valid, h, w);
        final double[][] result = new double[n][n];
        final double[] windowX = hann(w);
        final double[] windowY = hann(h);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (valid == null || valid[y][x]) {
                    result[y][x] = (tile[y][x] - plane[0] - plane[1] * x - plane[2] * y) * windowY[y] * windowX[x];
                }
            }
        }
        return result;
    }

    /** Least-squares plane {c, a, b} of c + a*x + b*y through the valid pixels, or only their mean if degenerate. */
    private static double[] fitPlane(final double[][] tile, final boolean[][] valid, final int h, final int w) {
        double count = 0.0, sumX = 0.0, sumY = 0.0, sumV = 0.0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (valid == null || valid[y][x]) {
                    count++;
                    sumX += x;
                    sumY += y;
                    sumV += tile[y][x];
                }
            }
        }
        if (count == 0.0) {
            return new double[3];
        }
        final double meanX = sumX / count, meanY = sumY / count, meanV = sumV / count;
        double xx = 0.0, xy = 0.0, yy = 0.0, xv = 0.0, yv = 0.0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (valid == null || valid[y][x]) {
                    final double dx = x - meanX, dy = y - meanY, dv = tile[y][x] - meanV;
                    xx += dx * dx;
                    xy += dx * dy;
                    yy += dy * dy;
                    xv += dx * dv;
                    yv += dy * dv;
                }
            }
        }
        final double determinant = xx * yy - xy * xy;
        if (!(determinant > 1e-6 * xx * yy)) {
            return new double[]{meanV, 0.0, 0.0};
        }
        final double a = (xv * yy - yv * xy) / determinant;
        final double b = (yv * xx - xv * xy) / determinant;
        return new double[]{meanV - a * meanX - b * meanY, a, b};
    }

    private static double[] hann(final int size) {
        final double[] window = new double[size];
        for (int i = 0; i < size; i++) {
            window[i] = size > 1 ? 0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / (size - 1)) : 1.0;
        }
        return window;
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

    private static int nextPowerOfTwo(final int n) {
        int p = 1;
        while (p < n) {
            p <<= 1;
        }
        return p;
    }
}
