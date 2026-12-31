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
import eu.esa.sar.fex.gpf.Backscatter;
import eu.esa.sar.fex.gpf.BandSelector;
import eu.esa.sar.fex.gpf.SampleReader;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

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
 * implementation uses the co-event pair's own reference date (the most recent
 * pre-event acquisition, immediately before the event) as "pre-event
 * amplitude" — the spec did not pin this down explicitly for K &gt; 1, so
 * it's documented here as the resolution rather than left ambiguous in code.
 * <p>
 * <b>dB conversion:</b> both amplitude bands are converted to intensity in dB
 * ({@link Backscatter}) before differencing, so the change is the backscatter
 * power ratio of eq. 4 for every supported unit.
 */
@OperatorMetadata(alias = "Damage-Proxy-Map",
        category = "Radar/SAR Applications/Urban",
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
            + "The co-event pair is the one with its reference date before and its secondary date on or after the event. "
            + "If empty, there must be exactly two pairs and the one with the later secondary date is used.",
            defaultValue = "", label = "Event Date")
    private String eventDate = "";

    @Parameter(description = "Polarization to use for the coherence and amplitude bands (e.g. VV, VH). "
            + "If empty, auto-detected from the co-event coherence band name.",
            defaultValue = "", label = "Polarization")
    private String coPolarization = "";

    @Parameter(description = "Coherence-loss weight in the combined score. Amplitude weight is (1 - this).",
            defaultValue = "0.7", label = "Coherence Weight", interval = "[0,1]")
    private double wCoh = 0.7;

    @Parameter(description = "Floor on pre-event mean coherence used in the coherence-loss normalization.",
            defaultValue = "0.1", label = "Coherence Epsilon")
    private double epsilonCoh = 0.1;

    @Parameter(description = "Smallest linear amplitude or intensity used before the conversion to dB. It limits the change "
            + "that very dark pixels can show; set it near the noise level.",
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
            if (!(wCoh >= 0.0 && wCoh <= 1.0)) {
                throw new OperatorException("Coherence Weight must be in [0, 1].");
            }
            if (!(damageThreshold <= 1.0)) {
                throw new OperatorException("Damage Threshold must be <= 1 (was " + damageThreshold
                        + "), the score is never higher.");
            }
            if (!(lowThreshold < damageThreshold)) {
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

            // the parameter dialogs hand over null for an empty field
            final String wantedPol = coPolarization == null ? "" : coPolarization.trim();
            final String wantedDate = eventDate == null ? "" : eventDate.trim();

            width = sourceProduct.getSceneRasterWidth();
            height = sourceProduct.getSceneRasterHeight();

            final List<CoherenceBaseline.CoherencePair> pairs = CoherenceBaseline.findCoherenceBands(sourceProduct, wantedPol);
            if (pairs.isEmpty()) {
                throw new OperatorException("Damage-Proxy-Map requires coherence bands (unit '" + Unit.COHERENCE
                        + "' or name starting with 'coh_')"
                        + (wantedPol.isEmpty() ? "" : " of polarization '" + wantedPol + "'")
                        + " and two ddMMMyyyy dates in the name in the source product.");
            }

            final CoherenceBaseline.Selection selection;
            try {
                selection = CoherenceBaseline.selectCoEvent(pairs, wantedDate);
            } catch (IllegalArgumentException e) {
                throw new OperatorException(e.getMessage());
            }
            coEventCoherenceBand = selection.coEvent.band;
            validateCollocated(coEventCoherenceBand, "Coherence");
            final List<Band> preBands = new ArrayList<>(selection.preEvent.size());
            for (final CoherenceBaseline.CoherencePair p : selection.preEvent) {
                validateCollocated(p.band, "Coherence");
                preBands.add(p.band);
            }
            preEventCoherenceBands = preBands.toArray(new Band[0]);

            final String pol = wantedPol.isEmpty()
                    ? BandSelector.getPolarization(coEventCoherenceBand.getName()) : wantedPol;

            preAmplitudeBand = findAmplitudeBand(sourceProduct, selection.coEvent.referenceDate, pol);
            if (preAmplitudeBand == null) {
                throw new OperatorException("Could not find a calibrated amplitude/intensity band for the pre-event "
                        + "date '" + selection.coEvent.referenceDate + "'"
                        + (!pol.isEmpty() ? " and polarization '" + pol + "'" : "") + ".");
            }
            coAmplitudeBand = findAmplitudeBand(sourceProduct, selection.coEvent.secondaryDate, pol);
            if (coAmplitudeBand == null) {
                throw new OperatorException("Could not find a calibrated amplitude/intensity band for the co-event "
                        + "date '" + selection.coEvent.secondaryDate + "'"
                        + (!pol.isEmpty() ? " and polarization '" + pol + "'" : "") + ".");
            }

            validateCollocated(preAmplitudeBand, "Amplitude");
            validateCollocated(coAmplitudeBand, "Amplitude");
            final String preQuantity = BandSelector.getQuantity(preAmplitudeBand);
            final String coQuantity = BandSelector.getQuantity(coAmplitudeBand);
            if (!preQuantity.isEmpty() && !coQuantity.isEmpty() && !preQuantity.equals(coQuantity)) {
                throw new OperatorException("The amplitude bands '" + preAmplitudeBand.getName() + "' and '"
                        + coAmplitudeBand.getName() + "' are not the same quantity. Calibrate both dates alike.");
            }

            layoverShadowMaskBand = resolveOptionalBand(layoverShadowMaskBandName, "Layover/Shadow Mask Band");
            urbanMaskBand = resolveOptionalBand(urbanMaskBandName, "Urban Mask Band");

            createTargetProduct();

            final StringBuilder preDates = new StringBuilder();
            for (final CoherenceBaseline.CoherencePair p : selection.preEvent) {
                if (preDates.length() > 0) {
                    preDates.append(", ");
                }
                preDates.append(p.referenceDate).append('_').append(p.secondaryDate);
            }
            SystemUtils.LOG.info("Damage-Proxy-Map: co-event pair=" + selection.coEvent.referenceDate + "_"
                    + selection.coEvent.secondaryDate + " (band " + coEventCoherenceBand.getName() + "), pre-event "
                    + "baseline pair(s)=[" + preDates + "], polarization=" + pol
                    + ", pre-amplitude=" + preAmplitudeBand.getName() + ", co-amplitude=" + coAmplitudeBand.getName());

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /**
     * Finds the backscatter band of one date. Bands of the wanted polarization come first, then bands without a
     * polarization in the name. If no polarization is known, bands of different polarizations are an error, because
     * the wrong one could be paired with the coherence.
     */
    private static Band findAmplitudeBand(final Product product, final String dateToken, final String pol) {
        final Pattern date = Pattern.compile("(?<!\\d)" + Pattern.quote(dateToken)); // 1Jan2026 is not in 11Jan2026
        final List<Band> matching = new ArrayList<>();
        final List<Band> unlabeled = new ArrayList<>();
        final Set<String> polarizations = new TreeSet<>();
        for (final Band band : product.getBands()) {
            if (!Backscatter.isBackscatter(band) || BandSelector.isInterferogramBand(band)
                    || !date.matcher(band.getName()).find()) {
                continue;
            }
            final String bandPol = BandSelector.getPolarization(band.getName()).toLowerCase(Locale.ENGLISH);
            polarizations.add(bandPol);
            if (bandPol.isEmpty()) {
                unlabeled.add(band);
            }
            if (pol.isEmpty() || bandPol.equalsIgnoreCase(pol)) {
                matching.add(band);
            }
        }
        if (pol.isEmpty() && polarizations.size() > 1) {
            throw new OperatorException("Ambiguous amplitude band for date '" + dateToken + "': the coherence band "
                    + "name has no polarization and the bands of that date have several. Set the 'Polarization' "
                    + "parameter.");
        }
        final List<Band> candidates = matching.isEmpty() ? unlabeled : matching;
        return candidates.isEmpty() ? null : BandSelector.selectPreferred(candidates);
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
            final SampleReader[] preCohTiles = new SampleReader[preEventCoherenceBands.length];
            for (int i = 0; i < preEventCoherenceBands.length; i++) {
                preCohTiles[i] = new SampleReader(this, preEventCoherenceBands[i], targetRectangle);
            }
            final SampleReader coCohTile = new SampleReader(this, coEventCoherenceBand, targetRectangle);
            final SampleReader preAmpTile = new SampleReader(this, preAmplitudeBand, targetRectangle);
            final SampleReader coAmpTile = new SampleReader(this, coAmplitudeBand, targetRectangle);
            final SampleReader layoverShadowTile = (layoverShadowMaskBand != null)
                    ? new SampleReader(this, layoverShadowMaskBand, targetRectangle) : null;
            final SampleReader urbanTile = (urbanMaskBand != null) ? new SampleReader(this, urbanMaskBand, targetRectangle) : null;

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
                    double gammaPreSum = 0.0;
                    for (final SampleReader preCohTile : preCohTiles) {
                        gammaPreSum += preCohTile.read(x, y); // NaN if one of them is unusable
                    }
                    final double gammaPreMean = gammaPreSum / preCohTiles.length;
                    final double gammaCo = coCohTile.read(x, y);
                    final double dbAmp = Backscatter.toIntensityDb(coAmpTile.read(x, y), coAmpUnit, epsilonAmp)
                            - Backscatter.toIntensityDb(preAmpTile.read(x, y), preAmpUnit, epsilonAmp);
                    final boolean valid = Double.isFinite(gammaPreMean) && Double.isFinite(gammaCo)
                            && Double.isFinite(dbAmp);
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

                    final double dCNorm = DamageScore.coherenceLossNorm(gammaPreMean, gammaCo, epsilonCoh);

                    final double rAmp = DamageScore.amplitudeChangeScore(dbAmp, ampNormDb);

                    final double dpm = DamageScore.combinedScore(dCNorm, rAmp, wCoh);

                    final boolean isLayoverShadow = layoverShadowTile != null && layoverShadowTile.isSet(x, y);
                    final boolean isOutsideUrbanMask = urbanTile != null && !urbanTile.isSet(x, y);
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

    /**
     * Operator SPI.
     */
    public static class Spi extends OperatorSpi {
        public Spi() {
            super(DamageProxyMapOp.class);
        }
    }
}
