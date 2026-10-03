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
package eu.esa.sar.fex.gpf.water;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;

import java.awt.Rectangle;
import java.util.HashMap;
import java.util.Map;

/**
 * Fuzzy-logic (VV/VH/slope/HAND) + region-growing water/flood extent mapping,
 * a simplified non-ML version of the OPERA DSWx-S1 scheme. See
 * {@code docs/Water-Extent-Mapping-Op-Spec.md} for the full algorithm
 * specification, section references below match that document.
 * <p>
 * This is the higher-rigor sibling of {@code FloodDetectionOp}, not a
 * replacement — existing graphs referencing {@code Flood-Detection} keep
 * working.
 * <p>
 * <b>Compute model:</b> region growing (§2.3) needs whole-scene pixel
 * connectivity, which a per-tile {@code computeTile} cannot provide without
 * truncating regions at tile boundaries. This operator therefore follows the
 * same "heavy scene-global precomputation in {@code doExecute}, read-only
 * state consumed by {@code computeTileStack}" pattern already used by
 * {@code PhaseToElevationOp}: the fuzzy score, classification, and mask are
 * computed once for the full raster in {@link #doExecute}, and
 * {@link #computeTileStack} just copies the relevant slice into each tile.
 * For very large scenes this holds several full-scene float/byte arrays in
 * memory at once (documented as a known v1 scaling limitation, not silently
 * hidden).
 */
@OperatorMetadata(alias = "Water-Extent-Mapping",
        category = "Radar/SAR Applications/Land/Water Mapping",
        authors = "SAR Toolbox Team",
        version = "1.0",
        copyright = "Copyright (C) 2026 by Array Systems Computing Inc.",
        description = "Fuzzy-logic + region-growing water/flood extent mapping (OPERA DSWx-S1-style).")
