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
import org.jlinda.core.Orbit;
import org.jlinda.core.Point;
import org.jlinda.core.SLCImage;
import org.jlinda.core.SyntheticGeometry;
import org.jlinda.core.Window;
import org.junit.Test;

import static org.jlinda.core.Constants.PI;
import static org.jlinda.core.Constants.SOL;
import static org.junit.Assert.assertEquals;

/**
 * Schwabisch slant-to-height: unwrapped phase computed from known heights must convert back to those heights.
 * The 2-D coefficient fit solves one normal matrix for all 1-D coefficients at once, so a mix-up of solution
 * columns would turn the phase-to-height polynomial into nonsense. The tile is not square, to catch a swap of
 * the line and pixel axes.
 */
public class Slant2HeightSyntheticTest {

    private static final Window TILE = new Window(2000, 2005, 3000, 3008);   // 6 lines x 9 pixels

    private static double phase(double line, double pixel, double height, SLCImage master, SLCImage slave,
                                Orbit masterOrbit, Orbit slaveOrbit) throws Exception {
        final Point p = masterOrbit.lph2xyz(line, pixel, height, master);
        final Point slaveTime = slaveOrbit.xyz2t(p, slave);
        return master.pix2tr(pixel) * (-4. * PI * SOL / master.getRadarWavelength())
                - slaveTime.x * (-4. * PI * SOL / slave.getRadarWavelength());
    }

    private static double trueHeight(int row, int col) {
        return 250.0 + 400.0 * row + 150.0 * col;
    }

    @Test
    public void heightsAreRecoveredFromPhase() throws Exception {
        final SLCImage master = SyntheticGeometry.image();
        final SLCImage slave = SyntheticGeometry.image();
        final Orbit masterOrbit = SyntheticGeometry.primaryOrbit();
        final Orbit slaveOrbit = SyntheticGeometry.orbit(SyntheticGeometry.offset(80.0, 150.0));

        // PhaseToElevation Schwabisch defaults (formerly Slant2HeightOp)
        final Slant2Height s2h = new Slant2Height(200, 3, 2, 5, master, masterOrbit, slave, slaveOrbit);
        s2h.setDataWindow(SyntheticGeometry.DATA_WINDOW);
        s2h.schwabisch();

        final int rows = (int) TILE.lines();
        final int cols = (int) TILE.pixels();
        final DMatrixRMaj tile = new DMatrixRMaj(rows, cols);
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                final double line = TILE.linelo + r;
                final double pixel = TILE.pixlo + c;
                tile.set(r, c, phase(line, pixel, trueHeight(r, c), master, slave, masterOrbit, slaveOrbit)
                        - phase(line, pixel, 0.0, master, slave, masterOrbit, slaveOrbit));
            }
        }

        s2h.applySchwabisch(TILE, tile);

        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                assertEquals("height at row " + r + ", column " + c, trueHeight(r, c), tile.get(r, c), 0.1);   // actual error < 0.05 m
            }
        }
    }
}
