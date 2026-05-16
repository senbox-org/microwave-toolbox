/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 */
package eu.esa.sar.sar.gpf.reformat;

import org.junit.Test;
import static org.junit.Assert.*;

public class TestInversePFAKernel {

    private static final int SIDE_RIGHT = +1;
    private static final int SIDE_LEFT  = -1;

    // ===== groundPlaneIntersection =====

    @Test
    public void groundPlaneIntersection_at_nadir_is_arp_xy_zero_z() {
        double H = 600_000.0;
        double[] arpPos = {0, 0, H};
        double[] arpVel = {0, 7500, 0};
        double slantRange = H;
        double[] planeAnchor = {0, 0, 0};
        double[] planeNormal = {0, 0, 1};
        double[] p = InversePFAKernel.groundPlaneIntersection(
                arpPos, arpVel, slantRange, planeAnchor, planeNormal, SIDE_RIGHT);
        assertArrayEquals(new double[]{0, 0, 0}, p, 1e-6);
    }

    @Test
    public void groundPlaneIntersection_right_side_picks_positive_x() {
        double H = 600_000.0;
        double R = 100_000.0;
        double slant = Math.sqrt(H*H + R*R);
        double[] p = InversePFAKernel.groundPlaneIntersection(
                new double[]{0, 0, H}, new double[]{0, 7500, 0},
                slant, new double[]{0, 0, 0}, new double[]{0, 0, 1}, SIDE_RIGHT);
        assertEquals(R, p[0], 1e-3);
        assertEquals(0, p[1], 1e-3);
        assertEquals(0, p[2], 1e-3);
    }

    @Test
    public void groundPlaneIntersection_left_side_picks_negative_x() {
        double H = 600_000.0;
        double R = 100_000.0;
        double slant = Math.sqrt(H*H + R*R);
        double[] p = InversePFAKernel.groundPlaneIntersection(
                new double[]{0, 0, H}, new double[]{0, 7500, 0},
                slant, new double[]{0, 0, 0}, new double[]{0, 0, 1}, SIDE_LEFT);
        assertEquals(-R, p[0], 1e-3);
    }

    @Test(expected = IllegalArgumentException.class)
    public void groundPlaneIntersection_throws_when_slant_too_small() {
        InversePFAKernel.groundPlaneIntersection(
                new double[]{0, 0, 600_000.0}, new double[]{0, 7500, 0},
                100_000.0, new double[]{0, 0, 0}, new double[]{0, 0, 1}, SIDE_RIGHT);
    }

    // ===== projectToImagePlane =====

    @Test
    public void projectToImagePlane_at_scp_returns_image_center() {
        double[] scp = {6378137, 0, 0};
        double[] uRow = {1, 0, 0};
        double[] uCol = {0, 1, 0};
        double ssRow = 0.5;
        double ssCol = 0.5;
        int nRow = 1000, nCol = 800;
        double[] rc = InversePFAKernel.projectToImagePlane(scp, scp, uRow, uCol, ssRow, ssCol, nRow, nCol);
        assertEquals(nRow / 2.0, rc[0], 1e-9);
        assertEquals(nCol / 2.0, rc[1], 1e-9);
    }

    @Test
    public void projectToImagePlane_one_row_pixel_along_uRow() {
        double[] scp = {6378137, 0, 0};
        double[] uRow = {1, 0, 0};
        double[] uCol = {0, 1, 0};
        double ssRow = 0.5;
        int nRow = 1000, nCol = 800;
        double[] p = {scp[0] + ssRow, scp[1], scp[2]};
        double[] rc = InversePFAKernel.projectToImagePlane(p, scp, uRow, uCol, ssRow, 0.5, nRow, nCol);
        assertEquals(nRow / 2.0 + 1.0, rc[0], 1e-9);
        assertEquals(nCol / 2.0, rc[1], 1e-9);
    }

    @Test
    public void projectToImagePlane_two_col_pixels_along_uCol() {
        double[] scp = {0, 0, 0};
        double[] uRow = {1, 0, 0};
        double[] uCol = {0, 1, 0};
        double ssCol = 0.5;
        int nRow = 1000, nCol = 800;
        double[] p = {0, 2 * ssCol, 0};
        double[] rc = InversePFAKernel.projectToImagePlane(p, scp, uRow, uCol, 0.5, ssCol, nRow, nCol);
        assertEquals(nRow / 2.0, rc[0], 1e-9);
        assertEquals(nCol / 2.0 + 2.0, rc[1], 1e-9);
    }

    // ===== pfaToZeroDopPhase =====

