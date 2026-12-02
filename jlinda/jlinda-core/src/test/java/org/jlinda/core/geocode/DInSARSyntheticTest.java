/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. https://www.skywatch.com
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
package org.jlinda.core.geocode;

import org.ejml.data.DMatrixRMaj;
import org.jlinda.core.Baseline;
import org.jlinda.core.Orbit;
import org.jlinda.core.SLCImage;
import org.jlinda.core.SyntheticGeometry;
import org.jlinda.core.Window;
import org.jlinda.core.utils.complex.DComplexMatrix;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

/**
 * Three-pass DInSAR: the topographic phase, scaled by the Bperp ratio of the deformation and topography pairs,
 * must cancel the topographic part of the deformation interferogram. NaN parts of the deformation data become
 * zero wherever they are in the buffer; the jblas version cleaned only the first half of the interleaved data.
 */
public class DInSARSyntheticTest {

    private static final Window TILE = new Window(1000, 1005, 2000, 2008);   // 6 lines x 9 pixels

    @Test
    public void topographicPhaseIsRemovedAndNaNsCleaned() throws Exception {
        final SLCImage master = SyntheticGeometry.image();
        final SLCImage defoSlave = SyntheticGeometry.image();
        final SLCImage topoSlave = SyntheticGeometry.image();
        final Orbit masterOrbit = SyntheticGeometry.primaryOrbit();
        final Orbit defoOrbit = SyntheticGeometry.orbit(SyntheticGeometry.offset(30.0, 60.0));
        final Orbit topoOrbit = SyntheticGeometry.orbit(SyntheticGeometry.offset(80.0, 150.0));

        final DInSAR dinsar = new DInSAR(master, masterOrbit, defoSlave, defoOrbit, topoSlave, topoOrbit);
        dinsar.computeBperpRatios();

        final Baseline defoBaseline = new Baseline();
        defoBaseline.model(master, defoSlave, masterOrbit, defoOrbit);
        final Baseline topoBaseline = new Baseline();
        topoBaseline.model(master, topoSlave, masterOrbit, topoOrbit);

        final int rows = (int) TILE.lines();
        final int cols = (int) TILE.pixels();
        final DMatrixRMaj topo = new DMatrixRMaj(rows, cols);
        final DComplexMatrix defo = new DComplexMatrix(rows, cols);
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                final double line = TILE.linelo + r;
                final double pixel = TILE.pixlo + c;
                final double ratio = defoBaseline.getBperp(line, pixel, 0) / topoBaseline.getBperp(line, pixel, 0);
                final double topoPhase = -6.0 + 0.3 * (r * cols + c);
                topo.set(r, c, topoPhase);
                final double defoPhase = ratio * topoPhase;
                defo.data[2 * (r * cols + c)] = Math.cos(defoPhase);
                defo.data[2 * (r * cols + c) + 1] = Math.sin(defoPhase);
            }
        }
        // NaNs in the second half of the buffer, which the jblas version never reached
        final int bothNaN = rows * cols - 2;
        final int imagNaN = rows * cols - 1;
        defo.data[2 * bothNaN] = Double.NaN;
        defo.data[2 * bothNaN + 1] = Double.NaN;
        final double keptReal = defo.data[2 * imagNaN];
        defo.data[2 * imagNaN + 1] = Double.NaN;

        dinsar.applyDInSAR(TILE, defo, topo);

        for (int k = 0; k < 2 * rows * cols; k++) {
            assertFalse("NaN left at " + k, Double.isNaN(defo.data[k]));
        }
        assertEquals(0.0, defo.data[2 * bothNaN], 0.0);
        assertEquals(0.0, defo.data[2 * bothNaN + 1], 0.0);
        assertEquals("a pixel with a NaN imaginary part keeps its real part", Math.abs(keptReal),
                Math.hypot(defo.data[2 * imagNaN], defo.data[2 * imagNaN + 1]), 1e-12);

        for (int i = 0; i < rows * cols; i++) {
            if (i == bothNaN || i == imagNaN) {
                continue;
            }
            final double residual = Math.atan2(defo.data[2 * i + 1], defo.data[2 * i]);
            // the Bperp ratio is modelled as linear over the scene; its fitting error leaves about 1e-3 rad here
            assertEquals("residual phase at pixel " + i, 0.0, residual, 5e-3);
        }
    }
}
