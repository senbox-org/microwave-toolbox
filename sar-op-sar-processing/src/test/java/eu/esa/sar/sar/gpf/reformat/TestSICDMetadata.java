/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 */
package eu.esa.sar.sar.gpf.reformat;

import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.OperatorException;
import org.junit.Test;

import static org.junit.Assert.*;

public class TestSICDMetadata {

    /** Builds a minimal SICD XML MetadataElement covering required fields used by InversePFAOp. */
    static MetadataElement buildStubSICD() {
        MetadataElement sicd = new MetadataElement("SICD");

        // PFA block
        MetadataElement pfa = new MetadataElement("PFA");
        addVec3(pfa, "FPN", 0.0, 0.0, 1.0);
        addVec3(pfa, "IPN", 0.0, 0.0, 1.0);
        addDouble(pfa, "PolarAngRefTime", 0.0);
        addPoly1d(pfa, "PolarAngPoly", new double[]{0.0, 1.0});
        addPoly1d(pfa, "SpatialFreqSFPoly", new double[]{1.0});
        addDouble(pfa, "Krg1", 100.0);
        addDouble(pfa, "Krg2", 200.0);
        addDouble(pfa, "Kaz1", -50.0);
        addDouble(pfa, "Kaz2", 50.0);
        MetadataElement stDeskew = new MetadataElement("STDeskew");
        stDeskew.setAttributeString("Applied", "false");
        pfa.addElement(stDeskew);
        sicd.addElement(pfa);

        // Grid block
        MetadataElement grid = new MetadataElement("Grid");
        grid.setAttributeString("ImagePlane", "GROUND");
        grid.setAttributeString("Type", "PLANE");
        addPoly2d(grid, "TimeCOAPoly", new double[][]{{0.0}});
        MetadataElement row = new MetadataElement("Row");
        addVec3(row, "UVectECF", 1.0, 0.0, 0.0);
        addDouble(row, "SS", 0.5);
        addDouble(row, "KCtr", 0.0);
        addDouble(row, "DeltaK1", -10.0);
        addDouble(row, "DeltaK2", 10.0);
        addPoly2d(row, "DeltaKCOAPoly", new double[][]{{0.0}});
        grid.addElement(row);
        MetadataElement col = new MetadataElement("Col");
        addVec3(col, "UVectECF", 0.0, 1.0, 0.0);
        addDouble(col, "SS", 0.5);
        addDouble(col, "KCtr", 0.0);
        addDouble(col, "DeltaK1", -10.0);
        addDouble(col, "DeltaK2", 10.0);
        addPoly2d(col, "DeltaKCOAPoly", new double[][]{{0.0}});
        grid.addElement(col);
        sicd.addElement(grid);

        // GeoData
        MetadataElement geo = new MetadataElement("GeoData");
        MetadataElement scp = new MetadataElement("SCP");
        addVec3(scp, "ECF", 6378137.0, 0.0, 0.0);
        addLLH(scp, "LLH", 0.0, 0.0, 0.0);
        geo.addElement(scp);
        sicd.addElement(geo);

        // SCPCOA — off-nadir geometry: ARP 100 km left of SCP at 500 km altitude,
        // velocity along +y. SCP is on the right of the velocity vector ⇒ SideOfTrack=RIGHT.
        // Slant range from ARP to SCP = √(100km² + 500km²) ≈ 509902 m.
        MetadataElement scpcoa = new MetadataElement("SCPCOA");
        addDouble(scpcoa, "SCPTime", 5.0);
        addVec3(scpcoa, "ARPPos", 6378137.0 - 100000.0, 0.0, 500000.0);
        addVec3(scpcoa, "ARPVel", 0.0, 7000.0, 0.0);
        scpcoa.setAttributeString("SideOfTrack", "RIGHT");
        addDouble(scpcoa, "SlantRange", Math.sqrt(100000.0 * 100000.0 + 500000.0 * 500000.0));
        addDouble(scpcoa, "GroundRange", 0.0);
        addDouble(scpcoa, "DopplerConeAng", 90.0);
        addDouble(scpcoa, "GrazeAng", 45.0);
        addDouble(scpcoa, "IncidenceAng", 45.0);
        addDouble(scpcoa, "TwistAng", 0.0);
        addDouble(scpcoa, "SlopeAng", 0.0);
        addDouble(scpcoa, "AzimAng", 0.0);
        addDouble(scpcoa, "LayoverAng", 0.0);
        sicd.addElement(scpcoa);

        // Timeline
        MetadataElement tl = new MetadataElement("Timeline");
        tl.setAttributeUTC("CollectStart", ProductData.UTC.create(new java.util.Date(0), 0));
        addDouble(tl, "CollectDuration", 10.0);
        sicd.addElement(tl);

        // ImageFormation
        MetadataElement imgFmt = new MetadataElement("ImageFormation");
        addDouble(imgFmt, "TStartProc", 0.0);
        addDouble(imgFmt, "TEndProc", 10.0);
        MetadataElement txFreq = new MetadataElement("TxFrequencyProc");
        addDouble(txFreq, "MinProc", 9.5e9);
        addDouble(txFreq, "MaxProc", 10.5e9);
        imgFmt.addElement(txFreq);
        imgFmt.setAttributeString("STBeamComp", "NO");
        imgFmt.setAttributeString("ImageBeamComp", "NO");
        imgFmt.setAttributeString("AzAutofocus", "NO");
        imgFmt.setAttributeString("RgAutofocus", "NO");
        sicd.addElement(imgFmt);

        // RadarCollection
        MetadataElement radar = new MetadataElement("RadarCollection");
        MetadataElement freq = new MetadataElement("TxFrequency");
        addDouble(freq, "Min", 9.5e9);
        addDouble(freq, "Max", 10.5e9);
        radar.addElement(freq);
        MetadataElement wf = new MetadataElement("Waveform");
        wf.setAttributeString("RcvDemodType", "STRETCH");
        addDouble(wf, "ADCSampleRate", 1.0e9);
        radar.addElement(wf);
        sicd.addElement(radar);

        return sicd;
    }

