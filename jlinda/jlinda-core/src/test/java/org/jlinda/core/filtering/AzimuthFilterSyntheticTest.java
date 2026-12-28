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
package org.jlinda.core.filtering;

import org.jlinda.core.SLCImage;
import org.jlinda.core.Window;
import org.jlinda.core.utils.complex.DComplexMatrix;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * Azimuth filtering on a non-square tile (rows = azimuth). With equal zero Dopplers the filter is a band-pass
 * over the azimuth bandwidth (1378 Hz of a 1680 Hz PRF): an azimuth tone inside the band must pass unchanged
 * and one outside it must be removed, whatever its range frequency. The range tone is chosen so that it would
 * be cut if the filter ran along range instead.
 */
public class AzimuthFilterSyntheticTest {

    private static final int ROWS = 64;     // azimuth; one bin is PRF / 64 = 26.2 Hz, the band edge is bin 26
    private static final int COLS = 96;     // range
    private static final int IN_BAND = 5;
    private static final int OUT_OF_BAND = 30;
    private static final int RANGE_TONE = 40; // 40/96 of the range band: would be cut along range

    private static DComplexMatrix tones(double inBandAmp, double outOfBandAmp) {
        final DComplexMatrix m = new DComplexMatrix(ROWS, COLS);
        for (int r = 0; r < ROWS; r++) {
            for (int c = 0; c < COLS; c++) {
                final double rg = 2 * Math.PI * RANGE_TONE * c / COLS;
                final double a1 = 2 * Math.PI * IN_BAND * r / ROWS + rg;
                final double a2 = 2 * Math.PI * OUT_OF_BAND * r / ROWS + rg;
                m.data[2 * (r * COLS + c)] = inBandAmp * Math.cos(a1) + outOfBandAmp * Math.cos(a2);
                m.data[2 * (r * COLS + c) + 1] = inBandAmp * Math.sin(a1) + outOfBandAmp * Math.sin(a2);
            }
        }
        return m;
    }

    private static DComplexMatrix filter(double hammingAlpha, boolean variable) throws Exception {
        final DComplexMatrix data = tones(1.0, 1.0);
        final AzimuthFilter filter = new AzimuthFilter(new SLCImage(), new SLCImage(), data,
                new Window(0, ROWS - 1, 0, COLS - 1));
        filter.setHammingAlpha(hammingAlpha);
        filter.setVariableFilter(variable);
        filter.defineFilter();
        filter.applyFilter();
        return data;
    }

    private static void assertOnlyInBandToneLeft(DComplexMatrix out) {
        final DComplexMatrix expected = tones(1.0, 0.0);
        for (int k = 0; k < expected.data.length; k++) {
            assertEquals("element " + k + " (row " + (k / 2 / COLS) + ", column " + (k / 2 % COLS) + ")",
                    expected.data[k], out.data[k], 1e-9);
        }
    }

    @Test
    public void constantDopplerFilterKeepsOnlyTheAzimuthBand() throws Exception {
        assertOnlyInBandToneLeft(filter(0.75, false));
    }

    @Test
    public void variableDopplerFilterFiltersEveryColumn() throws Exception {
        // alpha 1 selects the rectangular per-column filter; every column must be band-limited, not only the first
        assertOnlyInBandToneLeft(filter(1.0, true));
    }
}
