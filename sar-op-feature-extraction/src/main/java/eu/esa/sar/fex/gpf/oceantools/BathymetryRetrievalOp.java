/*
 * Copyright (C) 2026 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.fex.gpf.oceantools;

import com.bc.ceres.core.ProgressMonitor;
import com.bc.ceres.core.SubProgressMonitor;
import eu.esa.sar.fex.gpf.Backscatter;
import eu.esa.sar.fex.gpf.BandSelector;
import eu.esa.sar.fex.gpf.SampleReader;
import eu.esa.sar.fex.gpf.ScenePass;
import eu.esa.snap.core.util.ProgressMonitorContext;
import eu.esa.sar.fex.gpf.oceantools.bathymetry.SampleIndex;
import eu.esa.sar.fex.gpf.oceantools.bathymetry.SpectralEstimator;
import eu.esa.sar.fex.gpf.oceantools.bathymetry.SpectrumMatcher;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Water depth of the shelf (up to about 60 m) from the way swell gets shorter in shallow water. The spectrum of the
 * swell in deep water of the same scene is transformed to each depth and compared with the local spectrum. See
 * {@code docs/SAR-Bathymetry-Op-Spec.md}; section references below match that document.
 * <p>
 * {@link #doExecute} computes the spectra and depths on a grid of tiles. {@link #computeTileStack} interpolates them
 * for each output tile, so no scene-sized raster is held in memory.
 */
@OperatorMetadata(alias = "SAR-Bathymetry",
        category = "Radar/SAR Applications/Ocean",
        authors = "SAR Toolbox Team",
        version = "1.0",
        copyright = "Copyright (C) 2026 by Array Systems Computing Inc.",
        description = "Shelf bathymetry from the change of the swell spectrum in shallow water.")
