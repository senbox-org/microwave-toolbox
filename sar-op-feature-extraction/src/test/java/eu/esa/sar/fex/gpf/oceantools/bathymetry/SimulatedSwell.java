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

import java.util.Random;

/**
 * Speckled images of a swell of many periods and directions, built wave by wave. Radar images the slope of the waves,
 * and the energy flux of each wave stays the same when it runs into shallow water.
 */
public final class SimulatedSwell {

    private static final double GRAVITY = 9.81;
    private static final int LOOKS = 4;

    private final Random random;
    private final double[] omega;
    private final double[] direction;
    private final double[] phase;
    private final double modulation;

    /** @param modulation standard deviation of the relative brightness in deep water; 0 gives speckle only */
    public SimulatedSwell(final long seed, final double period, final double modulation) {
        this(seed, period, modulation, 0.4, false);
    }

    private SimulatedSwell(final long seed, final double period, final double modulation, final double meanDirection,
                           final boolean broad) {
        random = new Random(seed);
        this.modulation = modulation;
        omega = new double[broad ? 240 : 60];
        direction = new double[omega.length];
        phase = new double[omega.length];
        for (int i = 0; i < omega.length; i++) {
            omega[i] = 2.0 * Math.PI / period * (broad ? drawFrequency() : 1.0 + 0.06 * random.nextGaussian());
            direction[i] = meanDirection + Math.toRadians(10.0) * random.nextGaussian();
            phase[i] = 2.0 * Math.PI * random.nextDouble();
        }
    }

    /** Real swell: a JONSWAP spectrum, which has waves much shorter than the peak but hardly any longer ones. */
    public static SimulatedSwell broad(final long seed, final double peakPeriod, final double modulation) {
        return new SimulatedSwell(seed, peakPeriod, modulation, 0.4, true);
    }

    /** @param direction radians from the x axis; 0.4 in the other simulations */
    public static SimulatedSwell inDirection(final long seed, final double period, final double modulation,
                                             final double direction) {
        return new SimulatedSwell(seed, period, modulation, direction, false);
    }

    /** Relative to the peak. All waves get the same slope, so their density is that of the slope spectrum. */
    private double drawFrequency() {
        while (true) {
            final double f = 0.6 + 1.6 * random.nextDouble();
            final double width = f < 1.0 ? 0.07 : 0.09;
            final double peak = Math.exp(-0.5 * (f - 1.0) * (f - 1.0) / (width * width));
            final double density = Math.exp(-1.25 * Math.pow(f, -4.0)) * Math.pow(3.3, peak) / f;
            if (random.nextDouble() * 1.2 < density) {
                return f;
            }
        }
    }

    /** Row-major intensity image of water of one depth. */
    public float[] createImage(final int width, final int height, final double spacing, final double depth) {
        final double[] wave = new double[width * height];
        for (int i = 0; i < omega.length; i++) {
            final double deep = omega[i] * omega[i] / GRAVITY;
            final double k = wavenumber(omega[i], depth);
            final double slope = modulation * Math.sqrt(2.0 / omega.length) * k / deep
                    * Math.sqrt(groupVelocity(omega[i], deep, 1e5) / groupVelocity(omega[i], k, depth));
            final double kx = k * Math.cos(direction[i]) * spacing;
            final double ky = k * Math.sin(direction[i]) * spacing;
            final double[] cos = new double[width];
            final double[] sin = new double[width];
            for (int x = 0; x < width; x++) {
                cos[x] = slope * Math.cos(kx * x + phase[i]);
                sin[x] = slope * Math.sin(kx * x + phase[i]);
            }
            for (int y = 0; y < height; y++) {
                final double cosY = Math.cos(ky * y);
                final double sinY = Math.sin(ky * y);
                for (int x = 0; x < width; x++) {
                    wave[y * width + x] += cos[x] * cosY - sin[x] * sinY; // cos(kx * x + ky * y + phase)
                }
            }
        }
        final float[] image = new float[wave.length];
        for (int i = 0; i < image.length; i++) {
            double speckle = 0.0;
            for (int look = 0; look < LOOKS; look++) {
                speckle -= Math.log(1.0 - random.nextDouble()) / LOOKS;
            }
            image[i] = (float) (0.05 * speckle * Math.max(0.05, 1.0 + wave[i]));
        }
        return image;
    }

    /**
     * Wind streaks: long, irregular stripes, here with a spacing of 1.1 to 3.6 times the given wavelength.
     *
     * @param modulation standard deviation of the relative brightness
     */
    public static void addStreaks(final float[] image, final int width, final double spacing, final double wavelength,
                                  final double modulation, final double meanDirection) {
        final Random random = new Random(11);
        final double[] kx = new double[40], ky = new double[40], phase = new double[40];
        for (int i = 0; i < kx.length; i++) {
            final double k = 2.0 * Math.PI / (wavelength * (1.1 + 2.5 * random.nextDouble()));
            final double angle = meanDirection + Math.toRadians(12.0) * random.nextGaussian();
            kx[i] = k * Math.cos(angle) * spacing;
            ky[i] = k * Math.sin(angle) * spacing;
            phase[i] = 2.0 * Math.PI * random.nextDouble();
        }
        for (int i = 0; i < image.length; i++) {
            double streaks = 0.0;
            for (int j = 0; j < kx.length; j++) {
                streaks += Math.cos(kx[j] * (i % width) + ky[j] * (i / width) + phase[j]);
            }
            image[i] *= (float) Math.max(0.05, 1.0 + modulation * Math.sqrt(2.0 / kx.length) * streaks);
        }
    }

    /** By bisection of g*k*tanh(k*depth) = omega^2. */
    public static double wavenumber(final double omega, final double depth) {
        double low = 0.0;
        double high = 10.0;
        for (int i = 0; i < 60; i++) {
            final double k = 0.5 * (low + high);
            if (GRAVITY * k * Math.tanh(k * depth) < omega * omega) {
                low = k;
            } else {
                high = k;
            }
        }
        return low;
    }

    /** d(omega)/dk, numerically. */
    static double groupVelocity(final double omega, final double k, final double depth) {
        final double dk = 1e-5 * k;
        return (Math.sqrt(GRAVITY * (k + dk) * Math.tanh((k + dk) * depth)) - omega) / dk;
    }
}
