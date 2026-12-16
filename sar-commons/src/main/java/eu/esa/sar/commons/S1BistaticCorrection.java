/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.commons;

import org.esa.snap.core.datamodel.MetadataAttribute;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.eo.Constants;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringTokenizer;
import java.util.logging.Level;

/**
 * Sentinel-1 bistatic azimuth residual.
 * <p>
 * The S-1 IPF tags each SLC/GRD line with an azimuth time that already contains a bulk bistatic
 * correction, computed for one reference range per data take (records {@code bistatic_correction_applied = 1}).
 * What is left is a range-dependent residual plus a per-sub-swath constant. For a target whose
 * geometric (zero-Doppler, monostatic) azimuth time is {@code t_g}, the time at which it appears in
 * the product is
 * <pre>
 *   t_data = t_g + dt(tau),     dt(tau) = rank_s * PRI_s - (tau + tau_mid) / 2
 * </pre>
 * <ul>
 *   <li>{@code tau}: two-way slant-range time of the sample [s];</li>
 *   <li>{@code rank_s}, {@code PRI_s = 1/prf_s}: number of PRIs between transmission and reception and the
 *       raw-data PRF of sub-swath {@code s} ({@code generalAnnotation/downlinkInformationList/downlinkInformation});</li>
 *   <li>{@code tau_mid}: two-way slant-range time of the middle of the reference sub-swath - IW2 for IW,
 *       EW3 for EW, the swath itself for SM/WV - for every sub-swath of the data take.</li>
 * </ul>
 * Sources: Gisinger et al., "In-Depth Verification of Sentinel-1 and TerraSAR-X Geolocation Accuracy
 * Using the Australian Corner Reflector Array", IEEE TGRS 59(2), 2021, eq. 21; the S1 ETAD ATBD and
 * product annotation ({@code referenceTauMid}; the ETAD {@code bistaticCorrectionAz} layer equals
 * {@code dt} and SNAP's ETAD resampler uses {@code dataTime = geometricTime + azCorr}); isce-framework
 * s1-reader {@code Sentinel1BurstSlc.bistatic_delay} ("needs to be added to the SLC tagged azimuth time").
 * Checked against an S1A IW ETAD product: {@code dt} reproduces {@code bistaticCorrectionAz} of all three
 * sub-swaths to &lt; 1 ns, and {@code tau_mid} computed as below equals {@code referenceTauMid} exactly.
 * <p>
 * The parameters are captured by the Sentinel-1 readers into the abstracted-metadata sub-element
 * {@link #ELEMENT} (one {@code Swath} child per sub-swath), so they survive TOPSAR-Split (which keeps only
 * its sub-swath), TOPSAR-Deburst and TOPSAR-Merge (which re-unites the sub-swaths). For products written
 * before the element existed they are reconstructed from the original annotations where possible.
 */
public final class S1BistaticCorrection {

    /** Abstracted-metadata sub-element holding the parameters. */
    public static final String ELEMENT = "Bistatic_Correction";
    /** One child of {@link #ELEMENT} per sub-swath, named after the sub-swath (IW1, EW3, S4, ...). */
    public static final String REFERENCE_SWATH = "reference_swath";
    public static final String MODEL = "model";
    public static final String SWATH = "swath";
    /** Downlink rank: number of PRIs between pulse transmission and echo reception. */
    public static final String RANK = "rank";
    /** Raw-data downlink PRF [Hz]. */
    public static final String PRF = "prf";
    /** Two-way slant-range time of the reference mid-swath [s]. */
    public static final String TAU_MID = "tau_mid";
    public static final String TAU_MID_SOURCE = "tau_mid_source";
    /** Two-way slant-range time of the sub-swath's first / last sample [s]. */
    public static final String TAU_FIRST = "tau_first";
    public static final String TAU_LAST = "tau_last";
    /** Two-way slant-range time of the sub-swath's first / last valid sample [s] (TOPS burst valid area). */
    public static final String TAU_FIRST_VALID = "tau_first_valid";
    public static final String TAU_LAST_VALID = "tau_last_valid";

    /** Written by {@code S1ETADCorrectionOp} when an ETAD azimuth correction was resampled into the pixels. */
    public static final String ETAD_AZIMUTH_APPLIED = "etad_azimuth_applied";

