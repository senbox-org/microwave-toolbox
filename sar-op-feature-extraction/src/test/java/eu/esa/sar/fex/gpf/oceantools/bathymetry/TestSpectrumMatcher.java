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

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link SpectrumMatcher}, {@code docs/SAR-Bathymetry-Op-Spec.md} §7.
 */
public class TestSpectrumMatcher {

    private static final double MIN_WAVELENGTH = 60.0;
    private static final double MAX_WAVELENGTH = 700.0;

    /** Mean normalized spectrum of a 7.7 km square, from overlapping 2560 m tiles. */
    private static double[][] meanSpectrum(final SimulatedSwell swell, final double depth, final double spacingX) {
        final int width = (int) Math.round(7680 / spacingX), height = 768;
        final int tileWidth = (int) Math.round(2560 / spacingX), tileHeight = 256;
        // square pixels, of which every (spacingX / 10)th column is used
        final int skip = (int) Math.round(spacingX / 10.0);
        final float[] image = swell.createImage(width * skip, height, 10.0, depth);
        double[][] sum = null;
        int count = 0;
        for (int y0 = 0; y0 + tileHeight <= height; y0 += tileHeight / 2) {
            for (int x0 = 0; x0 + tileWidth <= width; x0 += tileWidth / 2) {
                final double[][] tile = new double[tileHeight][tileWidth];
                for (int y = 0; y < tileHeight; y++) {
                    for (int x = 0; x < tileWidth; x++) {
                        tile[y][x] = image[(y0 + y) * width * skip + (x0 + x) * skip];
                    }
                }
                final double[][] spectrum = SpectralEstimator.normalizedSpectrum(tile, null, spacingX, 10.0,
                        MIN_WAVELENGTH, MAX_WAVELENGTH);
                if (sum == null) {
                    sum = new double[spectrum.length][spectrum.length];
                }
                for (int r = 0; r < sum.length; r++) {
                    for (int c = 0; c < sum.length; c++) {
                        sum[r][c] += spectrum[r][c];
                    }
                }
                count++;
            }
        }
        for (final double[] row : sum) {
            for (int c = 0; c < row.length; c++) {
                row[c] /= count;
            }
        }
        return sum;
    }

    private static SpectrumMatcher createMatcher(final double[][] deep, final double spacingX) {
        final SpectralEstimator.Peak peak = SpectralEstimator.findPeak(deep, 9.0, spacingX, 10.0, MIN_WAVELENGTH, MAX_WAVELENGTH);
        return new SpectrumMatcher(deep, spacingX, 10.0, 2560.0, peak, MIN_WAVELENGTH, MAX_WAVELENGTH);
    }

    /**
     * All waves of a narrow band of periods keep that period, so their energy moves to another band of wavenumbers. In
     * it, the slopes follow from the amplitudes, and the amplitudes from the constant energy flux.
     */
    @Test
    public void testPredictedPowerFollowsFromTheEnergyBalance() {
        final double ringWidth = 2.0 * Math.PI / 2560.0;
        final double[] template = new double[60];
        for (int i = 0; i < template.length; i++) {
            template[i] = 1.0 + 0.1 * i;
        }
        for (final double period : new double[]{9.0, 13.0, 17.0}) {
            for (final double depth : new double[]{5.0, 15.0, 40.0, 1000.0}) {
                final double omega1 = 2.0 * Math.PI / period;
                final double omega2 = 1.0001 * omega1;
                final double deep1 = SimulatedSwell.wavenumber(omega1, 1e5), deep2 = SimulatedSwell.wavenumber(omega2, 1e5);
                final double k1 = SimulatedSwell.wavenumber(omega1, depth), k2 = SimulatedSwell.wavenumber(omega2, depth);
                final double deepPower = (1.0 + 0.1 * deep1 / ringWidth) * deep1 * (deep2 - deep1); // of the band
                final double heightGain = SimulatedSwell.groupVelocity(omega1, deep1, 1e5)
                        / SimulatedSwell.groupVelocity(omega1, k1, depth);
                final double slopeGain = Math.pow(k1 / deep1, 2);
                final double expected = deepPower * heightGain * slopeGain / (k1 * (k2 - k1));
                assertEquals("period " + period + " depth " + depth, 1.0,
                        SpectrumMatcher.predict(template, 2.0, ringWidth, k1, depth) / expected, 0.001);
            }
        }
    }

