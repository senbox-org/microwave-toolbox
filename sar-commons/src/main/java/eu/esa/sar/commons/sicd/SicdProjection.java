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
 * SICD image projections for PFA (RGAZIM) images, following SICD Vol. 3 (Image Projections):
 * pixel → R/Rdot contour from the polar angle and spatial-frequency scale-factor polys, contour ∩ surface
 * for image → scene, and the iterative slant-plane-normal method for scene → image.
 */
public final class SicdProjection {

    private static final int MAX_ITER = 30;
    private static final double TOL_M = 1e-6;

    private final SicdMetadata sicd;
    private final double[] scp;
    private final double[] uRow;
    private final double[] uCol;
    private final double[] uIPN;
    private final double[] uSPN;
    private final double look;
    private final double ssRow;
    private final double ssCol;
    private final double scpRow;
    private final double scpCol;
    private final double[][] timeCoa;
    private final double[] polarAng;
    private final double[] polarAngDer;
    private final double[] ksf;
    private final double[] ksfDer;
    private final double g12;
    private final double det;

    public SicdProjection(SicdMetadata sicd) {
        if (!"PFA".equals(sicd.imageFormAlgo())) {
            throw new IllegalArgumentException("SICD projection supports PFA images only, not " + sicd.imageFormAlgo());
        }
        this.sicd = sicd;
        scp = sicd.scpEcf();
        uRow = unit(sicd.rowUVect());
        uCol = unit(sicd.colUVect());
        uIPN = unit(cross(uRow, uCol));
        look = "L".equals(sicd.sideOfTrack()) ? 1.0 : -1.0;
        final double t = sicd.scpTime();
        uSPN = unit(scale(cross(sicd.arpVel(t), sub(scp, sicd.arpPos(t))), look));
        ssRow = sicd.rowSampleSpacing();
        ssCol = sicd.colSampleSpacing();
        final int[] p = sicd.scpPixel();
        scpRow = p[0];
        scpCol = p[1];
        timeCoa = sicd.timeCOAPoly();
        polarAng = sicd.polarAngPoly();
        polarAngDer = SicdMetadata.derivative(polarAng);
        ksf = sicd.spatialFreqSFPoly();
        ksfDer = SicdMetadata.derivative(ksf);
        g12 = dot(uRow, uCol);
        det = 1.0 - g12 * g12;
    }

    /** ECEF image-plane point of fractional pixel (row, col). */
    public double[] imagePlanePoint(double row, double col) {
        final double x = (row - scpRow) * ssRow;
        final double y = (col - scpCol) * ssCol;
        return new double[]{scp[0] + x * uRow[0] + y * uCol[0],
                scp[1] + x * uRow[1] + y * uCol[1],
                scp[2] + x * uRow[2] + y * uCol[2]};
    }

    /** (xrow, ycol) metres from the SCP of fractional pixel (row, col). */
    public double[] metresOf(double row, double col) {
        return new double[]{(row - scpRow) * ssRow, (col - scpCol) * ssCol};
    }

    private double[] pixelOf(double[] ip) {
        final double[] d = sub(ip, scp);
        final double a = dot(d, uRow), b = dot(d, uCol);
        final double x = (a - g12 * b) / det, y = (b - g12 * a) / det;
        return new double[]{scpRow + x / ssRow, scpCol + y / ssCol};
    }

    /** {tCOA, R, Rdot, arpX, arpY, arpZ, varpX, varpY, varpZ} of the R/Rdot contour of pixel (row, col). */
    public double[] rRdot(double row, double col) {
        final double x = (row - scpRow) * ssRow, y = (col - scpCol) * ssCol;
        final double t = SicdMetadata.evalPoly2d(timeCoa, x, y);
        final double[] arp = sicd.arpPos(t), varp = sicd.arpVel(t);
        final double[] d = sub(arp, scp);
        final double rScp = norm(d);
        final double rDotScp = dot(varp, d) / rScp;
        final double th = SicdMetadata.horner(polarAng, t);
        final double dth = SicdMetadata.horner(polarAngDer, t);
        final double k = SicdMetadata.horner(ksf, th);
        final double dk = SicdMetadata.horner(ksfDer, th);
        final double ka = x * Math.cos(th) + y * Math.sin(th);
        final double kc = -x * Math.sin(th) + y * Math.cos(th);
        return new double[]{t, rScp + k * ka, rDotScp + (dk * ka + k * kc) * dth,
                arp[0], arp[1], arp[2], varp[0], varp[1], varp[2]};
    }

