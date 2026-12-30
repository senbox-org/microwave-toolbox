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

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.io.SARReader;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.dataio.ProductSubsetBuilder;
import org.esa.snap.core.dataio.ProductSubsetDef;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.FilterWindow;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;

import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * This operator down samples a real or complex image using sub-sampling method or low pass filtering method.
 * <p>
 * With sub-sampling method, every n-th pixel is kept, with user specified sub-sampling rates in both range
 * and azimuth directions. For complex image, the i and q bands in the image are down sampled separately,
 * and the down sampled image is still a complex image.
 * <p>
 * With low pass filtering method, each output pixel is the mean of the source pixels under a box window centred on
 * it. The output pixels are spaced evenly over the source, step = source size / output size; the window is the
 * filter size, or the step if that is larger, so that every source pixel counts; pixels at the window's edges count
 * by the part of them the window covers. No-data and NaN pixels are left out of the mean. dB values are averaged as
 * intensities, phase by its circular mean, class and flag values are taken from the pixel at the centre. For complex
 * image, intensity image is computed from the i and q bands before filtering is applied: the down sampled image is
 * always real. The user can determine the output image size by specifying the output image size, or the pixel
 * spacings, or the down sampling ratios.
 */
@OperatorMetadata(alias = "Undersample",
        category = "Radar/SAR Utilities/Resampling",
        authors = "Jun Lu, Luis Veci",
        version = "1.0",
        copyright = "Copyright (C) 2015 by Array Systems Computing Inc.",
        description = "Undersample the dataset")
