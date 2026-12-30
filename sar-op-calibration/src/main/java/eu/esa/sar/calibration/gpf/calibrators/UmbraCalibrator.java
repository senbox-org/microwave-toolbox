/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 */
package eu.esa.sar.calibration.gpf.calibrators;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.calibration.gpf.support.BaseCalibrator;
import eu.esa.sar.calibration.gpf.support.Calibrator;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.TileIndex;

import java.awt.Rectangle;
import java.io.File;

/**
 * Calibration for Umbra products. Consumes the per-pixel scale-factor tie-point
 * grids ({@code sigma0_scale}, {@code beta0_scale}, {@code gamma0_scale}) that
 * {@link eu.esa.sar.sar.gpf.reformat.InversePFAOp InversePFAOp} emits from the
 * SICD Radiometric polynomials. For sources lacking those TPGs (e.g. Umbra GEC
 * detected product), falls back to a constant {@code calibration_factor} from
 * the abstracted metadata plus ellipsoid incidence-angle compensation.
 */
public class UmbraCalibrator extends BaseCalibrator implements Calibrator {

    private static final String[] SUPPORTED_MISSIONS = new String[] {"Umbra"};

    private TiePointGrid sigma0Scale;
    private TiePointGrid beta0Scale;
    private TiePointGrid gamma0Scale;
    private TiePointGrid incidenceAngle;
    private boolean tpgPath;       // true if scale TPGs are present
    private double constantScale;  // fallback for GEC / no-TPG sources

    public UmbraCalibrator() {}

    @Override
    public String[] getSupportedMissions() {
        return SUPPORTED_MISSIONS;
    }

    @Override
    public void setExternalAuxFile(File file) throws OperatorException {
        if (file != null) {
            throw new OperatorException("No external auxiliary file should be selected for Umbra product");
        }
    }

    @Override
    public void setAuxFileFlag(String file) {
    }

