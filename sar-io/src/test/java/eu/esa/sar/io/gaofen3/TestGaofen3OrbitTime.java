/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.io.gaofen3;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.ProductData;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** Gaofen-3 orbit times are seconds since the first line, continuous across midnight (review 2h). */
public class TestGaofen3OrbitTime {

    @Test
    @STTM("SNAP-4412")
    public void secondsSinceIsContinuousAcrossMidnight() throws Exception {
        final ProductData.UTC before = ProductData.UTC.parse("31-DEC-2020 23:59:59.500000");
        final ProductData.UTC after = ProductData.UTC.parse("01-JAN-2021 00:00:00.750000");
        assertEquals(1.25, Gaofen3ProductDirectory.secondsSince(before, after), 1e-9);
        assertEquals(-1.25, Gaofen3ProductDirectory.secondsSince(after, before), 1e-9);
    }

    @Test
    @STTM("SNAP-4412")
    public void secondsSinceKeepsMicroseconds() throws Exception {
        final ProductData.UTC ref = ProductData.UTC.parse("15-JUN-2021 10:00:00.000001");
        final ProductData.UTC t = ProductData.UTC.parse("15-JUN-2021 10:00:12.345678");
        assertEquals(12.345677, Gaofen3ProductDirectory.secondsSince(ref, t), 1e-9);
    }
}