public class UndersamplingOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "The list of source bands.", alias = "sourceBands",
            rasterDataNodeType = Band.class, label = "Source Bands")
    private String[] sourceBandNames;

    @Parameter(valueSet = {SUB_SAMPLING, KERNEL_FILTERING}, defaultValue = KERNEL_FILTERING, label = "Under-Sampling Method")
    private String method = KERNEL_FILTERING;

    @Parameter(valueSet = {FilterWindow.SIZE_3x3, FilterWindow.SIZE_5x5, FilterWindow.SIZE_7x7},
            defaultValue = FilterWindow.SIZE_3x3, label = "Filter Size",
            description = "The smallest window of the low pass filter; it is at least the step")
    private String filterSize = FilterWindow.SIZE_3x3;

    @Parameter(defaultValue = "2", label = "Sub-Sampling in X", interval = "[1, *)")
    private int subSamplingX = 2;
    @Parameter(defaultValue = "2", label = "Sub-Sampling in Y", interval = "[1, *)")
    private int subSamplingY = 2;

    @Parameter(valueSet = {IMAGE_SIZE, RATIO, PIXEL_SPACING}, defaultValue = RATIO, label = "Output Image By:")
    private String outputImageBy = RATIO;

    @Parameter(description = "The row dimension of the output image", defaultValue = "1000", label = "Output Image Rows")
    private int targetImageHeight = 1000;
    @Parameter(description = "The col dimension of the output image", defaultValue = "1000", label = "Output Image Columns")
    private int targetImageWidth = 1000;

    @Parameter(description = "The width ratio of the output/input images", defaultValue = "0.5", label = "Width Ratio")
    private float widthRatio = 0.5f;
    @Parameter(description = "The height ratio of the output/input images", defaultValue = "0.5", label = "Height Ratio")
    private float heightRatio = 0.5f;

    @Parameter(description = "The range pixel spacing", defaultValue = "12.5", label = "Range Spacing")
    private float rangeSpacing = 12.5f;
    @Parameter(description = "The azimuth pixel spacing", defaultValue = "12.5", label = "Azimuth Spacing")
    private float azimuthSpacing = 12.5f;

    private ProductReader subsetReader = null;
    private MetadataElement absRoot = null;

    private int filterWidth;
    private int filterHeight;
    private int sourceImageWidth;
    private int sourceImageHeight;

    private double stepRange; // source pixels per output pixel in range
    private double stepAzimuth; // source pixels per output pixel in azimuth

    private double srcRangeSpacing; // range pixel spacing of source image, NO_METADATA when unknown
    private double srcAzimuthSpacing; // azimuth pixel spacing of source image, NO_METADATA when unknown
    private final HashMap<String, String[]> targetBandNameToSourceBandName = new HashMap<>();

    public static final String SUB_SAMPLING = "Sub-Sampling";
    public static final String KERNEL_FILTERING = "LowPass Filtering";

    public static final String IMAGE_SIZE = "Image Size";
    public static final String RATIO = "Ratio";
    public static final String PIXEL_SPACING = "Pixel Spacing";

    private static final String PRODUCT_SUFFIX = "_Udr";

    @Override
    public void initialize() throws OperatorException {
        try {
            sourceImageWidth = sourceProduct.getSceneRasterWidth();
            sourceImageHeight = sourceProduct.getSceneRasterHeight();

            absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);

            switch (method) {
                case SUB_SAMPLING:
                    initializeForSubSampling();
                    break;
                case KERNEL_FILTERING:
                    initializeForKernelFiltering();
                    break;
                default:
                    throw new OperatorException("Unknown undersampling method: " + method);
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /**
     * Initialization for sub-sampling. ProductSubsetBuilder sub-samples the bands, the tie-point grids and the
     * geocoding, and copies the metadata; the spacings, line interval, last line time and near range follow here.
     */
    private void initializeForSubSampling() throws Exception {
        if (subSamplingX < 1 || subSamplingY < 1) {
            throw new OperatorException("The sub-sampling must be 1 or more: " + subSamplingX + " x " + subSamplingY);
        }
        if (sourceBandNames == null || sourceBandNames.length == 0) {
            final Band[] bands = sourceProduct.getBands();
            final List<String> bandNameList = new ArrayList<>(sourceProduct.getNumBands());
            for (Band band : bands) {
                bandNameList.add(band.getName());
            }
            sourceBandNames = bandNameList.toArray(new String[0]);
        }

        for (int i = 0; i < sourceBandNames.length; i++) {
            final Band band = sourceProduct.getBand(sourceBandNames[i]);
            if (band == null) {
                throw new OperatorException("Source product does not contain a band named '" + sourceBandNames[i] + "'");
            }
            final String unit1 = band.getUnit();
            if (unit1 != null && unit1.contains(Unit.REAL)) {
                final Band next = i + 1 < sourceBandNames.length ? sourceProduct.getBand(sourceBandNames[i + 1]) : null;
                if (next != null && next.getUnit() != null && next.getUnit().contains(Unit.IMAGINARY)) {
                    i++;
                } else {
                    throw new OperatorException("Real and imaginary bands should be selected in pairs");
                }
            }
        }

        subsetReader = new ProductSubsetBuilder();
        final ProductSubsetDef subsetDef = new ProductSubsetDef();

        subsetDef.addNodeNames(sourceProduct.getTiePointGridNames());
        subsetDef.addNodeNames(sourceBandNames);
        subsetDef.setSubSampling(subSamplingX, subSamplingY);
        subsetDef.setIgnoreMetadata(false);
        subsetDef.setTreatVirtualBandsAsRealBands(true);

        targetProduct = subsetReader.readProductNodes(sourceProduct, subsetDef);

        targetImageWidth = targetProduct.getSceneRasterWidth();
        targetImageHeight = targetProduct.getSceneRasterHeight();
        SARReader.updateSubSampledMetadata(sourceProduct, targetProduct, subSamplingX, subSamplingY);
        final MetadataElement absTgt = AbstractMetadata.getAbstractedMetadata(targetProduct);
        if (absTgt != null) {
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.num_samples_per_line, targetImageWidth);
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.num_output_lines, targetImageHeight);
        }
        setProductTimes(absTgt);
        updateSubSampledSrgrNearRange(absTgt);
    }

    /**
     * SRGR with near range on the right: the near range is that of the last target column, from the slant range time
     * grid; SARReader.updateSubSampledMetadata only moves it for slant range products.
     */
    private void updateSubSampledSrgrNearRange(final MetadataElement absTgt) {
        if (absTgt == null || absRoot == null || absRoot.getAttributeInt(AbstractMetadata.srgr_flag, 0) == 0
                || SARReader.isNearRangeOnLeftOf(sourceProduct)) {
            return;
        }
        final TiePointGrid srt = targetProduct.getTiePointGrid(OperatorUtils.TPG_SLANT_RANGE_TIME);
        final double near = absRoot.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel, AbstractMetadata.NO_METADATA);
        if (srt != null && near != AbstractMetadata.NO_METADATA) {
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.slant_range_to_first_pixel,
                    srt.getPixelDouble(targetImageWidth - 0.5, 0.5) / 1e9 * Constants.halfLightSpeed);
        }
    }

    /**
     * Initialization for low pass filtering.
     */
    private void initializeForKernelFiltering() throws Exception {
        final int size = FilterWindow.parseWindowSize(filterSize);
        if (size < 1) {
            throw new OperatorException("Unknown filter size: " + filterSize);
        }

        getSrcImagePixelSpacings();

        computeTargetImageSize();

        stepRange = (double) sourceImageWidth / targetImageWidth;
        stepAzimuth = (double) sourceImageHeight / targetImageHeight;

        // a window smaller than the step skips source pixels: the image aliases
        filterWidth = Math.max(size, (int) Math.ceil(stepRange - 1e-9));
        filterHeight = Math.max(size, (int) Math.ceil(stepAzimuth - 1e-9));
        if (filterWidth > size || filterHeight > size) {
            getLogger().info("Undersample: the low pass window is " + filterWidth + " x " + filterHeight
                    + " source pixels, the step, so that every source pixel counts");
        }

        createTargetProduct();
    }

    private static boolean isKnown(final double value) {
        return Double.isFinite(value) && value > 0 && value != AbstractMetadata.NO_METADATA;
    }

    private static boolean isKnown(final ProductData.UTC time) {
        return time != null && time.getMJD() != AbstractMetadata.NO_METADATA_UTC.getMJD();
    }

    /**
     * Get the range and azimuth spacings (in meter).
     */
    void getSrcImagePixelSpacings() {
        srcRangeSpacing = absRoot == null ? AbstractMetadata.NO_METADATA
                : absRoot.getAttributeDouble(AbstractMetadata.range_spacing, AbstractMetadata.NO_METADATA);
        srcAzimuthSpacing = absRoot == null ? AbstractMetadata.NO_METADATA
                : absRoot.getAttributeDouble(AbstractMetadata.azimuth_spacing, AbstractMetadata.NO_METADATA);
    }

    /**
     * Compute target image size.
     *
     * @throws OperatorException The exceptions.
     */
    private void computeTargetImageSize() throws OperatorException {

        switch (outputImageBy) {
            case IMAGE_SIZE:
                if (targetImageHeight <= 0 || targetImageHeight > sourceImageHeight ||
                        targetImageWidth <= 0 || targetImageWidth > sourceImageWidth ||
                        (targetImageHeight == sourceImageHeight && targetImageWidth == sourceImageWidth)) {
                    throw new OperatorException("Output image size must be positive, no larger than the source image "
                            + "size " + sourceImageWidth + " x " + sourceImageHeight + " and smaller in one direction");
                }
                break;
            case RATIO:
                if (!(widthRatio > 0 && widthRatio <= 1 && heightRatio > 0 && heightRatio <= 1)) {
                    throw new OperatorException("The width and height ratios must be within (0, 1]: "
                            + widthRatio + ", " + heightRatio);
                }
                targetImageHeight = Math.max(1, Math.round(heightRatio * sourceImageHeight));
                targetImageWidth = Math.max(1, Math.round(widthRatio * sourceImageWidth));
                break;
            case PIXEL_SPACING:
                if (!isKnown(srcRangeSpacing) || !isKnown(srcAzimuthSpacing)) {
                    throw new OperatorException("The source product has no range and azimuth spacing: choose the "
                            + "output by image size or ratio");
                }
                if (!(rangeSpacing > srcRangeSpacing && azimuthSpacing > srcAzimuthSpacing)
                        || !Float.isFinite(rangeSpacing) || !Float.isFinite(azimuthSpacing)) {
                    throw new OperatorException("The range and azimuth spacing must be greater than the source spacing "
                            + srcRangeSpacing + " x " + srcAzimuthSpacing);
                }
                // the width is along range, the height along azimuth
                targetImageWidth = Math.max(1, (int) Math.round(srcRangeSpacing / rangeSpacing * sourceImageWidth));
                targetImageHeight = Math.max(1, (int) Math.round(srcAzimuthSpacing / azimuthSpacing * sourceImageHeight));
                break;
            default:
                throw new OperatorException("Please specify output image size, or row and column ratios, or pixel spacings");
        }
    }

    /**
     * Create target product.
     */
    private void createTargetProduct() throws Exception {

        targetProduct = new Product(sourceProduct.getName() + PRODUCT_SUFFIX,
                sourceProduct.getProductType(),
                targetImageWidth,
                targetImageHeight);

        // complex pairs become intensities: the low pass of i and q apart is not one of the image
        OperatorUtils.addSelectedBands(
                sourceProduct, sourceBandNames, targetProduct, targetBandNameToSourceBandName, true, true);
        for (Band targetBand : targetProduct.getBands().clone()) {
            final String[] sources = targetBandNameToSourceBandName.get(targetBand.getName());
            final Band source = sourceProduct.getBand(sources[0]);
            if (source.getRasterWidth() != sourceImageWidth || source.getRasterHeight() != sourceImageHeight) {
                throw new OperatorException("Band " + source.getName() + " is not of the scene's size: resample the "
                        + "product to one size first, or use sub-sampling");
            }
            final Unit.UnitType unit = Unit.getUnitType(source);
            final boolean centre = sources.length == 1 && (source.getSampleCoding() != null
                    || unit == Unit.UnitType.CLASS || unit == Unit.UnitType.BIT);
            if (centre && source.hasIntPixels() && source.getScalingFactor() == 1.0 && source.getScalingOffset() == 0.0) {
                // flags and classes: the value at the centre, in the band's own type and coding
                targetProduct.removeBand(targetBand);
                final Band band = targetProduct.addBand(targetBand.getName(), source.getDataType());
                band.setUnit(source.getUnit());
                band.setDescription(source.getDescription());
                band.setNoDataValueUsed(source.isNoDataValueUsed());
                band.setNoDataValue(source.getNoDataValue());
                if (source.getFlagCoding() != null) {
                    ProductUtils.copyFlagCoding(source.getFlagCoding(), targetProduct);
                    band.setSampleCoding(targetProduct.getFlagCodingGroup().get(source.getFlagCoding().getName()));
                } else if (source.getIndexCoding() != null) {
                    if (!targetProduct.getIndexCodingGroup().contains(source.getIndexCoding().getName())) {
                        ProductUtils.copyIndexCoding(source.getIndexCoding(), targetProduct);
                    }
                    band.setSampleCoding(targetProduct.getIndexCodingGroup().get(source.getIndexCoding().getName()));
                }
                continue;
            }
            targetBand.setNoDataValueUsed(true);
            targetBand.setNoDataValue(sources.length == 1 && source.isNoDataValueUsed()
                    ? source.getGeophysicalNoDataValue() : Double.NaN);
        }

        ProductUtils.copyMetadata(sourceProduct, targetProduct);

        addGeoCoding();
        for (Band band : targetProduct.getBands()) {
            band.setGeoCoding(null); // addSelectedBands copied the source band's, of the source grid: use the scene's
        }
        ProductUtils.copyMasks(sourceProduct, targetProduct);
        if (targetProduct.getSceneGeoCoding() != null && sourceProduct.getSceneGeoCoding() != null) {
            ProductUtils.copyVectorData(sourceProduct, targetProduct);
        }

        updateTargetProductMetadata();
        setTileSize();
    }

    /** The largest source extent of a tile along an axis: a strong reduction reads the whole scene for one tile. */
    static final int MAX_SOURCE_TILE = 2048;

    private void setTileSize() {
        final int width = (int) Math.max(1, Math.min(512, Math.floor(MAX_SOURCE_TILE / stepRange)));
        final int height = (int) Math.max(1, Math.min(512, Math.floor(MAX_SOURCE_TILE / stepAzimuth)));
        targetProduct.setPreferredTileSize(Math.min(width, targetImageWidth), Math.min(height, targetImageHeight));
    }

    /**
     * The tie-point grids of the source sampled at the given source positions, without a geocoding.
     */
    static void resampleTiePointGrids(final Product sourceProduct, final Product targetProduct,
                                      final int gridWidth, final int gridHeight,
                                      final double subSamplingX, final double subSamplingY,
                                      final PixelPos[] positions) {
        for (TiePointGrid tpg : sourceProduct.getTiePointGrids()) {
            final float[] values = new float[gridWidth * gridHeight];
            for (int k = 0; k < positions.length; k++) {
                values[k] = (float) tpg.getPixelDouble(positions[k].x, positions[k].y);
            }
            final TiePointGrid grid = new TiePointGrid(tpg.getName(), gridWidth, gridHeight, 0, 0,
                    subSamplingX, subSamplingY, values, tpg.getDiscontinuity());
            grid.setUnit(tpg.getUnit());
            grid.setDescription(tpg.getDescription());
            if (targetProduct.containsTiePointGrid(tpg.getName())) {
                targetProduct.removeTiePointGrid(targetProduct.getTiePointGrid(tpg.getName()));
            }
            targetProduct.addTiePointGrid(grid);
        }
    }

    /**
     * Target pixel corner (x, y) is source position (x * stepRange, y * stepAzimuth): the output pixels are evenly
     * spaced over the source. A map projection is scaled by the steps; otherwise the tie-point grids, and a tie-point
     * geocoding, are sampled there.
     */
    private void addGeoCoding() throws Exception {
        final int gridWidth = 11;
        final int gridHeight = 11;
        final double subSamplingX = targetImageWidth / (gridWidth - 1.0);
        final double subSamplingY = targetImageHeight / (gridHeight - 1.0);
        final PixelPos[] newTiePointPos = new PixelPos[gridWidth * gridHeight];
        int k = 0;
        for (int j = 0; j < gridHeight; j++) {
            for (int i = 0; i < gridWidth; i++) {
                newTiePointPos[k++] = new PixelPos(i * subSamplingX * stepRange, j * subSamplingY * stepAzimuth);
            }
        }
        // the grids (incidence angle, slant range time, ...) are kept whatever the geocoding
        resampleTiePointGrids(sourceProduct, targetProduct, gridWidth, gridHeight, subSamplingX, subSamplingY,
                newTiePointPos);

        final GeoCoding sourceGeoCoding = sourceProduct.getSceneGeoCoding();
        if (sourceGeoCoding instanceof CrsGeoCoding) {
            final AffineTransform imageToMap = new AffineTransform(
                    (AffineTransform) sourceGeoCoding.getImageToMapTransform());
            imageToMap.scale(stepRange, stepAzimuth);
            targetProduct.setSceneGeoCoding(new CrsGeoCoding(sourceGeoCoding.getMapCRS(),
                    new Rectangle(targetImageWidth, targetImageHeight), imageToMap));
            return;
        }

        final boolean hasLatLonGrids = sourceProduct.getTiePointGrid(OperatorUtils.TPG_LATITUDE) != null
                && sourceProduct.getTiePointGrid(OperatorUtils.TPG_LONGITUDE) != null;
        if (sourceGeoCoding == null && !hasLatLonGrids) {
            getLogger().warning("Undersample: " + sourceProduct.getName() + " has no geocoding; neither has the output");
            return;
        }
        OperatorUtils.createNewTiePointGridsAndGeoCoding(sourceProduct, targetProduct, gridWidth, gridHeight,
                subSamplingX, subSamplingY, newTiePointPos);
        copyGridUnits(sourceProduct, targetProduct);
    }

    /** createNewTiePointGridsAndGeoCoding makes new grids without the units and descriptions. */
    static void copyGridUnits(final Product sourceProduct, final Product targetProduct) {
        for (TiePointGrid grid : targetProduct.getTiePointGrids()) {
            final TiePointGrid source = sourceProduct.getTiePointGrid(grid.getName());
            if (source != null) {
                grid.setUnit(source.getUnit());
                grid.setDescription(source.getDescription());
            }
        }
    }

    /**
     * The spacings and line interval follow the steps; the first output pixel is centred (step - 1) / 2 source pixels
     * from the first source pixel, so the first line time, the near range and the SRGR origin move by that much.
     */
    private void updateTargetProductMetadata() {

        final MetadataElement absTgt = AbstractMetadata.getAbstractedMetadata(targetProduct);
        if (absTgt == null || absRoot == null) {
            setProductTimes(null);
            return;
        }
        if (isKnown(srcRangeSpacing)) {
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.range_spacing, srcRangeSpacing * stepRange);
        }
        if (isKnown(srcAzimuthSpacing)) {
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.azimuth_spacing, srcAzimuthSpacing * stepAzimuth);
        }
        AbstractMetadata.setAttribute(absTgt, AbstractMetadata.num_samples_per_line, targetImageWidth);
        AbstractMetadata.setAttribute(absTgt, AbstractMetadata.num_output_lines, targetImageHeight);

        final double offsetX = (stepRange - 1) / 2.0, offsetY = (stepAzimuth - 1) / 2.0;

        final double lineTimeInterval = absRoot.getAttributeDouble(AbstractMetadata.line_time_interval,
                AbstractMetadata.NO_METADATA);
        if (lineTimeInterval != AbstractMetadata.NO_METADATA && lineTimeInterval != 0) {
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.line_time_interval, lineTimeInterval * stepAzimuth);
        }
        final ProductData.UTC first = absRoot.getAttributeUTC(AbstractMetadata.first_line_time, null);
        final ProductData.UTC last = absRoot.getAttributeUTC(AbstractMetadata.last_line_time, null);
        // per line from the times when both are known: time may run backwards down the image
        final double dayPerLine = isKnown(first) && isKnown(last) && sourceImageHeight > 1 && last.getMJD() != first.getMJD()
                ? (last.getMJD() - first.getMJD()) / (sourceImageHeight - 1)
                : lineTimeInterval != AbstractMetadata.NO_METADATA ? lineTimeInterval / Constants.secondsInDay : Double.NaN;
        if (isKnown(first) && Double.isFinite(dayPerLine)) {
            final double firstMjd = first.getMJD() + offsetY * dayPerLine;
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.first_line_time, new ProductData.UTC(firstMjd));
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.last_line_time,
                    new ProductData.UTC(firstMjd + (targetImageHeight - 1) * stepAzimuth * dayPerLine));
        }
        setProductTimes(absTgt);

        // the near-range pixel is (step - 1) / 2 source pixels in, at either side
        final double rangeShift = isKnown(srcRangeSpacing) ? offsetX * srcRangeSpacing : Double.NaN;
        final boolean srgr = absRoot.getAttributeInt(AbstractMetadata.srgr_flag, 0) != 0;
        final double near = absRoot.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel,
                AbstractMetadata.NO_METADATA);
        if (!srgr && near != AbstractMetadata.NO_METADATA && Double.isFinite(rangeShift)) {
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.slant_range_to_first_pixel, near + rangeShift);
        } else if (srgr && near != AbstractMetadata.NO_METADATA) {
            final TiePointGrid srt = targetProduct.getTiePointGrid(OperatorUtils.TPG_SLANT_RANGE_TIME);
            if (srt != null) {
                final double x = SARReader.isNearRangeOnLeftOf(sourceProduct) ? 0.5 : targetImageWidth - 0.5;
                AbstractMetadata.setAttribute(absTgt, AbstractMetadata.slant_range_to_first_pixel,
                        srt.getPixelDouble(x, 0.5) / 1e9 * Constants.halfLightSpeed);
            }
        }
        final MetadataElement srgrCoefficients = absTgt.getElement(AbstractMetadata.srgr_coefficients);
        if (srgrCoefficients != null && Double.isFinite(rangeShift)) {
            for (MetadataElement srgrList : srgrCoefficients.getElements()) {
                final double origin = srgrList.getAttributeDouble(AbstractMetadata.ground_range_origin, 0);
                srgrList.setAttributeDouble(AbstractMetadata.ground_range_origin, origin + rangeShift);
            }
        }

        setCorners(absTgt);
    }

    private void setProductTimes(final MetadataElement absTgt) {
        final ProductData.UTC first = absTgt == null ? null : absTgt.getAttributeUTC(AbstractMetadata.first_line_time, null);
        final ProductData.UTC last = absTgt == null ? null : absTgt.getAttributeUTC(AbstractMetadata.last_line_time, null);
        targetProduct.setStartTime(isKnown(first) ? first : sourceProduct.getStartTime());
        targetProduct.setEndTime(isKnown(last) ? last : sourceProduct.getEndTime());
    }

    private void setCorners(final MetadataElement abs) {
        final GeoCoding geoCoding = targetProduct.getSceneGeoCoding();
        if (geoCoding == null) {
            return;
        }
        final boolean nearOnLeft = SARReader.isNearRangeOnLeftOf(sourceProduct);
        final double left = 0.5, right = targetImageWidth - 0.5, bottom = targetImageHeight - 0.5;
        final double nearX = nearOnLeft ? left : right, farX = nearOnLeft ? right : left;
        setCorner(abs, geoCoding, nearX, 0.5, AbstractMetadata.first_near_lat, AbstractMetadata.first_near_long);
        setCorner(abs, geoCoding, farX, 0.5, AbstractMetadata.first_far_lat, AbstractMetadata.first_far_long);
        setCorner(abs, geoCoding, nearX, bottom, AbstractMetadata.last_near_lat, AbstractMetadata.last_near_long);
        setCorner(abs, geoCoding, farX, bottom, AbstractMetadata.last_far_lat, AbstractMetadata.last_far_long);
    }

    private static void setCorner(final MetadataElement abs, final GeoCoding geoCoding, final double x, final double y,
                                  final String latName, final String lonName) {
        if (abs.containsAttribute(latName) && abs.containsAttribute(lonName)) {
            final GeoPos pos = geoCoding.getGeoPos(new PixelPos(x, y), null);
            if (pos.isValid()) {
                AbstractMetadata.setAttribute(abs, latName, pos.lat);
                AbstractMetadata.setAttribute(abs, lonName, pos.lon);
            }
        }
    }

    @Override
    public void computeTile(Band targetBand, Tile targetTile, ProgressMonitor pm) throws OperatorException {

        try {
            switch (method) {
                case SUB_SAMPLING:
                    computeTileUsingSubSampling(targetBand, targetTile, pm);
                    break;
                case KERNEL_FILTERING:
                    computeTileUsingKernelFiltering(targetBand, targetTile);
                    break;
                default:
                    throw new OperatorException("Unknown undersampling method: " + method);
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    private void computeTileUsingSubSampling(Band targetBand, Tile targetTile, ProgressMonitor pm) {

        final ProductData destBuffer = targetTile.getRawSamples();
        final Rectangle rectangle = targetTile.getRectangle();
        try {
            subsetReader.readBandRasterData(targetBand,
                    rectangle.x,
                    rectangle.y,
                    rectangle.width,
                    rectangle.height,
                    destBuffer, pm);
            targetTile.setRawSamples(destBuffer);
        } catch (IOException e) {
            throw new OperatorException(e);
        }
    }

    /**
     * The source pixels under the window of each output pixel along one axis, and how much of each the window
     * covers. Output pixel t is centred at source position (t + 0.5) * step; the window is size pixels wide around
     * it, cut at the image's edges.
     */
    static final class Window {
        final int[] first;       // first source pixel of each output pixel
        final double[][] weight; // the part of each source pixel from first on that the window covers
        final int[] centre;      // the source pixel at the centre

        Window(final int t0, final int count, final double step, final int size, final int sourceSize) {
            first = new int[count];
            weight = new double[count][];
            centre = new int[count];
            for (int t = 0; t < count; t++) {
                final double c = (t0 + t + 0.5) * step;
                final double lo = Math.max(0, c - size / 2.0), hi = Math.min(sourceSize, c + size / 2.0);
                final int a = (int) Math.floor(lo), b = Math.min(sourceSize, (int) Math.ceil(hi));
                first[t] = a;
                weight[t] = new double[Math.max(0, b - a)];
                for (int i = a; i < b; i++) {
                    weight[t][i - a] = Math.min(hi, i + 1) - Math.max(lo, i);
                }
                centre[t] = Math.min(sourceSize - 1, Math.max(0, (int) Math.floor(c)));
            }
        }

        int start() {
            int start = Integer.MAX_VALUE;
            for (int t = 0; t < first.length; t++) {
                start = Math.min(start, Math.min(first[t], centre[t]));
            }
            return start;
        }

        int end() {
            int end = 0;
            for (int t = 0; t < first.length; t++) {
                end = Math.max(end, Math.max(first[t] + weight[t].length, centre[t] + 1));
            }
            return end;
        }
    }

    private enum Kind {MEAN, DB, PHASE, CENTRE}

    private void computeTileUsingKernelFiltering(Band targetBand, Tile targetTile) {

        final Rectangle tr = targetTile.getRectangle();
        final Window wx = new Window(tr.x, tr.width, stepRange, filterWidth, sourceImageWidth);
        final Window wy = new Window(tr.y, tr.height, stepAzimuth, filterHeight, sourceImageHeight);
        final Rectangle sr = new Rectangle(wx.start(), wy.start(), wx.end() - wx.start(), wy.end() - wy.start());

        final String[] srcBandNames = targetBandNameToSourceBandName.get(targetBand.getName());
        final Band sourceBand1 = sourceProduct.getBand(srcBandNames[0]);
        final boolean pair = srcBandNames.length == 2;
        final Samples samples1 = Samples.read(getSourceTile(sourceBand1, sr), sourceBand1, !pair);
        final double[] values = samples1.values;
        final boolean[] valid = samples1.valid;
        final Kind kind;
        if (pair) {
            kind = Kind.MEAN;
            final Band sourceBand2 = sourceProduct.getBand(srcBandNames[1]);
            final Samples samples2 = Samples.read(getSourceTile(sourceBand2, sr), sourceBand2, false);
            final double[] q = samples2.values;
            for (int i = 0; i < values.length; i++) {
                // complex no-data is both parts at no-data: an int16 SLC has many samples with one part 0
                valid[i] &= samples2.valid[i] && !(samples1.noData[i] && (samples2.noData[i] || !sourceBand2.isNoDataValueUsed()));
                values[i] = values[i] * values[i] + q[i] * q[i];
            }
        } else {
            final Unit.UnitType unit = Unit.getUnitType(sourceBand1);
            if (sourceBand1.getSampleCoding() != null || unit == Unit.UnitType.CLASS || unit == Unit.UnitType.BIT) {
                kind = Kind.CENTRE;
            } else if (unit == Unit.UnitType.PHASE) {
                kind = Kind.PHASE;
            } else if (unit == Unit.UnitType.INTENSITY_DB || unit == Unit.UnitType.AMPLITUDE_DB) {
                kind = Kind.DB;
                for (int i = 0; i < values.length; i++) {
                    values[i] = Math.pow(10, values[i] / 10.0); // dB to linear, once per source pixel
                }
            } else {
                kind = Kind.MEAN;
            }
        }

        final double targetNoData = targetBand.getNoDataValue();
        final int stride = sr.width;
        for (int t = 0; t < tr.height; t++) {
            final int y0 = wy.first[t] - sr.y;
            final double[] weightY = wy.weight[t];
            for (int s = 0; s < tr.width; s++) {
                final int x0 = wx.first[s] - sr.x;
                final double[] weightX = wx.weight[s];
                final double value;
                if (kind == Kind.CENTRE) {
                    final int i = (wy.centre[t] - sr.y) * stride + wx.centre[s] - sr.x;
                    value = valid[i] ? values[i] : targetNoData;
                } else {
                    double sum = 0, sumSin = 0, weights = 0;
                    for (int y = 0; y < weightY.length; y++) {
                        final int row = (y0 + y) * stride + x0;
                        for (int x = 0; x < weightX.length; x++) {
                            final int i = row + x;
                            if (valid[i]) {
                                final double w = weightY[y] * weightX[x];
                                if (kind == Kind.PHASE) {
                                    sum += w * Math.cos(values[i]);
                                    sumSin += w * Math.sin(values[i]);
                                } else {
                                    sum += w * values[i];
                                }
                                weights += w;
                            }
                        }
                    }
                    if (weights == 0) {
                        value = targetNoData;
                    } else if (kind == Kind.PHASE) {
                        value = Math.atan2(sumSin, sum);
                    } else if (kind == Kind.DB) {
                        value = 10.0 * Math.log10(sum / weights); // linear to dB
                    } else {
                        value = sum / weights;
                    }
                }
                targetTile.setSample(tr.x + s, tr.y + t, value);
            }
        }
    }

    /**
     * Set undersampling method. The function is for unit test only.
     *
     * @param samplingMethod The undersampling method.
     */
    public void setUndersamplingMethod(String samplingMethod) {
        method = samplingMethod;
    }

    /**
     * Set sub-sampling rate for both x and y. The function is for unit test only.
     *
     * @param subSamplingRateX The sub-sampling rate for x.
     * @param subSamplingRateY The sub-sampling rate for y.
     */
    public void setSubSamplingRate(int subSamplingRateX, int subSamplingRateY) {

        subSamplingX = subSamplingRateX;
        subSamplingY = subSamplingRateY;
    }

    /**
     * Set filter size. The function is for unit test only.
     *
     * @param size The filter size.
     */
    public void setFilterSize(String size) {
        filterSize = size;
    }

    /**
     * Set the output image dimension. The function is for unit test only.
     *
     * @param numRows The number of rows.
     * @param numCols The number of columns.
     */
    public void setOutputImageSize(int numRows, int numCols) {
        targetImageHeight = numRows;
        targetImageWidth = numCols;
    }

    /**
     * Set the output image method. The function is for unit test only.
     *
     * @param method The output image method.
     */
    public void setOutputImageBy(String method) {
        outputImageBy = method;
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
            super(UndersamplingOp.class);
        }
    }
}
