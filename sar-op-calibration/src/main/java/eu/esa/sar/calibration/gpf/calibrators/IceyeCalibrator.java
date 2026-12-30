/*
 * Copyright (C) 2019 by SkyWatch Space Applications http://www.skywatch.com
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
package eu.esa.sar.calibration.gpf.calibrators;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.calibration.gpf.support.BaseCalibrator;
import eu.esa.sar.calibration.gpf.support.Calibrator;
import eu.esa.sar.commons.product.Missions;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.TileIndex;

import java.awt.*;
import java.io.File;

/**
 * Calibration for ICEYE products.
 */

public class IceyeCalibrator extends BaseCalibrator implements Calibrator {

    private static final String[] SUPPORTED_MISSIONS = new String[] {"ICEYE", Missions.ICEYE};

    private boolean inputSigma0 = false;
    private double calibrationFactor;
    private TiePointGrid incidenceAngle = null;

    /**
     * Default constructor. The graph processing framework
     * requires that an operator has a default constructor.
     */
    public IceyeCalibrator() {
    }

    @Override
    public boolean acceptsCalibratedInput() {
        return true;
    }

    @Override
    public String[] getSupportedMissions() {
        return SUPPORTED_MISSIONS;
    }

    /**
     * Set external auxiliary file.
     */
    public void setExternalAuxFile(File file) throws OperatorException {
        if (file != null) {
            throw new OperatorException("No external auxiliary file should be selected for ICEYE product");
        }
    }

    /**
     * Set auxiliary file flag.
     */
    @Override
    public void setAuxFileFlag(String file) {
    }

