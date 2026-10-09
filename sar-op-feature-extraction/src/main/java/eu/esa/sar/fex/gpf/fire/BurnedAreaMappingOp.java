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
import java.util.Map;

/**
 * Pre/post-fire change detection (RBD/LogRBR on cross-pol backscatter, with an optional dual-pol
 * ΔRVI diagnostic) plus hotspot-seeded region growing, for rapid burned-area mapping. See
 * {@code docs/Burned-Area-Mapping-Op-Spec.md} for the full algorithm specification; section
 * references below match that document.
 * <p>
 * <b>Compute model:</b> region growing (§2.4) needs whole-scene pixel connectivity and the
 * k-sigma threshold (eq. 5) needs whole-scene background statistics, neither of which a per-tile
 * {@code computeTile} can provide — the same "heavy scene-global precomputation in
 * {@code doExecute}, read-only state consumed by {@code computeTileStack}" pattern
 * {@code WaterExtentMappingOp}/{@code BathymetryRetrievalOp} already use.
 * <p>
 * <b>Region growing reuses {@code HysteresisRegionGrower} directly</b> (cross-package import,
 * not a reimplemented copy) — see §2.4 of the spec for why that class's existing public API is
 * already generic enough for this unrelated use case.
 */
@OperatorMetadata(alias = "Burned-Area-Mapping",
        category = "Radar/SAR Applications/Fire",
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

    /** Floor (linear intensity) applied before log10, avoiding -Infinity/NaN from a noise-subtracted/zero sample. */
    private static final double EPSILON_LINEAR = 1e-10;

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

    // Full-scene precomputed results, filled once in doExecute(), read-only during computeTileStack().
    private byte[] classArray;
    private float[] rbdArray;
    private float[] logRbrArray;
    private float[] deltaRviArray; // only when rviActive
    private float[] confidenceArray;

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

            preCrossPolBands = getRequiredBands(preCrossPolBandNames, "Pre-Fire Cross-Pol Bands");
            postCrossPolBands = getRequiredBands(postCrossPolBandNames, "Post-Fire Cross-Pol Bands");
            preCoPolBands = getRequiredBands(preCoPolBandNames, "Pre-Fire Co-Pol Bands");
            postCoPolBands = getRequiredBands(postCoPolBandNames, "Post-Fire Co-Pol Bands");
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
                + "convention as rbd. Diagnostic, always emitted.");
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
        try {
            pm.beginTask("Computing burned area...", 100);

            final boolean[] preValid = new boolean[width * height];
            final boolean[] postValid = new boolean[width * height];
            final double[] preLinear = compositeLinearIntensity(preCrossPolBands, preValid);
            final double[] postLinear = compositeLinearIntensity(postCrossPolBands, postValid);
            pm.worked(20);

            final boolean[] valid = new boolean[width * height];
            final double[] burnScore = new double[width * height];
            rbdArray = new float[width * height];
            logRbrArray = new float[width * height];
            final boolean useRbd = "RBD".equals(burnIndex);

            for (int i = 0; i < valid.length; i++) {
                valid[i] = preValid[i] && postValid[i];
                if (!valid[i]) {
                    rbdArray[i] = Float.NaN;
                    logRbrArray[i] = Float.NaN;
                    continue;
                }
                final double preDb = toDbFromLinearIntensity(preLinear[i]);
                final double postDb = toDbFromLinearIntensity(postLinear[i]);
                final double rbd = BurnIndices.rbd(preLinear[i], postLinear[i]);
                final double logRbr = BurnIndices.logRbr(preDb, postDb);
                rbdArray[i] = (float) rbd;
                logRbrArray[i] = (float) logRbr;
                burnScore[i] = useRbd ? rbd : logRbr;
            }
            pm.worked(10);

            if (rviActive) {
                computeDeltaRvi(preLinear, postLinear, valid);
            }
            pm.worked(10);

            final boolean[] hotspot = (hotspotMaskBand != null) ? readHotspotMask() : null;

            final double resolvedSeedThreshold;
            final double resolvedGrowThreshold;
            if ("autoKSigma".equals(thresholdMode)) {
                final BurnThresholdEstimator.Thresholds t =
                        BurnThresholdEstimator.estimate(burnScore, valid, hotspot, kSigmaSeed, kSigmaGrow);
                if (!(t.seedThreshold > t.growThreshold)) {
                    throw new OperatorException("Burned-Area-Mapping: the background burn-index distribution has "
                            + "zero variance (seedThreshold == growThreshold == " + t.seedThreshold + "), so "
                            + "autoKSigma thresholding cannot separate a seed from a grow region here. Supply "
                            + "Threshold Mode = manual with explicit thresholds instead.");
                }
                resolvedSeedThreshold = t.seedThreshold;
                resolvedGrowThreshold = t.growThreshold;
                SystemUtils.LOG.info("Burned-Area-Mapping: autoKSigma background mean=" + t.backgroundMean
                        + ", stdDev=" + t.backgroundStdDev + ", seedThreshold=" + resolvedSeedThreshold
                        + ", growThreshold=" + resolvedGrowThreshold);
            } else {
                resolvedSeedThreshold = seedThreshold;
                resolvedGrowThreshold = growThreshold;
                double scoreMin = Double.POSITIVE_INFINITY, scoreMax = Double.NEGATIVE_INFINITY, scoreSum = 0.0;
                int scoreCount = 0;
                for (int i = 0; i < burnScore.length; i++) {
                    if (valid[i]) {
                        scoreMin = Math.min(scoreMin, burnScore[i]);
                        scoreMax = Math.max(scoreMax, burnScore[i]);
                        scoreSum += burnScore[i];
                        scoreCount++;
                    }
                }
                SystemUtils.LOG.info("Burned-Area-Mapping: manual thresholds seedThreshold="
                        + resolvedSeedThreshold + ", growThreshold=" + resolvedGrowThreshold
                        + "; observed " + burnIndex + " range over valid pixels: min=" + scoreMin + ", max="
                        + scoreMax + ", mean=" + (scoreCount > 0 ? scoreSum / scoreCount : Double.NaN));
            }
            pm.worked(10);

            // A hotspot pixel always seeds a region regardless of its own burn-index value - clamp
            // its effective score up to at least the seed threshold before growing, rather than
            // modifying HysteresisRegionGrower itself (see the spec's §2.4 and class javadoc for
            // why that class's existing contract is left untouched). An invalid pixel is clamped
            // to -infinity so it can never seed or be grown into, regardless of the clamp above.
            //
            // The clamp target and the threshold grow() compares against must go through the
            // IDENTICAL float rounding: grow() takes a float[] but compares each element (widened
            // back to double) against a double threshold, so clamping to the raw double
            // resolvedSeedThreshold and then narrowing to float can round DOWN just below that same
            // double value when later re-widened - silently defeating the forced seed. Rounding the
            // threshold to float ONCE and using that same float value on both sides (as the clamp
            // target here, and as the threshold passed to grow() below) guarantees the clamped
            // pixel's score is bit-for-bit equal to, not just numerically close to, the threshold
            // grow() tests against.
            final float seedThresholdF = (float) resolvedSeedThreshold;
            final float growThresholdF = (float) resolvedGrowThreshold;
            if (!(growThresholdF < seedThresholdF)) {
                // resolvedGrowThreshold < resolvedSeedThreshold was already established as doubles
                // above, but independently rounding each to float for grow() (see the note below)
                // can in principle collapse or invert an extremely narrow gap between them. Catch
                // that here with a clear message rather than letting HysteresisRegionGrower.grow()
                // throw its own generic IllegalArgumentException about thresholds the caller's
                // doubles never actually violated.
                throw new OperatorException("Burned-Area-Mapping: seedThreshold (" + resolvedSeedThreshold
                        + ") and growThreshold (" + resolvedGrowThreshold + ") are too close together to "
                        + "survive float rounding (rounded to " + seedThresholdF + " and " + growThresholdF
                        + " respectively). Widen the gap between k-Sigma Seed/Grow or the manual thresholds.");
            }

            final double resolvedConfidenceNorm = (confidenceNorm != null)
                    ? confidenceNorm
                    : (resolvedSeedThreshold - resolvedGrowThreshold);

            final float[] effectiveScore = new float[width * height];
            for (int i = 0; i < effectiveScore.length; i++) {
                if (!valid[i]) {
                    effectiveScore[i] = Float.NEGATIVE_INFINITY;
                } else if (hotspot != null && hotspot[i]) {
                    effectiveScore[i] = Math.max((float) burnScore[i], seedThresholdF);
                } else {
                    effectiveScore[i] = (float) burnScore[i];
                }
            }

            final boolean[] grown = HysteresisRegionGrower.grow(effectiveScore, width, height,
                    seedThresholdF, growThresholdF, maxGrowIterations);
            pm.worked(30);

            classArray = new byte[width * height];
            confidenceArray = new float[width * height];
            for (int i = 0; i < classArray.length; i++) {
                if (!valid[i]) {
                    classArray[i] = CLASS_NO_DATA;
                    confidenceArray[i] = Float.NaN;
                    continue;
                }
                classArray[i] = grown[i] ? CLASS_BURNED : CLASS_NOT_BURNED;
                confidenceArray[i] = (float) clamp(
                        (burnScore[i] - growThresholdF) / resolvedConfidenceNorm, 0.0, 1.0);
            }
            pm.worked(20);

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    /** eq. 1, applied per-pixel across a whole scene: delegates to {@link BurnIndices#compositeLinearIntensity}. */
    private double[] compositeLinearIntensity(final Band[] bands, final boolean[] validOut) {
        final int n = width * height;
        final double[][] perBandLinear = new double[bands.length][];
        final boolean[][] perBandValid = new boolean[bands.length][];
        for (int b = 0; b < bands.length; b++) {
            final float[] raw = readBandRaw(bands[b]);
            final Unit.UnitType unitType = Unit.getUnitType(bands[b]);
            final double[] linear = new double[n];
            final boolean[] bandValid = new boolean[n];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    final int i = y * width + x;
                    bandValid[i] = bands[b].isPixelValid(x, y);
                    linear[i] = bandValid[i] ? toLinearIntensity(raw[i], unitType) : Double.NaN;
                }
            }
            perBandLinear[b] = linear;
            perBandValid[b] = bandValid;
        }

        final double[] composite = new double[n];
        final double[] atPixel = new double[bands.length];
        final boolean[] validAtPixel = new boolean[bands.length];
        for (int i = 0; i < n; i++) {
            for (int b = 0; b < bands.length; b++) {
                atPixel[b] = perBandLinear[b][i];
                validAtPixel[b] = perBandValid[b][i];
            }
            final double c = BurnIndices.compositeLinearIntensity(atPixel, validAtPixel);
            composite[i] = c;
            validOut[i] = !Double.isNaN(c);
        }
        return composite;
    }

    /**
     * @param preCrossLinear  already-composited pre-fire cross-pol linear intensity (eq. 1),
     *                        reused from {@link #doExecute} rather than recomputed - it is the
     *                        same deterministic function of the same bands, so recomputing it
     *                        would only waste a second full-scene band read/compositing pass.
     * @param postCrossLinear as above, post-fire.
     * @param crossPolValid   validity of the composite above at each pixel (both pre and post).
     */
    private void computeDeltaRvi(final double[] preCrossLinear, final double[] postCrossLinear,
                                  final boolean[] crossPolValid) {
        final boolean[] preCoPolValid = new boolean[width * height];
        final boolean[] postCoPolValid = new boolean[width * height];
        final double[] preCoPolLinear = compositeLinearIntensity(preCoPolBands, preCoPolValid);
        final double[] postCoPolLinear = compositeLinearIntensity(postCoPolBands, postCoPolValid);

        deltaRviArray = new float[width * height];
        for (int i = 0; i < deltaRviArray.length; i++) {
            if (!crossPolValid[i] || !preCoPolValid[i] || !postCoPolValid[i]) {
                deltaRviArray[i] = Float.NaN;
                continue;
            }
            final double rviPre = BurnIndices.rvi(preCoPolLinear[i], preCrossLinear[i]);
            final double rviPost = BurnIndices.rvi(postCoPolLinear[i], postCrossLinear[i]);
            deltaRviArray[i] = (float) BurnIndices.deltaRvi(rviPre, rviPost);
        }
    }

    private boolean[] readHotspotMask() {
        final boolean[] hotspot = new boolean[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                hotspot[y * width + x] = hotspotMaskBand.isPixelValid(x, y)
                        && hotspotMaskBand.getSampleFloat(x, y) != 0.0f;
            }
        }
        return hotspot;
    }

    private float[] readBandRaw(final Band band) {
        final Tile fullTile = getSourceTile(band, new Rectangle(0, 0, width, height));
        return fullTile.getSamplesFloat();
    }

    /**
     * Converts a raw sample to linear intensity (power): amplitude is squared to its
     * intensity-equivalent, and a value already in dB (intensity or amplitude dB are
     * numerically the same power-ratio dB) is converted back to linear via {@code 10^(dB/10)} -
     * the same generalization {@code WetSnowMappingOp#toLinearIntensity} uses.
     */
    private static double toLinearIntensity(final double raw, final Unit.UnitType unitType) {
        switch (unitType) {
            case INTENSITY_DB:
            case AMPLITUDE_DB:
                return Math.pow(10.0, raw / 10.0);
            case AMPLITUDE:
                return Math.max(raw, 0.0) * Math.max(raw, 0.0);
            default: // INTENSITY
                return Math.max(raw, 0.0);
        }
    }

    private static double toDbFromLinearIntensity(final double linearIntensity) {
        return 10.0 * Math.log10(Math.max(linearIntensity, EPSILON_LINEAR));
    }

    private static double clamp(final double v, final double lo, final double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    @Override
    public void computeTileStack(final Map<Band, Tile> targetTiles, final Rectangle targetRectangle,
                                  final ProgressMonitor pm) throws OperatorException {
        try {
            final int x0 = targetRectangle.x;
            final int y0 = targetRectangle.y;
            final int w = targetRectangle.width;
            final int h = targetRectangle.height;

            for (final Map.Entry<Band, Tile> entry : targetTiles.entrySet()) {
                final Band targetBand = entry.getKey();
                final Tile targetTile = entry.getValue();
                final ProductData targetData = targetTile.getDataBuffer();

                for (int y = y0; y < y0 + h; y++) {
                    for (int x = x0; x < x0 + w; x++) {
                        final int srcIdx = y * width + x;
                        final int dstIdx = targetTile.getDataBufferIndex(x, y);

                        if (targetBand == classTargetBand) {
                            targetData.setElemIntAt(dstIdx, classArray[srcIdx]);
                        } else if (targetBand == rbdTargetBand) {
                            targetData.setElemFloatAt(dstIdx, rbdArray[srcIdx]);
                        } else if (targetBand == logRbrTargetBand) {
                            targetData.setElemFloatAt(dstIdx, logRbrArray[srcIdx]);
                        } else if (targetBand == deltaRviTargetBand) {
                            targetData.setElemFloatAt(dstIdx, deltaRviArray[srcIdx]);
                        } else if (targetBand == confidenceTargetBand) {
                            targetData.setElemFloatAt(dstIdx, confidenceArray[srcIdx]);
                        }
                    }
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    @Override
    public void dispose() {
        classArray = null;
        rbdArray = null;
        logRbrArray = null;
        deltaRviArray = null;
        confidenceArray = null;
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
