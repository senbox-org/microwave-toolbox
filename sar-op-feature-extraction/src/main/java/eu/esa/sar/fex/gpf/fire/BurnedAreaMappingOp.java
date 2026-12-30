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
package eu.esa.sar.fex.gpf.fire;

import com.bc.ceres.core.ProgressMonitor;
import com.bc.ceres.core.SubProgressMonitor;
import eu.esa.sar.fex.gpf.Backscatter;
import eu.esa.sar.fex.gpf.BandSelector;
import eu.esa.sar.fex.gpf.SampleReader;
import eu.esa.sar.fex.gpf.ScenePass;
import eu.esa.sar.fex.gpf.water.HysteresisRegionGrower;
import org.esa.snap.core.datamodel.Band;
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
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;

import java.awt.Rectangle;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;

/**
 * Pre/post-fire change detection (RBD/LogRBR on cross-pol backscatter, with an optional dual-pol
 * ΔRVI diagnostic) plus hotspot-seeded region growing, for rapid burned-area mapping. See
 * {@code docs/Burned-Area-Mapping-Op-Spec.md} for the full algorithm specification; section
 * references below match that document.
 * <p>
 * <b>Compute model:</b> the k-sigma threshold (eq. 5) needs scene statistics and region growing
 * (§2.4) needs whole-scene connectivity. {@link #doExecute} makes tile-by-tile passes for both and
 * keeps one byte per pixel; {@link #computeTileStack} recomputes the indices from the source tiles,
 * so no source or index raster is held in memory. {@link HysteresisRegionGrower} does the growing.
 */
@OperatorMetadata(alias = "Burned-Area-Mapping",
        category = "Radar/SAR Applications/Land",
        authors = "SAR Toolbox Team",
        version = "1.0",
        copyright = "Copyright (C) 2026 by Array Systems Computing Inc.",
        description = "Pre/post-fire RBD/LogRBR change detection with hotspot-seeded region growing for burned-area mapping.")
