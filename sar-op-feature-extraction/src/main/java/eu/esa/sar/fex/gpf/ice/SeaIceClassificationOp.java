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
package eu.esa.sar.fex.gpf.ice;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.fex.gpf.Backscatter;
import eu.esa.sar.fex.gpf.BandSelector;
import eu.esa.sar.fex.gpf.SampleReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.RasterDataNode;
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
import java.util.Map;

/**
 * Incidence-angle-normalized HH/HV (or VV/VH) threshold cascade + optional
 * GLCM texture for 3-class (+ ambiguous) sea-ice classification. See
 * {@code docs/Sea-Ice-Classification-Op-Spec.md} for the full algorithm
 * specification and the explicit low-confidence caveat in its §1 — this is
 * a deliberately classical (non-ML) classifier that plateaus at 3 coarse
 * classes, not a substitute for the CNN-based literature.
 * <p>
 * <b>Compute model:</b> fully per-pixel, plain tile-streamed
 * {@link #computeTileStack}, same as {@code DamageProxyMapOp}.
 * <p>
 * <b>Unit generalization beyond the spec's Inputs section:</b> the spec
 * text names only {@code Unit.INTENSITY_DB}/{@code Unit.AMPLITUDE_DB} as
 * accepted co-/cross-pol units. This implementation also accepts linear
 * {@code Unit.INTENSITY}/{@code Unit.AMPLITUDE}, converted by {@link Backscatter}.
 */
@OperatorMetadata(alias = "Sea-Ice-Classification",
        category = "Radar/SAR Applications/Ice",
        authors = "SAR Toolbox Team",
        version = "1.0",
        copyright = "Copyright (C) 2026 by Array Systems Computing Inc.",
        description = "Classical (non-ML) dual-pol threshold cascade for 3-class sea-ice type classification.")
