/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package org.csa.rstb.polarimetric.gpf.decompositions;

import org.csa.rstb.polarimetric.gpf.CompactPolDecompositionOp;
import org.csa.rstb.polarimetric.gpf.support.CompactPolProcessor;
import org.csa.rstb.polarimetric.gpf.decompositions_cp.CP_HAlpha;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Compact-pol decompositions of waves with known degree of polarisation m, ellipticity chi and orientation psi.
 */
public class TestCompactPolFormulas {

    private static final int SIZE = 9;

    /** C2 of [RH, RV] for the Stokes vector g, in the single precision of the product's bands. */
    private static double[][][] c2(final double[] g) {
        final float c11 = (float) ((g[0] + g[1]) / 2), c22 = (float) ((g[0] - g[1]) / 2);
        final float re = (float) (g[2] / 2), im = (float) (g[3] / 2);
        return new double[][][]{{{c11, re}, {re, c22}}, {{0, im}, {-im, 0}}};
    }

    private static double[] wave(final double s0, final double m, final double chiDeg, final double psiDeg) {
        final double x = Math.toRadians(2 * chiDeg), y = Math.toRadians(2 * psiDeg);
        return new double[]{s0, m * s0 * Math.cos(x) * Math.cos(y), m * s0 * Math.cos(x) * Math.sin(y),
                m * s0 * Math.sin(x)};
    }

    @Test
    public void testHAlphaFullyPolarisedIsFinite() {
        for (int chi = -45; chi <= 45; chi++) {
            for (int psi = 0; psi < 180; psi += 5) {
                // single precision can make the smaller eigenvalue slightly negative
                final double[] g = wave(1, 1, chi, psi);
                final double[][][] c = c2(g);
                final String at = "chi " + chi + " psi " + psi;
                final HAlphaC2.HAAlpha a = HAlphaC2.computeHAAlphaByC2(c[0], c[1]);
                assertEquals(at, 0, a.entropy, 1e-5);
                assertEquals(at, 1, a.anisotropy, 1e-6);
                assertTrue(at, a.alpha >= 0 && a.alpha <= 90);
                final HAlphaC2.HAAlpha b = CP_HAlpha.computeHAAlphaByT3(c[0], c[1], g, CompactPolProcessor.rch);
                assertEquals(at, 0, b.entropy, 1e-5);
                assertEquals(at, 1, b.anisotropy, 1e-6);
            }
        }
    }

    private static Band[] run(final String decomposition, final double[] g) throws Exception {
        final Product p = new Product("cp", "SLC", SIZE, SIZE);
        final double[][][] c = c2(g);
        final String[] names = {"C11", "C12_real", "C12_imag", "C22"};
        final double[] values = {c[0][0][0], c[0][0][1], c[1][0][1], c[0][1][1]};
        for (int i = 0; i < names.length; i++) {
            final Band b = p.addBand(names[i], ProductData.TYPE_FLOAT32);
            final float[] v = new float[SIZE * SIZE];
            Arrays.fill(v, (float) values[i]);
            b.setUnit(i == 1 ? Unit.REAL : i == 2 ? Unit.IMAGINARY : Unit.INTENSITY);
            b.setData(ProductData.createInstance(v));
        }
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        AbstractMetadata.setAttribute(abs, AbstractMetadata.MISSION, "RCM");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.radar_frequency, 5405.0);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
        abs.setAttributeString(AbstractMetadata.compact_mode, CompactPolProcessor.rch);
        final CompactPolDecompositionOp op = new CompactPolDecompositionOp();
        op.setSourceProduct(p);
        op.setParameter("decomposition", decomposition);
        final Band[] bands = op.getTargetProduct().getBands();
        for (Band b : bands) {
            b.readRasterDataFully();
        }
        return bands;
    }

    private static double centre(final Band[] bands, final String name) {
        for (Band b : bands) {
            if (b.getName().contains(name)) {
                return b.getPixelFloat(SIZE / 2, SIZE / 2);
            }
        }
        throw new AssertionError("no band " + name);
    }

    @Test
    public void testMAlphaWritesPowers() throws Exception {
        // the help, the Javadoc and the band unit say power; m = 0.7, g0 = 4
        final double[] g = wave(4, 0.7, -20, 20);
        final Band[] b = run("M-Alpha Decomposition", g);
        final double as = 0.5 * Math.atan2(Math.hypot(g[1], g[2]), g[3]);
        assertEquals("volume", 1.2, centre(b, "MAlpha_g"), 1e-6);
        assertEquals("double bounce", 2.8 * Math.sin(as) * Math.sin(as), centre(b, "MAlpha_r"), 1e-6);
        assertEquals("surface", 2.8 * Math.cos(as) * Math.cos(as), centre(b, "MAlpha_b"), 1e-6);
    }

    @Test
    public void testMChiAndMDeltaFullyPolarisedAreFinite() throws Exception {
        for (String n : new String[]{"MChi", "MDelta"}) {
            for (int chi = -45; chi <= 45; chi += 15) {
                for (int psi = 0; psi < 180; psi += 20) {
                    final Band[] b = run(n.equals("MChi") ? "M-Chi Decomposition" : "M-Delta Decomposition",
                            wave(1, 1, chi, psi));
                    final double r = centre(b, n + "_r"), v = centre(b, n + "_g"), s = centre(b, n + "_b");
                    assertEquals(n + " volume, chi " + chi + " psi " + psi, 0, v, 1e-3);
                    assertEquals(n + " total, chi " + chi + " psi " + psi, 1, r * r + v * v + s * s, 1e-5);
                }
            }
        }
    }
}
