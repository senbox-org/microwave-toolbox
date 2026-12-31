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
package eu.esa.sar.calibration.gpf;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.calibration.gpf.calibrators.Sentinel1Calibrator;
import eu.esa.sar.calibration.gpf.support.BaseCalibrator;
import eu.esa.sar.calibration.gpf.support.CalibrationFactory;
import eu.esa.sar.calibration.gpf.support.Calibrator;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.dataop.barithm.BandArithmetic;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.InputProductValidator;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.StackUtils;

import java.io.File;

/**
 * Calibration for all data products.
 *
 * @todo automatically search aux file in local repository using time period
 */
@OperatorMetadata(alias = "Calibration",
        category = "Radar/Radiometric",
        authors = "Jun Lu, Luis Veci",
        copyright = "Copyright (C) 2014 by Array Systems Computing Inc.",
        version = "1.0",
        description = "Calibration of products")
public class CalibrationOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "The list of source bands.", alias = "sourceBands",
            rasterDataNodeType = Band.class, label = "Source Band")
    private String[] sourceBandNames;

    @Parameter(valueSet = {LATEST_AUX, PRODUCT_AUX, EXTERNAL_AUX}, description = "The auxiliary file",
            defaultValue = LATEST_AUX, label = "Auxiliary File")
    private String auxFile = LATEST_AUX;

    @Parameter(description = "The antenna elevation pattern gain auxiliary data file.", label = "External Aux File")
    private File externalAuxFile = null;

    @Parameter(description = "Output image in complex", defaultValue = "false", label = "Save in complex")
    private Boolean outputImageInComplex = false;

    @Parameter(description = "Output image scale", defaultValue = "false", label = "Scale in dB")
    private Boolean outputImageScaleInDb = false;

    @Parameter(description = "Create gamma0 virtual band", defaultValue = "false", label = "Create gamma0 virtual band")
    private Boolean createGammaBand = false;

    @Parameter(description = "Create beta0 virtual band", defaultValue = "false", label = "Create beta0 virtual band")
    private Boolean createBetaBand = false;

    @Parameter(description = "The list of polarisations", label = "Polarisations")
    private String[] selectedPolarisations;

    @Parameter(description = "Output sigma0 band", defaultValue = "true", label = "Output sigma0 band")
    private Boolean outputSigmaBand = true;

    @Parameter(description = "Output gamma0 band", defaultValue = "false", label = "Output gamma0 band")
    private Boolean outputGammaBand = false;

    @Parameter(description = "Output beta0 band", defaultValue = "false", label = "Output beta0 band")
    private Boolean outputBetaBand = false;