    @Test
    public void testRecoversDepth() {
        final SimulatedSwell swell = new SimulatedSwell(1, 15.0, 0.25);
        final SpectrumMatcher matcher = createMatcher(meanSpectrum(swell, 1000.0, 10.0), 10.0);
        for (final double depth : new double[]{8.0, 15.0, 25.0, 40.0}) {
            final SpectrumMatcher.Match match = matcher.match(matcher.reduce(meanSpectrum(swell, depth, 10.0)));
            assertEquals(depth, match.depth, 0.15 * depth);
            assertTrue("quality " + match.quality, match.quality > 0.5 && match.quality <= 1.0);
        }
    }

    /** The bins of a padded tile with other pixels than the example above are finer along one axis. */
    @Test
    public void testPixelsThatAreNotSquare() {
        final SimulatedSwell swell = new SimulatedSwell(2, 15.0, 0.25);
        final SpectrumMatcher matcher = createMatcher(meanSpectrum(swell, 1000.0, 20.0), 20.0);
        assertEquals(20.0, matcher.match(matcher.reduce(meanSpectrum(swell, 20.0, 20.0))).depth, 3.0);
    }

    @Test
    public void testDeepWaterIsDeep() {
        final SimulatedSwell swell = new SimulatedSwell(3, 15.0, 0.25);
        final SpectrumMatcher matcher = createMatcher(meanSpectrum(swell, 1000.0, 10.0), 10.0);
        final double depth = matcher.match(matcher.reduce(meanSpectrum(swell, 500.0, 10.0))).depth;
        assertTrue("depth " + depth, depth > 60.0);
    }

    /** The brightness of the waves changes with wind and viewing angle, and must not change the depth. */
    @Test
    public void testOtherContrastThanInDeepWater() {
        final SimulatedSwell strong = new SimulatedSwell(4, 15.0, 0.35);
        final SimulatedSwell weak = new SimulatedSwell(4, 15.0, 0.12);
        final SpectrumMatcher matcher = createMatcher(meanSpectrum(strong, 1000.0, 10.0), 10.0);
        assertEquals(20.0, matcher.match(matcher.reduce(meanSpectrum(weak, 20.0, 10.0))).depth, 3.0);
    }

    /**
     * In shallow water, long swell has the wavenumbers of still longer waves in deep water, which a tile cannot show.
     * Treating these as absent gave the same few depths (20.5, 27, 38 m) whatever the true one.
     */
    @Test
    public void testLongAndBroadSwell() {
        for (final double period : new double[]{13.0, 18.0}) {
            final double[] depths = {12.0, 18.0, 30.0};
            final double[][] found = java.util.stream.IntStream.range(0, 3).parallel().mapToObj(i -> {
                final SimulatedSwell swell = SimulatedSwell.broad(10 + i, period, 0.35);
                final SpectrumMatcher matcher = createMatcher(meanSpectrum(swell, 1000.0, 10.0), 10.0);
                return Arrays.stream(depths).map(depth -> {
                    final SpectrumMatcher.Match match = matcher.match(matcher.reduce(meanSpectrum(swell, depth, 10.0)));
                    assertNotNull(match);
                    return match.depth;
                }).toArray();
            }).toArray(double[][]::new);
            for (int d = 0; d < depths.length; d++) {
                final double[] values = {found[0][d], found[1][d], found[2][d]};
                Arrays.sort(values);
                assertEquals("period " + period + ": " + Arrays.toString(values), depths[d], values[1], 0.25 * depths[d]);
            }
        }
    }

    /** A bin belongs to the nearest ring, and to the swell if its direction on the ground is within 45 degrees. */
    @Test
    public void testRingsAndSector() {
        final int n = 256, c = n / 2;
        final SpectralEstimator.Peak peak = new SpectralEstimator.Peak(2.0 * Math.PI / 351.0, 0.4, false);
        final double[][] square = new double[n][n];
        square[c + 7][c + 8] = 1.0; // 10.6 rings
        final float[] rings = new SpectrumMatcher(square, 10.0, 10.0, 2560.0, peak, MIN_WAVELENGTH, MAX_WAVELENGTH).reduce(square);
        for (int i = 0; i < rings.length; i++) {
            assertEquals("ring " + (i + 4), i + 4 == 11, rings[i] > 0.0f);
        }
        final double[][] wide = new double[n][n];
        wide[c + 12][c + 8] = 1.0; // pixels of 20 m x 10 m: 72 degrees, not 56
        for (final float ring : new SpectrumMatcher(wide, 20.0, 10.0, 2560.0, peak, MIN_WAVELENGTH, MAX_WAVELENGTH).reduce(wide)) {
            assertEquals(0.0f, ring, 0.0f);
        }
    }

