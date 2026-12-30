/*
 * Copyright (C) 2014 by Array Systems Computing Inc. http://www.array.ca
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
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.gpf.InputProductValidator;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.esa.snap.engine_utilities.gpf.TileIndex;
import org.esa.snap.engine_utilities.util.Maths;

import java.awt.*;
import java.io.File;
import java.text.DateFormat;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Calibration for TerraSAR-X data products.
 */

public class TerraSARXCalibrator extends BaseCalibrator implements Calibrator {

    private static final String[] SUPPORTED_MISSIONS = new String[] {"TSX","TDX"};

    private String productType = null;
    private String acquisitionMode = null;
    private boolean useIncidenceAngleFromGIM = false;
    private double firstLineUTC = 0.0; // in days
    private double lineTimeInterval = 0.0; // in days
    private int sourceImageWidth = 0;
    private TiePointGrid incidenceAngle = null;
    private TiePointGrid slantRangeTime = null;
    private final HashMap<String, Double> calibrationFactor = new HashMap<>(2);
    private final HashMap<String, NoiseRecord[]> noiseRecord = new HashMap<>(2);
    private final HashMap<String, int[]> rangeLineIndex = new HashMap<>(2); // y indices of noise records
    private final HashMap<String, double[][]> rangeLineNoise = new HashMap<>(2);
    private Product sourceGIMProduct = null;
    private boolean noiseCorrectedFlag = false;
    private boolean inputSigma0 = false;
    private boolean subtractNoise = false;

    public final DateFormat dateFormat = ProductData.UTC.createDateFormat("yyyy-MM-dd HH:mm:ss");

