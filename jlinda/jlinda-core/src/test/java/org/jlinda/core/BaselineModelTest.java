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

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * {@link Baseline#model} fits Bperp, Bpar, look angle and incidence angle with one normal matrix and four
 * right-hand sides. The fitted model must reproduce the exact geometry at points across the scene and at two
 * heights; a wrong factor, solve or right-hand side shows up as metres or degrees of error.
 */
public class BaselineModelTest {

    private static final double[] LINES = {1, 2500, 4999};
    private static final double[] PIXELS = {1, 2500, 4999};
    private static final double[] HEIGHTS = {0, 3000};

    // The model is quadratic in line, pixel and height, so it misses the exact geometry by its fitting error:
    // 13 mm and 8e-5 rad at the swath edges, 2e-6 rad at the centre. A wrong solve is off by metres and tenths
    // of a radian (look and incidence angle differ by 0.07 rad here).
    private static final double BASELINE_TOL = 0.02;     // m
    private static final double ANGLE_TOL = 1e-4;        // rad

    @Test
    public void modelReproducesExactGeometry() throws Exception {
        final SLCImage master = SyntheticGeometry.image();
        final SLCImage slave = SyntheticGeometry.image();
        final Orbit refOrbit = SyntheticGeometry.primaryOrbit();
        final Orbit secOrbit = SyntheticGeometry.orbit(SyntheticGeometry.offset(80.0, 150.0));

        final Baseline baseline = new Baseline();
        baseline.model(master, slave, refOrbit, secOrbit);

        double minBperp = Double.POSITIVE_INFINITY;
        for (double line : LINES) {
            for (double pixel : PIXELS) {
                for (double height : HEIGHTS) {
                    final Point p = refOrbit.lph2xyz(line, pixel, height, master);
                    final Point m = refOrbit.getXYZ(master.line2ta(line));
                    final Point s = secOrbit.getXYZ(secOrbit.xyz2t(p, slave).y);

                    final double b = m.min(s).norm();
                    final double bPar = m.min(p).norm() - s.min(p).norm();
                    final double theta = m.angle(m.min(p));
                    final double bPerpAbs = Math.sqrt(b * b - bPar * bPar);
                    final double bPerp = theta > m.angle(s.min(p)) ? bPerpAbs : -bPerpAbs;
                    final double thetaInc = p.angle(m.min(p));

                    final String at = " at l,p,h = " + line + "," + pixel + "," + height;
                    assertEquals("Bperp" + at, bPerp, baseline.getBperp(line, pixel, height), BASELINE_TOL);
                    assertEquals("Bpar" + at, bPar, baseline.getBpar(line, pixel, height), BASELINE_TOL);
                    assertEquals("theta" + at, theta, baseline.getTheta(line, pixel, height), ANGLE_TOL);
                    assertEquals("thetaInc" + at, thetaInc, baseline.getThetaInc(line, pixel, height), ANGLE_TOL);
                    minBperp = Math.min(minBperp, Math.abs(bPerp));
                }
            }
        }
        assertTrue("test geometry must have a real perpendicular baseline", minBperp > 50.0);
    }
}
