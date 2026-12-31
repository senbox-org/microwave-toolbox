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

import org.junit.Test;

import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link SpectralEstimator}, {@code docs/SAR-Bathymetry-Op-Spec.md} §7.
 */
public class TestSpectralEstimator {

    private static final int N = 64;
    private static final double SPACING = 10.0; // meters/pixel -> 640m tile

    private static double[][] planeWave(final double wavelength, final double direction) {
        final double kx = 2.0 * Math.PI / wavelength * Math.cos(direction) * SPACING;
        final double ky = 2.0 * Math.PI / wavelength * Math.sin(direction) * SPACING;
        final double[][] tile = new double[N][N];
        for (int y = 0; y < N; y++) {
            for (int x = 0; x < N; x++) {
                tile[y][x] = 1.0 + 0.5 * Math.cos(kx * x + ky * y);
            }
        }
        return tile;
    }

    private static SpectralEstimator.Peak peakOf(final double[][] tile, final boolean[][] valid) {
        final double[][] spectrum = SpectralEstimator.normalizedSpectrum(tile, valid, SPACING, SPACING, 50.0, 500.0);
        assertNotNull(spectrum);
        return SpectralEstimator.findPeak(spectrum, 1.0, SPACING, SPACING, 50.0, 500.0);
    }

    private static void assertWave(final double wavelength, final double direction, final SpectralEstimator.Peak peak,
                                   final double tolerance) {
        assertNotNull(peak);
        assertEquals(wavelength, 2.0 * Math.PI / peak.wavenumber, tolerance);
        // a spectrum does not tell a direction from its opposite
        assertEquals(0.0, Math.IEEEremainder(peak.direction - direction, Math.PI), Math.toRadians(3.0));
        assertFalse(peak.beyondRange);
    }

    /** FFT bins near 120 m are more than 15 m apart here. */
    @Test
    public void testPeakIsNotQuantizedToFftBins() {
        for (double wavelength = 80.0; wavelength <= 160.0; wavelength += 7.0) {
            assertWave(wavelength, 0.4, peakOf(planeWave(wavelength, 0.4), null), 2.0);
        }
    }

    /** A brightness trend across the tile, stronger than the wave, does not change the result. */
    @Test
    public void testTrendIsRemoved() {
        final double[][] tile = planeWave(150.0, 0.4);
        for (int y = 0; y < N; y++) {
            for (int x = 0; x < N; x++) {
                tile[y][x] += 0.05 * x + 0.03 * y;
            }
        }
        assertWave(150.0, 0.4, peakOf(tile, null), 4.0);
    }

    /** Land or no-data in a part of the tile would otherwise be the strongest "wave". */
    @Test
    public void testInvalidPixelsAreLeftOut() {
        final double[][] tile = planeWave(150.0, 0.4);
        final boolean[][] valid = new boolean[N][N];
        for (int y = 0; y < N; y++) {
            for (int x = 0; x < N; x++) {
                valid[y][x] = x >= N / 4;
                if (!valid[y][x]) {
                    tile[y][x] = 100.0;
                }
            }
        }
        assertWave(150.0, 0.4, peakOf(tile, valid), 8.0);
    }

    /** One ship outshines the whole sea and has power at all wavelengths. */
    @Test
    public void testBrightTargetIsClipped() {
        final double[][] tile = planeWave(150.0, 0.4);
        tile[N / 2][N / 2] = 1000.0;
        assertWave(150.0, 0.4, peakOf(tile, null), 8.0);
    }

    @Test
    public void testSpectrumSumsToOneAtAnyBrightness() {
        for (final double brightness : new double[]{0.01, 1.0, 300.0}) {
            final double[][] tile = planeWave(150.0, 0.4);
            for (final double[] row : tile) {
                for (int x = 0; x < N; x++) {
                    row[x] *= brightness;
                }
            }
            final double[][] spectrum = SpectralEstimator.normalizedSpectrum(tile, null, SPACING, SPACING, 50.0, 500.0);
            double sum = 0.0;
            for (int r = 0; r < N; r++) {
                for (int c = 0; c < N; c++) {
                    final double k = SpectralEstimator.wavenumberAt(r, c, N, SPACING, SPACING);
                    sum += k >= 2.0 * Math.PI / 500.0 && k <= 2.0 * Math.PI / 50.0 ? spectrum[r][c] : 0.0;
                }
            }
            assertEquals(1.0, sum, 1e-9);
        }
    }