    @Override
    public void initialize(final Operator op, final Product srcProduct, final Product tgtProduct,
                           final boolean mustPerformRetroCalibration, final boolean mustUpdateMetadata)
            throws OperatorException {
        try {
            calibrationOp = op;
            sourceProduct = srcProduct;
            targetProduct = tgtProduct;

            absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);

            final String mission = absRoot.getAttributeString(AbstractMetadata.MISSION);
            if (!"Umbra".equals(mission)) {
                throw new OperatorException(mission + " is not a valid mission for Umbra Calibration");
            }

            // Refuse PFA sources — they must be reformatted first.
            if ("PFA".equals(absRoot.getAttributeString(AbstractMetadata.algorithm, ""))) {
                throw new OperatorException("Source is a PFA-focused Umbra SICD. Run Inverse-PFA " +
                        "Reformat first to obtain a zero-Doppler SLC with per-pixel calibration TPGs.");
            }

            getSampleType();

            // the readers never set the flag: a product calibrated by SNAP has it, whatever its bands are named
            final org.esa.snap.core.datamodel.MetadataElement absIn = AbstractMetadata.getAbstractedMetadata(sourceProduct);
            if (absIn != null && AbstractMetadata.getAttributeBoolean(absIn, AbstractMetadata.abs_calibration_flag)) {
                throw new OperatorException("The product is calibrated already (abs_calibration_flag)");
            }
            for (Band band : sourceProduct.getBands()) { // the scales are for DN: a Sigma0 band was scaled again
                if (quantityOf(band.getName()) != CalibratedQuantity.OTHER) {
                    throw new OperatorException("The product is calibrated already (band " + band.getName() + ")");
                }
            }

            sigma0Scale = sourceProduct.getTiePointGrid("sigma0_scale");
            beta0Scale  = sourceProduct.getTiePointGrid("beta0_scale");
            gamma0Scale = sourceProduct.getTiePointGrid("gamma0_scale");
            tpgPath = sigma0Scale != null && beta0Scale != null && gamma0Scale != null;

            if (!tpgPath) {
                // Fallback: constant scale from abstracted metadata. Used for GEC.
                constantScale = absRoot.getAttributeDouble(AbstractMetadata.calibration_factor, 0.0);
                // NO_METADATA is the abstracted header's placeholder, not a calibration constant
                if (constantScale <= 0.0 || constantScale == AbstractMetadata.NO_METADATA) {
                    throw new OperatorException("Umbra source has no calibration metadata. " +
                            "For SICD sources, run Inverse-PFA Reformat first; for GEC sources, " +
                            "ensure the reader exposes calibration_factor.");
                }
                incidenceAngle = OperatorUtils.getIncidenceAngle(sourceProduct);
                if (incidenceAngle == null && (outputSigmaBand || outputGammaBand)) {
                    // refused here, not when the first tile is written
                    throw new OperatorException("The product has no incidence_angle grid: only Beta0 can be computed");
                }
            }

            if (mustUpdateMetadata) {
                AbstractMetadata.getAbstractedMetadata(targetProduct)
                        .getAttribute(AbstractMetadata.abs_calibration_flag).getData().setElemBoolean(true);
            }
        } catch (Exception e) {
            throw new OperatorException(e);
        }
    }

    @Override
    public void computeTile(Band targetBand, Tile targetTile, ProgressMonitor pm) throws OperatorException {

        final Rectangle rect = targetTile.getRectangle();
        final int x0 = rect.x, y0 = rect.y, w = rect.width, h = rect.height;

        final String[] srcBandNames = targetBandNameToSourceBandName.get(targetBand.getName());
        Band sourceBand1;
        Tile sourceRaster1;
        ProductData srcData1;
        ProductData srcData2 = null;
        if (srcBandNames.length == 1) {
            sourceBand1 = sourceProduct.getBand(srcBandNames[0]);
            sourceRaster1 = calibrationOp.getSourceTile(sourceBand1, rect);
            srcData1 = sourceRaster1.getDataBuffer();
        } else {
            sourceBand1 = sourceProduct.getBand(srcBandNames[0]);
            final Band sourceBand2 = sourceProduct.getBand(srcBandNames[1]);
            sourceRaster1 = calibrationOp.getSourceTile(sourceBand1, rect);
            final Tile sourceRaster2 = calibrationOp.getSourceTile(sourceBand2, rect);
            srcData1 = sourceRaster1.getDataBuffer();
            srcData2 = sourceRaster2.getDataBuffer();
        }

        final Unit.UnitType tgtBandUnit = Unit.getUnitType(targetBand);
        final Unit.UnitType srcBandUnit = Unit.getUnitType(sourceBand1);

        // Choose scale TPG by target band name prefix.
        final TiePointGrid scaleTpg = chooseScaleTpg(targetBand.getName());

        final ProductData trgData = targetTile.getDataBuffer();
        final TileIndex srcIndex = new TileIndex(sourceRaster1);
        final TileIndex tgtIndex = new TileIndex(targetTile);

        final int maxY = y0 + h;
        final int maxX = x0 + w;

        double dn, i, q, phaseTerm = 0.0;
        if (!tpgPath && incidenceAngle == null && !isBeta0Target(targetBand.getName())) {
            // beta0 was written into the Sigma0 and Gamma0 bands
            throw new OperatorException("The product has no incidence_angle grid: only Beta0 can be computed");
        }

        for (int y = y0; y < maxY; ++y) {
            srcIndex.calculateStride(y);
            tgtIndex.calculateStride(y);
            for (int x = x0; x < maxX; ++x) {
                final int srcIdx = srcIndex.getIndex(x);
                final int tgtIdx = tgtIndex.getIndex(x);

                dn = srcData1.getElemDoubleAt(srcIdx);
                if (srcBandUnit == Unit.UnitType.AMPLITUDE) {
                    dn *= dn;
                } else if (srcBandUnit == Unit.UnitType.INTENSITY) {
                    // already DN²
                } else if (srcBandUnit == Unit.UnitType.REAL) {
                    i = dn;
                    q = srcData2.getElemDoubleAt(srcIdx);
                    dn = i * i + q * q;
                    if (dn > 0.0) {
                        if (tgtBandUnit == Unit.UnitType.REAL) {
                            phaseTerm = i / Math.sqrt(dn);
                        } else if (tgtBandUnit == Unit.UnitType.IMAGINARY) {
                            phaseTerm = q / Math.sqrt(dn);
                        }
                    } else {
                        phaseTerm = 0.0;
                    }
                } else if (srcBandUnit == Unit.UnitType.INTENSITY_DB) {
                    dn = Math.pow(10, dn / 10.0);
                } else {
                    throw new OperatorException("Umbra Calibration: unhandled source band unit " + srcBandUnit);
                }

                double sigma;
                if (tpgPath) {
                    sigma = dn * scaleTpg.getPixelDouble(x, y);
                } else {
                    // GEC fallback: σ₀ = β₀ · sin(θ_inc); β₀ = constantScale · DN².
                    sigma = dn * constantScale;
                    if (isSigma0Target(targetBand.getName()) && incidenceAngle != null) {
                        sigma *= Math.sin(incidenceAngle.getPixelDouble(x, y) * Constants.DTOR);
                    } else if (isGamma0Target(targetBand.getName()) && incidenceAngle != null) {
                        sigma *= Math.sin(incidenceAngle.getPixelDouble(x, y) * Constants.DTOR)
                               / Math.cos(incidenceAngle.getPixelDouble(x, y) * Constants.DTOR);
                    }
                    // Beta0 needs no incidence correction.
                }

                if (isComplex && outputImageInComplex) {
                    sigma = Math.sqrt(Math.max(0.0, sigma)) * phaseTerm;
                }

                if (outputImageScaleInDb) {
                    sigma = linearToDb(sigma, targetBand.getNoDataValue());
                }

                trgData.setElemDoubleAt(tgtIdx, sigma);
            }
        }
    }

    private TiePointGrid chooseScaleTpg(String targetBandName) {
        if (!tpgPath) return null;
        if (isSigma0Target(targetBandName)) return sigma0Scale;
        if (isBeta0Target(targetBandName))  return beta0Scale;
        if (isGamma0Target(targetBandName)) return gamma0Scale;
        // Unknown target — default to sigma0.
        return sigma0Scale;
    }

    private static boolean isSigma0Target(String name) { return name.startsWith("Sigma0"); }
    private static boolean isBeta0Target(String name)  { return name.startsWith("Beta0"); }
    private static boolean isGamma0Target(String name) { return name.startsWith("Gamma0"); }

    @Override
    public double applyCalibration(
            final double v, final double rangeIndex, final double azimuthIndex, final double slantRange,
            final double satelliteHeight, final double sceneToEarthCentre, final double localIncidenceAngle,
            final String bandName, final String bandPolar, final Unit.UnitType bandUnit, int[] subSwathIndex) {

        double dn;
        if (bandUnit == Unit.UnitType.AMPLITUDE) {
            dn = v * v;
        } else if (bandUnit == Unit.UnitType.INTENSITY || bandUnit == Unit.UnitType.REAL || bandUnit == Unit.UnitType.IMAGINARY) {
            dn = v;
        } else if (bandUnit == Unit.UnitType.INTENSITY_DB) {
            dn = Math.pow(10, v / 10.0);
        } else {
            throw new OperatorException("Unknown band unit");
        }
        if (tpgPath) {
            // beta0 has no incidence angle in it
            return dn * beta0Scale.getPixelDouble(rangeIndex, azimuthIndex) * Math.sin(localIncidenceAngle * Constants.DTOR);
        }
        return dn * constantScale * Math.sin(localIncidenceAngle * Constants.DTOR);
    }

    @Override
    public double applyRetroCalibration(int x, int y, double v, String bandPolar, final Unit.UnitType bandUnit, int[] subSwathIndex) {
        return v; // applyCalibration does it all
    }

    @Override
    public void removeFactorsForCurrentTile(Band targetBand, Tile targetTile, String srcBandName) throws OperatorException {
        Band sourceBand = sourceProduct.getBand(targetBand.getName());
        Tile sourceTile = calibrationOp.getSourceTile(sourceBand, targetTile.getRectangle());
        targetTile.setRawSamples(sourceTile.getRawSamples());
    }
}
