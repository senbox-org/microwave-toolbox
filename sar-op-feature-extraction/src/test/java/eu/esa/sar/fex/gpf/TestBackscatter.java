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
package eu.esa.sar.fex.gpf;

import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TestBackscatter {

    private static final double INTENSITY = 0.02;

    // the same pixel in every unit; AMPLITUDE_DB as LinearTodB writes it, 10*log10(amplitude)
    private static final double AMPLITUDE = Math.sqrt(INTENSITY);
    private static final double INTENSITY_DB = 10.0 * Math.log10(INTENSITY);
    private static final double AMPLITUDE_DB = 10.0 * Math.log10(AMPLITUDE);

    @Test
    public void testAllUnitsGiveTheSameIntensity() {
        assertEquals(INTENSITY, Backscatter.toLinearIntensity(INTENSITY, Unit.UnitType.INTENSITY), 1e-12);
        assertEquals(INTENSITY, Backscatter.toLinearIntensity(AMPLITUDE, Unit.UnitType.AMPLITUDE), 1e-12);
        assertEquals(INTENSITY, Backscatter.toLinearIntensity(INTENSITY_DB, Unit.UnitType.INTENSITY_DB), 1e-12);
        assertEquals(INTENSITY, Backscatter.toLinearIntensity(AMPLITUDE_DB, Unit.UnitType.AMPLITUDE_DB), 1e-12);
    }

    @Test
    public void testAllUnitsGiveTheSameDecibels() {
        assertEquals(INTENSITY_DB, Backscatter.toIntensityDb(INTENSITY, Unit.UnitType.INTENSITY, 1e-10), 1e-9);
        assertEquals(INTENSITY_DB, Backscatter.toIntensityDb(AMPLITUDE, Unit.UnitType.AMPLITUDE, 1e-10), 1e-9);
        assertEquals(INTENSITY_DB, Backscatter.toIntensityDb(INTENSITY_DB, Unit.UnitType.INTENSITY_DB, 1e-10), 1e-9);
        assertEquals(INTENSITY_DB, Backscatter.toIntensityDb(AMPLITUDE_DB, Unit.UnitType.AMPLITUDE_DB, 1e-10), 1e-9);
    }

    @Test
    public void testNaNIsNotHiddenByTheFloor() {
        for (Unit.UnitType unit : new Unit.UnitType[]{Unit.UnitType.INTENSITY, Unit.UnitType.AMPLITUDE,
                Unit.UnitType.INTENSITY_DB, Unit.UnitType.AMPLITUDE_DB}) {
            assertTrue(Double.isNaN(Backscatter.toLinearIntensity(Double.NaN, unit)));
            assertTrue(Double.isNaN(Backscatter.toIntensityDb(Double.NaN, unit, 1e-10)));
        }
    }
}