    public static final String TAU_MID_REFERENCE_SWATH = "reference sub-swath annotation";
    public static final String TAU_MID_REFERENCE_SWATH_GRD = "reference sub-swath GRD merge bounds (approximate)";
    public static final String TAU_MID_OWN_SWATH = "own sub-swath";
    public static final String TAU_MID_OWN_SWATH_APPROX = "own sub-swath (approximate: reference sub-swath not available)";

    static final String MODEL_TEXT = "t_data = t_geometric + rank*PRI - (tau + tau_mid)/2; tau two-way slant range time";

    /** Tolerance when checking that the product's range extent is covered by the known sub-swaths [s two-way]. */
    static final double COVERAGE_TOLERANCE = 1.0e-6;

    private final String[] names;
    private final int[] rank;
    private final double[] pri;
    private final double[] tauMid;
    private final double[] tauFirst;
    private final double[] tauLast;
    /** upperBound[i]: tau at which sub-swath i hands over to sub-swath i+1 (last entry +inf). */
    private final double[] upperBound;
    private final boolean tauMidApproximate;

    private S1BistaticCorrection(final List<Swath> swaths) {
        swaths.sort(Comparator.comparingDouble(s -> s.tauFirst));
        final int n = swaths.size();
        names = new String[n];
        rank = new int[n];
        pri = new double[n];
        tauMid = new double[n];
        tauFirst = new double[n];
        tauLast = new double[n];
        upperBound = new double[n];
        boolean approx = false;
        for (int i = 0; i < n; i++) {
            final Swath s = swaths.get(i);
            names[i] = s.name;
            rank[i] = s.rank;
            pri[i] = 1.0 / s.prf;
            tauMid[i] = s.tauMid;
            tauFirst[i] = s.tauFirst;
            tauLast[i] = s.tauLast;
            approx |= TAU_MID_OWN_SWATH_APPROX.equals(s.tauMidSource);
        }
        // Overlap rule of TOPSAR-Deburst (and, within a few samples, TOPSAR-Merge): the boundary between
        // adjacent sub-swaths is the mid-point between the last valid sample of the near one and the
        // first valid sample of the far one. GRD merge bounds abut, so this is the GRD seam.
        for (int i = 0; i < n - 1; i++) {
            upperBound[i] = 0.5 * (swaths.get(i).tauLastValid + swaths.get(i + 1).tauFirstValid);
        }
        if (n > 0) {
            upperBound[n - 1] = Double.POSITIVE_INFINITY;
        }
        tauMidApproximate = approx;
    }

    /**
     * Azimuth time offset to add to a target's geometric zero-Doppler time to predict where it is in the
     * product: {@code rank_s*PRI_s - (tau + tau_mid)/2}.
     *
     * @param tau two-way slant-range time [s]
     * @return offset [s]
     */
    public double getAzimuthTimeOffset(final double tau) {
        final int s = selectSwath(tau);
        return rank[s] * pri[s] - 0.5 * (tau + tauMid[s]);
    }

    /**
     * {@link #getAzimuthTimeOffset} for a one-way slant range, in days (the unit of the geocoders' MJD
     * zero-Doppler times).
     *
     * @param slantRange one-way slant range [m]
     * @return offset [days]
     */
    public double getAzimuthTimeOffsetDays(final double slantRange) {
        return getAzimuthTimeOffset(2.0 * slantRange / Constants.lightSpeed) / Constants.secondsInDay;
    }

    /**
     * Index (into {@link #getSwathNames()}) of the sub-swath whose samples cover the two-way time
     * {@code tau}; outside all sub-swaths the nearest one.
     */
    public int selectSwath(final double tau) {
        for (int i = 0; i < upperBound.length - 1; i++) {
            if (tau < upperBound[i]) {
                return i;
            }
        }
        return upperBound.length - 1;
    }

    /** Sub-swath names in order of increasing range. */
    public String[] getSwathNames() {
        return names.clone();
    }

    /** True when at least one sub-swath uses its own mid-swath because the reference was unavailable. */
    public boolean isTauMidApproximate() {
        return tauMidApproximate;
    }

