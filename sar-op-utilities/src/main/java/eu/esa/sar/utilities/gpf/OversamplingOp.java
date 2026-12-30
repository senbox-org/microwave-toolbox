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
import edu.emory.mathcs.jtransforms.fft.DoubleFFT_1D;
import eu.esa.sar.commons.io.SARReader;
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
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Oversamples an image by zero padding its spectrum.
 * <p>
 * Each axis is oversampled by a ratio q / p of small whole numbers: target sample t is at source sample position
 * t * p / q, so target sample 0 is source sample 0 and every q-th target sample is a source sample, unchanged. The
 * image is transformed in blocks fixed on the target grid, {@value #BLOCK} target samples or so, each with a margin
 * of at least {@value #MARGIN} source samples, mirrored beyond the image edges: the output does not depend on the
 * tiling. Within about {@value #MARGIN} source samples of a block's edge the interpolation is approximate.
 * <p>
 * A complex SLC pair is oversampled in azimuth around its Doppler centroid, from the abstracted
 * Doppler_Centroid_Coefficients, column by column, and then in range; PolSAR matrix elements and interferograms
 * are base band, oversampled around zero. Real bands are oversampled around zero frequency and keep the real part;
 * dB bands are oversampled as linear values; phase, class, flag and unitless integer bands take the nearest source
 * sample. A target sample whose nearest source sample is no-data is no-data. TOPS, spotlight and ScanSAR SLC are
 * refused when oversampled in azimuth: their Doppler centroid moves along azimuth.
 */
@OperatorMetadata(alias = "Oversample",
        category = "Radar/SAR Utilities/Resampling",
        authors = "Jun Lu, Luis Veci",
        version = "1.0",
        copyright = "Copyright (C) 2015 by Array Systems Computing Inc.",
        description = "Oversample the dataset")
public class OversamplingOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "The list of source bands.", alias = "sourceBands",
            rasterDataNodeType = Band.class, label = "Source Bands")
    private String[] sourceBandNames;

    @Parameter(valueSet = {UndersamplingOp.IMAGE_SIZE, UndersamplingOp.RATIO, UndersamplingOp.PIXEL_SPACING},
            defaultValue = UndersamplingOp.RATIO, label = "Output Image By:")
    private String outputImageBy = UndersamplingOp.RATIO;

    @Parameter(description = "The row dimension of the output image", defaultValue = "1000", label = "Output Image Rows")
    private int targetImageHeight = 1000;
    @Parameter(description = "The col dimension of the output image", defaultValue = "1000", label = "Output Image Columns")
    private int targetImageWidth = 1000;

    @Parameter(description = "The width ratio of the output/input images", defaultValue = "2.0", label = "Width Ratio")
    private float widthRatio = 2.0f;
    @Parameter(description = "The height ratio of the output/input images", defaultValue = "2.0", label = "Height Ratio")
    private float heightRatio = 2.0f;

    @Parameter(description = "The range pixel spacing", defaultValue = "12.5", label = "Range Spacing")
    private float rangeSpacing = 12.5f;
    @Parameter(description = "The azimuth pixel spacing", defaultValue = "12.5", label = "Azimuth Spacing")
    private float azimuthSpacing = 12.5f;

    @Parameter(description = "use PRF as azimuth tile size and range line as range tile size", defaultValue = "false",
            label = "Use PRF Tile Size")
    private boolean usePRFTileSize = false;

    /** The largest ratio on an axis: memory and time grow with the square of the ratio. */
    public static final int MAX_RATIO = 16;
    /** The largest denominator of a ratio. */
    static final int MAX_DENOMINATOR = 64;
    /** The source samples transformed beyond each side of a block, at least. */
    static final int MARGIN = 64;
    /** The target samples of a block along an axis, rounded up to a whole multiple of q. */
    static final int BLOCK = 256;
    /** The most target pixels of a PRF tile. */
    static final long MAX_TILE_PIXELS = 8L << 20;

    private MetadataElement abs; // root of the abstracted metadata

    private int sourceImageWidth;
    private int sourceImageHeight;

    private int px, qx, py, qy; // the ratios qx / px in range and qy / py in azimuth

    private double srcRangeSpacing; // NO_METADATA when unknown
    private double srcAzimuthSpacing;

    private double azimuthSamplingRate; // Hz, for complex data
    private double[] dopplerTimes;  // MJD of each Doppler estimate
    private double[][] dopplerFreq; // Hz, of each estimate at each range column
    private double firstLineMjd, dayPerLine;

    private final List<Job> jobs = new ArrayList<>();

    private static final String PRODUCT_SUFFIX = "_Ovr";

    private int blockX, blockY; // target samples per block

    private enum Kind {COMPLEX, REAL, DB, NEAREST}

    /** One target band, or a target i/q pair, and its sources. */
    private static final class Job {
        final Kind kind;
        final boolean baseband; // a complex pair whose azimuth spectrum is centred at zero
        final Band source1, source2;
        final Band target1, target2;

        Job(Kind kind, boolean baseband, Band source1, Band source2, Band target1, Band target2) {
            this.kind = kind;
            this.baseband = baseband;
            this.source1 = source1;
            this.source2 = source2;
            this.target1 = target1;
            this.target2 = target2;
        }
    }

    @Override
    public void initialize() throws OperatorException {

        try {
            final GeoCoding sourceGeoCoding = sourceProduct.getSceneGeoCoding();
            if (sourceGeoCoding instanceof CrsGeoCoding) {
                throw new OperatorException("Oversampling is not intended for map projected products");
            }

            sourceImageWidth = sourceProduct.getSceneRasterWidth();
            sourceImageHeight = sourceProduct.getSceneRasterHeight();

            abs = AbstractMetadata.getAbstractedMetadata(sourceProduct);
            srcRangeSpacing = abs.getAttributeDouble(AbstractMetadata.range_spacing, AbstractMetadata.NO_METADATA);
            srcAzimuthSpacing = abs.getAttributeDouble(AbstractMetadata.azimuth_spacing, AbstractMetadata.NO_METADATA);

            computeTargetImageSize();

            targetProduct = new Product(sourceProduct.getName() + PRODUCT_SUFFIX,
                    sourceProduct.getProductType(), targetImageWidth, targetImageHeight);
            addSelectedBands();

            ProductUtils.copyMetadata(sourceProduct, targetProduct);
            readLineTimes();
            if (py != qy && jobs.stream().anyMatch(j -> j.kind == Kind.COMPLEX && !j.baseband)) {
                prepareDoppler();
            }

            addGeoCoding();
            updateTargetProductMetadata();
            setTileSize();
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /**
     * Tiles of whole blocks, so that no block is transformed twice; with usePRFTileSize, a PRF's worth of lines over
     * as much of the width as {@link #MAX_TILE_PIXELS} allows.
     */
    private void setTileSize() {
        blockX = qx * ceilDiv(BLOCK, qx);
        blockY = qy * ceilDiv(BLOCK, qy);
        int width = blockX * 2, height = blockY * 2;
        if (usePRFTileSize) {
            final double prf = abs.getAttributeDouble(AbstractMetadata.pulse_repetition_frequency, 0);
            if (isKnown(prf)) {
                width = (int) Math.min(targetImageWidth, MAX_TILE_PIXELS / blockY);
                final int lines = ceilDiv((long) Math.min((int) Math.round(prf), sourceImageHeight) * qy, py);
                height = (int) Math.min(lines, Math.max(blockY, MAX_TILE_PIXELS / Math.max(1, width)));
            } else {
                getLogger().warning("Oversample: no PRF; the default tile size is used");
            }
        }
        width = Math.min(targetImageWidth, Math.max(blockX, width / blockX * blockX));
        height = Math.min(targetImageHeight, Math.max(blockY, height / blockY * blockY));
        targetProduct.setPreferredTileSize(width, height);
        if ((long) targetImageWidth * targetImageHeight > 1_000_000_000L) {
            getLogger().warning("Oversample: the output has " + targetImageWidth + " x " + targetImageHeight
                    + " pixels per band; some formats cannot hold that many");
        }
    }

    private static boolean isKnown(final double value) {
        return Double.isFinite(value) && value > 0 && value != AbstractMetadata.NO_METADATA;
    }

    private static int ceilDiv(final long a, final long b) {
        return (int) -Math.floorDiv(-a, b);
    }

    /**
     * The closest ratio q / p, p at most {@link #MAX_DENOMINATOR}, the smallest p of those as close.
     */
    static int[] rational(final double ratio) {
        int bestP = 1, bestQ = (int) Math.round(ratio);
        double bestError = Math.abs(bestQ - ratio);
        for (int p = 2; p <= MAX_DENOMINATOR && bestError > 1e-9; p++) {
            final int q = (int) Math.round(ratio * p);
            final double error = Math.abs((double) q / p - ratio);
            if (error < bestError - 1e-12) {
                bestP = p;
                bestQ = q;
                bestError = error;
            }
        }
        return new int[]{bestP, bestQ};
    }

    /**
     * Compute target image size from the ratios, which are made exact fractions.
     */
    private void computeTargetImageSize() throws OperatorException {

        final double rx, ry;
        switch (outputImageBy) {
            case UndersamplingOp.IMAGE_SIZE:
                if (targetImageHeight < sourceImageHeight || targetImageWidth < sourceImageWidth) {
                    throw new OperatorException("Output image size must not be smaller than the source image size "
                            + sourceImageWidth + " x " + sourceImageHeight);
                }
                rx = (double) targetImageWidth / sourceImageWidth;
                ry = (double) targetImageHeight / sourceImageHeight;
                break;
            case UndersamplingOp.RATIO:
                rx = widthRatio;
                ry = heightRatio;
                break;
            case UndersamplingOp.PIXEL_SPACING:
                if (!isKnown(srcRangeSpacing) || !isKnown(srcAzimuthSpacing)) {
                    throw new OperatorException("The source product has no range and azimuth spacing: choose the "
                            + "output by image size or ratio");
                }
                if (!(rangeSpacing > 0 && azimuthSpacing > 0 && Float.isFinite(rangeSpacing) && Float.isFinite(azimuthSpacing))
                        || rangeSpacing > srcRangeSpacing || azimuthSpacing > srcAzimuthSpacing) {
                    throw new OperatorException("The azimuth and range spacing must be positive and no greater than "
                            + "the source spacing " + srcRangeSpacing + " x " + srcAzimuthSpacing);
                }
                rx = srcRangeSpacing / rangeSpacing;
                ry = srcAzimuthSpacing / azimuthSpacing;
                break;
            default:
                throw new OperatorException("Please specify output image size, or row and column ratios, or pixel spacings");
        }
        if (!(rx >= 1 && ry >= 1 && rx <= MAX_RATIO && ry <= MAX_RATIO)) {
            throw new OperatorException("The width and height ratios must be within [1, " + MAX_RATIO + "]: "
                    + rx + ", " + ry);
        }

        final int[] x = rational(rx), y = rational(ry);
        px = x[0];
        qx = x[1];
        py = y[0];
        qy = y[1];
        final int width = ceilDiv((long) sourceImageWidth * qx, px);
        final int height = ceilDiv((long) sourceImageHeight * qy, py);
        if (UndersamplingOp.IMAGE_SIZE.equals(outputImageBy)
                && (width != targetImageWidth || height != targetImageHeight)) {
            getLogger().info("Oversample: the output is " + width + " x " + height + ", the ratios " + qx + "/" + px
                    + " and " + qy + "/" + py + ", nearest to " + targetImageWidth + " x " + targetImageHeight);
        }
        targetImageWidth = width;
        targetImageHeight = height;
    }

    private void addSelectedBands() {

        if (sourceBandNames != null) {
            for (String name : sourceBandNames) {
                if (sourceProduct.getBand(name) == null) {
                    throw new OperatorException("Source product does not contain a band named '" + name + "'");
                }
            }
        }
        final Band[] sourceBands = OperatorUtils.getSourceBands(sourceProduct, sourceBandNames, false);
        final int polsarData = abs.getAttributeInt(AbstractMetadata.polsarData, 0);
        final java.util.Set<Band> paired = new java.util.HashSet<>();

        for (int i = 0; i < sourceBands.length; i++) {
            final Band source = sourceBands[i];
            if (paired.contains(source)) {
                continue;
            }
            final String unit = source.getUnit() == null ? "" : source.getUnit();

            if (unit.contains(Unit.REAL)) {
                final Band partner = imaginaryOf(source, sourceBands, i);
                paired.add(partner);
                final Band targetBandI = addBand(source, ProductData.TYPE_FLOAT32);
                final Band targetBandQ = addBand(partner, ProductData.TYPE_FLOAT32);

                // don't create virtual intensity band if it is T3 etc.
                final String suffix = OperatorUtils.getSuffixFromBandName(source.getName());
                final String intensity = "Intensity" + (suffix == null ? "" : '_' + suffix);
                if (polsarData == 0 && !targetProduct.containsRasterDataNode(intensity)
                        && !contains(sourceBands, intensity)) {
                    ReaderUtils.createVirtualIntensityBand(targetProduct, targetBandI, targetBandQ,
                            suffix == null ? "" : '_' + suffix);
                }
                // PolSAR matrix elements and interferograms are products of two images: base band
                final boolean baseband = polsarData != 0 || source.getName().toLowerCase().contains("ifg");
                jobs.add(new Job(Kind.COMPLEX, baseband, source, partner, targetBandI, targetBandQ));
            } else if (unit.contains(Unit.IMAGINARY)) {
                throw new OperatorException("I and Q bands should be selected in pairs: " + source.getName()
                        + " has no real band");
            } else if (targetProduct.getBand(source.getName()) == null) {
                final Unit.UnitType type = Unit.getUnitType(source);
                final boolean integer = source.hasIntPixels() && source.getScalingFactor() == 1.0
                        && source.getScalingOffset() == 0.0 && !source.isLog10Scaled();
                if (source.getSampleCoding() != null || type == Unit.UnitType.CLASS || type == Unit.UnitType.BIT
                        || type == Unit.UnitType.PHASE || (integer && unit.isEmpty())) {
                    // the nearest value, in the source's type when that is an integer one
                    final Band target = addBand(source, integer ? source.getDataType() : ProductData.TYPE_FLOAT32);
                    if (integer) {
                        target.setNoDataValue(source.getNoDataValue());
                    }
                    if (source.getSampleCoding() != null && integer) {
                        copyCoding(source, target);
                    }
                    jobs.add(new Job(Kind.NEAREST, false, source, null, target, null));
                } else {
                    final Kind kind = type == Unit.UnitType.INTENSITY_DB || type == Unit.UnitType.AMPLITUDE_DB
                            ? Kind.DB : Kind.REAL;
                    jobs.add(new Job(kind, false, source, null, addBand(source, ProductData.TYPE_FLOAT32), null));
                }
            }
        }
        if (jobs.isEmpty()) {
            throw new OperatorException("No bands to oversample");
        }
    }

    private static boolean contains(final Band[] bands, final String name) {
        for (Band band : bands) {
            if (band.getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The imaginary band of a real one: the selected band named with q for i, or else the next selected band, when
     * it is imaginary and of the same polarisation and swath.
     */
    private static Band imaginaryOf(final Band real, final Band[] bands, final int index) {
        final String name = real.getName();
        if (name.startsWith("i")) {
            final String q = "q" + name.substring(1);
            for (Band band : bands) {
                if (band.getName().equals(q) && band.getUnit() != null && band.getUnit().contains(Unit.IMAGINARY)) {
                    return band;
                }
            }
        }
        if (name.endsWith("_real")) { // PolSAR matrix elements
            final String imag = name.substring(0, name.length() - "_real".length()) + "_imag";
            for (Band band : bands) {
                if (band.getName().equals(imag) && band.getUnit() != null && band.getUnit().contains(Unit.IMAGINARY)) {
                    return band;
                }
            }
        }
        final Band next = index + 1 < bands.length ? bands[index + 1] : null;
        if (next != null && next.getUnit() != null && next.getUnit().contains(Unit.IMAGINARY)
                && java.util.Objects.equals(OperatorUtils.getSuffixFromBandName(name),
                OperatorUtils.getSuffixFromBandName(next.getName()))) {
            return next;
        }
        throw new OperatorException("I and Q bands should be selected in pairs: " + name + " has no imaginary band");
    }

    private Band addBand(final Band source, final int dataType) {
        final Band target = targetProduct.addBand(source.getName(), dataType);
        target.setUnit(source.getUnit());
        target.setDescription(source.getDescription());
        target.setNoDataValueUsed(source.isNoDataValueUsed());
        target.setNoDataValue(source.isNoDataValueUsed() ? source.getGeophysicalNoDataValue() : Double.NaN);
        return target;
    }

    private void copyCoding(final Band source, final Band target) {
        if (source.getFlagCoding() != null) {
            ProductUtils.copyFlagCoding(source.getFlagCoding(), targetProduct);
            target.setSampleCoding(targetProduct.getFlagCodingGroup().get(source.getFlagCoding().getName()));
        } else if (source.getIndexCoding() != null) {
            if (!targetProduct.getIndexCodingGroup().contains(source.getIndexCoding().getName())) {
                ProductUtils.copyIndexCoding(source.getIndexCoding(), targetProduct);
            }
            target.setSampleCoding(targetProduct.getIndexCodingGroup().get(source.getIndexCoding().getName()));
        }
    }

    private void readLineTimes() {
        final ProductData.UTC first = abs.getAttributeUTC(AbstractMetadata.first_line_time, null);
        final ProductData.UTC last = abs.getAttributeUTC(AbstractMetadata.last_line_time, null);
        final double lti = abs.getAttributeDouble(AbstractMetadata.line_time_interval, AbstractMetadata.NO_METADATA);
        final boolean firstKnown = first != null && first.getMJD() != AbstractMetadata.NO_METADATA_UTC.getMJD();
        final boolean lastKnown = last != null && last.getMJD() != AbstractMetadata.NO_METADATA_UTC.getMJD();
        firstLineMjd = firstKnown ? first.getMJD() : Double.NaN;
        // per line from the times when both are known: time may run backwards down the image
        dayPerLine = firstKnown && lastKnown && sourceImageHeight > 1 && last.getMJD() != first.getMJD()
                ? (last.getMJD() - first.getMJD()) / (sourceImageHeight - 1)
                : isKnown(lti) ? lti / Constants.secondsInDay : Double.NaN;
    }

    /**
     * The Doppler centroid of each estimate at each range column, from the abstracted coefficients: a polynomial in
     * the two-way slant range time from the estimate's reference time. Without them the centroid is taken as zero.
     */
    private void prepareDoppler() {
        if (isTOPSMode(abs)) {
            throw new OperatorException("TOPS SLC cannot be oversampled in azimuth here: its azimuth spectrum moves "
                    + "along each burst; oversample in range only (height ratio 1)");
        }
        if (isSteeredMode(abs)) {
            throw new OperatorException("Spotlight and ScanSAR SLC (" + abs.getAttributeString(AbstractMetadata.ACQUISITION_MODE)
                    + ") cannot be oversampled in azimuth here: the Doppler centroid moves along azimuth; "
                    + "oversample in range only (height ratio 1)");
        }
        final double lti = abs.getAttributeDouble(AbstractMetadata.line_time_interval, AbstractMetadata.NO_METADATA);
        final double prf = abs.getAttributeDouble(AbstractMetadata.pulse_repetition_frequency, AbstractMetadata.NO_METADATA);
        azimuthSamplingRate = isKnown(lti) ? 1.0 / lti : prf;
        if (!isKnown(azimuthSamplingRate)) {
            throw new OperatorException("Complex data needs the line time interval or the PRF to oversample in azimuth");
        }

        final AbstractMetadata.DopplerCentroidCoefficientList[] estimates = AbstractMetadata.getDopplerCentroidCoefficients(abs);
        final List<AbstractMetadata.DopplerCentroidCoefficientList> usable = new ArrayList<>();
        for (AbstractMetadata.DopplerCentroidCoefficientList estimate : estimates) {
            if (estimate.coefficients != null && estimate.coefficients.length > 0) {
                usable.add(estimate);
            }
        }
        if (usable.isEmpty()) {
            getLogger().warning("Oversample: " + sourceProduct.getName() + " has no Doppler centroid coefficients; "
                    + "the azimuth spectrum is taken as centred at zero");
            dopplerTimes = new double[]{0};
            dopplerFreq = new double[][]{new double[sourceImageWidth]};
            return;
        }

        final double[] slantRangeTime = slantRangeTimes(); // s, two-way, per column
        double nearTime = Double.MAX_VALUE;
        for (double t : slantRangeTime) {
            nearTime = Math.min(nearTime, t);
        }
        dopplerTimes = new double[usable.size()];
        dopplerFreq = new double[usable.size()][sourceImageWidth];
        for (int k = 0; k < usable.size(); k++) {
            final AbstractMetadata.DopplerCentroidCoefficientList estimate = usable.get(k);
            dopplerTimes[k] = estimate.timeMJD;
            // a reference of 0 (CEOS, ICEYE, KOMPSAT-5) means the first range sample, as in GSLCGeocodingOp: at the
            // absolute range time the polynomial gives tens of kHz
            final double t0 = estimate.slant_range_time == 0 ? nearTime
                    : estimate.slant_range_time * Constants.oneBillionth; // ns to s
            for (int c = 0; c < sourceImageWidth; c++) {
                final double dt = slantRangeTime[c] - t0;
                double fdc = 0, power = 1;
                for (double coefficient : estimate.coefficients) {
                    fdc += coefficient * power;
                    power *= dt;
                }
                dopplerFreq[k][c] = fdc;
            }
        }
    }

    static boolean isTOPSMode(final MetadataElement absRoot) {
        final String mission = absRoot.getAttributeString(AbstractMetadata.MISSION, "");
        final String mode = absRoot.getAttributeString(AbstractMetadata.ACQUISITION_MODE, "");
        // SAOCOM writes TOPSARNarrow / TOPSARWide
        return (mission.startsWith("SENTINEL-1") && (mode.equals("IW") || mode.equals("EW"))) || mode.startsWith("TOPS");
    }

    /** Azimuth-steered or burst modes, by their abstracted acquisition mode. */
    static boolean isSteeredMode(final MetadataElement absRoot) {
        final String mode = absRoot.getAttributeString(AbstractMetadata.ACQUISITION_MODE, "").trim();
        final String lower = mode.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("spot") || lower.contains("scan") || lower.contains("staring")
                || mode.equals("SL") || mode.equals("HS") || mode.equals("ST") || mode.equals("SC")
                || mode.equals("SP") || mode.equals("SPOT");
    }

    private double[] slantRangeTimes() {
        final double[] times = new double[sourceImageWidth];
        final TiePointGrid grid = sourceProduct.getTiePointGrid(OperatorUtils.TPG_SLANT_RANGE_TIME);
        if (grid != null) {
            for (int c = 0; c < sourceImageWidth; c++) {
                times[c] = grid.getPixelDouble(c + 0.5, sourceImageHeight / 2.0) * Constants.oneBillionth;
            }
            return times;
        }
        final double near = abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel, AbstractMetadata.NO_METADATA);
        if (!isKnown(near) || !isKnown(srcRangeSpacing)) {
            throw new OperatorException("Complex data needs the slant range time to compute the Doppler centroid");
        }
        final boolean nearOnLeft = SARReader.isNearRangeOnLeftOf(sourceProduct);
        for (int c = 0; c < sourceImageWidth; c++) {
            final int fromNear = nearOnLeft ? c : sourceImageWidth - 1 - c;
            times[c] = (near + fromNear * srcRangeSpacing) / Constants.halfLightSpeed;
        }
        return times;
    }

    /** The Doppler estimate nearest in time to the given source line. */
    private double[] dopplerAt(final double line) {
        int best = 0;
        if (dopplerTimes.length > 1 && Double.isFinite(firstLineMjd) && Double.isFinite(dayPerLine)) {
            final double mjd = firstLineMjd + line * dayPerLine;
            for (int k = 1; k < dopplerTimes.length; k++) {
                if (Math.abs(dopplerTimes[k] - mjd) < Math.abs(dopplerTimes[best] - mjd)) {
                    best = k;
                }
            }
        }
        return dopplerFreq[best];
    }

    /**
     * Target pixel centre X is at source image coordinate (X - 0.5) * p / q + 0.5: target sample 0 is source
     * sample 0. The tie-point grids, and a tie-point geocoding, are sampled there.
     */
    private void addGeoCoding() {
        final boolean hasLatLonGrids = sourceProduct.getTiePointGrid(OperatorUtils.TPG_LATITUDE) != null
                && sourceProduct.getTiePointGrid(OperatorUtils.TPG_LONGITUDE) != null;
        final int gridWidth = 11;
        final int gridHeight = 11;
        final double subSamplingX = targetImageWidth / (gridWidth - 1.0);
        final double subSamplingY = targetImageHeight / (gridHeight - 1.0);
        final PixelPos[] newTiePointPos = new PixelPos[gridWidth * gridHeight];

        int k = 0;
        for (int j = 0; j < gridHeight; j++) {
            final double y = (j * subSamplingY - 0.5) * py / qy + 0.5;
            for (int i = 0; i < gridWidth; i++) {
                newTiePointPos[k++] = new PixelPos((i * subSamplingX - 0.5) * px / qx + 0.5, y);
            }
        }
        if (sourceProduct.getSceneGeoCoding() == null && !hasLatLonGrids) {
            getLogger().warning("Oversample: " + sourceProduct.getName() + " has no geocoding; neither has the output");
            UndersamplingOp.resampleTiePointGrids(sourceProduct, targetProduct, gridWidth, gridHeight,
                    subSamplingX, subSamplingY, newTiePointPos);
            return;
        }
        OperatorUtils.createNewTiePointGridsAndGeoCoding(sourceProduct, targetProduct, gridWidth, gridHeight,
                subSamplingX, subSamplingY, newTiePointPos);
        UndersamplingOp.copyGridUnits(sourceProduct, targetProduct);
    }

    private void updateTargetProductMetadata() {

        final MetadataElement absTgt = AbstractMetadata.getAbstractedMetadata(targetProduct);
        final double stepX = (double) px / qx, stepY = (double) py / qy;
        if (isKnown(srcRangeSpacing)) {
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.range_spacing, srcRangeSpacing * stepX);
        }
        if (isKnown(srcAzimuthSpacing)) {
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.azimuth_spacing, srcAzimuthSpacing * stepY);
        }
        AbstractMetadata.setAttribute(absTgt, AbstractMetadata.num_samples_per_line, targetImageWidth);
        AbstractMetadata.setAttribute(absTgt, AbstractMetadata.num_output_lines, targetImageHeight);

        final double lti = abs.getAttributeDouble(AbstractMetadata.line_time_interval, AbstractMetadata.NO_METADATA);
        if (isKnown(lti)) {
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.line_time_interval, lti * stepY);
        }
        final double samplingRate = abs.getAttributeDouble(AbstractMetadata.range_sampling_rate, AbstractMetadata.NO_METADATA);
        if (isKnown(samplingRate)) {
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.range_sampling_rate, samplingRate / stepX);
        }
        // near range on the right: the last target column is ((W' - 1) p / q - (W - 1)) source columns beyond
        if (!SARReader.isNearRangeOnLeftOf(sourceProduct)) {
            final double shift = (targetImageWidth - 1) * stepX - (sourceImageWidth - 1);
            final double near = abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel, AbstractMetadata.NO_METADATA);
            final boolean srgr = abs.getAttributeInt(AbstractMetadata.srgr_flag, 0) != 0;
            final TiePointGrid srt = targetProduct.getTiePointGrid(OperatorUtils.TPG_SLANT_RANGE_TIME);
            if (isKnown(near) && srgr && srt != null) {
                AbstractMetadata.setAttribute(absTgt, AbstractMetadata.slant_range_to_first_pixel,
                        srt.getPixelDouble(targetImageWidth - 0.5, 0.5) / 1e9 * Constants.halfLightSpeed);
            } else if (isKnown(near) && !srgr && isKnown(srcRangeSpacing)) {
                AbstractMetadata.setAttribute(absTgt, AbstractMetadata.slant_range_to_first_pixel,
                        near + shift * srcRangeSpacing);
            }
        }
        // the first line is the source's first line; the last is (H' - 1) target lines on
        if (Double.isFinite(firstLineMjd) && Double.isFinite(dayPerLine)) {
            final ProductData.UTC last = new ProductData.UTC(firstLineMjd + (targetImageHeight - 1) * stepY * dayPerLine);
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.last_line_time, last);
            targetProduct.setStartTime(new ProductData.UTC(firstLineMjd));
            targetProduct.setEndTime(last);
        } else {
            targetProduct.setStartTime(sourceProduct.getStartTime());
            targetProduct.setEndTime(sourceProduct.getEndTime());
        }
        setCorners(absTgt);
    }

    private void setCorners(final MetadataElement absTgt) {
        final GeoCoding geoCoding = targetProduct.getSceneGeoCoding();
        if (geoCoding == null) {
            return;
        }
        final boolean nearOnLeft = SARReader.isNearRangeOnLeftOf(sourceProduct);
        final double left = 0.5, right = targetImageWidth - 0.5, bottom = targetImageHeight - 0.5;
        final double nearX = nearOnLeft ? left : right, farX = nearOnLeft ? right : left;
        setCorner(absTgt, geoCoding, nearX, 0.5, AbstractMetadata.first_near_lat, AbstractMetadata.first_near_long);
        setCorner(absTgt, geoCoding, farX, 0.5, AbstractMetadata.first_far_lat, AbstractMetadata.first_far_long);
        setCorner(absTgt, geoCoding, nearX, bottom, AbstractMetadata.last_near_lat, AbstractMetadata.last_near_long);
        setCorner(absTgt, geoCoding, farX, bottom, AbstractMetadata.last_far_lat, AbstractMetadata.last_far_long);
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
    public void computeTileStack(Map<Band, Tile> targetTileMap, Rectangle targetRectangle, ProgressMonitor pm)
            throws OperatorException {

        try {
            for (Job job : jobs) {
                if (pm.isCanceled()) {
                    return;
                }
                final Tile tile1 = targetTileMap.get(job.target1);
                if (tile1 == null) {
                    continue;
                }
                final Tile tile2 = job.target2 == null ? null : targetTileMap.get(job.target2);
                // the blocks are fixed on the target grid: a tile computes the parts of those it covers
                final int bx0 = targetRectangle.x / blockX, bx1 = (targetRectangle.x + targetRectangle.width - 1) / blockX;
                final int by0 = targetRectangle.y / blockY, by1 = (targetRectangle.y + targetRectangle.height - 1) / blockY;
                for (int by = by0; by <= by1; by++) {
                    for (int bx = bx0; bx <= bx1; bx++) {
                        final Rectangle block = new Rectangle(bx * blockX, by * blockY,
                                Math.min(blockX, targetImageWidth - bx * blockX),
                                Math.min(blockY, targetImageHeight - by * blockY));
                        computeJob(job, tile1, tile2, block.intersection(targetRectangle), block);
                    }
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    /** One axis of a tile: the aligned block of source samples it is transformed from. */
    static final class Span {
        final int start;      // first source sample of the block, may be before the image
        final int length;     // source samples, a multiple of p
        final int outLength;  // target samples, length * q / p
        final int outStart;   // target index of the block's first sample
        final int p, q;

        Span(final int t0, final int t1, final int p, final int q) {
            this.p = p;
            this.q = q;
            final int margin = p == q ? 0 : ceilDiv(MARGIN, p);
            final int b0 = Math.floorDiv(t0, q) - margin, b1 = ceilDiv(t1, q) + margin;
            start = b0 * p;
            length = (b1 - b0) * p;
            outLength = (b1 - b0) * q;
            outStart = b0 * q;
        }

        /** The source sample at block index i, mirrored at the image's edges. */
        int source(final int i, final int size) {
            int s = start + i;
            if (s < 0) {
                s = -s - 1;
            }
            if (s >= size) {
                s = 2 * size - s - 1;
            }
            return Math.max(0, Math.min(size - 1, s));
        }

        /** The block index of the source sample nearest target sample t. */
        int nearest(final int t) {
            return (int) Math.round((double) t * p / q) - start;
        }
    }

    /**
     * One block of a job; the samples of tr, a part of the block, are written.
     */
    private void computeJob(final Job job, final Tile tile1, final Tile tile2, final Rectangle tr, final Rectangle block) {
        final Span sx = new Span(block.x, block.x + block.width, px, qx);
        final Span sy = new Span(block.y, block.y + block.height, py, qy);

        final int nx = sx.length, ny = sy.length;
        final int[] colIndex = new int[nx];
        final int[] rowIndex = new int[ny];
        int minX = Integer.MAX_VALUE, maxX = 0, minY = Integer.MAX_VALUE, maxY = 0;
        for (int i = 0; i < nx; i++) {
            colIndex[i] = sx.source(i, sourceImageWidth);
            minX = Math.min(minX, colIndex[i]);
            maxX = Math.max(maxX, colIndex[i]);
        }
        for (int j = 0; j < ny; j++) {
            rowIndex[j] = sy.source(j, sourceImageHeight);
            minY = Math.min(minY, rowIndex[j]);
            maxY = Math.max(maxY, rowIndex[j]);
        }
        final Rectangle sr = new Rectangle(minX, minY, maxX - minX + 1, maxY - minY + 1);

        final Samples s1 = Samples.read(getSourceTile(job.source1, sr), job.source1, job.source2 == null);
        final Samples s2 = job.source2 == null ? null : Samples.read(getSourceTile(job.source2, sr), job.source2, false);
        final boolean noDataUsed2 = job.source2 != null && job.source2.isNoDataValueUsed();

        final double[][] re = new double[ny][nx];
        final double[][] im = new double[ny][nx];
        final boolean[][] valid = new boolean[ny][nx];
        for (int j = 0; j < ny; j++) {
            final int row = (rowIndex[j] - sr.y) * sr.width - sr.x;
            for (int i = 0; i < nx; i++) {
                final int k = row + colIndex[i];
                double a = s1.values[k];
                boolean ok = s1.valid[k];
                double b = 0;
                if (s2 != null) {
                    b = s2.values[k];
                    // complex no-data is both parts at no-data (ReaderUtils.noDataCondition): an int16 SLC has many
                    // samples with one part 0
                    ok &= s2.valid[k] && !(s1.noData[k] && (s2.noData[k] || !noDataUsed2));
                }
                if (job.kind == Kind.DB) {
                    a = Math.pow(10, a / 10.0);
                }
                valid[j][i] = ok;
                re[j][i] = ok ? a : 0;
                im[j][i] = ok ? b : 0;
            }
        }

        final double noDataOut = job.target1.getNoDataValue();
        if (job.kind == Kind.NEAREST) {
            for (int t = 0; t < tr.height; t++) {
                final int j = sy.nearest(tr.y + t);
                for (int s = 0; s < tr.width; s++) {
                    final int i = sx.nearest(tr.x + s);
                    tile1.setSample(tr.x + s, tr.y + t, valid[j][i] ? re[j][i] : noDataOut);
                }
            }
            return;
        }

        final boolean complex = job.kind == Kind.COMPLEX;

        // azimuth: each column around its Doppler centroid, keeping the rows of the tile
        final double[][] azRe = new double[tr.height][];
        final double[][] azIm = new double[tr.height][];
        if (sy.outLength == ny) {
            for (int t = 0; t < tr.height; t++) {
                final int j = tr.y + t - sy.outStart;
                azRe[t] = re[j];
                azIm[t] = im[j];
            }
        } else {
            for (int t = 0; t < tr.height; t++) {
                azRe[t] = new double[nx];
                azIm[t] = new double[nx];
            }
            final boolean doppler = complex && !job.baseband;
            final double[] fdc = doppler ? dopplerAt(sy.start + ny / 2.0) : null;
            final double[] column = new double[2 * ny];
            final double[] padded = new double[2 * sy.outLength];
            final DoubleFFT_1D forward = fft(ny), inverse = fft(sy.outLength);
            for (int i = 0; i < nx; i++) {
                for (int j = 0; j < ny; j++) {
                    column[2 * j] = re[j][i];
                    column[2 * j + 1] = im[j][i];
                }
                forward.complexForward(column);
                final double centre = doppler ? fdc[colIndex[i]] / azimuthSamplingRate * ny : 0;
                pad(column, ny, padded, sy.outLength, centre);
                inverse.complexInverse(padded, true);
                for (int t = 0; t < tr.height; t++) {
                    final int k = tr.y + t - sy.outStart;
                    azRe[t][i] = padded[2 * k];
                    azIm[t][i] = padded[2 * k + 1];
                }
            }
        }

        // range: each row around zero frequency
        final double scale = (double) sx.outLength / nx * sy.outLength / ny;
        final double[] row = new double[2 * nx];
        final double[] padded = new double[2 * sx.outLength];
        final DoubleFFT_1D forward = sx.outLength == nx ? null : fft(nx), inverse = sx.outLength == nx ? null : fft(sx.outLength);
        for (int t = 0; t < tr.height; t++) {
            final double[] outRow;
            if (forward == null) {
                for (int i = 0; i < nx; i++) {
                    padded[2 * i] = azRe[t][i];
                    padded[2 * i + 1] = azIm[t][i];
                }
                outRow = padded;
            } else {
                for (int i = 0; i < nx; i++) {
                    row[2 * i] = azRe[t][i];
                    row[2 * i + 1] = azIm[t][i];
                }
                forward.complexForward(row);
                pad(row, nx, padded, sx.outLength, 0);
                inverse.complexInverse(padded, true);
                outRow = padded;
            }
            final int y = tr.y + t;
            final int j = sy.nearest(y);
            for (int s = 0; s < tr.width; s++) {
                final int x = tr.x + s;
                final int k = x - sx.outStart;
                if (!valid[j][sx.nearest(x)]) {
                    tile1.setSample(x, y, noDataOut);
                    if (tile2 != null) {
                        tile2.setSample(x, y, job.target2.getNoDataValue());
                    }
                    continue;
                }
                final double a = outRow[2 * k] * scale;
                if (complex) {
                    tile1.setSample(x, y, a);
                    if (tile2 != null) {
                        tile2.setSample(x, y, outRow[2 * k + 1] * scale);
                    }
                } else if (job.kind == Kind.DB) {
                    tile1.setSample(x, y, a > 0 ? 10.0 * Math.log10(a) : noDataOut);
                } else {
                    tile1.setSample(x, y, a);
                }
            }
        }
    }

    /**
     * Zero padding: the n bins of the extended frequency range [centre - n/2, centre + n/2) go to the same
     * frequencies of an N-bin spectrum. At centre 0 and even n the Nyquist bin is split between +n/2 and -n/2, so
     * that a real signal stays real.
     */
    static void pad(final double[] in, final int n, final double[] out, final int outN, final double centre) {
        Arrays.fill(out, 0.0);
        final int j0 = (int) Math.ceil(centre - n / 2.0);
        for (int j = j0; j < j0 + n; j++) {
            final int src = Math.floorMod(j, n), dst = Math.floorMod(j, outN);
            out[2 * dst] = in[2 * src];
            out[2 * dst + 1] = in[2 * src + 1];
        }
        if (centre == 0 && n % 2 == 0 && outN > n) {
            final int nyquist = Math.floorMod(-n / 2, outN), mirror = n / 2;
            out[2 * nyquist] *= 0.5;
            out[2 * nyquist + 1] *= 0.5;
            out[2 * mirror] = out[2 * nyquist];
            out[2 * mirror + 1] = out[2 * nyquist + 1];
        }
    }

    // per operator, so that the plans go with it; per thread, as a plan is not known to be thread-safe
    private final ThreadLocal<Map<Integer, DoubleFFT_1D>> ffts = ThreadLocal.withInitial(HashMap::new);

    /** A plan per length, kept per thread: planning is costly for lengths that are not powers of two. */
    private DoubleFFT_1D fft(final int n) {
        final Map<Integer, DoubleFFT_1D> plans = ffts.get();
        if (plans.size() > 16) {
            plans.clear();
        }
        return plans.computeIfAbsent(n, DoubleFFT_1D::new);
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
            super(OversamplingOp.class);
        }
    }
}
