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
package eu.esa.sar.io.nisar;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.File;
import java.util.Arrays;
import java.util.Collection;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * {@code is_terrain_corrected} read through the NISAR reader on real products. The Level 2 products
 * (GSLC, GUNW, GOFF; GCOV is covered in {@link TestNisarGCOVRealProducts}) are geocoded on the NISAR
 * DEM and must be flagged; the Level 1 products are in radar geometry and must not be. Each case is
 * skipped when its product is not in the test data folder.
 */
@RunWith(Parameterized.class)
public class TestNisarTerrainCorrectedRealProducts {

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> products() {
        return Arrays.asList(new Object[][]{
                {"GSLC", "NISAR_L2_PR_GSLC_036_034_A_019_4005_DHDH_A_20261119T130824_20261119T130859_P05036_N_F_J_001.h5", 1},
                {"GUNW", "NISAR_L2_PR_GUNW_035_064_D_097_036_4000_SH_20261109T154941_20261109T154944_20261121T154941_20261121T154944_P05036_N_P_J_001.h5", 1},
                {"GUNW-sample", "NISAR_L2_PR_GUNW_001_005_A_219_220_4020_SH_20081012T060910_20081012T060926_20081127T060959_20081127T061015_P01101_M_F_J_001.h5", 1},
                {"GOFF", "NISAR_L2_UR_GOFF_033_004_A_016_035_4000_SH_20261012T111038_20261012T111044_20261105T111039_20261105T111045_P05023_F_P_J_001.h5", 1},
                {"GOFF-sample", "NISAR_L2_PR_GOFF_001_005_A_219_220_4020_SH_20081012T060910_20081012T060926_20081127T060959_20081127T061015_P01101_M_F_J_001.h5", 1},
                {"RSLC", "NISAR_L1_PR_RSLC_036_079_D_076_0005_NASV_A_20261122T163605_20261122T163610_P05036_N_P_J_001.h5", 0},
                {"RUNW", "NISAR_L1_PR_RUNW_035_056_A_045_036_7700_SH_20261109T020117_20261109T020123_20261121T020117_20261121T020124_P05036_N_P_J_001.h5", 0},
                {"ROFF", "NISAR_L1_PR_ROFF_033_044_D_123_036_4000_SH_20261015T064628_20261015T064656_20261120T064629_20261120T064650_P05036_N_P_J_001.h5", 0},
        });
    }

    private final String type;
    private final File file;
    private final int expectedFlag;

    public TestNisarTerrainCorrectedRealProducts(final String type, final String name, final int expectedFlag) {
        this.type = type;
        this.file = new File(TestData.inputSAR + "NISAR", name);
        this.expectedFlag = expectedFlag;
    }

    @Test
    @STTM("SNAP-4380")
    public void terrainCorrectedFlagFollowsTheProductLevel() throws Exception {
        assumeTrue(file + " not found", TestData.checkAvailable(file));
        final Product product = new NisarProductReaderPlugIn().createReaderInstance().readProductNodes(file, null);
        try {
            assertNotNull(product);
            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
            assertEquals(type + " is_terrain_corrected", expectedFlag,
                    absRoot.getAttributeInt(AbstractMetadata.is_terrain_corrected));
        } finally {
            if (product != null) {
                product.dispose();
            }
        }
    }
}
