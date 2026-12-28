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

/** WGS84 geodetic ↔ ECEF conversions (angles in degrees, metres). */
public final class Wgs84 {

    public static final double A = 6378137.0;
    public static final double B = 6356752.314245179;
    public static final double E2 = 1.0 - (B * B) / (A * A);

    private Wgs84() {
    }

    public static double[] ecef(double latDeg, double lonDeg, double h) {
        final double lat = Math.toRadians(latDeg), lon = Math.toRadians(lonDeg);
        final double sin = Math.sin(lat), cos = Math.cos(lat);
        final double n = A / Math.sqrt(1 - E2 * sin * sin);
        return new double[]{(n + h) * cos * Math.cos(lon), (n + h) * cos * Math.sin(lon), (n * (1 - E2) + h) * sin};
    }

    /** {lat°, lon°, h} of an ECEF point (iterative, converges to sub-mm). */
    public static double[] geodetic(double[] p) {
        final double rho = Math.hypot(p[0], p[1]);
        double lat = Math.atan2(p[2], rho * (1 - E2));
        double h = 0;
        for (int i = 0; i < 10; i++) {
            final double sin = Math.sin(lat);
            final double n = A / Math.sqrt(1 - E2 * sin * sin);
            h = rho / Math.cos(lat) - n;
            lat = Math.atan2(p[2], rho * (1 - E2 * n / (n + h)));
        }
        return new double[]{Math.toDegrees(lat), Math.toDegrees(Math.atan2(p[1], p[0])), h};
    }

    /** Outward unit ellipsoid normal at geodetic (lat°, lon°). */
    public static double[] normal(double latDeg, double lonDeg) {
        final double lat = Math.toRadians(latDeg), lon = Math.toRadians(lonDeg);
        return new double[]{Math.cos(lat) * Math.cos(lon), Math.cos(lat) * Math.sin(lon), Math.sin(lat)};
    }
}