    /** True when [tauMin, tauMax] (two-way, s) lies within the known sub-swaths, give or take {@link #COVERAGE_TOLERANCE}. */
    public boolean covers(final double tauMin, final double tauMax) {
        return tauMin >= tauFirst[0] - COVERAGE_TOLERANCE && tauMax <= tauLast[tauLast.length - 1] + COVERAGE_TOLERANCE;
    }

    // ---------------------------------------------------------------------------------------------
    // Operator entry point
    // ---------------------------------------------------------------------------------------------

    /**
     * Whether a geocoder must apply the Sentinel-1 residual at all: only for Sentinel-1, only when the
     * IPF bulk correction is recorded, and not when ETAD already resampled an azimuth correction (whose
     * {@code bistaticCorrectionAz} layer is this same {@code dt}) into the pixels.
     */
    public static boolean residualApplies(final boolean bulkCorrectionApplied, final String mission,
                                          final boolean etadAzimuthApplied) {
        return bulkCorrectionApplied && mission != null
                && mission.toUpperCase(Locale.ROOT).startsWith("SENTINEL-1") && !etadAzimuthApplied;
    }

    /**
     * The residual model a geocoder should apply to a product, or null for "apply no residual".
     * <p>
     * Reads {@link #ELEMENT}; if absent (product written by an older SNAP) reconstructs it from the
     * original annotations still in the product. Logs once: INFO for ETAD suppression or reconstruction,
     * WARNING when only an approximate {@code tau_mid} is available or when no residual can be applied.
     *
     * @param absRoot       abstracted metadata
     * @param origProdRoot  original product metadata (may be null)
     * @param mission       mission name
     * @param operatorName  prefix for log messages
     */
    public static S1BistaticCorrection createForGeocoding(final MetadataElement absRoot, final MetadataElement origProdRoot,
                                                          final String mission, final String operatorName) {
        final boolean bulk = absRoot.getAttributeInt(AbstractMetadata.bistatic_correction_applied, 0) == 1;
        final boolean etadAz = absRoot.getAttributeInt(ETAD_AZIMUTH_APPLIED, 0) == 1;
        if (!residualApplies(bulk, mission, false)) {
            return null;
        }
        if (etadAz) {
            SystemUtils.LOG.info(operatorName + ": suppressing the Sentinel-1 bistatic azimuth residual - the ETAD "
                    + "azimuth correction already applied to this product's pixels contains it.");
            return null;
        }

        final MetadataElement elem = absRoot.getElement(ELEMENT);
        S1BistaticCorrection model = elem != null ? fromElement(elem) : null;
        if (model == null) {
            model = fromElement(createElement(origProdRoot));
            if (model == null) {
                SystemUtils.LOG.warning(operatorName + ": Sentinel-1 bistatic azimuth residual NOT applied - neither the "
                        + ELEMENT + " metadata nor the downlink rank/PRF annotations are in this product. Expect an "
                        + "along-track geolocation error of up to about 3.6 m (largest in IW1, under 1.5 m in IW3).");
                return null;
            }
            SystemUtils.LOG.info(operatorName + ": Sentinel-1 bistatic parameters reconstructed from the original "
                    + "annotations (product written without " + ELEMENT + ")");
        }

        if (absRoot.getAttributeInt(AbstractMetadata.srgr_flag, 0) == 0) {
            final double r0 = absRoot.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel, 0);
            final double spacing = absRoot.getAttributeDouble(AbstractMetadata.range_spacing, 0);
            final int width = absRoot.getAttributeInt(AbstractMetadata.num_samples_per_line, 0);
            if (r0 > 0 && spacing > 0 && width > 0) {
                final double tauMin = 2.0 * r0 / Constants.lightSpeed;
                final double tauMax = 2.0 * (r0 + (width - 1) * spacing) / Constants.lightSpeed;
                if (!model.covers(tauMin, tauMax)) {
                    SystemUtils.LOG.warning(operatorName + ": Sentinel-1 bistatic azimuth residual NOT applied - the "
                            + "product's range extent is not covered by the known sub-swaths "
                            + Arrays.toString(model.names) + " (e.g. a TOPSAR-Merge output written by an older SNAP). "
                            + "Expect an along-track geolocation error of a few metres.");
                    return null;
                }
            }
        }

