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
package eu.esa.sar.io.sentinel1;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.S1BistaticCorrection;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * The Sentinel-1 reader captures the bistatic-residual parameters (per sub-swath rank, PRF, range
 * extent, and the IW2 reference mid-swath) into Abstracted_Metadata/Bistatic_Correction.
 * Expected values are read by hand from the products' annotation XML.
 */
public class TestSentinel1BistaticMetadata {

    private static final String ROSAMOND = TestData.inputSAR + "S1/corner_reflectors/JPL/Rosamond/";
    private static final File SLC = new File(ROSAMOND + "S1A_IW_SLC__1SDV_20250415T135221_20250415T135248_058768_0747CA_07E0.SAFE.zip");
    private static final File GRD = new File(ROSAMOND + "S1A_IW_GRDH_1SDV_20250427T135223_20250427T135248_058943_074EF3_3768.SAFE.zip");

    private static final String[] SW = {"IW1", "IW2", "IW3"};
    private static final int[] RANK = {9, 8, 10};
    private static final double[] PRF = {1.717128973878037e+03, 1.451627112193990e+03, 1.685817302492702e+03};
    private static final double FS = 6.434523812571428e+07;

    @Test
    @STTM("SNAP-4397")
    public void slcCapturesAllSubSwaths() throws Exception {
        assumeTrue(SLC + " not found", TestData.checkAvailable(SLC));
        final Product product = ProductIO.readProduct(SLC);
        try {
            final MetadataElement elem = AbstractMetadata.getAbstractedMetadata(product).getElement(S1BistaticCorrection.ELEMENT);
            assertNotNull(elem);
            assertEquals("IW2", elem.getAttributeString(S1BistaticCorrection.REFERENCE_SWATH));
            // annotation s1a-iw2-slc-vv-...-005.xml: slantRangeTime 5.644353088882477e-03, numberOfSamples 25359
            final double tauMid = 5.644353088882477e-03 + 25358 / (2 * FS);
            final double[] srt = {5.334431164884956e-03, 5.644353088882477e-03, 6.015320711278467e-03};
            final int[] ns = {21443, 25359, 24494};
            for (int s = 0; s < 3; s++) {
                final MetadataElement e = elem.getElement(SW[s]);
                assertNotNull(SW[s], e);
                assertEquals(RANK[s], e.getAttributeInt(S1BistaticCorrection.RANK));
                assertEquals(PRF[s], e.getAttributeDouble(S1BistaticCorrection.PRF), 1e-9);
                assertEquals(tauMid, e.getAttributeDouble(S1BistaticCorrection.TAU_MID), 1e-14);
                assertEquals(srt[s], e.getAttributeDouble(S1BistaticCorrection.TAU_FIRST), 1e-15);
                assertEquals(srt[s] + (ns[s] - 1) / FS, e.getAttributeDouble(S1BistaticCorrection.TAU_LAST), 1e-14);
            }
            final S1BistaticCorrection model = S1BistaticCorrection.fromElement(elem);
            // Rosamond reflectors lie at tau ~ 6.0 ms in IW2: 8/PRF - (6.0e-3 + tau_mid)/2
            assertEquals(1, model.selectSwath(6.0e-3));
            assertEquals(8 / PRF[1] - (6.0e-3 + tauMid) / 2, model.getAzimuthTimeOffset(6.0e-3), 1e-15);
        } finally {
            product.dispose();
        }
    }

    @Test
    @STTM("SNAP-4397")
    public void grdCapturesSubSwathsFromMergeBounds() throws Exception {
        assumeTrue(GRD + " not found", TestData.checkAvailable(GRD));
        final Product product = ProductIO.readProduct(GRD);
        try {
            final MetadataElement elem = AbstractMetadata.getAbstractedMetadata(product).getElement(S1BistaticCorrection.ELEMENT);
            assertNotNull(elem);
            // swathMerge bounds 0..8609, 8610..17403, 17404..25570 through the mid (14th of 28) GRSR polynomial
            final double[][] exp = {
                    {0.005334710905816888, 0.005653013904840416},
                    {0.005653053589092444, 0.006023530754858636},
                    {0.00602357518504341, 0.0064017462907660725}};
            for (int s = 0; s < 3; s++) {
                final MetadataElement e = elem.getElement(SW[s]);
                assertNotNull(SW[s], e);
                assertEquals(RANK[s], e.getAttributeInt(S1BistaticCorrection.RANK));
                assertEquals(PRF[s], e.getAttributeDouble(S1BistaticCorrection.PRF), 1e-9);
                assertEquals(exp[s][0], e.getAttributeDouble(S1BistaticCorrection.TAU_FIRST), 1e-13);
                assertEquals(exp[s][1], e.getAttributeDouble(S1BistaticCorrection.TAU_LAST), 1e-13);
                assertEquals(0.00583829217197554, e.getAttributeDouble(S1BistaticCorrection.TAU_MID), 1e-13);
            }
            // vs the SLC definition of tau_mid on the same track 12 days earlier (5.841407 ms): 3 us two-way,
            // i.e. 1.6 us or ~1 cm of azimuth - the GRD approximation is negligible
            assertEquals(5.644353088882477e-03 + 25358 / (2 * FS), 0.00583829217197554, 4e-6);
        } finally {
            product.dispose();
        }
    }
}
