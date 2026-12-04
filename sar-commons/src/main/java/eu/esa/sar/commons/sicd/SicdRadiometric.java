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
 * SICD radiometric scale factors (|pixel|² → β0, σ0, γ0) as 2-D polys in (xrow, ycol) metres.
 * Polys missing from the SICD are derived as in SICD Vol. 1:
 * β0 = RCS·Row.ImpRespBW·Col.ImpRespBW, σ0 = β0·cos(SlopeAng), γ0 = σ0 / sin(GrazeAng).
 */
public final class SicdRadiometric {

    private final double[][] beta;
    private final double[][] sigma;
    private final double[][] gamma;

    public SicdRadiometric(SicdMetadata s) {
        final double[][] rcs = s.radiometricPoly("RCSSFPoly");
        double[][] b = s.radiometricPoly("BetaZeroSFPoly");
        double[][] sg = s.radiometricPoly("SigmaZeroSFPoly");
        double[][] g = s.radiometricPoly("GammaZeroSFPoly");
        final double cosSlope = Math.cos(Math.toRadians(s.slopeAng()));
        final double sinGraze = Math.sin(Math.toRadians(s.grazeAng()));
        if (b == null && rcs != null) {
            b = scale(rcs, s.rowImpRespBW() * s.colImpRespBW());
        }
        if (b == null && sg != null) {
            b = scale(sg, 1.0 / cosSlope);
        }
        if (sg == null && b != null) {
            sg = scale(b, cosSlope);
        }
        if (g == null && sg != null) {
            g = scale(sg, 1.0 / sinGraze);
        }
        beta = b;
        sigma = sg;
        gamma = g;
    }

    public boolean isAvailable() {
        return beta != null && sigma != null && gamma != null;
    }

    public double beta0(double xrow, double ycol) { return SicdMetadata.evalPoly2d(beta, xrow, ycol); }
    public double sigma0(double xrow, double ycol) { return SicdMetadata.evalPoly2d(sigma, xrow, ycol); }
    public double gamma0(double xrow, double ycol) { return SicdMetadata.evalPoly2d(gamma, xrow, ycol); }

    private static double[][] scale(double[][] p, double f) {
        final double[][] q = new double[p.length][];
        for (int i = 0; i < p.length; i++) {
            q[i] = p[i].clone();
            for (int j = 0; j < q[i].length; j++) {
                q[i][j] *= f;
            }
        }
        return q;
    }
}
