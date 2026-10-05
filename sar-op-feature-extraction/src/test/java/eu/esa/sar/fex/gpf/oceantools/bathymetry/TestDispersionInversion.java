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

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link DispersionInversion}, test-plan items 1-2 of
 * {@code docs/SAR-Bathymetry-Op-Spec.md} §7.
 */
public class TestDispersionInversion {

    private static final double G = DispersionInversion.GRAVITY;

    /** Test-plan item 1: noiseless round-trip, synthesize (k, omega) from a known depth and recover it. */
    @Test
    public void testRecoversKnownDepthNoiseless() {
        final double trueDepth = 20.0;
        final double k = 2.0 * Math.PI / 150.0; // 150 m wavelength
        final double omega = Math.sqrt(G * k * Math.tanh(k * trueDepth));

        final DispersionInversion.Result result = DispersionInversion.solve(k, omega, 60.0, 1e-6, 20);

        assertTrue("solve must converge for a well-conditioned synthetic case", result.valid);
        assertEquals(trueDepth, result.depth, 1e-3);
    }

    @Test
    public void testRecoversKnownDepthAcrossRange() {
        final double k = 2.0 * Math.PI / 100.0;
        for (double trueDepth = 2.0; trueDepth <= 55.0; trueDepth += 5.0) {
            final double omega = Math.sqrt(G * k * Math.tanh(k * trueDepth));
            final DispersionInversion.Result result = DispersionInversion.solve(k, omega, 60.0, 1e-6, 30);
            assertTrue("must converge at depth=" + trueDepth, result.valid);
            assertEquals("depth=" + trueDepth, trueDepth, result.depth, 1e-2);
        }
    }

    /** Test-plan item 2: very shallow depth either converges correctly or is cleanly rejected. */
    @Test
    public void testVeryShallowDepthNeverSilentlyWrong() {
        final double trueDepth = 0.5;
        final double k = 2.0 * Math.PI / 80.0;
        final double omega = Math.sqrt(G * k * Math.tanh(k * trueDepth));

        final DispersionInversion.Result result = DispersionInversion.solve(k, omega, 60.0, 1e-6, 30);
        if (result.valid) {
            assertEquals(trueDepth, result.depth, 1e-2);
        }
        // else: cleanly rejected, which is an acceptable outcome per the spec - the forbidden
        // outcome is "valid=true with a wrong depth", which the assertEquals above would catch.
    }

    /**
     * Test-plan item 2: near the deep-water limit, tanh(k*d) is nearly saturated at 1 and the
     * problem is poorly conditioned (f'(d) -> 0). Must never silently return a wrong value.
     */
    @Test
    public void testNearDeepWaterLimitNeverSilentlyWrong() {
        final double trueDepth = 58.0; // close to the depthMax=60 ceiling used below
        final double k = 2.0 * Math.PI / 60.0; // short wavelength -> k*d is large -> tanh saturates
        final double omega = Math.sqrt(G * k * Math.tanh(k * trueDepth));

        final DispersionInversion.Result result = DispersionInversion.solve(k, omega, 60.0, 1e-6, 30);
        if (result.valid) {
            assertEquals(trueDepth, result.depth, 0.5);
        }
    }

    @Test
    public void testRejectsDepthAboveDepthMax() {
        final double trueDepth = 80.0;
        final double k = 2.0 * Math.PI / 120.0;
        final double omega = Math.sqrt(G * k * Math.tanh(k * trueDepth));

        final DispersionInversion.Result result = DispersionInversion.solve(k, omega, 60.0, 1e-6, 30);
        assertFalse("a converged depth above depthMax must be rejected, not silently returned", result.valid);
    }

    /**
     * No real root exists when {@code omega^2 >= g*k} (the dispersion relation's deep-water limit,
     * {@code g*k*tanh(k*d) -> g*k} as {@code d -> infinity}, is a strict upper bound on the
     * left-hand side) - confirms the Newton-Raphson loop's own divergence handling (not just
     * upfront parameter validation) is actually reachable and returns {@code Result.invalid()}
     * rather than looping indefinitely or returning a wrong value.
     */
    @Test
    public void testRejectsWhenNoRealRootExists() {
        final double k = 2.0 * Math.PI / 100.0;
        final double omegaAtInfiniteDepth = Math.sqrt(G * k); // supremum of g*k*tanh(k*d) over d >= 0
        final double omega = omegaAtInfiniteDepth * 1.1; // 10% above the supremum - no d solves this

        final DispersionInversion.Result result = DispersionInversion.solve(k, omega, 60.0, 1e-6, 30);
        assertFalse("no depth satisfies the dispersion relation here; must reject, not hang or return a value",
                result.valid);
    }

    @Test
    public void testRejectsInvalidInputs() {
        assertFalse(DispersionInversion.solve(0.0, 1.0, 60.0, 1e-6, 20).valid);
        assertFalse(DispersionInversion.solve(1.0, 0.0, 60.0, 1e-6, 20).valid);
        assertFalse(DispersionInversion.solve(1.0, 1.0, 0.0, 1e-6, 20).valid);
        assertFalse(DispersionInversion.solve(1.0, 1.0, 60.0, 0.0, 20).valid);
        assertFalse(DispersionInversion.solve(1.0, 1.0, 60.0, 1e-6, 0).valid);
        assertFalse(DispersionInversion.solve(Double.NaN, 1.0, 60.0, 1e-6, 20).valid);
    }
}
