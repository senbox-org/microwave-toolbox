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

import eu.esa.sar.commons.SARGeocoding;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;

import java.util.Collection;

/**
 * The abstract base class for all calibration operators intended to be extended by clients.
 * The following methods are intended to be implemented or overridden:
 */
public class CalibrationFactory {

    public static Calibrator createCalibrator(Product sourceProduct) throws Exception {

        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);
        if (absRoot == null) {
            throw new OperatorException("AbstractMetadata is null");
        }

//        if (absRoot.getAttribute(AbstractMetadata.abs_calibration_flag).getData().getElemBoolean()) {
//            throw new OperatorException("Absolute radiometric calibration has already been applied to the product");
//        }

        final String mission = absRoot.getAttributeString(AbstractMetadata.MISSION);

        Calibrator calibrator = CalibratorRegistry.getInstance().getCalibrator(mission);
        if(calibrator == null) {
            throw new OperatorException("Mission " + mission + " is currently not supported for calibration.");
        }

        return calibrator;
    }

    /**
     * Terrain correction with radiometric normalisation calibrates its input. A product that is calibrated already was
     * calibrated once more, with an error of tens of dB, by the calibrators that do not take it for what it is.
     */
    public static void checkNormalisationInput(final Calibrator calibrator, final Product sourceProduct) {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);
        if (absRoot != null && absRoot.getAttributeInt(AbstractMetadata.abs_calibration_flag, 0) == 1
                && !calibrator.acceptsCalibratedInput()) {
            throw new OperatorException("Radiometric normalisation is not available for " + absRoot.getAttributeString(
                    AbstractMetadata.MISSION, "") + " products that are calibrated already. Switch it off, or use the"
                    + " product before calibration");
        }
    }

    /** Normalisation makes a power; with complex output it took i and q for one each. */
    public static void checkNormalisationOutput(final boolean outputComplex, final Band... sourceBands) {
        for (Band band : sourceBands) {
            final Unit.UnitType unit = Unit.getUnitType(band);
            if (outputComplex && (unit == Unit.UnitType.REAL || unit == Unit.UnitType.IMAGINARY)) {
                throw new OperatorException("Radiometric normalisation is not available with complex output. Calibrate the"
                        + " product first, with complex output, and switch the normalisation off");
            }
        }
    }

    //================================== Create Sigma0, Gamma0 and Beta0 virtual bands ====================================

    /**
     * Create Sigma0 image as a virtual band using incidence angle from ellipsoid.
     */
    public static void createSigmaNoughtVirtualBand(final Product targetProduct, final String incidenceAngleForSigma0) {
        createSigmaNoughtVirtualBand(targetProduct, incidenceAngleForSigma0, null);
    }

    /**
     * @param normalised the bands to convert, sigma0 on the projected local incidence angle; null for every Sigma0
     *                   band. A calibrated source band copied as it is beside them is a Sigma0 band too, but on the
     *                   ellipsoid's angle.
     */
    public static void createSigmaNoughtVirtualBand(final Product targetProduct, final String incidenceAngleForSigma0,
                                                    final Collection<String> normalised) {

        if (incidenceAngleForSigma0.contains(SARGeocoding.USE_PROJECTED_INCIDENCE_ANGLE_FROM_DEM)) {
            return;
        }

        final Band[] bands = targetProduct.getBands();
        for (Band trgBand : bands) {

            final String trgBandName = trgBand.getName();
            if (!isNormalised(trgBand, normalised)) {
                continue;
            }

            String expression = null;
            String sigmaNoughtVirtualBandName = null;
            String description = null;

            if (incidenceAngleForSigma0.contains(SARGeocoding.USE_INCIDENCE_ANGLE_FROM_ELLIPSOID)) {

                expression = trgBandName +
                        "==" + trgBand.getNoDataValue() + '?' + trgBand.getNoDataValue() +
                        ':' + trgBandName + " / sin(projectedLocalIncidenceAngle * PI/180.0)" +
                        " * sin(incidenceAngleFromEllipsoid * PI/180)";

                sigmaNoughtVirtualBandName = trgBandName + "_use_inci_angle_from_ellipsoid";

                description = "Sigma0 image created using incidence angle from ellipsoid";

            } else if (incidenceAngleForSigma0.contains(SARGeocoding.USE_LOCAL_INCIDENCE_ANGLE_FROM_DEM)) {

                expression = trgBandName +
                        "==" + trgBand.getNoDataValue() + '?' + trgBand.getNoDataValue() +
                        ':' + trgBandName + " / sin(projectedLocalIncidenceAngle * PI/180.0)" +
                        " * sin(localIncidenceAngle * PI/180)";

                sigmaNoughtVirtualBandName = trgBandName + "_use_local_inci_angle_from_dem";

                description = "Sigma0 image created using local incidence angle from DEM";
            }

            final VirtualBand band = new VirtualBand(uniqueName(targetProduct, sigmaNoughtVirtualBandName),
                    ProductData.TYPE_FLOAT32,
                    trgBand.getRasterWidth(),
                    trgBand.getRasterHeight(),
                    expression);
            band.setUnit(trgBand.getUnit());
            band.setDescription(description);
            band.setNoDataValue(trgBand.getNoDataValue()); // the expression gives it; the default 0 was assumed
            band.setNoDataValueUsed(true);
            targetProduct.addBand(band);
        }
    }

    private static boolean isNormalised(final Band band, final Collection<String> normalised) {
        return !(band instanceof VirtualBand) && band.getName().contains("Sigma0")
                && (normalised == null || normalised.contains(band.getName()));
    }

    /** Numbered when taken, as the real bands are: Sigma0_VV and Sigma0_VV2 both asked for one Gamma0_VV. */
    private static String uniqueName(final Product product, final String name) {
        String unique = name;
        for (int n = 2; product.containsBand(unique); n++) {
            unique = name + n;
        }
        return unique;
    }

    /**
     * Create Gamma0 image as a virtual band.
     */
    public static void createGammaNoughtVirtualBand(Product targetProduct, String incidenceAngleForGamma0) {
        createGammaNoughtVirtualBand(targetProduct, incidenceAngleForGamma0, null);
    }

    /** @param normalised as in {@link #createSigmaNoughtVirtualBand(Product, String, Collection)} */
    public static void createGammaNoughtVirtualBand(final Product targetProduct, final String incidenceAngleForGamma0,
                                                    final Collection<String> normalised) {

        final Band[] bands = targetProduct.getBands();
        for (Band trgBand : bands) {

            final String trgBandName = trgBand.getName();
            if (!isNormalised(trgBand, normalised)) {
                continue;
            }

            final String incidenceAngle;
            if (incidenceAngleForGamma0.contains(SARGeocoding.USE_INCIDENCE_ANGLE_FROM_ELLIPSOID)) {
                incidenceAngle = "incidenceAngleFromEllipsoid";
            } else if (incidenceAngleForGamma0.contains(SARGeocoding.USE_LOCAL_INCIDENCE_ANGLE_FROM_DEM)) {
                incidenceAngle = "localIncidenceAngle";
            } else { // USE_PROJECTED_INCIDENCE_ANGLE_FROM_DEM
                incidenceAngle = "projectedLocalIncidenceAngle";
            }

            final String expression = trgBandName +
                    "==" + trgBand.getNoDataValue() + '?' + trgBand.getNoDataValue() +
                    ':' + trgBandName + " / sin(projectedLocalIncidenceAngle * PI/180.0)" +
                    " * sin(" + incidenceAngle + " * PI/180)" + " / cos(" + incidenceAngle + " * PI/180)";

            String gammaNoughtVirtualBandName;
            String description;
            if (incidenceAngleForGamma0.contains(SARGeocoding.USE_INCIDENCE_ANGLE_FROM_ELLIPSOID)) {
                gammaNoughtVirtualBandName = "_use_inci_angle_from_ellipsoid";
                description = "Gamma0 image created using incidence angle from ellipsoid";
            } else if (incidenceAngleForGamma0.contains(SARGeocoding.USE_LOCAL_INCIDENCE_ANGLE_FROM_DEM)) {
                gammaNoughtVirtualBandName = "_use_local_inci_angle_from_dem";
                description = "Gamma0 image created using local incidence angle from DEM";
            } else { // USE_PROJECTED_INCIDENCE_ANGLE_FROM_DEM
                gammaNoughtVirtualBandName = "_use_projected_local_inci_angle_from_dem";
                description = "Gamma0 image created using projected local incidence angle from dem";
            }

            if (trgBandName.contains("_HH")) {
                gammaNoughtVirtualBandName = "Gamma0_HH" + gammaNoughtVirtualBandName;
            } else if (trgBandName.contains("_VV")) {
                gammaNoughtVirtualBandName = "Gamma0_VV" + gammaNoughtVirtualBandName;
            } else if (trgBandName.contains("_HV")) {
                gammaNoughtVirtualBandName = "Gamma0_HV" + gammaNoughtVirtualBandName;
            } else if (trgBandName.contains("_VH")) {
                gammaNoughtVirtualBandName = "Gamma0_VH" + gammaNoughtVirtualBandName;
            } else {
                gammaNoughtVirtualBandName = "Gamma0" + gammaNoughtVirtualBandName;
            }

            final VirtualBand band = new VirtualBand(uniqueName(targetProduct, gammaNoughtVirtualBandName),
                    ProductData.TYPE_FLOAT32,
                    trgBand.getRasterWidth(),
                                                     trgBand.getRasterHeight(),
                                                     expression);
            band.setUnit(trgBand.getUnit());
            band.setDescription(description);
            band.setNoDataValue(trgBand.getNoDataValue()); // the expression gives it; the default 0 was assumed
            band.setNoDataValueUsed(true);
            targetProduct.addBand(band);
        }
    }

    /**
     * Create Beta0 image as a virtual band.
     */
    public static void createBetaNoughtVirtualBand(final Product targetProduct) {
        createBetaNoughtVirtualBand(targetProduct, null);
    }

    /** @param normalised as in {@link #createSigmaNoughtVirtualBand(Product, String, Collection)} */
    public static void createBetaNoughtVirtualBand(final Product targetProduct, final Collection<String> normalised) {

        final Band[] bands = targetProduct.getBands();
        for (Band trgBand : bands) {

            final String trgBandName = trgBand.getName();
            if (!isNormalised(trgBand, normalised)) {
                continue;
            }

            final String expression = trgBandName +
                    "==" + trgBand.getNoDataValue() + '?' + trgBand.getNoDataValue() +
                    ':' + trgBandName + " / sin(projectedLocalIncidenceAngle * PI/180.0)";

            String betaNoughtVirtualBandName = trgBandName.replace("Sigma0", "Beta0");
            final VirtualBand band = new VirtualBand(uniqueName(targetProduct, betaNoughtVirtualBandName),
                    ProductData.TYPE_FLOAT32,
                    trgBand.getRasterWidth(),
                    trgBand.getRasterHeight(),
                    expression);
            band.setUnit(trgBand.getUnit());
            band.setDescription("Beta0 image");
            band.setNoDataValue(trgBand.getNoDataValue()); // the expression gives it; the default 0 was assumed
            band.setNoDataValueUsed(true);
            targetProduct.addBand(band);
        }
    }
}
