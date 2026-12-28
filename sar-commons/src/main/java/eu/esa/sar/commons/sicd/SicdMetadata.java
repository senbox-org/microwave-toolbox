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

import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.ProductData;

import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;

/**
 * Typed view of a SICD XML document stored in SNAP metadata by
 * {@code AbstractMetadataIO.AddXMLMetadata}. Leaves without XML attributes are ASCII
 * attributes of their parent; leaves with XML attributes (e.g. {@code <Coef exponent1="0">})
 * are child elements carrying those attributes plus an attribute named after the tag.
 */
public final class SicdMetadata {

    private static final long SECONDS_1970_TO_2000 = 946684800L;
    private static final String[] REQUIRED = {"CollectionInfo", "ImageData", "GeoData", "Grid",
            "Timeline", "Position", "ImageFormation", "SCPCOA"};

    private final MetadataElement root;
    private final double[][] arpPoly;
    private final double[][] arpVelPoly;

    public SicdMetadata(MetadataElement sicdRoot) {
        if (sicdRoot == null) {
            throw new IllegalArgumentException("SICD field missing: SICD");
        }
        this.root = sicdRoot;
        for (String block : REQUIRED) {
            required(block);
        }
        final MetadataElement arp = required("Position/ARPPoly");
        arpPoly = new double[][]{poly1d(child(arp, "X")), poly1d(child(arp, "Y")), poly1d(child(arp, "Z"))};
        arpVelPoly = new double[3][];
        for (int k = 0; k < 3; k++) {
            arpVelPoly[k] = derivative(arpPoly[k]);
        }
    }

    // ---- ImageData ----
    public int numRows() { return (int) num("ImageData", "NumRows"); }
    public int numCols() { return (int) num("ImageData", "NumCols"); }
    public String pixelType() { return str("ImageData", "PixelType"); }
    public int[] scpPixel() {
        final MetadataElement p = required("ImageData/SCPPixel");
        return new int[]{(int) p.getAttributeDouble("Row"), (int) p.getAttributeDouble("Col")};
    }
    /** ImageData/ValidData: the polygon of valid pixels as {row, col} vertices in vertex order, or null when absent. */
    public double[][] validData() {
        final MetadataElement vd = element("ImageData/ValidData");
        if (vd == null) {
            return null;
        }
        final MetadataElement[] v = Arrays.stream(vd.getElements())
                .filter(e -> "Vertex".equals(e.getName()))
                .sorted(Comparator.comparingInt(e -> Integer.parseInt(e.getAttributeString("index").trim())))
                .toArray(MetadataElement[]::new);
        if (v.length < 3) {
            return null;
        }
        final double[][] rc = new double[v.length][];
        for (int i = 0; i < v.length; i++) {
            rc[i] = new double[]{v[i].getAttributeDouble("Row"), v[i].getAttributeDouble("Col")};
        }
        return rc;
    }

    // ---- Timeline / ImageFormation / SCPCOA timing ----
    public ProductData.UTC collectStart() {
        final Instant t = Instant.parse(str("Timeline", "CollectStart").trim());
        final double days = (t.getEpochSecond() - SECONDS_1970_TO_2000 + t.getNano() / 1e9) / 86400.0;
        return new ProductData.UTC(days);
    }
    public double collectDuration() { return num("Timeline", "CollectDuration"); }
    public double tStartProc() { return num("ImageFormation", "TStartProc"); }
    public double tEndProc() { return num("ImageFormation", "TEndProc"); }
    public double scpTime() { return num("SCPCOA", "SCPTime"); }

    // ---- Position ----
    public double[][] arpPoly() {
        return new double[][]{arpPoly[0].clone(), arpPoly[1].clone(), arpPoly[2].clone()};
    }
    public double[] arpPos(double tSec) {
        return new double[]{horner(arpPoly[0], tSec), horner(arpPoly[1], tSec), horner(arpPoly[2], tSec)};
    }
    public double[] arpVel(double tSec) {
        return new double[]{horner(arpVelPoly[0], tSec), horner(arpVelPoly[1], tSec), horner(arpVelPoly[2], tSec)};
    }

