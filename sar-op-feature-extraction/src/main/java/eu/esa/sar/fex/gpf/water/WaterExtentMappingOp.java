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
import com.bc.ceres.core.SubProgressMonitor;
import eu.esa.sar.fex.gpf.Backscatter;
import eu.esa.sar.fex.gpf.BandSelector;
import eu.esa.sar.fex.gpf.SampleReader;
import eu.esa.sar.fex.gpf.ScenePass;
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
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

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
 * connectivity. {@link #doExecute} therefore makes one tile-by-tile pass that
 * reduces the scene to a state of one byte per pixel and grows the regions in
 * that map. {@link #computeTileStack} recomputes the score from the source
 * tiles, so no source or score raster is held in memory.
 * <p>
 * <b>Flooded vegetation:</b> water under a canopy is not dark. The double
 * bounce between the water surface and the stems raises the co-pol backscatter
 * much more than the cross-pol, so these pixels fail the open-water score and
 * are found by a separate rule: bright co-pol, a high co-pol/cross-pol ratio,
 * terrain that can flood, and connection to detected water. The last condition
 * is needed because bare soil can show the same ratio.
 */
@OperatorMetadata(alias = "Water-Extent-Mapping",
        category = "Radar/SAR Applications/Land",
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

    @Parameter(description = "Emit a flooded-vegetation class (double bounce) next to detected water. Requires a VH/HV band.",
            defaultValue = "false", label = "Output Flooded Vegetation")
    private boolean outputFloodedVegetation = false;

    @Parameter(description = "Co-pol minus cross-pol backscatter (dB) at or above which a pixel can be flooded vegetation.",
            defaultValue = "8.0", label = "Flooded Vegetation Ratio (dB)")
    private double floodedVegDeltaDb = 8.0;

    @Parameter(description = "Co-pol backscatter (dB) at or above which a pixel can be flooded vegetation.",
            defaultValue = "-10.0", label = "Flooded Vegetation Co-Pol Min (dB)")
    private double floodedVegCoPolMinDb = -10.0;

    @Parameter(description = "Pixels allowed between detected water and flooded vegetation. The backscatter passes through "
            + "land-like values at their border.",
            defaultValue = "3", interval = "[0, 20]", label = "Flooded Vegetation Max Gap (pixels)")
    private int floodedVegMaxGap = 3;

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

    private Product internalSlopeProduct; // only set when slope is computed internally; read until dispose()
    private boolean slopeComputedInternally = false;

    private Band fwsTargetBand;
    private Band classTargetBand;
    private Band maskTargetBand;
    private Band slopeDiagTargetBand; // only added when slopeComputedInternally

    private int width;
    private int height;

    // States of the scene map; candidates that no region reached count as no water.
    private static final byte STATE_NO_DATA = -1;
    private static final byte STATE_NONE = 0;
    private static final byte STATE_WATER_CANDIDATE = 1;
    private static final byte STATE_WATER = 2;
    private static final byte STATE_VEGETATION_CANDIDATE = 3;
    private static final byte STATE_VEGETATION = 4;

    // One state per pixel, filled once in doExecute(), read-only during computeTileStack().
    private byte[] states;

    @Override
    public void initialize() throws OperatorException {
        try {
            if (!(growThreshold < fuzzyThreshold)) { // also rejects NaN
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
            validateFinite("VV Threshold", vvThreshold);
            validateFinite("VH Threshold", vhThreshold);
            validateFinite("Max Slope", slopeMax);
            validateFinite("Max HAND", handMax);
            validateFinite("Permanent Water Min", permanentWaterMinPct);
            validatePositive("Flooded Vegetation Ratio", floodedVegDeltaDb);
            validateFinite("Flooded Vegetation Co-Pol Min", floodedVegCoPolMinDb);
            if (floodedVegMaxGap < 0 || floodedVegMaxGap > 20) {
                throw new OperatorException("Flooded Vegetation Max Gap must be in [0, 20].");
            }
            if (!(wVV >= 0 && wVH >= 0 && wSlope >= 0 && wHand >= 0)) {
                throw new OperatorException("Fuzzy combination weights (VV/VH/Slope/HAND) must all be >= 0.");
            }
            if (wVV + wSlope <= 0) {
                // VV and slope are always active; VH/HAND may or may not be, so this is the
                // tightest check possible here without yet knowing which optional bands exist.
                throw new OperatorException("At least one of VV Weight / Slope Weight must be > 0.");
            }

            width = sourceProduct.getSceneRasterWidth();
            height = sourceProduct.getSceneRasterHeight();
            ScenePass.checkSize(width, height);

            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);

            vvSourceBand = BandSelector.findByPolarization(sourceProduct, absRoot, "vv", "hh");
            if (vvSourceBand == null) {
                throw new OperatorException("Water-Extent-Mapping requires a calibrated VV or HH backscatter band "
                        + "(unit " + Unit.INTENSITY + ", " + Unit.INTENSITY_DB + ", " + Unit.AMPLITUDE
                        + " or " + Unit.AMPLITUDE_DB + ").");
            }
            vhSourceBand = BandSelector.findCrossPol(sourceProduct, absRoot, vvSourceBand);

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

    private static void validateFinite(final String paramLabel, final double value) {
        if (!Double.isFinite(value)) {
            throw new OperatorException(paramLabel + " must be a number (was " + value + ").");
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
            slopeDiagTargetBand.setDescription("Slope from Compute-Slope-Aspect. NaN where the DEM has no height; "
                    + "the water score uses 0 there.");
            slopeDiagTargetBand.setNoDataValue(Double.NaN);
            slopeDiagTargetBand.setNoDataValueUsed(true);
            targetProduct.addBand(slopeDiagTargetBand);
        }
    }

    /** Scene-wide pass: score (§2.1/2.2) to pixel state, then region growing (§2.3). */
    @Override
    public void doExecute(final ProgressMonitor pm) throws OperatorException {
        pm.beginTask("Computing water extent...", 100);
        try {
            final byte[] map = ScenePass.createStateArray(width, height);
            final List<Rectangle> tiles = ScenePass.getTiles(width, height);
            ScenePass.run(tiles, SubProgressMonitor.create(pm, 80), (tileIndex, r) -> {
                final PixelSource source = new PixelSource(r);
                for (int y = r.y; y < r.y + r.height; y++) {
                    for (int x = r.x; x < r.x + r.width; x++) {
                        map[y * width + x] = source.read(x, y) ? source.getInitialState() : STATE_NO_DATA;
                    }
                }
            });

            HysteresisRegionGrower.grow(map, width, height,
                    STATE_WATER, STATE_WATER_CANDIDATE, STATE_WATER, maxGrowIterations);
            if (outputFloodedVegetation) {
                ScenePass.run(tiles, SubProgressMonitor.create(pm, 10), (tileIndex, r) -> startVegetation(map, r));
                HysteresisRegionGrower.grow(map, width, height,
                        STATE_VEGETATION, STATE_VEGETATION_CANDIDATE, STATE_VEGETATION, Integer.MAX_VALUE);
            }
            states = map;
        } catch (CancellationException e) {
            throw e; // the dialogs report this type as cancelled, not as an error
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    /** Marks the vegetation candidates that have water within the allowed gap. Water is not changed. */
    private void startVegetation(final byte[] map, final Rectangle r) {
        final int reach = floodedVegMaxGap + 1;
        for (int y = r.y; y < r.y + r.height; y++) {
            for (int x = r.x; x < r.x + r.width; x++) {
                if (map[y * width + x] == STATE_VEGETATION_CANDIDATE && hasWaterWithin(map, x, y, reach)) {
                    map[y * width + x] = STATE_VEGETATION;
                }
            }
        }
    }

    private boolean hasWaterWithin(final byte[] map, final int x, final int y, final int reach) {
        for (int ny = Math.max(0, y - reach); ny <= Math.min(height - 1, y + reach); ny++) {
            for (int nx = Math.max(0, x - reach); nx <= Math.min(width - 1, x + reach); nx++) {
                if (map[ny * width + nx] == STATE_WATER) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The inputs of one tile and the score of the current pixel. A pixel is valid only if every band that
     * contributes to it is valid there and has a finite value: a missing input is no basis for a class.
     */
    private final class PixelSource {
        private final SampleReader vvTile;
        private final SampleReader vhTile;
        private final SampleReader slopeTile;
        private final SampleReader handTile;
        private final SampleReader referenceTile;
        private final Unit.UnitType vvUnit = Unit.getUnitType(vvSourceBand);
        private final Unit.UnitType vhUnit = vhSourceBand != null ? Unit.getUnitType(vhSourceBand) : null;
        private final double[] weights;
        private final double[] weightsWithoutHand;
        private final double[] memberships;

        private double vvDb;
        private double vhDb;
        private double slope;         // NaN where the DEM has no height
        private double slopeForScore;
        private boolean vhEmpty;
        private double hand;           // NaN where the band has no value, as over the sea; not used there
        private double referenceWater; // NaN where the band has no value: not permanent water
        private float score;

        PixelSource(final Rectangle rectangle) {
            vvTile = new SampleReader(WaterExtentMappingOp.this, vvSourceBand, rectangle);
            slopeTile = new SampleReader(WaterExtentMappingOp.this, slopeSourceBand, rectangle);
            vhTile = vhSourceBand != null ? new SampleReader(WaterExtentMappingOp.this, vhSourceBand, rectangle) : null;
            handTile = handSourceBand != null ? new SampleReader(WaterExtentMappingOp.this, handSourceBand, rectangle) : null;
            referenceTile = referenceWaterSourceBand != null
                    ? new SampleReader(WaterExtentMappingOp.this, referenceWaterSourceBand, rectangle) : null;

            final double[] all = {wVV, wSlope, wVH, wHand};
            final boolean[] active = {true, true, vhTile != null, handTile != null};
            int n = 0;
            for (int i = 0; i < all.length; i++) {
                if (active[i]) {
                    all[n++] = all[i];
                }
            }
            weights = Arrays.copyOf(all, n);
            memberships = new double[n];
            weightsWithoutHand = weights.clone();
            if (handTile != null) {
                weightsWithoutHand[n - 1] = 0.0;
            }
        }

        /** Reads a pixel and computes its score; false if an input is missing. */
        boolean read(final int x, final int y) {
            final double vv = vvTile.read(x, y);
            final double vh = vhTile != null ? vhTile.read(x, y) : 0.0;
            vhEmpty = vhTile == null || Backscatter.isEmpty(vh, vhUnit);
            if (vhEmpty && Backscatter.isEmpty(vv, vvUnit)) {
                return false; // fill value, such as the border of a scene, that is not declared as no-data
            }
            vvDb = Backscatter.toIntensityDb(vv, vvUnit, DB_FLOOR_LINEAR);
            slope = slopeTile.read(x, y);
            if (!Double.isFinite(vvDb)) {
                return false;
            }
            slopeForScore = slope;
            if (Double.isNaN(slope)) {
                if (!slopeComputedInternally) {
                    return false;
                }
                // many DEMs have no height over the sea; the backscatter decides there
                slopeForScore = 0.0;
            }
            int n = 0;
            memberships[n++] = FuzzyMembership.sigmoid(vvDb, vvThreshold, vvSteepness);
            memberships[n++] = FuzzyMembership.sigmoid(slopeForScore, slopeMax, slopeSteepness);
            if (vhTile != null) {
                vhDb = Backscatter.toIntensityDb(vh, vhUnit, DB_FLOOR_LINEAR);
                if (!Double.isFinite(vhDb)) {
                    return false;
                }
                memberships[n++] = FuzzyMembership.sigmoid(vhDb, vhThreshold, vhSteepness);
            }
            if (handTile != null) {
                hand = handTile.read(x, y);
                memberships[n] = Double.isNaN(hand) ? 1.0 : FuzzyMembership.sigmoid(hand, handMax, handSteepness);
            }
            if (referenceTile != null) {
                referenceWater = referenceTile.read(x, y);
            }
            score = (float) FuzzyMembership.weightedGeometricMean(memberships,
                    handTile != null && Double.isNaN(hand) ? weightsWithoutHand : weights);
            return true;
        }

        byte getInitialState() {
            if (score >= fuzzyThreshold) {
                return STATE_WATER;
            }
            if (score >= growThreshold) {
                return STATE_WATER_CANDIDATE;
            }
            return outputFloodedVegetation && isFloodedVegetationCandidate()
                    ? STATE_VEGETATION_CANDIDATE : STATE_NONE;
        }

        private boolean isFloodedVegetationCandidate() {
            return !vhEmpty && vvDb >= floodedVegCoPolMinDb && vvDb - vhDb >= floodedVegDeltaDb
                    && slopeForScore <= slopeMax && (handTile == null || !(hand > handMax));
        }

        /** Class of the current pixel, §2.4. */
        byte getWaterClass(final byte state) {
            switch (state) {
                case STATE_WATER:
                    return referenceTile != null && referenceWater >= permanentWaterMinPct
                            ? CLASS_PERMANENT_WATER : CLASS_WATER;
                case STATE_VEGETATION:
                    return CLASS_FLOODED_VEGETATION;
                default:
                    return CLASS_NO_WATER;
            }
        }
    }

    @Override
    public void computeTileStack(final Map<Band, Tile> targetTiles, final Rectangle targetRectangle,
                                  final ProgressMonitor pm) throws OperatorException {
        try {
            final PixelSource source = new PixelSource(targetRectangle);
            final Tile scoreTile = targetTiles.get(fwsTargetBand);
            final Tile classTile = targetTiles.get(classTargetBand);
            final Tile maskTile = targetTiles.get(maskTargetBand);
            final Tile slopeTile = slopeDiagTargetBand != null ? targetTiles.get(slopeDiagTargetBand) : null;

            for (int y = targetRectangle.y; y < targetRectangle.y + targetRectangle.height; y++) {
                for (int x = targetRectangle.x; x < targetRectangle.x + targetRectangle.width; x++) {
                    final boolean valid = source.read(x, y);
                    final byte waterClass = valid ? source.getWaterClass(states[y * width + x]) : CLASS_NO_DATA;
                    if (scoreTile != null) {
                        scoreTile.setSample(x, y, valid ? source.score : Float.NaN);
                    }
                    if (classTile != null) {
                        classTile.setSample(x, y, waterClass);
                    }
                    if (maskTile != null) {
                        maskTile.setSample(x, y, valid ? (waterClass > CLASS_NO_WATER ? 1 : 0) : -1);
                    }
                    if (slopeTile != null) {
                        slopeTile.setSample(x, y, valid ? source.slope : Double.NaN);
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
