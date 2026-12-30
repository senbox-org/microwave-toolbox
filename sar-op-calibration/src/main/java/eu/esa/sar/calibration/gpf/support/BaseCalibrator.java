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
package eu.esa.sar.calibration.gpf.support;

import eu.esa.sar.commons.Sentinel1Utils;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * Calibration base class.
 */

public class BaseCalibrator {

    protected Operator calibrationOp;
    protected Product sourceProduct;
    protected Product targetProduct;

    protected final List<String> selectedPolList = new ArrayList<>(4);
    protected boolean outputSigmaBand = false;
    protected boolean outputGammaBand = false;
    protected boolean outputBetaBand = false;
    protected boolean outputDNBand = false;

    protected boolean outputImageInComplex = false;
    protected boolean outputImageScaleInDb = false;
    protected boolean isComplex = false;
    protected String incidenceAngleSelection = null;

    protected MetadataElement absRoot = null;
    protected MetadataElement origMetadataRoot = null;

    protected static final double underFlowFloat = 1.0e-30;

    /**
     * The dB of a linear power, or the no-data value where there is no power: 0, negative after noise subtraction,
     * NaN. Writing -1e-30 dB there, as the calibrators did, made those pixels 0 dB, a power of 1, and valid.
     */
    public static double linearToDb(final double linear, final double noDataValue) {
        return linear > underFlowFloat ? 10.0 * Math.log10(linear) : noDataValue;
    }
    protected static final String PRODUCT_SUFFIX = "_Cal";

    protected final HashMap<String, String[]> targetBandNameToSourceBandName = new HashMap<>(2);

    /**
     * Default constructor. The graph processing framework
     * requires that an operator has a default constructor.
     */
    public BaseCalibrator() {
    }

    public void setUserSelections(final Product sourceProduct,
                                  final String[] selectedPolarisations,
                                  final boolean outputSigmaBand,
                                  final boolean outputGammaBand,
                                  final boolean outputBetaBand,
                                  final boolean outputDNBand) {

        this.absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);
        this.outputSigmaBand = outputSigmaBand;
        this.outputGammaBand = outputGammaBand;
        this.outputBetaBand = outputBetaBand;
        this.outputDNBand = outputDNBand;

        String[] selectedPols = selectedPolarisations;
        if (selectedPols == null || selectedPols.length == 0) {
            selectedPols = Sentinel1Utils.getProductPolarizations(this.absRoot);
        }

        for (String pol : selectedPols) {
            selectedPolList.add(pol.toUpperCase());
        }

