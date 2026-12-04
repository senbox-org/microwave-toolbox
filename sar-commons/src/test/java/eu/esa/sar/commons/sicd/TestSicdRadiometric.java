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
import org.esa.snap.core.datamodel.MetadataElement;
import org.junit.Test;

import static org.junit.Assert.*;

public class TestSicdRadiometric {

    @Test
    @STTM("SNAP-4345")
    public void derivedScaleFactorsMatchProvidedPolys() throws Exception {
        SicdRadiometric provided = new SicdRadiometric(TestSicdMetadata.load("umbra09_20250109_sicd.xml"));
        MetadataElement tree = TestSicdMetadata.loadTree("umbra09_20250109_sicd.xml");
        MetadataElement rad = tree.getElement("Radiometric");
        for (String n : new String[]{"SigmaZeroSFPoly", "BetaZeroSFPoly", "GammaZeroSFPoly"}) {
            assertTrue(n, rad.removeElement(rad.getElement(n)));
        }
        SicdRadiometric derived = new SicdRadiometric(new SicdMetadata(tree));
        for (double[] xy : new double[][]{{0, 0}, {-1500, 2000}, {1700, -3000}}) {
            double b = provided.beta0(xy[0], xy[1]), s = provided.sigma0(xy[0], xy[1]), g = provided.gamma0(xy[0], xy[1]);
            assertEquals(b, derived.beta0(xy[0], xy[1]), 1e-4 * b);
            assertEquals(s, derived.sigma0(xy[0], xy[1]), 1e-4 * s);
            assertEquals(g, derived.gamma0(xy[0], xy[1]), 1e-4 * g);
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void rcsOnlySicdGetsDerivedBeta0() throws Exception {
        SicdRadiometric r = new SicdRadiometric(TestSicdMetadata.load("umbra05_20230508_sicd.xml"));
        assertTrue(r.isAvailable());
        assertEquals(193.02358904999593 * 2.2939541992356567 * 1.9218047327380121, r.beta0(0, 0), 1e-9);
    }

    @Test
    @STTM("SNAP-4345")
    public void missingRadiometricIsUnavailable() throws Exception {
        MetadataElement tree = TestSicdMetadata.loadTree("umbra05_20230508_sicd.xml");
        tree.removeElement(tree.getElement("Radiometric"));
        assertFalse(new SicdRadiometric(new SicdMetadata(tree)).isAvailable());
    }
}