    @Test
    public void phaseTerm_at_scp_with_zero_kCOA_is_carrier_reference_only() {
        double[] scp = {6378137, 0, 0};
        double r = 600_000.0;
        double c = 299_792_458.0;
        double fc = 9.6e9;
        double tauRef = 2.0 * r / c;
        double phi = InversePFAKernel.pfaToZeroDopPhase(
                512, 512, scp, scp,
                new double[]{0,0,1}, new double[]{0,0,1},
                new double[]{0.0}, new double[]{1.0},
                new double[][]{{0.0}},
                new double[][]{{0.0}}, new double[][]{{0.0}},
                fc, tauRef, 0.5, 0.5, 1024, 1024, r);
        assertEquals(0.0, phi, 1e-9);
    }

    @Test
    public void phaseTerm_carrier_reference_only_scales_with_range() {
        double[] scp = {6378137, 0, 0};
        double r = 601_000.0;
        double c = 299_792_458.0;
        double fc = 9.6e9;
        double rRef = 600_000.0;
        double tauRef = 2.0 * rRef / c;
        double phi = InversePFAKernel.pfaToZeroDopPhase(
                512, 512, scp, scp,
                new double[]{0,0,1}, new double[]{0,0,1},
                new double[]{0.0}, new double[]{0.0},
                new double[][]{{0.0}},
                new double[][]{{0.0}}, new double[][]{{0.0}},
                fc, tauRef, 0.5, 0.5, 1024, 1024, r);
        double expected = 2.0 * Math.PI * fc * (2.0 * r / c - tauRef);
        double diff = ((phi - expected) % (2 * Math.PI) + 2 * Math.PI) % (2 * Math.PI);
        if (diff > Math.PI) diff -= 2 * Math.PI;
        assertEquals(0.0, diff, 1e-6);
    }

    @Test
    public void phaseTerm_kCOA_offset_at_image_center_is_zero() {
        double[] scp = {0, 0, 0};
        double[][] deltaKCOAPolyRow = {{0.7}};
        double[][] deltaKCOAPolyCol = {{0.5}};
        double phi = InversePFAKernel.pfaToZeroDopPhase(
                512, 512, scp, scp,
                new double[]{0,0,1}, new double[]{0,0,1},
                new double[]{0.0}, new double[]{0.0},
                new double[][]{{0.0}},
                deltaKCOAPolyRow, deltaKCOAPolyCol,
                9.6e9, 0.0, 0.5, 0.5, 1024, 1024, 0.0);
        assertEquals(0.0, phi, 1e-9);
    }

    // ===== sincInterpolateComplex =====

    @Test
    public void sincInterp_integer_offset_returns_exact_sample() {
        int W = 16, H = 16;
        float[] iSrc = new float[W * H];
        float[] qSrc = new float[W * H];
        iSrc[8 * W + 8] = 1.0f;
        qSrc[8 * W + 8] = -1.0f;
        float[] out = new float[2];
        InversePFAKernel.sincInterpolateComplex(iSrc, qSrc, W, 0, 0, 8.0, 8.0, 8, out);
        assertEquals(1.0f, out[0], 1e-3f);
        assertEquals(-1.0f, out[1], 1e-3f);
    }

    @Test
    public void sincInterp_constant_patch_returns_constant() {
        int W = 32, H = 32;
        float[] iSrc = new float[W * H];
        float[] qSrc = new float[W * H];
        for (int k = 0; k < W * H; k++) { iSrc[k] = 5.0f; qSrc[k] = -3.0f; }
        float[] out = new float[2];
        InversePFAKernel.sincInterpolateComplex(iSrc, qSrc, W, 0, 0, 15.5, 16.5, 8, out);
        assertEquals(5.0f, out[0], 1e-2f);
        assertEquals(-3.0f, out[1], 1e-2f);
    }

    @Test
    public void sincInterp_half_pixel_offset_on_complex_exponential() {
        int W = 32, H = 32;
        float[] iSrc = new float[W * H];
        float[] qSrc = new float[W * H];
        double freqRow = 0.25;
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                double phase = 2.0 * Math.PI * freqRow * y;
                iSrc[y * W + x] = (float) Math.cos(phase);
                qSrc[y * W + x] = (float) Math.sin(phase);
            }
        }
        float[] out = new float[2];
        InversePFAKernel.sincInterpolateComplex(iSrc, qSrc, W, 0, 0, 15.5, 16.0, 8, out);
        double phaseExpected = 2.0 * Math.PI * freqRow * 15.5;
        double cExp = Math.cos(phaseExpected), sExp = Math.sin(phaseExpected);
        assertEquals(cExp, out[0], 5e-3);
        assertEquals(sExp, out[1], 5e-3);
    }
}
