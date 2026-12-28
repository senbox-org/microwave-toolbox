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
import org.esa.snap.core.dataop.downloadable.XMLSupport;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO;
import org.jdom2.Document;
import org.junit.Test;

import java.io.InputStream;

import static org.junit.Assert.*;

public class TestSicdMetadata {

    static MetadataElement loadTree(String resource) throws Exception {
        try (InputStream in = TestSicdMetadata.class.getResourceAsStream(resource)) {
            assertNotNull("missing test resource " + resource, in);
            final Document doc = XMLSupport.LoadXML(in);
            final MetadataElement parent = new MetadataElement("Original_Product_Metadata");
            AbstractMetadataIO.AddXMLMetadata(doc.getRootElement(), parent);
            return parent.getElement("SICD");
        }
    }

    static SicdMetadata load(String resource) throws Exception {
        return new SicdMetadata(loadTree(resource));
    }

    @Test
    @STTM("SNAP-4345")
    public void parsesUmbra05_2023() throws Exception {
        SicdMetadata s = load("umbra05_20230508_sicd.xml");
        assertEquals(8764, s.numRows());
        assertEquals(12363, s.numCols());
        assertEquals("RE32F_IM32F", s.pixelType());
        assertArrayEquals(new int[]{4370, 6198}, s.scpPixel());
        assertEquals("08-MAY-2023 02:50:46.000000", s.collectStart().format());
        assertEquals(1.6091412300375236, s.scpTime(), 0);
        assertEquals(-0.0020636460000054914, s.tStartProc(), 0);
        assertEquals(3.1910526828873844, s.tEndProc(), 0);
        double[][] arp = s.arpPoly();
        assertEquals(6, arp[0].length);
        assertEquals(793729.4687454854, arp[0][0], 0);
        assertEquals(-1875.0593851587917, arp[0][1], 0);
        assertEquals("PFA", s.imageFormAlgo());
        assertEquals("SLANT", s.imagePlane());
        assertEquals("RGAZIM", s.gridType());
        assertEquals(0.3460691006521341, s.rowSampleSpacing(), 0);
        assertEquals(0.4117585054112364, s.colSampleSpacing(), 0);
        assertEquals("R", s.sideOfTrack());
        assertEquals("OTHER", s.txRcvPolarizationProc());
        assertEquals("Umbra-05", s.collectorName());
        assertEquals("SPOTLIGHT", s.modeType());
        assertEquals(25.754874974828002, s.imageCorners()[0][0], 0);
        assertEquals(-80.18241479160876, s.imageCorners()[0][1], 0);
        assertEquals(25.774523205673407, s.imageCorners()[3][0], 0);
        assertEquals(979510.0625, s.scpEcf()[0], 0);
        assertEquals(9427570083.410318, s.txFreqProcMin(), 0);
        assertEquals(9772450753.720343, s.txFreqProcMax(), 0);
        assertTrue(s.hasRadiometric());
        double[][] rcs = SicdMetadata.poly2d(s.element("Radiometric/RCSSFPoly"));
        assertEquals(6, rcs.length);
        assertEquals(6, rcs[0].length);
        assertEquals(193.02358904999593, rcs[0][0], 0);
        assertEquals(-0.010502595812071785, rcs[0][1], 0);
        assertEquals(790711.4888327046, s.arpPos(s.scpTime())[0], 1e-3);
    }

    @Test
    @STTM("SNAP-4345")
    public void parsesUmbra09_2025_fractionalCollectStartAndVVPol() throws Exception {
        SicdMetadata s = load("umbra09_20250109_sicd.xml");
        assertEquals("09-JAN-2025 02:49:59.000000", s.collectStart().format());
        assertEquals("V:V", s.txRcvPolarizationProc());
        assertEquals("L", s.sideOfTrack());
    }

    @Test
    @STTM("SNAP-4345")
    public void columnDirectionAgainstVelocityForLeftLooking() throws Exception {
        SicdMetadata r = load("umbra05_20230508_sicd.xml");
        assertArrayEquals(new double[]{-0.40661156736314297, -0.08948009368032217, 0.9092086371965706},
                r.colUVect(), 0);
        assertFalse(r.colReversedInTime());
        assertTrue(load("umbra09_20250109_sicd.xml").colReversedInTime());
    }

    @Test
    @STTM("SNAP-4345")
    public void missingRequiredBlockNamesThePath() throws Exception {
        MetadataElement root = loadTree("umbra05_20230508_sicd.xml");
        root.removeElement(root.getElement("GeoData"));
        try {
            new SicdMetadata(root);
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("SICD field missing: SICD/GeoData"));
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void validDataPolygonInVertexOrder() throws Exception {
        double[][] v = load("umbra05_20230508_sicd.xml").validData();
        assertEquals(32, v.length);
        assertArrayEquals(new double[]{253, 253}, v[0], 0);
        assertArrayEquals(new double[]{254, 1248}, v[1], 0);
        assertArrayEquals(new double[]{8511, 12109}, v[16], 0);
        assertArrayEquals(new double[]{1279, 748}, v[31], 0);
        assertNull("umbra09 has no ValidData", load("umbra09_20250109_sicd.xml").validData());
    }

    @Test
    @STTM("SNAP-4345")
    public void absoluteNoiseLevelAtTheScp() throws Exception {
        assertEquals(-47.51041195571486, load("umbra05_20230508_sicd.xml").noisePowerDb(), 1e-12);
        MetadataElement root = loadTree("umbra05_20230508_sicd.xml");
        root.getElement("Radiometric").getElement("NoiseLevel").setAttributeString("NoiseLevelType", "RELATIVE");
        assertTrue("a relative noise level is no absolute floor", Double.isNaN(new SicdMetadata(root).noisePowerDb()));
        root.getElement("Radiometric").removeElement(root.getElement("Radiometric").getElement("NoiseLevel"));
        assertTrue(Double.isNaN(new SicdMetadata(root).noisePowerDb()));
    }
}
