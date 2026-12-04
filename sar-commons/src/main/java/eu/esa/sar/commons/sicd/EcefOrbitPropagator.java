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
 * Two-body + J2 orbit propagation in the rotating ECEF frame (fixed-step RK4).
 * Used to extend a short spotlight aperture (a few seconds of ARP polynomial) to the
 * zero-Doppler times of a squinted scene, tens of seconds away.
 */
public final class EcefOrbitPropagator {

    public static final double GM = 3.986004418e14;
    public static final double J2 = 1.08262668e-3;
    public static final double RE = 6378137.0;
    public static final double OMEGA = 7.2921150e-5;
    public static final double STEP_S = 0.1;

    private final double t0;
    private final double[] state0;

    public EcefOrbitPropagator(double t0, double[] pos0, double[] vel0) {
        this.t0 = t0;
        this.state0 = new double[]{pos0[0], pos0[1], pos0[2], vel0[0], vel0[1], vel0[2]};
    }

    /** ECEF state {x,y,z,vx,vy,vz} at time t (same time base as t0); forward or backward. */
    public double[] state(double t) {
        double[] s = state0.clone();
        final double span = t - t0;
        final int fullSteps = (int) Math.floor(Math.abs(span) / STEP_S);
        final double h = Math.signum(span) * STEP_S;
        for (int i = 0; i < fullSteps; i++) {
            s = rk4(s, h);
        }
        final double rest = span - fullSteps * h;
        if (rest != 0.0) {
            s = rk4(s, rest);
        }
        return s;
    }

    private static double[] rk4(double[] s, double h) {
        final double[] k1 = derivative(s);
        final double[] k2 = derivative(axpy(s, k1, h / 2));
        final double[] k3 = derivative(axpy(s, k2, h / 2));
        final double[] k4 = derivative(axpy(s, k3, h));
        final double[] out = new double[6];
        for (int i = 0; i < 6; i++) {
            out[i] = s[i] + h / 6.0 * (k1[i] + 2 * k2[i] + 2 * k3[i] + k4[i]);
        }
        return out;
    }

    private static double[] axpy(double[] s, double[] k, double h) {
        final double[] out = new double[6];
        for (int i = 0; i < 6; i++) {
            out[i] = s[i] + h * k[i];
        }
        return out;
    }

    private static double[] derivative(double[] s) {
        final double x = s[0], y = s[1], z = s[2], vx = s[3], vy = s[4];
        final double r2 = x * x + y * y + z * z;
        final double r = Math.sqrt(r2);
        final double k = -GM / (r2 * r);
        final double f = 1.5 * J2 * (RE * RE) / r2;
        final double q = 5.0 * z * z / r2;
        final double ax = k * x * (1 - f * (q - 1)) + 2 * OMEGA * vy + OMEGA * OMEGA * x;
        final double ay = k * y * (1 - f * (q - 1)) - 2 * OMEGA * vx + OMEGA * OMEGA * y;
        final double az = k * z * (1 - f * (q - 3));
        return new double[]{s[3], s[4], s[5], ax, ay, az};
    }
}
