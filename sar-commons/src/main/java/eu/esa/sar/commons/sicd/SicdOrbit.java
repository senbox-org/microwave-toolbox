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

import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.OrbitStateVector;
import org.esa.snap.engine_utilities.datamodel.PosVector;
import org.esa.snap.engine_utilities.eo.GeoUtils;

/**
 * Orbit state vectors for a SICD that span both the processed aperture and the zero-Doppler
 * times of the scene corners. Squinted spotlights reach zero-Doppler tens of seconds outside
 * the aperture, beyond what the ARP polynomial can be extrapolated, so the orbit is propagated
 * (J2) from the ARP state at SCP time. All times are seconds since CollectStart.
 */
public final class SicdOrbit {

    public static final double OSV_SPACING_S = 1.0;
    public static final double MARGIN_S = 10.0;
    public static final double SEARCH_HALF_WINDOW_S = 120.0;

    private static final double SCAN_STEP_S = 1.0;
    private static final double TIME_TOL_S = 1e-6;

    private SicdOrbit() {
    }

    public static EcefOrbitPropagator propagator(SicdMetadata s) {
        final double t = s.scpTime();
        return new EcefOrbitPropagator(t, s.arpPos(t), s.arpVel(t));
    }

    /** Time at which (P - X(t))·V(t) = 0, searched within tGuess ± SEARCH_HALF_WINDOW_S. */
    public static double zeroDopplerTime(EcefOrbitPropagator orbit, double[] pointEcf, double tGuess) {
        final double fGuess = doppler(orbit, pointEcf, tGuess);
        if (fGuess == 0.0) {
            return tGuess;
        }
        for (double d = SCAN_STEP_S; d <= SEARCH_HALF_WINDOW_S; d += SCAN_STEP_S) {
            for (int side = -1; side <= 1; side += 2) {
                final double inner = tGuess + side * (d - SCAN_STEP_S);
                final double outer = tGuess + side * d;
                final double fInner = doppler(orbit, pointEcf, inner);
                final double fOuter = doppler(orbit, pointEcf, outer);
                if (Math.signum(fInner) != Math.signum(fOuter)) {
                    return bisect(orbit, pointEcf, Math.min(inner, outer), Math.max(inner, outer));
                }
            }
        }
        throw new IllegalArgumentException("zero-Doppler time not found within ±"
                + (int) SEARCH_HALF_WINDOW_S + " s of COA");
    }

    public static OrbitStateVector[] stateVectors(SicdMetadata s) {
        final EcefOrbitPropagator orbit = propagator(s);
        final double h = s.scpLlh()[2];
        double tMin = s.tStartProc();
        double tMax = s.tEndProc();
        for (double[] c : s.imageCorners()) {
            final PosVector p = new PosVector();
            GeoUtils.geo2xyzWGS84(c[0], c[1], h, p);
            final double tzd = zeroDopplerTime(orbit, new double[]{p.x, p.y, p.z}, s.scpTime());
            tMin = Math.min(tMin, tzd);
            tMax = Math.max(tMax, tzd);
        }
        return stateVectors(s, tMin, tMax);
    }

    /** One OSV per second over [floor(tMin - MARGIN_S), ceil(tMax + MARGIN_S)], times in s since CollectStart. */
    public static OrbitStateVector[] stateVectors(SicdMetadata s, double tMin, double tMax) {
        final EcefOrbitPropagator orbit = propagator(s);
        final double start = Math.floor(tMin - MARGIN_S);
        final double end = Math.ceil(tMax + MARGIN_S);
        final int n = (int) Math.round((end - start) / OSV_SPACING_S) + 1;

        final double mjd0 = s.collectStart().getMJD();
        final OrbitStateVector[] osv = new OrbitStateVector[n];
        for (int i = 0; i < n; i++) {
            final double t = start + i * OSV_SPACING_S;
            final double[] st = orbit.state(t);
            osv[i] = new OrbitStateVector(new ProductData.UTC(mjd0 + t / 86400.0),
                    st[0], st[1], st[2], st[3], st[4], st[5]);
        }
        return osv;
    }

    private static double bisect(EcefOrbitPropagator orbit, double[] p, double lo, double hi) {
        double fLo = doppler(orbit, p, lo);
        while (hi - lo > TIME_TOL_S) {
            final double mid = 0.5 * (lo + hi);
            final double fMid = doppler(orbit, p, mid);
            if (Math.signum(fMid) == Math.signum(fLo)) {
                lo = mid;
                fLo = fMid;
            } else {
                hi = mid;
            }
        }
        return 0.5 * (lo + hi);
    }

    private static double doppler(EcefOrbitPropagator orbit, double[] p, double t) {
        final double[] st = orbit.state(t);
        return (p[0] - st[0]) * st[3] + (p[1] - st[1]) * st[4] + (p[2] - st[2]) * st[5];
    }
}
