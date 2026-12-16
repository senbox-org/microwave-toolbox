/*
 * Copyright (C) 2016 by Array Systems Computing Inc. http://www.array.ca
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

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.OrbitStateVector;
import org.esa.snap.engine_utilities.datamodel.PosVector;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class TestOrbitStateVectors {

    private OrbitStateVector[] vectors;

    private static OrbitStateVector createVector(double timeMjd, double xp, double yp, double zp,
                                                  double xv, double yv, double zv) {
        // ProductData.UTC(days) sets the MJD directly
        return new OrbitStateVector(new ProductData.UTC(timeMjd), xp, yp, zp, xv, yv, zv);
    }

    @Before
    public void setUp() {
        // Create a set of orbit state vectors with linear position and velocity
        // Time in MJD: 0.0, 0.001, 0.002, 0.003, 0.004
        vectors = new OrbitStateVector[5];
        for (int i = 0; i < 5; i++) {
            vectors[i] = createVector(
                    i * 0.001,
                    1000.0 * i, 2000.0 * i, 3000.0 * i,
                    1000.0, 2000.0, 3000.0
            );
        }
    }

    @Test
    public void testConstructorWithOrbitVectors() {
        OrbitStateVectors orbit = new OrbitStateVectors(vectors);
        assertNotNull(orbit.orbitStateVectors);
        assertEquals(5, orbit.orbitStateVectors.length);
    }

    @Test
    public void testConstructorWithImageHeight() {
        double firstLineUTC = 0.0;
        double lineTimeInterval = 0.0001;
        int imageHeight = 10;

        OrbitStateVectors orbit = new OrbitStateVectors(vectors, firstLineUTC, lineTimeInterval, imageHeight);
        assertNotNull(orbit.sensorPosition);
        assertNotNull(orbit.sensorVelocity);
        assertEquals(imageHeight, orbit.sensorPosition.length);
        assertEquals(imageHeight, orbit.sensorVelocity.length);
    }

    @Test
    public void testGetPositionVelocityInterpolation() {
        OrbitStateVectors orbit = new OrbitStateVectors(vectors);

        // Interpolate at middle time
        double midTime = 0.002;
        OrbitStateVectors.PositionVelocity pv = orbit.getPositionVelocity(midTime);

        assertNotNull(pv);
        assertNotNull(pv.position);
        assertNotNull(pv.velocity);

        // For linearly spaced data, interpolation at midpoint should give mid-values
        assertEquals(2000.0, pv.position.x, 1.0);
        assertEquals(4000.0, pv.position.y, 1.0);
        assertEquals(6000.0, pv.position.z, 1.0);
    }

    @Test
    public void testGetPositionVelocityAtKnownPoint() {
        OrbitStateVectors orbit = new OrbitStateVectors(vectors);

        // Interpolate at an exact vector time
        double time = vectors[2].time_mjd;
        OrbitStateVectors.PositionVelocity pv = orbit.getPositionVelocity(time);

        // Should match the exact vector values
        assertEquals(vectors[2].x_pos, pv.position.x, 0.1);
        assertEquals(vectors[2].y_pos, pv.position.y, 0.1);
        assertEquals(vectors[2].z_pos, pv.position.z, 0.1);
    }

    @Test
    public void testGetPositionVelocityCaching() {
        OrbitStateVectors orbit = new OrbitStateVectors(vectors);

        double time = 0.0015;
        OrbitStateVectors.PositionVelocity pv1 = orbit.getPositionVelocity(time);
        OrbitStateVectors.PositionVelocity pv2 = orbit.getPositionVelocity(time);

        // Should return the same cached object
        assertSame(pv1, pv2);
    }

    @Test
    public void testGetPositionVelocityConstantVelocity() {
        OrbitStateVectors orbit = new OrbitStateVectors(vectors);

        double time = 0.0015;
        OrbitStateVectors.PositionVelocity pv = orbit.getPositionVelocity(time);

        // Velocity is constant across all vectors
        assertEquals(1000.0, pv.velocity.x, 1.0);
        assertEquals(2000.0, pv.velocity.y, 1.0);
        assertEquals(3000.0, pv.velocity.z, 1.0);
    }

    @Test
    public void testGetPosition() {
        OrbitStateVectors orbit = new OrbitStateVectors(vectors);

        PosVector pos = new PosVector();
        orbit.getPosition(0.002, pos);

        assertEquals(2000.0, pos.x, 1.0);
        assertEquals(4000.0, pos.y, 1.0);
        assertEquals(6000.0, pos.z, 1.0);
    }

    @Test
    public void testRemoveRedundantVectors() {
        // Create vectors with duplicate timestamps
        // Times: 0.0, 0.001, 0.002, 0.002 (dupe), 0.004, 0.005
        OrbitStateVector[] dupes = new OrbitStateVector[6];
        double[] times = {0.0, 0.001, 0.002, 0.002, 0.004, 0.005};
        for (int i = 0; i < 6; i++) {
            dupes[i] = createVector(times[i], i * 100.0, i * 200.0, i * 300.0, 100.0, 200.0, 300.0);
        }

        // Use the 4-arg constructor which correctly handles de-duped arrays
        OrbitStateVectors orbit = new OrbitStateVectors(dupes, 0.0, 0.001, 3);
        // Duplicate should be removed: 6 input vectors → 5 unique times
        assertTrue(orbit.orbitStateVectors.length < dupes.length);
        assertEquals(5, orbit.orbitStateVectors.length);
    }

    @Test
    public void testSensorPositionArrayPopulated() {
        double firstLineUTC = 0.0;
        double lineTimeInterval = 0.0005;
        int imageHeight = 5;

        OrbitStateVectors orbit = new OrbitStateVectors(vectors, firstLineUTC, lineTimeInterval, imageHeight);

        for (int i = 0; i < imageHeight; i++) {
            assertNotNull(orbit.sensorPosition[i]);
            assertNotNull(orbit.sensorVelocity[i]);
        }

        // First line position should correspond to firstLineUTC interpolation
        PosVector firstPos = orbit.sensorPosition[0];
        assertNotNull(firstPos);
    }

    @Test
    public void testPositionVelocityDefaultValues() {
        OrbitStateVectors.PositionVelocity pv = new OrbitStateVectors.PositionVelocity();
        assertNotNull(pv.position);
        assertNotNull(pv.velocity);
        assertEquals(0.0, pv.position.x, 0.0);
        assertEquals(0.0, pv.velocity.x, 0.0);
    }

    /** S1-like orbit: 17 vectors 10 s apart on a circular-ish path, so the 8-point Lagrange window moves. */
    private static OrbitStateVector[] realisticVectors() {
        final OrbitStateVector[] v = new OrbitStateVector[17];
        final double t0 = 9247.5, dtDays = 10.0 / 86400.0, r = 7.07e6, w = 2 * Math.PI / 5900.0;
        for (int i = 0; i < v.length; i++) {
            final double s = i * 10.0;
            v[i] = createVector(t0 + i * dtDays,
                    r * Math.cos(w * s), r * Math.sin(w * s), 1.2e6 + 30.0 * s,
                    -r * w * Math.sin(w * s), r * w * Math.cos(w * s), 30.0);
        }
        return v;
    }

    private static void assertSamePv(OrbitStateVectors.PositionVelocity e, OrbitStateVectors.PositionVelocity a) {
        assertEquals(e.position.x, a.position.x, 0.0);
        assertEquals(e.position.y, a.position.y, 0.0);
        assertEquals(e.position.z, a.position.z, 0.0);
        assertEquals(e.velocity.x, a.velocity.x, 0.0);
        assertEquals(e.velocity.y, a.velocity.y, 0.0);
        assertEquals(e.velocity.z, a.velocity.z, 0.0);
    }

    @Test
    @STTM("SNAP-4396")
    public void testCacheIsBounded() {
        final OrbitStateVector[] v = realisticVectors();
        // the line-time constructor alone used to add one entry per range line (16,717 for an IW GRD)
        final OrbitStateVectors orbit = new OrbitStateVectors(v, v[2].time_mjd, 0.002 / 86400.0, 50_000);
        assertTrue(orbit.cachedEntryCount() <= OrbitStateVectors.CACHE_SIZE);
        final Random rnd = new Random(1);
        final double span = v[v.length - 1].time_mjd - v[0].time_mjd;
        for (int i = 0; i < 200_000; i++) {
            orbit.getPositionVelocity(v[0].time_mjd + rnd.nextDouble() * span);
        }
        assertTrue(orbit.cachedEntryCount() <= OrbitStateVectors.CACHE_SIZE);
    }

    @Test
    @STTM("SNAP-4396")
    public void testCachedValuesBitIdenticalToFreshComputation() {
        final OrbitStateVector[] v = realisticVectors();
        final OrbitStateVectors orbit = new OrbitStateVectors(v);
        final Random rnd = new Random(7);
        final double span = v[v.length - 1].time_mjd - v[0].time_mjd;
        final double[] times = new double[20_000];
        for (int i = 0; i < times.length; i++) {
            // repeats and near-duplicates exercise hits, misses and slot evictions
            times[i] = i > 0 && rnd.nextInt(4) == 0 ? times[rnd.nextInt(i)] : v[0].time_mjd + rnd.nextDouble() * span;
        }
        for (double t : times) {
            assertSamePv(new OrbitStateVectors(v).getPositionVelocity(t), orbit.getPositionVelocity(t));
        }
    }

    @Test
    @STTM("SNAP-4396")
    public void testSensorArraysMatchPositionVelocity() {
        final OrbitStateVector[] v = realisticVectors();
        final double first = v[3].time_mjd, lti = 0.0021 / 86400.0;
        final OrbitStateVectors orbit = new OrbitStateVectors(v, first, lti, 9000);
        final OrbitStateVectors fresh = new OrbitStateVectors(v);
        for (int i = 0; i < 9000; i += 37) {
            final OrbitStateVectors.PositionVelocity pv = fresh.getPositionVelocity(first + i * lti);
            assertEquals(pv.position.x, orbit.sensorPosition[i].x, 0.0);
            assertEquals(pv.velocity.z, orbit.sensorVelocity[i].z, 0.0);
        }
    }

    @Test
    @STTM("SNAP-4396")
    public void testNegativeZeroIsADistinctKey() {
        // same key equality as the former Double-keyed map: -0.0 and 0.0 are different entries
        final OrbitStateVectors orbit = new OrbitStateVectors(vectors);
        final OrbitStateVectors.PositionVelocity a = orbit.getPositionVelocity(0.0);
        assertSame(a, orbit.getPositionVelocity(0.0));
        assertNotSame(a, orbit.getPositionVelocity(-0.0));
    }

    @Test
    @STTM("SNAP-4396")
    public void testConcurrentAccessReturnsCorrectValues() throws Exception {
        final OrbitStateVector[] v = realisticVectors();
        final OrbitStateVectors orbit = new OrbitStateVectors(v);
        final double span = v[v.length - 1].time_mjd - v[0].time_mjd;
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            final List<Future<?>> futures = new ArrayList<>();
            for (int th = 0; th < 8; th++) {
                final int seed = th % 3;   // overlapping key streams across threads
                futures.add(pool.submit(() -> {
                    final Random rnd = new Random(seed);
                    final OrbitStateVectors ref = new OrbitStateVectors(v);
                    for (int i = 0; i < 50_000; i++) {
                        final double t = v[0].time_mjd + (rnd.nextInt(6000) / 6000.0) * span;
                        assertSamePv(ref.getPositionVelocity(t), orbit.getPositionVelocity(t));
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** Opt-in timing: -Dmtbx.test.orbitBench=true. Bisection-like access pattern of getZeroDopplerTime. */
    @Test
    @STTM("SNAP-4396")
    public void benchGetPositionVelocity() {
        assumeTrue(Boolean.getBoolean("mtbx.test.orbitBench"));
        final OrbitStateVector[] v = realisticVectors();
        final OrbitStateVectors orbit = new OrbitStateVectors(v);
        final double lo0 = v[4].time_mjd, hi0 = v[5].time_mjd;
        final Random rnd = new Random(3);
        double sink = 0;
        for (int round = 0; round < 3; round++) {
            final long t0 = System.nanoTime();
            int calls = 0;
            for (int px = 0; px < 400_000; px++) {
                final double target = lo0 + rnd.nextDouble() * (hi0 - lo0);
                double lo = lo0, hi = hi0;
                for (int it = 0; it < 20; it++) {
                    final double mid = (lo + hi) / 2;
                    sink += orbit.getPositionVelocity(mid).position.x;
                    calls++;
                    if (mid < target) lo = mid; else hi = mid;
                }
            }
            System.out.printf("getPositionVelocity: %.1f ns/call (%d calls)%n", (System.nanoTime() - t0) / (double) calls, calls);
        }
        assertTrue(sink != 0);
    }
}
