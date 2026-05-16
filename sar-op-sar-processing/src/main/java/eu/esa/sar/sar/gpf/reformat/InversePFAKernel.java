/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 */
package eu.esa.sar.sar.gpf.reformat;

/**
 * Pure static math helpers for InversePFAOp. No SNAP / GPF / JAI dependencies.
 * Every method here is referentially transparent and unit-testable in isolation.
 */
public final class InversePFAKernel {

    private InversePFAKernel() {}

    /**
     * Find the ECF point P that satisfies all three constraints:
     *   1. (P - arpPos) · arpVel = 0           (zero-Doppler on the ARP track)
     *   2. |P - arpPos| = slantRange           (correct slant range)
     *   3. (P - planeAnchor) · planeNormal = 0 (lies on the target plane)
     *
     * Two solutions exist symmetric across the ARP track; {@code side} selects one
     * (+1 = right of velocity vector, -1 = left).
     *
     * @throws IllegalArgumentException if slantRange is smaller than the closest
     *         approach (no real intersection) or arpVel is parallel to planeNormal.
     */
    public static double[] groundPlaneIntersection(double[] arpPos, double[] arpVel,
                                                   double slantRange,
                                                   double[] planeAnchor, double[] planeNormal,
                                                   int side) {
        // Normalize plane normal
        double n2 = dot(planeNormal, planeNormal);
        double[] n = scale(planeNormal, 1.0 / Math.sqrt(n2));

        // In-plane velocity direction = velocity minus its normal-component.
        double vn = dot(arpVel, n);
        double[] vInPlane = sub(arpVel, scale(n, vn));
        double vIn2 = dot(vInPlane, vInPlane);
        if (vIn2 < 1e-12) {
            throw new IllegalArgumentException("ARP velocity is parallel to plane normal");
        }
        double vInPlaneMag = Math.sqrt(vIn2);
        double[] uv = scale(vInPlane, 1.0 / vInPlaneMag);
        // uw is the in-plane right-of-velocity direction (right-handed basis where
        // n is the plane normal pointing "up"). With uv = forward, uw = uv × n
        // points to the right when looking along uv.
        double[] uw = cross(uv, n);

        // ARP coords relative to plane anchor, decomposed in (uv, uw, n) basis.
        double[] arpRel = sub(arpPos, planeAnchor);
        double hN = dot(arpRel, n);
        double hV = dot(arpRel, uv);
        double hW = dot(arpRel, uw);

        // Zero-Doppler constraint in plane coords:
        //   The point P on the plane has coords (xV, xW) and n-component 0.
        //   (P - arpPos)·arpVel = 0
        //   → (xV - hV)·|vInPlane| + (xW - hW)·0 + (0 - hN)·vn = 0
        //   → xV = hV + hN·vn / |vInPlane|
        double xV = hV + hN * vn / vInPlaneMag;

        // Slant range constraint: (xV - hV)^2 + (xW - hW)^2 + hN^2 = slant^2
        double dV = xV - hV;
        double rhs = slantRange * slantRange - dV * dV - hN * hN;
        if (rhs < 0) {
            throw new IllegalArgumentException("slantRange smaller than closest approach to plane");
        }
        double xW = hW + side * Math.sqrt(rhs);

        // Reconstruct P in ECF
        double[] p = new double[3];
        for (int i = 0; i < 3; i++) {
            p[i] = planeAnchor[i] + xV * uv[i] + xW * uw[i];
        }
        return p;
    }

    /**
     * Project an ECF point onto the SICD image plane and return its (row, col)
     * fractional pixel coordinates.
     *
     *   row = N_row/2 + ((P - SCP) · uRow) / SS_row
     *   col = N_col/2 + ((P - SCP) · uCol) / SS_col
     */
    public static double[] projectToImagePlane(double[] pointECF, double[] scpECF,
                                               double[] uRow, double[] uCol,
                                               double ssRow, double ssCol,
                                               int nRow, int nCol) {
        double[] d = sub(pointECF, scpECF);
        double row = nRow / 2.0 + dot(d, uRow) / ssRow;
        double col = nCol / 2.0 + dot(d, uCol) / ssCol;
        return new double[]{row, col};
    }