public final class BurnedAreaMappingOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "One or more collocated pre-fire cross-pol (VH/HV) bands.",
            label = "Pre-Fire Cross-Pol Bands")
    private String[] preCrossPolBandNames = null;

    @Parameter(description = "One or more collocated post-fire cross-pol (VH/HV) bands.",
            label = "Post-Fire Cross-Pol Bands")
    private String[] postCrossPolBandNames = null;

    @Parameter(description = "Optional collocated pre-fire co-pol (VV/HH) bands, for the delta_rvi diagnostic only.",
            label = "Pre-Fire Co-Pol Bands")
    private String[] preCoPolBandNames = new String[0];

    @Parameter(description = "Optional collocated post-fire co-pol (VV/HH) bands, for the delta_rvi diagnostic only.",
            label = "Post-Fire Co-Pol Bands")
    private String[] postCoPolBandNames = new String[0];

    @Parameter(description = "Optional pre-collocated thermal-anomaly hotspot mask (e.g. MODIS/VIIRS-derived). "
            + "Flagged pixels always seed a grown region regardless of their own burn-index value.",
            defaultValue = "", label = "Hotspot Mask Band")
    private String hotspotMaskBandName = "";

    @Parameter(valueSet = {"RBD", "LogRBR"}, defaultValue = "RBD", label = "Burn Index")
    private String burnIndex = "RBD";

    @Parameter(valueSet = {"autoKSigma", "manual"}, defaultValue = "autoKSigma", label = "Threshold Mode")
    private String thresholdMode = "autoKSigma";

    @Parameter(description = "autoKSigma mode: seed threshold = background mean + this many background std devs.",
            defaultValue = "3.0", label = "k-Sigma Seed")
    private double kSigmaSeed = 3.0;

    @Parameter(description = "autoKSigma mode: grow threshold = background mean + this many background std devs. "
            + "Must be < k-Sigma Seed.", defaultValue = "1.5", label = "k-Sigma Grow")
    private double kSigmaGrow = 1.5;

    @Parameter(description = "manual mode: seed threshold on the burn index, in its native units "
            + "(dB for LogRBR, linear intensity for RBD). Required when Threshold Mode = manual.",
            label = "Seed Threshold (manual)")
    private Double seedThreshold = null;

    @Parameter(description = "manual mode: grow threshold on the burn index. Must be < Seed Threshold. "
            + "Required when Threshold Mode = manual.", label = "Grow Threshold (manual)")
    private Double growThreshold = null;

    @Parameter(description = "Cap on the number of region-growing BFS layers.",
            defaultValue = "50", label = "Max Grow Iterations")
    private int maxGrowIterations = 50;

    @Parameter(description = "Burn-index distance above Grow Threshold (eq. 6) mapped to a normalized "
            + "burned_confidence of 1.0, in the burn index's native units. If empty (the default), "
            + "auto-derived as (Seed Threshold - Grow Threshold) so it always matches the burn index's own "
            + "scale regardless of Burn Index/Threshold Mode - a fixed default would otherwise be meaningless "
            + "for RBD's linear-intensity-sized values vs. LogRBR's dB-sized ones.",
            label = "Confidence Norm")
    private Double confidenceNorm = null;

    @Parameter(description = "Emit the burned_confidence band.", defaultValue = "true", label = "Output Confidence")
    private boolean outputConfidence = true;

    public static final String CLASS_BAND_NAME = "burned_class";
    public static final String RBD_BAND_NAME = "rbd";
    public static final String LOG_RBR_BAND_NAME = "log_rbr";
    public static final String DELTA_RVI_BAND_NAME = "delta_rvi";
    public static final String CONFIDENCE_BAND_NAME = "burned_confidence";

    public static final byte CLASS_NOT_BURNED = 0;
    public static final byte CLASS_BURNED = 1;
    /** Distinguishes "input was invalid/no-data here" from the real CLASS_NOT_BURNED=0. */
    public static final byte CLASS_NO_DATA = -1;

    private Band[] preCrossPolBands;
    private Band[] postCrossPolBands;
    private Band[] preCoPolBands; // length 0 if not supplied
    private Band[] postCoPolBands; // length 0 if not supplied
    private Band hotspotMaskBand; // nullable
    private boolean rviActive;

    private Band classTargetBand;
    private Band rbdTargetBand;
    private Band logRbrTargetBand;
    private Band deltaRviTargetBand; // nullable
    private Band confidenceTargetBand; // nullable

    private int width;
    private int height;

    private static final byte STATE_NO_DATA = -1;
    private static final byte STATE_NONE = 0;
    private static final byte STATE_CANDIDATE = 1;
    private static final byte STATE_BURNED = 2;

    // Filled once in doExecute(), read-only during computeTileStack().
    private byte[] states;
    private double resolvedGrowThreshold;
    private double resolvedConfidenceNorm;

    @Override
    public void initialize() throws OperatorException {
        try {
            if (preCrossPolBandNames == null || preCrossPolBandNames.length == 0) {
                throw new OperatorException("Burned-Area-Mapping requires at least one Pre-Fire Cross-Pol Band.");
            }
            if (postCrossPolBandNames == null || postCrossPolBandNames.length == 0) {
                throw new OperatorException("Burned-Area-Mapping requires at least one Post-Fire Cross-Pol Band.");
            }
            if (!"RBD".equals(burnIndex) && !"LogRBR".equals(burnIndex)) {
                throw new OperatorException("Burn Index must be 'RBD' or 'LogRBR' (was '" + burnIndex + "').");
            }
            if (!"autoKSigma".equals(thresholdMode) && !"manual".equals(thresholdMode)) {
                throw new OperatorException("Threshold Mode must be 'autoKSigma' or 'manual' (was '"
                        + thresholdMode + "').");
            }
            if ("autoKSigma".equals(thresholdMode)) {
                if (!(kSigmaGrow > 0.0)) {
                    throw new OperatorException("k-Sigma Grow must be > 0 (was " + kSigmaGrow + ").");
                }
                if (!(kSigmaGrow < kSigmaSeed)) {
                    throw new OperatorException("k-Sigma Grow (" + kSigmaGrow
                            + ") must be less than k-Sigma Seed (" + kSigmaSeed + ").");
                }
            } else {
                if (seedThreshold == null || growThreshold == null) {
                    throw new OperatorException("Threshold Mode = manual requires both Seed Threshold and "
                            + "Grow Threshold to be set.");
                }
                if (!(growThreshold < seedThreshold)) {
                    throw new OperatorException("Grow Threshold (" + growThreshold
                            + ") must be less than Seed Threshold (" + seedThreshold + ").");
                }
            }
            if (maxGrowIterations < 1) {
                throw new OperatorException("Max Grow Iterations must be at least 1.");
            }
            if (confidenceNorm != null && !(confidenceNorm > 0.0)) {
                throw new OperatorException("Confidence Norm must be > 0 (was " + confidenceNorm + ").");
            }

            width = sourceProduct.getSceneRasterWidth();
            height = sourceProduct.getSceneRasterHeight();
            ScenePass.checkSize(width, height);

            preCrossPolBands = getRequiredBands(preCrossPolBandNames, "Pre-Fire Cross-Pol Bands");
            postCrossPolBands = getRequiredBands(postCrossPolBandNames, "Post-Fire Cross-Pol Bands");
            preCoPolBands = getRequiredBands(preCoPolBandNames, "Pre-Fire Co-Pol Bands");
            postCoPolBands = getRequiredBands(postCoPolBandNames, "Post-Fire Co-Pol Bands");
            requireBackscatter(preCrossPolBands, "Pre-Fire Cross-Pol Bands");
            requireBackscatter(postCrossPolBands, "Post-Fire Cross-Pol Bands");
            requireBackscatter(preCoPolBands, "Pre-Fire Co-Pol Bands");
            requireBackscatter(postCoPolBands, "Post-Fire Co-Pol Bands");
            requireComparable(preCrossPolBands, postCrossPolBands, "Cross-Pol");
            requireComparable(preCoPolBands, postCoPolBands, "Co-Pol");
            hotspotMaskBand = resolveOptionalBand(hotspotMaskBandName, "Hotspot Mask Band");

            rviActive = preCoPolBands.length > 0 && postCoPolBands.length > 0;
            if ((preCoPolBands.length > 0) != (postCoPolBands.length > 0)) {
                SystemUtils.LOG.warning("Burned-Area-Mapping: only one of Pre-Fire/Post-Fire Co-Pol Bands was "
                        + "supplied; delta_rvi requires both and will be omitted.");
            }
            if ("autoKSigma".equals(thresholdMode) && hotspotMaskBand == null) {
                SystemUtils.LOG.warning("Burned-Area-Mapping: no Hotspot Mask Band supplied with "
                        + "Threshold Mode=autoKSigma - genuinely burned pixels will still contribute to the "
                        + "background mean/stddev the thresholds are computed from (eq. 5), which inflates "
                        + "both thresholds as the burned fraction of the scene grows and can produce false "
                        + "negatives on a severe/widespread fire. Supplying a hotspot mask (even an "
                        + "approximate one) excludes those pixels from the background statistics.");
            }

            createTargetProduct();

            SystemUtils.LOG.info("Burned-Area-Mapping: burnIndex=" + burnIndex + ", thresholdMode=" + thresholdMode
                    + ", preCrossPol=" + preCrossPolBands.length + " band(s), postCrossPol="
                    + postCrossPolBands.length + " band(s), deltaRviActive=" + rviActive
                    + ", hotspotMask=" + (hotspotMaskBand != null ? hotspotMaskBand.getName() : "<none>"));

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    private Band[] getRequiredBands(final String[] bandNames, final String paramLabel) {
        if (bandNames == null) {
            return new Band[0];
        }
        final Band[] bands = new Band[bandNames.length];
        for (int i = 0; i < bandNames.length; i++) {
            bands[i] = getRequiredBand(bandNames[i], paramLabel);
            validateCollocated(bands[i], paramLabel);
        }
        return bands;
    }

    private static void requireBackscatter(final Band[] bands, final String paramLabel) {
        for (final Band band : bands) {
            if (!Backscatter.isBackscatter(band)) {
                throw new OperatorException(paramLabel + " band '" + band.getName() + "' has the unit '"
                        + band.getUnit() + "', an amplitude or intensity (linear or dB) is required.");
            }
        }
    }

    /** The images before and after the fire must be different ones of the same polarization. */
    private static void requireComparable(final Band[] preBands, final Band[] postBands, final String paramLabel) {
        final Set<String> polarizations = new TreeSet<>();
        final Set<Band> all = new HashSet<>();
        for (final Band[] bands : new Band[][]{preBands, postBands}) {
            for (final Band band : bands) {
                if (!all.add(band)) {
                    throw new OperatorException("Band '" + band.getName() + "' is listed twice in the Pre-Fire and "
                            + "Post-Fire " + paramLabel + " Bands.");
                }
                final String polarization = BandSelector.getPolarization(band.getName());
                if (!polarization.isEmpty()) {
                    polarizations.add(polarization);
                }
            }
        }
        if (polarizations.size() > 1) {
            throw new OperatorException("The Pre-Fire and Post-Fire " + paramLabel + " Bands have different "
                    + "polarizations: " + String.join(", ", polarizations) + ".");
        }
    }

    private Band getRequiredBand(final String bandName, final String paramLabel) {
        final Band band = sourceProduct.getBand(bandName);
        if (band == null) {
            throw new OperatorException(paramLabel + " '" + bandName + "' was not found in the source product.");
        }
        return band;
    }

    private Band resolveOptionalBand(final String bandName, final String paramLabel) {
        if (bandName == null || bandName.isEmpty()) {
            return null;
        }
        final Band band = getRequiredBand(bandName, paramLabel);
        validateCollocated(band, paramLabel);
        return band;
    }

    private void validateCollocated(final Band band, final String paramLabel) {
        if (band.getRasterWidth() != width || band.getRasterHeight() != height) {
            throw new OperatorException(paramLabel + " band '" + band.getName() + "' (" + band.getRasterWidth()
                    + "x" + band.getRasterHeight() + ") is not on the same grid as the source product (" + width
                    + "x" + height + "). Collocate it onto the source product first.");
        }
    }

    private void createTargetProduct() {
        targetProduct = new Product(sourceProduct.getName() + "_BurnedArea",
                sourceProduct.getProductType(), width, height);
        ProductUtils.copyProductNodes(sourceProduct, targetProduct);

        classTargetBand = new Band(CLASS_BAND_NAME, ProductData.TYPE_INT8, width, height);
        classTargetBand.setUnit(Unit.CLASS);
        classTargetBand.setDescription("-1=no-data (invalid input, not computed), 0=not burned, 1=burned.");
        classTargetBand.setNoDataValue(CLASS_NO_DATA);
        classTargetBand.setNoDataValueUsed(true);
        targetProduct.addBand(classTargetBand);

        rbdTargetBand = new Band(RBD_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
        rbdTargetBand.setDescription("Radar Burn Difference (eq. 2), linear intensity units, pre minus post. "
                + "Positive = backscatter dropped after the fire. Diagnostic, always emitted.");
        rbdTargetBand.setNoDataValue(Double.NaN);
        rbdTargetBand.setNoDataValueUsed(true);
        targetProduct.addBand(rbdTargetBand);

        logRbrTargetBand = new Band(LOG_RBR_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
        logRbrTargetBand.setUnit(Unit.DB);
        logRbrTargetBand.setDescription("Logarithmic Radar Burn Ratio (eq. 3), dB, pre minus post. Same sign "
                + "convention as rbd. NaN where a value is not positive. Diagnostic, always emitted.");
        logRbrTargetBand.setNoDataValue(Double.NaN);
        logRbrTargetBand.setNoDataValueUsed(true);
        targetProduct.addBand(logRbrTargetBand);

        if (rviActive) {
            deltaRviTargetBand = new Band(DELTA_RVI_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
            deltaRviTargetBand.setUnit(Unit.INDEX);
            deltaRviTargetBand.setDescription("Delta dual-pol Radar Vegetation Index (eq. 4), pre minus post. "
                    + "Positive = vegetation structure loss. Diagnostic only - does not gate burned_class.");
            deltaRviTargetBand.setNoDataValue(Double.NaN);
            deltaRviTargetBand.setNoDataValueUsed(true);
            targetProduct.addBand(deltaRviTargetBand);
        }

        if (outputConfidence) {
            confidenceTargetBand = new Band(CONFIDENCE_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
            confidenceTargetBand.setUnit(Unit.INDEX);
            confidenceTargetBand.setDescription("Normalized distance of the burn index above Grow Threshold "
                    + "(eq. 6), [0,1], normalized by Confidence Norm (auto = Seed Threshold - Grow Threshold "
                    + "unless overridden). Not a calibrated probability, and specifically a confidence IN THE "
                    + "BURNED classification - a confidently not-burned pixel also reads 0 here, by design.");
            confidenceTargetBand.setNoDataValue(Double.NaN);
            confidenceTargetBand.setNoDataValueUsed(true);
            targetProduct.addBand(confidenceTargetBand);
        }
    }

    @Override
    public void doExecute(final ProgressMonitor pm) throws OperatorException {
        pm.beginTask("Computing burned area...", 100);
        try {
            final List<Rectangle> tiles = ScenePass.getTiles(width, height);
            final boolean auto = "autoKSigma".equals(thresholdMode);

            final double seed;
            final double grow;
            if (auto) {
                final BurnThresholdEstimator.Thresholds t = BurnThresholdEstimator.estimate(
                        computeStatistics(tiles, SubProgressMonitor.create(pm, 45)), kSigmaSeed, kSigmaGrow);
                if (!(t.seedThreshold > t.growThreshold)) {
                    throw new OperatorException("Burned-Area-Mapping: the background burn-index distribution has "
                            + "zero variance (seedThreshold == growThreshold == " + t.seedThreshold + "), so "
                            + "autoKSigma thresholding cannot separate a seed from a grow region here. Supply "
                            + "Threshold Mode = manual with explicit thresholds instead.");
                }
                seed = t.seedThreshold;
                grow = t.growThreshold;
                SystemUtils.LOG.info("Burned-Area-Mapping: autoKSigma background mean=" + t.backgroundMean
                        + ", stdDev=" + t.backgroundStdDev + ", seedThreshold=" + seed + ", growThreshold=" + grow);
            } else {
                seed = seedThreshold;
                grow = growThreshold;
            }

            // A hotspot pixel always seeds a region, whatever its own burn index is.
            final byte[] map = ScenePass.createStateArray(width, height);
            final BurnThresholdEstimator.Statistics[] tileRange = new BurnThresholdEstimator.Statistics[tiles.size()];
            ScenePass.run(tiles, SubProgressMonitor.create(pm, auto ? 45 : 90), (tileIndex, r) -> {
                final PixelSource source = new PixelSource(r, false);
                final BurnThresholdEstimator.Statistics range = new BurnThresholdEstimator.Statistics();
                for (int y = r.y; y < r.y + r.height; y++) {
                    for (int x = r.x; x < r.x + r.width; x++) {
                        byte state = STATE_NO_DATA;
                        if (source.read(x, y)) {
                            range.add(source.burnScore);
                            state = source.isHotspot(x, y) || source.burnScore >= seed ? STATE_BURNED
                                    : source.burnScore >= grow ? STATE_CANDIDATE : STATE_NONE;
                        }
                        map[y * width + x] = state;
                    }
                }
                tileRange[tileIndex] = range;
            });
            if (!auto) {
                final BurnThresholdEstimator.Statistics range = merge(tileRange);
                SystemUtils.LOG.info("Burned-Area-Mapping: manual thresholds seedThreshold=" + seed
                        + ", growThreshold=" + grow + "; observed " + burnIndex + " range over valid pixels: min="
                        + range.getMin() + ", max=" + range.getMax() + ", mean=" + range.getMean());
            }

            HysteresisRegionGrower.grow(map, width, height,
                    STATE_BURNED, STATE_CANDIDATE, STATE_BURNED, maxGrowIterations);

            resolvedGrowThreshold = grow;
            resolvedConfidenceNorm = confidenceNorm != null ? confidenceNorm : seed - grow;
            states = map;
        } catch (CancellationException e) {
            throw e; // the dialogs report this type as cancelled, not as an error
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    /** Burn-index statistics over all valid pixels that are not hotspots. */
    private BurnThresholdEstimator.Statistics computeStatistics(final List<Rectangle> tiles,
                                                                final ProgressMonitor pm) throws Exception {
        final BurnThresholdEstimator.Statistics[] perTile = new BurnThresholdEstimator.Statistics[tiles.size()];
        ScenePass.run(tiles, pm, (tileIndex, r) -> {
            final PixelSource source = new PixelSource(r, false);
            final BurnThresholdEstimator.Statistics statistics = new BurnThresholdEstimator.Statistics();
            for (int y = r.y; y < r.y + r.height; y++) {
                for (int x = r.x; x < r.x + r.width; x++) {
                    if (source.read(x, y) && !source.isHotspot(x, y)) {
                        statistics.add(source.burnScore);
                    }
                }
            }
            perTile[tileIndex] = statistics;
        });
        return merge(perTile);
    }

    /** Merges in tile order, so that the result does not depend on thread timing. */
    private static BurnThresholdEstimator.Statistics merge(final BurnThresholdEstimator.Statistics[] perTile) {
        final BurnThresholdEstimator.Statistics total = new BurnThresholdEstimator.Statistics();
        for (final BurnThresholdEstimator.Statistics statistics : perTile) {
            total.merge(statistics);
        }
        return total;
    }

    /** One set of bands (one date group and polarization) of a tile, averaged in linear intensity (eq. 1). */
    private final class Composite {
        private final SampleReader[] readers;
        private final Unit.UnitType[] units;
        private final double[] samples;
        private final boolean[] valid;

        Composite(final Band[] bands, final Rectangle rectangle) {
            readers = new SampleReader[bands.length];
            units = new Unit.UnitType[bands.length];
            samples = new double[bands.length];
            valid = new boolean[bands.length];
            for (int b = 0; b < bands.length; b++) {
                readers[b] = new SampleReader(BurnedAreaMappingOp.this, bands[b], rectangle);
                units[b] = Unit.getUnitType(bands[b]);
            }
        }

        /** NaN if no band has a usable value. */
        double read(final int x, final int y) {
            for (int b = 0; b < readers.length; b++) {
                samples[b] = Backscatter.toLinearIntensity(readers[b].read(x, y), units[b]);
                valid[b] = Double.isFinite(samples[b]);
            }
            return BurnIndices.compositeLinearIntensity(samples, valid);
        }
    }

    /** The inputs of one tile and the burn indices of the current pixel. */
    private final class PixelSource {
        private final Composite preCross;
        private final Composite postCross;
        private final Composite preCo;
        private final Composite postCo;
        private final SampleReader hotspotReader;
        private final boolean useRbd = "RBD".equals(burnIndex);

        private double rbd;
        private double logRbr;
        private double burnScore;
        private double preCrossLinear;
        private double postCrossLinear;

        PixelSource(final Rectangle rectangle, final boolean withCoPol) {
            preCross = new Composite(preCrossPolBands, rectangle);
            postCross = new Composite(postCrossPolBands, rectangle);
            preCo = withCoPol ? new Composite(preCoPolBands, rectangle) : null;
            postCo = withCoPol ? new Composite(postCoPolBands, rectangle) : null;
            hotspotReader = hotspotMaskBand != null
                    ? new SampleReader(BurnedAreaMappingOp.this, hotspotMaskBand, rectangle) : null;
        }

        /** Reads a pixel and computes its indices; false if the selected index cannot be computed. */
        boolean read(final int x, final int y) {
            preCrossLinear = preCross.read(x, y);
            postCrossLinear = postCross.read(x, y);
            if (Double.isNaN(preCrossLinear) || Double.isNaN(postCrossLinear)) {
                return false;
            }
            rbd = BurnIndices.rbd(preCrossLinear, postCrossLinear);
            // zero or less (noise subtraction) has no logarithm; a floor would give a ratio that ruins the statistics
            logRbr = preCrossLinear > 0.0 && postCrossLinear > 0.0
                    ? BurnIndices.logRbr(10.0 * Math.log10(preCrossLinear), 10.0 * Math.log10(postCrossLinear))
                    : Double.NaN;
            burnScore = useRbd ? rbd : logRbr;
            return !Double.isNaN(burnScore);
        }

        boolean isHotspot(final int x, final int y) {
            if (hotspotReader == null) {
                return false;
            }
            final double sample = hotspotReader.read(x, y);
            return !Double.isNaN(sample) && sample != 0.0;
        }

        /** NaN if a co-pol value is missing. */
        double getDeltaRvi(final int x, final int y) {
            return BurnIndices.deltaRvi(BurnIndices.rvi(preCo.read(x, y), preCrossLinear),
                    BurnIndices.rvi(postCo.read(x, y), postCrossLinear));
        }
    }

    @Override
    public void computeTileStack(final Map<Band, Tile> targetTiles, final Rectangle targetRectangle,
                                  final ProgressMonitor pm) throws OperatorException {
        try {
            final Tile classTile = targetTiles.get(classTargetBand);
            final Tile rbdTile = targetTiles.get(rbdTargetBand);
            final Tile logRbrTile = targetTiles.get(logRbrTargetBand);
            final Tile rviTile = deltaRviTargetBand != null ? targetTiles.get(deltaRviTargetBand) : null;
            final Tile confidenceTile = confidenceTargetBand != null ? targetTiles.get(confidenceTargetBand) : null;
            final PixelSource source = new PixelSource(targetRectangle, rviTile != null);

            for (int y = targetRectangle.y; y < targetRectangle.y + targetRectangle.height; y++) {
                for (int x = targetRectangle.x; x < targetRectangle.x + targetRectangle.width; x++) {
                    final boolean valid = source.read(x, y);
                    if (classTile != null) {
                        classTile.setSample(x, y, !valid ? CLASS_NO_DATA
                                : states[y * width + x] == STATE_BURNED ? CLASS_BURNED : CLASS_NOT_BURNED);
                    }
                    if (rbdTile != null) {
                        rbdTile.setSample(x, y, valid ? source.rbd : Double.NaN);
                    }
                    if (logRbrTile != null) {
                        logRbrTile.setSample(x, y, valid ? source.logRbr : Double.NaN);
                    }
                    if (rviTile != null) {
                        rviTile.setSample(x, y, valid ? source.getDeltaRvi(x, y) : Double.NaN);
                    }
                    if (confidenceTile != null) {
                        confidenceTile.setSample(x, y, !valid ? Double.NaN : Math.max(0.0, Math.min(1.0,
                                (source.burnScore - resolvedGrowThreshold) / resolvedConfidenceNorm)));
                    }
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    @Override
    public void dispose() {
        states = null;
    }

    /**
     * Operator SPI.
     */
    public static class Spi extends OperatorSpi {
        public Spi() {
            super(BurnedAreaMappingOp.class);
        }
    }
}
