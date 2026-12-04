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

import static eu.esa.sar.commons.sicd.TestSicdOrbit.ecf;
import static org.junit.Assert.*;

public class TestSicdProjection {

    static final String[] FILES = {"umbra05_20230508_sicd.xml", "umbra09_20250109_sicd.xml"};

    static double dist(double[] a, double[] b) {
        return Math.sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]));
    }

    @Test
    @STTM("SNAP-4345")
    public void scpPixelIsScp() throws Exception {
        for (String f : FILES) {
            SicdMetadata s = TestSicdMetadata.load(f);
            SicdProjection p = new SicdProjection(s);
            int[] scp = s.scpPixel();
            assertEquals(f, 0, dist(p.imageToHae(scp[0], scp[1], s.scpLlh()[2]), s.scpEcf()), 1e-3);
            double[] rc = p.sceneToImage(s.scpEcf());
            assertEquals(f, scp[0], rc[0], 1e-6);
            assertEquals(f, scp[1], rc[1], 1e-6);
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void imageToHaeRoundTrips() throws Exception {
        for (String f : FILES) {
            SicdMetadata s = TestSicdMetadata.load(f);
            SicdProjection p = new SicdProjection(s);
            int nr = s.numRows(), nc = s.numCols();
            for (double h : new double[]{s.scpLlh()[2], s.scpLlh()[2] + 400}) {
                for (double[] rc : new double[][]{{0, 0}, {nr - 1, 0}, {0, nc - 1}, {nr - 1, nc - 1}, {123.4, 4567.8}}) {
                    double[] g = p.imageToHae(rc[0], rc[1], h);
                    assertEquals(f, h, Wgs84.geodetic(g)[2], 1e-3);
                    double[] back = p.sceneToImage(g);
                    assertEquals(f, rc[0], back[0], 1e-4);
                    assertEquals(f, rc[1], back[1], 1e-4);
                }
            }
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void sceneToImageKeepsRangeAndRangeRate() throws Exception {
        SicdMetadata s = TestSicdMetadata.load("umbra05_20230508_sicd.xml");
        SicdProjection p = new SicdProjection(s);
        double[] llh = s.scpLlh();
        double[] scene = ecf(llh[0] + 0.004, llh[1] - 0.003, llh[2] + 350);
        double[] rc = p.sceneToImage(scene);
        double[] c = p.rRdot(rc[0], rc[1]);
        double[] arp = {c[3], c[4], c[5]}, varp = {c[6], c[7], c[8]};
        double r = dist(scene, arp);
        assertEquals(c[1], r, 1e-4);
        double d = 0;
        for (int k = 0; k < 3; k++) {
            d += varp[k] * (arp[k] - scene[k]);
        }
        assertEquals(c[2], d / r, 1e-5);
    }

    /** Reference values from NGA sarpy 2.1.1 point_projection (ground_to_image / image_to_ground HAE). */
    @Test
    @STTM("SNAP-4345")
    public void matchesSarpyReferenceProjection() throws Exception {
        SicdMetadata s05 = TestSicdMetadata.load("umbra05_20230508_sicd.xml");
        SicdProjection p05 = new SicdProjection(s05);
        double hae05 = s05.scpLlh()[2];
        double[][] icp = s05.imageCorners();
        double[][] icpPix = {{14.025, -20.058}, {42.819, 12356.773}, {8777.953, 12343.376}, {8807.264, -5.978}};
        for (int k = 0; k < 4; k++) {
            double[] rc = p05.sceneToImage(ecf(icp[k][0], icp[k][1], hae05));
            assertEquals("ICP" + (k + 1), icpPix[k][0], rc[0], 0.01);
            assertEquals("ICP" + (k + 1), icpPix[k][1], rc[1], 0.01);
        }
        assertEquals(0, dist(p05.imageToHae(8763, 12362, hae05),
                new double[]{978897.6159, -5661617.5072, 2759917.9034}), 0.01);
        assertEquals(0, dist(p05.imageToHae(123.4, 4567.8, hae05 + 400),
                new double[]{978854.2749, -5663930.9036, 2756134.5667}), 0.01);

        SicdMetadata s09 = TestSicdMetadata.load("umbra09_20250109_sicd.xml");
        SicdProjection p09 = new SicdProjection(s09);
        double hae09 = s09.scpLlh()[2];
        assertEquals(0, dist(p09.imageToHae(0, 16383, hae09),
                new double[]{-2329756.4336, 4764925.7094, -3530950.1720}), 0.01);
        assertEquals(0, dist(p09.imageToHae(13309, 0, hae09 + 400),
                new double[]{-2330527.1070, 4759790.1577, -3538036.5793}), 0.01);
    }
}