//    @Parameter(description = "Output DN band", defaultValue = "false", label = "Output DN band")
    private Boolean outputDNBand = false;

    private Calibrator calibrator = null;

    public static final String PRODUCT_AUX = "Product Auxiliary File";
    public static final String LATEST_AUX = "Latest Auxiliary File";
    public static final String EXTERNAL_AUX = "External Auxiliary File";

    /**
     * Default constructor. The graph processing framework
     * requires that an operator has a default constructor.
     */
    public CalibrationOp() {
    }

    /**
     * Initializes this operator and sets the one and only target product.
     * <p>The target product can be either defined by a field of type {@link Product} annotated with the
     * {@link TargetProduct TargetProduct} annotation or
     * by calling {@link #setTargetProduct} method.</p>
     * <p>The framework calls this method after it has created this operator.
     * Any client code that must be performed before computation of tile data
     * should be placed here.</p>
     *
     * @throws OperatorException If an error occurs during operator initialisation.
     * @see #getTargetProduct()
     */
    @Override
    public void initialize() throws OperatorException {
        try {
            final InputProductValidator validator = new InputProductValidator(sourceProduct);
            validator.checkIfSARProduct();

            if (sourceProduct.getNumBands() == 0) {
                throw new OperatorException("The product has no bands to calibrate. It may be an annotation-only product.");
            }

            if ("PFA".equals(AbstractMetadata.getAbstractedMetadata(sourceProduct)
                    .getAttributeString(AbstractMetadata.algorithm, ""))) {
                throw new OperatorException("Source is a PFA-focused product (e.g. Umbra SICD). " +
                        "Run the Inverse-PFA Reformat operator first to obtain a zero-Doppler SLC " +
                        "with per-pixel calibration scale factors, then re-run Calibration.");
            }

            if (StackUtils.isCoregisteredStack(sourceProduct)) {
                throw new OperatorException("Cannot apply calibration to coregistered product.");
            }

            if(outputImageInComplex && !validator.isComplex()) {
                getLogger().info("Calibration: the product is not complex, the output is detected");
                outputImageInComplex = false;
            }
            checkOutputSelection();

            calibrator = CalibrationFactory.createCalibrator(sourceProduct);
            if (calibrator instanceof Sentinel1Calibrator) {
                // Sentinel-1 has tables of its own for beta0 and gamma0: the virtual bands were left out silently
                outputBetaBand |= createBetaBand;
                outputGammaBand |= createGammaBand;
            }
            calibrator.setAuxFileFlag(auxFile);
            // a file kept in the graph from an ENVISAT product made other missions refuse "Latest"
            calibrator.setExternalAuxFile(EXTERNAL_AUX.equals(auxFile) ? externalAuxFile : null);
            calibrator.setOutputImageInComplex(outputImageInComplex);
            calibrator.setOutputImageIndB(outputImageScaleInDb);

            calibrator.setUserSelections(sourceProduct,
                        selectedPolarisations, outputSigmaBand, outputGammaBand, outputBetaBand, outputDNBand);

            targetProduct = calibrator.createTargetProduct(sourceProduct, sourceBandNames);
            if (targetProduct.getNumBands() == 0) {
                throw new OperatorException("No band of the product is calibrated: none of the selected bands "
                        + "or polarisations " + java.util.Arrays.toString(selectedPolarisations) + " is in it");
            }
            calibrator.initialize(this, sourceProduct, targetProduct, false, true);

            if (!(calibrator instanceof Sentinel1Calibrator)) {
                if (createGammaBand) {
                    createGammaVirtualBand(targetProduct, outputImageScaleInDb);
                }

                if (createBetaBand) {
                    createBetaVirtualBand(targetProduct, outputImageScaleInDb);
                }
            }

            updateTargetProductMetadata();

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /**
     * Complex output holds sigma0 i and q: beta0, gamma0 and dB of i and q were written as sigma0, or as the dB of
     * signed samples.
     */
    private void checkOutputSelection() {
        if (!outputImageInComplex) {
            return;
        }
        if (outputImageScaleInDb) {
            throw new OperatorException("Complex output cannot be in dB: select one of them");
        }
        if (outputBetaBand || outputGammaBand || createBetaBand || createGammaBand) {
            throw new OperatorException("Complex output is sigma0 only: deselect the beta0 and gamma0 bands, or "
                    + "the complex output");
        }
    }

    /**
     * Update the metadata in the target product.
     */
    private void updateTargetProductMetadata() {

        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(targetProduct);
        absRoot.getAttribute(AbstractMetadata.abs_calibration_flag).getData().setElemBoolean(true);

        if(!outputImageInComplex) {
            absRoot.setAttributeString(AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        }
    }

    /** Releases what the calibrator holds open (the GIM product of TerraSAR-X, PAZ and Kompsat-5). */
    @Override
    public void dispose() {
        try {
            if (calibrator != null) {
                calibrator.dispose();
            }
        } finally {
            super.dispose();
        }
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
    @Override
    public void computeTile(Band targetBand, Tile targetTile, ProgressMonitor pm) throws OperatorException {
        try {
            calibrator.computeTile(targetBand, targetTile, pm);
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /**
     * Create Gamma image as a virtual band.
     *
     * @param trgProduct           The target product
     * @param outputImageScaleInDb flag if output is in dB
     */
    public static void createGammaVirtualBand(final Product trgProduct, final boolean outputImageScaleInDb) {
        createVirtualBands(trgProduct, outputImageScaleInDb, "Gamma0", "cos");
    }

    /**
     * Create Beta image as a virtual band.
     *
     * @param trgProduct           The target product
     * @param outputImageScaleInDb flag if output is in dB
     */
    public static void createBetaVirtualBand(final Product trgProduct, final boolean outputImageScaleInDb) {
        createVirtualBands(trgProduct, outputImageScaleInDb, "Beta0", "sin");
    }

    /**
     * A virtual band of the quantity for every real Sigma0 band, named after it: Sigma0_IW1_VV_dB gives
     * Gamma0_IW1_VV_dB. Every other band was converted too (i and q, elevation, another quantity), and names made of
     * the polarisation alone kept one band of several swaths.
     */
    private static void createVirtualBands(final Product trgProduct, final boolean outputImageScaleInDb,
                                           final String quantity, final String function) {
        for (Band trgBand : trgProduct.getBands()) {
            if (!(trgBand instanceof VirtualBand)
                    && BaseCalibrator.quantityOf(trgBand.getName()) == BaseCalibrator.CalibratedQuantity.SIGMA0) {
                createVirtualBand(trgBand, outputImageScaleInDb, quantity, function);
            }
        }
    }

    /** The Beta0 virtual band of a Sigma0 band, null when there is one of that name already. */
    public static VirtualBand createBetaVirtualBand(final Band sigma0Band) {
        return createVirtualBand(sigma0Band, false, "Beta0", "sin");
    }

    /** The Gamma0 virtual band of a Sigma0 band, null when there is one of that name already. */
    public static VirtualBand createGammaVirtualBand(final Band sigma0Band) {
        return createVirtualBand(sigma0Band, false, "Gamma0", "cos");
    }

    private static VirtualBand createVirtualBand(final Band trgBand, final boolean outputImageScaleInDb,
                                                 final String quantity, final String function) {
        final Product trgProduct = trgBand.getProduct();
        final String trgBandName = trgBand.getName();
        if (BaseCalibrator.quantityOf(trgBandName) != BaseCalibrator.CalibratedQuantity.SIGMA0) {
            throw new OperatorException(trgBandName + " is not a Sigma0 band");
        }
        final boolean inDb = outputImageScaleInDb || trgBandName.endsWith("_dB")
                || Unit.INTENSITY_DB.equals(trgBand.getUnit());
        final String ref = BandArithmetic.createExternalName(trgBandName);
        final String angle = incidenceAngleGridOf(trgBand);
        final String linear = "(" + (inDb ? "pow(10," + ref + "/10.0)" : ref) + " / " + function
                + "(" + BandArithmetic.createExternalName(angle) + " * PI/180.0))";
        final double noData = trgBand.getNoDataValue();
        final String isNoData = Double.isNaN(noData) ? "nan(" + ref + ")" : ref + " == " + noData;
        // the no-data test only where no-data is used: a valid 0 dB pixel became 0.0
        final String expression = inDb && trgBand.isNoDataValueUsed()
                ? "(" + isNoData + " ? " + (Double.isNaN(noData) ? "NaN" : noData) + " : 10 * log10(" + linear + "))"
                : inDb ? "(10 * log10(" + linear + "))" : linear;
        final String name = quantity + trgBandName.substring("Sigma0".length());
        if (trgProduct.getBand(name) != null) {
            return null;
        }
        final VirtualBand band = new VirtualBand(name, ProductData.TYPE_FLOAT32,
                trgBand.getRasterWidth(), trgBand.getRasterHeight(), expression);
        band.setUnit(trgBand.getUnit());
        band.setNoDataValue(noData);
        band.setNoDataValueUsed(trgBand.isNoDataValueUsed());
        band.setDescription(quantity + " image");
        trgProduct.addBand(band);
        if (trgBand.getGeoCoding() != null && trgBand.getGeoCoding() != trgProduct.getSceneGeoCoding()) {
            ProductUtils.copyGeoCoding(trgBand, band);
        }
        return band;
    }

    /**
     * The incidence angle grid on the band's pixels: "incident_angle", or for a band on another grid (NISAR
     * frequency B, geocoded by "latitude_S") the grid with the same tag. A product without one gave a band that
     * failed only when computed.
     */
    private static String incidenceAngleGridOf(final Band band) {
        final Product product = band.getProduct();
        final GeoCoding geoCoding = band.getGeoCoding();
        if (geoCoding instanceof TiePointGeoCoding) {
            final String lat = ((TiePointGeoCoding) geoCoding).getLatGrid().getName();
            if (lat.startsWith(OperatorUtils.TPG_LATITUDE) && !lat.equals(OperatorUtils.TPG_LATITUDE)) {
                final String own = OperatorUtils.TPG_INCIDENT_ANGLE + lat.substring(OperatorUtils.TPG_LATITUDE.length());
                if (product.getTiePointGrid(own) != null) {
                    return own;
                }
            }
        }
        if (product.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE) == null) {
            throw new OperatorException("The product has no " + OperatorUtils.TPG_INCIDENT_ANGLE
                    + " grid: Beta0 and Gamma0 virtual bands cannot be made from " + band.getName());
        }
        return OperatorUtils.TPG_INCIDENT_ANGLE;
    }

    /**
     * The SPI is used to register this operator in the graph processing framework
     * via the SPI configuration file
     * {@code META-INF/services/org.esa.snap.core.gpf.OperatorSpi}.
     * This class may also serve as a factory for new operator instances.
     *
     * @see OperatorSpi#createOperator()
     * @see OperatorSpi#createOperator(java.util.Map, java.util.Map)
     */
    public static class Spi extends OperatorSpi {
        public Spi() {
            super(CalibrationOp.class);
        }
    }
}
