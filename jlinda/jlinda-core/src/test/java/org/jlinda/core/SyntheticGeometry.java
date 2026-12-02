/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. https://www.skywatch.com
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
package org.jlinda.core;

/**
 * Synthetic repeat-pass geometry for tests that need orbits and image metadata without data files: a circular
 * polar orbit (no Earth rotation, so zero Doppler in this frame), ERS-like default {@link SLCImage} timing, and
 * secondary orbits that are the primary shifted by a fixed vector.
 */
public final class SyntheticGeometry {

    private static final double MU = 3.986004418e14;
    private static final double R = 7.07e6;
    private static final double OMEGA = Math.sqrt(MU / (R * R * R));
    private static final double INC = Math.toRadians(98.18);
    private static final double T0 = 36000.0;          // first state vector, seconds of day
    private static final double T_AZI1 = T0 + 15.0;    // first image line
    private static final int N_VECTORS = 41;           // 1 s apart, covers the image with margin

    public static final Window DATA_WINDOW = new Window(1, 5000, 1, 5000);

    private SyntheticGeometry() {
    }

    private static double[] position(double t) {
        final double th = OMEGA * (t - T0) + 0.7;
        return new double[]{R * Math.cos(th), R * Math.sin(th) * Math.cos(INC), R * Math.sin(th) * Math.sin(INC)};
    }

    private static double[] velocity(double t) {
        final double th = OMEGA * (t - T0) + 0.7;
        final double s = R * OMEGA;
        return new double[]{-s * Math.sin(th), s * Math.cos(th) * Math.cos(INC), s * Math.cos(th) * Math.sin(INC)};
    }

    private static double[] unit(double[] a) {
        final double n = Math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]);
        return new double[]{a[0] / n, a[1] / n, a[2] / n};
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    private static double sceneCentreTime() {
        return T_AZI1 + DATA_WINDOW.lines() / 2.0 / new SLCImage().getPRF();
    }

    /** Up and right-looking unit vectors at the scene centre time. */
    private static double[][] localAxes() {
        final double t = sceneCentreTime();
        final double[] up = unit(position(t));
        final double[] right = unit(cross(velocity(t), up));
        return new double[][]{up, right};
    }

    /** Offset vector of {@code up} metres radially and {@code across} metres towards the look direction. */
    public static double[] offset(double up, double across) {
        final double[][] axes = localAxes();
        return new double[]{
                up * axes[0][0] + across * axes[1][0],
                up * axes[0][1] + across * axes[1][1],
                up * axes[0][2] + across * axes[1][2]};
    }

    /** The primary orbit shifted by {@code offset} (metres, Earth-fixed). */
    public static Orbit orbit(double[] offset) {
        final double[][] sv = new double[N_VECTORS][];
        for (int i = 0; i < N_VECTORS; i++) {
            final double t = T0 + i;
            final double[] p = position(t);
            sv[i] = new double[]{t, p[0] + offset[0], p[1] + offset[1], p[2] + offset[2]};
        }
        return new Orbit(sv, 3);
    }

    public static Orbit primaryOrbit() {
        return orbit(new double[3]);
    }

    /** ERS-like default image over {@link #DATA_WINDOW}, right-looking from the primary orbit. */
    public static SLCImage image() {
        final SLCImage img = new SLCImage();
        img.settAzi1(T_AZI1);
        img.setCurrentWindow(new Window(DATA_WINDOW));

        // first guess for the geocoding: about 4 degrees of Earth angle to the right of the ground track
        final double[][] axes = localAxes();
        final double a = Math.toRadians(4.0);
        final double[] g = unit(new double[]{
                axes[0][0] * Math.cos(a) + axes[1][0] * Math.sin(a),
                axes[0][1] * Math.cos(a) + axes[1][1] * Math.sin(a),
                axes[0][2] * Math.cos(a) + axes[1][2] * Math.sin(a)});
        final GeoPoint centre = new GeoPoint();
        centre.lat = Math.toDegrees(Math.asin(g[2]));
        centre.lon = Math.toDegrees(Math.atan2(g[1], g[0]));
        img.setApproxGeoCentreOriginal(centre);
        return img;
    }
}
