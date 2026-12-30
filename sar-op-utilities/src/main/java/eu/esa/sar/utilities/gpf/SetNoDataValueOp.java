/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.utilities.gpf;

import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;

/**
 * Enable/disable NoDataValue Usage and set NoDataValue for all bands
 */

@OperatorMetadata(alias = "SetNoDataValue",
        category = "Raster/Data Conversion",
        authors = "Jun Lu, Luis Veci",
        version = "1.0",
        copyright = "Copyright (C) 2017 by Array Systems Computing Inc.",
        description = "Set NoDataValueUsed flag and NoDataValue for all bands")
public final class SetNoDataValueOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;

    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "The bands to set the no-data value of; when none are given, all bands without a flag "
            + "or index coding",
            alias = "sourceBands", rasterDataNodeType = Band.class, label = "Source Bands")
    private String[] sourceBandNames;

    @Parameter(label = "No Data Value Used", defaultValue = "true")
    private boolean noDataValueUsed = true;

    @Parameter(label = "No Data Value", defaultValue = "0.0",
            description = "The raw value, before any scaling of the band, that marks pixels without data")
    private double noDataValue = 0.0;

    /**
     * Initializes this operator and sets the one and only target product.
     *
     * @throws OperatorException If an error occurs during operator initialisation.
     * @see #getTargetProduct()
     */
    @Override
    public void initialize() throws OperatorException {

        try {
            targetProduct = new Product(sourceProduct.getName(),
                    sourceProduct.getProductType(),
                    sourceProduct.getSceneRasterWidth(),
                    sourceProduct.getSceneRasterHeight());

            // the bands first: copyProductNodes then transfers their geocodings and the masks on them, and does not
            // copy the flag bands (or the lat/lon bands of a pixel geocoding) a second time
            for (Band srcBand : sourceProduct.getBands()) {
                if (srcBand instanceof VirtualBand) {
                    ProductUtils.copyVirtualBandWithStatistics(targetProduct, (VirtualBand) srcBand, srcBand.getName(), false);
                } else {
                    ProductUtils.copyBand(srcBand.getName(), sourceProduct, targetProduct, true);
                }
            }
            ProductUtils.copyProductNodes(sourceProduct, targetProduct);
            if (sourceProduct.getFlagCodingGroup().getNodeCount() == 0) {
                ProductUtils.copyOverlayMasks(sourceProduct, targetProduct); // copyFlagBands did, with flag codings
            }

            for (Band tgtBand : selectedBands()) {
                tgtBand.setNoDataValueUsed(noDataValueUsed);
                if (noDataValueUsed) {
                    checkRepresentable(tgtBand, noDataValue);
                    tgtBand.setNoDataValue(noDataValue);
                }
            }

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /**
     * The named bands, or all bands but those of flags or classes when none are named: 0 is a flag value or a class
     * there, not missing data.
     */
    private Band[] selectedBands() {
        if (sourceBandNames != null && sourceBandNames.length > 0) {
            final Band[] bands = new Band[sourceBandNames.length];
            for (int i = 0; i < bands.length; i++) {
                bands[i] = targetProduct.getBand(sourceBandNames[i]);
                if (bands[i] == null) {
                    throw new OperatorException("Source product does not contain a band named '" + sourceBandNames[i] + "'.");
                }
            }
            return bands;
        }
        return java.util.Arrays.stream(targetProduct.getBands())
                .filter(band -> band.getSampleCoding() == null)
                .toArray(Band[]::new);
    }

    /** An integer band stores the no-data value rounded and wrapped to its type: NaN became 0, -9999 in uint16 55537. */
    static void checkRepresentable(final Band band, final double value) {
        final int type = band.getDataType();
        if (!ProductData.isIntType(type)) {
            return;
        }
        final double min, max;
        switch (type) {
            case ProductData.TYPE_INT8: min = Byte.MIN_VALUE; max = Byte.MAX_VALUE; break;
            case ProductData.TYPE_UINT8: min = 0; max = 255; break;
            case ProductData.TYPE_INT16: min = Short.MIN_VALUE; max = Short.MAX_VALUE; break;
            case ProductData.TYPE_UINT16: min = 0; max = 65535; break;
            case ProductData.TYPE_INT32: min = Integer.MIN_VALUE; max = Integer.MAX_VALUE; break;
            case ProductData.TYPE_UINT32: min = 0; max = 4294967295.0; break;
            default: min = Long.MIN_VALUE; max = Long.MAX_VALUE; break;
        }
        if (Double.isNaN(value) || value != Math.rint(value) || value < min || value > max) {
            throw new OperatorException("No-data value " + value + " cannot be stored in band " + band.getName() + " of type "
                    + ProductData.getTypeString(type) + "; choose the bands to set it on, or a whole value in ["
                    + (long) min + ", " + (long) max + "]");
        }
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
            super(SetNoDataValueOp.class);
        }
    }
}
