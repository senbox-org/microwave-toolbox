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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link SpectralEstimator}, test-plan item 3 of
 * {@code docs/SAR-Bathymetry-Op-Spec.md} §7.
 */
public class TestSpectralEstimator {

    private static final int N = 64;
    private static final double SPACING = 10.0; // meters/pixel -> 640m tile

    /** A single plane wave at a known wavelength/direction; recovered values must land within one FFT bin. */
    private static double[][] planeWave(final double wavelengthM, final double directionRad) {
        final double k = 2.0 * Math.PI / wavelengthM;
        final double kx = k * Math.cos(directionRad);
        final double ky = k * Math.sin(directionRad);
        final double[][] tile = new double[N][N];
        for (int y = 0; y < N; y++) {
            for (int x = 0; x < N; x++) {
                tile[y][x] = 1.0 + 0.5 * Math.cos(kx * x * SPACING + ky * y * SPACING);
            }
        }
        return tile;
    }

    private static double kBinWidth() {
        return 2.0 * Math.PI / (N * SPACING);
    }

    @Test
    public void testRecoversWavelengthWithinOneBin() {
        final double trueWavelength = 150.0;
        final double[][] tile = planeWave(trueWavelength, Math.toRadians(0.0));

        final SpectralEstimator.PeakResult result = SpectralEstimator.findDominantWave(
                tile, SPACING, SPACING, 50.0, 500.0, 0.0);

        assertTrue(result.valid);
        final double trueK = 2.0 * Math.PI / trueWavelength;
        assertEquals("recovered wavenumber must be within one FFT bin of the true value",
                trueK, result.wavenumber, kBinWidth());
    }

    @Test
    public void testRecoversDirectionWithinOneBin() {
        final double trueWavelength = 150.0;
        final double trueDirection = Math.toRadians(35.0);
        final double[][] tile = planeWave(trueWavelength, trueDirection);

        final SpectralEstimator.PeakResult result = SpectralEstimator.findDominantWave(
                tile, SPACING, SPACING, 50.0, 500.0, 0.0);

        assertTrue(result.valid);
        // Direction has a pi ambiguity for a real-valued plane wave (the power spectrum is
        // symmetric about the origin), so compare modulo pi.
        final double diff = Math.abs(normalizeModPi(result.direction) - normalizeModPi(trueDirection));
        assertTrue("recovered direction (mod pi) must be close to the true direction, was off by "
                + Math.toDegrees(diff) + " deg", diff < Math.toRadians(10.0));
    }

    private static double normalizeModPi(final double angle) {
        double a = angle % Math.PI;
        if (a < 0) {
            a += Math.PI;
        }
        return a;
    }

    @Test
    public void testQualityIsHighForACleanPlaneWave() {
        final double[][] tile = planeWave(150.0, 0.0);
        final SpectralEstimator.PeakResult result = SpectralEstimator.findDominantWave(
                tile, SPACING, SPACING, 50.0, 500.0, 0.0);
        assertTrue(result.valid);
        assertTrue("a single clean plane wave should score a high peak-to-background quality",
                result.quality > 0.8);
    }

    @Test
    public void testInvalidWhenAnnulusExcludesEverything() {
        // wavelength range far outside anything representable at this tile size/spacing.
        final double[][] tile = planeWave(150.0, 0.0);
        final SpectralEstimator.PeakResult result = SpectralEstimator.findDominantWave(
                tile, SPACING, SPACING, 1.0, 2.0, 0.0);
        assertFalse(result.valid);
    }

    @Test
    public void testInvalidForDegenerateTileSize() {
        final SpectralEstimator.PeakResult result = SpectralEstimator.findDominantWave(
                new double[4][4], SPACING, SPACING, 50.0, 500.0, 0.0);
        assertFalse("a tile smaller than the minimum usable FFT size must be rejected, not crash", result.valid);
    }
}