    /**

     */
    public void initialize(final Operator op, final Product srcProduct, final Product tgtProduct,
                           final boolean mustPerformRetroCalibration, final boolean mustUpdateMetadata)
            throws OperatorException {
        try {
            calibrationOp = op;
            sourceProduct = srcProduct;
            targetProduct = tgtProduct;

            absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);
            origMetadataRoot = AbstractMetadata.getOriginalProductMetadata(sourceProduct);

            if (absRoot.getAttribute(AbstractMetadata.abs_calibration_flag).getData().getElemBoolean()) {
                if (outputImageInComplex) {
                    throw new OperatorException("Absolute radiometric calibration has already been applied to the product");
                }
                inputSigma0 = true;
            }

            getSampleType();

            if (!inputSigma0) {
                getCalibrationFactor();
            }

            getTiePointGridData(sourceProduct);

            if (mustUpdateMetadata) {
                updateTargetProductMetadata();
            }

        } catch (Exception e) {
            throw new OperatorException(e);
        }
    }

    /**
     * Get calibration factor.
     */
    private void getCalibrationFactor() {

        calibrationFactor = absRoot.getAttributeDouble(AbstractMetadata.calibration_factor);
        // NO_METADATA (99999) is the placeholder of the abstracted header: taken for the factor, by +50 dB
        if (calibrationFactor == AbstractMetadata.NO_METADATA || !(calibrationFactor > 0)
                || !Double.isFinite(calibrationFactor)) {
            throw new OperatorException("The product has no calibration factor");
        }
    }

    /**
     * Get incidence angle and slant range time tie point grids.
     *
     * @param sourceProduct the source
     */
    private void getTiePointGridData(Product sourceProduct) {
        // a detected product needs the grid only for the local incidence angle normalisation of terrain correction
        // (checked in applyCalibration): Calibration itself works without it
        incidenceAngle = OperatorUtils.getIncidenceAngle(sourceProduct);
        if (incidenceAngle == null && isComplex) {
            throw new OperatorException("Incidence angle tie point grid is not available");
        }
    }

    private double sinEllipsoidIncidence(final double x, final double y) {
        if (incidenceAngle == null) {
            throw new OperatorException("ICEYE: the incidence angle tie point grid is needed to normalise by the"
                    + " local incidence angle, and the product has none");
        }
        return Math.sin(incidenceAngle.getPixelDouble(x, y) * Constants.DTOR);
    }

    /**
     * Update the metadata in the target product.
     */
    private void updateTargetProductMetadata() {
        final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(targetProduct);
        abs.getAttribute(AbstractMetadata.abs_calibration_flag).getData().setElemBoolean(true);
    }

    /**
     * Called by the framework in order to compute a tile for the given target band.
     * <p>The default implementation throws a runtime exception with the message "not implemented".</p>
     *
     * @param targetBand The target band.
     * @param targetTile The current tile associated with the target band to be computed.
     * @param pm         A progress monitor which should be used to determine computation cancelation requests.
     * @throws OperatorException If an error occurs during computation of the target raster.
     */
    public void computeTile(Band targetBand, Tile targetTile, ProgressMonitor pm) throws OperatorException {

        final Rectangle targetTileRectangle = targetTile.getRectangle();
        final int x0 = targetTileRectangle.x;
        final int y0 = targetTileRectangle.y;
        final int w = targetTileRectangle.width;
        final int h = targetTileRectangle.height;
        final int maxY = y0 + h;
        final int maxX = x0 + w;

        Tile sourceRaster1 = null;
        ProductData srcData1 = null;
        ProductData srcData2 = null;
        Band sourceBand1 = null;

        final String[] srcBandNames = targetBandNameToSourceBandName.get(targetBand.getName());
        if (srcBandNames.length == 1) {
            sourceBand1 = sourceProduct.getBand(srcBandNames[0]);
            sourceRaster1 = calibrationOp.getSourceTile(sourceBand1, targetTileRectangle);
            srcData1 = sourceRaster1.getDataBuffer();
        } else {
            sourceBand1 = sourceProduct.getBand(srcBandNames[0]);
            final Band sourceBand2 = sourceProduct.getBand(srcBandNames[1]);
            sourceRaster1 = calibrationOp.getSourceTile(sourceBand1, targetTileRectangle);
            final Tile sourceRaster2 = calibrationOp.getSourceTile(sourceBand2, targetTileRectangle);
            srcData1 = sourceRaster1.getDataBuffer();
            srcData2 = sourceRaster2.getDataBuffer();
        }

        final Unit.UnitType tgtBandUnit = Unit.getUnitType(targetBand);
        final Unit.UnitType srcBandUnit = Unit.getUnitType(sourceBand1);

        // copy band if unit is phase
        if (tgtBandUnit == Unit.UnitType.PHASE || tgtBandUnit == Unit.UnitType.ABS_PHASE) {
            targetTile.setRawSamples(sourceRaster1.getRawSamples());
            return;
        }

        final ProductData tgtData = targetTile.getDataBuffer();
        final TileIndex srcIndex = new TileIndex(sourceRaster1);
        final TileIndex tgtIndex = new TileIndex(targetTile);

        // The raw tile buffer is read directly for speed, so any band scaling has
        // to be applied by hand. The ICEYE Open Data GRD stores quantised DN with
        // a GDAL SCALE item; without this the calibration silently runs on DN and
        // disagrees with every other consumer of the same band.
        final boolean scaled1 = sourceBand1.isScalingApplied();
        final Band scalingBand2 = srcBandNames.length > 1 ? sourceProduct.getBand(srcBandNames[1]) : null;
        final boolean scaled2 = scalingBand2 != null && scalingBand2.isScalingApplied();

        double sigma, dn, i, q, phaseTerm = 0.0;
        final CalibratedQuantity quantity = getTargetQuantity(targetBand);
        final CalibratedQuantity sourceQuantity = inputSigma0 ? getTargetQuantity(sourceBand1) : CalibratedQuantity.SIGMA0;
        int srcIdx, tgtIdx;

        for (int y = y0; y < maxY; ++y) {
            srcIndex.calculateStride(y);
            tgtIndex.calculateStride(y);

            for (int x = x0; x < maxX; ++x) {
                srcIdx = srcIndex.getIndex(x);
                tgtIdx = tgtIndex.getIndex(x);

                dn = srcData1.getElemDoubleAt(srcIdx);
                if (scaled1) {
                    dn = sourceBand1.scale(dn);
                }
                if (srcBandUnit == Unit.UnitType.AMPLITUDE) {
                    dn *= dn;
                } else if (srcBandUnit == Unit.UnitType.INTENSITY) {

                } else if (srcBandUnit == Unit.UnitType.REAL) {
                    i = dn;
                    q = srcData2.getElemDoubleAt(srcIdx);
                    if (scaled2) {
                        q = scalingBand2.scale(q);
                    }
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
                    dn = Math.pow(10, dn / 10.0); // convert dB to linear scale
                } else {
                    throw new OperatorException("ICEYE Calibration: unhandled unit");
                }

                if (inputSigma0) {
                    sigma = calibratedToSigma0(dn, sourceQuantity, x, y);
                } else {
                    //K * DN2, calibrated_dB=10*log10(calibrated), DN2=square(S_I)+square(S_Q)
                    if (isComplex) { // SLC
                        sigma = calibrationFactor * dn * Math.sin(incidenceAngle.getPixelDouble(x, y) * Constants.DTOR);
                    } else { // GRD
                        sigma = calibrationFactor * dn;
                    }

                    if (isComplex && outputImageInComplex) {
                        sigma = Math.sqrt(sigma)*phaseTerm;
                    }
                }

                sigma = sigma0ToTargetQuantity(sigma, quantity, x, y);

                if (outputImageScaleInDb) { // no-data where there is no power: 0 and noise-clipped pixels
                    sigma = linearToDb(sigma, targetBand.getNoDataValue());
                }

                tgtData.setElemDoubleAt(tgtIdx, sigma);
            }
        }
    }

    public double applyCalibration(
            final double v, final double rangeIndex, final double azimuthIndex, final double slantRange,
            final double satelliteHeight, final double sceneToEarthCentre, final double localIncidenceAngle,
            final String bandName, final String bandPolar, final Unit.UnitType bandUnit, int[] subSwathIndex) {
        return applyCalibration(v, rangeIndex, azimuthIndex, slantRange, satelliteHeight, sceneToEarthCentre,
                localIncidenceAngle, bandName, bandPolar, bandUnit, subSwathIndex, bandName);
    }

    @Override
    public double applyCalibration(
            final double v, final double rangeIndex, final double azimuthIndex, final double slantRange,
            final double satelliteHeight, final double sceneToEarthCentre, final double localIncidenceAngle,
            final String bandName, final String bandPolar, final Unit.UnitType bandUnit, int[] subSwathIndex,
            final String sourceBandName) {

        double sigma = 0.0;
        if (bandUnit == Unit.UnitType.AMPLITUDE) {
            sigma = v * v;
        } else if (bandUnit == Unit.UnitType.INTENSITY || bandUnit == Unit.UnitType.REAL || bandUnit == Unit.UnitType.IMAGINARY) {
            sigma = v;
        } else if (bandUnit == Unit.UnitType.INTENSITY_DB) {
            sigma = Math.pow(10, v / 10.0); // convert dB to linear scale
        } else {
            throw new OperatorException("ICEYE Unknown band unit");
        }

        // sigma0 on the ellipsoid exactly as computeTile computes it: K*DN^2 for GRD, K*|DN|^2*sin(theta_e) for SLC
        // (K*|DN|^2 is beta0 there). Review 2i: the ellipsoid branch returned DN^2 / K, and the DEM branch skipped
        // the GRD ellipsoid normalisation.
        if (isComplex && !inputSigma0) {
            return calibrationFactor * sigma * Math.sin(localIncidenceAngle * Constants.DTOR);
        }
        final double sigma0Ellipsoid;
        if (inputSigma0) {
            sigma0Ellipsoid = calibratedToSigma0(sigma, getQuantity(sourceBandName), rangeIndex, azimuthIndex);
        } else if (isComplex) {
            sigma0Ellipsoid = calibrationFactor * sigma * sinEllipsoidIncidence(rangeIndex, azimuthIndex);
        } else {
            sigma0Ellipsoid = calibrationFactor * sigma;
        }

        // always on the projected local incidence angle: terrain correction derives the sigma0 of the other angle
        // selections from this one (CalibrationFactory), so honouring the selection here converted twice
        return sigma0Ellipsoid / sinEllipsoidIncidence(rangeIndex, azimuthIndex) * Math.sin(localIncidenceAngle * Constants.DTOR);
    }

    /**
     * Nothing to undo: the terrain correction operators call this on the product's own (raw or already sigma0) values
     * and then {@link #applyCalibration}, and ICEYE products carry no radiometric correction to remove first. Dividing
     * by the calibration factor here cancelled the calibration.
     */
    public double applyRetroCalibration(int x, int y, double v, String bandPolar, final Unit.UnitType bandUnit, int[] subSwathIndex) {
        return v;
    }

    public void removeFactorsForCurrentTile(Band targetBand, Tile targetTile, String srcBandName) throws OperatorException {

        Band sourceBand = sourceProduct.getBand(targetBand.getName());
        Tile sourceTile = calibrationOp.getSourceTile(sourceBand, targetTile.getRectangle());
        targetTile.setRawSamples(sourceTile.getRawSamples());
    }
}
