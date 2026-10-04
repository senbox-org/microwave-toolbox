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
package eu.esa.sar.fex.gpf.oceantools.bathymetry;

/**
 * Newton-Raphson solver for the linear water-wave dispersion relation,
 * eq. 1/2 of {@code docs/SAR-Bathymetry-Op-Spec.md} §2.3. Pure, GPF-free,
 * directly unit-testable.
 */
public final class DispersionInversion {

    public static final double GRAVITY = 9.81; // m/s^2

    private DispersionInversion() {
    }

    /** The outcome of a solve attempt: either a valid depth, or an explicit "could not solve" flag. */
    public static final class Result {
        public final double depth;
        public final boolean valid;

        private Result(final double depth, final boolean valid) {
            this.depth = depth;
            this.valid = valid;
        }

        static Result of(final double depth) {
            return new Result(depth, true);
        }

        static Result invalid() {
            return new Result(Double.NaN, false);
        }
    }

    /**
     * Solves {@code g*k*tanh(k*d) = omega^2} for {@code d} (eq. 1), via
     * Newton-Raphson (eq. 2) initialized from the deep-water estimate
     * {@code d0 = omega^2 / (g*k)}.
     *
     * @param k                 wavenumber, {@code 2*pi/wavelength}, must be &gt; 0
     * @param omega             angular frequency, {@code 2*pi/period}, must be &gt; 0
     * @param depthMax          validity ceiling (meters); a converged depth above this is rejected
     * @param convergenceTol    stop criterion on the residual {@code |g*k*tanh(k*d) - omega^2|}
     * @param maxIterations     iteration cap
     * @return a valid {@link Result} only if the solve converges to a depth in {@code [0, depthMax]};
     *         never returns a value outside that range or a value from a non-converged iteration -
     *         callers must check {@link Result#valid} rather than trust {@link Result#depth} unconditionally
     */
    public static Result solve(final double k, final double omega, final double depthMax,
                                final double convergenceTol, final int maxIterations) {
        if (!(k > 0) || !(omega > 0) || !(depthMax > 0) || !(convergenceTol > 0) || maxIterations < 1) {
            return Result.invalid();
        }

        final double omega2 = omega * omega;
        double d = omega2 / (GRAVITY * k); // deep-water initial guess

        for (int i = 0; i < maxIterations; i++) {
            final double residual = residual(k, d, omega2);
            if (Math.abs(residual) < convergenceTol) {
                return finalize(d, depthMax);
            }
            final double sech = 1.0 / Math.cosh(k * d);
            final double fPrime = GRAVITY * k * k * sech * sech;
            if (fPrime == 0.0 || Double.isNaN(fPrime) || Double.isInfinite(fPrime)) {
                return Result.invalid();
            }
            final double next = d - residual / fPrime;
            if (Double.isNaN(next) || Double.isInfinite(next)) {
                return Result.invalid();
            }
            d = next;
        }

        // Did not hit the tolerance within maxIterations - only accept it if the final residual
        // still happens to be within tolerance (e.g. oscillating at the boundary), otherwise this
        // is exactly the "diverges" case the spec requires rejecting rather than silently returning.
        if (Math.abs(residual(k, d, omega2)) < convergenceTol) {
            return finalize(d, depthMax);
        }
        return Result.invalid();
    }

    private static double residual(final double k, final double d, final double omega2) {
        return GRAVITY * k * Math.tanh(k * d) - omega2;
    }

    private static Result finalize(final double d, final double depthMax) {
        if (Double.isNaN(d) || d < 0.0 || d > depthMax) {
            return Result.invalid();
        }
        return Result.of(d);
    }
}
