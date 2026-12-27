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
package eu.esa.sar.io.pyrate.pyrateheader;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** GAMMA-style times in PyRate headers: seconds of day with microseconds (review B15, B16). */
public class TestPyRateHeaderTimes {

    @Test
    @STTM("SNAP-4412")
    public void clockTimeBecomesSecondsOfDay() {
        assertEquals("31510.858421   s", PyRateHeaderWriter.utcDateToGAMMATime("09-MAR-2003 08:45:10.858421"));
        assertEquals("0.000001   s", PyRateHeaderWriter.utcDateToGAMMATime("09-MAR-2003 00:00:00.000001"));
    }

    @Test
    @STTM("SNAP-4412")
    public void centerTimeIsTheMidpointWithMicroseconds() {
        final MetadataElement root = new MetadataElement("Abstracted_Metadata");
        root.setAttributeString("first_line_time", "09-MAR-2003 08:45:10.858421");
        root.setAttributeString("last_line_time", "09-MAR-2003 08:45:18.120239");
        // (31510.858421 + 31518.120239) / 2
        assertEquals("31514.489330   s", PyRateHeaderWriter.centerTimeOfDay(root));
    }
}
