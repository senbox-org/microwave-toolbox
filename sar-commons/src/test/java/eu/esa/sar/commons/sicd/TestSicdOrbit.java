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
import org.esa.snap.engine_utilities.datamodel.OrbitStateVector;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.esa.snap.engine_utilities.datamodel.PosVector;
import org.junit.Test;

import static org.junit.Assert.*;

public class TestSicdOrbit {

    /** Normalised Doppler: (P - X)·V / (|P - X| |V|). */
    static double cosine(double[] p, double[] st) {
        final double dx = p[0] - st[0], dy = p[1] - st[1], dz = p[2] - st[2];
        final double dot = dx * st[3] + dy * st[4] + dz * st[5];
        final double n1 = Math.sqrt(dx * dx + dy * dy + dz * dz);
        final double n2 = Math.sqrt(st[3] * st[3] + st[4] * st[4] + st[5] * st[5]);
        return dot / (n1 * n2);
    }

    static double sec(OrbitStateVector osv, SicdMetadata s) {
        return (osv.time_mjd - s.collectStart().getMJD()) * 86400.0;
    }

    static double[] ecf(double lat, double lon, double h) {
        final PosVector v = new PosVector();
        GeoUtils.geo2xyzWGS84(lat, lon, h, v);
        return new double[]{v.x, v.y, v.z};
    }

    @Test
    @STTM("SNAP-4345")
    public void zeroDopplerOfScpIsSquintOffsetAfterCoa() throws Exception {
        SicdMetadata s = TestSicdMetadata.load("umbra05_20230508_sicd.xml");
        EcefOrbitPropagator o = SicdOrbit.propagator(s);
        double tzd = SicdOrbit.zeroDopplerTime(o, s.scpEcf(), s.scpTime());
        assertTrue("tzd=" + tzd, tzd > 35 && tzd < 50);
        assertEquals(0, cosine(s.scpEcf(), o.state(tzd)), 1e-7);
    }

    @Test
    @STTM("SNAP-4345")
    public void stateVectorsCoverCollectAndAllCornerZeroDopplerTimes() throws Exception {
        SicdMetadata s = TestSicdMetadata.load("umbra05_20230508_sicd.xml");
        OrbitStateVector[] osv = SicdOrbit.stateVectors(s);
        double t0 = sec(osv[0], s), tN = sec(osv[osv.length - 1], s);
        assertTrue("t0=" + t0, t0 <= s.tStartProc() - SicdOrbit.MARGIN_S + 1e-6);
        assertTrue("tN=" + tN, tN >= s.tEndProc() + SicdOrbit.MARGIN_S - 1e-6);

        EcefOrbitPropagator o = SicdOrbit.propagator(s);
        double h = s.scpLlh()[2];
        for (double[] c : s.imageCorners()) {
            double tzd = SicdOrbit.zeroDopplerTime(o, ecf(c[0], c[1], h), s.scpTime());
            assertTrue("corner tzd=" + tzd + " span [" + t0 + "," + tN + "]",
                    tzd >= t0 + SicdOrbit.MARGIN_S - 1e-6 && tzd <= tN - SicdOrbit.MARGIN_S + 1e-6);
        }
        for (int i = 1; i < osv.length; i++) {
            assertEquals(1.0, sec(osv[i], s) - sec(osv[i - 1], s), 1e-5); // MJD double resolution ~1e-6 s
        }

        // OSV nearest SCP time, re-propagated to SCP time, matches ARPPoly
        OrbitStateVector near = osv[0];
        for (OrbitStateVector v : osv) {
            if (Math.abs(sec(v, s) - s.scpTime()) < Math.abs(sec(near, s) - s.scpTime())) near = v;
        }
        EcefOrbitPropagator fromOsv = new EcefOrbitPropagator(sec(near, s),
                new double[]{near.x_pos, near.y_pos, near.z_pos}, new double[]{near.x_vel, near.y_vel, near.z_vel});
        double[] st = fromOsv.state(s.scpTime());
        double[] ref = s.arpPos(s.scpTime());
        assertEquals(0, Math.hypot(Math.hypot(st[0] - ref[0], st[1] - ref[1]), st[2] - ref[2]), 0.05);
    }

    @Test
    @STTM("SNAP-4345")
    public void zeroDopplerOutsideSearchWindowThrows() throws Exception {
        SicdMetadata s = TestSicdMetadata.load("umbra05_20230508_sicd.xml");
        EcefOrbitPropagator o = SicdOrbit.propagator(s);
        double[] st = o.state(s.scpTime());
        double vn = Math.sqrt(st[3] * st[3] + st[4] * st[4] + st[5] * st[5]);
        double[] far = new double[3];
        for (int k = 0; k < 3; k++) far[k] = st[k] + 3.0e6 * st[k + 3] / vn;
        try {
            SicdOrbit.zeroDopplerTime(o, far, s.scpTime());
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("zero-Doppler"));
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void stateVectorsOverExplicitSpanAddMargin() throws Exception {
        SicdMetadata s = TestSicdMetadata.load("umbra05_20230508_sicd.xml");
        OrbitStateVector[] osv = SicdOrbit.stateVectors(s, 50.3, 60.2);
        assertEquals(40.0, sec(osv[0], s), 1e-5);
        assertEquals(71.0, sec(osv[osv.length - 1], s), 1e-5);
        assertEquals(32, osv.length);
    }
}
