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
package eu.esa.sar.sar.gpf.geometric;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.S1BistaticCorrection;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The Sentinel-1 bistatic azimuth residual must be applied exactly once.
 * <p>
 * {@code Sentinel1Level1Directory} sets {@code bistatic_correction_applied = 1} for every Sentinel-1
 * product, so GSLC's residual ({@link S1BistaticCorrection}, rank*PRI - (tau + tau_mid)/2) is always live
 * unless ETAD already resampled an azimuth correction into the pixels: ETAD's {@code bistaticCorrectionAz}
 * layer is the same quantity (it matches the model to &lt; 1 ns, see {@code TestS1BistaticCorrection}).
 * <p>
 * Updated for the corrected model: this test formerly pinned {@code resolveBistaticCorrectionRefRange},
 * which returned the near range for the old {@code (R - R_near)/c} residual. That residual had the wrong
 * sign, reference and no per-sub-swath constant; the gate it encoded (S1 only, IPF bulk correction
 * recorded, not after ETAD azimuth) is unchanged and asserted here on {@link S1BistaticCorrection#residualApplies}.
 * <p>
 * Hermetic: the decision is a pure function of three inputs, so no product, orbit or DEM is needed.
 */
public class TestGSLCBistaticResidual {

    /** A normal Sentinel-1 product gets the residual. */
    @Test
    public void sentinel1WithoutEtadAppliesTheResidual() {
        assertTrue(S1BistaticCorrection.residualApplies(true, "SENTINEL-1B", false));
    }

    /** An ETAD azimuth correction in the pixels suppresses our residual. */
    @Test
    public void etadAzimuthCorrectionSuppressesTheResidual() {
        assertFalse("ETAD already applied the same bistatic term",
                S1BistaticCorrection.residualApplies(true, "SENTINEL-1B", true));
    }

    /** No IPF bulk correction recorded means no residual to apply, ETAD or not. */
    @Test
    public void noBulkCorrectionMeansNoResidual() {
        assertFalse(S1BistaticCorrection.residualApplies(false, "SENTINEL-1B", false));
        assertFalse(S1BistaticCorrection.residualApplies(false, "SENTINEL-1B", true));
    }

    /** The residual models a Sentinel-1 IPF behaviour and must not leak to other missions. */
    @Test
    public void nonSentinel1MissionsGetNoResidual() {
        assertFalse(S1BistaticCorrection.residualApplies(true, "RADARSAT-2", false));
        assertFalse(S1BistaticCorrection.residualApplies(true, "ENVISAT", false));
    }

    /** A missing mission string must not NPE. */
    @Test
    public void nullMissionIsSafe() {
        assertFalse(S1BistaticCorrection.residualApplies(true, null, false));
    }

    /** Mission names are matched regardless of case. */
    @Test
    @STTM("SNAP-4397")
    public void missionMatchIsCaseInsensitive() {
        assertTrue(S1BistaticCorrection.residualApplies(true, "Sentinel-1A", false));
    }

    /** GSLC reads the flag S1ETADCorrectionOp writes. */
    @Test
    @STTM("SNAP-4397")
    public void gslcUsesTheEtadFlagName() {
        assertEquals("etad_azimuth_applied", GSLCGeocodingOp.ETAD_AZIMUTH_APPLIED);
    }
}