    /** Wind streaks are longer than the swell and the same at all depths. They are not waves that get shorter. */
    @Test
    public void testLongStructuresThatAreNotWaves() {
        final double ringWidth = 2.0 * Math.PI / 2560.0;
        final double[][] clean = exactDeepSpectrum(0.0);
        final double[][] streaks = exactDeepSpectrum(6.0);
        final SpectralEstimator.Peak peak = new SpectralEstimator.Peak(8.0 * ringWidth, 0.4, false);
        final float[] cleanRings = new SpectrumMatcher(clean, 10.0, 10.0, 2560.0, peak, MIN_WAVELENGTH, MAX_WAVELENGTH).reduce(clean);
        final SpectrumMatcher matcher = new SpectrumMatcher(streaks, 10.0, 10.0, 2560.0, peak, MIN_WAVELENGTH, MAX_WAVELENGTH);
        final float[] streakRings = matcher.reduce(streaks);
        for (final double depth : new double[]{12.0, 25.0, 40.0}) {
            final float[] local = exactLocalSpectrum(cleanRings, 1.0, depth);
            for (int i = 0; i < local.length; i++) {
                local[i] += streakRings[i] - cleanRings[i];
            }
            // at 40 m the swell has hardly changed, and streaks this strong still disturb it: 54 m, or 88 m if they are kept
            assertEquals(depth, matcher.match(local).depth, depth < 40.0 ? 0.1 * depth : 0.4 * depth);
        }
    }

    /** Where short swell hardly feels the bottom, many depths fit equally well, and none of them is a result. */
    @Test
    public void testNoAmbiguousDepth() {
        int empty = 0;
        for (int seed = 30; seed < 42; seed++) {
            final SimulatedSwell swell = new SimulatedSwell(seed, 9.0, 0.06);
            final SpectrumMatcher matcher = createMatcher(meanSpectrum(swell, 1000.0, 10.0), 10.0);
            final SpectrumMatcher.Match match = matcher.match(matcher.reduce(meanSpectrum(swell, 38.0, 10.0)));
            assertTrue(match == null || match.quality > 0.49);
            empty += match == null ? 1 : 0;
        }
        assertTrue("" + empty, empty > 0);
    }

    /** The longest swell must not vanish from the template if the background hides it on the last ring that is measured. */
    @Test
    public void testBackgroundHidesLongestWaves() {
        final double[] template = new double[43];
        template[4] = 10.0;
        template[5] = 9.0;
        SpectrumMatcher.limitLongWaves(template, 4.1);
        assertEquals(9.9 * Math.exp(-1.25 * (4.1 * 4.1 / 9.0 - 1.0)), template[3], 0.01);
        final double ringWidth = 2.0 * Math.PI / 2560.0;
        assertTrue(SpectrumMatcher.predict(template, 4.1, ringWidth, 5.0 * ringWidth, 15.0) > 0.0);
    }

    /** Without noise, the depth is exact for every contrast in the range. */
    @Test
    public void testExactSpectra() {
        final double[][] deep = exactDeepSpectrum(0.0);
        final SpectralEstimator.Peak peak = new SpectralEstimator.Peak(8.0 * 2.0 * Math.PI / 2560.0, 0.4, false);
        final SpectrumMatcher matcher = new SpectrumMatcher(deep, 10.0, 10.0, 2560.0, peak, MIN_WAVELENGTH, MAX_WAVELENGTH);
        final float[] rings = matcher.reduce(deep);
        for (final double contrast : new double[]{0.35, 1.0, 2.8}) {
            for (final double depth : new double[]{8.0, 15.0, 25.0, 40.0}) {
                assertEquals("contrast " + contrast, depth,
                        matcher.match(exactLocalSpectrum(rings, contrast, depth)).depth, 0.04 * depth);
            }
            // 3 m fits best, but only because nothing smaller is tried
            assertNull(matcher.match(exactLocalSpectrum(rings, contrast, 2.0)));
        }
    }