public final class SeaIceClassificationOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "Co-pol (HH preferred, else VV) backscatter band. If empty, auto-detected.",
            defaultValue = "", label = "Co-Pol Band")
    private String coPolBandName = "";

    @Parameter(description = "Cross-pol (HV preferred, else VH) backscatter band. If empty, auto-detected.",
            defaultValue = "", label = "Cross-Pol Band")
    private String crossPolBandName = "";

    @Parameter(description = "Local incidence angle band or tie-point grid. If empty, auto-detected; "
            + "if none is found, incidence-angle normalization is disabled with a warning.",
            defaultValue = "", label = "Incidence Angle Band")
    private String incidenceAngleBandName = "";

    @Parameter(description = "Apply eq. 1 incidence-angle normalization before classification.",
            defaultValue = "true", label = "Incidence Angle Normalization")
    private boolean incidenceAngleNormalization = true;

    @Parameter(description = "Exponent n in eq. 1. Literature reports roughly 1-2 depending on ice type.",
            defaultValue = "1.0", label = "Normalization Exponent")
    private double normalizationExponent = 1.0;

    @Parameter(description = "Reference incidence angle (degrees) in eq. 1.",
            defaultValue = "30.0", label = "Reference Incidence Angle (deg)")
    private double referenceIncidenceAngle = 30.0;

    @Parameter(description = "Cross-pol threshold (dB) for the open-water rule.",
            defaultValue = "-24.0", label = "HV Open Water Max (dB)")
    private double hvOpenWaterMax = -24.0;

    @Parameter(description = "Co-pol threshold (dB) for the open-water rule.",
            defaultValue = "-16.0", label = "HH Open Water Max (dB)")
    private double hhOpenWaterMax = -16.0;

    @Parameter(description = "Cross-pol threshold (dB) for the deformed-ice rule.",
            defaultValue = "-16.0", label = "HV Deformed Min (dB)")
    private double hvDeformedMin = -16.0;

    @Parameter(description = "Use an upstream GLCM Contrast band in the rule cascade.",
            defaultValue = "true", label = "Use Texture Features")
    private boolean useTextureFeatures = true;

    @Parameter(description = "Prefix used to locate '<prefix>_Contrast'. If empty, the co-pol band name is used.",
            defaultValue = "", label = "Texture Band Prefix")
    private String textureBandPrefix = "";

    @Parameter(description = "GLCM Contrast threshold for the open-water rule. Inactive (null) until user-calibrated.",
            label = "Contrast Open Water Max")
    private Double contrastOpenWaterMax = null;

    @Parameter(description = "GLCM Contrast threshold for the deformed-ice rule. Inactive (null) until user-calibrated.",
            label = "Contrast Deformed Min")
    private Double contrastDeformedMin = null;

    @Parameter(description = "Optional pre-collocated wind-speed band (m/s), e.g. from Wind-Field-Estimation.",
            defaultValue = "", label = "Wind Speed Band")
    private String windSpeedBandName = "";

    @Parameter(description = "Below this wind speed (m/s), open-water/level-ice pixels are flagged ambiguous.",
            defaultValue = "3.0", label = "Low Wind Threshold (m/s)")
    private double lowWindThreshold = 3.0;

    @Parameter(description = "dB distance to a backscatter threshold mapped to confidence 1.0.",
            defaultValue = "5.0", label = "Confidence Norm (dB)")
    private double confidenceNormDb = 5.0;

    @Parameter(description = "GLCM-contrast-unit distance to a texture threshold mapped to confidence 1.0. "
            + "Only matters when Contrast Open Water Max / Contrast Deformed Min are set: a separate "
            + "normalizer is needed because contrast units are not dB and have no fixed physical scale "
            + "(the literature notes absolute GLCM contrast is scene/quantization-dependent).",
            defaultValue = "20.0", label = "Confidence Norm (Contrast)")
    private double confidenceNormContrast = 20.0;

    @Parameter(description = "Emit the confidence band.", defaultValue = "true", label = "Output Confidence")
    private boolean outputConfidence = true;

    public static final String ICE_CLASS_BAND_NAME = "ice_class";
    public static final String ICE_CLASS_CONFIDENCE_BAND_NAME = "ice_class_confidence";
    public static final String CO_POL_NORMALIZED_BAND_NAME = "co_pol_normalized";
    public static final String CROSS_POL_NORMALIZED_BAND_NAME = "cross_pol_normalized";

    /** Distinguishes "input was invalid/no-data here" from a real rule-cascade class (0-3). */
    public static final byte CLASS_NO_DATA = -1;

    private static final String[] INCIDENCE_ANGLE_BAND_FALLBACKS = {
            "incidenceAngleFromEllipsoid", "localIncidenceAngle", "projectedLocalIncidenceAngle"
    }; // names RangeDopplerGeocodingOp writes on terrain-corrected/geocoded products

    private static final double DB_FLOOR_LINEAR = 1e-10; // avoids log10(0) for near-zero calibrated samples

    private Band coPolSourceBand;
    private Band crossPolSourceBand;
    private RasterDataNode incidenceAngleSource; // nullable; Band or TiePointGrid
    private Band contrastSourceBand; // nullable
    private Band windSpeedSourceBand; // nullable

    private boolean normalizationActive;

    private Band classTargetBand;
    private Band confidenceTargetBand; // nullable
    private Band coPolNormalizedTargetBand; // nullable
    private Band crossPolNormalizedTargetBand; // nullable

    private int width;
    private int height;

    @Override
    public void initialize() throws OperatorException {
        try {
            if (!(confidenceNormDb > 0.0)) {
                throw new OperatorException("Confidence Norm (dB) must be > 0 (was " + confidenceNormDb + ").");
            }
            if (!(confidenceNormContrast > 0.0)) {
                throw new OperatorException("Confidence Norm (Contrast) must be > 0 (was " + confidenceNormContrast + ").");
            }
            if (!(referenceIncidenceAngle >= 0.0 && referenceIncidenceAngle < 90.0)) {
                throw new OperatorException("Reference Incidence Angle must be in [0, 90) degrees (was "
                        + referenceIncidenceAngle + ").");
            }
            validateFinite("Normalization Exponent", normalizationExponent);
            validateFinite("HV Open Water Max", hvOpenWaterMax);
            validateFinite("HH Open Water Max", hhOpenWaterMax);
            validateFinite("HV Deformed Min", hvDeformedMin);
            if (!(lowWindThreshold >= 0.0)) {
                throw new OperatorException("Low Wind Threshold must be >= 0 (was " + lowWindThreshold + ").");
            }

            width = sourceProduct.getSceneRasterWidth();
            height = sourceProduct.getSceneRasterHeight();

            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);

            coPolSourceBand = isBlank(coPolBandName)
                    ? BandSelector.findByPolarization(sourceProduct, absRoot, "hh", "vv")
                    : getRequiredBand(coPolBandName, "Co-Pol Band");
            if (coPolSourceBand == null) {
                throw new OperatorException("Sea-Ice-Classification requires a calibrated co-pol (HH or VV) "
                        + "backscatter band.");
            }
            crossPolSourceBand = isBlank(crossPolBandName)
                    ? BandSelector.findCrossPol(sourceProduct, absRoot, coPolSourceBand)
                    : getRequiredBand(crossPolBandName, "Cross-Pol Band");
            validateCollocated(coPolSourceBand, "Co-Pol Band");
            if (!Backscatter.isBackscatter(coPolSourceBand)) {
                throw new OperatorException("Co-Pol Band '" + coPolSourceBand.getName()
                        + "' is not an amplitude or intensity band (unit '" + coPolSourceBand.getUnit() + "').");
            }
            if (crossPolSourceBand == null) {
                throw new OperatorException("Sea-Ice-Classification requires a calibrated cross-pol (HV or VH) "
                        + "backscatter band.");
            }

            validateCollocated(crossPolSourceBand, "Cross-Pol Band");
            if (!Backscatter.isBackscatter(crossPolSourceBand)) {
                throw new OperatorException("Cross-Pol Band '" + crossPolSourceBand.getName()
                        + "' is not an amplitude or intensity band (unit '" + crossPolSourceBand.getUnit() + "').");
            }

            final String coPol = BandSelector.getPolarization(coPolSourceBand.getName());
            if (coPol.equalsIgnoreCase("vv")) {
                SystemUtils.LOG.warning("Sea-Ice-Classification: using VV/VH (co-pol band '"
                        + coPolSourceBand.getName() + "'). HH/HV sensors (RCM, RADARSAT-2 ScanSAR) are "
                        + "preferred for ice-type discrimination in the operational literature; "
                        + "Sentinel-1 IW's default VV/VH combination is known to be suboptimal.");
            }

            resolveIncidenceAngleSource();
            resolveTextureBand();
            windSpeedSourceBand = resolveOptionalBand(windSpeedBandName, "Wind Speed Band");

            createTargetProduct();

            SystemUtils.LOG.info("Sea-Ice-Classification: co-pol=" + coPolSourceBand.getName()
                    + ", cross-pol=" + crossPolSourceBand.getName()
                    + ", incidence-angle=" + (incidenceAngleSource != null ? incidenceAngleSource.getName() : "<none>")
                    + " (normalization " + (normalizationActive ? "active" : "disabled") + ")"
                    + ", texture=" + (contrastSourceBand != null ? contrastSourceBand.getName() : "<none>")
                    + ", windSpeed=" + (windSpeedSourceBand != null ? windSpeedSourceBand.getName() : "<none>"));

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /** The parameter dialogs hand over null for an empty field. */
    private static boolean isBlank(final String name) {
        return name == null || name.isEmpty();
    }

    private static void validateFinite(final String paramLabel, final double value) {
        if (!Double.isFinite(value)) {
            throw new OperatorException(paramLabel + " must be a number (was " + value + ").");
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

    private void validateCollocated(final RasterDataNode node, final String paramLabel) {
        if (node.getRasterWidth() != width || node.getRasterHeight() != height) {
            throw new OperatorException(paramLabel + " '" + node.getName() + "' (" + node.getRasterWidth()
                    + "x" + node.getRasterHeight() + ") is not on the same grid as the source product (" + width
                    + "x" + height + "). Collocate it onto the source product first.");
        }
    }

    /**
     * Resolves the incidence-angle source. Beyond an explicit
     * {@code incidenceAngleBandName} or the tie-point grid
     * {@code OperatorUtils.getIncidenceAngle} looks for, this also falls
     * back to the full-resolution Bands {@code RangeDopplerGeocodingOp}
     * (SNAP's Terrain-Correction operator) writes on geocoded/
     * terrain-corrected products — an extremely common "ready to classify"
     * input type that carries no {@code "incident_angle"} tie-point grid at
     * all. Without this fallback, normalization — "a core part of the
     * algorithm's stated purpose" per §2.1 — silently disabled itself for
     * that common case with only a log-level warning.
     */
    private void resolveIncidenceAngleSource() {
        if (!isBlank(incidenceAngleBandName)) {
            RasterDataNode node = sourceProduct.getBand(incidenceAngleBandName);
            if (node == null) {
                node = sourceProduct.getTiePointGrid(incidenceAngleBandName);
            }
            if (node == null) {
                throw new OperatorException("Incidence Angle Band '" + incidenceAngleBandName
                        + "' was not found as a band or tie-point grid in the source product.");
            }
            validateCollocated(node, "Incidence Angle Band");
            incidenceAngleSource = node;
        } else {
            incidenceAngleSource = OperatorUtils.getIncidenceAngle(sourceProduct);
            if (incidenceAngleSource == null) {
                for (final String fallbackName : INCIDENCE_ANGLE_BAND_FALLBACKS) {
                    final Band band = sourceProduct.getBand(fallbackName);
                    if (band != null) {
                        validateCollocated(band, "Incidence Angle Band");
                        incidenceAngleSource = band;
                        break;
                    }
                }
            }
        }

        normalizationActive = incidenceAngleNormalization;
        if (normalizationActive && incidenceAngleSource == null) {
            SystemUtils.LOG.warning("Sea-Ice-Classification: no incidence angle tie-point grid, terrain-correction "
                    + "band, or explicit Incidence Angle Band found; incidence-angle normalization disabled.");
            normalizationActive = false;
        }
    }

    private void resolveTextureBand() {
        if (!useTextureFeatures) {
            return;
        }
        if (contrastOpenWaterMax == null && contrastDeformedMin == null) {
            // Neither threshold is calibrated, so a contrast value can never change classify()'s
            // or confidence()'s output (both short-circuit the texture sub-condition to "inactive"
            // on a null threshold) - skip resolving/reading the band entirely rather than paying
            // full per-pixel tile I/O for a value that provably cannot affect any output pixel.
            return;
        }
        final String prefix = isBlank(textureBandPrefix) ? coPolSourceBand.getName() : textureBandPrefix;
        contrastSourceBand = sourceProduct.getBand(prefix + "_Contrast");
        if (contrastSourceBand == null) {
            SystemUtils.LOG.warning("Sea-Ice-Classification: no '" + prefix + "_Contrast' band found "
                    + "(expected from an upstream GLCM run); proceeding texture-free.");
        } else {
            validateCollocated(contrastSourceBand, "Texture Band Prefix");
        }
    }

    private void createTargetProduct() {
        targetProduct = new Product(sourceProduct.getName() + "_IceClass",
                sourceProduct.getProductType(), width, height);

        ProductUtils.copyProductNodes(sourceProduct, targetProduct);

        classTargetBand = new Band(ICE_CLASS_BAND_NAME, ProductData.TYPE_INT8, width, height);
        classTargetBand.setUnit(Unit.CLASS);
        classTargetBand.setDescription("0=open water, 1=level ice, 2=deformed ice, 3=ambiguous (low wind), "
                + "-1=no-data (invalid/no-data input, not computed).");
        classTargetBand.setNoDataValue(CLASS_NO_DATA);
        classTargetBand.setNoDataValueUsed(true);
        targetProduct.addBand(classTargetBand);

        if (outputConfidence) {
            confidenceTargetBand = new Band(ICE_CLASS_CONFIDENCE_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
            confidenceTargetBand.setDescription("Min-distance-to-threshold heuristic, NOT a calibrated probability.");
            confidenceTargetBand.setNoDataValue(Double.NaN);
            confidenceTargetBand.setNoDataValueUsed(true);
            targetProduct.addBand(confidenceTargetBand);
        }

        if (normalizationActive) {
            coPolNormalizedTargetBand = new Band(CO_POL_NORMALIZED_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
            coPolNormalizedTargetBand.setUnit(Unit.DB);
            coPolNormalizedTargetBand.setDescription("Co-pol backscatter after eq. 1 incidence-angle normalization.");
            coPolNormalizedTargetBand.setNoDataValue(Double.NaN);
            coPolNormalizedTargetBand.setNoDataValueUsed(true);
            targetProduct.addBand(coPolNormalizedTargetBand);

            crossPolNormalizedTargetBand = new Band(CROSS_POL_NORMALIZED_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
            crossPolNormalizedTargetBand.setUnit(Unit.DB);
            crossPolNormalizedTargetBand.setDescription("Cross-pol backscatter after eq. 1 incidence-angle normalization.");
            crossPolNormalizedTargetBand.setNoDataValue(Double.NaN);
            crossPolNormalizedTargetBand.setNoDataValueUsed(true);
            targetProduct.addBand(crossPolNormalizedTargetBand);
        }
    }

    @Override
    public void computeTileStack(final Map<Band, Tile> targetTiles, final Rectangle targetRectangle,
                                  final ProgressMonitor pm) throws OperatorException {
        try {
            final SampleReader coPolTile = new SampleReader(this, coPolSourceBand, targetRectangle);
            final SampleReader crossPolTile = new SampleReader(this, crossPolSourceBand, targetRectangle);
            final SampleReader incidenceAngleTile = normalizationActive
                    ? new SampleReader(this, incidenceAngleSource, targetRectangle) : null;
            final SampleReader contrastTile = (contrastSourceBand != null)
                    ? new SampleReader(this, contrastSourceBand, targetRectangle) : null;
            final SampleReader windSpeedTile = (windSpeedSourceBand != null)
                    ? new SampleReader(this, windSpeedSourceBand, targetRectangle) : null;

            final Unit.UnitType coPolUnit = Unit.getUnitType(coPolSourceBand);
            final Unit.UnitType crossPolUnit = Unit.getUnitType(crossPolSourceBand);

            final int x0 = targetRectangle.x;
            final int y0 = targetRectangle.y;
            final int w = targetRectangle.width;
            final int h = targetRectangle.height;

            for (int y = y0; y < y0 + h; y++) {
                for (int x = x0; x < x0 + w; x++) {

                    // Co-pol/cross-pol are always required; incidence angle is required too when
                    // normalization is active, since that's "a core part of the algorithm's stated
                    // purpose" (§2.1), not an optional refinement. Without this check, a raw-0
                    // no-data sample floors to ~-100dB via toDb() and reads as maximal-confidence
                    // open water (confirmed by hand-tracing the actual default thresholds/formula).
                    final double coPol = coPolTile.read(x, y);
                    final double crossPol = crossPolTile.read(x, y);
                    double coPolDb = Backscatter.toIntensityDb(coPol, coPolUnit, DB_FLOOR_LINEAR);
                    double crossPolDb = Backscatter.toIntensityDb(crossPol, crossPolUnit, DB_FLOOR_LINEAR);
                    // both empty: a fill value that is not declared as no-data
                    boolean valid = !(Backscatter.isEmpty(coPol, coPolUnit) && Backscatter.isEmpty(crossPol, crossPolUnit));
                    if (normalizationActive) {
                        final double theta = incidenceAngleTile.read(x, y);
                        valid = valid && theta >= 0.0 && theta < 90.0;
                        coPolDb = IceClassificationRules.normalizeIncidenceAngle(
                                coPolDb, theta, referenceIncidenceAngle, normalizationExponent);
                        crossPolDb = IceClassificationRules.normalizeIncidenceAngle(
                                crossPolDb, theta, referenceIncidenceAngle, normalizationExponent);
                    }
                    // a NaN would otherwise read as level ice
                    valid = valid && Double.isFinite(coPolDb) && Double.isFinite(crossPolDb);
                    if (!valid) {
                        writeIfPresent(targetTiles, classTargetBand, x, y, CLASS_NO_DATA);
                        writeIfPresent(targetTiles, confidenceTargetBand, x, y, Double.NaN);
                        writeIfPresent(targetTiles, coPolNormalizedTargetBand, x, y, Double.NaN);
                        writeIfPresent(targetTiles, crossPolNormalizedTargetBand, x, y, Double.NaN);
                        continue;
                    }

                    if (normalizationActive) {
                        writeIfPresent(targetTiles, coPolNormalizedTargetBand, x, y, coPolDb);
                        writeIfPresent(targetTiles, crossPolNormalizedTargetBand, x, y, crossPolDb);
                    }

                    // Contrast/wind-speed are optional, contributing inputs: an invalid pixel in
                    // either degrades gracefully to "unavailable for this pixel" (same as the band
                    // not being supplied at all), rather than voiding the whole classification -
                    // GLCM in particular commonly has invalid pixels at its own window's borders,
                    // and that alone shouldn't block a co-/cross-pol-only classification.
                    final Double contrast = readOptional(contrastTile, x, y);
                    final Double windSpeed = readOptional(windSpeedTile, x, y);

                    final byte ruleClass = IceClassificationRules.classify(coPolDb, crossPolDb,
                            hvOpenWaterMax, hhOpenWaterMax, hvDeformedMin,
                            contrast, contrastOpenWaterMax, contrastDeformedMin);
                    final byte finalClass = IceClassificationRules.applyLowWindGate(
                            ruleClass, windSpeed, lowWindThreshold);

                    writeIfPresent(targetTiles, classTargetBand, x, y, finalClass);

                    if (confidenceTargetBand != null) {
                        final double confidence = IceClassificationRules.confidence(coPolDb, crossPolDb, contrast,
                                hvOpenWaterMax, hhOpenWaterMax, hvDeformedMin,
                                contrastOpenWaterMax, contrastDeformedMin, confidenceNormDb, confidenceNormContrast);
                        writeIfPresent(targetTiles, confidenceTargetBand, x, y, confidence);
                    }
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /** Null if the band is not supplied or has no value at this pixel. */
    private static Double readOptional(final SampleReader reader, final int x, final int y) {
        final double sample = reader != null ? reader.read(x, y) : Double.NaN;
        return Double.isNaN(sample) ? null : sample;
    }

    private static void writeIfPresent(final Map<Band, Tile> targetTiles, final Band band,
                                        final int x, final int y, final double value) {
        final Tile tile = targetTiles.get(band);
        if (tile != null) {
            tile.getDataBuffer().setElemDoubleAt(tile.getDataBufferIndex(x, y), value);
        }
    }

    /**
     * Operator SPI.
     */
    public static class Spi extends OperatorSpi {
        public Spi() {
            super(SeaIceClassificationOp.class);
        }
    }
}
