/*
 * Copyright (C) 2026 SkyWatch Space Applications Inc. https://www.skywatch.com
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
package eu.esa.sar.commons.sicd;

/**
 * Zero-Doppler range geolocation onto the WGS84 ellipsoid raised by a geodetic height.
 */
public final class ZeroDopplerGeometry {


    private ZeroDopplerGeometry() {
    }

    /**
     * ECEF point at slant range {@code range} from the platform, on its zero-Doppler plane, at geodetic
     * height {@code height}; the solution on the side of {@code guess}.
     *
     * @param state {x, y, z, vx, vy, vz} of the platform (ECEF)
     */
    public static double[] groundPoint(double[] state, double range, double height, double[] guess) {
        double hEff = height;
        double[] s = guess.clone();
        for (int outer = 0; outer < 5; outer++) {
            s = solve(state, range, hEff, s);
            final double err = height - geodeticHeight(s);
            hEff += err;
            if (Math.abs(err) < 1e-4) {
                break;
            }
        }
        return s;
    }

    private static double[] solve(double[] st, double range, double h, double[] s0) {
        final double a2 = (Wgs84.A + h) * (Wgs84.A + h);
        final double b2 = (Wgs84.B + h) * (Wgs84.B + h);
        final double[] s = s0.clone();
        for (int it = 0; it < 50; it++) {
            final double dx = s[0] - st[0], dy = s[1] - st[1], dz = s[2] - st[2];
            final double f1 = dx * st[3] + dy * st[4] + dz * st[5];
            final double f2 = dx * dx + dy * dy + dz * dz - range * range;
            final double f3 = (s[0] * s[0] + s[1] * s[1]) / a2 + s[2] * s[2] / b2 - 1.0;
            final double[][] j = {
                    {st[3], st[4], st[5]},
                    {2 * dx, 2 * dy, 2 * dz},
                    {2 * s[0] / a2, 2 * s[1] / a2, 2 * s[2] / b2}};
            final double[] step = solve3(j, new double[]{-f1, -f2, -f3});
            s[0] += step[0];
            s[1] += step[1];
            s[2] += step[2];
            if (Math.abs(step[0]) + Math.abs(step[1]) + Math.abs(step[2]) < 1e-6) {
                break;
            }
        }
        return s;
    }

    /** Geodetic height of an ECEF point (WGS84). */
    public static double geodeticHeight(double[] p) {
        return Wgs84.geodetic(p)[2];
    }

    private static double[] solve3(double[][] m, double[] b) {
        final double d = det3(m);
        final double[] x = new double[3];
        for (int c = 0; c < 3; c++) {
            final double[][] mc = {m[0].clone(), m[1].clone(), m[2].clone()};
            for (int r = 0; r < 3; r++) {
                mc[r][c] = b[r];
            }
            x[c] = det3(mc) / d;
        }
        return x;
    }

    private static double det3(double[][] m) {
        return m[0][0] * (m[1][1] * m[2][2] - m[1][2] * m[2][1])
                - m[0][1] * (m[1][0] * m[2][2] - m[1][2] * m[2][0])
                + m[0][2] * (m[1][0] * m[2][1] - m[1][1] * m[2][0]);
    }
}
