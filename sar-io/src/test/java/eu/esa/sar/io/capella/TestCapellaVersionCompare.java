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
package eu.esa.sar.io.capella;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The processor-version gate for the no-data guess compares numerically (review 3f). Data-free. */
public class TestCapellaVersionCompare {

    @Test
    @STTM("SNAP-4412")
    public void comparesNumerically() {
        assertTrue(CapellaProductDirectory.isVersionBefore("1.6.19", 1, 6, 20));
        assertTrue(CapellaProductDirectory.isVersionBefore("1.5", 1, 6, 20));
        assertTrue(CapellaProductDirectory.isVersionBefore("v1.6.2", 1, 6, 20));
        assertFalse(CapellaProductDirectory.isVersionBefore("1.6.20", 1, 6, 20));
        assertFalse("string compare put 1.10 before 1.6", CapellaProductDirectory.isVersionBefore("1.10.0", 1, 6, 20));
        assertFalse(CapellaProductDirectory.isVersionBefore("2.0.0rc1", 1, 6, 20));
    }

    @Test
    @STTM("SNAP-4412")
    public void missingOrUnparsableVersionIsNotBefore() {
        assertFalse(CapellaProductDirectory.isVersionBefore(null, 1, 6, 20));
        assertFalse(CapellaProductDirectory.isVersionBefore("", 1, 6, 20));
        assertFalse(CapellaProductDirectory.isVersionBefore("-", 1, 6, 20));
    }
}
