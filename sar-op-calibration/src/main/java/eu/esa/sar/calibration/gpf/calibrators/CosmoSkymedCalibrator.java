/*
 * Copyright (C) 2002-2010 by Jason Fritz
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the
 * Free Software Foundation. This program is distributed in the hope it will
 * be useful, but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */
package eu.esa.sar.calibration.gpf.calibrators;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.calibration.gpf.support.BaseCalibrator;
import eu.esa.sar.calibration.gpf.support.Calibrator;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.datamodel.Unit.UnitType;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.TileIndex;

import java.awt.*;
import java.io.File;
import java.util.HashMap;

/**
 * Calibration for Cosmo-Skymed data products.
 */

public class CosmoSkymedCalibrator extends BaseCalibrator implements Calibrator {

    private static final String[] SUPPORTED_MISSIONS = new String[] {"CSK"};

    private double referenceSlantRange = 0.;
    private double referenceSlantRangeExp = 0.;
    private double referenceIncidenceAngle = 0.;
    private double rescalingFactor = 0.;
    private final HashMap<String, Double> calibrationFactor = new HashMap<>(2);

    private boolean inputSigma0 = false;
    private boolean applyRangeSpreadingLossCorrection = false;
    private boolean applyIncidenceAngleCorrection = false;
    private boolean applyConstantCorrection = false;
    private boolean secondGeneration = false;
    private TiePointGrid incidenceAngle = null;