    /** The swell is longer than the waves that are compared. The template must still start from its real peak. */
    @Test
    public void testSwellBeyondRange() {
        final double ringWidth = 2.0 * Math.PI / 2560.0;
        final double[][] deep = exactDeepSpectrum(0.0);
        final float[] rings = new SpectrumMatcher(deep, 10.0, 10.0, 2560.0, new SpectralEstimator.Peak(8.0 * ringWidth,
                0.4, false), MIN_WAVELENGTH, MAX_WAVELENGTH).reduce(deep);
        final SpectrumMatcher matcher = new SpectrumMatcher(deep, 10.0, 10.0, 2560.0,
                new SpectralEstimator.Peak(13.0 * ringWidth, 0.4, true), MIN_WAVELENGTH, 200.0);
        for (final double depth : new double[]{8.0, 12.0, 15.0}) {
            final float[] local = exactLocalSpectrum(rings, 1.0, depth);
            assertEquals(depth, matcher.match(Arrays.copyOfRange(local, 13 - 4, local.length)).depth, 0.1 * depth);
        }
    }

    /** A trace of swell that speckle could also be is no evidence, even if one depth fits it best. */
    @Test
    public void testNoDepthFromWeakEvidence() {
        final double[][] deep = exactDeepSpectrum(0.0);
        final SpectralEstimator.Peak peak = new SpectralEstimator.Peak(8.0 * 2.0 * Math.PI / 2560.0, 0.4, false);
        final SpectrumMatcher matcher = new SpectrumMatcher(deep, 10.0, 10.0, 2560.0, peak, MIN_WAVELENGTH, MAX_WAVELENGTH);
        final float[] rings = matcher.reduce(deep);
        for (double contrast = 0.0; contrast < 0.4; contrast += 0.01) {
            for (final double depth : new double[]{8.0, 15.0, 25.0}) {
                final SpectrumMatcher.Match match = matcher.match(exactLocalSpectrum(rings, contrast, depth));
                assertTrue(match == null || match.gain >= 10.0);
            }
        }
    }

    /** A background of 1 and a swell of 10 around ring 8, and structures of the given power on the rings up to 5. */
    private static double[][] exactDeepSpectrum(final double streaks) {
        final double[][] deep = new double[256][256];
        for (int r = 0; r < deep.length; r++) {
            for (int c = 0; c < deep.length; c++) {
                final double turn = Math.IEEEremainder(Math.atan2(r - 128, c - 128) - 0.4, Math.PI);
                final double ring = Math.hypot(r - 128, c - 128);
                if (Math.abs(turn) < Math.toRadians(50.0)) {
                    deep[r][c] = 10.0 * Math.exp(-(ring - 8.0) * (ring - 8.0) / 6.25) + (ring < 5.5 ? streaks : 0.0);
                }
                deep[r][c] += 1.0;
            }
        }
        return deep;
    }

    /** @param rings of the deep-water spectrum, from ring 4 */
    private static float[] exactLocalSpectrum(final float[] rings, final double contrast, final double depth) {
        final double ringWidth = 2.0 * Math.PI / 2560.0;
        final double[] template = new double[rings.length + 4];
        template[3] = 10.0 * Math.exp(-4.0);
        for (int i = 0; i < rings.length; i++) {
            template[i + 4] = rings[i] - 1.0;
        }
        final float[] local = new float[rings.length];
        for (int i = 0; i < local.length; i++) {
            local[i] = (float) (1.0 + contrast
                    * SpectrumMatcher.predict(template, 8.0, ringWidth, (i + 4) * ringWidth, depth));
        }
        return local;
    }

    /** Behind an island or in the lee of a headland there is only speckle. */
    @Test
    public void testNoDepthWithoutLocalSwell() {
        for (final double period : new double[]{8.0, 10.0, 12.0, 15.0}) {
            final SpectrumMatcher matcher = createMatcher(meanSpectrum(new SimulatedSwell(5, period, 0.25), 1000.0, 10.0), 10.0);
            for (int seed = 20; seed < 24; seed++) {
                final SpectrumMatcher.Match match =
                        matcher.match(matcher.reduce(meanSpectrum(new SimulatedSwell(seed, period, 0.0), 15.0, 10.0)));
                assertNull(match == null ? "" : "period " + period + ": " + match.depth + " m, gain " + match.gain, match);
            }
        }
    }

