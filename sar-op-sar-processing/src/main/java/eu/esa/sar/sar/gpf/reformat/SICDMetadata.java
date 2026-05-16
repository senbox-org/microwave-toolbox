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

/**
 * Typed accessor over a SICD XML MetadataElement tree (as pulled into
 * original_product_metadata by the SICD reader). Constructor validates required
 * top-level blocks; {@link #validateForInversePFA()} additionally checks the
 * grid type and image plane. All getters return primitives or fresh arrays;
 * never mutates the source tree.
 */
public class SICDMetadata {

    private final MetadataElement pfa;
    private final MetadataElement grid;
    private final MetadataElement gridRow;
    private final MetadataElement gridCol;
    private final MetadataElement geo;
    private final MetadataElement scpCoa;
    private final MetadataElement timeline;
    private final MetadataElement imgFmt;
    private final MetadataElement radar;
    private final MetadataElement radiometric;  // optional

    public SICDMetadata(MetadataElement sicdRoot) {
        if (sicdRoot == null) {
            throw new OperatorException("SICD metadata root is null");
        }
        this.pfa     = required(sicdRoot, "PFA");
        this.grid    = required(sicdRoot, "Grid");
        this.gridRow = required(grid, "Row");
        this.gridCol = required(grid, "Col");
        this.geo     = required(sicdRoot, "GeoData");
        this.scpCoa  = required(sicdRoot, "SCPCOA");
        this.timeline= required(sicdRoot, "Timeline");
        this.imgFmt  = required(sicdRoot, "ImageFormation");
        this.radar   = required(sicdRoot, "RadarCollection");
        this.radiometric = sicdRoot.getElement("Radiometric");  // optional; may be null
    }

    // ---- PFA block ----
    public double[] pfaFpn()           { return vec3(pfa, "FPN"); }
    public double[] pfaIpn()           { return vec3(pfa, "IPN"); }
    public double   pfaPolarAngRefTime() { return pfa.getAttributeDouble("PolarAngRefTime"); }
    public double[] pfaPolarAngPoly()  { return poly1d(pfa, "PolarAngPoly"); }
    public double[] pfaSpatialFreqSFPoly() { return poly1d(pfa, "SpatialFreqSFPoly"); }
    public double   pfaKrg1()          { return pfa.getAttributeDouble("Krg1"); }
    public double   pfaKrg2()          { return pfa.getAttributeDouble("Krg2"); }
    public double   pfaKaz1()          { return pfa.getAttributeDouble("Kaz1"); }
    public double   pfaKaz2()          { return pfa.getAttributeDouble("Kaz2"); }
    public boolean  pfaSTDeskewApplied() {
        MetadataElement st = pfa.getElement("STDeskew");
        if (st == null) return false;
        return "true".equalsIgnoreCase(st.getAttributeString("Applied", "false"));
    }

    // ---- Grid block ----
    public String gridImagePlane()   { return grid.getAttributeString("ImagePlane"); }
    public String gridType()         { return grid.getAttributeString("Type"); }
    public double[][] gridTimeCOAPoly() { return poly2d(grid, "TimeCOAPoly"); }
    public double[] gridRowUVectECF(){ return vec3(gridRow, "UVectECF"); }
    public double   gridRowSS()      { return gridRow.getAttributeDouble("SS"); }
    public double   gridRowKCtr()    { return gridRow.getAttributeDouble("KCtr"); }
    public double   gridRowDeltaK1() { return gridRow.getAttributeDouble("DeltaK1"); }
    public double   gridRowDeltaK2() { return gridRow.getAttributeDouble("DeltaK2"); }
    public double[][] gridRowDeltaKCOAPoly() { return poly2d(gridRow, "DeltaKCOAPoly"); }
    public double[] gridColUVectECF(){ return vec3(gridCol, "UVectECF"); }
    public double   gridColSS()      { return gridCol.getAttributeDouble("SS"); }
    public double   gridColKCtr()    { return gridCol.getAttributeDouble("KCtr"); }
    public double   gridColDeltaK1() { return gridCol.getAttributeDouble("DeltaK1"); }
    public double   gridColDeltaK2() { return gridCol.getAttributeDouble("DeltaK2"); }
    public double[][] gridColDeltaKCOAPoly() { return poly2d(gridCol, "DeltaKCOAPoly"); }