    /**
     * Default constructor. The graph processing framework
     * requires that an operator has a default constructor.
     */
    public TerraSARXCalibrator() {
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
            throw new OperatorException("TerraSARXCalibrator: No external auxiliary file should be selected for TerraSAR-X product");
        }
    }

    /**
     * Set auxiliary file flag.
     */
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

            sourceImageWidth = sourceProduct.getSceneRasterWidth();

            getMission();

            getAcquisitionMode();

            getProductType();

            if (absRoot.getAttribute(AbstractMetadata.abs_calibration_flag).getData().getElemBoolean()) {
                if (outputImageInComplex) {
                    throw new OperatorException("Absolute radiometric calibration has already been applied to the product");
                }
                inputSigma0 = true;
            }

            getSampleType();

            getMetadata();

            getCalibrationFactor();

            getTiePointGridData();

            if (useIncidenceAngleFromGIM) {
                getGIMProduct();
            }

            // the noise flag, and the ScanSAR refusal, only where the noise is used: calibrated input is not
            // denoised again, and a map-projected product skips the noise
            if (inputSigma0) {
                noiseCorrectedFlag = true;
            } else {
                getNoiseCorrectedFlag();
            }

            if (!noiseCorrectedFlag && InputProductValidator.isMapProjected(sourceProduct)) {
                // the noise records are given per azimuth time and slant range: a geocoded raster has neither
                SystemUtils.LOG.warning(sourceProduct.getName() + ": the product is map projected; the noise "
                        + "is not subtracted");
                subtractNoise = false;
            } else {
                subtractNoise = !noiseCorrectedFlag;
            }
            if (subtractNoise) {
                getNoiseRecords();
                computeNoiseForRangeLines();
            }

            if (mustUpdateMetadata) {
                updateTargetProductMetadata();
            }

        } catch (Exception e) {
            throw new OperatorException("TerraSARXCalibrator: " + e);
        }
    }

    /**
     * Get mission.
     */
    private void getMission() {
        final String mission = absRoot.getAttributeString(AbstractMetadata.MISSION);
        if (!(mission.contains("TSX") || mission.contains("TDX")))
            throw new OperatorException("TerraSARXCalibrator: " + mission +
                    " is not a valid mission for TerraSAR-X Calibration");
    }

    /**
     * Get acquisition mode.
     */
    private void getAcquisitionMode() {
        acquisitionMode = absRoot.getAttributeString(AbstractMetadata.ACQUISITION_MODE);
        //if(acquisitionMode.contains("ScanSAR"))
        //    throw new OperatorException("ScanSAR calibration is currently not supported.");
    }

    /**
     * Get product type.
     */
    private void getProductType() {
        productType = absRoot.getAttributeString(AbstractMetadata.PRODUCT_TYPE);
        if (productType.contains("EEC")) {
            useIncidenceAngleFromGIM = true;
        }
    }

    /**
     * Get calibration factors for all polarizations.
     */
    private void getCalibrationFactor() {
        final MetadataElement level1Product = origMetadataRoot.getElement("level1Product");
        final MetadataElement calibrationElem = level1Product == null ? null : level1Product.getElement("calibration");
        if (calibrationElem == null) {
            throw new OperatorException("The product has no level1Product/calibration metadata");
        }
        final MetadataElement[] subElems = calibrationElem.getElements();
        for (MetadataElement ele : subElems) {
            if (ele.getName().contains("calibrationConstant")) {
                final String pol = ele.getAttributeString("polLayer").toUpperCase();
                final double factor = Double.parseDouble(ele.getAttributeString("calFactor"));
                calibrationFactor.put(pol, factor);
            }
        }
    }

    private void getMetadata() {
        firstLineUTC = absRoot.getAttributeUTC(AbstractMetadata.first_line_time).getMJD(); // in days
        lineTimeInterval = absRoot.getAttributeDouble(AbstractMetadata.line_time_interval) / Constants.secondsInDay; // s to day
        if (lineTimeInterval == 0.0) {
            throw new OperatorException("Invalid input for Line Time Interval: " + lineTimeInterval);
        }
    }

    private void getNoiseCorrectedFlag() {

        final MetadataElement level1Product = origMetadataRoot.getElement("level1Product");
        final MetadataElement processingElem = level1Product == null ? null : level1Product.getElement("processing");
        final MetadataElement processingFlagsElem = processingElem == null ? null : processingElem.getElement("processingFlags");
        if (processingFlagsElem == null) {
            throw new OperatorException("Cannot find \"processingFlags\" element in level1Product metadata");
        }
        noiseCorrectedFlag = processingFlagsElem.getAttributeString("noiseCorrectedFlag").contains("true");

        if (acquisitionMode.contains("ScanSAR") && !noiseCorrectedFlag
                && !InputProductValidator.isMapProjected(sourceProduct)) {
            throw new OperatorException("Noise correction for ScanSAR is currently not supported.");
        }
    }

    /**
     * Get image noise records.
     */
    private void getNoiseRecords() {

        final MetadataElement level1Product = origMetadataRoot.getElement("level1Product");
        final MetadataElement[] subElems = level1Product.getElements();
        for (MetadataElement ele : subElems) {
            if (!ele.getName().contains("noise")) {
                continue;
            }

            final String pol = ele.getAttributeString("polLayer").toUpperCase();
            final int numOfNoiseRecords = Integer.parseInt(ele.getAttributeString("numberOfNoiseRecords"));
            final MetadataElement[] imageNoiseElem = ele.getElements();
            if (numOfNoiseRecords != imageNoiseElem.length) {
                throw new OperatorException(
                        "TerraSARXCalibrator: The number of noise records does not match the record number.");
            }

            NoiseRecord[] record = new NoiseRecord[numOfNoiseRecords];
            for (int i = 0; i < numOfNoiseRecords; ++i) {
                record[i] = new NoiseRecord();
                record[i].timeUTC = ReaderUtils.getTime(imageNoiseElem[i], "timeUTC", dateFormat).getMJD();
                record[i].noiseEstimateConfidence = Double.parseDouble(imageNoiseElem[i].getAttributeString("noiseEstimateConfidence"));

                final MetadataElement noiseEstimate = imageNoiseElem[i].getElement("noiseEstimate");
                record[i].validityRangeMin = Double.parseDouble(noiseEstimate.getAttributeString("validityRangeMin"));
                record[i].validityRangeMax = Double.parseDouble(noiseEstimate.getAttributeString("validityRangeMax"));
                record[i].referencePoint = Double.parseDouble(noiseEstimate.getAttributeString("referencePoint"));
                record[i].polynomialDegree = Integer.parseInt(noiseEstimate.getAttributeString("polynomialDegree"));

                final MetadataElement[] coefficientElem = noiseEstimate.getElements();
                if (record[i].polynomialDegree + 1 != coefficientElem.length) {
                    throw new OperatorException(
                            "TerraSARXCalibrator: The number of coefficients does not match the polynomial degree.");
                }

                record[i].coefficient = new double[record[i].polynomialDegree + 1];
                for (int j = 0; j < coefficientElem.length; ++j) {
                    record[i].coefficient[j] = Double.parseDouble(coefficientElem[j].getAttributeString("coefficient"));
                }
            }

            noiseRecord.put(pol, record);
        }
    }

    /**
     * Compute noise for the whole range lines corresponding to the noise records for all polarizations.
     */
    private void computeNoiseForRangeLines() {

        Set<Map.Entry<String, NoiseRecord[]>> set = noiseRecord.entrySet();
        for (Map.Entry<String, NoiseRecord[]> elem : set) {
            final String pol = elem.getKey();
            final NoiseRecord[] record = elem.getValue();
            final int numOfNoiseRecords = record.length;
            double[][] noise = new double[numOfNoiseRecords][sourceImageWidth];
            int[] index = new int[numOfNoiseRecords];

            for (int i = 0; i < numOfNoiseRecords; ++i) {
                index[i] = (int) ((record[i].timeUTC - firstLineUTC) / lineTimeInterval + 0.5);
                for (int j = 0; j < sourceImageWidth; ++j) {
                    final double slantRgTime = slantRangeTime.getPixelDouble(j, index[i]) / 1.0e9; // ns to s
                    if (slantRgTime >= record[i].validityRangeMin && slantRgTime <= record[i].validityRangeMax) {
                        noise[i][j] = Maths.computePolynomialValue(
                                slantRgTime - record[i].referencePoint, record[i].coefficient);
                    } else {
                        noise[i][j] = 0.0;
                    }
                }
            }
            rangeLineIndex.put(pol, index);
            rangeLineNoise.put(pol, noise);
        }
    }

    /**
     * Get incidence angle and slant range time tie point grids.
     */
    private void getTiePointGridData() {
        incidenceAngle = OperatorUtils.getIncidenceAngle(sourceProduct);
        slantRangeTime = OperatorUtils.getSlantRangeTime(sourceProduct);
    }

    /**
     * Get GIM product.
     */
    private void getGIMProduct() {
        try {
            if(sourceProduct.getFileLocation() == null) {
                useIncidenceAngleFromGIM = false;
                return;
            }

            File sourceGIMFile =
                    new File(sourceProduct.getFileLocation().getParentFile(), "AUXRASTER" + File.separator + "GIM.tif");

            if (sourceGIMFile.exists()) {
                sourceGIMProduct = ProductIO.readProduct(sourceGIMFile);
            } else { // the ellipsoid angle was used without a word
                SystemUtils.LOG.warning(sourceProduct.getName() + ": no " + sourceGIMFile
                        + "; Beta0 and Gamma0 use the ellipsoid incidence angle");
            }
            // of the full product: a subset, or another size, read it at the wrong pixels
            final boolean subset = absRoot.getAttributeInt(AbstractMetadata.subset_offset_x, 0) != 0
                    || absRoot.getAttributeInt(AbstractMetadata.subset_offset_y, 0) != 0;
            if (sourceGIMProduct == null || sourceGIMProduct.getBand("band_1") == null || subset
                    || sourceGIMProduct.getSceneRasterWidth() != sourceProduct.getSceneRasterWidth()
                    || sourceGIMProduct.getSceneRasterHeight() != sourceProduct.getSceneRasterHeight()) {
                if (sourceGIMProduct != null) {
                    SystemUtils.LOG.warning(sourceProduct.getName() + ": the GIM is not of the product's raster; "
                            + "the incidence angle grid is used");
                    sourceGIMProduct.dispose();
                    sourceGIMProduct = null;
                }
                useIncidenceAngleFromGIM = false;
            }

        } catch (Exception e) {
            throw new OperatorException("TerraSARXCalibrator: " + e);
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

        Tile srcGIMTile = null;
        ProductData srcGIMData = null;
        if (useIncidenceAngleFromGIM) {
            srcGIMTile = calibrationOp.getSourceTile(sourceGIMProduct.getBand("band_1"), targetTileRectangle);
            srcGIMData = srcGIMTile.getDataBuffer();
        }

        final Unit.UnitType tgtBandUnit = Unit.getUnitType(targetBand);
        final Unit.UnitType srcBandUnit = Unit.getUnitType(sourceBand1);

        // copy band if unit is phase
        if (tgtBandUnit == Unit.UnitType.PHASE || tgtBandUnit == Unit.UnitType.ABS_PHASE) {
            targetTile.setRawSamples(sourceRaster1.getRawSamples());
            return;
        }

        final String pol = OperatorUtils.getBandPolarization(srcBandNames[0], absRoot).toUpperCase();
        final double Ks = calibrationFactor(pol);

        double[][] tileNoise = null;
        if (subtractNoise) {
            tileNoise = new double[h][w];
            computeTileNoise(pol, x0, y0, w, h, tileNoise);
        }

        final ProductData trgData = targetTile.getDataBuffer();
        final TileIndex srcIndex = new TileIndex(sourceRaster1);
        final TileIndex tgtIndex = new TileIndex(targetTile);

        final int maxY = y0 + h;
        final int maxX = x0 + w;

        double sigma, dn, i, q, phaseTerm = 0.0;
        final CalibratedQuantity quantity = getTargetQuantity(targetBand);
        // a calibrated band holds the quantity its name says: Beta0 or Gamma0 taken for sigma0 was high by 1/sin
        final CalibratedQuantity sourceQuantity = inputSigma0 ? getQuantity(srcBandNames[0]) : CalibratedQuantity.SIGMA0;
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
                    throw new OperatorException("TerraSAR-X Calibration: unhandled unit");
                }

                double gimAngle = Double.NaN; // with the GIM, beta0 and gamma0 are on its angle, as sigma0 is
                if (inputSigma0) {
                    sigma = calibratedToSigma0(dn, sourceQuantity, x + 0.5, y + 0.5);
                } else {
                    double inciAng;
                    if (useIncidenceAngleFromGIM) {
                        final int gim = srcGIMData.getElemIntAt(srcGIMTile.getDataBufferIndex(x, y));
                        inciAng = (gim - (gim % 10)) / 100.0 * Constants.DTOR;
                        gimAngle = inciAng * Constants.RTOD;
                    } else {
                        inciAng = incidenceAngle.getPixelDouble(x, y) * Constants.DTOR;
                    }

                    if (!subtractNoise) {
                        sigma = Ks * dn * Math.sin(inciAng);
                    } else {
                        // |dn - noise| turned a no-data 0 into the noise power, and folded noise-dominated
                        // pixels up: both are 0 now
                        final double signal = dn - tileNoise[y - y0][x - x0];
                        sigma = Double.isNaN(dn) ? Double.NaN // NaN stays NaN, not 0
                                : dn > 0 && signal > 0 ? Ks * signal * Math.sin(inciAng) : 0.0;
                    }

                    if (isComplex && outputImageInComplex) {
                        sigma = Math.sqrt(sigma)*phaseTerm;
                    }
                }

                sigma = Double.isNaN(gimAngle) ? sigma0ToTargetQuantity(sigma, quantity, x, y)
                        : sigma0To(quantity, sigma, gimAngle);

                if (outputImageScaleInDb) { // no-data where there is no power: 0 and noise-clipped pixels
                    sigma = linearToDb(sigma, targetBand.getNoDataValue());
                }

                trgData.setElemDoubleAt(tgtIdx, sigma);
            }
        }
    }

    /**
     * Compute noise for each pixel in the tile.
     *
     * @param pol       Polarization string.
     * @param x0        X coordinate for pixel at the upper left corner of the tile.
     * @param y0        Y coordinate for pixel at the upper left corner of the tile.
     * @param w         Tile width.
     * @param h         Tile height.
     * @param tileNoise Array holding noise for the tile.
     */
    private void computeTileNoise(final String pol, final int x0, final int y0, final int w,
                                  final int h, double[][] tileNoise) {

        final int[] indexArray = rangeLineIndex.get(pol);
        final double[][] noise = rangeLineNoise.get(pol);

        int i1 = 0, i2 = 0;
        int y1 = 0, y2 = 0;
        for (int y = y0; y < y0 + h; ++y) {

            for (int i = 0; i < indexArray.length; ++i) {
                if (indexArray[i] <= y) {
                    i1 = i;
                    y1 = indexArray[i];
                } else {
                    i2 = i;
                    y2 = indexArray[i];
                    break;
                }
            }

            if (y1 == indexArray[indexArray.length - 1]) {
                y2 = y1;
                i2 = i1;
            } else if (y1 > y2) {
                throw new OperatorException("TerraSARXCalibrator: No noise is defined for pixel with y = " + y);
            }

            for (int x = x0; x < x0 + w; ++x) {
                final double n1 = noise[i1][x];
                final double n2 = noise[i2][x];
                double mu = 0.0;
                if (y1 != y2) {
                    mu = (double) (y - y1) / (double) (y2 - y1);
                }
                tileNoise[y - y0][x - x0] = Maths.interpolationLinear(n1, n2, mu);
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
            throw new OperatorException("TerraSARXCalibrator: Unknown band unit");
        }

        final String pol = bandPolar == null ? null : bandPolar.toUpperCase(); // calibrationFactor says which
        if (subtractNoise) { // as computeTile: terrain correction kept the noise
            sigma = Math.max(sigma - noiseAt(pol, rangeIndex, azimuthIndex), 0.0);
        }
        sigma *= calibrationFactor(pol) * Math.sin(localIncidenceAngle * Constants.DTOR);
        return sigma;
    }

    private double calibrationFactor(final String pol) {
        final Double ks = pol == null ? null : calibrationFactor.get(pol);
        if (ks == null) {
            throw new OperatorException("The product has no calibration constant for polarisation " + pol);
        }
        return ks;
    }

    /** The noise at a pixel of the source raster, interpolated as for a tile. */
    private double noiseAt(final String pol, final double x, final double y) {
        if (!rangeLineIndex.containsKey(pol)) {
            throw new OperatorException("The product has no noise records for polarisation " + pol);
        }
        final int xi = Math.max(0, Math.min(sourceImageWidth - 1, (int) x));
        final int yi = Math.max(0, (int) y);
        final double[][] noise = new double[1][1];
        computeTileNoise(pol, xi, yi, 1, 1, noise);
        return noise[0][0];
    }

    @Override
    public void dispose() {
        if (sourceGIMProduct != null) {
            sourceGIMProduct.dispose();
            sourceGIMProduct = null;
        }
    }

    public double applyRetroCalibration(
            int x, int y, double v, String bandPolar, final Unit.UnitType bandUnit, int[] subSwathIndex) {
        return v;
    }

    public void removeFactorsForCurrentTile(Band targetBand, Tile targetTile, String srcBandName)
            throws OperatorException {

        Band sourceBand = sourceProduct.getBand(targetBand.getName());
        Tile sourceTile = calibrationOp.getSourceTile(sourceBand, targetTile.getRectangle());
        targetTile.setRawSamples(sourceTile.getRawSamples());
    }

    private final static class NoiseRecord {
        public double timeUTC;
        public double noiseEstimateConfidence;
        public double validityRangeMin;
        public double validityRangeMax;
        public double referencePoint;
        public int polynomialDegree;
        public double[] coefficient;
    }
}