    @Test
    public void testNoDepthFromDegenerateSpectra() {
        final SimulatedSwell swell = new SimulatedSwell(1, 15.0, 0.25);
        final double[][] deep = meanSpectrum(swell, 1000.0, 10.0);
        final SpectrumMatcher matcher = createMatcher(deep, 10.0);
        final float[] reduced = matcher.reduce(meanSpectrum(swell, 15.0, 10.0));
        assertNull(matcher.match(new float[reduced.length]));
        final float[] nan = reduced.clone();
        nan[3] = Float.NaN;
        assertNull(matcher.match(nan));
        final SpectralEstimator.Peak peak = SpectralEstimator.findPeak(deep, 9.0, 10.0, 10.0, MIN_WAVELENGTH, MAX_WAVELENGTH);
        assertNull(new SpectrumMatcher(new double[256][256], 10.0, 10.0, 2560.0, peak, MIN_WAVELENGTH, MAX_WAVELENGTH)
                .match(reduced));
    }

    /** The brightness of a spectrum is not known. */
    @Test
    public void testScaleHasNoInfluence() {
        final SimulatedSwell swell = new SimulatedSwell(1, 15.0, 0.25);
        final SpectrumMatcher matcher = createMatcher(meanSpectrum(swell, 1000.0, 10.0), 10.0);
        final float[] reduced = matcher.reduce(meanSpectrum(swell, 15.0, 10.0));
        final SpectrumMatcher.Match expected = matcher.match(reduced);
        for (int i = 0; i < reduced.length; i++) {
            reduced[i] *= 7.0f;
        }
        final SpectrumMatcher.Match match = matcher.match(reduced);
        assertEquals(expected.depth, match.depth, 0.0);
        assertEquals(expected.quality, match.quality, 1e-4);
        assertEquals(expected.gain, match.gain, 1e-3 * expected.gain);
    }

    /** Zeros around a tile give more bins, but no more information. */
    @Test
    public void testPaddingAddsNoInformation() {
        final SimulatedSwell swell = new SimulatedSwell(1, 15.0, 0.25);
        final double[] gains = new double[2];
        final double[] qualities = new double[2];
        for (int i = 0; i < 2; i++) {
            final int n = i == 0 ? 256 : 260; // the second is padded to 512
            final double[][][] spectra = new double[2][][];
            for (int s = 0; s < 2; s++) {
                final float[] image = swell.createImage(n, n, 10.0, s == 0 ? 1000.0 : 15.0);
                final double[][] tile = new double[n][n];
                for (int p = 0; p < image.length; p++) {
                    tile[p / n][p % n] = image[p];
                }
                spectra[s] = SpectralEstimator.normalizedSpectrum(tile, null, 10.0, 10.0, MIN_WAVELENGTH, MAX_WAVELENGTH);
            }
            final SpectralEstimator.Peak peak = SpectralEstimator.findPeak(spectra[0], 1.0, 10.0, 10.0, MIN_WAVELENGTH, MAX_WAVELENGTH);
            final SpectrumMatcher matcher = new SpectrumMatcher(spectra[0], 10.0, 10.0, 10.0 * n, peak, MIN_WAVELENGTH, MAX_WAVELENGTH);
            final SpectrumMatcher.Match match = matcher.match(matcher.reduce(spectra[1]));
            assertEquals(15.0, match.depth, 4.0);
            gains[i] = match.gain;
            qualities[i] = match.quality;
        }
        assertEquals(1.0, gains[1] / gains[0], 0.4);
        assertEquals(qualities[0], qualities[1], 0.1);
    }

    /** The quality is lower where the depth hardly changes the waves. */
    @Test
    public void testQualityFallsWithDepth() {
        final SimulatedSwell swell = new SimulatedSwell(1, 12.0, 0.25);
        final SpectrumMatcher matcher = createMatcher(meanSpectrum(swell, 1000.0, 10.0), 10.0);
        final double shallow = matcher.match(matcher.reduce(meanSpectrum(swell, 12.0, 10.0))).quality;
        final double deep = matcher.match(matcher.reduce(meanSpectrum(swell, 60.0, 10.0))).quality;
        assertTrue(shallow + " " + deep, shallow <= 1.0 && deep < shallow - 0.005);
    }
}