    // ---- GeoData ----
    public double[] scpEcf() { return xyz(required("GeoData/SCP/ECF")); }
    public double[] scpLlh() {
        final MetadataElement llh = required("GeoData/SCP/LLH");
        return new double[]{llh.getAttributeDouble("Lat"), llh.getAttributeDouble("Lon"), llh.getAttributeDouble("HAE")};
    }
    public double[][] imageCorners() {
        final MetadataElement[] icps = Arrays.stream(required("GeoData/ImageCorners").getElements())
                .filter(e -> "ICP".equals(e.getName()))
                .sorted(Comparator.comparingInt(SicdMetadata::icpIndex))
                .toArray(MetadataElement[]::new);
        if (icps.length != 4) {
            throw new IllegalArgumentException("SICD field missing: SICD/GeoData/ImageCorners/ICP (found " + icps.length + ")");
        }
        final double[][] corners = new double[4][];
        for (int i = 0; i < 4; i++) {
            corners[i] = new double[]{icps[i].getAttributeDouble("Lat"), icps[i].getAttributeDouble("Lon")};
        }
        return corners;
    }

    // ---- SCPCOA / RadarCollection / CollectionInfo ----
    public String sideOfTrack() { return str("SCPCOA", "SideOfTrack"); }
    public String txRcvPolarizationProc() {
        final MetadataElement proc = element("ImageFormation");
        return proc.containsAttribute("TxRcvPolarizationProc") ? proc.getAttributeString("TxRcvPolarizationProc").trim() : null;
    }
    public String collectorName() { return str("CollectionInfo", "CollectorName"); }
    public String coreName() { return str("CollectionInfo", "CoreName"); }
    public String modeType() { return str("CollectionInfo/RadarMode", "ModeType"); }

    // ---- ImageFormation / Grid ----
    public String imageFormAlgo() { return str("ImageFormation", "ImageFormAlgo"); }
    public String imagePlane() { return str("Grid", "ImagePlane"); }
    public String gridType() { return str("Grid", "Type"); }
    public double rowSampleSpacing() { return num("Grid/Row", "SS"); }
    public double colSampleSpacing() { return num("Grid/Col", "SS"); }
    public double[] rowUVect() { return xyz(required("Grid/Row/UVectECF")); }
    public double[] colUVect() { return xyz(required("Grid/Col/UVectECF")); }
    public double rowImpRespBW() { return num("Grid/Row", "ImpRespBW"); }
    public double colImpRespBW() { return num("Grid/Col", "ImpRespBW"); }
    /** Grid/TimeCOAPoly in (xrow, ycol) metres from the SCP. */
    public double[][] timeCOAPoly() { return poly2d(required("Grid/TimeCOAPoly")); }
    /** Grid/Row/DeltaKCOAPoly (cycles/m); {{0}} when absent. */
    public double[][] rowDeltaKCOAPoly() { return optionalPoly2d("Grid/Row/DeltaKCOAPoly"); }
    /** Grid/Col/DeltaKCOAPoly (cycles/m); {{0}} when absent. */
    public double[][] colDeltaKCOAPoly() { return optionalPoly2d("Grid/Col/DeltaKCOAPoly"); }
    public double[] polarAngPoly() { return poly1d(required("PFA/PolarAngPoly")); }
    public double[] spatialFreqSFPoly() { return poly1d(required("PFA/SpatialFreqSFPoly")); }
    public double grazeAng() { return num("SCPCOA", "GrazeAng"); }
    public double slopeAng() { return num("SCPCOA", "SlopeAng"); }
    public double incidenceAng() { return num("SCPCOA", "IncidenceAng"); }
    /** Radiometric/&lt;name&gt; as a 2-D poly in (xrow, ycol) metres, or null when absent. */
    public double[][] radiometricPoly(String name) {
        final MetadataElement e = element("Radiometric/" + name);
        return e == null ? null : poly2d(e);
    }
    /** True when increasing SICD column runs against the platform velocity (typical for left-looking). */
    public boolean colReversedInTime() {
        final double[] c = colUVect();
        final double[] v = arpVel(scpTime());
        return c[0] * v[0] + c[1] * v[1] + c[2] * v[2] < 0;
    }
    public double txFreqProcMin() { return num("ImageFormation/TxFrequencyProc", "MinProc"); }
    public double txFreqProcMax() { return num("ImageFormation/TxFrequencyProc", "MaxProc"); }

    public boolean hasRadiometric() { return element("Radiometric") != null; }

    /**
     * Thermal noise power at the SCP in dB of pixel power (|pixel|²), from an ABSOLUTE Radiometric/NoiseLevel; NaN
     * when there is none (a RELATIVE level gives no absolute floor).
     */
    public double noisePowerDb() {
        final MetadataElement nl = element("Radiometric/NoiseLevel");
        if (nl == null || !"ABSOLUTE".equals(nl.getAttributeString("NoiseLevelType", "").trim())
                || nl.getElement("NoisePoly") == null) {
            return Double.NaN;
        }
        return evalPoly2d(poly2d(nl.getElement("NoisePoly")), 0, 0);
    }

