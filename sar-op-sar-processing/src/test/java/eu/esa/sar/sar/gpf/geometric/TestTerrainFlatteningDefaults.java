/*
 * Copyright (C) 2026 SkyWatch Space Applications Inc. https://www.skywatch.com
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
import eu.esa.sar.sar.gpf.reformat.InversePFAOp;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.descriptor.ParameterDescriptor;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

public class TestTerrainFlatteningDefaults {

    private static String defaultOf(OperatorSpi spi, String parameter) {
        for (ParameterDescriptor p : spi.getOperatorDescriptor().getParameterDescriptors()) {
            if (p.getName().equals(parameter)) {
                return p.getDefaultValue();
            }
        }
        return null;
    }

    /**
     * The same external DEM must give the same heights in every step of a chain (Inverse-PFA, Terrain-Flattening,
     * Terrain-Correction): geoid heights, as in SRTM or Copernicus DEM files, get the EGM96 geoid added by default.
     */
    @Test
    @STTM("SNAP-4345")
    public void externalDemApplyEgmDefaultsAgreeAcrossTheChain() {
        final String tc = defaultOf(new RangeDopplerGeocodingOp.Spi(), "externalDEMApplyEGM");
        assertNotNull(tc);
        assertEquals("true", tc);
        assertEquals("Terrain-Flattening", tc, defaultOf(new TerrainFlatteningOp.Spi(), "externalDEMApplyEGM"));
        assertEquals("Inverse-PFA", tc, defaultOf(new InversePFAOp.Spi(), "externalDEMApplyEGM"));
    }
}
