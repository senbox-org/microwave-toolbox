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
package eu.esa.sar.fex.gpf.disaster;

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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Pre/co-event coherence-drop + amplitude-change fusion for rapid
 * disaster-response damage mapping (ARIA/JPL Damage Proxy Map methodology).
 * See {@code docs/Damage-Proxy-Map-Op-Spec.md} for the full algorithm
 * specification; section references below match that document.
 * <p>
 * <b>Compute model:</b> fully per-pixel, no cross-pixel dependency (unlike
 * {@code WaterExtentMappingOp}'s region growing), so this is a plain
 * tile-streamed {@link #computeTileStack}, matching {@code SBASInversionOp}'s
 * pattern.
 * <p>
 * <b>Which date's amplitude counts as "pre-event":</b> when more than one
 * pre-event baseline coherence pair exists (K &gt; 1), the spec's eq. 1
 * averages their coherence, but amplitude is inherently single-date. This
 * implementation uses the co-event pair's own master date (the most recent
 * pre-event acquisition, immediately before the event) as "pre-event
 * amplitude" — the spec did not pin this down explicitly for K &gt; 1, so
 * it's documented here as the resolution rather than left ambiguous in code.
 * <p>
 * <b>dB conversion:</b> §2.3's eq. 4 is written for linear amplitude
 * (20*log10 ratio). Since {@code 20*log10(A) = 10*log10(A^2) = 10*log10(I)},
 * converting each of the pre/co amplitude-or-intensity bands to dB using its
 * own unit-appropriate scale (10 for intensity, 20 for amplitude, pass
 * through if already in dB) and then differencing gives the same physical
 * backscatter-power-ratio dB regardless of which unit convention the source
 * bands happen to use — a direct generalization of eq. 4, not a deviation
 * from its intent.
 */
@OperatorMetadata(alias = "Damage-Proxy-Map",
        category = "Radar/SAR Applications/Disaster",
        authors = "SAR Toolbox Team",
        version = "1.0",
        copyright = "Copyright (C) 2026 by Array Systems Computing Inc.",
        description = "Pre/co-event coherence-drop + amplitude-change fusion for rapid disaster damage mapping.")
public final class DamageProxyMapOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "Event date (YYYY-MM-DD, or the stack's native ddMMMyyyy token). "
            + "If empty, the coherence pair with the most recent slave date is used as the co-event pair.",
            defaultValue = "", label = "Event Date")
    private String eventDate = "";

    @Parameter(description = "Polarization to use for the amplitude bands (e.g. VV, VH). "
            + "If empty, auto-detected from the co-event coherence band name.",
            defaultValue = "", label = "Polarization")
    private String coPolarization = "";

    @Parameter(description = "Coherence-loss weight in the combined score. Amplitude weight is (1 - this).",
            defaultValue = "0.7", label = "Coherence Weight", interval = "[0,1]")
    private double wCoh = 0.7;

    @Parameter(description = "Floor on pre-event mean coherence used in the coherence-loss normalization.",
            defaultValue = "0.1", label = "Coherence Epsilon")
    private double epsilonCoh = 0.1;

    @Parameter(description = "Floor (linear units) applied before log10 when converting linear amplitude/intensity to dB.",
            defaultValue = "1e-4", label = "Amplitude Epsilon")
    private double epsilonAmp = 1e-4;

    @Parameter(description = "Amplitude-change magnitude (dB) mapped to a normalized score of 1.0.",
            defaultValue = "6.0", label = "Amplitude Norm (dB)")
    private double ampNormDb = 6.0;

    @Parameter(description = "Below this pre-event mean coherence, pixel confidence is forced to 0.",
            defaultValue = "0.3", label = "Min Pre-Event Coherence")
    private double minPreCoherence = 0.3;

    @Parameter(description = "DPM score threshold for the binary damage mask and the 'likely damage' class.",
            defaultValue = "0.5", label = "Damage Threshold")
    private double damageThreshold = 0.5;

    @Parameter(description = "DPM score threshold for the 'possible damage' class. Must be < Damage Threshold.",
            defaultValue = "0.3", label = "Low Threshold")
    private double lowThreshold = 0.3;

    @Parameter(description = "Optional pre-collocated binary layover/shadow mask band. Flagged pixels get confidence 0.",
            defaultValue = "", label = "Layover/Shadow Mask Band")
    private String layoverShadowMaskBandName = "";

    @Parameter(description = "Optional pre-collocated binary built-up/urban mask band. Pixels outside it get confidence 0.",
            defaultValue = "", label = "Urban Mask Band")
    private String urbanMaskBandName = "";

    @Parameter(description = "Emit the 3-class (no/possible/likely damage) band.",
            defaultValue = "true", label = "Output Classified")
    private boolean outputClassified = true;

    @Parameter(description = "Emit the confidence band.", defaultValue = "true", label = "Output Confidence")
    private boolean outputConfidence = true;

    public static final String DPM_SCORE_BAND_NAME = "DPM_score";
    public static final String DPM_MASK_BAND_NAME = "DPM_mask";
    public static final String DPM_CLASS_BAND_NAME = "DPM_class";
    public static final String DPM_CONFIDENCE_BAND_NAME = "DPM_confidence";
    public static final String COHERENCE_LOSS_BAND_NAME = "coherence_loss";
    public static final String AMPLITUDE_CHANGE_DB_BAND_NAME = "amplitude_change_db";

    public static final byte CLASS_NO_DAMAGE = 0;
    public static final byte CLASS_POSSIBLE_DAMAGE = 1;
    public static final byte CLASS_LIKELY_DAMAGE = 2;
    /** Distinguishes "input was invalid/no-data here" from the real CLASS_NO_DAMAGE=0. */
    public static final byte CLASS_NO_DATA = -1;

    private Band[] preEventCoherenceBands;
    private Band coEventCoherenceBand;
    private Band preAmplitudeBand;
    private Band coAmplitudeBand;
    private Band layoverShadowMaskBand; // nullable
    private Band urbanMaskBand; // nullable

    private Band scoreTargetBand;
    private Band maskTargetBand;
    private Band classTargetBand; // nullable
    private Band confidenceTargetBand; // nullable
    private Band coherenceLossTargetBand;
    private Band amplitudeChangeTargetBand;

    private int width;
    private int height;

    @Override
    public void initialize() throws OperatorException {
        try {
            if (wCoh < 0.0 || wCoh > 1.0) {
                throw new OperatorException("Coherence Weight must be in [0, 1].");
            }
            if (lowThreshold >= damageThreshold) {
                throw new OperatorException("Low Threshold (" + lowThreshold
                        + ") must be less than Damage Threshold (" + damageThreshold + ").");
            }
            if (!(epsilonCoh > 0.0)) {
                throw new OperatorException("Coherence Epsilon must be > 0 (was " + epsilonCoh + ").");
            }
            if (!(epsilonAmp > 0.0)) {
                throw new OperatorException("Amplitude Epsilon must be > 0 (was " + epsilonAmp + ").");
            }
            if (!(ampNormDb > 0.0)) {
                throw new OperatorException("Amplitude Norm (dB) must be > 0 (was " + ampNormDb + ").");
            }

            width = sourceProduct.getSceneRasterWidth();
            height = sourceProduct.getSceneRasterHeight();

            final List<CoherenceBaseline.CoherencePair> pairs = CoherenceBaseline.findCoherenceBands(sourceProduct);
            if (pairs.isEmpty()) {
                throw new OperatorException("Damage-Proxy-Map requires coherence bands (unit '" + Unit.COHERENCE
                        + "' or name starting with 'coh_') in the source product.");
            }

            final CoherenceBaseline.Selection selection;
            try {
                selection = CoherenceBaseline.selectCoEvent(pairs, eventDate.isEmpty() ? null : eventDate);
            } catch (IllegalArgumentException e) {
                throw new OperatorException(e.getMessage());
            }
            coEventCoherenceBand = selection.coEvent.band;
            final List<Band> preBands = new ArrayList<>(selection.preEvent.size());
            for (final CoherenceBaseline.CoherencePair p : selection.preEvent) {
                preBands.add(p.band);
            }
            preEventCoherenceBands = preBands.toArray(new Band[0]);

            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);
            final String pol = coPolarization.isEmpty()
                    ? OperatorUtils.getBandPolarization(coEventCoherenceBand.getName(), absRoot)
                    : coPolarization.toLowerCase();

            preAmplitudeBand = findAmplitudeBand(sourceProduct, selection.coEvent.masterDate, pol);
            if (preAmplitudeBand == null) {
                throw new OperatorException("Could not find a calibrated amplitude/intensity band for the pre-event "
                        + "date '" + selection.coEvent.masterDate + "'"
                        + (pol != null && !pol.isEmpty() ? " and polarization '" + pol + "'" : "") + ".");
            }
            coAmplitudeBand = findAmplitudeBand(sourceProduct, selection.coEvent.slaveDate, pol);
            if (coAmplitudeBand == null) {
                throw new OperatorException("Could not find a calibrated amplitude/intensity band for the co-event "
                        + "date '" + selection.coEvent.slaveDate + "'"
                        + (pol != null && !pol.isEmpty() ? " and polarization '" + pol + "'" : "") + ".");
            }

            layoverShadowMaskBand = resolveOptionalBand(layoverShadowMaskBandName, "Layover/Shadow Mask Band");
            urbanMaskBand = resolveOptionalBand(urbanMaskBandName, "Urban Mask Band");

            createTargetProduct();

            final StringBuilder preDates = new StringBuilder();
            for (final CoherenceBaseline.CoherencePair p : selection.preEvent) {
                if (preDates.length() > 0) {
                    preDates.append(", ");
                }
                preDates.append(p.masterDate).append('_').append(p.slaveDate);
            }
            SystemUtils.LOG.info("Damage-Proxy-Map: co-event pair=" + selection.coEvent.masterDate + "_"
                    + selection.coEvent.slaveDate + " (band " + coEventCoherenceBand.getName() + "), pre-event "
                    + "baseline pair(s)=[" + preDates + "], polarization=" + pol
                    + ", pre-amplitude=" + preAmplitudeBand.getName() + ", co-amplitude=" + coAmplitudeBand.getName());

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /**
     * Finds a calibrated amplitude/intensity band whose name contains {@code dateToken} and
     * matches {@code pol}. When {@code pol} is blank (the coherence band name carried no
     * polarization token and product-level metadata fallback also came up empty —
     * {@code OperatorUtils.getBandPolarization} returns {@code ""}, not {@code null}, in that
     * case), this does NOT silently fall back to "match the first date-matching band in
     * iteration order": in a dual/quad-pol stack that would silently pair the wrong
     * polarization's amplitude with the coherence band. Instead, with {@code pol} blank, more
     * than one date-matching calibrated band is treated as ambiguous and rejected explicitly,
     * directing the user to set {@code coPolarization}.
     */
    private static Band findAmplitudeBand(final Product product, final String dateToken, final String pol) {
        final List<Band> candidates = new ArrayList<>();
        for (final Band band : product.getBands()) {
            final Unit.UnitType unitType = Unit.getUnitType(band);
            if (unitType != Unit.UnitType.INTENSITY && unitType != Unit.UnitType.INTENSITY_DB
                    && unitType != Unit.UnitType.AMPLITUDE && unitType != Unit.UnitType.AMPLITUDE_DB) {
                continue;
            }
            if (!band.getName().contains(dateToken)) {
                continue;
            }
            candidates.add(band);
        }

        if (pol != null && !pol.isEmpty()) {
            for (final Band band : candidates) {
                final String bandPol = OperatorUtils.getPolarizationFromBandName(band.getName());
                if (bandPol != null && bandPol.equalsIgnoreCase(pol)) {
                    return band;
                }
            }
            return null;
        }

        if (candidates.size() > 1) {
            final StringBuilder names = new StringBuilder();
            for (final Band b : candidates) {
                if (names.length() > 0) {
                    names.append(", ");
                }
                names.append(b.getName());
            }
            throw new OperatorException("Ambiguous amplitude band for date '" + dateToken + "': no polarization "
                    + "could be auto-detected (the coherence band name carried none, and product metadata "
                    + "fallback was also empty), and " + candidates.size() + " calibrated candidates matched "
                    + "that date: [" + names + "]. Set the 'Polarization' parameter explicitly.");
        }
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    private Band resolveOptionalBand(final String bandName, final String paramLabel) {
        if (bandName == null || bandName.isEmpty()) {
            return null;
        }
        final Band band = sourceProduct.getBand(bandName);
        if (band == null) {
            throw new OperatorException(paramLabel + " '" + bandName + "' was not found in the source product.");
        }
        if (band.getRasterWidth() != width || band.getRasterHeight() != height) {
            throw new OperatorException(paramLabel + " band '" + band.getName() + "' (" + band.getRasterWidth()
                    + "x" + band.getRasterHeight() + ") is not on the same grid as the source product (" + width
                    + "x" + height + "). Collocate it onto the source product first.");
        }
        return band;
    }

    private void createTargetProduct() {
        targetProduct = new Product(sourceProduct.getName() + "_DPM",
                sourceProduct.getProductType(), width, height);

        ProductUtils.copyProductNodes(sourceProduct, targetProduct);

        scoreTargetBand = new Band(DPM_SCORE_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
        scoreTargetBand.setUnit(Unit.INDEX);
        scoreTargetBand.setDescription("Combined damage proxy score (eq. 6). NaN where input coherence/amplitude was invalid/no-data.");
        scoreTargetBand.setNoDataValue(Double.NaN);
        scoreTargetBand.setNoDataValueUsed(true);
        targetProduct.addBand(scoreTargetBand);

        maskTargetBand = new Band(DPM_MASK_BAND_NAME, ProductData.TYPE_INT8, width, height);
        maskTargetBand.setDescription("1 where DPM_score >= damageThreshold and confidence == 1, 0 otherwise. "
                + "-1 where the input was invalid/no-data.");
        maskTargetBand.setNoDataValue(-1);
        maskTargetBand.setNoDataValueUsed(true);
        targetProduct.addBand(maskTargetBand);

        if (outputClassified) {
            classTargetBand = new Band(DPM_CLASS_BAND_NAME, ProductData.TYPE_INT8, width, height);
            classTargetBand.setUnit(Unit.CLASS);
            classTargetBand.setDescription("0=no damage, 1=possible damage, 2=likely damage, -1=no-data "
                    + "(invalid input, not computed). NOTE: unlike DPM_mask, this class is NOT gated by "
                    + "DPM_confidence - a pixel can read 'likely damage' here while DPM_confidence=0 "
                    + "(unreliable pre-event baseline); check both bands together.");
            classTargetBand.setNoDataValue(CLASS_NO_DATA);
            classTargetBand.setNoDataValueUsed(true);
            targetProduct.addBand(classTargetBand);
        }

        if (outputConfidence) {
            confidenceTargetBand = new Band(DPM_CONFIDENCE_BAND_NAME, ProductData.TYPE_INT8, width, height);
            confidenceTargetBand.setDescription("0 where the pre-event baseline was already decorrelated or "
                    + "the pixel is layover/shadow/outside the urban mask; 1 otherwise. "
                    + "-1 where the input itself was invalid/no-data.");
            confidenceTargetBand.setNoDataValue(-1);
            confidenceTargetBand.setNoDataValueUsed(true);
            targetProduct.addBand(confidenceTargetBand);
        }

        coherenceLossTargetBand = new Band(COHERENCE_LOSS_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
        coherenceLossTargetBand.setDescription("Normalized coherence loss (eq. 3), diagnostic.");
        coherenceLossTargetBand.setNoDataValue(Double.NaN);
        coherenceLossTargetBand.setNoDataValueUsed(true);
        targetProduct.addBand(coherenceLossTargetBand);

        amplitudeChangeTargetBand = new Band(AMPLITUDE_CHANGE_DB_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
        amplitudeChangeTargetBand.setUnit(Unit.DB);
        amplitudeChangeTargetBand.setDescription("Co-event minus pre-event backscatter, dB (eq. 4), diagnostic.");
        amplitudeChangeTargetBand.setNoDataValue(Double.NaN);
        amplitudeChangeTargetBand.setNoDataValueUsed(true);
        targetProduct.addBand(amplitudeChangeTargetBand);
    }

    @Override
    public void computeTileStack(final Map<Band, Tile> targetTiles, final Rectangle targetRectangle,
                                  final ProgressMonitor pm) throws OperatorException {
        try {
            final Tile[] preCohTiles = new Tile[preEventCoherenceBands.length];
            for (int i = 0; i < preEventCoherenceBands.length; i++) {
                preCohTiles[i] = getSourceTile(preEventCoherenceBands[i], targetRectangle);
            }
            final Tile coCohTile = getSourceTile(coEventCoherenceBand, targetRectangle);
            final Tile preAmpTile = getSourceTile(preAmplitudeBand, targetRectangle);
            final Tile coAmpTile = getSourceTile(coAmplitudeBand, targetRectangle);
            final Tile layoverShadowTile = (layoverShadowMaskBand != null)
                    ? getSourceTile(layoverShadowMaskBand, targetRectangle) : null;
            final Tile urbanTile = (urbanMaskBand != null) ? getSourceTile(urbanMaskBand, targetRectangle) : null;

            final Unit.UnitType preAmpUnit = Unit.getUnitType(preAmplitudeBand);
            final Unit.UnitType coAmpUnit = Unit.getUnitType(coAmplitudeBand);

            final int x0 = targetRectangle.x;
            final int y0 = targetRectangle.y;
            final int w = targetRectangle.width;
            final int h = targetRectangle.height;

            for (int y = y0; y < y0 + h; y++) {
                for (int x = x0; x < x0 + w; x++) {

                    // Any invalid/no-data input voids the pixel outright: an asymmetric
                    // no-data pattern between pre/co coherence (realistic at scene edges,
                    // since each pair has its own per-pair decorrelation-estimation window)
                    // would otherwise read as a full-scale coherence drop and surface as a
                    // false "likely damage" - exactly the worst place for a disaster-response
                    // product to hallucinate damage.
                    boolean valid = coEventCoherenceBand.isPixelValid(x, y)
                            && preAmplitudeBand.isPixelValid(x, y) && coAmplitudeBand.isPixelValid(x, y);
                    if (valid) {
                        for (final Band preBand : preEventCoherenceBands) {
                            if (!preBand.isPixelValid(x, y)) {
                                valid = false;
                                break;
                            }
                        }
                    }
                    if (!valid) {
                        writeIfPresent(targetTiles, scoreTargetBand, x, y, Double.NaN);
                        writeIfPresent(targetTiles, maskTargetBand, x, y, -1);
                        writeIfPresent(targetTiles, coherenceLossTargetBand, x, y, Double.NaN);
                        writeIfPresent(targetTiles, amplitudeChangeTargetBand, x, y, Double.NaN);
                        if (classTargetBand != null) {
                            writeIfPresent(targetTiles, classTargetBand, x, y, CLASS_NO_DATA);
                        }
                        if (confidenceTargetBand != null) {
                            writeIfPresent(targetTiles, confidenceTargetBand, x, y, -1);
                        }
                        continue;
                    }

                    double gammaPreSum = 0.0;
                    for (final Tile preCohTile : preCohTiles) {
                        gammaPreSum += preCohTile.getSampleDouble(x, y);
                    }
                    final double gammaPreMean = gammaPreSum / preCohTiles.length;
                    final double gammaCo = coCohTile.getSampleDouble(x, y);

                    final double dCNorm = DamageScore.coherenceLossNorm(gammaPreMean, gammaCo, epsilonCoh);

                    final double dbPre = toDb(preAmpTile.getSampleDouble(x, y), preAmpUnit);
                    final double dbCo = toDb(coAmpTile.getSampleDouble(x, y), coAmpUnit);
                    final double dbAmp = dbCo - dbPre;
                    final double rAmp = DamageScore.amplitudeChangeScore(dbAmp, ampNormDb);

                    final double dpm = DamageScore.combinedScore(dCNorm, rAmp, wCoh);

                    final boolean isLayoverShadow = layoverShadowTile != null && layoverShadowTile.getSampleInt(x, y) != 0;
                    final boolean isOutsideUrbanMask = urbanTile != null && urbanTile.getSampleInt(x, y) == 0;
                    final boolean confident = DamageScore.isConfident(gammaPreMean, minPreCoherence,
                            isLayoverShadow, isOutsideUrbanMask);

                    final byte mask = (byte) ((dpm >= damageThreshold && confident) ? 1 : 0);

                    writeIfPresent(targetTiles, scoreTargetBand, x, y, dpm);
                    writeIfPresent(targetTiles, maskTargetBand, x, y, mask);
                    writeIfPresent(targetTiles, coherenceLossTargetBand, x, y, dCNorm);
                    writeIfPresent(targetTiles, amplitudeChangeTargetBand, x, y, dbAmp);

                    if (classTargetBand != null) {
                        writeIfPresent(targetTiles, classTargetBand, x, y,
                                DamageScore.classify(dpm, lowThreshold, damageThreshold));
                    }
                    if (confidenceTargetBand != null) {
                        writeIfPresent(targetTiles, confidenceTargetBand, x, y, (byte) (confident ? 1 : 0));
                    }
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    private static void writeIfPresent(final Map<Band, Tile> targetTiles, final Band band,
                                        final int x, final int y, final double value) {
        final Tile tile = targetTiles.get(band);
        if (tile != null) {
            tile.getDataBuffer().setElemDoubleAt(tile.getDataBufferIndex(x, y), value);
        }
    }

    /** Converts a raw sample to dB using its band's own unit convention; see the class javadoc for why this generalizes eq. 4. */
    private double toDb(final double raw, final Unit.UnitType unitType) {
        if (unitType == Unit.UnitType.INTENSITY_DB || unitType == Unit.UnitType.AMPLITUDE_DB) {
            return raw;
        }
        final double scale = (unitType == Unit.UnitType.AMPLITUDE) ? 20.0 : 10.0;
        final double linear = Math.max(raw, epsilonAmp);
        return scale * Math.log10(linear);
    }

    /**
     * Operator SPI.
     */
    public static class Spi extends OperatorSpi {
        public Spi() {
            super(DamageProxyMapOp.class);
        }
    }
}