    /** A swell that is too weak for single tiles shows in the mean of many, and speckle alone does not. */
    @Test
    public void testPeakOfMeanSpectrum() {
        final int tiles = 80;
        final Random random = new Random(11);
        for (final double amplitude : new double[]{0.12, 0.0}) {
            final double[][] sum = new double[N][N];
            for (int t = 0; t < tiles; t++) {
                final double phase = 2.0 * Math.PI * random.nextDouble(); // the tiles lie apart
                final double[][] tile = new double[N][N];
                for (int y = 0; y < N; y++) {
                    for (int x = 0; x < N; x++) {
                        tile[y][x] = -Math.log(1.0 - random.nextDouble())
                                * (1.0 + amplitude * Math.cos(2.0 * Math.PI / 200.0 * SPACING * x + phase));
                    }
                }
                final double[][] spectrum = SpectralEstimator.normalizedSpectrum(tile, null, SPACING, SPACING, 50.0, 500.0);
                for (int r = 0; r < N; r++) {
                    for (int c = 0; c < N; c++) {
                        sum[r][c] += spectrum[r][c] / tiles;
                    }
                }
            }
            final SpectralEstimator.Peak peak = SpectralEstimator.findPeak(sum, tiles, SPACING, SPACING, 50.0, 500.0);
            if (amplitude > 0.0) {
                assertNotNull(peak);
                assertEquals(200.0, 2.0 * Math.PI / peak.wavenumber, 12.0);
            } else {
                assertNull(peak);
            }
        }
    }

    /** Speckle of a single tile, the smallest region that is possible. */
    @Test
    public void testSpeckleOfOneTileIsNoSwell() {
        int found = 0;
        for (int seed = 0; seed < 300; seed++) {
            final Random random = new Random(seed);
            final double[][] tile = new double[N][N];
            for (double[] row : tile) {
                for (int c = 0; c < N; c++) {
                    row[c] = -Math.log(1.0 - random.nextDouble());
                }
            }
            final double[][] spectrum = SpectralEstimator.normalizedSpectrum(tile, null, SPACING, SPACING, 25.0, 500.0);
            found += SpectralEstimator.findPeak(spectrum, 1.0, SPACING, SPACING, 25.0, 500.0) != null ? 1 : 0;
        }
        assertTrue(found + " of 300", found <= 6);
    }

    /** The wavelength at the edge of the range is not that of a longer swell. */
    @Test
    public void testPeakBeyondMaxWavelength() {
        final double[][] spectrum = SpectralEstimator.normalizedSpectrum(planeWave(320.0, 0.0), null, SPACING, SPACING,
                50.0, 250.0);
        assertTrue(SpectralEstimator.findPeak(spectrum, 1.0, SPACING, SPACING, 50.0, 250.0).beyondRange);
        assertWave(320.0, 0.0, SpectralEstimator.findPeak(spectrum, 1.0, SPACING, SPACING, 50.0, 500.0), 15.0);
    }

    /** Many bright pixels, as in a harbour or a wind park, raise the mean of the tile above the sea. */
    @Test
    public void testManyBrightTargetsAreClipped() {
        final double[][] tile = planeWave(150.0, 0.4);
        final Random random = new Random(3);
        for (int i = 0; i < 40; i++) {
            tile[random.nextInt(N)][random.nextInt(N)] = 1000.0;
        }
        assertWave(150.0, 0.4, peakOf(tile, null), 8.0);
    }

    /** The mean of a constant is not always exactly that constant. */
    @Test
    public void testConstantTileOfAnyBrightness() {
        for (final double brightness : new double[]{0.1, 1.0, 37.3, 1e-4}) {
            final double[][] tile = new double[N][N];
            for (final double[] row : tile) {
                java.util.Arrays.fill(row, brightness);
            }
            assertNull("" + brightness, SpectralEstimator.normalizedSpectrum(tile, null, SPACING, SPACING, 50.0, 500.0));
        }
    }

    @Test
    public void testConstantOrTinyTile() {
        assertNull(SpectralEstimator.normalizedSpectrum(new double[N][N], null, SPACING, SPACING, 50.0, 500.0));
        assertNull(SpectralEstimator.normalizedSpectrum(new double[4][4], null, SPACING, SPACING, 50.0, 500.0));
    }
}
