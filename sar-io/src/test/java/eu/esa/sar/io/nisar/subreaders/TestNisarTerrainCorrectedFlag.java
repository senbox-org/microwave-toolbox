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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Which NISAR product types are flagged as DEM terrain corrected.
 */
public class TestNisarTerrainCorrectedFlag {

    @Test
    @STTM("SNAP-4380")
    public void level2ProductsAreTerrainCorrected() {
        for (String type : new String[]{"GSLC", "GCOV", "GUNW", "GOFF"}) {
            assertTrue(type, NisarSubReader.isTerrainCorrectedProductType(type));
        }
    }

    @Test
    @STTM("SNAP-4380")
    public void level1AndLevel3ProductsAreNotTerrainCorrected() {
        for (String type : new String[]{"RSLC", "RIFG", "RUNW", "ROFF", "SME2"}) {
            assertFalse(type, NisarSubReader.isTerrainCorrectedProductType(type));
        }
        assertFalse(NisarSubReader.isTerrainCorrectedProductType(null));
    }
}
