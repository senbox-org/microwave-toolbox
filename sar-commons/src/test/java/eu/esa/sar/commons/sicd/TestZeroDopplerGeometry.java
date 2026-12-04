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

import static eu.esa.sar.commons.sicd.TestSicdProjection.dist;
import static org.junit.Assert.*;

public class TestZeroDopplerGeometry {

    @Test
    @STTM("SNAP-4345")
    public void groundPointSatisfiesRangeDopplerAndHeight() throws Exception {
        SicdMetadata s = TestSicdMetadata.load("umbra05_20230508_sicd.xml");
        EcefOrbitPropagator o = SicdOrbit.propagator(s);
        double[] scp = s.scpEcf();
        double tzd = SicdOrbit.zeroDopplerTime(o, scp, s.scpTime());
        double[] st = o.state(tzd);
        double r0 = dist(scp, st);
        double hae = s.scpLlh()[2];

        assertEquals(0, dist(ZeroDopplerGeometry.groundPoint(st, r0, hae, scp), scp), 0.05);

        double[] g = ZeroDopplerGeometry.groundPoint(st, r0 + 500, hae + 200, scp);
        assertEquals(r0 + 500, dist(g, st), 1e-4);
        assertEquals(0, TestSicdOrbit.cosine(g, st), 1e-10);
        assertEquals(hae + 200, Wgs84.geodetic(g)[2], 1e-3);
    }

    /**
     * Pixel → scene (SICD projection at height h) → zero-Doppler (t, R) → scene (zero-Doppler geolocation at h)
     * closes to the centimetre. Note the PFA↔zero-Doppler mapping is NOT height independent (Umbra squint
     * ~10–27° in these files: 500 m of height moves the SICD pixel by ~15 rows / ~52 cols), so the reformat needs terrain height.
     */
    @Test
    @STTM("SNAP-4345")
    public void sicdAndZeroDopplerGeolocationAgree() throws Exception {
        for (String f : TestSicdProjection.FILES) {
            SicdMetadata s = TestSicdMetadata.load(f);
            EcefOrbitPropagator o = SicdOrbit.propagator(s);
            SicdProjection p = new SicdProjection(s);
            for (double dh : new double[]{0, 600}) {
                double h = s.scpLlh()[2] + dh;
                for (double[] rc : new double[][]{{10, 20}, {s.numRows() - 5.5, s.numCols() / 2.0}}) {
                    double[] scene = p.imageToHae(rc[0], rc[1], h);
                    double tzd = SicdOrbit.zeroDopplerTime(o, scene, s.scpTime());
                    double[] st = o.state(tzd);
                    double[] g = ZeroDopplerGeometry.groundPoint(st, dist(scene, st), h, s.scpEcf());
                    assertEquals(f + " dh=" + dh, 0, dist(g, scene), 0.01);
                }
            }
        }
    }
}
