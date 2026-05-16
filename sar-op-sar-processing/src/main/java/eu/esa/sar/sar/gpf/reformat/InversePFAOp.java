/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 */
package eu.esa.sar.sar.gpf.reformat;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;

import java.awt.Rectangle;

/**
 * Resample a SICD/PFA complex image onto a zero-Doppler slant-range / azimuth-time
 * grid suitable for SNAP's Range-Doppler operators (Terrain Correction, Calibration,
 * InSAR). See {@code docs/superpowers/specs/2026-05-15-umbra-inverse-pfa-design.md}.
 */
@OperatorMetadata(alias = "Inverse-PFA",
        category    = "Radar/SAR Utilities/Reformat",
        authors     = "SkyWatch",
        version     = "1.0",
        copyright   = "Copyright (C) 2026 by SkyWatch Space Applications Inc.",
        description = "Resample a SICD/PFA complex image onto a zero-Doppler "
                    + "slant-range / azimuth-time grid suitable for Range-Doppler "
                    + "operators (TC, Calibration, InSAR).")
public class InversePFAOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;

    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "Output azimuth-time line count.", label = "Output azimuth samples")
    private Integer outputAzimuthSamples;

    @Parameter(description = "Output slant-range sample count.", label = "Output range samples")
    private Integer outputRangeSamples;

    @Parameter(valueSet = {"native", "square_pixels_slant", "custom"},
               defaultValue = "native", label = "Output sampling")
    private String outputSampling = "native";

    @Parameter(label = "Custom slant-range spacing [m]")
    private Double customSlantRangeSpacing;

    @Parameter(label = "Custom azimuth time spacing [s]")
    private Double customAzimuthTimeSpacing;

    @Parameter(valueSet = {"4", "6", "8", "12", "16"}, defaultValue = "8",
               label = "Sinc kernel half-width")
    private int interpolatorRangeKernelSize = 8;

    @Parameter(defaultValue = "true", label = "Apply phase correction")
    private boolean applyPhaseCorrection = true;

    @Parameter(defaultValue = "64", label = "Anchor grid step (pixels)")
    private int anchorGridStep = 64;

    // Internal state populated by initialize()
    private SICDMetadata sicd;
    private Band iSrc;
    private Band qSrc;
    private int outWidth;   // range samples
    private int outHeight;  // azimuth samples
    private double rFirst;  // slant range to first output sample [m]
    private double rLast;
    private double dr;      // slant range spacing [m]
    private double tFirst;  // first-line scp-relative azimuth time [s]
    private double tLast;
    private double dt;      // azimuth time interval [s]

    // Anchor-grid state populated by doExecute()
    private int anchorRowCount;
    private int anchorColCount;
    private float[] anchorRowPfa;
    private float[] anchorColPfa;
    private float[] anchorCosPhi;
    private float[] anchorSinPhi;
    private float[] anchorSigma0Scale;  // null if SICD has no Radiometric block
    private float[] anchorBeta0Scale;
    private float[] anchorGamma0Scale;
    private boolean executed;

    @Override
    public void initialize() throws OperatorException {
        try {
            // 1. Check source has algorithm = PFA in abstracted metadata.
            MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);
            String algo = absRoot.getAttributeString(AbstractMetadata.algorithm, "");
            if (!"PFA".equals(algo)) {
                throw new OperatorException("Inverse-PFA requires a PFA source product (algorithm=PFA); got: " + algo);
            }

            // 2. Auto-discover real/imag bands by Unit.
            iSrc = findBandByUnit(sourceProduct, Unit.REAL);
            qSrc = findBandByUnit(sourceProduct, Unit.IMAGINARY);
            if (iSrc == null || qSrc == null) {
                throw new OperatorException("Inverse-PFA requires source with REAL and IMAGINARY bands");
            }

            // 3. Pull SICD XML subtree out of original_product_metadata.
            MetadataElement sicdRoot = findSicdRoot(sourceProduct);
            if (sicdRoot == null) {
                throw new OperatorException("SICD metadata not found in original_product_metadata");
            }
            sicd = new SICDMetadata(sicdRoot);
            sicd.validateForInversePFA();

            // 4. Compute output extent. First-pass: centered on SCP at SCPCOA range.
            //    Anchor-grid corner refinement happens in doExecute().
            double rScp = sicd.scpCoaSlantRange();
            double dRange = absRoot.getAttributeDouble(AbstractMetadata.range_spacing, 0.5);
            double dAzm   = absRoot.getAttributeDouble(AbstractMetadata.azimuth_spacing, 0.5);
            int srcW = sourceProduct.getSceneRasterWidth();
            int srcH = sourceProduct.getSceneRasterHeight();
            outWidth  = (outputRangeSamples  == null) ? srcW : outputRangeSamples;
            outHeight = (outputAzimuthSamples == null) ? srcH : outputAzimuthSamples;
            dr = dRange;
            // Azimuth time interval = ground spacing / |orbit velocity|.
            double[] vScp = sicd.scpCoaArpVel();
            double vMag = Math.sqrt(vScp[0]*vScp[0] + vScp[1]*vScp[1] + vScp[2]*vScp[2]);
            if (vMag < 1.0) {
                throw new OperatorException("ARP velocity magnitude is implausibly small: " + vMag);
            }
            dt = dAzm / vMag;
            rFirst = rScp - dr * (outWidth - 1) / 2.0;
            rLast  = rScp + dr * (outWidth - 1) / 2.0;
            tFirst = sicd.scpCoaTime() - dt * (outHeight - 1) / 2.0;
            tLast  = sicd.scpCoaTime() + dt * (outHeight - 1) / 2.0;

            // 5. Build the target product.
            targetProduct = new Product(sourceProduct.getName() + "_zdop",
                    sourceProduct.getProductType(), outWidth, outHeight);
            ProductUtils.copyProductNodes(sourceProduct, targetProduct);
            // Drop the source's footprint geocoding — the new grid has a different one.
            targetProduct.setSceneGeoCoding(null);

            Band iTgt = new Band(iSrc.getName(), ProductData.TYPE_FLOAT32, outWidth, outHeight);
            iTgt.setUnit(Unit.REAL);
            iTgt.setNoDataValue(0.0);
            iTgt.setNoDataValueUsed(true);
            targetProduct.addBand(iTgt);
            Band qTgt = new Band(qSrc.getName(), ProductData.TYPE_FLOAT32, outWidth, outHeight);
            qTgt.setUnit(Unit.IMAGINARY);
            qTgt.setNoDataValue(0.0);
            qTgt.setNoDataValueUsed(true);
            targetProduct.addBand(qTgt);
            ReaderUtils.createVirtualIntensityBand(targetProduct, iTgt, qTgt, "_VV");

            // 6. Override abstracted metadata for the new zero-Doppler grid.
            MetadataElement tgtAbs = AbstractMetadata.getAbstractedMetadata(targetProduct);
            AbstractMetadata.setAttribute(tgtAbs, AbstractMetadata.algorithm,
                    "zero-Doppler (Inverse-PFA from SICD)");
            AbstractMetadata.setAttribute(tgtAbs, AbstractMetadata.PRODUCT_TYPE, "SLC");
            AbstractMetadata.setAttribute(tgtAbs, AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
            AbstractMetadata.setAttribute(tgtAbs, AbstractMetadata.slant_range_to_first_pixel, rFirst);
            AbstractMetadata.setAttribute(tgtAbs, AbstractMetadata.range_spacing, dr);
            AbstractMetadata.setAttribute(tgtAbs, AbstractMetadata.range_sampling_rate,
                    299_792_458.0 / (2.0 * dr) / 1.0e6); // MHz
            AbstractMetadata.setAttribute(tgtAbs, AbstractMetadata.line_time_interval, dt);
            AbstractMetadata.setAttribute(tgtAbs, AbstractMetadata.pulse_repetition_frequency, 1.0 / dt);
            AbstractMetadata.setAttribute(tgtAbs, AbstractMetadata.bistatic_correction_applied, 0);
            AbstractMetadata.setAttribute(tgtAbs, AbstractMetadata.num_samples_per_line, outWidth);
            AbstractMetadata.setAttribute(tgtAbs, AbstractMetadata.num_output_lines, outHeight);

            // first_line_time / last_line_time on the new grid
            ProductData.UTC collectStart = sicd.timelineCollectStart();
            double mjdFirst = collectStart.getMJD() + tFirst / 86400.0;
            double mjdLast  = collectStart.getMJD() + tLast  / 86400.0;
            AbstractMetadata.setAttribute(tgtAbs, AbstractMetadata.first_line_time,
                    new ProductData.UTC(mjdFirst));
            AbstractMetadata.setAttribute(tgtAbs, AbstractMetadata.last_line_time,
                    new ProductData.UTC(mjdLast));

            // Doppler centroid: zero polynomial (now physically true, not synthesized).
            MetadataElement dopList = tgtAbs.getElement(AbstractMetadata.dop_coefficients);
            for (MetadataElement child : dopList.getElements()) dopList.removeElement(child);
            MetadataElement dop1 = new MetadataElement("DopplerCentroidCoefficients");
            dopList.addElement(dop1);
            dop1.setAttributeUTC(AbstractMetadata.dop_coef_time, new ProductData.UTC(mjdFirst));
            MetadataElement coef = new MetadataElement(AbstractMetadata.coefficient + ".1");
            dop1.addElement(coef);
            AbstractMetadata.addAbstractedAttribute(coef, AbstractMetadata.dop_coef,
                    ProductData.TYPE_FLOAT64, "", "Doppler Centroid Coefficient");
            AbstractMetadata.setAttribute(coef, AbstractMetadata.dop_coef, 0.0);
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    @Override
    public void doExecute(ProgressMonitor pm) throws OperatorException {
        try {
            pm.beginTask("Precomputing Inverse-PFA anchor grid", 100);

            // 1. Anchor grid dimensions
            anchorRowCount = (outHeight + anchorGridStep - 1) / anchorGridStep + 1;
            anchorColCount = (outWidth  + anchorGridStep - 1) / anchorGridStep + 1;
            int total = anchorRowCount * anchorColCount;
            anchorRowPfa = new float[total];
            anchorColPfa = new float[total];
            anchorCosPhi = new float[total];
            anchorSinPhi = new float[total];

            // Optional calibration polynomials (only if SICD provides them)
            final boolean hasRadiometric = sicd.radiometricBlockPresent();
            final double[][] sigma0SF = hasRadiometric ? sicd.radiometricSigma0SFPoly() : null;
            final double[][] beta0SF  = hasRadiometric ? sicd.radiometricBeta0SFPoly()  : null;
            final double[][] gamma0SF = hasRadiometric ? sicd.radiometricGamma0SFPoly() : null;
            if (hasRadiometric) {
                anchorSigma0Scale = new float[total];
                anchorBeta0Scale  = new float[total];
                anchorGamma0Scale = new float[total];
            }

            // 2. Pull constants from SICD metadata
            double[] scpEcf = sicd.geoScpECF();
            double[] fpn = sicd.pfaFpn();
            double[] ipn = sicd.pfaIpn();
            double[] uRow = sicd.gridRowUVectECF();
            double[] uCol = sicd.gridColUVectECF();
            double ssRow = sicd.gridRowSS();
            double ssCol = sicd.gridColSS();
            int nRowSrc = sourceProduct.getSceneRasterHeight();
            int nColSrc = sourceProduct.getSceneRasterWidth();
            double fc = 0.5 * (sicd.imageFormationTxFreqMinProc() + sicd.imageFormationTxFreqMaxProc());
            double tauRef = 2.0 * sicd.scpCoaSlantRange() / 299_792_458.0;
            int side = "LEFT".equals(sicd.scpCoaSideOfTrack()) ? -1 : +1;
            double[] polarAngPoly = sicd.pfaPolarAngPoly();
            double[] spatialFreqSFPoly = sicd.pfaSpatialFreqSFPoly();
            double[][] timeCOAPoly = sicd.gridTimeCOAPoly();
            double[][] dkRowPoly = sicd.gridRowDeltaKCOAPoly();
            double[][] dkColPoly = sicd.gridColDeltaKCOAPoly();

            // 3. Fill anchor grid
            for (int aRow = 0; aRow < anchorRowCount; aRow++) {
                int outI = Math.min(aRow * anchorGridStep, outHeight - 1);
                double tZd = tFirst + outI * dt;
                double[] arpPos = sicd.arpPosECF(tZd);
                double[] arpVel = sicd.arpVelECF(tZd);

                for (int aCol = 0; aCol < anchorColCount; aCol++) {
                    int outJ = Math.min(aCol * anchorGridStep, outWidth - 1);
                    double r = rFirst + outJ * dr;

                    double[] groundP = InversePFAKernel.groundPlaneIntersection(
                            arpPos, arpVel, r, scpEcf, fpn, side);
                    double[] rowCol = InversePFAKernel.projectToImagePlane(
                            groundP, scpEcf, uRow, uCol, ssRow, ssCol, nRowSrc, nColSrc);
                    double phi = applyPhaseCorrection
                            ? InversePFAKernel.pfaToZeroDopPhase(
                                    rowCol[0], rowCol[1], groundP, scpEcf, ipn, fpn,
                                    polarAngPoly, spatialFreqSFPoly,
                                    timeCOAPoly, dkRowPoly, dkColPoly,
                                    fc, tauRef, ssRow, ssCol, nRowSrc, nColSrc, r)
                            : 0.0;

                    int idx = aRow * anchorColCount + aCol;
                    anchorRowPfa[idx] = (float) rowCol[0];
                    anchorColPfa[idx] = (float) rowCol[1];
                    anchorCosPhi[idx] = (float) Math.cos(phi);
                    anchorSinPhi[idx] = (float) Math.sin(phi);

                    if (hasRadiometric) {
                        anchorSigma0Scale[idx] = (float) InversePFAKernel.evalPoly2d(sigma0SF, rowCol[0], rowCol[1]);
                        anchorBeta0Scale[idx]  = (float) InversePFAKernel.evalPoly2d(beta0SF,  rowCol[0], rowCol[1]);
                        anchorGamma0Scale[idx] = (float) InversePFAKernel.evalPoly2d(gamma0SF, rowCol[0], rowCol[1]);
                    }
                }
            }
            pm.worked(60);

            // 4. Build TPGs from the anchor grid
            buildTPGs();
            pm.worked(30);

            // 5. Build a tie-point geocoding
            buildGeoCoding();
            pm.worked(10);

            executed = true;
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    @Override
    public void computeTile(Band targetBand, Tile targetTile, ProgressMonitor pm) throws OperatorException {
        try {
            if (!executed) {
                throw new OperatorException("doExecute() did not run before computeTile()");
            }
            final Rectangle tgtRect = targetTile.getRectangle();
            final boolean writingI = Unit.REAL.equals(targetBand.getUnit());

            // Determine which source patch we need.
            int aRowMin = Math.max(0, tgtRect.y / anchorGridStep - 1);
            int aRowMax = Math.min(anchorRowCount - 1, (tgtRect.y + tgtRect.height) / anchorGridStep + 1);
            int aColMin = Math.max(0, tgtRect.x / anchorGridStep - 1);
            int aColMax = Math.min(anchorColCount - 1, (tgtRect.x + tgtRect.width) / anchorGridStep + 1);

            float minRow = Float.POSITIVE_INFINITY, maxRow = Float.NEGATIVE_INFINITY;
            float minCol = Float.POSITIVE_INFINITY, maxCol = Float.NEGATIVE_INFINITY;
            for (int ar = aRowMin; ar <= aRowMax; ar++) {
                for (int ac = aColMin; ac <= aColMax; ac++) {
                    int idx = ar * anchorColCount + ac;
                    minRow = Math.min(minRow, anchorRowPfa[idx]);
                    maxRow = Math.max(maxRow, anchorRowPfa[idx]);
                    minCol = Math.min(minCol, anchorColPfa[idx]);
                    maxCol = Math.max(maxCol, anchorColPfa[idx]);
                }
            }

            int kernelHalf = interpolatorRangeKernelSize;
            int srcW = sourceProduct.getSceneRasterWidth();
            int srcH = sourceProduct.getSceneRasterHeight();
            int srcX = Math.max(0, (int) Math.floor(minCol) - kernelHalf);
            int srcY = Math.max(0, (int) Math.floor(minRow) - kernelHalf);
            int srcXend = Math.min(srcW, (int) Math.ceil(maxCol) + kernelHalf);
            int srcYend = Math.min(srcH, (int) Math.ceil(maxRow) + kernelHalf);
            if (srcXend <= srcX || srcYend <= srcY) {
                // Anchor cell projects entirely outside the source — fill with zero.
                ProductData tgtData = targetTile.getDataBuffer();
                for (int y = tgtRect.y; y < tgtRect.y + tgtRect.height; y++) {
                    for (int x = tgtRect.x; x < tgtRect.x + tgtRect.width; x++) {
                        tgtData.setElemFloatAt(targetTile.getDataBufferIndex(x, y), 0f);
                    }
                }
                return;
            }
            Rectangle srcRect = new Rectangle(srcX, srcY, srcXend - srcX, srcYend - srcY);

            Tile srcITile = getSourceTile(iSrc, srcRect);
            Tile srcQTile = getSourceTile(qSrc, srcRect);
            float[] iPatch = (float[]) srcITile.getDataBuffer().getElems();
            float[] qPatch = (float[]) srcQTile.getDataBuffer().getElems();
            int patchStride = srcRect.width;

            float[] iqBuf = new float[2];
            ProductData tgtData = targetTile.getDataBuffer();

            for (int y = tgtRect.y; y < tgtRect.y + tgtRect.height; y++) {
                double aRowF = (double) y / anchorGridStep;
                int aRow0 = Math.max(0, Math.min(anchorRowCount - 2, (int) Math.floor(aRowF)));
                double tRow = aRowF - aRow0;

                for (int x = tgtRect.x; x < tgtRect.x + tgtRect.width; x++) {
                    double aColF = (double) x / anchorGridStep;
                    int aCol0 = Math.max(0, Math.min(anchorColCount - 2, (int) Math.floor(aColF)));
                    double tCol = aColF - aCol0;

                    double rowPfa = bilerp(anchorRowPfa, aRow0, aCol0, tRow, tCol);
                    double colPfa = bilerp(anchorColPfa, aRow0, aCol0, tRow, tCol);
                    double cosPhi = bilerp(anchorCosPhi, aRow0, aCol0, tRow, tCol);
                    double sinPhi = bilerp(anchorSinPhi, aRow0, aCol0, tRow, tCol);

                    InversePFAKernel.sincInterpolateComplex(
                            iPatch, qPatch, patchStride, srcRect.x, srcRect.y,
                            rowPfa, colPfa, kernelHalf, iqBuf);

                    float iSicd = iqBuf[0];
                    float qSicd = iqBuf[1];
                    float iOut = (float) (cosPhi * iSicd - sinPhi * qSicd);
                    float qOut = (float) (sinPhi * iSicd + cosPhi * qSicd);
                    tgtData.setElemFloatAt(targetTile.getDataBufferIndex(x, y),
                            writingI ? iOut : qOut);
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    private void buildTPGs() {
        final int gw = anchorColCount;
        final int gh = anchorRowCount;
        float[] srt = new float[gw * gh];
        float[] ia  = new float[gw * gh];
        float[] zdt = new float[gw * gh];
        final double C = 299_792_458.0;
        final double incCenter = sicd.scpCoaIncidenceAng();

        for (int j = 0; j < gh; j++) {
            int outI = Math.min(j * anchorGridStep, outHeight - 1);
            double tZdSec = tFirst + outI * dt;
            double zdtNs = (tZdSec - tFirst) * 1.0e9;
            for (int i = 0; i < gw; i++) {
                int outJ = Math.min(i * anchorGridStep, outWidth - 1);
                double r = rFirst + outJ * dr;
                srt[j * gw + i] = (float) ((r / C) * 1.0e9);  // one-way time, ns
                ia[j * gw + i]  = (float) incCenter;
                zdt[j * gw + i] = (float) zdtNs;
            }
        }

        double subSamplingX = (double) (outWidth - 1)  / (gw - 1);
        double subSamplingY = (double) (outHeight - 1) / (gh - 1);

        TiePointGrid srtGrid = new TiePointGrid(OperatorUtils.TPG_SLANT_RANGE_TIME, gw, gh, 0, 0,
                subSamplingX, subSamplingY, srt);
        srtGrid.setUnit(Unit.NANOSECONDS);
        targetProduct.addTiePointGrid(srtGrid);

        TiePointGrid iaGrid = new TiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE, gw, gh, 0, 0,
                subSamplingX, subSamplingY, ia);
        iaGrid.setUnit(Unit.DEGREES);
        targetProduct.addTiePointGrid(iaGrid);

        TiePointGrid zdtGrid = new TiePointGrid("zero_doppler_time", gw, gh, 0, 0,
                subSamplingX, subSamplingY, zdt);
        zdtGrid.setUnit(Unit.NANOSECONDS);
        targetProduct.addTiePointGrid(zdtGrid);

        // Calibration scale TPGs (sigma0, beta0, gamma0). Each is evaluated at the
        // anchor grid's (row_pfa, col_pfa) so that
        //    σ₀(x, y) = DN²(x, y) · sigma0_scale_tpg(x, y)
        // — and equivalently for β₀ / γ₀. UmbraCalibrator reads these directly.
        if (anchorSigma0Scale != null) {
            TiePointGrid s0 = new TiePointGrid("sigma0_scale", gw, gh, 0, 0,
                    subSamplingX, subSamplingY, anchorSigma0Scale.clone());
            targetProduct.addTiePointGrid(s0);
            TiePointGrid b0 = new TiePointGrid("beta0_scale", gw, gh, 0, 0,
                    subSamplingX, subSamplingY, anchorBeta0Scale.clone());
            targetProduct.addTiePointGrid(b0);
            TiePointGrid g0 = new TiePointGrid("gamma0_scale", gw, gh, 0, 0,
                    subSamplingX, subSamplingY, anchorGamma0Scale.clone());
            targetProduct.addTiePointGrid(g0);
        }
    }

    private void buildGeoCoding() {
        // First-pass: SCP-only corner-degenerate geocoding.
        // A proper 4-corner geocoding from SICD GeoData.ImageCorners is a follow-up
        // (tracked in the design spec out-of-scope list).
        double[] scpLLH = sicd.geoScpLLH();
        ReaderUtils.addGeoCoding(targetProduct,
                new double[]{scpLLH[0], scpLLH[0], scpLLH[0], scpLLH[0]},
                new double[]{scpLLH[1], scpLLH[1], scpLLH[1], scpLLH[1]});
    }

    private double bilerp(float[] grid, int aRow0, int aCol0, double tRow, double tCol) {
        int s = anchorColCount;
        double a = grid[aRow0       * s + aCol0    ];
        double b = grid[aRow0       * s + aCol0 + 1];
        double c = grid[(aRow0 + 1) * s + aCol0    ];
        double d = grid[(aRow0 + 1) * s + aCol0 + 1];
        return (1 - tRow) * ((1 - tCol) * a + tCol * b) + tRow * ((1 - tCol) * c + tCol * d);
    }

    private static Band findBandByUnit(Product p, String unit) {
        for (Band b : p.getBands()) {
            if (unit.equals(b.getUnit())) return b;
        }
        return null;
    }

    private static MetadataElement findSicdRoot(Product p) {
        MetadataElement orig = AbstractMetadata.getOriginalProductMetadata(p);
        if (orig == null) return null;
        MetadataElement pm = orig.getElement("ProductMetadata");
        if (pm == null) return null;
        MetadataElement derived = pm.getElement("derivedProducts");
        if (derived == null) derived = pm.getElement("derived_products");
        if (derived == null) return null;
        MetadataElement sicdContainer = derived.getElement("SICD");
        if (sicdContainer == null) return null;
        // The reader may nest SICD/SICD (UmbraSICDProductDirectory line 247-250).
        MetadataElement inner = sicdContainer.getElement("SICD");
        return inner != null ? inner : sicdContainer;
    }

    public static class Spi extends OperatorSpi {
        public Spi() { super(InversePFAOp.class); }
    }
}