public final class BathymetryRetrievalOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "Source amplitude/intensity band. If empty, auto-detected (VV/HH preferred).",
            defaultValue = "", label = "Source Band")
    private String sourceBandName = "";

    @Parameter(description = "Binary mask of the water to map. The depths are averages over several kilometres, so the "
            + "area should be at least two tiles wide.",
            defaultValue = "", label = "Coastal Mask Band")
    private String coastalMaskBandName = "";

    @Parameter(description = "Binary mask of deep water with visible swell in the same scene. The water must be deeper "
            + "than half the wavelength there. Its spectrum is the reference for all depths.",
            defaultValue = "", label = "Deep Water Region Band")
    private String deepWaterRegionBandName = "";

    @Parameter(description = "Size (meters) of the tiles whose spectra are computed, at least 3 times Max Wavelength.",
            defaultValue = "2560.0", label = "Tile Size (m)")
    private double tileSize = 2560.0;

    @Parameter(description = "Tile overlap fraction. The spectra of adjacent tiles are averaged.", defaultValue = "0.75",
            label = "Tile Overlap", interval = "[0,0.9]")
    private double tileOverlap = 0.75;

    @Parameter(description = "Shortest wavelength (meters) that is compared, at least two pixels.",
            defaultValue = "60.0", label = "Min Wavelength (m)")
    private double minWavelength = 60.0;

    @Parameter(description = "Longest wavelength (meters) that is compared.",
            defaultValue = "700.0", label = "Max Wavelength (m)")
    private double maxWavelength = 700.0;

    @Parameter(description = "Larger depths (meters) are left empty. At most 100.", defaultValue = "60.0",
            interval = "(3,100]", label = "Depth Max (m)")
    private double depthMax = 60.0;

    @Parameter(description = "Optional peak period (seconds) from a wave model or buoy, to check the period of the swell "
            + "in the Deep Water Region Band. A difference above 10 % gives a warning. It does not change the depths.",
            label = "Wave Period Check (s)")
    private Double wavePeriodCheck = null;

    @Parameter(valueSet = {"IDW", "nearest"}, defaultValue = "IDW", label = "Interpolation Method")
    private String interpolationMethod = "IDW";

    @Parameter(description = "Emit the bathymetry_quality diagnostic band.", defaultValue = "true",
            label = "Output Quality")
    private boolean outputQuality = true;

    private static final double IDW_POWER = 2.0;

    // §2.3: the spectra of adjacent tiles are averaged with a Gaussian
    private static final double SMOOTHING_SIGMA = 0.5; // x tileSize
    private static final double SMOOTHING_CUT = 2.5;   // x sigma
    private static final double MIN_SMOOTHING_WEIGHT = 0.3; // share of the Gaussian that must be covered by tiles

    private static final double MIN_COVERAGE = 0.99; // of a tile by a mask
    private static final double MAX_EMPTY = 0.05;    // share of zeros in a tile; more are a fill value, not dark water

    private static final double MAX_OVERLAP = 0.9;   // the number of tiles grows with 1 / (1 - overlap)^2
    private static final double MAX_DEPTH = 100.0;   // no swell feels the bottom enough there

    // Between the parts of a scene. A tile has the same number of pixels everywhere.
    private static final double MAX_SPACING_CHANGE = 0.1;

    // Share of the tiles in the deep-water region that get a depth. More means that a part of it is not deep.
    private static final double MAX_DEEP_REGION_WITH_DEPTH = 0.05;

    private static final double MIN_SAMPLES_PER_WAVELENGTH = 10.0;

    private static final int NUM_PARTS = 32; // of the deep-water pass; each holds one spectrum

    // More than that means that the region is not deep, or that it is another swell. Up to 7 % occur in good scenes.
    private static final double MAX_PERIOD_DIFFERENCE = 0.1;

    // Four tiles in each direction, 10 km with the default size, hold 8 to 16, depending on their position and overlap. The spectrum of a smaller region can be that of another swell.
    private static final double MIN_INDEPENDENT_DEEP_TILES = 8.0;

    // Swell gets about half as long before it reaches the depths that the method cannot tell from zero.
    private static final double MIN_PEAK_TO_MIN_WAVELENGTH = 2.0;

    public static final String BATHYMETRY_BAND_NAME = "bathymetry";
    public static final String BATHYMETRY_QUALITY_BAND_NAME = "bathymetry_quality";

    private Band sourceBand;
    private Band coastalMaskBand;
    private Band deepWaterRegionBand;

    private Band bathymetryTargetBand;
    private Band qualityTargetBand; // nullable

    private int width;
    private int height;
    private double pixelSpacingX;
    private double pixelSpacingY;
    private int tileWidth;  // pixels
    private int tileHeight;

    // Filled once in doExecute(), read-only during computeTileStack().
    private SampleIndex depthIndex;      // tiles with a depth
    private float[][] depthValues;       // depth, quality
    private SampleIndex allIndex;        // the same tiles in the same order, then those without a depth

    @Override
    public void initialize() throws OperatorException {
        try {
            if (coastalMaskBandName == null || coastalMaskBandName.isEmpty()) {
                throw new OperatorException("Coastal Mask Band is required.");
            }
            if (deepWaterRegionBandName == null || deepWaterRegionBandName.isEmpty()) {
                throw new OperatorException("Deep Water Region Band is required.");
            }
            if (!(minWavelength > 0) || !(maxWavelength > minWavelength)) {
                throw new OperatorException("Min/Max Wavelength must satisfy 0 < Min Wavelength < Max Wavelength.");
            }
            if (!(tileSize >= SpectrumMatcher.MIN_WAVES_PER_TILE * maxWavelength)) {
                throw new OperatorException("Tile Size must be at least " + SpectrumMatcher.MIN_WAVES_PER_TILE
                        + " times Max Wavelength.");
            }
            if (SpectrumMatcher.countRings(tileSize, minWavelength, maxWavelength) < SpectrumMatcher.MIN_RINGS) {
                throw new OperatorException("The range from Min Wavelength to Max Wavelength is too narrow. Tile Size / "
                        + "Min Wavelength must exceed Tile Size / Max Wavelength by about " + SpectrumMatcher.MIN_RINGS + ".");
            }
            if (!(depthMax > SpectrumMatcher.MIN_DEPTH && depthMax <= MAX_DEPTH)) {
                throw new OperatorException("Depth Max must be > " + SpectrumMatcher.MIN_DEPTH + " and <= " + MAX_DEPTH + ".");
            }
            if (!(tileOverlap >= 0 && tileOverlap <= MAX_OVERLAP)) {
                throw new OperatorException("Tile Overlap must be in [0, " + MAX_OVERLAP + "].");
            }
            if (coastalMaskBandName.equals(deepWaterRegionBandName)) {
                throw new OperatorException("Coastal Mask Band and Deep Water Region Band are the same band. The first is "
                        + "the water to map, the second only its deep part.");
            }
            if (wavePeriodCheck != null && !(wavePeriodCheck > 0)) {
                throw new OperatorException("Wave Period Check must be > 0, or empty.");
            }

            width = sourceProduct.getSceneRasterWidth();
            height = sourceProduct.getSceneRasterHeight();

            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);
            sourceBand = sourceBandName == null || sourceBandName.isEmpty()
                    ? findAmplitudeBand(sourceProduct, absRoot)
                    : getRequiredBand(sourceBandName, "Source Band");
            if (sourceBand == null) {
                throw new OperatorException("SAR-Bathymetry requires a calibrated amplitude or intensity band. No band has "
                        + "the unit amplitude, intensity, amplitude_db or intensity_db.");
            }
            if (!Backscatter.isBackscatter(sourceBand)) {
                throw new OperatorException("Source Band '" + sourceBand.getName() + "' is not an amplitude or intensity "
                        + "band: its unit is '" + sourceBand.getUnit() + "'.");
            }

            coastalMaskBand = getRequiredBand(coastalMaskBandName, "Coastal Mask Band");
            validateCollocated(coastalMaskBand, "Coastal Mask Band");

            validateCollocated(sourceBand, "Source Band");
            deepWaterRegionBand = getRequiredBand(deepWaterRegionBandName, "Deep Water Region Band");
            validateCollocated(deepWaterRegionBand, "Deep Water Region Band");

            computePixelSpacing();
            if (minWavelength < 2.0 * Math.max(pixelSpacingX, pixelSpacingY)) {
                throw new OperatorException(String.format(Locale.ROOT, "Min Wavelength must be at least two pixels (%.1f m).",
                        2.0 * Math.max(pixelSpacingX, pixelSpacingY)));
            }
            tileWidth = Math.max(8, (int) Math.round(tileSize / pixelSpacingX));
            tileHeight = Math.max(8, (int) Math.round(tileSize / pixelSpacingY));

            createTargetProduct();

            SystemUtils.LOG.info("SAR-Bathymetry: source=" + sourceBand.getName() + ", coastalMask="
                    + coastalMaskBand.getName() + ", deepWaterRegion="
                    + deepWaterRegionBand.getName()
                    + ", pixelSpacing=(" + pixelSpacingX + "," + pixelSpacingY + ") m, tile=" + tileWidth + "x" + tileHeight + " pixels");

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /** Prefers VV, then HH, then any other backscatter band (ocean scenes may be single-pol and unlabeled). */
    private static Band findAmplitudeBand(final Product product, final MetadataElement absRoot) {
        final Band coPolBand = BandSelector.findByPolarization(product, absRoot, "vv", "hh");
        if (coPolBand != null) {
            return coPolBand;
        }
        final List<Band> candidates = new ArrayList<>();
        for (final Band band : product.getBands()) {
            if (Backscatter.isBackscatter(band) && !BandSelector.isInterferogramBand(band)) {
                candidates.add(band);
            }
        }
        return candidates.isEmpty() ? null : BandSelector.selectPreferred(candidates);
    }

    private Band getRequiredBand(final String bandName, final String paramLabel) {
        final Band band = sourceProduct.getBand(bandName);
        if (band == null) {
            throw new OperatorException(paramLabel + " '" + bandName + "' was not found in the source product.");
        }
        return band;
    }

    private void validateCollocated(final Band band, final String paramLabel) {
        if (band.getRasterWidth() != width || band.getRasterHeight() != height) {
            throw new OperatorException(paramLabel + " '" + band.getName() + "' (" + band.getRasterWidth()
                    + "x" + band.getRasterHeight() + ") is not on the same grid as the source product (" + width
                    + "x" + height + "). Collocate it onto the source product first.");
        }
    }

    /** Mean of nine parts of the scene. It must be nearly the same everywhere. */
    private void computePixelSpacing() {
        final GeoCoding geoCoding = sourceProduct.getSceneGeoCoding();
        if (geoCoding == null) {
            throw new OperatorException("SAR-Bathymetry requires a source product with a geo-coding "
                    + "(needed to convert Tile Size from meters to pixels).");
        }
        pixelSpacingX = getMeanSpacing(geoCoding, true);
        pixelSpacingY = getMeanSpacing(geoCoding, false);
    }

    private double getMeanSpacing(final GeoCoding geoCoding, final boolean alongX) {
        double min = Double.MAX_VALUE, max = 0.0, sum = 0.0;
        int count = 0;
        final int half = Math.min(200, Math.max(1, (alongX ? width : height) / 4));
        for (int i = 0; i < 9; i++) {
            // from border to border along the axis, and a tenth inside it across
            final double partX = i % 3 / 2.0, partY = i / 3 / 2.0;
            final double x = alongX ? half + partX * (width - 2 * half) : (0.1 + 0.8 * partX) * width;
            final double y = alongX ? (0.1 + 0.8 * partY) * height : half + partY * (height - 2 * half);
            final GeoPos before = geoCoding.getGeoPos(new PixelPos(alongX ? x - half : x, alongX ? y : y - half), null);
            final GeoPos after = geoCoding.getGeoPos(new PixelPos(alongX ? x + half : x, alongX ? y : y + half), null);
            if (before.isValid() && after.isValid()) {
                final double spacing = GeoUtils.vincenty_inverse(before, after).distance / (2.0 * half);
                min = Math.min(min, spacing);
                max = Math.max(max, spacing);
                sum += spacing;
                count++;
            }
        }
        if (!(min > 0.0) || count == 0) {
            throw new OperatorException("Could not determine a usable pixel spacing from the source product's geo-coding.");
        }
        if (max - min > MAX_SPACING_CHANGE * min) {
            throw new OperatorException(String.format(Locale.ROOT, "The pixel spacing changes from %.1f to %.1f m within the "
                    + "scene. Use a ground-range or map-projected product, or a subset.", min, max));
        }
        return sum / count;
    }

    private void createTargetProduct() {
        targetProduct = new Product(sourceProduct.getName() + "_Bathymetry",
                sourceProduct.getProductType(), width, height);
        ProductUtils.copyProductNodes(sourceProduct, targetProduct);

        bathymetryTargetBand = new Band(BATHYMETRY_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
        bathymetryTargetBand.setUnit(Unit.METERS);
        bathymetryTargetBand.setDescription("Water depth from the change of the swell spectrum, averaged over several "
                + "kilometres, up to " + depthMax + " m.");
        bathymetryTargetBand.setNoDataValue(Double.NaN);
        bathymetryTargetBand.setNoDataValueUsed(true);
        targetProduct.addBand(bathymetryTargetBand);

        if (outputQuality) {
            qualityTargetBand = new Band(BATHYMETRY_QUALITY_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
            qualityTargetBand.setUnit(Unit.INDEX);
            qualityTargetBand.setDescription("How sharply the spectrum singles out one depth, from 0.5 to 1. Only a weak "
                    + "indicator of the error.");
            qualityTargetBand.setNoDataValue(Double.NaN);
            qualityTargetBand.setNoDataValueUsed(true);
            targetProduct.addBand(qualityTargetBand);
        }
    }

    @Override
    public void doExecute(final ProgressMonitor pm) throws OperatorException {
        pm.beginTask("Computing SAR bathymetry...", 100);
        try {
            final int[] startX = getTileStarts(width, tileWidth, getStep(tileWidth));
            final int[] startY = getTileStarts(height, tileHeight, getStep(tileHeight));
            final boolean[] inDeepRegion = new boolean[startX.length * startY.length];
            final SpectrumMatcher matcher = createMatcher(startX, startY, inDeepRegion, SubProgressMonitor.create(pm, 45));

            final float[][] spectra = new float[startX.length * startY.length][]; // null: not enough water
            final float[][] deepSpectra = new float[spectra.length][]; // of the deep-water region
            final int[] centerX = new int[spectra.length];
            final int[] centerY = new int[spectra.length];
            final TileCounts counts = new TileCounts();
            ScenePass.run(startY.length, SubProgressMonitor.create(pm, 50), row -> {
                for (int col = 0; col < startX.length; col++) {
                    ProgressMonitorContext.checkCanceled();
                    final Rectangle r = getTile(startX[col], startY[row]);
                    final Samples s = readSamples(r, coastalMaskBand, counts);
                    final double[][] spectrum = getSpectrum(s, counts);
                    if (spectrum != null) {
                        final int i = row * startX.length + col;
                        spectra[i] = matcher.reduce(spectrum);
                        centerX[i] = s.centerX;
                        centerY[i] = s.centerY;
                    }
                    if (inDeepRegion[row * startX.length + col]) { // also if it is outside the coastal mask
                        deepSpectra[row * startX.length + col] = spectrum != null ? matcher.reduce(spectrum)
                                : matcher.reduce(readSpectrum(r, deepWaterRegionBand, new TileCounts()));
                    }
                }
            });

            final SpectrumMatcher.Match[] matches = new SpectrumMatcher.Match[spectra.length]; // null: no depth
            final boolean[] averaged = new boolean[spectra.length];
            ScenePass.run(startY.length, SubProgressMonitor.create(pm, 3), row -> {
                for (int col = 0; col < startX.length; col++) {
                    final float[] mean = averageAround(spectra, startX.length, startY.length, row, col);
                    matches[row * startX.length + col] = mean == null ? null : matcher.match(mean);
                    averaged[row * startX.length + col] = mean != null;
                }
            });
            checkDeepRegion(matcher, deepSpectra, startX.length, startY.length, SubProgressMonitor.create(pm, 2));
            createIndices(matches, averaged, centerX, centerY, counts);
        } catch (CancellationException e) {
            throw e; // the dialogs report this type as cancelled, not as an error
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    /** Deep water gets no depth. If parts of the region do, it is not all deep, and the template and all depths are wrong. */
    private void checkDeepRegion(final SpectrumMatcher matcher, final float[][] deepSpectra, final int columns,
                                 final int rows, final ProgressMonitor pm) throws Exception {
        final AtomicInteger count = new AtomicInteger();
        final AtomicInteger withDepth = new AtomicInteger();
        ScenePass.run(rows, pm, row -> {
            for (int col = 0; col < columns; col++) {
                ProgressMonitorContext.checkCanceled();
                final float[] mean = averageAround(deepSpectra, columns, rows, row, col);
                if (mean != null) {
                    count.incrementAndGet();
                    if (hasDepth(matcher.match(mean))) {
                        withDepth.incrementAndGet();
                    }
                }
            }
        });
        if (count.get() == 0) {
            SystemUtils.LOG.warning("SAR-Bathymetry: the Deep Water Region Band is too narrow to check that it is deep "
                    + "everywhere. Use a region that is at least four tiles of " + tileSize + " m wide and long.");
            return;
        }
        final double share = withDepth.doubleValue() / count.get();
        targetProduct.getMetadataRoot().setAttributeDouble("deep_region_with_depth_percent", 100.0 * share);
        if (share > MAX_DEEP_REGION_WITH_DEPTH) {
            SystemUtils.LOG.warning(String.format(Locale.ROOT, "SAR-Bathymetry: %.0f %% of the Deep Water Region Band seems "
                    + "to be shallower than Depth Max. Do not trust the depths. Limit the region to water that is deeper "
                    + "than half the wavelength.", 100.0 * share));
        }
    }

    private boolean hasDepth(final SpectrumMatcher.Match match) {
        return match != null && match.depth <= depthMax;
    }

    private void createIndices(final SpectrumMatcher.Match[] matches, final boolean[] averaged, final int[] centerX,
                               final int[] centerY, final TileCounts counts) {
        final int[] order = new int[matches.length]; // tiles with a depth, then those that are too deep or without swell
        int numDepths = 0;
        int numUnclear = 0;
        int count = 0;
        for (final boolean withDepth : new boolean[]{true, false}) {
            for (int i = 0; i < matches.length; i++) {
                if (averaged[i] && hasDepth(matches[i]) == withDepth) {
                    order[count++] = i;
                    numUnclear += matches[i] == null ? 1 : 0;
                }
            }
            numDepths = withDepth ? count : numDepths;
        }
        if (count == 0) {
            throw new OperatorException("SAR-Bathymetry: " + counts.explain("Coastal Mask Band",
                    "It should be at least two tiles (" + 2.0 * tileSize + " m) wide."));
        }
        reportCoverage(numDepths, count - numDepths - numUnclear, numUnclear);
        if (numDepths == 0) {
            throw new OperatorException(String.format(Locale.ROOT, "SAR-Bathymetry: no depth was found. In the Coastal Mask "
                    + "Band, %d tiles are deeper than Depth Max. %d tiles have no visible swell, fit many depths equally well, or "
                    + "are shallower than 3 m.",
                    count - numUnclear, numUnclear));
        }
        final int[] x = new int[count];
        final int[] y = new int[count];
        depthValues = new float[2][numDepths];
        for (int i = 0; i < count; i++) {
            x[i] = centerX[order[i]];
            y[i] = centerY[order[i]];
            if (i < numDepths) {
                depthValues[0][i] = (float) matches[order[i]].depth;
                depthValues[1][i] = (float) matches[order[i]].quality;
            }
        }
        // half a tile, or as far as the next tile
        final double radius = tileSize * Math.max(0.5, 0.75 * (1.0 - tileOverlap));
        depthIndex = new SampleIndex(width, height, Arrays.copyOf(x, numDepths), Arrays.copyOf(y, numDepths),
                pixelSpacingX, pixelSpacingY, radius);
        allIndex = new SampleIndex(width, height, x, y, pixelSpacingX, pixelSpacingY, radius);
    }

    /** Pixels without a depth look the same, whatever the reason is. */
    private void reportCoverage(final int numDepths, final int numTooDeep, final int numUnclear) {
        final double percent = 100.0 / (numDepths + numTooDeep + numUnclear);
        final MetadataElement root = targetProduct.getMetadataRoot();
        root.setAttributeDouble("coastal_tiles_with_depth_percent", percent * numDepths);
        root.setAttributeDouble("coastal_tiles_too_deep_percent", percent * numTooDeep);
        root.setAttributeDouble("coastal_tiles_unclear_percent", percent * numUnclear);
        final String message = String.format(Locale.ROOT, "SAR-Bathymetry: %.0f %% of the tiles in the Coastal Mask Band have "
                + "a depth, %.0f %% are deeper than Depth Max, and %.0f %% have no clear swell or are shallower than 3 m.",
                percent * numDepths, percent * numTooDeep, percent * numUnclear);
        if (numUnclear > numDepths) {
            SystemUtils.LOG.warning(message);
        } else {
            SystemUtils.LOG.info(message);
        }
    }

    private int getStep(final int size) {
        return Math.max(1, (int) Math.round(size * (1.0 - tileOverlap)));
    }

    private Rectangle getTile(final int x, final int y) {
        return new Rectangle(x, y, Math.min(tileWidth, width), Math.min(tileHeight, height));
    }

    /** §2.2: the mean spectrum of the deep water, and the direction and period of its swell. */
    private SpectrumMatcher createMatcher(final int[] startX, final int[] startY, final boolean[] inDeepRegion,
                                          final ProgressMonitor pm) throws Exception {
        // parts of fixed size, added in their order, so that the result does not depend on thread timing
        final int numParts = Math.min(NUM_PARTS, startY.length);
        final double[][][] sums = new double[numParts][][];
        final int[] numSpectra = new int[numParts];
        final TileCounts counts = new TileCounts();
        ScenePass.run(numParts, pm, part -> {
            for (int row = part * startY.length / numParts; row < (part + 1) * startY.length / numParts; row++) {
                for (int col = 0; col < startX.length; col++) {
                    ProgressMonitorContext.checkCanceled();
                    final double[][] spectrum =
                            readSpectrum(getTile(startX[col], startY[row]), deepWaterRegionBand, counts);
                    if (spectrum != null) {
                        inDeepRegion[row * startX.length + col] = true;
                        sums[part] = add(sums[part], spectrum);
                        numSpectra[part]++;
                    }
                }
            }
        });
        double[][] mean = null;
        int count = 0;
        for (int part = 0; part < numParts; part++) {
            if (sums[part] != null) {
                mean = add(mean, sums[part]);
                count += numSpectra[part];
            }
        }
        if (mean == null) {
            throw new OperatorException("SAR-Bathymetry: " + counts.explain("Deep Water Region Band",
                    "It should be at least four tiles of " + tileSize + " m wide and long."));
        }
        for (final double[] row : mean) {
            for (int c = 0; c < row.length; c++) {
                row[c] /= count;
            }
        }
        final double spacingX = pixelSpacingX * getAveraging(pixelSpacingX);
        final double spacingY = pixelSpacingY * getAveraging(pixelSpacingY);
        final double numIndependent = Math.max(1.0, count * (1.0 - tileOverlap) * (1.0 - tileOverlap));
        targetProduct.getMetadataRoot().setAttributeDouble("deep_region_independent_tiles", numIndependent);
        if (numIndependent < MIN_INDEPENDENT_DEEP_TILES) {
            SystemUtils.LOG.warning(String.format(Locale.ROOT, "SAR-Bathymetry: the Deep Water Region Band is small. Its "
                    + "spectrum is not reliable, and the depths may be wrong. It should be at least %.1f km wide and long.",
                    4.0 * tileSize / 1000.0));
        }
        final SpectralEstimator.Peak peak = SpectralEstimator.findPeak(mean, numIndependent, spacingX, spacingY,
                minWavelength, maxWavelength);
        if (peak == null) {
            throw new OperatorException("SAR-Bathymetry: no swell was found in the Deep Water Region Band. The method "
                    + "needs a scene with clearly visible swell.");
        }
        reportWavePeriod(peak);
        return new SpectrumMatcher(mean, spacingX, spacingY, tileSize, peak, minWavelength, maxWavelength);
    }

    /** §2.3: the mean spectrum of the tiles around one tile, or null if there are not enough. */
    private float[] averageAround(final float[][] spectra, final int columns, final int rows, final int row,
                                  final int col) {
        if (spectra[row * columns + col] == null) {
            return null;
        }
        final double[] kernelX = createKernel((double) tileWidth / getStep(tileWidth));
        final double[] kernelY = createKernel((double) tileHeight / getStep(tileHeight));
        final int radiusX = kernelX.length / 2;
        final int radiusY = kernelY.length / 2;
        final double[] sum = new double[spectra[row * columns + col].length];
        double weightSum = 0.0;
        for (int r = Math.max(0, row - radiusY); r <= Math.min(rows - 1, row + radiusY); r++) {
            for (int c = Math.max(0, col - radiusX); c <= Math.min(columns - 1, col + radiusX); c++) {
                final float[] spectrum = spectra[r * columns + c];
                if (spectrum != null) {
                    final double weight = kernelY[r - row + radiusY] * kernelX[c - col + radiusX];
                    weightSum += weight;
                    for (int i = 0; i < sum.length; i++) {
                        sum[i] += weight * spectrum[i];
                    }
                }
            }
        }
        if (weightSum < MIN_SMOOTHING_WEIGHT) {
            return null;
        }
        final float[] mean = new float[sum.length];
        for (int i = 0; i < mean.length; i++) {
            mean[i] = (float) (sum[i] / weightSum);
        }
        return mean;
    }

    /** Gaussian weights with a sum of 1. */
    private static double[] createKernel(final double tilesPerTileSize) {
        final double sigma = SMOOTHING_SIGMA * tilesPerTileSize;
        final int radius = (int) (SMOOTHING_CUT * sigma + 0.5);
        final double[] kernel = new double[2 * radius + 1];
        double sum = 0.0;
        for (int i = 0; i < kernel.length; i++) {
            kernel[i] = Math.exp(-0.5 * (i - radius) * (i - radius) / (sigma * sigma));
            sum += kernel[i];
        }
        for (int i = 0; i < kernel.length; i++) {
            kernel[i] /= sum;
        }
        return kernel;
    }

    /** Tile positions along one axis. The last tile is moved back to end at the border, so that all have full size. */
    private static int[] getTileStarts(final int size, final int tileSize, final int step) {
        if (size <= tileSize) {
            return new int[]{0};
        }
        final int count = (size - tileSize + step - 1) / step + 1;
        final int[] starts = new int[count];
        for (int i = 0; i < count; i++) {
            starts[i] = Math.min(i * step, size - tileSize);
        }
        return starts;
    }

    private double[][] readSpectrum(final Rectangle r, final Band maskBand, final TileCounts counts) {
        return getSpectrum(readSamples(r, maskBand, counts), counts);
    }

    private double[][] getSpectrum(final Samples s, final TileCounts counts) {
        if (s == null) {
            return null;
        }
        final double[][] spectrum = SpectralEstimator.normalizedSpectrum(s.values, s.valid, s.spacingX, s.spacingY,
                minWavelength, maxWavelength);
        if (spectrum == null) { // the same value everywhere
            counts.withoutImage.incrementAndGet();
        }
        return spectrum;
    }

    /** Why tiles of one mask are not used. */
    private static final class TileCounts {
        final AtomicInteger inMask = new AtomicInteger();
        final AtomicInteger withoutImage = new AtomicInteger(); // of those

        String explain(final String maskLabel, final String size) {
            final String tiles = withoutImage.get() == 0 ? "" : String.format(Locale.ROOT,
                    " %d of its %d tiles have no usable data in the Source Band.", withoutImage.get(), inMask.get());
            return 2 * withoutImage.get() > inMask.get()
                    ? "the Source Band has no data in the area of the " + maskLabel + "." + tiles
                    + " A tile is only used if 99 % of it has data."
                    : "the area of the " + maskLabel + " is too small. " + size
                    + " A tile is only used if 99 % of it is in the mask." + tiles;
        }
    }

    /** The pixels of a tile inside a mask, averaged in blocks: finer pixels than needed cost memory and add nothing. */
    static final class Samples {
        final double[][] values;
        final boolean[][] valid;
        private final int[][] counts;
        private final int averageX;
        private final int averageY;
        double spacingX;
        double spacingY;
        int centerX; // of the valid pixels
        int centerY;

        Samples(final int width, final int height, final int averageX, final int averageY) {
            this.averageX = averageX;
            this.averageY = averageY;
            values = new double[height / averageY][width / averageX];
            valid = new boolean[values.length][values[0].length];
            counts = new int[values.length][values[0].length];
        }

        void add(final int x, final int y, final double value) {
            final int row = y / averageY, col = x / averageX;
            if (row < counts.length && col < counts[row].length) { // the last pixels may not fill a block
                values[row][col] += value;
                counts[row][col]++;
            }
        }

        void finish() {
            for (int row = 0; row < counts.length; row++) {
                for (int col = 0; col < counts[row].length; col++) {
                    valid[row][col] = 2 * counts[row][col] >= averageX * averageY; // at least half of the block
                    values[row][col] /= Math.max(1, counts[row][col]);
                }
            }
        }
    }

    /** Null if the mask or the image does not cover the tile. */
    private Samples readSamples(final Rectangle r, final Band maskBand, final TileCounts counts) {
        if (r.width < 8 || r.height < 8) {
            return null;
        }
        final SampleReader mask = new SampleReader(this, maskBand, r);
        if (countSet(mask, r) < MIN_COVERAGE * tileWidth * tileHeight) {
            return null;
        }
        counts.inMask.incrementAndGet();
        final SampleReader source = new SampleReader(this, sourceBand, r);
        final Unit.UnitType unitType = Unit.getUnitType(sourceBand);
        final int averageX = getAveraging(pixelSpacingX);
        final int averageY = getAveraging(pixelSpacingY);
        final Samples s = new Samples(r.width, r.height, averageX, averageY);
        s.spacingX = pixelSpacingX * averageX;
        s.spacingY = pixelSpacingY * averageY;
        long count = 0;
        long empty = 0;
        long sumX = 0;
        long sumY = 0;
        for (int y = 0; y < r.height; y++) {
            for (int x = 0; x < r.width; x++) {
                // land has a different brightness: its edge would be the strongest "wave" of the tile
                final double sample = mask.isSet(r.x + x, r.y + y) ? source.read(r.x + x, r.y + y) : Double.NaN;
                if (!Double.isNaN(sample)) {
                    empty += Backscatter.isEmpty(sample, unitType) ? 1 : 0;
                    count++;
                    sumX += x;
                    sumY += y;
                    s.add(x, y, Backscatter.toLinearIntensity(sample, unitType));
                }
            }
        }
        if (count < MIN_COVERAGE * tileWidth * tileHeight || empty > MAX_EMPTY * count) {
            counts.withoutImage.incrementAndGet();
            return null;
        }
        s.finish();
        s.centerX = r.x + (int) (sumX / count);
        s.centerY = r.y + (int) (sumY / count);
        return s;
    }

    private static long countSet(final SampleReader mask, final Rectangle r) {
        long count = 0;
        for (int y = r.y; y < r.y + r.height; y++) {
            for (int x = r.x; x < r.x + r.width; x++) {
                count += mask.isSet(x, y) ? 1 : 0;
            }
        }
        return count;
    }

    private int getAveraging(final double pixelSpacing) {
        final int wanted = (int) (minWavelength / MIN_SAMPLES_PER_WAVELENGTH / pixelSpacing);
        return Math.max(1, Math.min(wanted, Math.min(width, height) / 8));
    }

    private static double[][] add(final double[][] sum, final double[][] values) {
        if (sum == null) {
            return values;
        }
        for (int r = 0; r < sum.length; r++) {
            for (int c = 0; c < sum[r].length; c++) {
                sum[r][c] += values[r][c];
            }
        }
        return sum;
    }

    /** For the user to check that the region is deep and shows the expected swell. The depths do not depend on it. */
    private void reportWavePeriod(final SpectralEstimator.Peak peak) {
        final MetadataElement root = targetProduct.getMetadataRoot();
        if (wavePeriodCheck != null) {
            root.setAttributeString("wave_period_check", String.valueOf(wavePeriodCheck));
        }
        if (peak.beyondRange) {
            final double expected = wavePeriodCheck == null ? Double.NaN
                    : SpectrumMatcher.GRAVITY * wavePeriodCheck * wavePeriodCheck / (2.0 * Math.PI);
            SystemUtils.LOG.warning(String.format(Locale.ROOT, "SAR-Bathymetry: the strongest pattern in the Deep Water "
                    + "Region Band is longer than Max Wavelength (%.0f m). It may be wind streaks instead of swell. Do not trust "
                    + "the depths, unless the swell is known to be that long.%s", maxWavelength, expected <= maxWavelength
                    ? String.format(Locale.ROOT, " Wave Period Check (%.1f s, %.0f m) does not fit.", wavePeriodCheck, expected)
                    : ""));
            return;
        }
        final double wavelength = 2.0 * Math.PI / peak.wavenumber;
        if (wavelength < MIN_PEAK_TO_MIN_WAVELENGTH * minWavelength) {
            SystemUtils.LOG.warning(String.format(Locale.ROOT, "SAR-Bathymetry: the swell in the Deep Water Region Band is "
                    + "only %.0f m long. In shallow water it is shorter than Min Wavelength. Reduce Min Wavelength.", wavelength));
        }
        final double period = 2.0 * Math.PI / Math.sqrt(SpectrumMatcher.GRAVITY * peak.wavenumber); // omega^2 = g*k
        SystemUtils.LOG.info("SAR-Bathymetry: wave period " + period + " s in the deep-water region");
        root.setAttributeString("wave_period", String.valueOf(period));
        if (wavePeriodCheck == null) {
            return;
        }
        final double difference = period / wavePeriodCheck - 1.0;
        root.setAttributeString("wave_period_difference_percent", String.valueOf(100.0 * difference));
        if (Math.abs(difference) > MAX_PERIOD_DIFFERENCE) {
            SystemUtils.LOG.warning(String.format(Locale.ROOT, "SAR-Bathymetry: the wave period in the "
                    + "deep-water region is %.1f s, but Wave Period Check is %.1f s (%+.0f %%). Do not trust the depths "
                    + "before this is resolved. Check that the region is deeper than half the wavelength, and that "
                    + "the given value is the peak period of the same swell.", period, wavePeriodCheck, 100.0 * difference));
        }
    }

    @Override
    public void computeTileStack(final Map<Band, Tile> targetTiles, final Rectangle targetRectangle,
                                  final ProgressMonitor pm) throws OperatorException {
        try {
            final Tile depthTile = targetTiles.get(bathymetryTargetBand);
            final Tile qualityTile = qualityTargetBand != null ? targetTiles.get(qualityTargetBand) : null;
            final SampleReader mask = new SampleReader(this, coastalMaskBand, targetRectangle);
            final boolean nearest = "nearest".equals(interpolationMethod);
            final int numDepths = depthValues[0].length;
            final double[] values = new double[depthValues.length];

            for (int y = targetRectangle.y; y < targetRectangle.y + targetRectangle.height; y++) {
                for (int x = targetRectangle.x; x < targetRectangle.x + targetRectangle.width; x++) {
                    Arrays.fill(values, Double.NaN);
                    // where the nearest tile is too deep or has no swell, other tiles farther away say nothing
                    final int tile = mask.isSet(x, y) ? allIndex.findNearest(x, y) : -1;
                    if (tile >= 0 && tile < numDepths) {
                        if (nearest) {
                            for (int v = 0; v < values.length; v++) {
                                values[v] = depthValues[v][tile];
                            }
                        } else {
                            depthIndex.interpolate(x, y, IDW_POWER, depthValues, values);
                        }
                    }
                    if (depthTile != null) {
                        depthTile.setSample(x, y, values[0]);
                    }
                    if (qualityTile != null) {
                        qualityTile.setSample(x, y, values[1]);
                    }
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /**
     * Operator SPI.
     */
    public static class Spi extends OperatorSpi {
        public Spi() {
            super(BathymetryRetrievalOp.class);
        }
    }
}
