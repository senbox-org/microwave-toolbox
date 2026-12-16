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
package eu.esa.sar.sentinel1.gpf;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.S1BistaticCorrection;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.common.SubsetOp;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.awt.Rectangle;
import java.io.File;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assume.assumeTrue;

/**
 * The bistatic-residual parameters (Abstracted_Metadata/Bistatic_Correction) must reach the geocoders through
 * the usual S1 chains: Split keeps only its sub-swath, Deburst keeps it, Merge re-unites the sub-swaths,
 * Subset (even without metadata copy) and BEAM-DIMAP write/read keep it.
 */
public class TestS1BistaticPropagation {

    private static final File SLC = new File(TestData.inputSAR
            + "S1/corner_reflectors/JPL/Rosamond/S1A_IW_SLC__1SDV_20250415T135221_20250415T135248_058768_0747CA_07E0.SAFE.zip");

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    @STTM("SNAP-4397")
    public void splitDeburstMergeKeepTheRightSubSwaths() throws Exception {
        assumeTrue(SLC + " not found", SLC.exists());
        final Product slc = ProductIO.readProduct(SLC);
        try {
            final MetadataElement readElem = element(slc);
            assertNotNull(readElem);
            final double tauMid = readElem.getElement("IW2").getAttributeDouble(S1BistaticCorrection.TAU_MID);

            final Product iw1 = deburst(split(slc, "IW1"));
            final Product iw2 = deburst(split(slc, "IW2"));
            assertArrayEquals(new String[]{"IW1"}, model(iw1).getSwathNames());
            assertArrayEquals(new String[]{"IW2"}, model(iw2).getSwathNames());
            // the reference mid-swath is still IW2's after splitting off IW1
            assertEquals(tauMid, element(iw1).getElement("IW1").getAttributeDouble(S1BistaticCorrection.TAU_MID), 0);

            final TOPSARMergeOp merge = new TOPSARMergeOp();
            merge.setSourceProducts(iw1, iw2);
            final Product merged = merge.getTargetProduct();
            assertArrayEquals(new String[]{"IW1", "IW2"}, model(merged).getSwathNames());

            // Deburst of all sub-swaths directly
            assertArrayEquals(new String[]{"IW1", "IW2", "IW3"}, model(deburst(slc)).getSwathNames());

            // Subset without metadata copy still copies Abstracted_Metadata
            final SubsetOp subset = new SubsetOp();
            subset.setSourceProduct(iw2);
            subset.setRegion(new Rectangle(1000, 1000, 50, 50));
            subset.setCopyMetadata(false);
            assertArrayEquals(new String[]{"IW2"}, model(subset.getTargetProduct()).getSwathNames());
        } finally {
            slc.dispose();
        }
    }

    /**
     * Products written by an older SNAP have no Bistatic_Correction element. Split must build it before it
     * prunes the other sub-swaths' annotations, and Merge must rebuild it for legacy Split products and use
     * IW2's exact mid-swath time for IW1.
     */
    @Test
    @STTM("SNAP-4397")
    public void legacyProductsWithoutTheElement() throws Exception {
        assumeTrue(SLC + " not found", SLC.exists());
        final Product slc = ProductIO.readProduct(SLC);
        try {
            final double tauMid = element(slc).getElement("IW2").getAttributeDouble(S1BistaticCorrection.TAU_MID);
            removeElement(slc);

            final Product iw1 = split(slc, "IW1");
            assertArrayEquals(new String[]{"IW1"}, model(iw1).getSwathNames());
            assertEquals(tauMid, element(iw1).getElement("IW1").getAttributeDouble(S1BistaticCorrection.TAU_MID), 0);

            // legacy Split products: no element, and only their own sub-swath's annotation
            final Product iw2 = split(slc, "IW2");
            removeElement(iw1);
            removeElement(iw2);
            final TOPSARMergeOp merge = new TOPSARMergeOp();
            merge.setSourceProducts(deburst(iw1), deburst(iw2));
            final Product merged = merge.getTargetProduct();
            final S1BistaticCorrection m = model(merged);
            assertArrayEquals(new String[]{"IW1", "IW2"}, m.getSwathNames());
            assertFalse(m.isTauMidApproximate());
            assertEquals(tauMid, element(merged).getElement("IW1").getAttributeDouble(S1BistaticCorrection.TAU_MID), 0);
        } finally {
            slc.dispose();
        }
    }

    private static void removeElement(final Product p) {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(p);
        absRoot.removeElement(absRoot.getElement(S1BistaticCorrection.ELEMENT));
        assertNull(absRoot.getElement(S1BistaticCorrection.ELEMENT));
    }

    @Test
    @STTM("SNAP-4397")
    public void dimapRoundTrip() throws Exception {
        final Product p = new Product("bistatic", "SLC", 4, 4);
        p.addBand("b", "1");
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        final MetadataElement elem = new MetadataElement(S1BistaticCorrection.ELEMENT);
        elem.setAttributeString(S1BistaticCorrection.REFERENCE_SWATH, "IW2");
        final MetadataElement sw = new MetadataElement("IW2");
        sw.setAttributeString(S1BistaticCorrection.SWATH, "IW2");
        sw.setAttributeInt(S1BistaticCorrection.RANK, 8);
        sw.setAttributeDouble(S1BistaticCorrection.PRF, 1.451627112193990e+03);
        sw.setAttributeDouble(S1BistaticCorrection.TAU_MID, 5.841399527272036e-03);
        sw.setAttributeDouble(S1BistaticCorrection.TAU_FIRST, 5.644353088882477e-03);
        sw.setAttributeDouble(S1BistaticCorrection.TAU_LAST, 6.038445965661593e-03);
        sw.setAttributeDouble(S1BistaticCorrection.TAU_FIRST_VALID, 5.644353088882477e-03);
        sw.setAttributeDouble(S1BistaticCorrection.TAU_LAST_VALID, 6.038445965661593e-03);
        elem.addElement(sw);
        absRoot.addElement(elem);

        final File file = new File(tmp.getRoot(), "bistatic.dim");
        ProductIO.writeProduct(p, file, "BEAM-DIMAP", false);
        final Product back = ProductIO.readProduct(file);
        try {
            final S1BistaticCorrection before = S1BistaticCorrection.fromElement(elem);
            final S1BistaticCorrection after = model(back);
            assertArrayEquals(new String[]{"IW2"}, after.getSwathNames());
            assertEquals(before.getAzimuthTimeOffset(5.9e-3), after.getAzimuthTimeOffset(5.9e-3), 0);
        } finally {
            back.dispose();
        }
    }

    private static Product split(final Product src, final String swath) {
        final TOPSARSplitOp op = new TOPSARSplitOp();
        op.setSourceProduct(src);
        op.setParameter("subswath", swath);
        op.setParameter("selectedPolarisations", new String[]{"VV"});
        return op.getTargetProduct();
    }

    private static Product deburst(final Product src) {
        final TOPSARDeburstOp op = new TOPSARDeburstOp();
        op.setSourceProduct(src);
        op.setParameter("selectedPolarisations", new String[]{"VV"});
        return op.getTargetProduct();
    }

    private static MetadataElement element(final Product p) {
        return AbstractMetadata.getAbstractedMetadata(p).getElement(S1BistaticCorrection.ELEMENT);
    }

    private static S1BistaticCorrection model(final Product p) {
        final S1BistaticCorrection m = S1BistaticCorrection.fromElement(element(p));
        assertNotNull(p.getName() + " lost " + S1BistaticCorrection.ELEMENT, m);
        return m;
    }
}
