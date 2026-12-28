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
package eu.esa.sar.io.conformance;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.test.LongTestRunner;
import eu.esa.sar.commons.test.GeolocationCheck;
import eu.esa.sar.commons.test.KnownDefect;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Product;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * Orbit + timing + slant range (or SRGR) metadata must agree with each reader's own geocoding
 * (docs/io_modules_review.md, Phase 0). A km-scale disagreement means terrain correction will put the
 * image in the wrong place even though the quick-look geocoding looks right.
 */
@RunWith(LongTestRunner.class)
public class TestGeolocationConsistency {

    // slant/ground range error allowed: the geocoding may be computed on terrain or at a scene height
    private static final double MAX_RANGE_ERROR_METRES = 100;
    private static final double MAX_AZIMUTH_ERROR_METRES = 50;

    private static void check(final String relPath) throws Exception {
        check(relPath, MAX_RANGE_ERROR_METRES);
    }

    private static void check(final String relPath, final double maxRangeErrorMetres) throws Exception {
        final File file = new File(TestData.inputSAR + relPath);
        assumeTrue(TestData.checkAvailable(file));
        final Product product = ProductIO.readProduct(file);
        assertNotNull("no reader for " + file, product);
        try {
            for (GeolocationCheck.Sample s : GeolocationCheck.evaluate(product, 0)) {
                System.out.println(relPath.substring(relPath.lastIndexOf('/') + 1) + " " + s);
            }
            GeolocationCheck.assertConsistent(product, 0, maxRangeErrorMetres, MAX_AZIMUTH_ERROR_METRES);
        } finally {
            product.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void capellaSmSlc() throws Exception {
        check("Capella/Strip/SLC/CAPELLA_C02_SM_SLC_HH_20201118185123_20201118185127.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void terraSarXSsc() throws Exception {
        check("TerraSAR-X/Sendai_D_Orbit042_20101020/dims_op_oc_dfd2_338933326_1/TSX-1.SAR.L1B/TSX1_SAR__SSC______SM_S_SRA_20101020T204312_20101020T204320/TSX1_SAR__SSC______SM_S_SRA_20101020T204312_20101020T204320.xml");
    }

    @Test
    @STTM("SNAP-4412")
    public void cosmoSkymedScs() throws Exception {
        check("Cosmo/level1B/hdf5/EL20100624_102783_1129476.6.2/CSKS2_SCS_B_S2_01_VV_RA_SF_20100623045532_20100623045540.h5");
    }

    @Test
    @STTM("SNAP-4412")
    public void cosmoSecondGenerationScs() throws Exception {
        // The tie-point geocoding is ~160 m off in range at mid-swath while the near/far columns agree
        // to ~30 m: the grid is too coarse for the slant-to-ground curvature (review finding G1).
        KnownDefect.expectFailure("G1", () -> check("Cosmo/STRIPMAP/HH_Level_1A_hdf5/CSG_SSAR1_SCS_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.h5"));
    }

    @Test
    @STTM("SNAP-4412")
    public void cosmoSecondGenerationDgm() throws Exception {
        check("Cosmo/STRIPMAP/HH_Level_1B_hdf5/CSG_SSAR1_DGM_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.h5");
    }

    @Test
    @STTM("SNAP-4412")
    public void sentinel1Grd() throws Exception {
        // The S1 geolocation grid is on terrain: here the range differences (470-960 m, falling with
        // incidence) all correspond to a ~480 m terrain height, so only azimuth is checked tightly.
        check("S1/AWS/S1A_IW_GRDH_1SDV_20180719T002854_20180719T002919_022856_027A78_042A", 1200);
    }


}