    /** Element at a slash-separated path below the SICD root, or null. */
    public MetadataElement element(String slashPath) {
        MetadataElement e = root;
        for (String part : slashPath.split("/")) {
            e = e.getElement(part);
            if (e == null) {
                return null;
            }
        }
        return e;
    }

    /** 1-D SICD polynomial: coefficients indexed by the Coef exponent1 attribute. */
    public static double[] poly1d(MetadataElement poly) {
        final MetadataElement[] coefs = coefs(poly);
        int order = -1;
        for (MetadataElement c : coefs) {
            order = Math.max(order, (int) c.getAttributeDouble("exponent1"));
        }
        final double[] p = new double[order + 1];
        for (MetadataElement c : coefs) {
            p[(int) c.getAttributeDouble("exponent1")] = c.getAttributeDouble("Coef");
        }
        return p;
    }

    /** 2-D SICD polynomial: [order1+1][order2+1], indexed by exponent1/exponent2. */
    public static double[][] poly2d(MetadataElement poly) {
        final int o1 = (int) poly.getAttributeDouble("order1");
        final int o2 = (int) poly.getAttributeDouble("order2");
        final double[][] p = new double[o1 + 1][o2 + 1];
        for (MetadataElement c : coefs(poly)) {
            p[(int) c.getAttributeDouble("exponent1")][(int) c.getAttributeDouble("exponent2")] = c.getAttributeDouble("Coef");
        }
        return p;
    }

    /** Evaluates p[i][j]·x^i·y^j. */
    public static double evalPoly2d(double[][] p, double x, double y) {
        double t = 0;
        for (int i = p.length - 1; i >= 0; i--) {
            double r = 0;
            for (int j = p[i].length - 1; j >= 0; j--) {
                r = r * y + p[i][j];
            }
            t = t * x + r;
        }
        return t;
    }

    // ---- helpers ----
    private double[][] optionalPoly2d(String slashPath) {
        final MetadataElement e = element(slashPath);
        if (e == null || Arrays.stream(e.getElements()).noneMatch(c -> "Coef".equals(c.getName()))) {
            return new double[][]{{0.0}};
        }
        return poly2d(e);
    }

    private MetadataElement required(String slashPath) {
        final MetadataElement e = element(slashPath);
        if (e == null) {
            throw new IllegalArgumentException("SICD field missing: SICD/" + slashPath);
        }
        return e;
    }

    private double num(String elemPath, String attr) {
        final MetadataElement e = required(elemPath);
        if (!e.containsAttribute(attr)) {
            throw new IllegalArgumentException("SICD field missing: SICD/" + elemPath + "/" + attr);
        }
        return e.getAttributeDouble(attr);
    }

    private String str(String elemPath, String attr) {
        final MetadataElement e = required(elemPath);
        if (!e.containsAttribute(attr)) {
            throw new IllegalArgumentException("SICD field missing: SICD/" + elemPath + "/" + attr);
        }
        return e.getAttributeString(attr).trim();
    }

    private static MetadataElement child(MetadataElement parent, String name) {
        final MetadataElement e = parent.getElement(name);
        if (e == null) {
            throw new IllegalArgumentException("SICD field missing: " + parent.getName() + "/" + name);
        }
        return e;
    }

    private static MetadataElement[] coefs(MetadataElement poly) {
        final MetadataElement[] coefs = Arrays.stream(poly.getElements())
                .filter(e -> "Coef".equals(e.getName())).toArray(MetadataElement[]::new);
        if (coefs.length == 0) {
            throw new IllegalArgumentException("SICD field missing: " + poly.getName() + "/Coef");
        }
        return coefs;
    }

    private static double[] xyz(MetadataElement e) {
        return new double[]{e.getAttributeDouble("X"), e.getAttributeDouble("Y"), e.getAttributeDouble("Z")};
    }

    private static int icpIndex(MetadataElement icp) {
        final String idx = icp.getAttributeString("index").trim();
        final int colon = idx.indexOf(':');
        return Integer.parseInt(colon < 0 ? idx : idx.substring(0, colon));
    }

    static double[] derivative(double[] p) {
        if (p.length <= 1) {
            return new double[]{0.0};
        }
        final double[] d = new double[p.length - 1];
        for (int i = 1; i < p.length; i++) {
            d[i - 1] = i * p[i];
        }
        return d;
    }

    static double horner(double[] p, double x) {
        double y = 0;
        for (int i = p.length - 1; i >= 0; i--) {
            y = y * x + p[i];
        }
        return y;
    }
}
