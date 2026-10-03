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

/**
 * Pure per-pixel sea-ice classification logic: incidence-angle
 * normalization (eq. 1), the rule cascade (§2.3), the low-wind ambiguity
 * gate (§2.4), and the confidence heuristic (§2.5) of
 * {@code docs/Sea-Ice-Classification-Op-Spec.md}. Kept separate from
 * {@link SeaIceClassificationOp} so the classification logic is
 * unit-testable without any GPF/Tile scaffolding.
 */
public final class IceClassificationRules {

    public static final byte OPEN_WATER = 0;
    public static final byte LEVEL_ICE = 1;
    public static final byte DEFORMED_ICE = 2;
    public static final byte AMBIGUOUS_LOW_WIND = 3;

    private IceClassificationRules() {
    }

    /**
     * eq. 1: incidence-angle normalization. A no-op when {@code thetaDeg == thetaRefDeg}.
     * <p>
     * <b>Spec correction:</b> the original spec text wrote this as
     * {@code sigma0_dB - n*10*log10(cos(theta_ref)/cos(theta))}, but that
     * formula makes the corrected value MORE attenuated as theta grows past
     * thetaRef — the opposite of compensating for backscatter's well-known
     * falloff with increasing incidence angle, which is the explicit intent
     * stated in the spec's own test-plan item 1 ("matches the known
     * backscatter-vs-incidence-angle falloff"). Caught by that very test:
     * {@code testIncidenceAngleNormalizationDirection} failed against the
     * literal formula. The ratio is swapped here
     * ({@code cos(theta)/cos(theta_ref)}) so a pixel at theta &gt; thetaRef
     * (more attenuated raw backscatter) is corrected UPWARD toward what it
     * would read at thetaRef, matching the physical intent. See
     * docs/Sea-Ice-Classification-Op-Spec.md §8a.
     */
    public static double normalizeIncidenceAngle(final double sigma0Db, final double thetaDeg,
                                                  final double thetaRefDeg, final double n) {
        final double thetaRefRad = Math.toRadians(thetaRefDeg);
        final double thetaRad = Math.toRadians(thetaDeg);
        return sigma0Db - n * 10.0 * Math.log10(Math.cos(thetaRad) / Math.cos(thetaRefRad));
    }

    /**
     * §2.3 rule cascade, first match wins. {@code contrast},
     * {@code contrastOpenWaterMax} and {@code contrastDeformedMin} are all
     * nullable: a null {@code contrast} (texture inactive/unavailable) or a
     * null threshold (not yet user-calibrated, per the spec's default)
     * disables that specific texture sub-condition without disabling the
     * rest of the cascade.
     */
    public static byte classify(final double coPolDb, final double crossPolDb,
                                 final double hvOpenWaterMax, final double hhOpenWaterMax,
                                 final double hvDeformedMin,
                                 final Double contrast, final Double contrastOpenWaterMax,
                                 final Double contrastDeformedMin) {

        final boolean openWaterByContrast = contrast == null || contrastOpenWaterMax == null
                || contrast <= contrastOpenWaterMax;
        if (crossPolDb <= hvOpenWaterMax && coPolDb <= hhOpenWaterMax && openWaterByContrast) {
            return OPEN_WATER;
        }

        final boolean deformedByContrast = contrast != null && contrastDeformedMin != null
                && contrast >= contrastDeformedMin;
        if (crossPolDb >= hvDeformedMin || deformedByContrast) {
            return DEFORMED_ICE;
        }

        return LEVEL_ICE;
    }

    /**
     * §2.4: reassigns {@code OPEN_WATER}/{@code LEVEL_ICE} to
     * {@code AMBIGUOUS_LOW_WIND} under low collocated wind speed. A null
     * {@code windSpeed} (band not supplied) leaves {@code ruleClass}
     * unchanged, as does a {@code DEFORMED_ICE} input (roughness from
     * deformation is not confounded by wind the same way).
     */
    public static byte applyLowWindGate(final byte ruleClass, final Double windSpeed,
                                         final double lowWindThreshold) {
        if (windSpeed != null && windSpeed < lowWindThreshold
                && (ruleClass == OPEN_WATER || ruleClass == LEVEL_ICE)) {
            return AMBIGUOUS_LOW_WIND;
        }
        return ruleClass;
    }

    /**
     * §2.5: a simple min-distance-to-active-threshold heuristic, not a
     * calibrated probability (documented as such in the operator's output
     * band description too).
     * <p>
     * <b>Fixed dimensional inconsistency:</b> an earlier version normalized
     * both the dB-unit backscatter distances AND the contrast-unit texture
     * distances by the same {@code confidenceNormDb}. GLCM contrast has no
     * fixed physical scale (the spec itself notes absolute contrast values
     * are scene/quantization-dependent) — in practice that meant any
     * contrast-driven pixel whose distance-to-threshold was even moderately
     * far in contrast-units (tens to hundreds, typical for GLCM) saturated
     * to confidence=1.0 regardless of how close it actually was to the
     * threshold on that scene's real contrast scale, making the confidence
     * band actively misleading (false certainty) whenever texture was the
     * deciding factor — exactly the scenario the recommended
     * {@code Calibration -> GLCM -> Sea-Ice-Classification} graph exists to
     * enable. Fixed by computing two independent [0,1] sub-confidences —
     * one for the dB-unit distances normalized by {@code confidenceNormDb},
     * one for the contrast-unit distance (when active) normalized by the
     * separate {@code confidenceNormContrast} — and taking their minimum,
     * rather than mixing raw distances of two different units under one
     * divisor.
     */
    public static double confidence(final double coPolDb, final double crossPolDb, final Double contrast,
                                     final double hvOpenWaterMax, final double hhOpenWaterMax,
                                     final double hvDeformedMin,
                                     final Double contrastOpenWaterMax, final Double contrastDeformedMin,
                                     final double confidenceNormDb, final double confidenceNormContrast) {

        double minDistanceDb = Math.min(Math.abs(crossPolDb - hvOpenWaterMax), Math.abs(coPolDb - hhOpenWaterMax));
        minDistanceDb = Math.min(minDistanceDb, Math.abs(crossPolDb - hvDeformedMin));
        double confidenceFromDb = clamp01(minDistanceDb / confidenceNormDb);

        Double minDistanceContrast = null;
        if (contrast != null) {
            if (contrastOpenWaterMax != null) {
                minDistanceContrast = Math.abs(contrast - contrastOpenWaterMax);
            }
            if (contrastDeformedMin != null) {
                final double d = Math.abs(contrast - contrastDeformedMin);
                minDistanceContrast = (minDistanceContrast == null) ? d : Math.min(minDistanceContrast, d);
            }
        }
        if (minDistanceContrast == null) {
            return confidenceFromDb;
        }
        final double confidenceFromContrast = clamp01(minDistanceContrast / confidenceNormContrast);
        return Math.min(confidenceFromDb, confidenceFromContrast);
    }

    private static double clamp01(final double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }
}
