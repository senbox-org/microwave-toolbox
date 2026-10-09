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
package eu.esa.sar.fex.gpf.snow;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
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
import org.esa.snap.engine_utilities.gpf.OperatorUtils;

import java.awt.Rectangle;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Wet-snow detection via the Nagler &amp; Rott (2000) change-detection method: a
 * current-scene co-pol backscatter band compared against a composite of one
 * or more snow-free/dry-snow reference acquisitions of the same area, dB
 * ratio thresholded at (by default) -3 dB. See
 * {@code docs/Wet-Snow-Mapping-Op-Spec.md} for the full algorithm
 * specification; section references below match that document.
 * <p>
 * <b>Compute model:</b> fully per-pixel, no cross-pixel dependency, so this
 * is a plain tile-streamed {@link #computeTileStack}, the same pattern
 * {@code DamageProxyMapOp} uses.
 * <p>
 * <b>Scope boundary, repeated from the spec's §1</b>: this detects wet snow
 * specifically, not snow-covered-area in general - dry snow is nearly
 * transparent to C-band radar, indistinguishable from bare ground by this
 * method. A {@code NOT_WET_SNOW} pixel may be bare ground, dry snow, or
 * anything else this method cannot tell apart.
 */
@OperatorMetadata(alias = "Wet-Snow-Mapping",
        category = "Radar/SAR Applications/Snow",
        authors = "SAR Toolbox Team",
        version = "1.0",
        copyright = "Copyright (C) 2026 by Array Systems Computing Inc.",
        description = "Wet-snow detection via Nagler & Rott change-detection against a snow-free/dry-snow reference composite.")
public final class WetSnowMappingOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "Current scene's co-pol backscatter band. If empty, auto-detected (VV preferred, then HH).",
            defaultValue = "", label = "Source Band")
    private String sourceBandName = "";

    @Parameter(description = "One or more collocated co-pol bands of the same area, acquired snow-free or during "
            + "a confirmed dry-snow period. Averaged in linear units (eq. 1).", label = "Reference Bands")
    private String[] referenceBandNames = null;

    @Parameter(description = "Optional pre-collocated binary mask (e.g. forest canopy, layover/shadow). "
            + "Flagged pixels are classified UNRELIABLE rather than tested against the threshold.",
            defaultValue = "", label = "Unreliable Mask Band")
    private String unreliableMaskBandName = "";

    @Parameter(description = "delta_dB threshold (eq. 2) at or below which a pixel is classified wet snow. "
            + "Must be negative.", defaultValue = "-3.0", label = "Wet Snow Threshold (dB)")
    private double wetSnowThresholdDb = -3.0;

    @Parameter(description = "delta_dB distance from the threshold (eq. 3) mapped to a normalized confidence of 1.0.",
            defaultValue = "3.0", label = "Confidence Norm (dB)")
    private double confidenceNormDb = 3.0;

    @Parameter(description = "Emit the delta_db diagnostic band.", defaultValue = "true", label = "Output Delta Band")
    private boolean outputDeltaBand = true;

    @Parameter(description = "Emit the wet_snow_confidence band.", defaultValue = "true", label = "Output Confidence")
    private boolean outputConfidence = true;

    public static final String CLASS_BAND_NAME = "wet_snow_class";
    public static final String DELTA_DB_BAND_NAME = "delta_db";
    public static final String CONFIDENCE_BAND_NAME = "wet_snow_confidence";

    public static final byte CLASS_NOT_WET_SNOW = 0;
    public static final byte CLASS_WET_SNOW = 1;
    public static final byte CLASS_UNRELIABLE = 2;
    /** Distinguishes "input was invalid/no-data here" from the real CLASS_NOT_WET_SNOW=0. */
    public static final byte CLASS_NO_DATA = -1;

    /** Floor (linear intensity) applied before log10, avoiding -Infinity/NaN from a noise-subtracted/zero sample. */
    private static final double EPSILON_LINEAR = 1e-10;

    private Band sourceBand;
    private Band[] referenceBands;
    private Band unreliableMaskBand; // nullable

    private Band classTargetBand;
    private Band deltaTargetBand; // nullable
    private Band confidenceTargetBand; // nullable

    private int width;
    private int height;

    @Override
    public void initialize() throws OperatorException {
        try {
            if (!(wetSnowThresholdDb < 0.0)) {
                throw new OperatorException("Wet Snow Threshold (dB) must be negative (was "
                        + wetSnowThresholdDb + ").");
            }
            if (!(confidenceNormDb > 0.0)) {
                throw new OperatorException("Confidence Norm (dB) must be > 0 (was " + confidenceNormDb + ").");
            }
            if (referenceBandNames == null || referenceBandNames.length == 0) {
                throw new OperatorException("Wet-Snow-Mapping requires at least one Reference Band.");
            }

            width = sourceProduct.getSceneRasterWidth();
            height = sourceProduct.getSceneRasterHeight();

            // Reference bands are resolved FIRST, not after source-band auto-detection: this
            // operator's core use case (per spec §3) is a single collocated stack where the
            // current scene AND every reference acquisition are all the same polarization (e.g.
            // all VV) - so "the first calibrated VV band found" is ambiguous between the actual
            // source and any reference unless references are already known and excluded from
            // candidacy below.
            final Set<String> referenceBandNameSet = new HashSet<>();
            referenceBands = new Band[referenceBandNames.length];
            for (int i = 0; i < referenceBandNames.length; i++) {
                referenceBands[i] = getRequiredBand(referenceBandNames[i], "Reference Bands");
                validateCollocated(referenceBands[i], "Reference Bands");
                if (!referenceBandNameSet.add(referenceBands[i].getName())) {
                    throw new OperatorException("Reference Bands contains a duplicate entry: '"
                            + referenceBands[i].getName() + "'. Each reference acquisition must be listed once "
                            + "(a duplicate would silently double-weight it in the composite average).");
                }
            }

            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);
            sourceBand = sourceBandName.isEmpty()
                    ? findCoPolBand(sourceProduct, absRoot, referenceBandNameSet)
                    : getRequiredBand(sourceBandName, "Source Band");
            if (sourceBand == null) {
                throw new OperatorException("Wet-Snow-Mapping requires a calibrated VV or HH backscatter band, "
                        + "besides the Reference Bands, (unit " + Unit.INTENSITY + ", " + Unit.INTENSITY_DB + ", "
                        + Unit.AMPLITUDE + " or " + Unit.AMPLITUDE_DB + ").");
            }
            validateCollocated(sourceBand, "Source Band");
            if (referenceBandNameSet.contains(sourceBand.getName())) {
                throw new OperatorException("Source Band ('" + sourceBand.getName() + "') must not also be one "
                        + "of the Reference Bands - every pixel would get a ~0 dB delta against itself, "
                        + "silently masking real wet-snow detection scene-wide instead of raising an error.");
            }

            unreliableMaskBand = resolveOptionalBand(unreliableMaskBandName, "Unreliable Mask Band");

            createTargetProduct();

            final StringBuilder refNames = new StringBuilder();
            for (final Band b : referenceBands) {
                if (refNames.length() > 0) {
                    refNames.append(", ");
                }
                refNames.append(b.getName());
            }
            SystemUtils.LOG.info("Wet-Snow-Mapping: source=" + sourceBand.getName() + ", references=["
                    + refNames + "], unreliableMask="
                    + (unreliableMaskBand != null ? unreliableMaskBand.getName() : "<none>"));

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /**
     * Prefers VV then HH, the same priority order {@code WaterExtentMappingOp}/{@code BathymetryRetrievalOp}
     * use - but excluding {@code excludeNames} (the already-resolved Reference Bands) from candidacy, and
     * rejecting as ambiguous if more than one calibrated band of the preferred polarization remains after
     * that exclusion (directing the user to set Source Band explicitly), rather than silently returning
     * the first match in iteration order. Without the exclusion, a multi-date VV stack - this operator's
     * own core use case per spec §3 - would see every reference acquisition as an equally-valid "VV band"
     * candidate for the CURRENT scene too.
     */
    private static Band findCoPolBand(final Product product, final MetadataElement absRoot,
                                       final Set<String> excludeNames) {
        for (final String wantedPol : new String[]{"vv", "hh"}) {
            Band match = null;
            for (final Band band : product.getBands()) {
                if (!isCalibratedUnit(band) || excludeNames.contains(band.getName())) {
                    continue;
                }
                final String pol = OperatorUtils.getBandPolarization(band.getName(), absRoot);
                if (pol != null && pol.equalsIgnoreCase(wantedPol)) {
                    if (match != null) {
                        throw new OperatorException("Ambiguous Source Band: more than one calibrated '"
                                + wantedPol + "' band found besides the Reference Bands - '" + match.getName()
                                + "' and '" + band.getName() + "'. Set the 'Source Band' parameter explicitly.");
                    }
                    match = band;
                }
            }
            if (match != null) {
                return match;
            }
        }
        return null;
    }

    private static boolean isCalibratedUnit(final Band band) {
        final Unit.UnitType unitType = Unit.getUnitType(band);
        return unitType == Unit.UnitType.INTENSITY || unitType == Unit.UnitType.INTENSITY_DB
                || unitType == Unit.UnitType.AMPLITUDE || unitType == Unit.UnitType.AMPLITUDE_DB;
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
        targetProduct = new Product(sourceProduct.getName() + "_WetSnow",
                sourceProduct.getProductType(), width, height);
        ProductUtils.copyProductNodes(sourceProduct, targetProduct);

        classTargetBand = new Band(CLASS_BAND_NAME, ProductData.TYPE_INT8, width, height);
        classTargetBand.setUnit(Unit.CLASS);
        classTargetBand.setDescription("-1=no-data (invalid input, not computed), 0=not wet snow (bare ground, "
                + "dry snow, or anything else this method cannot distinguish - see the operator's scope boundary), "
                + "1=wet snow, 2=unreliable (flagged by the optional mask band).");
        classTargetBand.setNoDataValue(CLASS_NO_DATA);
        classTargetBand.setNoDataValueUsed(true);
        targetProduct.addBand(classTargetBand);

        if (outputDeltaBand) {
            deltaTargetBand = new Band(DELTA_DB_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
            deltaTargetBand.setUnit(Unit.DB);
            deltaTargetBand.setDescription("Current scene minus reference-composite backscatter, dB (eq. 2). "
                    + "Negative values indicate a backscatter drop relative to the reference.");
            deltaTargetBand.setNoDataValue(Double.NaN);
            deltaTargetBand.setNoDataValueUsed(true);
            targetProduct.addBand(deltaTargetBand);
        }

        if (outputConfidence) {
            confidenceTargetBand = new Band(CONFIDENCE_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
            confidenceTargetBand.setUnit(Unit.INDEX);
            confidenceTargetBand.setDescription("Normalized distance from the wet-snow threshold (eq. 3), [0,1]. "
                    + "Not a calibrated probability.");
            confidenceTargetBand.setNoDataValue(Double.NaN);
            confidenceTargetBand.setNoDataValueUsed(true);
            targetProduct.addBand(confidenceTargetBand);
        }
    }

    @Override
    public void computeTileStack(final Map<Band, Tile> targetTiles, final Rectangle targetRectangle,
                                  final ProgressMonitor pm) throws OperatorException {
        try {
            final Tile sourceTile = getSourceTile(sourceBand, targetRectangle);
            final Tile[] referenceTiles = new Tile[referenceBands.length];
            for (int i = 0; i < referenceBands.length; i++) {
                referenceTiles[i] = getSourceTile(referenceBands[i], targetRectangle);
            }
            final Tile unreliableMaskTile = (unreliableMaskBand != null)
                    ? getSourceTile(unreliableMaskBand, targetRectangle) : null;

            final Unit.UnitType sourceUnit = Unit.getUnitType(sourceBand);
            final Unit.UnitType[] referenceUnits = new Unit.UnitType[referenceBands.length];
            for (int i = 0; i < referenceBands.length; i++) {
                referenceUnits[i] = Unit.getUnitType(referenceBands[i]);
            }

            final int x0 = targetRectangle.x;
            final int y0 = targetRectangle.y;
            final int w = targetRectangle.width;
            final int h = targetRectangle.height;

            final double[] refLinear = new double[referenceBands.length];
            final boolean[] refValid = new boolean[referenceBands.length];

            for (int y = y0; y < y0 + h; y++) {
                for (int x = x0; x < x0 + w; x++) {

                    boolean anyReferenceValid = false;
                    for (int i = 0; i < referenceBands.length; i++) {
                        final double refSample = referenceTiles[i].getSampleDouble(x, y);
                        // isPixelValid() alone is not trusted here: it honours a band's declared
                        // no-data value/valid-pixel expression, but says nothing about a raw NaN
                        // sample that configuration doesn't happen to flag. A NaN that slipped
                        // through would otherwise reach Math.max(NaN, EPSILON_LINEAR) - which
                        // Java defines as NaN, NOT the epsilon floor - and propagate to a NaN
                        // deltaDb that WetSnowDetector.classify silently reads as
                        // NOT_WET_SNOW (NaN <= threshold is false in Java), not NO_DATA.
                        final boolean valid = referenceBands[i].isPixelValid(x, y) && !Double.isNaN(refSample);
                        refValid[i] = valid;
                        if (valid) {
                            refLinear[i] = toLinearIntensity(refSample, referenceUnits[i]);
                            anyReferenceValid = true;
                        }
                    }

                    final double sourceSample = sourceTile.getSampleDouble(x, y);
                    final boolean sourceValid = sourceBand.isPixelValid(x, y) && !Double.isNaN(sourceSample);

                    // Any invalid/no-data input voids the pixel outright: a raw no-data sample
                    // (commonly 0) would otherwise floor to a spuriously large negative dB and
                    // read as a confidently-wrong wet-snow detection, exactly the failure mode
                    // every sibling operator in this batch had to fix after the fact - built in
                    // from the start here instead.
                    if (!sourceValid || !anyReferenceValid) {
                        writeIfPresent(targetTiles, classTargetBand, x, y, CLASS_NO_DATA);
                        writeIfPresent(targetTiles, deltaTargetBand, x, y, Double.NaN);
                        writeIfPresent(targetTiles, confidenceTargetBand, x, y, Double.NaN);
                        continue;
                    }

                    final double referenceCompositeLinear =
                            WetSnowDetector.referenceCompositeLinearIntensity(refLinear, refValid);
                    final double referenceCompositeDb = toDbFromLinearIntensity(referenceCompositeLinear);

                    final double sourceLinear = toLinearIntensity(sourceSample, sourceUnit);
                    final double sourceDb = toDbFromLinearIntensity(sourceLinear);

                    final double deltaDb = WetSnowDetector.deltaDb(sourceDb, referenceCompositeDb);
                    final double confidence =
                            WetSnowDetector.confidence(deltaDb, wetSnowThresholdDb, confidenceNormDb);

                    final boolean unreliable = unreliableMaskTile != null
                            && unreliableMaskTile.getSampleInt(x, y) != 0;

                    final byte wetSnowClass = unreliable
                            ? CLASS_UNRELIABLE
                            : WetSnowDetector.classify(deltaDb, wetSnowThresholdDb);

                    writeIfPresent(targetTiles, classTargetBand, x, y, wetSnowClass);
                    writeIfPresent(targetTiles, deltaTargetBand, x, y, deltaDb);
                    writeIfPresent(targetTiles, confidenceTargetBand, x, y, confidence);
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    private static void writeIfPresent(final Map<Band, Tile> targetTiles, final Band band,
                                        final int x, final int y, final double value) {
        if (band == null) {
            return;
        }
        final Tile tile = targetTiles.get(band);
        if (tile != null) {
            tile.getDataBuffer().setElemDoubleAt(tile.getDataBufferIndex(x, y), value);
        }
    }

    /**
     * Converts a raw sample to linear intensity (power), the common basis both the dB
     * conversion and eq. 1's averaging need: amplitude is squared to its intensity-equivalent,
     * and a value already in dB (intensity or amplitude dB are numerically the same power-ratio
     * dB, the same equivalence {@code DamageProxyMapOp#toDb} relies on) is converted back to
     * linear via {@code 10^(dB/10)}.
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

    /**
     * Operator SPI.
     */
    public static class Spi extends OperatorSpi {
        public Spi() {
            super(WetSnowMappingOp.class);
        }
    }
}
