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
package eu.esa.sar.teststacks.geometry;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.SARGeometryValidator;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.sar.gpf.geometric.GeolocationGridGeocodingOp;
import eu.esa.sar.sar.gpf.geometric.RangeDopplerGeocodingOp;
import eu.esa.sar.sar.gpf.geometric.TerrainFlatteningOp;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.gpf.InputProductValidator;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * Terrain correction and terrain flattening refuse real geocoded products that the readers give a
 * tie-point geo-coding: an RCM GCD geocoded at a base elevation ("Base", not flagged terrain corrected)
 * is refused as map projected, through the map_projection the RCM reader now sets.
 */
public class TestGeocodedProductRefusal {

    private static final File RCM_GCD_BASE = new File(TestData.inputSAR +
            "RCM/EODMS/GCD/RCM2_OK1028884_PK1029284_2_16M12_20191214_111155_HH_HV_GCD/manifest.safe");
    private static final File RS2_SSG_FINE_DEM = new File(TestData.inputSAR +
            "RS2/RS2_OK76397_PK678155_DK606835_S7_20081111_141314_HH_HV_SSG.zip");

    private static final OperatorSpi[] SPIS = {
            new RangeDopplerGeocodingOp.Spi(),
            new TerrainFlatteningOp.Spi(),
            new GeolocationGridGeocodingOp.Spi(),
    };

    @Test
    @STTM("SNAP-4380")
    public void testRcmGcdAtBaseElevationIsRefusedAsMapProjected() throws Exception {
        assumeTrue(RCM_GCD_BASE + " not found", RCM_GCD_BASE.exists());
        final Product gcd = ProductIO.readProduct(RCM_GCD_BASE);
        try {
            assertEquals("geocoded at a base elevation: not flagged terrain corrected", 0,
                    AbstractMetadata.getAbstractedMetadata(gcd).getAttributeInt(AbstractMetadata.is_terrain_corrected));
            try {
                new InputProductValidator(gcd).checkIfMapProjected(false);
                fail("an RCM GCD must be recognised as map projected");
            } catch (OperatorException expected) {
                assertTrue(expected.getMessage().contains("should not be map projected"));
            }
            assertTrue(SARGeometryValidator.isGeocoded(gcd));
            assertRefusedByEveryOperator(gcd, "should not be map projected");
        } finally {
            gcd.dispose();
        }
    }

    @Test
    @STTM("SNAP-4380")
    public void testRs2SsgWithDemIsRefused() throws Exception {
        assumeTrue(RS2_SSG_FINE_DEM + " not found", RS2_SSG_FINE_DEM.exists());
        final Product ssg = ProductIO.readProduct(RS2_SSG_FINE_DEM);
        try {
            assertTrue(SARGeometryValidator.isTerrainCorrected(ssg));
            assertTrue(InputProductValidator.isMapProjected(ssg));
            // the map-projection check runs first in every operator
            assertRefusedByEveryOperator(ssg, "should not be map projected");
        } finally {
            ssg.dispose();
        }
    }

    private static void assertRefusedByEveryOperator(final Product source, final String expectedMessage) {
        for (final OperatorSpi spi : SPIS) {
            final Operator op = spi.createOperator();
            op.setSourceProduct(source);
            try {
                op.getTargetProduct();
                fail(spi.getOperatorAlias() + " accepted '" + source.getName() + "'");
            } catch (OperatorException expected) {
                assertTrue(spi.getOperatorAlias() + " should refuse it as map projected, was: " + expected.getMessage(),
                        String.valueOf(expected.getMessage()).contains(expectedMessage));
            } finally {
                op.dispose();
            }
        }
    }
}