        if (model.isTauMidApproximate()) {
            SystemUtils.LOG.warning(operatorName + ": Sentinel-1 bistatic residual uses each sub-swath's own mid-swath "
                    + "range time because the reference sub-swath (IW2/EW3) is not in the metadata; this adds an "
                    + "along-track error of up to ~1.2 m for IW1/IW3 (none for IW2).");
        }
        return model;
    }

    /**
     * The azimuth time offset a geocoder adds to a target's geometric zero-Doppler time, by the rule the
     * Range-Doppler Terrain-Correction applies: without an IPF bulk correction
     * ({@code bistatic_correction_applied == 0}) the full bistatic term R/c; with it, the Sentinel-1 residual
     * when {@code residual} is non-null (see {@link #createForGeocoding}) and nothing otherwise (other missions
     * correct every sample in their processor).
     *
     * @param bulkCorrectionApplied {@code bistatic_correction_applied == 1}
     * @param residual              the Sentinel-1 residual, or null
     * @param slantRange            one-way slant range [m]
     * @return offset [days]
     */
    public static double azimuthTimeOffsetDays(final boolean bulkCorrectionApplied, final S1BistaticCorrection residual,
                                               final double slantRange) {
        if (!bulkCorrectionApplied) {
            return slantRange / Constants.lightSpeedInMetersPerDay;
        }
        return residual != null ? residual.getAzimuthTimeOffsetDays(slantRange) : 0.0;
    }

    // ---------------------------------------------------------------------------------------------
    // Metadata element
    // ---------------------------------------------------------------------------------------------

    /** Parse {@link #ELEMENT}; null when it holds no usable sub-swath. */
    public static S1BistaticCorrection fromElement(final MetadataElement elem) {
        if (elem == null) {
            return null;
        }
        final List<Swath> swaths = new ArrayList<>();
        for (MetadataElement e : elem.getElements()) {
            final Swath s = new Swath(e.getAttributeString(SWATH, e.getName()));
            s.rank = e.getAttributeInt(RANK, 0);
            s.prf = e.getAttributeDouble(PRF, 0);
            s.tauMid = e.getAttributeDouble(TAU_MID, Double.NaN);
            s.tauMidSource = e.getAttributeString(TAU_MID_SOURCE, "");
            s.tauFirst = e.getAttributeDouble(TAU_FIRST, Double.NaN);
            s.tauLast = e.getAttributeDouble(TAU_LAST, Double.NaN);
            s.tauFirstValid = e.getAttributeDouble(TAU_FIRST_VALID, s.tauFirst);
            s.tauLastValid = e.getAttributeDouble(TAU_LAST_VALID, s.tauLast);
            if (s.isUsable()) {
                swaths.add(s);
            }
        }
        return swaths.isEmpty() ? null : new S1BistaticCorrection(swaths);
    }

    /**
     * Build {@link #ELEMENT} from the Sentinel-1 annotations under {@code Original_Product_Metadata/annotation}.
     * <p>
     * SLC: one annotation per sub-swath; rank and PRF from its single downlinkInformation; extent from
     * slantRangeTime and numberOfSamples, valid extent from the bursts' first/lastValidSample (as
     * {@code Sentinel1Utils}); mid-swath {@code slantRangeTime + (numberOfSamples-1)/(2*rangeSamplingRate)},
     * which equals ETAD's {@code referenceTauMid}.
     * <p>
     * GRD: one annotation holding a downlinkInformation per sub-swath; each sub-swath's extent comes from
     * {@code swathMerging} (ground-range sample bounds) converted to slant range with the mid-azimuth GRSR
     * polynomial; the reference mid-swath is the middle of the reference sub-swath's merged extent. That
     * differs from the SLC definition by a few km at most, i.e. a few cm in azimuth (1 km of tau_mid moves
     * the residual by 3.3 us, ~2 cm).
     *
     * @return the element, or null if no sub-swath has rank and PRF
     */
    public static MetadataElement createElement(final MetadataElement origProdRoot) {
        if (origProdRoot == null) {
            return null;
        }
        final MetadataElement annotation = origProdRoot.getElement("annotation");
        if (annotation == null) {
            return null;
        }
        final Map<String, Swath> swaths = new LinkedHashMap<>();
        boolean grd = false;
        for (MetadataElement annot : annotation.getElements()) {
            try {
                grd |= parseAnnotation(annot.getElement("product"), swaths);
            } catch (RuntimeException e) {
                SystemUtils.LOG.log(Level.FINE, "S1BistaticCorrection: skipping annotation " + annot.getName(), e);
            }
        }
        swaths.values().removeIf(s -> !(s.rank > 0 && s.prf > 0 && Double.isFinite(s.tauFirst) && Double.isFinite(s.tauLast)));
        if (swaths.isEmpty()) {
            return null;
        }

        final String referenceSwath = referenceSwath(swaths.keySet().iterator().next());
        final Swath ref = referenceSwath != null ? swaths.get(referenceSwath) : null;
        for (Swath s : swaths.values()) {
            if (ref != null) {
                s.tauMid = ref.ownMid;
                s.tauMidSource = grd ? TAU_MID_REFERENCE_SWATH_GRD : TAU_MID_REFERENCE_SWATH;
            } else {
                s.tauMid = s.ownMid;
                s.tauMidSource = referenceSwath != null ? TAU_MID_OWN_SWATH_APPROX : TAU_MID_OWN_SWATH;
            }
        }

        final MetadataElement elem = new MetadataElement(ELEMENT);
        elem.setAttributeString(MODEL, MODEL_TEXT);
        elem.setAttributeString(REFERENCE_SWATH, referenceSwath != null ? referenceSwath : "own sub-swath");
        for (Swath s : swaths.values()) {
            elem.addElement(s.toElement());
        }
        return elem;
    }

    /** Add {@link #ELEMENT} to the abstracted metadata (readers). Does nothing if nothing usable is annotated. */
    public static void addToAbstractedMetadata(final MetadataElement absRoot, final MetadataElement origProdRoot) {
        final MetadataElement elem = createElement(origProdRoot);
        if (elem == null) {
            SystemUtils.LOG.warning("Sentinel-1: no downlink rank/PRF found in the annotations - the bistatic "
                    + "azimuth residual cannot be applied by the geocoders");
            return;
        }
        final MetadataElement old = absRoot.getElement(ELEMENT);
        if (old != null) {
            absRoot.removeElement(old);
        }
        absRoot.addElement(elem);
    }

    /**
     * Add {@link #ELEMENT} to {@code absRoot} from the original annotations if it is missing (a product
     * written by an older SNAP). Operators that prune the annotations (TOPSAR-Split) call this first so the
     * parameters, in particular the reference sub-swath's mid-swath time, survive the pruning. Does nothing
     * if the element is already there or nothing usable is annotated.
     */
    public static void ensureElement(final MetadataElement absRoot, final MetadataElement origProdRoot) {
        if (absRoot == null || absRoot.getElement(ELEMENT) != null) {
            return;
        }
        final MetadataElement elem = createElement(origProdRoot);
        if (elem != null) {
            absRoot.addElement(elem);
        }
    }

    /** Keep only {@code swathName} in {@link #ELEMENT} (TOPSAR-Split). */
    public static void retainSwath(final MetadataElement absRoot, final String swathName) {
        final MetadataElement elem = absRoot.getElement(ELEMENT);
        if (elem == null || swathName == null) {
            return;
        }
        for (MetadataElement e : elem.getElements()) {
            if (!swathName.equalsIgnoreCase(e.getAttributeString(SWATH, e.getName()))) {
                elem.removeElement(e);
            }
        }
    }

    /**
     * Unite the sub-swaths of several products' {@link #ELEMENT}s into the target's (TOPSAR-Merge of
     * Split products). The target keeps its own element when no source has one.
     */
    public static void mergeSwaths(final MetadataElement targetAbsRoot, final MetadataElement... sourceAbsRoots) {
        mergeSwaths(targetAbsRoot, sourceAbsRoots, null);
    }

    /**
     * {@link #mergeSwaths(MetadataElement, MetadataElement...)}, reconstructing the element of a source
     * written by an older SNAP from its original annotations ({@code sourceOrigRoots[i]}, may be null).
     * <p>
     * A Split product made by an older SNAP keeps only its own sub-swath's annotation, so its reconstructed
     * IW1/IW3 (EW1/2/4/5) parameters use their own mid-swath time. When the reference sub-swath is among the
     * merged sources, its exact mid-swath time replaces those approximations.
     */
    public static void mergeSwaths(final MetadataElement targetAbsRoot, final MetadataElement[] sourceAbsRoots,
                                   final MetadataElement[] sourceOrigRoots) {
        MetadataElement merged = null;
        for (int i = 0; i < sourceAbsRoots.length; i++) {
            final MetadataElement src = sourceAbsRoots[i];
            MetadataElement srcElem = src != null ? src.getElement(ELEMENT) : null;
            if (srcElem == null && sourceOrigRoots != null && i < sourceOrigRoots.length) {
                srcElem = createElement(sourceOrigRoots[i]);
            }
            if (srcElem == null) {
                continue;
            }
            if (merged == null) {
                merged = new MetadataElement(ELEMENT);
                for (MetadataAttribute a : srcElem.getAttributes()) {
                    merged.addAttribute(a.createDeepClone());
                }
            }
            for (MetadataElement e : srcElem.getElements()) {
                if (merged.getElement(e.getName()) == null) {
                    merged.addElement(e.createDeepClone());
                }
            }
        }
        if (merged == null) {
            return;
        }
        useReferenceTauMid(merged);
        final MetadataElement old = targetAbsRoot.getElement(ELEMENT);
        if (old != null) {
            targetAbsRoot.removeElement(old);
        }
        targetAbsRoot.addElement(merged);
    }

    /**
     * Replace own-sub-swath approximations of {@code tau_mid} with the reference sub-swath's, when the
     * reference is in {@code elem} with an exact value.
     */
    private static void useReferenceTauMid(final MetadataElement elem) {
        MetadataElement ref = null;
        for (MetadataElement e : elem.getElements()) {
            final String name = e.getAttributeString(SWATH, e.getName());
            if (name.equalsIgnoreCase(referenceSwath(name))
                    && !TAU_MID_OWN_SWATH_APPROX.equals(e.getAttributeString(TAU_MID_SOURCE, ""))) {
                ref = e;
                break;
            }
        }
        if (ref == null) {
            return;
        }
        final double refTauMid = ref.getAttributeDouble(TAU_MID, Double.NaN);
        if (!Double.isFinite(refTauMid)) {
            return;
        }
        final String refSource = ref.getAttributeString(TAU_MID_SOURCE, TAU_MID_REFERENCE_SWATH);
        for (MetadataElement e : elem.getElements()) {
            if (TAU_MID_OWN_SWATH_APPROX.equals(e.getAttributeString(TAU_MID_SOURCE, ""))) {
                e.setAttributeDouble(TAU_MID, refTauMid);
                e.setAttributeString(TAU_MID_SOURCE, refSource);
            }
        }
        elem.setAttributeString(REFERENCE_SWATH, ref.getAttributeString(SWATH, ref.getName()));
    }

    static String referenceSwath(final String anySwath) {
        if (anySwath == null) {
            return null;
        }
        final String s = anySwath.toUpperCase();
        if (s.startsWith("IW")) {
            return "IW2";
        }
        if (s.startsWith("EW")) {
            return "EW3";
        }
        return null;    // SM (S1..S6), WV: each swath is its own reference
    }

    /** @return true if the annotation is a GRD (merged sub-swaths) annotation */
    private static boolean parseAnnotation(final MetadataElement product, final Map<String, Swath> swaths) {
        if (product == null) {
            return false;
        }
        final MetadataElement adsHeader = product.getElement("adsHeader");
        final MetadataElement generalAnnotation = product.getElement("generalAnnotation");
        final MetadataElement imageInformation = product.getElement("imageAnnotation").getElement("imageInformation");
        final String annotSwath = adsHeader.getAttributeString("swath");
        final boolean grd = "GRD".equalsIgnoreCase(adsHeader.getAttributeString("productType", ""));

        final List<Swath> found = new ArrayList<>();
        final MetadataElement dlList = generalAnnotation.getElement("downlinkInformationList");
        if (dlList != null) {
            for (MetadataElement dl : dlList.getElements()) {
                final String name = dl.getAttributeString("swath", annotSwath);
                if (swaths.containsKey(name)) {
                    continue;   // other polarisation / WV imagette of a sub-swath already captured
                }
                final Swath s = new Swath(name);
                s.prf = Double.parseDouble(dl.getAttributeString("prf"));
                final MetadataElement values = dl.getElement("downlinkValues");
                s.rank = values != null ? Integer.parseInt(values.getAttributeString("rank", "0")) : 0;
                found.add(s);
            }
        }
        if (found.isEmpty()) {
            return grd;
        }

        if (grd) {
            addGrdExtents(product, imageInformation, found);
        } else {
            final Swath s = found.get(0);
            final double fs = Double.parseDouble(generalAnnotation.getElement("productInformation")
                    .getAttributeString("rangeSamplingRate"));
            final double srt = Double.parseDouble(imageInformation.getAttributeString("slantRangeTime"));
            final int numSamples = Integer.parseInt(imageInformation.getAttributeString("numberOfSamples"));
            s.tauFirst = srt;
            s.tauLast = srt + (numSamples - 1) / fs;
            s.ownMid = srt + (numSamples - 1) / (2.0 * fs);
            final int[] valid = validSampleRange(product.getElement("swathTiming"), numSamples);
            s.tauFirstValid = srt + valid[0] / fs;
            s.tauLastValid = srt + valid[1] / fs;
        }
        for (Swath s : found) {
            swaths.put(s.name, s);
        }
        return grd;
    }

    /** First / last valid sample of a TOPS sub-swath, as Sentinel1Utils computes them. */
    private static int[] validSampleRange(final MetadataElement swathTiming, final int numSamples) {
        int first = 0;
        int last = numSamples - 1;
        final MetadataElement burstList = swathTiming != null ? swathTiming.getElement("burstList") : null;
        if (burstList == null) {
            return new int[]{first, last};
        }
        int maxFirst = 0;
        int minLast = numSamples;
        boolean any = false;
        for (MetadataElement burst : burstList.getElements()) {
            for (int v : intArray(burst.getElement("firstValidSample"), "firstValidSample")) {
                if (v != -1 && v > maxFirst) {
                    maxFirst = v;
                }
                any |= v != -1;
            }
            for (int v : intArray(burst.getElement("lastValidSample"), "lastValidSample")) {
                if (v != -1 && v < minLast) {
                    minLast = v;
                }
            }
        }
        if (any) {
            first = maxFirst;
            last = Math.min(minLast, numSamples - 1);
        }
        return new int[]{first, last};
    }

    private static int[] intArray(final MetadataElement elem, final String tag) {
        if (elem == null) {
            return new int[0];
        }
        final String str = elem.getAttributeString(tag, "");
        final StringTokenizer st = new StringTokenizer(str);
        final int[] out = new int[st.countTokens()];
        for (int i = 0; i < out.length; i++) {
            out[i] = Integer.parseInt(st.nextToken());
        }
        return out;
    }

    /** GRD: sub-swath slant-range extents from swathMerging bounds and the mid-azimuth GRSR polynomial. */
    private static void addGrdExtents(final MetadataElement product, final MetadataElement imageInformation,
                                      final List<Swath> found) {
        final double groundSpacing = Double.parseDouble(imageInformation.getAttributeString("rangePixelSpacing"));
        final int numSamples = Integer.parseInt(imageInformation.getAttributeString("numberOfSamples"));
        final int numLines = Integer.parseInt(imageInformation.getAttributeString("numberOfLines"));
        final double[] grsr = midGrsr(product.getElement("coordinateConversion"));
        if (grsr == null) {
            return;
        }

        final Map<String, int[]> bounds = new LinkedHashMap<>();
        final MetadataElement merging = product.getElement("swathMerging");
        final MetadataElement mergeList = merging != null ? merging.getElement("swathMergeList") : null;
        if (mergeList != null) {
            for (MetadataElement merge : mergeList.getElements()) {
                final MetadataElement boundsList = merge.getElement("swathBoundsList");
                final int[] b = boundsAtLine(boundsList, numLines / 2);
                if (b != null) {
                    bounds.put(merge.getAttributeString("swath"), b);
                }
            }
        }
        if (bounds.isEmpty() && found.size() == 1) {
            bounds.put(found.get(0).name, new int[]{0, numSamples - 1});   // single-swath GRD (SM)
        }
        for (Swath s : found) {
            final int[] b = bounds.get(s.name);
            if (b == null) {
                continue;
            }
            s.tauFirst = grsrTau(grsr, b[0] * groundSpacing);
            s.tauLast = grsrTau(grsr, b[1] * groundSpacing);
            s.tauFirstValid = s.tauFirst;
            s.tauLastValid = s.tauLast;
            s.ownMid = 0.5 * (s.tauFirst + s.tauLast);
        }
    }

    /** [firstRangeSample, lastRangeSample] of the swathBounds entry covering {@code line} (else the nearest). */
    private static int[] boundsAtLine(final MetadataElement boundsList, final int line) {
        if (boundsList == null) {
            return null;
        }
        int[] best = null;
        int bestDist = Integer.MAX_VALUE;
        for (MetadataElement b : boundsList.getElements()) {
            final int l0 = Integer.parseInt(b.getAttributeString("firstAzimuthLine"));
            final int l1 = Integer.parseInt(b.getAttributeString("lastAzimuthLine"));
            final int dist = line < l0 ? l0 - line : (line > l1 ? line - l1 : 0);
            if (dist < bestDist) {
                bestDist = dist;
                best = new int[]{Integer.parseInt(b.getAttributeString("firstRangeSample")),
                        Integer.parseInt(b.getAttributeString("lastRangeSample"))};
            }
        }
        return best;
    }

    /** {gr0, c0, c1, ...} of the middle coordinateConversion entry, or null. */
    private static double[] midGrsr(final MetadataElement coordinateConversion) {
        final MetadataElement list = coordinateConversion != null
                ? coordinateConversion.getElement("coordinateConversionList") : null;
        if (list == null || list.getNumElements() == 0) {
            return null;
        }
        final MetadataElement mid = list.getElementAt(list.getNumElements() / 2);
        final MetadataElement coefElem = mid.getElement("grsrCoefficients");
        if (coefElem == null) {
            return null;
        }
        final StringTokenizer st = new StringTokenizer(coefElem.getAttributeString("grsrCoefficients", ""));
        final double[] out = new double[st.countTokens() + 1];
        out[0] = Double.parseDouble(mid.getAttributeString("gr0", "0"));
        for (int i = 1; i < out.length; i++) {
            out[i] = Double.parseDouble(st.nextToken());
        }
        return out.length > 1 ? out : null;
    }

    private static double grsrTau(final double[] grsr, final double groundRange) {
        final double g = groundRange - grsr[0];
        double r = 0;
        for (int i = grsr.length - 1; i >= 1; i--) {
            r = r * g + grsr[i];
        }
        return 2.0 * r / Constants.lightSpeed;
    }

    private static final class Swath {
        final String name;
        int rank;
        double prf;
        double tauFirst = Double.NaN;
        double tauLast = Double.NaN;
        double tauFirstValid = Double.NaN;
        double tauLastValid = Double.NaN;
        double ownMid = Double.NaN;
        double tauMid = Double.NaN;
        String tauMidSource = "";

        Swath(final String name) {
            this.name = name;
        }

        boolean isUsable() {
            return rank > 0 && prf > 0 && Double.isFinite(tauMid) && Double.isFinite(tauFirst) && Double.isFinite(tauLast)
                    && Double.isFinite(tauFirstValid) && Double.isFinite(tauLastValid);
        }

        MetadataElement toElement() {
            final MetadataElement e = new MetadataElement(name);
            e.setAttributeString(SWATH, name);
            e.setAttributeInt(RANK, rank);
            addDouble(e, PRF, prf, "Hz");
            addDouble(e, TAU_MID, tauMid, "s");
            e.setAttributeString(TAU_MID_SOURCE, tauMidSource);
            addDouble(e, TAU_FIRST, tauFirst, "s");
            addDouble(e, TAU_LAST, tauLast, "s");
            addDouble(e, TAU_FIRST_VALID, tauFirstValid, "s");
            addDouble(e, TAU_LAST_VALID, tauLastValid, "s");
            return e;
        }

        private static void addDouble(final MetadataElement e, final String name, final double value, final String unit) {
            final MetadataAttribute a = new MetadataAttribute(name, ProductData.TYPE_FLOAT64);
            a.getData().setElemDouble(value);
            a.setUnit(unit);
            e.addAttribute(a);
        }
    }
}
