/*
 * Copyright (C) 2024 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.sentinel1.gpf;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

/**
 * Fast, offline ETADSearch unit tests. The live Copernicus Data Space search + download
 * integration tests live in {@link TestETADSearchLongTest} (LongTestRunner-gated): they need
 * credentials, network, and tens of seconds each.
 */
@STTM("SNAP-3707")
public class TestETADSearch {

    private final File S1_GRD = new File(TestData.inputSAR + "S1/GRD/S1A_IW_GRDH_1SDV_20240508T062559_20240508T062624_053776_0688DB_1A13.SAFE.zip");

    @Test
    public void testGetTime() throws Exception {
        assumeTrue(S1_GRD + " not found", S1_GRD.exists());
        try(Product s1GRD = TestUtils.readSourceProduct(S1_GRD)) {
            ETADSearch etadSearch = new ETADSearch();
            String startTime = etadSearch.getTime(s1GRD.getStartTime());
            assertEquals("2024-05-08T06:25:59.776Z", startTime);
        }
    }

    private static String productType(final String mode) {
        return ETADSearch.getETADProductType(mode, "", "product");
    }

    @Test
    public void testETADProductType() {
        assertEquals("IW_ETA__AX", productType("IW"));
        assertEquals("EW_ETA__AX", productType("EW"));
        assertEquals("WV_ETA__AX", productType("WV"));
        assertEquals("IW_ETA__AX", productType("XX"));
    }

    /** The catalogue has S1_ETA__AX ... S6_ETA__AX and no SM_ETA__AX (checked live 2026-12-26). */
    @Test
    @STTM("SNAP-4410")
    public void testStripmapETADProductTypeIsPerBeam() {
        for (int beam = 1; beam <= 6; beam++) {
            assertEquals("S" + beam + "_ETA__AX", ETADSearch.getETADProductType("SM", "S" + beam, "renamed"));
        }
        // no usable swath: the beam comes from the product name
        final String name = "subset_0_of_S1B_S4_SLC__1SDV_20200827T014634_20200827T014658_023102_02BDCF_DB58";
        for (String swath : new String[]{null, "", "-", "99999"}) {
            assertEquals("S4_ETA__AX", ETADSearch.getETADProductType("SM", swath, name));
        }
    }

    @Test
    @STTM("SNAP-4410")
    public void testStripmapWithUnknownBeamIsAnError() {
        try {
            ETADSearch.getETADProductType("SM", "", "renamed");
            fail("searching with a wrong product type would only report 'ETAD product not found'");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Stripmap beam"));
        }
    }
}
