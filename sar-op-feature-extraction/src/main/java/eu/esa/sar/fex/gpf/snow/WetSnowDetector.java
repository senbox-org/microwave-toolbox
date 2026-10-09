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

/**
 * Pure per-pixel math for Wet Snow Mapping, eq. 1-3 of
 * {@code docs/Wet-Snow-Mapping-Op-Spec.md} §2. Kept separate from
 * {@link WetSnowMappingOp} so the core change-detection logic is
 * unit-testable without any GPF/Tile scaffolding.
 */
public final class WetSnowDetector {

    private WetSnowDetector() {
    }

    /**
     * eq. 1: mean linear intensity over the valid entries of {@code referenceLinearIntensities}
     * (same length as {@code valid}), or NaN if none are valid. Averaged in linear units, not
     * dB - see the spec's §2.1 rationale (a dB-domain average would be a biased geometric mean
     * of the underlying power).
     */
    public static double referenceCompositeLinearIntensity(final double[] referenceLinearIntensities,
                                                             final boolean[] valid) {
        double sum = 0.0;
        int count = 0;
        for (int i = 0; i < referenceLinearIntensities.length; i++) {
            if (valid[i]) {
                sum += referenceLinearIntensities[i];
                count++;
            }
        }
        return (count > 0) ? (sum / count) : Double.NaN;
    }

    /** eq. 2: current-scene dB minus reference-composite dB. */
    public static double deltaDb(final double sourceDb, final double referenceCompositeDb) {
        return sourceDb - referenceCompositeDb;
    }

    /**
     * §2.3's threshold test only - WET_SNOW if {@code deltaDb} is at or below the threshold,
     * NOT_WET_SNOW otherwise. NO_DATA and UNRELIABLE are decided by the caller before this is
     * reached (they depend on input validity/masking this class never sees).
     */
    public static byte classify(final double deltaDb, final double wetSnowThresholdDb) {
        return (deltaDb <= wetSnowThresholdDb)
                ? WetSnowMappingOp.CLASS_WET_SNOW
                : WetSnowMappingOp.CLASS_NOT_WET_SNOW;
    }

    /** eq. 3: normalized distance from the threshold, clamped to [0,1] - not a calibrated probability. */
    public static double confidence(final double deltaDb, final double wetSnowThresholdDb,
                                     final double confidenceNormDb) {
        return clamp(Math.abs(deltaDb - wetSnowThresholdDb) / confidenceNormDb, 0.0, 1.0);
    }

    private static double clamp(final double v, final double lo, final double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
