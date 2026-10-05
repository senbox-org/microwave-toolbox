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

    /**
     * A no-data region (left quarter of the tile, forced to 0 - the standard SAR border/invalid
     * fill value) masked invalid must not corrupt recovery of a clean wave occupying the rest of
     * the tile: without the mask, the tile mean is diluted by the zero-filled region, creating a
     * spurious step at the mask boundary that a Hann window (which only tapers the tile's outer
     * edge, not an internal boundary) cannot suppress.
     */
    @Test
    public void testInvalidRegionMaskedOutDoesNotCorruptRecovery() {
        final double trueWavelength = 150.0;
        final double[][] tile = planeWave(trueWavelength, Math.toRadians(0.0));
        final boolean[][] valid = new boolean[N][N];
        for (int y = 0; y < N; y++) {
            for (int x = 0; x < N; x++) {
                valid[y][x] = x >= N / 4; // left quarter invalid
                if (!valid[y][x]) {
                    tile[y][x] = 0.0; // the standard no-data/border fill value
                }
            }
        }

        final SpectralEstimator.PeakResult result = SpectralEstimator.findDominantWave(
                tile, valid, SPACING, SPACING, 50.0, 500.0, 0.0);

        assertTrue("must still recover a valid peak despite the masked invalid region", result.valid);
        final double trueK = 2.0 * Math.PI / trueWavelength;
        assertEquals("recovered wavenumber must still be within one FFT bin of the true value",
                trueK, result.wavenumber, kBinWidth());
    }

    /** A null mask must behave identically to the original all-valid overload (no behavior change). */
    @Test
    public void testNullMaskEquivalentToAllValid() {
        final double[][] tile = planeWave(150.0, 0.0);
        final SpectralEstimator.PeakResult withoutMask = SpectralEstimator.findDominantWave(
                tile, SPACING, SPACING, 50.0, 500.0, 0.0);
        final SpectralEstimator.PeakResult withNullMask = SpectralEstimator.findDominantWave(
                tile, null, SPACING, SPACING, 50.0, 500.0, 0.0);
        assertEquals(withoutMask.wavenumber, withNullMask.wavenumber, 0.0);
        assertEquals(withoutMask.quality, withNullMask.quality, 0.0);
    }

    /**
     * The azimuth-cutoff compensation path (inactive in every other test here, all of which pass
     * {@code azimuthCutoffWavelength=0.0}) must still recover a clean wave correctly when active,
     * including at a moderate azimuth wavenumber where the compensation factor is substantial but
     * below the cap.
     */
    @Test
    public void testAzimuthCompensationActiveStillRecoversCleanWave() {
        final double trueWavelength = 100.0;
        final double[][] tile = planeWave(trueWavelength, Math.toRadians(90.0)); // pure azimuth (ky-only)

        final SpectralEstimator.PeakResult result = SpectralEstimator.findDominantWave(
                tile, SPACING, SPACING, 50.0, 500.0, 120.0);

        assertTrue(result.valid);
        final double trueK = 2.0 * Math.PI / trueWavelength;
        assertEquals("recovered wavenumber must be within one FFT bin of the true value even with "
                        + "azimuth-cutoff compensation active",
                trueK, result.wavenumber, kBinWidth());
        assertTrue("a single clean wave should still score a high confidence with compensation active",
                result.quality > 0.8);
    }

    /**
     * Confidence must be scored on RAW (uncompensated) power, not compensated power: constructs a
     * tile with a strong, low-azimuth-wavenumber wave plus a much weaker, high-azimuth-wavenumber
     * wave whose azimuth-cutoff compensation factor (within the 100x cap) is large enough to make
     * it win the compensated-power peak search over the strong wave. If confidence were computed
     * from compensated power (the bug this test guards against), this would report high confidence
     * for what is, in raw physical terms, the much weaker of the two signals - exactly the
     * "confidently wrong" failure an amplified-noise bin could produce in practice. Scored on raw
     * power, the weak bin's true low power relative to the strong bin elsewhere in the same
     * annulus must report low confidence instead.
     */
    @Test
    public void testConfidenceReflectsRawPowerNotCompensatedPower() {
        final double strongWavelength = 300.0; // low k, no compensation boost (direction has ky=0)
        final double weakWavelength = 60.0;    // higher k, large compensation boost (direction has kx=0)
        final double strongAmplitude = 0.5;
        final double weakAmplitude = strongAmplitude / 9.0; // 9x weaker in amplitude -> 81x weaker in power
        final double azimuthCutoffWavelength = 200.0; // saturates the 100x compensation cap at weakWavelength's
        // ky, comfortably overtaking the strong wave's 81x raw power advantage

        final double kStrong = 2.0 * Math.PI / strongWavelength;
        final double kWeak = 2.0 * Math.PI / weakWavelength;
        final double[][] tile = new double[N][N];
        for (int y = 0; y < N; y++) {
            for (int x = 0; x < N; x++) {
                tile[y][x] = 1.0
                        + strongAmplitude * Math.cos(kStrong * x * SPACING)   // range-only (kx), no ky
                        + weakAmplitude * Math.cos(kWeak * y * SPACING);      // azimuth-only (ky), no kx
            }
        }

        final SpectralEstimator.PeakResult result = SpectralEstimator.findDominantWave(
                tile, SPACING, SPACING, 50.0, 500.0, azimuthCutoffWavelength);

        assertTrue(result.valid);
        assertEquals("the compensated-power search must have picked the weak/high-ky wave, confirming "
                        + "this test actually exercises the scenario it's designed to",
                kWeak, result.wavenumber, kBinWidth());
        assertTrue("confidence must reflect the weak wave's true low raw power, not the compensated "
                        + "value that won the peak search - was " + result.quality, result.quality < 0.5);
    }
}
