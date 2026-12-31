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

/**
 * Pure per-pixel math for Burned Area Mapping, eq. 1-4 of
 * {@code docs/Burned-Area-Mapping-Op-Spec.md} §2.1-2.3. Kept separate from
 * {@link BurnedAreaMappingOp} so the core index math is unit-testable
 * without any GPF/Tile scaffolding.
 */
public final class BurnIndices {

    private BurnIndices() {
    }

    /**
     * eq. 1: mean linear intensity over the valid entries of {@code linearIntensities} (same
     * length as {@code valid}), or NaN if none are valid. Averaged in linear units, not dB -
     * the same rationale as {@code WetSnowDetector#referenceCompositeLinearIntensity}.
     */
    public static double compositeLinearIntensity(final double[] linearIntensities, final boolean[] valid) {
        double sum = 0.0;
        int count = 0;
        for (int i = 0; i < linearIntensities.length; i++) {
            if (valid[i]) {
                sum += linearIntensities[i];
                count++;
            }
        }
        return (count > 0) ? (sum / count) : Double.NaN;
    }

    /** eq. 2: Radar Burn Difference, linear domain. Positive = backscatter dropped after the fire. */
    public static double rbd(final double preCrossPolLinear, final double postCrossPolLinear) {
        return preCrossPolLinear - postCrossPolLinear;
    }

    /** eq. 3: logarithmic Radar Burn Ratio, dB domain. Same sign convention as {@link #rbd}. */
    public static double logRbr(final double preCrossPolDb, final double postCrossPolDb) {
        return preCrossPolDb - postCrossPolDb;
    }

    /**
     * eq. 4: dual-pol Radar Vegetation Index (Trivedi/Charbonneau), {@code RVI = 4*VH/(VV+VH)}
     * in linear units. Returns NaN (not an exception) when co+cross power is exactly zero -
     * a degenerate input the caller treats as "unavailable" the same way a missing co-pol band
     * does, not a reason to fail the whole pixel.
     */
    public static double rvi(final double coPolLinear, final double crossPolLinear) {
        final double denom = coPolLinear + crossPolLinear;
        return (denom > 0.0) ? (4.0 * crossPolLinear / denom) : Double.NaN;
    }

    /** eq. 4: deltaRVI = RVI_pre - RVI_post. Positive = vegetation structure/volume-scattering loss. */
    public static double deltaRvi(final double rviPre, final double rviPost) {
        return rviPre - rviPost;
    }
}
