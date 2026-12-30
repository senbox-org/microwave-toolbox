/*
 * Copyright (C) 2023 by SkyWatch Space Applications http://www.skywatch.com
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
 * Calibration for Capella data products.
 */

public class CapellaCalibrator extends BaseCalibrator implements Calibrator {

    private static final String[] SUPPORTED_MISSIONS = new String[] {"Capella"};

    // radiometric quantity of the source pixels, from the product's "radiometry" annotation
    private CalibratedQuantity inputQuantity = CalibratedQuantity.SIGMA0;
    private double centerIncidenceAngle = 0.0;
    private TiePointGrid incidenceAngle = null;


    /**
     * Default constructor. The graph processing framework
     * requires that an operator has a default constructor.
     */
    public CapellaCalibrator() {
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
            throw new OperatorException("No external auxiliary file should be selected for Capella product");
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

            final String mission = absRoot.getAttributeString(AbstractMetadata.MISSION);
            if (!mission.equals("Capella"))
                throw new OperatorException(mission + " is not a valid mission for Capella Calibration");

            if (absRoot.getAttribute(AbstractMetadata.abs_calibration_flag).getData().getElemBoolean()) { // GEO
                if (outputImageInComplex) {
                    throw new OperatorException("Absolute radiometric calibration has already been applied to the product");
                }
            }

            getSampleType();

            inputQuantity = getInputQuantity(sourceProduct, isComplex);

            getTiePointGridData(sourceProduct);

            centerIncidenceAngle = 0.5 * (absRoot.getAttributeDouble(AbstractMetadata.incidence_near) +
                    absRoot.getAttributeDouble(AbstractMetadata.incidence_far));

            if (mustUpdateMetadata) {
                updateTargetProductMetadata();
            }

        } catch (Exception e) {
            throw new OperatorException(e);
        }
    }

    /**
     * Radiometric quantity of a Capella product's pixels. Capella annotates it per product as
     * {@code collect.image.radiometry}: SLCs are {@code beta_nought}, GEO/GEC are {@code sigma_nought}.
     * Without the annotation, the same split is assumed from the sample type.
     */
    static CalibratedQuantity getInputQuantity(final Product product, final boolean complex) {
        final MetadataElement origRoot = AbstractMetadata.getOriginalProductMetadata(product);
        MetadataElement elem = origRoot == null ? null : origRoot.getElement("ProductMetadata");
        elem = elem == null ? null : elem.getElement("collect");
        elem = elem == null ? null : elem.getElement("image");
        final String radiometry = elem == null ? null : elem.getAttributeString("radiometry", null);
        if (radiometry == null) {
            return complex ? CalibratedQuantity.BETA0 : CalibratedQuantity.SIGMA0;
        }
        final String r = radiometry.toLowerCase();
        if (r.contains("beta")) {
            return CalibratedQuantity.BETA0;
        }
        if (r.contains("gamma")) {
            return CalibratedQuantity.GAMMA0;
        }
        if (r.contains("sigma")) {
            return CalibratedQuantity.SIGMA0;
        }
        throw new OperatorException("Capella Calibration: unsupported radiometry " + radiometry);
    }

    /**
     * Converts a linear input sample of quantity {@code inputQuantity} to sigma0 at incidence angle theta.
     */
    private static double toSigma0(final CalibratedQuantity quantity, final double value, final double incidenceAngleDeg) {
        switch (quantity) {
            case BETA0:
                return value * Math.sin(incidenceAngleDeg * Constants.DTOR);
            case GAMMA0:
                return value * Math.cos(incidenceAngleDeg * Constants.DTOR);
            default:
                return value;
        }
    }

    /**
     * The quantity of a source band: the one its name says when the product was calibrated in SNAP (a Gamma0 band
     * taken for the product's sigma_nought was low by cos), else the product's radiometry.
     */
    private CalibratedQuantity inputQuantityOf(final String bandName) {
        final CalibratedQuantity q = quantityOf(bandName);
        return q == CalibratedQuantity.BETA0 || q == CalibratedQuantity.GAMMA0 || q == CalibratedQuantity.SIGMA0
                ? q : inputQuantity;
    }

    /**
     * Get incidence angle and slant range time tie point grids.
     *
     * @param sourceProduct the source
     */
    private void getTiePointGridData(Product sourceProduct) {
        incidenceAngle = OperatorUtils.getIncidenceAngle(sourceProduct);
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
    public void computeTile(Band targetBand, Tile targetTile,
                            ProgressMonitor pm) throws OperatorException {

        final Rectangle targetTileRectangle = targetTile.getRectangle();
        final int x0 = targetTileRectangle.x;
        final int y0 = targetTileRectangle.y;
        final int w = targetTileRectangle.width;
        final int h = targetTileRectangle.height;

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

        final ProductData trgData = targetTile.getDataBuffer();
        final TileIndex srcIndex = new TileIndex(sourceRaster1);
        final TileIndex tgtIndex = new TileIndex(targetTile);

        final int maxY = y0 + h;
        final int maxX = x0 + w;

        double sigma, dn, i, q, phaseTerm = 0.0;
        final CalibratedQuantity quantity = getTargetQuantity(targetBand);
        final CalibratedQuantity sourceQuantity = inputQuantityOf(srcBandNames[0]);
        int srcIdx, tgtIdx;

        for (int y = y0; y < maxY; ++y) {
            srcIndex.calculateStride(y);
            tgtIndex.calculateStride(y);

            for (int x = x0; x < maxX; ++x) {
                srcIdx = srcIndex.getIndex(x);
                tgtIdx = tgtIndex.getIndex(x);

                dn = srcData1.getElemDoubleAt(srcIdx);
                if (srcBandUnit == Unit.UnitType.AMPLITUDE) {
                    dn *= dn;
                } else if (srcBandUnit == Unit.UnitType.INTENSITY) {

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
                    dn = Math.pow(10, dn / 10.0); // convert dB to linear scale
                } else {
                    throw new OperatorException("Capella Calibration: unhandled unit");
                }

                // same per-pixel angle as sigma0ToTargetQuantity, so a Beta0 target of a beta0 SLC is the input
                sigma = toSigma0(sourceQuantity, dn, incidenceAngle != null ? incidenceAngle.getPixelDouble(x, y) : centerIncidenceAngle);

                if (isComplex && outputImageInComplex) {
                    sigma = Math.sqrt(sigma) * phaseTerm;
                }

                sigma = sigma0ToTargetQuantity(sigma, quantity, x, y);

                if (outputImageScaleInDb) { // no-data where there is no power: 0 and noise-clipped pixels
                    sigma = linearToDb(sigma, targetBand.getNoDataValue());
                }

                trgData.setElemDoubleAt(tgtIdx, sigma);
            }
        }
    }

    public double applyCalibration(
            final double v, final double rangeIndex, final double azimuthIndex, final double slantRange,
            final double satelliteHeight, final double sceneToEarthCentre, final double localIncidenceAngle,
            final String bandName, final String bandPolar, final Unit.UnitType bandUnit, int[] subSwathIndex) {

        double sigma = 0.0;
        if (bandUnit == Unit.UnitType.AMPLITUDE) {
            sigma = v * v;
        } else if (bandUnit == Unit.UnitType.INTENSITY || bandUnit == Unit.UnitType.REAL || bandUnit == Unit.UnitType.IMAGINARY) {
            sigma = v;
        } else if (bandUnit == Unit.UnitType.INTENSITY_DB) {
            sigma = Math.pow(10, v / 10.0); // convert dB to linear scale
        } else {
            throw new OperatorException("Unknown band unit");
        }

        // the angle computeTile takes
        final double ellipsoidAngle = incidenceAngle != null ?
                incidenceAngle.getPixelDouble(rangeIndex, azimuthIndex) : centerIncidenceAngle;
        return toProjectedLocalAngle(toSigma0(inputQuantity, sigma, ellipsoidAngle), ellipsoidAngle, localIncidenceAngle);
    }

    public double applyRetroCalibration(int x, int y, double v, String bandPolar, final Unit.UnitType bandUnit, int[] subSwathIndex) {
        return v; // applyCalibration does it all: divided here, an amplitude was squared afterwards
    }

    public void removeFactorsForCurrentTile(Band targetBand, Tile targetTile, String srcBandName) throws OperatorException {

        Band sourceBand = sourceProduct.getBand(targetBand.getName());
        Tile sourceTile = calibrationOp.getSourceTile(sourceBand, targetTile.getRectangle());
        targetTile.setRawSamples(sourceTile.getRawSamples());
    }
}
