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
import eu.esa.sar.commons.test.PixelExpectations;
import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.io.sentinel1.Sentinel1ProductReader;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Product;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * Pixel values from each reader must match an independent decode of the raw files
 * (tools/golden-pixels, docs/io_modules_review.md Phase 0 task 0.3).
 */
@RunWith(LongTestRunner.class)
public class TestGoldenPixels {

    private static void check(final String relPath, final Class<?> resourceBase, final String fixture) throws Exception {
        final File file = new File(TestData.inputSAR + relPath);
        assumeTrue(TestData.checkAvailable(file));
        final PixelExpectations expected = PixelExpectations.fromResource(resourceBase, fixture);
        final Product product = ProductIO.readProduct(file);
        assertNotNull("no reader for " + file, product);
        try {
            new ProductValidator(product).validatePixels(expected);
        } finally {
            product.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void sentinel1StripmapSlc() throws Exception {
        check("S1/Stripmap/S1A_S1_SLC__1SSV_20140807T142342_20140807T142411_001835_001BC1_05AA.SAFE/manifest.safe",
                Sentinel1ProductReader.class, "s1_sm_slc_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void spacetyNarrowSwathSlc() throws Exception {
        // per-swath sizes (B4) and I/Q as two int16 samples (B3)
        check("Spacety/SLC/BC1_NS_SLC_1SSV_20210326T012419_000395_00018B/manifest.safe",
                eu.esa.sar.io.spacety.SpacetyProductReader.class, "spacety_ns_slc_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void cosmoSkymedScs() throws Exception {
        check("Cosmo/level1B/hdf5/EL20100624_102783_1129476.6.2/CSKS2_SCS_B_S2_01_VV_RA_SF_20100623045532_20100623045540.h5",
                eu.esa.sar.io.cosmo.CosmoSkymedReader.class, "csk_scs_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void cosmoSecondGenerationScs() throws Exception {
        check("Cosmo/STRIPMAP/HH_Level_1A_hdf5/CSG_SSAR1_SCS_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.h5",
                eu.esa.sar.io.cosmo.CosmoSkymedReader.class, "csg_scs_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void nisarRslcLeftDescending() throws Exception {
        check("NISAR/NISAR_L1_PR_RSLC_036_083_D_080_2005_SHSH_A_20261122T231741_20261122T231746_P05036_N_P_J_001.h5",
                eu.esa.sar.io.nisar.NisarProductReaderPlugIn.class, "nisar_rslc_2026_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void terraSarXSscCosar() throws Exception {
        check("TerraSAR-X/Uluru_SlidingSpotlight/TSX1_SAR__SSC______HS_S_SRA_20090212T204239_20090212T204240/TSX1_SAR__SSC______HS_S_SRA_20090212T204239_20090212T204240.xml",
                eu.esa.sar.io.terrasarx.TerraSarXProductReaderPlugIn.class, "tsx_ssc_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void ersCeosSlc() throws Exception {
        check("ERS/ERS_Tandem_Etna/ERS1_SLCI_VMP_CEOS_01081995_orbit_21159_frame_0747_IPAF/SCENE1/VDF_DAT.001",
                eu.esa.sar.io.ceos.ers.ERSProductReaderPlugIn.class, "ers_ceos_slc_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void saocomStripmapSlc() throws Exception {
        // the .xemt opens the delivery zip next to it; the image is deflated inside the zip
        check("SAOCOM/Stripmap/SLC/SinglePol/33481-EOL1ASARSAO1A339416/S1A_OPER_SAR_EOSSP__CORE_L1A_OLF_20191128T125338.xemt",
                eu.esa.sar.io.saocom.SaocomProductReaderPlugIn.class, "saocom_sm_slc_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void strixStripmapSlc() throws Exception {
        check("Synspective/SLC/StrixA/STRIX-A_SM_SLC_CEOS_202111_044_2021-11-11T133724Z/VOL-STRIXA111111222222-211111-SMLSLCD",
                eu.esa.sar.io.strix.StriXProductReaderPlugIn.class, "strix_sm_slc_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void risat1GroundRange() throws Exception {
        // record = 12-byte header + 180-byte prefix + data; pixels start at 192 (review N4)
        check("RISAT1/FRS-1/9441sd1_s33_GroundRange/BAND_META.txt",
                eu.esa.sar.io.risat1.Risat1ProductReaderPlugIn.class, "risat1_frs1_grd_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void nisarGslc() throws Exception {
        check("NISAR/NISAR_L2_PR_GSLC_036_034_A_019_4005_DHDH_A_20261119T130824_20261119T130859_P05036_N_F_J_001.h5",
                eu.esa.sar.io.nisar.NisarProductReaderPlugIn.class, "nisar_gslc_2026_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void nisarGcov() throws Exception {
        check("NISAR/NISAR_L2_PR_GCOV_036_066_A_004_2005_DHDH_A_20261121T181649_20261121T181653_P05036_N_P_J_001.h5",
                eu.esa.sar.io.nisar.NisarProductReaderPlugIn.class, "nisar_gcov_2026_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void nisarGslcFill() throws Exception {
        // fill (NaN+NaNj) reads as NaN in written and never-written chunks alike (review N6: 0.0 in never-written
        // chunks, while the band declared no-data 0)
        check("NISAR/NISAR_L2_PR_GSLC_036_034_A_019_4005_DHDH_A_20261119T130824_20261119T130859_P05036_N_F_J_001.h5",
                eu.esa.sar.io.nisar.NisarProductReaderPlugIn.class, "nisar_gslc_fill_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void capellaSpotSlc() throws Exception {
        check("Capella/Spot/SLC/CAPELLA_C02_SP_SLC_HH_20201209213329_20201209213332.json",
                eu.esa.sar.io.capella.CapellaProductReaderPlugIn.class, "capella_sp_slc_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void capellaStripGeo() throws Exception {
        check("Capella/Strip/GEO/CAPELLA_C02_SM_GEO_HH_20201118185123_20201118185127.json",
                eu.esa.sar.io.capella.CapellaProductReaderPlugIn.class, "capella_sm_geo_pixels.json");
    }
}