        if (!outputSigmaBand && !outputGammaBand && !outputBetaBand && !outputDNBand) {
            this.outputSigmaBand = true;
        }
    }

    /**
     * Set flag indicating if target image is output in complex.
     */
    public void setOutputImageInComplex(boolean flag) {
        outputImageInComplex = flag;
    }

    /**
     * Set flag indicating if target image is output in dB scale.
     */
    public void setOutputImageIndB(boolean flag) {
        outputImageScaleInDb = flag;
    }

    public void setIncidenceAngleForSigma0(String incidenceAngleForSigma0) {
        incidenceAngleSelection = incidenceAngleForSigma0;
    }

    /**
     * Get calibration flag from abstract metadata.
     */
    public void getCalibrationFlag() {
        if (absRoot.getAttribute(AbstractMetadata.abs_calibration_flag).getData().getElemBoolean()) {
            throw new OperatorException("Absolute radiometric calibration has already been applied to the product");
        }
    }

    /**
     * Get sample type from abstract metadata.
     */
    public void getSampleType() {
        final String sampleType = absRoot.getAttributeString(AbstractMetadata.SAMPLE_TYPE);
        if (sampleType.equals("COMPLEX")) {
            isComplex = true;
        }
    }

    /**
     * Create target product.
     */
    public Product createTargetProduct(final Product sourceProduct, final String[] sourceBandNames) {

        targetProduct = new Product(sourceProduct.getName() + PRODUCT_SUFFIX,
                sourceProduct.getProductType(),
                sourceProduct.getSceneRasterWidth(),
                sourceProduct.getSceneRasterHeight());

        ProductUtils.copyProductNodes(sourceProduct, targetProduct);

        addSelectedBands(sourceProduct, sourceBandNames);

        return targetProduct;
    }

    /**
     * Add the user selected bands to the target product.
     */
    protected void addSelectedBands(final Product sourceProduct, final String[] sourceBandNames) {

        if (outputImageInComplex) {
            outputInComplex(sourceProduct, sourceBandNames);
        } else {
            outputInIntensity(sourceProduct, sourceBandNames);
        }
    }

    protected Band[] getSourceBands(
            final Product sourceProduct, String[] sourceBandNames, final boolean includeVirtualBands) {
        return OperatorUtils.getSourceBands(sourceProduct, sourceBandNames, includeVirtualBands);
    }

    protected void outputInComplex(final Product sourceProduct, final String[] sourceBandNames) {

        final Band[] sourceBands = getSourceBands(sourceProduct, sourceBandNames, false);

        for (int i = 0; i < sourceBands.length; i += 2) {

            final Band srcBandI = sourceBands[i];
            final String unit = srcBandI.getUnit();
            String nextUnit;
            if (unit == null) {
                throw new OperatorException("band " + srcBandI.getName() + " requires a unit");
            } else if (unit.contains(Unit.DB)) {
                throw new OperatorException("Calibration of bands in dB is not supported");
            } else if (unit.contains(Unit.IMAGINARY)) {
                throw new OperatorException("I and Q bands should be selected in pairs");
            } else if (unit.contains(Unit.REAL)) {
                if (i + 1 >= sourceBands.length) {
                    throw new OperatorException("I and Q bands should be selected in pairs");
                }
                nextUnit = sourceBands[i + 1].getUnit();
                if (nextUnit == null || !nextUnit.contains(Unit.IMAGINARY)) {
                    throw new OperatorException("I and Q bands should be selected in pairs");
                }
            } else {
                throw new OperatorException("Please select I and Q bands in pairs only");
            }

            if (shouldSkipForPolarisation(srcBandI.getName())) {
                continue;
            }

            final Band srcBandQ = sourceBands[i + 1];
            final String[] srcBandNames = {srcBandI.getName(), srcBandQ.getName()};
            targetBandNameToSourceBandName.put(srcBandNames[0], srcBandNames);
            final Band targetBandI = new Band(
                    srcBandNames[0], ProductData.TYPE_FLOAT32, srcBandI.getRasterWidth(), srcBandI.getRasterHeight());
            targetProduct.addBand(targetBandI);
            targetBandI.setUnit(unit);
            targetBandI.setNoDataValueUsed(true);
            targetBandI.setNoDataValue(srcBandI.getNoDataValue());

            if(srcBandI.hasGeoCoding()) {
                // copy band geocoding after target band added to target product
                ProductUtils.copyGeoCoding(srcBandI, targetBandI);
            }

            targetBandNameToSourceBandName.put(srcBandNames[1], srcBandNames);
            final Band targetBandQ = new Band(
                    srcBandNames[1], ProductData.TYPE_FLOAT32, srcBandQ.getRasterWidth(), srcBandQ.getRasterHeight());
            targetProduct.addBand(targetBandQ);
            targetBandQ.setUnit(nextUnit);
            targetBandQ.setNoDataValueUsed(true);
            targetBandQ.setNoDataValue(srcBandQ.getNoDataValue());

            if(srcBandQ.hasGeoCoding()) {
                // copy band geocoding after target band added to target product
                ProductUtils.copyGeoCoding(srcBandQ, targetBandQ);
            }

            final String suffix = '_' + OperatorUtils.getSuffixFromBandName(srcBandI.getName());
            ReaderUtils.createVirtualIntensityBand(targetProduct, targetBandI, targetBandQ, suffix);
        }
    }

    protected void outputInIntensity(final Product sourceProduct, final String[] sourceBandNames) {

        final Band[] sourceBands = getSourceBands(sourceProduct, sourceBandNames, false);

        for (int i = 0; i < sourceBands.length; i++) {

            final Band srcBand = sourceBands[i];
            final String unit = srcBand.getUnit();
            if (unit == null) {
                throw new OperatorException("band " + srcBand.getName() + " requires a unit");
            }

            if (!unit.contains(Unit.REAL) && !unit.contains(Unit.AMPLITUDE) && !unit.contains(Unit.INTENSITY)) {
                continue;
            }

            String[] srcBandNames;
            if (unit.contains(Unit.REAL)) { // SLC

                if (i + 1 >= sourceBands.length) {
                    throw new OperatorException("Real and imaginary bands are not in pairs");
                }

                final String nextUnit = sourceBands[i + 1].getUnit();
                if (nextUnit == null || !nextUnit.contains(Unit.IMAGINARY)) {
                    throw new OperatorException("Real and imaginary bands are not in pairs");
                }

                srcBandNames = new String[2];
                srcBandNames[0] = srcBand.getName();
                srcBandNames[1] = sourceBands[i + 1].getName();
                ++i;

            } else { // GRD or calibrated product

                srcBandNames = new String[1];
                srcBandNames[0] = srcBand.getName();
            }

            if (shouldSkipForPolarisation(srcBandNames[0])) {
                continue;
            }

            final String[] targetBandNames = createTargetBandNames(srcBandNames[0]);
            for (String tgtBandName : targetBandNames) {
                if (targetProduct.getBand(tgtBandName) == null) {

                    targetBandNameToSourceBandName.put(tgtBandName, srcBandNames);

                    final Band targetBand = new Band(tgtBandName,
                            ProductData.TYPE_FLOAT32,
                            srcBand.getRasterWidth(),
                            srcBand.getRasterHeight());

                    // a dB band said intensity: multilook, filters and terrain correction took its dB for power
                    targetBand.setUnit(outputImageScaleInDb ? Unit.INTENSITY_DB : Unit.INTENSITY);
                    targetBand.setDescription(srcBand.getDescription());
                    // 0 dB is a valid value: a dB band took the source's no-data, usually 0, and masked it
                    targetBand.setNoDataValue(outputImageScaleInDb ? Double.NaN : srcBand.getNoDataValue());
                    // pixels without power are written as no-data in dB (linearToDb)
                    targetBand.setNoDataValueUsed(srcBand.isNoDataValueUsed() || outputImageScaleInDb);
                    targetProduct.addBand(targetBand);

                    if(srcBand.hasGeoCoding()) {
                        // copy band geocoding after target band added to target product
                        ProductUtils.copyGeoCoding(srcBand, targetBand);
                    }
                }
            }
        }
    }

    /**
     * Polarisation filter. Uses band-name pattern plus abstracted metadata so that bands
     * without a recognisable pol suffix (e.g. older CSK readers wrote "i_1"/"Amplitude_1"
     * when pol extraction fell through) still resolve to the product's MDS polarisation
     * instead of being dropped silently.
     */
    protected boolean shouldSkipForPolarisation(final String srcBandName) {
        if (selectedPolList.isEmpty()) {
            return false;
        }
        final String pol = OperatorUtils.getBandPolarization(srcBandName, absRoot);
        if (pol == null || pol.isEmpty()) {
            return false;
        }
        return !selectedPolList.contains(pol.toUpperCase());
    }

    /**
     * Create target band names for given source band name.
     *
     * @param srcBandName The given source band name.
     * @return The target band name array.
     */
    protected String[] createTargetBandNames(final String srcBandName) {

        List<String> targetBandNames = new ArrayList<>();

        String pol = srcBandName.contains("_") ? srcBandName.substring(srcBandName.indexOf("_")) : "";
        if (pol.endsWith("_dB")) {
            // a dB source (Sigma0_VV_dB) gave a linear Sigma0_VV_dB, which the virtual bands then took for dB, and
            // dB output gave Sigma0_VV_dB_dB
            pol = pol.substring(0, pol.length() - "_dB".length());
        }
        if(pol.isEmpty()) {
            pol = "_" + OperatorUtils.getBandPolarization(srcBandName, absRoot).toUpperCase();
        }

        if (outputSigmaBand) {
            targetBandNames.add("Sigma0" + pol);
        }
        if (outputGammaBand) {
            targetBandNames.add("Gamma0" + pol);
        }
        if (outputBetaBand) {
            targetBandNames.add("Beta0" + pol);
        }
        if (outputDNBand) {
            targetBandNames.add("DN" + pol);
        }
        if (outputImageScaleInDb) {
            targetBandNames.replaceAll(s -> s + "_dB");
        }

        return targetBandNames.toArray(new String[0]);
    }

    /**
     * Radiometric quantity a calibrated target band holds, as named by {@link #createTargetBandNames}.
     */
    public enum CalibratedQuantity { SIGMA0, BETA0, GAMMA0, OTHER }

    public static CalibratedQuantity quantityOf(final String targetBandName) {
        if (targetBandName == null) {
            return CalibratedQuantity.OTHER;
        }
        if (targetBandName.startsWith("Beta0")) {
            return CalibratedQuantity.BETA0;
        }
        if (targetBandName.startsWith("Gamma0")) {
            return CalibratedQuantity.GAMMA0;
        }
        if (targetBandName.startsWith("Sigma0")) {
            return CalibratedQuantity.SIGMA0;
        }
        return CalibratedQuantity.OTHER;
    }

    /**
     * Converts linear sigma0 to the requested quantity on the ellipsoid:
     * beta0 = sigma0 / sin(theta), gamma0 = sigma0 / cos(theta).
     * The same relations as the virtual bands of {@code CalibrationOp.createBetaVirtualBand}
     * and {@code createGammaVirtualBand}.
     */
    public static double sigma0To(final CalibratedQuantity quantity, final double sigma0,
                                  final double incidenceAngleDeg) {
        switch (quantity) {
            case BETA0:
                return sigma0 / Math.sin(incidenceAngleDeg * Constants.DTOR);
            case GAMMA0:
                return sigma0 / Math.cos(incidenceAngleDeg * Constants.DTOR);
            default:
                return sigma0;
        }
    }

    private volatile TiePointGrid quantityIncidenceAngle = null;

    /**
     * Quantity of the given target band. For Beta0/Gamma0 it also makes sure the incidence angle
     * tie-point grid used by {@link #sigma0ToTargetQuantity} is available.
     * <p>
     * Calibrators that compute sigma0 only must pass every intensity sample through
     * {@link #sigma0ToTargetQuantity}: writing sigma0 into a band named Beta0 makes every consumer of
     * that band, Terrain-Flattening first, low by sin(theta).
     */
    protected CalibratedQuantity getTargetQuantity(final Band targetBand) {
        return getQuantity(targetBand.getName());
    }

    /** {@link #getTargetQuantity} by the band's name, for source bands of a calibrated product as well. */
    protected CalibratedQuantity getQuantity(final String bandName) {
        final CalibratedQuantity quantity = quantityOf(bandName);
        if ((quantity == CalibratedQuantity.BETA0 || quantity == CalibratedQuantity.GAMMA0)
                && quantityIncidenceAngle == null) {
            final TiePointGrid incidenceAngle = OperatorUtils.getIncidenceAngle(sourceProduct);
            if (incidenceAngle == null) {
                throw new OperatorException(bandName +
                        " requires an incidence_angle tie-point grid in the source product");
            }
            boolean known = false;
            for (float angle : incidenceAngle.getTiePoints()) {
                known |= angle > 0;
            }
            if (!known) {
                throw new OperatorException(bandName + " requires incidence angles, and those of the" +
                        " source product are all 0");
            }
            quantityIncidenceAngle = incidenceAngle;
        }
        return quantity;
    }

    /**
     * Converts a linear sigma0 sample at image pixel (x, y) to the quantity returned by
     * {@link #getTargetQuantity} for the target band. Sigma0 and other bands pass through unchanged.
     */
    protected double sigma0ToTargetQuantity(final double sigma0, final CalibratedQuantity quantity,
                                            final int x, final int y) {
        if (quantity != CalibratedQuantity.BETA0 && quantity != CalibratedQuantity.GAMMA0) {
            return sigma0;
        }
        return sigma0To(quantity, sigma0, quantityIncidenceAngle.getPixelDouble(x, y));
    }

    /**
     * The inverse, for a calibrated source band: its linear value as sigma0. A Beta0 band taken for sigma0 is high by
     * 1 / sin(theta). The quantity comes from {@link #getQuantity} of the source band's name.
     */
    protected double calibratedToSigma0(final double value, final CalibratedQuantity quantity,
                                        final double x, final double y) {
        if (quantity != CalibratedQuantity.BETA0 && quantity != CalibratedQuantity.GAMMA0) {
            return value;
        }
        return value / sigma0To(quantity, 1, quantityIncidenceAngle.getPixelDouble(x, y));
    }

    /**
     * What {@link Calibrator#applyCalibration} returns to terrain correction: sigma0 on the projected local incidence
     * angle, whatever angle is selected. {@link CalibrationFactory} derives the bands of the other selections from it.
     *
     * @param sigma0 sigma0 on the ellipsoid, as the Calibration operator writes it
     * @param ellipsoidAngle the ellipsoid's incidence angle at the pixel, in degrees
     */
    protected static double toProjectedLocalAngle(final double sigma0, final double ellipsoidAngle,
                                                  final double localIncidenceAngle) {
        if (!(ellipsoidAngle > 0)) {
            throw new OperatorException("Radiometric normalisation needs the incidence angle of every pixel, and the"
                    + " product has no incidence angle grid, or one without a value here");
        }
        return sigma0 * Math.sin(localIncidenceAngle * Constants.DTOR) / Math.sin(ellipsoidAngle * Constants.DTOR);
    }

    protected static double toProjectedLocalAngle(final double sigma0, final TiePointGrid ellipsoidAngle,
                                                  final double x, final double y, final double localIncidenceAngle) {
        return toProjectedLocalAngle(sigma0, ellipsoidAngle == null ? 0 : ellipsoidAngle.getPixelDouble(x, y),
                localIncidenceAngle);
    }
}
