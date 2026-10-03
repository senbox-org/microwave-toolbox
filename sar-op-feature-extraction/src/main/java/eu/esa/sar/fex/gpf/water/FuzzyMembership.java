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

/**
 * Logistic (sigmoid) fuzzy membership functions and fuzzy-AND combination,
 * eq. 1/2 of {@code docs/Water-Extent-Mapping-Op-Spec.md}.
 */
public final class FuzzyMembership {

    private static final double MIN_MEMBERSHIP = 1e-12; // avoids log(0) in weightedGeometricMean

    private FuzzyMembership() {
    }

    /**
     * mu(x; a, b) = 1 / (1 + exp((x - a) / b))
     * <p>
     * Monotonically decreasing in {@code x} for {@code b > 0}, with
     * {@code mu(a) = 0.5} and range (0, 1). {@code a} is the 50%-membership
     * threshold; {@code b} controls ramp steepness.
     */
    public static double sigmoid(final double x, final double a, final double b) {
        return 1.0 / (1.0 + Math.exp((x - a) / b));
    }

    /**
     * Weighted geometric mean (fuzzy AND) of membership scores:
     * {@code prod_i mu_i ^ (w_i / sum(w))}.
     * <p>
     * {@code weights} are renormalized to sum to 1 internally, so callers
     * simply omit inactive terms (e.g. no HAND band supplied) from both
     * arrays rather than pre-normalizing themselves.
     *
     * @param memberships membership scores in [0, 1], one per active criterion; a NaN entry
     *                    is rejected rather than silently poisoning the result — callers are
     *                    expected to filter out invalid/no-data pixels before calling this,
     *                    not rely on it to absorb them
     * @param weights     non-negative weights, same length as {@code memberships},
     *                    summing to a positive value
     */
    public static double weightedGeometricMean(final double[] memberships, final double[] weights) {
        if (memberships.length != weights.length) {
            throw new IllegalArgumentException("memberships and weights must be the same length");
        }
        double weightSum = 0.0;
        for (final double w : weights) {
            weightSum += w;
        }
        if (weightSum <= 0.0) {
            throw new IllegalArgumentException("weights must sum to a positive value");
        }

        double logSum = 0.0;
        for (int i = 0; i < memberships.length; i++) {
            if (Double.isNaN(memberships[i])) {
                throw new IllegalArgumentException("membership[" + i + "] is NaN - caller must exclude "
                        + "invalid/no-data pixels before computing a fuzzy score, not pass NaN through");
            }
            final double mu = Math.max(memberships[i], MIN_MEMBERSHIP);
            logSum += (weights[i] / weightSum) * Math.log(mu);
        }
        return Math.exp(logSum);
    }
}
