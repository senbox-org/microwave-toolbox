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
import java.util.HashMap;

/**
 * Calibration for RISAT-1 products.
 */

public class Risat1Calibrator extends BaseCalibrator implements Calibrator {

    // EOS-04 was listed, but getMission refused it and its GeoTIFF products have no CEOS leader with the calibration
    // constant this calibrator reads: listing it only hid the "not supported" message behind a misleading one
    private static final String[] SUPPORTED_MISSIONS = new String[] {"RISAT1"};

    private final HashMap<String, Double> calibrationFactor = new HashMap<>(2);
    private TiePointGrid incidenceAngle = null;
    private double incidenceAngleAtSceneCentre = 0.0;


    /**
     * Default constructor. The graph processing framework
     * requires that an operator has a default constructor.
     */
    public Risat1Calibrator() {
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
            throw new OperatorException("No external auxiliary file should be selected for RISAT-1 product");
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

            getMission();

            getCalibrationFlag();

            getSampleType();

            getIncidenceAngle();

            getCalibrationFactor();

            getTiePointGridData(sourceProduct);

            if (mustUpdateMetadata) {
                updateTargetProductMetadata();
            }

        } catch (Exception e) {
            throw new OperatorException(e);
        }
    }

    private void getMission() {
        final String mission = absRoot.getAttributeString(AbstractMetadata.MISSION);
        if (!mission.equals("RISAT1"))
            throw new OperatorException(mission + " is not a valid mission for RISAT-1 Calibration");
    }

    private void getIncidenceAngle() {
        final MetadataElement productMetadata = origMetadataRoot.getElement("ProductMetadata");
        incidenceAngleAtSceneCentre = Double.parseDouble(productMetadata.getAttributeString("IncidenceAngle"));
    }

    /**
     * Get calibration factor.
     */
    private void getCalibrationFactor() {

        final MetadataElement[] elements = origMetadataRoot.getElements();
        for (MetadataElement elem : elements) {
            final String elemName = elem.getName();
            if (elemName.endsWith("_Metadata") && elem.containsElement("Leader")) {
                final String pol = elemName.substring(0, elemName.indexOf("_Metadata"));
                final MetadataElement leader = elem.getElement("Leader");
                final MetadataElement radiometric = leader.getElement("Radiometric");
                if (radiometric != null && radiometric.containsAttribute("Calibration_constant")) {
                    putFactor(pol, radiometric.getAttributeDouble("Calibration_constant"));
                }
            }
        }
        // GeoTIFF products have no Leader: the constants are in BAND_META, as Calibration_Constant_<pol>
        final MetadataElement productMetadata = origMetadataRoot.getElement("ProductMetadata");
        if (productMetadata != null) {
            for (MetadataAttribute attribute : productMetadata.getAttributes()) {
                final String name = attribute.getName();
                if (name.toLowerCase().startsWith("calibration_constant_")) {
                    final String pol = name.substring("Calibration_Constant_".length()).toUpperCase();
                    if (!calibrationFactor.containsKey(pol)) {
                        putFactor(pol, Double.parseDouble(productMetadata.getAttributeString(name).trim()));
                    }
                }
            }
        }
        if (calibrationFactor.isEmpty()) { // every tile failed with a NullPointerException
            throw new OperatorException("The product has no calibration constant");
        }
    }

    private void putFactor(final String pol, final double factorDB) {
        if (!Double.isFinite(factorDB) || factorDB == 0.0) { // 0 dB is the default of an absent field
            throw new OperatorException("The calibration constant of " + pol + " is missing: " + factorDB);
        }
        calibrationFactor.put(pol, Math.pow(10.0, factorDB / 10.0));
    }

    private double calibrationFactor(final String pol) {
        final Double factor = calibrationFactor.get(pol);
        if (factor == null) {
            throw new OperatorException("The product has no calibration constant for " + pol);
        }
        return factor;
    }

    /**
     * Get incidence angle and slant range time tie point grids.
     *
     * @param sourceProduct the source
     */
    private void getTiePointGridData(Product sourceProduct) {
        incidenceAngle = OperatorUtils.getIncidenceAngle(sourceProduct);
        if (incidenceAngle == null) {
            throw new OperatorException("Incidence angle tie point grid is not available");
        }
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

        final String pol = srcBandNames[0].substring(srcBandNames[0].lastIndexOf("_") + 1);
        final double Ks = calibrationFactor(pol);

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

        double sigma, dn, i, q, phaseTerm = 0.0;
        final CalibratedQuantity quantity = getTargetQuantity(targetBand);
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
                    throw new OperatorException("RISAT-1 Calibration: unhandled unit");
                }

                final double theta = incidenceAngle.getPixelDouble(x, y)*Constants.DTOR;
                sigma = dn*Math.sin(theta) / (Ks*Math.sin(incidenceAngleAtSceneCentre*Constants.DTOR));

                if (isComplex && outputImageInComplex) {
                    sigma = Math.sqrt(sigma)*phaseTerm;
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

        final String pol = bandName.substring(bandName.lastIndexOf("_") + 1);
        final double Ks = calibrationFactor(pol);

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

        // computeTile's sigma0, with the local angle in place of the ellipsoid's
        return sigma * Math.sin(localIncidenceAngle * Constants.DTOR) /
                (Ks * Math.sin(incidenceAngleAtSceneCentre * Constants.DTOR));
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