    /**
     * PFA → zero-Doppler phase de-rotation term. See design spec §5.6.
     * Three components: polar-grid unwind + kCOA offset + carrier re-reference.
     */
    public static double pfaToZeroDopPhase(double rowPfa, double colPfa,
                                           double[] pointECF, double[] scpECF,
                                           double[] ipn, double[] fpn,
                                           double[] polarAngPoly, double[] spatialFreqSFPoly,
                                           double[][] timeCOAPoly,
                                           double[][] deltaKCOAPolyRow, double[][] deltaKCOAPolyCol,
                                           double fc, double tauRef,
                                           double ssRow, double ssCol,
                                           int nRow, int nCol, double r) {
        final double C = 299_792_458.0;
        final double lambda = C / fc;

        double tCoa = evalPoly2d(timeCOAPoly, rowPfa, colPfa);
        double kAng = evalPoly1d(polarAngPoly, tCoa);
        double kSF  = evalPoly1d(spatialFreqSFPoly, tCoa);

        // φ_polar_grid
        double[] d   = sub(pointECF, scpECF);
        double   dIpn = dot(d, ipn);
        double[] axis = cross(ipn, fpn);
        double   dAxis = dot(d, axis);
        double phiPolar = -2.0 * Math.PI * (kSF * dIpn - kAng * dAxis) / lambda;

        // φ_kCOA_offset
        double dkRow = evalPoly2d(deltaKCOAPolyRow, rowPfa, colPfa);
        double dkCol = evalPoly2d(deltaKCOAPolyCol, rowPfa, colPfa);
        double phiK = 2.0 * Math.PI * (
                dkRow * (rowPfa - nRow / 2.0) * ssRow
              + dkCol * (colPfa - nCol / 2.0) * ssCol);

        // φ_carrier_reference
        double phiCarrier = 2.0 * Math.PI * fc * (2.0 * r / C - tauRef);

        return phiPolar + phiK + phiCarrier;
    }

    /**
     * 2-D separable Knab-windowed sinc interpolation of a complex i/q patch.
     */
    public static void sincInterpolateComplex(float[] iSrc, float[] qSrc,
                                              int srcStrideX, int srcOffX, int srcOffY,
                                              double rowFrac, double colFrac,
                                              int halfWidth, float[] outIQ) {
        int r0 = (int) Math.floor(rowFrac);
        int c0 = (int) Math.floor(colFrac);
        double dRow = rowFrac - r0;
        double dCol = colFrac - c0;

        double[] wRow = new double[2 * halfWidth];
        double[] wCol = new double[2 * halfWidth];
        for (int k = 0; k < 2 * halfWidth; k++) {
            double xRow = (k - halfWidth + 1) - dRow;
            double xCol = (k - halfWidth + 1) - dCol;
            wRow[k] = knab(xRow, halfWidth);
            wCol[k] = knab(xCol, halfWidth);
        }

        int patchH = iSrc.length / srcStrideX;
        double accI = 0.0, accQ = 0.0, wSum = 0.0;
        for (int kr = 0; kr < 2 * halfWidth; kr++) {
            int rIdx = r0 + (kr - halfWidth + 1) - srcOffY;
            if (rIdx < 0 || rIdx >= patchH) continue;
            double wr = wRow[kr];
            for (int kc = 0; kc < 2 * halfWidth; kc++) {
                int cIdx = c0 + (kc - halfWidth + 1) - srcOffX;
                if (cIdx < 0 || cIdx >= srcStrideX) continue;
                double w = wr * wCol[kc];
                int idx = rIdx * srcStrideX + cIdx;
                accI += w * iSrc[idx];
                accQ += w * qSrc[idx];
                wSum += w;
            }
        }
        // Normalize so a constant input yields a constant output regardless of fractional
        // offset or edge truncation. Standard practice for windowed-sinc SAR resampling.
        if (wSum != 0.0) {
            outIQ[0] = (float) (accI / wSum);
            outIQ[1] = (float) (accQ / wSum);
        } else {
            outIQ[0] = 0f;
            outIQ[1] = 0f;
        }
    }

    /** Knab-windowed sinc kernel. */
    static double knab(double x, int halfWidth) {
        if (Math.abs(x) >= halfWidth) return 0.0;
        if (Math.abs(x) < 1e-12) return 1.0;
        double piX = Math.PI * x;
        double sinc = Math.sin(piX) / piX;
        double r = x / halfWidth;
        double window = Math.cosh(Math.PI * Math.sqrt(Math.max(0.0, 1.0 - r * r))) / Math.cosh(Math.PI);
        return sinc * window;
    }

    /** Horner's method for a 1-D polynomial. */
    static double evalPoly1d(double[] p, double x) {
        double y = 0;
        for (int i = p.length - 1; i >= 0; i--) y = y * x + p[i];
        return y;
    }

    /** Evaluate a 2-D polynomial Σ p[i][j]·x^i·y^j via nested Horner. */
    static double evalPoly2d(double[][] p, double x, double y) {
        double t = 0;
        for (int i = p.length - 1; i >= 0; i--) {
            double row = 0;
            for (int j = p[i].length - 1; j >= 0; j--) row = row * y + p[i][j];
            t = t * x + row;
        }
        return t;
    }

    // --- vector helpers ---
    static double dot(double[] a, double[] b) { return a[0]*b[0] + a[1]*b[1] + a[2]*b[2]; }
    static double[] sub(double[] a, double[] b) { return new double[]{a[0]-b[0], a[1]-b[1], a[2]-b[2]}; }
    static double[] scale(double[] a, double s) { return new double[]{a[0]*s, a[1]*s, a[2]*s}; }
    static double[] cross(double[] a, double[] b) {
        return new double[]{a[1]*b[2] - a[2]*b[1],
                            a[2]*b[0] - a[0]*b[2],
                            a[0]*b[1] - a[1]*b[0]};
    }
}