    /**
     * Default constructor. The graph processing framework
     * requires that an operator has a default constructor.
     */
    public CosmoSkymedCalibrator() {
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
            throw new OperatorException("No external auxiliary file should be selected for Cosmo-Skymed product");
        }
    }

    /**
     * Set auxiliary file flag.
     */
    @Override
    public void setAuxFileFlag(String file) {
    }

    public void initialize(final Operator op, final Product srcProduct, final Product tgtProduct,
                           final boolean mustPerformRetroCalibration, final boolean mustUpdateMetadata)
            throws OperatorException {
        try {
            calibrationOp = op;
            sourceProduct = srcProduct;
            targetProduct = tgtProduct;

            absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);
            origMetadataRoot = AbstractMetadata.getOriginalProductMetadata(sourceProduct);

            final String mission = absRoot.getAttributeString(AbstractMetadata.MISSION);
            if (!mission.startsWith("CSK"))
                throw new OperatorException(mission + " is not a valid mission for Cosmo-Skymed Calibration");

            final String productType = absRoot.getAttributeString(AbstractMetadata.PRODUCT_TYPE);
            if (productType.equals("SCS_U"))
                throw new OperatorException(productType + " calibration is not supported");

            final MetadataElement productAttributes = getProductAttributes();
            secondGeneration = isSecondGeneration(productAttributes);
            if (secondGeneration) {
                initializeSecondGeneration(productAttributes);
            } else {
                if (origMetadataRoot.getElement("Global_Attributes") == null) {
                    // the GeoTIFF reader (attribs.xml, element HDF5Attributes) has no reference slant range, exponent
                    // or incidence angle, which the first-generation formula needs
                    throw new OperatorException("Calibration of first-generation COSMO-SkyMed GeoTIFF products is not"
                            + " supported: they carry no reference slant range or incidence angle");
                }
                getCalibrationFlags();

                getCalibrationFactors();
                checkReferenceValues();
            }

            getSampleType();

            incidenceAngle = OperatorUtils.getIncidenceAngle(sourceProduct);

            if (mustUpdateMetadata) {
                updateTargetProductMetadata();
            }

        } catch (Exception e) {
            throw new OperatorException(e);
        }
    }

    /**
     * Update the metadata in the target product.
     */
    private void updateTargetProductMetadata() {

        final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(targetProduct);
        if (abs != null) {
            abs.getAttribute(AbstractMetadata.abs_calibration_flag).getData().setElemBoolean(true);
        }
    }

    /** The attributes at the root of the product: the HDF5 reader's, or the GeoTIFF reader's (attribs.xml). */
    private MetadataElement getProductAttributes() {
        final MetadataElement globalElem = origMetadataRoot.getElement("Global_Attributes");
        if (globalElem != null) {
            return globalElem;
        }
        final MetadataElement hdf5Attributes = origMetadataRoot.getElement("HDF5Attributes");
        if (hdf5Attributes == null) {
            return null;
        }
        final MetadataElement rootElem = hdf5Attributes.getElement("_Root_");
        return rootElem != null ? rootElem : hdf5Attributes.getElement("_ROOT_");
    }

    /** Attribute names have spaces in the product and underscores in the HDF5 reader's metadata. */
    private static String getProductAttribute(final MetadataElement elem, final String name) {
        for (String key : new String[]{name, name.replace(' ', '_')}) {
            if (elem.containsAttribute(key)) {
                return elem.getAttribute(key).getData().getElemString().trim();
            }
        }
        return "";
    }

    private static boolean isSecondGeneration(final MetadataElement productAttributes) {
        return productAttributes != null
                && getProductAttribute(productAttributes, "Mission ID").equalsIgnoreCase("CSG");
    }

    /**
     * COSMO-SkyMed Second Generation: the range spreading loss, incidence angle, antenna pattern and calibration
     * constant are already applied, so sigma0 = DN^2 / F^2 (e-geos "CSK and CSG Image Calibration"; ASI
     * CE-UOT-2021-002, "Rescaling Factor"). F multiplied the amplitude at processing time. It is 1 in most products
     * but not in all: early ScanSAR ones have 0.0024, which is 52 dB.
     */
    private void initializeSecondGeneration(final MetadataElement productAttributes) {
        if (absRoot.getAttribute(AbstractMetadata.abs_calibration_flag).getData().getElemBoolean()) {
            if (outputImageInComplex) {
                throw new OperatorException("Absolute radiometric calibration has already been applied to the product");
            }
            inputSigma0 = true;
        }
        final String constantApplied = getProductAttribute(productAttributes, "Calibration Constant Compensation Flag");
        if (!constantApplied.equals("1")) {
            throw new OperatorException("COSMO-SkyMed Second Generation calibration is not supported for this product:"
                    + " its calibration constant is not applied (Calibration Constant Compensation Flag '"
                    + constantApplied + "')");
        }
        rescalingFactor = absRoot.getAttributeDouble(AbstractMetadata.rescaling_factor);
        if (isMissing(rescalingFactor) || rescalingFactor == 0.0) {
            throw new OperatorException("COSMO-SkyMed Second Generation calibration: no rescaling factor");
        }
    }

    /**
     * Get the antenna pattern correction flag and range spreading loss flag.
     *
     * @throws Exception The exceptions.
     */
    private void getCalibrationFlags() throws Exception {

        if (absRoot.getAttribute(AbstractMetadata.abs_calibration_flag).getData().getElemBoolean()) {
            if (outputImageInComplex) {
                throw new OperatorException("Absolute radiometric calibration has already been applied to the product");
            }
            inputSigma0 = true;
        }

        final boolean incAngleCompFlag =
                AbstractMetadata.getAttributeBoolean(absRoot, AbstractMetadata.inc_angle_comp_flag);
        if (incAngleCompFlag) {
            applyIncidenceAngleCorrection = true;
        }

        final boolean rangeSpreadCompFlag =
                AbstractMetadata.getAttributeBoolean(absRoot, AbstractMetadata.range_spread_comp_flag);
        if (rangeSpreadCompFlag) {
            applyRangeSpreadingLossCorrection = true;
        }

        final MetadataElement globalElem = origMetadataRoot.getElement("Global_Attributes");
        final boolean constantCompFlag = globalElem.getAttributeInt("Calibration_Constant_Compensation_Flag", 0) == 1;
        if (!constantCompFlag) {
            applyConstantCorrection = true;
        }
    }

    /**
     * The first-generation formula needs the reference slant range, exponent and incidence angle and the rescaling
     * factor. The reader leaves NO_METADATA (99999) when one is absent, and the range spreading term then became
     * 99999^199998 = Inf on every pixel (IO review). Second-generation products do not come here.
     */
    private void checkReferenceValues() {
        final java.util.List<String> missing = new java.util.ArrayList<>();
        if (applyRangeSpreadingLossCorrection && (isMissing(referenceSlantRange) || isMissing(referenceSlantRangeExp))) {
            missing.add("reference slant range");
        }
        if (applyIncidenceAngleCorrection && isMissing(absRoot.getAttributeDouble(AbstractMetadata.ref_inc_angle))) {
            missing.add("reference incidence angle");
        }
        if (isMissing(rescalingFactor) || rescalingFactor == 0.0) {
            missing.add("rescaling factor");
        }
        if (calibrationFactor.isEmpty()) {
            missing.add("calibration constant");
        }
        if (!missing.isEmpty()) {
            throw new OperatorException("COSMO-SkyMed calibration is not supported for this product: no "
                    + String.join(", ", missing));
        }
    }

    private static boolean isMissing(final double value) {
        return value == AbstractMetadata.NO_METADATA || Double.isNaN(value);
    }

    /**
     * Get calibration factors from abstracted metadata.
     */
    private void getCalibrationFactors() {

        String pol;
        double factor;
        final MetadataElement globalElem = origMetadataRoot.getElement("Global_Attributes");
        final MetadataElement s01Elem = globalElem.getElement("S01");
        if (s01Elem != null) {
            pol = s01Elem.getAttributeString("Polarisation").toUpperCase();
            factor = s01Elem.getAttributeDouble("Calibration_Constant");
            calibrationFactor.put(pol, factor);
        } else {
            pol = globalElem.getAttributeString("S01_" + "Polarisation", "").toUpperCase();
            if (!pol.isEmpty()) {
                factor = globalElem.getAttributeDouble("S01_" + "Calibration_Constant");
                calibrationFactor.put(pol, factor);
            }
        }

        final MetadataElement s02Elem = globalElem.getElement("S02");
        if (s02Elem != null) {
            pol = s02Elem.getAttributeString("Polarisation").toUpperCase();
            factor = s02Elem.getAttributeDouble("Calibration_Constant");
            calibrationFactor.put(pol, factor);
        } else {
            pol = globalElem.getAttributeString("S02_" + "Polarisation", "").toUpperCase();
            if (!pol.isEmpty()) {
                factor = globalElem.getAttributeDouble("S02_" + "Calibration_Constant");
                calibrationFactor.put(pol, factor);
            }
        }

        referenceSlantRange = absRoot.getAttributeDouble(
                AbstractMetadata.ref_slant_range);
        referenceSlantRangeExp = absRoot.getAttributeDouble(
                AbstractMetadata.ref_slant_range_exp);
        referenceIncidenceAngle = absRoot.getAttributeDouble(
                AbstractMetadata.ref_inc_angle) * Constants.PI / 180.0;
        rescalingFactor = absRoot.getAttributeDouble(
                AbstractMetadata.rescaling_factor);

        //System.out.println("Calibration factor is " + calibrationFactor);
    }

    /**
     * Apply calibrations to the given point. The following calibrations are included: calibration constant,
     * antenna pattern compensation, range spreading loss correction and incidence angle correction.
     *
     * @param v                   The pixel value.
     * @param slantRange          The slant range (in m).
     * @param satelliteHeight     The distance from satellite to earth centre (in m).
     * @param sceneToEarthCentre  The distance from the backscattering element position to earth centre (in m).
     * @param localIncidenceAngle The local incidence angle (in degrees).
     * @param bandPolar           The source band polarization index.
     * @param bandUnit            The source band unit.
     * @param subSwathIndex       The sub swath index for current pixel for wide swath product case.
     * @return The calibrated pixel value.
     */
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

        double Ks = 1.0;
        if (applyConstantCorrection) {
            Ks = constantFor(bandPolar == null ? null : bandPolar.toUpperCase());
        }

        double sigma;
        if (bandUnit == Unit.UnitType.AMPLITUDE) {
            sigma = v * v;
        } else if (bandUnit == Unit.UnitType.INTENSITY || bandUnit == Unit.UnitType.REAL || bandUnit == Unit.UnitType.IMAGINARY) {
            sigma = v;
        } else if (bandUnit == Unit.UnitType.INTENSITY_DB) {
            sigma = Math.pow(10, v / 10.0); // convert dB to linear scale
        } else {
            throw new OperatorException("Unknown band unit");
        }

        if (!inputSigma0) { // a calibrated product was calibrated once more
            if (applyRangeSpreadingLossCorrection)
                sigma *= Math.pow(referenceSlantRange, 2 * referenceSlantRangeExp);

            if (applyIncidenceAngleCorrection)
                sigma *= Math.sin(referenceIncidenceAngle);

            sigma /= (rescalingFactor * rescalingFactor * Ks);
        } else {
            sigma = calibratedToSigma0(sigma, getQuantity(sourceBandName), rangeIndex, azimuthIndex);
        }

        // sigma0 on the ellipsoid so far. Terrain correction derives its other bands from sigma0 on the projected
        // local incidence angle, whatever angle is selected (CalibrationFactory)
        final double ellipsoidAngle = incidenceAngle == null ? 0 : incidenceAngle.getPixelDouble(rangeIndex, azimuthIndex);
        if (!(ellipsoidAngle > 0)) {
            throw new OperatorException("COSMO-SkyMed: an incidence angle tie-point grid is needed to normalise by the"
                    + " local incidence angle, and the product has none");
        }
        sigma *= Math.sin(localIncidenceAngle * Constants.DTOR) / Math.sin(ellipsoidAngle * Constants.DTOR);

        return sigma;
    }

    public double applyRetroCalibration(int x, int y, double v,
                                        String bandPolar, UnitType bandUnit, int[] subSwathIndex) {
        return v;
    }

    public void computeTile(Band targetBand, Tile targetTile, ProgressMonitor pm) throws OperatorException {

        final Rectangle targetTileRectangle = targetTile.getRectangle();
        final int x0 = targetTileRectangle.x;
        final int y0 = targetTileRectangle.y;
        final int w = targetTileRectangle.width;
        final int h = targetTileRectangle.height;

        Tile sourceRaster1;
        ProductData srcData1;
        ProductData srcData2 = null;
        Band sourceBand1;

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

        final String bandPol = OperatorUtils.getBandPolarization(srcBandNames[0], absRoot);
        final String pol = bandPol == null ? null : bandPol.toUpperCase();
        double Ks = 1.0;
        if (applyConstantCorrection) {
            Ks = constantFor(pol);
        }

        final ProductData trgData = targetTile.getDataBuffer();
        final TileIndex srcIndex = new TileIndex(sourceRaster1);
        final TileIndex tgtIndex = new TileIndex(targetTile);

        final int maxY = y0 + h;
        final int maxX = x0 + w;

        double sigma, dn, i, q, phaseTerm = 0.0;
        final CalibratedQuantity quantity = getTargetQuantity(targetBand);
        final CalibratedQuantity sourceQuantity = inputSigma0 ? getTargetQuantity(sourceBand1) : CalibratedQuantity.SIGMA0;
        int srcIdx, tgtIdx;
        final double powFactor = Math.pow(referenceSlantRange, 2 * referenceSlantRangeExp);
        final double sinRefIncidenceAngle = Math.sin(referenceIncidenceAngle);
        final double rescaleCalFactor = rescalingFactor * rescalingFactor * Ks;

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
                    throw new OperatorException("CosmoSkymed Calibration: unhandled unit");
                }

                if (inputSigma0) {
                    sigma = calibratedToSigma0(dn, sourceQuantity, x, y);
                } else {
                    double calFactor = 1.0;
                    if (applyRangeSpreadingLossCorrection)
                        calFactor *= powFactor;

                    if (applyIncidenceAngleCorrection)
                        calFactor *= sinRefIncidenceAngle;

                    calFactor /= rescaleCalFactor;

                    sigma = dn * calFactor;

                    if (isComplex && outputImageInComplex) {
                        sigma = Math.sqrt(sigma) * phaseTerm;
                    }
                }

                sigma = sigma0ToTargetQuantity(sigma, quantity, x, y);

                if (outputImageScaleInDb) { // no-data where there is no power: 0 and noise-clipped pixels
                    sigma = linearToDb(sigma, targetBand.getNoDataValue());
                }

                trgData.setElemDoubleAt(tgtIdx, sigma);
            }
        }
    }

    public void removeFactorsForCurrentTile(Band targetBand, Tile targetTile,
                                            String srcBandName) throws OperatorException {
        Band sourceBand = sourceProduct.getBand(targetBand.getName());
        Tile sourceTile = calibrationOp.getSourceTile(sourceBand, targetTile.getRectangle());
        targetTile.setRawSamples(sourceTile.getRawSamples());
    }

    /** A polarisation missing from the map was a null pointer, unboxed. */
    private double constantFor(final String pol) {
        Double ks = pol == null ? null : calibrationFactor.get(pol);
        if (ks == null && (pol == null || pol.isEmpty()) && calibrationFactor.size() == 1) {
            ks = calibrationFactor.values().iterator().next(); // a band without a polarisation, one constant
        }
        if (ks == null) {
            throw new OperatorException("The product has no calibration constant for polarisation " + pol);
        }
        return ks;
    }
}