    static void addVec3(MetadataElement parent, String name, double x, double y, double z) {
        MetadataElement v = new MetadataElement(name);
        v.setAttributeDouble("X", x);
        v.setAttributeDouble("Y", y);
        v.setAttributeDouble("Z", z);
        parent.addElement(v);
    }
    static void addLLH(MetadataElement parent, String name, double lat, double lon, double hae) {
        MetadataElement v = new MetadataElement(name);
        v.setAttributeDouble("Lat", lat);
        v.setAttributeDouble("Lon", lon);
        v.setAttributeDouble("HAE", hae);
        parent.addElement(v);
    }
    static void addDouble(MetadataElement parent, String name, double v) {
        parent.setAttributeDouble(name, v);
    }
    static void addPoly1d(MetadataElement parent, String name, double[] coeffs) {
        MetadataElement p = new MetadataElement(name);
        p.setAttributeInt("order1", coeffs.length - 1);
        MetadataElement c = new MetadataElement("Coefs");
        for (int i = 0; i < coeffs.length; i++) {
            c.setAttributeDouble("Coefs" + (i + 1), coeffs[i]);
        }
        p.addElement(c);
        parent.addElement(p);
    }
    static void addPoly2d(MetadataElement parent, String name, double[][] coeffs) {
        MetadataElement p = new MetadataElement(name);
        p.setAttributeInt("order1", coeffs.length - 1);
        p.setAttributeInt("order2", coeffs[0].length - 1);
        MetadataElement c = new MetadataElement("Coefs");
        int idx = 1;
        for (int i = 0; i < coeffs.length; i++) {
            for (int j = 0; j < coeffs[i].length; j++) {
                c.setAttributeDouble("Coefs" + idx, coeffs[i][j]);
                idx++;
            }
        }
        p.addElement(c);
        parent.addElement(p);
    }

    @Test
    public void parses_pfa_block() {
        SICDMetadata md = new SICDMetadata(buildStubSICD());
        assertArrayEquals(new double[]{0.0, 0.0, 1.0}, md.pfaFpn(), 1e-12);
        assertArrayEquals(new double[]{0.0, 0.0, 1.0}, md.pfaIpn(), 1e-12);
        assertEquals(0.0, md.pfaPolarAngRefTime(), 1e-12);
        assertArrayEquals(new double[]{0.0, 1.0}, md.pfaPolarAngPoly(), 1e-12);
        assertArrayEquals(new double[]{1.0}, md.pfaSpatialFreqSFPoly(), 1e-12);
        assertEquals(100.0, md.pfaKrg1(), 1e-12);
        assertEquals(200.0, md.pfaKrg2(), 1e-12);
        assertEquals(-50.0, md.pfaKaz1(), 1e-12);
        assertEquals(50.0, md.pfaKaz2(), 1e-12);
        assertFalse(md.pfaSTDeskewApplied());
    }

    @Test
    public void parses_grid_block() {
        SICDMetadata md = new SICDMetadata(buildStubSICD());
        assertEquals("GROUND", md.gridImagePlane());
        assertEquals("PLANE", md.gridType());
        assertArrayEquals(new double[]{1.0, 0.0, 0.0}, md.gridRowUVectECF(), 1e-12);
        assertEquals(0.5, md.gridRowSS(), 1e-12);
        assertEquals(0.0, md.gridRowKCtr(), 1e-12);
        assertArrayEquals(new double[]{0.0, 1.0, 0.0}, md.gridColUVectECF(), 1e-12);
        assertEquals(0.5, md.gridColSS(), 1e-12);
    }

    @Test
    public void parses_geodata_scpcoa_timeline_radar() {
        SICDMetadata md = new SICDMetadata(buildStubSICD());
        assertArrayEquals(new double[]{6378137.0, 0.0, 0.0}, md.geoScpECF(), 1e-12);
        assertEquals(5.0, md.scpCoaTime(), 1e-12);
        assertArrayEquals(new double[]{6378137.0 - 100000.0, 0.0, 500000.0}, md.scpCoaArpPos(), 1e-12);
        assertEquals("RIGHT", md.scpCoaSideOfTrack());
        assertEquals(45.0, md.scpCoaIncidenceAng(), 1e-12);
        assertEquals(10.0, md.timelineCollectDuration(), 1e-12);
        assertEquals(9.5e9, md.radarTxFreqMin(), 1.0);
        assertEquals(10.5e9, md.radarTxFreqMax(), 1.0);
    }