    // ---- GeoData ----
    public double[] geoScpECF()      { return vec3(required(geo, "SCP"), "ECF"); }
    public double[] geoScpLLH() {
        MetadataElement scp = required(geo, "SCP");
        MetadataElement llh = required(scp, "LLH");
        return new double[]{
            llh.getAttributeDouble("Lat"),
            llh.getAttributeDouble("Lon"),
            llh.getAttributeDouble("HAE")
        };
    }

    // ---- SCPCOA ----
    public double scpCoaTime()       { return scpCoa.getAttributeDouble("SCPTime"); }
    public double[] scpCoaArpPos()   { return vec3(scpCoa, "ARPPos"); }
    public double[] scpCoaArpVel()   { return vec3(scpCoa, "ARPVel"); }
    public String scpCoaSideOfTrack(){ return scpCoa.getAttributeString("SideOfTrack"); }
    public double scpCoaSlantRange() { return scpCoa.getAttributeDouble("SlantRange"); }
    public double scpCoaGroundRange(){ return scpCoa.getAttributeDouble("GroundRange"); }
    public double scpCoaDopplerConeAng() { return scpCoa.getAttributeDouble("DopplerConeAng"); }
    public double scpCoaGrazeAng()   { return scpCoa.getAttributeDouble("GrazeAng"); }
    public double scpCoaIncidenceAng(){ return scpCoa.getAttributeDouble("IncidenceAng"); }
    public double scpCoaTwistAng()   { return scpCoa.getAttributeDouble("TwistAng"); }
    public double scpCoaSlopeAng()   { return scpCoa.getAttributeDouble("SlopeAng"); }
    public double scpCoaAzimAng()    { return scpCoa.getAttributeDouble("AzimAng"); }
    public double scpCoaLayoverAng() { return scpCoa.getAttributeDouble("LayoverAng"); }

    // ---- Timeline ----
    public ProductData.UTC timelineCollectStart() { return timeline.getAttributeUTC("CollectStart"); }
    public double timelineCollectDuration() { return timeline.getAttributeDouble("CollectDuration"); }

    // ---- ImageFormation ----
    public double imageFormationTStartProc() { return imgFmt.getAttributeDouble("TStartProc"); }
    public double imageFormationTEndProc()   { return imgFmt.getAttributeDouble("TEndProc"); }
    public double imageFormationTxFreqMinProc() {
        return required(imgFmt, "TxFrequencyProc").getAttributeDouble("MinProc");
    }
    public double imageFormationTxFreqMaxProc() {
        return required(imgFmt, "TxFrequencyProc").getAttributeDouble("MaxProc");
    }

    // ---- RadarCollection ----
    public double radarTxFreqMin() { return required(radar, "TxFrequency").getAttributeDouble("Min"); }
    public double radarTxFreqMax() { return required(radar, "TxFrequency").getAttributeDouble("Max"); }
    public double radarADCSampleRate() {
        return required(radar, "Waveform").getAttributeDouble("ADCSampleRate");
    }

    // ---- Radiometric block (optional) ----

    /** True if the SICD has a Radiometric block with calibration polynomials. */
    public boolean radiometricBlockPresent() { return radiometric != null; }

    /** Per-pixel σ₀ scale-factor polynomial in (row, col). DN² · poly = σ₀. */
    public double[][] radiometricSigma0SFPoly() {
        if (radiometric == null) {
            throw new OperatorException("SICD Radiometric block missing — cannot get Sigma0SFPoly");
        }
        return poly2d(radiometric, "Sigma0SFPoly");
    }

