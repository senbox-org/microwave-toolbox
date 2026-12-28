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
package eu.esa.sar.io.nisar.subreaders;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** SME2 layers repeat under each algorithm and frequency: only those are qualified. */
public class TestNisarSME2BandNames {

    @Test
    @STTM("SNAP-4412")
    public void repeatedLayersAreQualified() {
        final String grids = "science/LSAR/SME2/grids";
        assertEquals("soilMoisture", NisarSMEProductReader.bandName(grids, "soilMoisture"));
        assertEquals("landCover", NisarSMEProductReader.bandName(grids + "/ancillaryData", "landCover"));
        assertEquals("DSG_soilMoisture",
                NisarSMEProductReader.bandName(grids + "/algorithmCandidates/DSG", "soilMoisture"));
        assertEquals("frequencyB_sigma0VV", NisarSMEProductReader.bandName(grids + "/radarData/frequencyB", "sigma0VV"));
    }
}