    @Test
    public void missing_pfa_throws_clear_error() {
        MetadataElement sicd = buildStubSICD();
        sicd.removeElement(sicd.getElement("PFA"));
        try {
            new SICDMetadata(sicd);
            fail("Expected OperatorException for missing PFA block");
        } catch (OperatorException e) {
            assertTrue(e.getMessage().contains("PFA"));
        }
    }

    @Test
    public void arp_at_scp_time_matches_scpcoa_arppos() {
        SICDMetadata md = new SICDMetadata(buildStubSICD());
        double[] expected = md.scpCoaArpPos();
        double[] got = md.arpPosECF(md.scpCoaTime());
        assertArrayEquals(expected, got, 1e-9);
    }

    @Test
    public void arp_velocity_is_constant_under_linear_model() {
        SICDMetadata md = new SICDMetadata(buildStubSICD());
        double[] vAt0 = md.arpVelECF(0.0);
        double[] vAt10 = md.arpVelECF(10.0);
        assertArrayEquals(vAt0, vAt10, 1e-9);
        assertArrayEquals(md.scpCoaArpVel(), vAt0, 1e-9);
    }

    @Test
    public void arp_extrapolates_linearly_with_scpcoa_velocity() {
        SICDMetadata md = new SICDMetadata(buildStubSICD());
        double t0 = md.scpCoaTime();
        double[] p0 = md.scpCoaArpPos();
        double[] v  = md.scpCoaArpVel();
        double dt = 2.5;
        double[] expected = new double[]{p0[0] + v[0]*dt, p0[1] + v[1]*dt, p0[2] + v[2]*dt};
        assertArrayEquals(expected, md.arpPosECF(t0 + dt), 1e-9);
    }

    @Test
    public void rejects_slant_image_plane() {
        MetadataElement sicd = buildStubSICD();
        sicd.getElement("Grid").setAttributeString("ImagePlane", "SLANT");
        try {
            new SICDMetadata(sicd).validateForInversePFA();
            fail("Expected OperatorException for SLANT image plane");
        } catch (OperatorException e) {
            assertTrue(e.getMessage().contains("GROUND"));
        }
    }

    @Test
    public void rejects_non_plane_grid_type() {
        MetadataElement sicd = buildStubSICD();
        sicd.getElement("Grid").setAttributeString("Type", "RGAZIM");
        try {
            new SICDMetadata(sicd).validateForInversePFA();
            fail("Expected OperatorException for non-PLANE grid type");
        } catch (OperatorException e) {
            assertTrue(e.getMessage().contains("PLANE"));
        }
    }

    @Test
    public void radiometric_block_absent_by_default() {
        SICDMetadata md = new SICDMetadata(buildStubSICD());
        assertFalse(md.radiometricBlockPresent());
    }

    @Test
    public void radiometric_accessors_throw_when_block_missing() {
        SICDMetadata md = new SICDMetadata(buildStubSICD());
        try {
            md.radiometricSigma0SFPoly();
            fail("Expected OperatorException for missing Radiometric block");
        } catch (OperatorException e) {
            assertTrue(e.getMessage().contains("Radiometric"));
        }
    }

    @Test
    public void radiometric_polynomials_parse_when_block_present() {
        MetadataElement sicd = buildStubSICD();
        MetadataElement radiometric = new MetadataElement("Radiometric");
        addPoly2d(radiometric, "Sigma0SFPoly",    new double[][]{{1.5e-7}});
        addPoly2d(radiometric, "BetaZeroSFPoly",  new double[][]{{2.0e-7}});
        addPoly2d(radiometric, "GammaZeroSFPoly", new double[][]{{2.5e-7}});
        addPoly2d(radiometric, "RCSSFPoly",       new double[][]{{3.0e-7}});
        sicd.addElement(radiometric);

        SICDMetadata md = new SICDMetadata(sicd);
        assertTrue(md.radiometricBlockPresent());
        assertEquals(1.5e-7, md.radiometricSigma0SFPoly()[0][0], 1e-18);
        assertEquals(2.0e-7, md.radiometricBeta0SFPoly()[0][0], 1e-18);
        assertEquals(2.5e-7, md.radiometricGamma0SFPoly()[0][0], 1e-18);
        assertEquals(3.0e-7, md.radiometricRCSSFPoly()[0][0], 1e-18);
    }

    @Test
    public void rejects_stdeskew_applied() {
        MetadataElement sicd = buildStubSICD();
        sicd.getElement("PFA").getElement("STDeskew").setAttributeString("Applied", "true");
        try {
            new SICDMetadata(sicd).validateForInversePFA();
            fail("Expected OperatorException for STDeskew applied");
        } catch (OperatorException e) {
            assertTrue(e.getMessage().contains("STDeskew"));
        }
    }
}