public final class WaterExtentMappingOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "VV (or HH) backscatter threshold (dB) for the 50% water-membership point.",
            defaultValue = "-17.0", label = "VV Threshold (dB)")
    private double vvThreshold = -17.0;

    @Parameter(description = "VV (or HH) membership ramp steepness (dB).",
            defaultValue = "2.0", label = "VV Steepness (dB)")
    private double vvSteepness = 2.0;

    @Parameter(description = "VH (or HV) backscatter threshold (dB) for the 50% water-membership point.",
            defaultValue = "-24.0", label = "VH Threshold (dB)")
    private double vhThreshold = -24.0;

    @Parameter(description = "VH (or HV) membership ramp steepness (dB).",
            defaultValue = "2.0", label = "VH Steepness (dB)")
    private double vhSteepness = 2.0;

    @Parameter(description = "Slope (degrees) for the 50% water-membership point.",
            defaultValue = "5.0", label = "Slope Max (deg)")
    private double slopeMax = 5.0;

    @Parameter(description = "Slope membership ramp steepness (degrees).",
            defaultValue = "2.0", label = "Slope Steepness (deg)")
    private double slopeSteepness = 2.0;

    @Parameter(description = "Height Above Nearest Drainage (meters) for the 50% water-membership point.",
            defaultValue = "15.0", label = "HAND Max (m)")
    private double handMax = 15.0;

    @Parameter(description = "HAND membership ramp steepness (meters).",
            defaultValue = "5.0", label = "HAND Steepness (m)")
    private double handSteepness = 5.0;

    @Parameter(description = "Fuzzy combination weight for VV.", defaultValue = "0.35", label = "VV Weight")
    private double wVV = 0.35;

    @Parameter(description = "Fuzzy combination weight for VH.", defaultValue = "0.35", label = "VH Weight")
    private double wVH = 0.35;

    @Parameter(description = "Fuzzy combination weight for slope.", defaultValue = "0.15", label = "Slope Weight")
    private double wSlope = 0.15;

    @Parameter(description = "Fuzzy combination weight for HAND.", defaultValue = "0.15", label = "HAND Weight")
    private double wHand = 0.15;

    @Parameter(description = "Seed threshold on the fuzzy water score.",
            defaultValue = "0.5", label = "Fuzzy Threshold")
    private double fuzzyThreshold = 0.5;

    @Parameter(description = "Region-growing threshold on the fuzzy water score. Must be < Fuzzy Threshold.",
            defaultValue = "0.3", label = "Grow Threshold")
    private double growThreshold = 0.3;

    @Parameter(description = "Maximum number of region-growing BFS layers.",
            defaultValue = "50", label = "Max Grow Iterations")
    private int maxGrowIterations = 50;

    @Parameter(description = "The digital elevation model, used only if Slope Band Name is not supplied.",
            defaultValue = "SRTM 3Sec", label = "Digital Elevation Model")
    private String demName = "SRTM 3Sec";

    @Parameter(description = "DEM resampling method, used only if Slope Band Name is not supplied.",
            defaultValue = ResamplingFactory.BILINEAR_INTERPOLATION_NAME, label = "DEM Resampling Method")
    private String demResamplingMethod = ResamplingFactory.BILINEAR_INTERPOLATION_NAME;

    @Parameter(description = "Pre-collocated slope band (degrees). If empty, slope is computed internally from a DEM.",
            defaultValue = "", label = "Slope Band Name")
    private String slopeBandName = "";

    @Parameter(description = "Pre-collocated Height Above Nearest Drainage band (meters). Optional.",
            defaultValue = "", label = "HAND Band Name")
    private String handBandName = "";

    @Parameter(description = "Pre-collocated permanent-water-occurrence band (percent, 0-100). Optional, e.g. JRC Global Surface Water.",
            defaultValue = "", label = "Reference Water Band Name")
    private String referenceWaterBandName = "";

    @Parameter(description = "Threshold on the reference water occurrence band above which a water pixel is classified permanent.",
            defaultValue = "50.0", label = "Permanent Water Min (%)")
    private double permanentWaterMinPct = 50.0;

    @Parameter(description = "Emit a flooded-vegetation class based on VH-VV double-bounce enhancement. Requires a VH/HV band.",
            defaultValue = "false", label = "Output Flooded Vegetation")
    private boolean outputFloodedVegetation = false;

    @Parameter(description = "VH-VV delta (dB) above which a water pixel is classified flooded vegetation.",
            defaultValue = "3.0", label = "Flooded Vegetation Delta (dB)")
    private double floodedVegDeltaDb = 3.0;

    public static final String FWS_BAND_NAME = "fuzzy_water_score";
    public static final String CLASS_BAND_NAME = "water_class";
    public static final String MASK_BAND_NAME = "water_mask";
    public static final String SLOPE_DIAG_BAND_NAME = "slope";

    public static final byte CLASS_NO_WATER = 0;
    public static final byte CLASS_WATER = 1;
    public static final byte CLASS_PERMANENT_WATER = 2;
    public static final byte CLASS_FLOODED_VEGETATION = 3;
    /** Distinguishes "input was invalid/no-data here" from the real CLASS_NO_WATER=0. */
    public static final byte CLASS_NO_DATA = -1;

    private static final double DB_FLOOR_LINEAR = 1e-10; // avoids log10(0) for near-zero calibrated samples

    private Band vvSourceBand;
    private Band vhSourceBand; // nullable
    private Band slopeSourceBand; // resolved either from slopeBandName or the internal Compute-Slope-Aspect chain
    private Band handSourceBand; // nullable
    private Band referenceWaterSourceBand; // nullable

    private Product internalSlopeProduct; // only set when slope is computed internally; disposed after doExecute
    private boolean slopeComputedInternally = false;

    private Band fwsTargetBand;
    private Band classTargetBand;
    private Band maskTargetBand;
    private Band slopeDiagTargetBand; // only added when slopeComputedInternally

    private int width;
    private int height;

    // Full-scene precomputed results, filled once in doExecute(), read-only during computeTileStack().
    private float[] fwsArray;
    private byte[] classArray;
    private byte[] maskArray;
    private float[] slopeDiagArray;

    @Override
    public void initialize() throws OperatorException {
        try {
            if (growThreshold >= fuzzyThreshold) {
                throw new OperatorException("Grow Threshold (" + growThreshold
                        + ") must be less than Fuzzy Threshold (" + fuzzyThreshold + ").");
            }
            if (maxGrowIterations < 1) {
                throw new OperatorException("Max Grow Iterations must be at least 1.");
            }
            validatePositive("VV Steepness", vvSteepness);
            validatePositive("VH Steepness", vhSteepness);
            validatePositive("Slope Steepness", slopeSteepness);
            validatePositive("HAND Steepness", handSteepness);
            if (wVV < 0 || wVH < 0 || wSlope < 0 || wHand < 0) {
                throw new OperatorException("Fuzzy combination weights (VV/VH/Slope/HAND) must all be >= 0.");
            }
            if (wVV + wSlope <= 0) {
                // VV and slope are always active; VH/HAND may or may not be, so this is the
                // tightest check possible here without yet knowing which optional bands exist.
                throw new OperatorException("At least one of VV Weight / Slope Weight must be > 0.");
            }

            width = sourceProduct.getSceneRasterWidth();
            height = sourceProduct.getSceneRasterHeight();

            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);

            vvSourceBand = findPolBand(sourceProduct, absRoot, "vv", "hh");
            if (vvSourceBand == null) {
                throw new OperatorException("Water-Extent-Mapping requires a calibrated VV or HH backscatter band "
                        + "(unit " + Unit.INTENSITY + ", " + Unit.INTENSITY_DB + ", " + Unit.AMPLITUDE
                        + " or " + Unit.AMPLITUDE_DB + ").");
            }
            vhSourceBand = findPolBand(sourceProduct, absRoot, "vh", "hv");

            if (outputFloodedVegetation && vhSourceBand == null) {
                throw new OperatorException("Output Flooded Vegetation requires a calibrated VH or HV band, "
                        + "which was not found in the source product.");
            }

            resolveSlopeBand();
            try {
                handSourceBand = resolveOptionalBand(handBandName, "HAND Band Name");
                referenceWaterSourceBand = resolveOptionalBand(referenceWaterBandName, "Reference Water Band Name");

                createTargetProduct();
            } catch (Throwable e) {
                // resolveSlopeBand() may have already created internalSlopeProduct (a real
                // GPF.createProduct chain, potentially with its own DEM resources); the
                // framework does not call dispose() when initialize() throws, so without this
                // the sub-product would be orphaned on every failed configure/retry.
                disposeInternalSlopeProduct();
                throw e;
            }

            SystemUtils.LOG.info("Water-Extent-Mapping: co-pol=" + vvSourceBand.getName()
                    + ", cross-pol=" + (vhSourceBand != null ? vhSourceBand.getName() : "<none>")
                    + ", slope=" + slopeSourceBand.getName() + (slopeComputedInternally ? " (internal DEM)" : "")
                    + ", HAND=" + (handSourceBand != null ? handSourceBand.getName() : "<none>")
                    + ", referenceWater=" + (referenceWaterSourceBand != null ? referenceWaterSourceBand.getName() : "<none>"));

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    private static void validatePositive(final String paramLabel, final double value) {
        if (!(value > 0.0)) { // also rejects NaN
            throw new OperatorException(paramLabel + " must be > 0 (was " + value + ").");
        }
    }

    private void disposeInternalSlopeProduct() {
        if (internalSlopeProduct != null) {
            internalSlopeProduct.dispose();
            internalSlopeProduct = null;
        }
    }

    /**
     * Finds the first calibrated (intensity/amplitude, dB or linear) band whose
     * polarization matches one of {@code preferredPols}, in priority order
     * (e.g. {"vv","hh"} prefers VV, falling back to HH).
     */
    private static Band findPolBand(final Product product, final MetadataElement absRoot,
                                     final String... preferredPols) {
        for (final String wantedPol : preferredPols) {
            for (final Band band : product.getBands()) {
                final Unit.UnitType unitType = Unit.getUnitType(band);
                if (unitType != Unit.UnitType.INTENSITY && unitType != Unit.UnitType.INTENSITY_DB
                        && unitType != Unit.UnitType.AMPLITUDE && unitType != Unit.UnitType.AMPLITUDE_DB) {
                    continue;
                }
                final String pol = OperatorUtils.getBandPolarization(band.getName(), absRoot);
                if (pol != null && pol.equalsIgnoreCase(wantedPol)) {
                    return band;
                }
            }
        }
        return null;
    }

    private Band resolveOptionalBand(final String bandName, final String paramLabel) {
        if (bandName == null || bandName.isEmpty()) {
            return null;
        }
        final Band band = sourceProduct.getBand(bandName);
        if (band == null) {
            throw new OperatorException(paramLabel + " '" + bandName + "' was not found in the source product.");
        }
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

    /**
     * Resolves the slope input: either the user-supplied pre-collocated band,
     * or an internally computed one via the existing core {@code Compute-Slope-Aspect}
     * operator (snap-dem) chained in-process, matching the pattern
     * {@code PolarimetricDecompositionOp} already uses for its orientation-angle
     * correction chain. No new slope/DEM math is implemented in this class.
     */
    private void resolveSlopeBand() {
        if (slopeBandName != null && !slopeBandName.isEmpty()) {
            slopeSourceBand = resolveOptionalBand(slopeBandName, "Slope Band Name");
            return;
        }

        final Map<String, Object> slopeParams = new HashMap<>();
        slopeParams.put("demName", demName);
        slopeParams.put("demResamplingMethod", demResamplingMethod);
        internalSlopeProduct = GPF.createProduct("Compute-Slope-Aspect", slopeParams, sourceProduct);

        slopeSourceBand = internalSlopeProduct.getBand("slope");
        if (slopeSourceBand == null) {
            throw new OperatorException("Internal Compute-Slope-Aspect chain did not produce a 'slope' band.");
        }
        slopeComputedInternally = true;
    }

    private void createTargetProduct() {
        targetProduct = new Product(sourceProduct.getName() + "_WaterExtent",
                sourceProduct.getProductType(), width, height);

        ProductUtils.copyProductNodes(sourceProduct, targetProduct);

        fwsTargetBand = new Band(FWS_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
        fwsTargetBand.setUnit(Unit.INDEX);
        fwsTargetBand.setDescription("Fuzzy water score (eq. 2), pre-region-growing.");
        fwsTargetBand.setNoDataValue(Double.NaN);
        fwsTargetBand.setNoDataValueUsed(true);
        targetProduct.addBand(fwsTargetBand);

        classTargetBand = new Band(CLASS_BAND_NAME, ProductData.TYPE_INT8, width, height);
        classTargetBand.setUnit(Unit.CLASS);
        classTargetBand.setDescription("0=no water, 1=open/flood water, 2=permanent water, 3=flooded vegetation, "
                + "-1=no-data (invalid/no-data input pixel, not computed).");
        classTargetBand.setNoDataValue(CLASS_NO_DATA);
        classTargetBand.setNoDataValueUsed(true);
        targetProduct.addBand(classTargetBand);

        maskTargetBand = new Band(MASK_BAND_NAME, ProductData.TYPE_INT8, width, height);
        maskTargetBand.setDescription("1 where water_class > 0, 0 where water_class == 0, "
                + "-1 where the input was invalid/no-data.");
        maskTargetBand.setNoDataValue(-1);
        maskTargetBand.setNoDataValueUsed(true);
        targetProduct.addBand(maskTargetBand);

        if (slopeComputedInternally) {
            slopeDiagTargetBand = new Band(SLOPE_DIAG_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
            slopeDiagTargetBand.setUnit(Unit.DEGREES);
            slopeDiagTargetBand.setDescription("Slope computed internally via Compute-Slope-Aspect (diagnostic).");
            slopeDiagTargetBand.setNoDataValue(Double.NaN);
            slopeDiagTargetBand.setNoDataValueUsed(true);
            targetProduct.addBand(slopeDiagTargetBand);
        }
    }

    /**
     * Heavy, scene-global precomputation: fuzzy score (§2.1/2.2), region
     * growing (§2.3), and classification (§2.4) for the whole raster. Runs
     * once, before any tile is served; {@link #computeTileStack} only copies
     * out of the arrays computed here.
     */
    @Override
    public void doExecute(final ProgressMonitor pm) throws OperatorException {
        try {
            pm.beginTask("Computing water extent...", 100);

            final float[] vvDb = readBandAsDb(vvSourceBand);
            final float[] vhDb = (vhSourceBand != null) ? readBandAsDb(vhSourceBand) : null;
            final float[] slopeDeg = readBandRaw(slopeSourceBand);
            final float[] handM = (handSourceBand != null) ? readBandRaw(handSourceBand) : null;
            final float[] refWaterPct = (referenceWaterSourceBand != null) ? readBandRaw(referenceWaterSourceBand) : null;
            pm.worked(20);

            // Any contributing band's no-data/invalid pixel voids the whole pixel: with no
            // trustworthy input there is no basis for a confident classification one way or
            // the other, so it must come out as CLASS_NO_DATA, not silently fall through the
            // membership/threshold math (e.g. a 0 linear sample at a scene's no-data border
            // would otherwise floor to ~-100dB and read as maximal water membership).
            final boolean[] valid = computeValidityMask();
            pm.worked(10);

            fwsArray = computeFuzzyWaterScore(vvDb, vhDb, slopeDeg, handM, valid);
            pm.worked(30);

            final boolean[] grown = HysteresisRegionGrower.grow(fwsArray, width, height,
                    fuzzyThreshold, growThreshold, maxGrowIterations);
            pm.worked(20);

            classArray = classify(grown, vhDb, vvDb, refWaterPct, valid);
            maskArray = new byte[width * height];
            for (int i = 0; i < maskArray.length; i++) {
                maskArray[i] = (classArray[i] == CLASS_NO_DATA) ? (byte) -1
                        : (byte) (classArray[i] > CLASS_NO_WATER ? 1 : 0);
            }

            if (slopeComputedInternally) {
                slopeDiagArray = slopeDeg.clone();
                for (int i = 0; i < slopeDiagArray.length; i++) {
                    if (!valid[i]) {
                        slopeDiagArray[i] = Float.NaN;
                    }
                }
            }

            pm.worked(10);
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            disposeInternalSlopeProduct();
            pm.done();
        }
    }

    /**
     * A pixel is valid only if every band actually contributing to its fuzzy score is valid
     * there (per {@link org.esa.snap.core.datamodel.RasterDataNode#isPixelValid(int, int)},
     * which honours both a declared no-data value and any valid-pixel expression). HAND and
     * reference-water are included when supplied, since they do contribute a term/branch when
     * present; the optional bands are not independently nulled out per-pixel, to keep the
     * output's confidence semantics simple (either the pixel was computed from fully-trusted
     * inputs, or it is CLASS_NO_DATA — no partial-credit middle ground).
     */
    private boolean[] computeValidityMask() {
        final boolean[] valid = new boolean[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                final int i = y * width + x;
                boolean ok = vvSourceBand.isPixelValid(x, y) && slopeSourceBand.isPixelValid(x, y);
                if (ok && vhSourceBand != null) {
                    ok = vhSourceBand.isPixelValid(x, y);
                }
                if (ok && handSourceBand != null) {
                    ok = handSourceBand.isPixelValid(x, y);
                }
                if (ok && referenceWaterSourceBand != null) {
                    ok = referenceWaterSourceBand.isPixelValid(x, y);
                }
                valid[i] = ok;
            }
        }
        return valid;
    }

    /**
     * Reads a full-scene band as calibrated dB, converting from linear
     * intensity (10*log10) or linear amplitude (20*log10) as needed. Values
     * at or below {@link #DB_FLOOR_LINEAR} in linear units are floored before
     * the log to avoid -Infinity/NaN from noise-subtracted negative or
     * exactly-zero calibrated samples.
     */
    private float[] readBandAsDb(final Band band) {
        final float[] raw = readBandRaw(band);
        final Unit.UnitType unitType = Unit.getUnitType(band);
        if (unitType == Unit.UnitType.INTENSITY_DB || unitType == Unit.UnitType.AMPLITUDE_DB) {
            return raw;
        }
        final double scale = (unitType == Unit.UnitType.AMPLITUDE) ? 20.0 : 10.0; // intensity -> 10*log10, amplitude -> 20*log10
        final float[] db = new float[raw.length];
        for (int i = 0; i < raw.length; i++) {
            final double linear = Math.max(raw[i], DB_FLOOR_LINEAR);
            db[i] = (float) (scale * Math.log10(linear));
        }
        return db;
    }

    private float[] readBandRaw(final Band band) {
        final Tile fullTile = getSourceTile(band, new Rectangle(0, 0, width, height));
        return fullTile.getSamplesFloat();
    }

    private float[] computeFuzzyWaterScore(final float[] vvDb, final float[] vhDb,
                                            final float[] slopeDeg, final float[] handM,
                                            final boolean[] valid) {

        final int numTerms = 2 + (vhDb != null ? 1 : 0) + (handM != null ? 1 : 0); // VV + slope always active
        final double[] weights = new double[numTerms];
        int wi = 0;
        weights[wi++] = wVV;
        if (vhDb != null) {
            weights[wi++] = wVH;
        }
        weights[wi++] = wSlope;
        if (handM != null) {
            weights[wi] = wHand;
        }

        final float[] fws = new float[width * height];
        final double[] memberships = new double[numTerms];
        for (int i = 0; i < fws.length; i++) {
            if (!valid[i]) {
                fws[i] = Float.NaN;
                continue;
            }
            int mi = 0;
            memberships[mi++] = FuzzyMembership.sigmoid(vvDb[i], vvThreshold, vvSteepness);
            if (vhDb != null) {
                memberships[mi++] = FuzzyMembership.sigmoid(vhDb[i], vhThreshold, vhSteepness);
            }
            memberships[mi++] = FuzzyMembership.sigmoid(slopeDeg[i], slopeMax, slopeSteepness);
            if (handM != null) {
                memberships[mi] = FuzzyMembership.sigmoid(handM[i], handMax, handSteepness);
            }
            fws[i] = (float) FuzzyMembership.weightedGeometricMean(memberships, weights);
        }
        return fws;
    }

    /**
     * Classification priority order per §2.4: no-data first (voids everything else), then
     * permanent water, then (optionally) flooded vegetation, then generic open/flood water.
     */
    private byte[] classify(final boolean[] grown, final float[] vhDb, final float[] vvDb,
                             final float[] refWaterPct, final boolean[] valid) {
        final byte[] result = new byte[grown.length];
        for (int i = 0; i < grown.length; i++) {
            if (!valid[i]) {
                result[i] = CLASS_NO_DATA;
                continue;
            }
            if (!grown[i]) {
                result[i] = CLASS_NO_WATER;
                continue;
            }
            if (refWaterPct != null && refWaterPct[i] >= permanentWaterMinPct) {
                result[i] = CLASS_PERMANENT_WATER;
            } else if (outputFloodedVegetation && vhDb != null && (vhDb[i] - vvDb[i]) >= floodedVegDeltaDb) {
                result[i] = CLASS_FLOODED_VEGETATION;
            } else {
                result[i] = CLASS_WATER;
            }
        }
        return result;
    }

    @Override
    public void computeTileStack(final Map<Band, Tile> targetTiles, final Rectangle targetRectangle,
                                  final ProgressMonitor pm) throws OperatorException {
        try {
            for (final Map.Entry<Band, Tile> entry : targetTiles.entrySet()) {
                final Band targetBand = entry.getKey();
                final Tile targetTile = entry.getValue();
                final ProductData targetData = targetTile.getDataBuffer();

                final int tx0 = targetRectangle.x;
                final int ty0 = targetRectangle.y;
                final int tw = targetRectangle.width;
                final int th = targetRectangle.height;

                for (int ty = ty0; ty < ty0 + th; ty++) {
                    for (int tx = tx0; tx < tx0 + tw; tx++) {
                        final int srcIdx = ty * width + tx;
                        final int dstIdx = targetTile.getDataBufferIndex(tx, ty);

                        if (targetBand == fwsTargetBand) {
                            targetData.setElemFloatAt(dstIdx, fwsArray[srcIdx]);
                        } else if (targetBand == classTargetBand) {
                            targetData.setElemIntAt(dstIdx, classArray[srcIdx]);
                        } else if (targetBand == maskTargetBand) {
                            targetData.setElemIntAt(dstIdx, maskArray[srcIdx]);
                        } else if (targetBand == slopeDiagTargetBand) {
                            targetData.setElemFloatAt(dstIdx, slopeDiagArray[srcIdx]);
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
        fwsArray = null;
        classArray = null;
        maskArray = null;
        slopeDiagArray = null;
        disposeInternalSlopeProduct();
    }

    /**
     * Operator SPI.
     */
    public static class Spi extends OperatorSpi {
        public Spi() {
            super(WaterExtentMappingOp.class);
        }
    }
}
