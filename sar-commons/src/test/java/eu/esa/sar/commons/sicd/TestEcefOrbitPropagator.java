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

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class TestEcefOrbitPropagator {

    static double dist(double[] state, int offset, double[] ref) {
        final double dx = state[offset] - ref[0], dy = state[offset + 1] - ref[1], dz = state[offset + 2] - ref[2];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static double[] slice(double[] a, int offset) {
        return new double[]{a[offset], a[offset + 1], a[offset + 2]};
    }

    @Test
    @STTM("SNAP-4345")
    public void reproducesArpPolyOverCollect() throws Exception {
        SicdMetadata s = TestSicdMetadata.load("umbra05_20230508_sicd.xml");
        EcefOrbitPropagator p = new EcefOrbitPropagator(s.scpTime(), s.arpPos(s.scpTime()), s.arpVel(s.scpTime()));
        for (double t = s.tStartProc(); t <= s.tEndProc(); t += 0.1) {
            double[] st = p.state(t);
            assertEquals("pos at t=" + t, 0, dist(st, 0, s.arpPos(t)), 0.05);
            assertEquals("vel at t=" + t, 0, dist(st, 3, s.arpVel(t)), 0.01);
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void forwardThenBackwardReturnsToStart() {
        double[] r0 = {790711.4888327046, -6336300.393937549, 2606559.2367319716};
        double[] v0 = {-1875.9833027251009, 2643.0, 6965.0};
        EcefOrbitPropagator fwd = new EcefOrbitPropagator(0, r0, v0);
        double[] s45 = fwd.state(45.0);
        EcefOrbitPropagator back = new EcefOrbitPropagator(45.0, slice(s45, 0), slice(s45, 3));
        assertEquals(0, dist(back.state(0.0), 0, r0), 1e-4);
    }
}