    /** Pixel's R/Rdot contour ∩ the plane through {@code gref} with unit normal {@code uZ}. */
    public double[] imageToGroundPlane(double row, double col, double[] gref, double[] uZ) {
        final double[] c = rRdot(row, col);
        final double r = c[1], rDot = c[2];
        final double[] arp = {c[3], c[4], c[5]}, varp = {c[6], c[7], c[8]};
        final double arpZ = dot(sub(arp, gref), uZ);
        if (arpZ >= r) {
            throw new IllegalArgumentException("R/Rdot contour does not reach the ground plane");
        }
        final double[] agpn = sub(arp, scale(uZ, arpZ));
        final double g = Math.sqrt(r * r - arpZ * arpZ);
        final double cosGraz = g / r, sinGraz = arpZ / r;
        final double vz = dot(varp, uZ);
        final double[] vh = sub(varp, scale(uZ, vz));
        final double vx = norm(vh);
        final double[] uX = scale(vh, 1.0 / vx);
        final double[] uY = cross(uZ, uX);
        final double cosAz = Math.max(-1.0, Math.min(1.0, (-rDot + vz * sinGraz) / (vx * cosGraz)));
        final double sinAz = look * Math.sqrt(1.0 - cosAz * cosAz);
        return new double[]{agpn[0] + g * (cosAz * uX[0] + sinAz * uY[0]),
                agpn[1] + g * (cosAz * uX[1] + sinAz * uY[1]),
                agpn[2] + g * (cosAz * uX[2] + sinAz * uY[2])};
    }

    /** Scene point at geodetic height {@code hae} imaged at pixel (row, col). */
    public double[] imageToHae(double row, double col, double hae) {
        final double[] scpLlh = Wgs84.geodetic(scp);
        double[] uZ = Wgs84.normal(scpLlh[0], scpLlh[1]);
        double[] gref = add(scp, scale(uZ, hae - scpLlh[2]));
        double[] g = gref;
        for (int it = 0; it < MAX_ITER; it++) {
            g = imageToGroundPlane(row, col, gref, uZ);
            final double[] llh = Wgs84.geodetic(g);
            final double[] onSurface = Wgs84.ecef(llh[0], llh[1], hae);
            if (norm(sub(onSurface, g)) < TOL_M) {
                return onSurface;
            }
            uZ = Wgs84.normal(llh[0], llh[1]);
            gref = onSurface;
        }
        return g;
    }

    /** Fractional SICD pixel {row, col} at which the ECEF scene point is imaged. */
    public double[] sceneToImage(double[] scene) {
        final double[] llh = Wgs84.geodetic(scene);
        final double[] uGPN = Wgs84.normal(llh[0], llh[1]);
        final double spnDotIpn = dot(uSPN, uIPN);
        double[] g = scene.clone();
        double[] rc = null;
        for (int it = 0; it < MAX_ITER; it++) {
            final double[] ip = sub(g, scale(uSPN, dot(sub(g, scp), uIPN) / spnDotIpn));
            rc = pixelOf(ip);
            final double[] delta = sub(scene, imageToGroundPlane(rc[0], rc[1], scene, uGPN));
            if (norm(delta) < TOL_M) {
                break;
            }
            g = add(g, delta);
        }
        return rc;
    }

    static double dot(double[] a, double[] b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }
    static double norm(double[] a) { return Math.sqrt(dot(a, a)); }
    static double[] add(double[] a, double[] b) { return new double[]{a[0] + b[0], a[1] + b[1], a[2] + b[2]}; }
    static double[] sub(double[] a, double[] b) { return new double[]{a[0] - b[0], a[1] - b[1], a[2] - b[2]}; }
    static double[] scale(double[] a, double s) { return new double[]{a[0] * s, a[1] * s, a[2] * s}; }
    static double[] unit(double[] a) { return scale(a, 1.0 / norm(a)); }
    static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }
}