    /** Per-pixel β₀ scale-factor polynomial in (row, col). DN² · poly = β₀. */
    public double[][] radiometricBeta0SFPoly() {
        if (radiometric == null) {
            throw new OperatorException("SICD Radiometric block missing — cannot get Beta0SFPoly");
        }
        return poly2d(radiometric, "BetaZeroSFPoly");
    }

    /** Per-pixel γ₀ scale-factor polynomial in (row, col). DN² · poly = γ₀. */
    public double[][] radiometricGamma0SFPoly() {
        if (radiometric == null) {
            throw new OperatorException("SICD Radiometric block missing — cannot get Gamma0SFPoly");
        }
        return poly2d(radiometric, "GammaZeroSFPoly");
    }

    /** Per-pixel RCS scale-factor polynomial in (row, col). DN² · poly = σ (m²). */
    public double[][] radiometricRCSSFPoly() {
        if (radiometric == null) {
            throw new OperatorException("SICD Radiometric block missing — cannot get RCSSFPoly");
        }
        return poly2d(radiometric, "RCSSFPoly");
    }

    // ---- Derived helpers ----

    /**
     * ARP position at scp-relative time tSec, linear from SCPCOA position+velocity.
     * Note: this is a first-order approximation. For high-precision work, replace
     * with full ARP polynomial evaluation from the original_product_metadata block.
     */
    public double[] arpPosECF(double tSec) {
        double[] p0 = scpCoaArpPos();
        double[] v  = scpCoaArpVel();
        double dt = tSec - scpCoaTime();
        return new double[]{p0[0] + v[0]*dt, p0[1] + v[1]*dt, p0[2] + v[2]*dt};
    }

    /** ARP velocity at scp-relative time tSec. Constant under the linear model. */
    public double[] arpVelECF(double tSec) {
        return scpCoaArpVel();
    }

    /** Validate that this SICD is in the configuration InversePFAOp supports:
     *  ground-plane, PLANE grid, STDeskew not applied. */
    public void validateForInversePFA() {
        if (!"GROUND".equals(gridImagePlane())) {
            throw new OperatorException("Inverse-PFA requires Grid.ImagePlane=GROUND, got: " + gridImagePlane());
        }
        if (!"PLANE".equals(gridType())) {
            throw new OperatorException("Inverse-PFA requires Grid.Type=PLANE, got: " + gridType());
        }
        if (pfaSTDeskewApplied()) {
            throw new OperatorException("Inverse-PFA does not support SICDs with STDeskew applied");
        }
    }

    // ---- helpers ----
    private static MetadataElement required(MetadataElement parent, String name) {
        MetadataElement e = parent.getElement(name);
        if (e == null) {
            throw new OperatorException("SICD field missing: " + parent.getName() + "/" + name);
        }
        return e;
    }
    private static double[] vec3(MetadataElement parent, String name) {
        MetadataElement v = required(parent, name);
        return new double[]{
            v.getAttributeDouble("X"),
            v.getAttributeDouble("Y"),
            v.getAttributeDouble("Z")
        };
    }
    private static double[] poly1d(MetadataElement parent, String polyName) {
        MetadataElement p = required(parent, polyName);
        MetadataElement c = required(p, "Coefs");
        int n = c.getNumAttributes();
        double[] coeffs = new double[n];
        for (int i = 0; i < n; i++) {
            coeffs[i] = c.getAttributeDouble("Coefs" + (i + 1));
        }
        return coeffs;
    }
    private static double[][] poly2d(MetadataElement parent, String polyName) {
        MetadataElement p = required(parent, polyName);
        int o1 = p.getAttributeInt("order1");
        int o2 = p.getAttributeInt("order2");
        MetadataElement c = required(p, "Coefs");
        double[][] coeffs = new double[o1 + 1][o2 + 1];
        int idx = 1;
        for (int i = 0; i <= o1; i++) {
            for (int j = 0; j <= o2; j++) {
                coeffs[i][j] = c.getAttributeDouble("Coefs" + idx);
                idx++;
            }
        }
        return coeffs;
    }
}
