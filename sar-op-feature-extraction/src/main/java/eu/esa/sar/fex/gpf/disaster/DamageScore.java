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

/**
 * Pure per-pixel math for the Damage Proxy Map, eq. 2-6 of
 * {@code docs/Damage-Proxy-Map-Op-Spec.md} §2. Kept separate from
 * {@link DamageProxyMapOp} so the core scoring logic is unit-testable
 * without any GPF/Tile scaffolding.
 */
public final class DamageScore {

    private DamageScore() {
    }

    /** eq. 3: normalized coherence loss, clamped to [0, 1]. */
    public static double coherenceLossNorm(final double gammaPreMean, final double gammaCo,
                                            final double epsilonCoh) {
        final double dC = gammaPreMean - gammaCo;
        return clamp(dC / Math.max(gammaPreMean, epsilonCoh), 0.0, 1.0);
    }

    /** eq. 5: amplitude-change score, clamped to [0, 1]. */
    public static double amplitudeChangeScore(final double dbAmp, final double ampNormDb) {
        return clamp(Math.abs(dbAmp) / ampNormDb, 0.0, 1.0);
    }

    /** eq. 6: combined score. */
    public static double combinedScore(final double coherenceLossNorm, final double amplitudeChangeScore,
                                        final double wCoh) {
        return wCoh * coherenceLossNorm + (1.0 - wCoh) * amplitudeChangeScore;
    }

    /** §2.4: confidence gate, independent of the score itself. */
    public static boolean isConfident(final double gammaPreMean, final double minPreCoherence,
                                       final boolean isLayoverShadow, final boolean isOutsideUrbanMask) {
        if (gammaPreMean < minPreCoherence) {
            return false;
        }
        if (isLayoverShadow) {
            return false;
        }
        return !isOutsideUrbanMask;
    }

    /** §2.5: 3-class classification, independent of confidence (confidence only gates the binary mask). */
    public static byte classify(final double dpm, final double lowThreshold, final double damageThreshold) {
        if (dpm >= damageThreshold) {
            return DamageProxyMapOp.CLASS_LIKELY_DAMAGE;
        } else if (dpm >= lowThreshold) {
            return DamageProxyMapOp.CLASS_POSSIBLE_DAMAGE;
        }
        return DamageProxyMapOp.CLASS_NO_DAMAGE;
    }

    private static double clamp(final double v, final double lo, final double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
