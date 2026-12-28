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
import eu.esa.sar.commons.test.KnownDefect;
import eu.esa.sar.commons.test.PluginSelection;
import eu.esa.sar.commons.test.TestData;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertTrue;

/**
 * Every product must be claimed INTENDED by exactly one reader, and by the right one
 * (docs/io_modules_review.md X4, Phase 0 task 0.5). Covers the sar-io readers plus the snap-engine
 * readers on this module's classpath; the GDAL readers are checked in sar-io-gdal.
 */
@RunWith(LongTestRunner.class)
public class TestPluginSelection {

    private static final String[][] MATRIX = {
            {"Capella/Strip/SLC/CAPELLA_C02_SM_SLC_HH_20201118185123_20201118185127.json", "CapellaProductReaderPlugIn"},
            {"Capella/Strip/SLC/CAPELLA_C02_SM_SLC_HH_20201118185123_20201118185127.tif", "CapellaProductReaderPlugIn"},
            {"ERS/ERS2.SAR.PRI_29JAN1996_orbit04055_frame2714/SCENE1/VDF_DAT.001", "ERSProductReaderPlugIn"},
            {"JERS/J1SAR19980331R17807346401164_21PNG416.zip", "JERSProductReaderPlugIn"},
            {"ALOS/ALPSRS267172700-L1.5.zip", "AlosPalsarProductReaderPlugIn"},
            {"ALOS2/GRD/0000021462_001001_ALOS2004060740-140620/VOL-ALOS2004060740-140620-UBDL1.5GUA", "Alos2ProductReaderPlugIn"},
            {"ALOS2/InSAR_Pair/0000014141_001001_ALOS2023212900-141028/VOL-ALOS2023212900-141028-UBSR1.1__D", "Alos2ProductReaderPlugIn"},
            {"ALOS4/ALOS40182900250502UWDPRD0107_1.1__-/ALOS40182900250502UWDPRD0107_1.1__-/VOL-ALOS40182900250502UWDPRD0107-1.1__-", "Alos4ProductReaderPlugIn"},
            {"Cosmo/level1B/hdf5/EL20100624_102783_1129476.6.2/CSKS2_SCS_B_S2_01_VV_RA_SF_20100623045532_20100623045540.h5", "CosmoSkymedReaderPlugIn"},
            {"Cosmo/STRIPMAP/HH_Level_1A_hdf5/CSG_SSAR1_SCS_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.h5", "CosmoSkymedReaderPlugIn"},
            {"Gamma/rslc/20030309.rslc.par", "GammaProductReaderPlugIn"},
            {"Iceye/SLC/ICEYE_SLC_GRD_Example_Spotlight_SAR_Imagery/ICEYE_SLC_Data_Jurong_Island_Singapore_SL_092019/ICEYE_SLC_SL_10402_20190920T075151.h5", "IceyeProductReaderPlugIn"},
            {"K5/HDF/K5_20170125111222_000000_18823_A_UH28_HH_SCS_B_L1A/K5_20170125111222_000000_18823_A_UH28_HH_SCS_B_L1A.h5", "Kompsat5ReaderPlugIn"},
            {"K5/GeoTiff/K5_20190215223304_000000_30122_A_UH27_HH_GEC_B_L1C/K5_20190215223304_000000_30122_A_UH27_HH_GEC_B_L1C_Aux.xml", "Kompsat5ReaderPlugIn"},
            {"PAZ/Mojave Interferometric pair/PAZ1_SAR__SSC______SM_S_SRA_20180520T014220_20180520T014228/PAZ1_SAR__SSC______SM_S_SRA_20180520T014220_20180520T014228.xml", "PazProductReaderPlugIn"},
            {"RISAT1/FRS-1/9441sd1_s33_GroundRange/BAND_META.txt", "Risat1ProductReaderPlugIn"},
            {"SAOCOM/Stripmap/GEC/DualPol/10793-EOL1CSARSAO1A185028/S1A_OPER_SAR_EOSSP__CORE_L1C_OLVF_20190801T145831.xemt", "SaocomProductReaderPlugIn"},
            {"Seasat/SS_00263_STD_F0886_tif/SS_00263_STD_F0886.xml", "SeaSatProductReaderPlugIn"},
            {"S1/AWS/S1A_IW_GRDH_1SDV_20180719T002854_20180719T002919_022856_027A78_042A/manifest.safe", "Sentinel1ProductReaderPlugIn"},
            {"S1/OCN/S1A_IW_OCN__2SDV_20170317T221705_20170317T221730_015738_019E85_FACA.zip", "Sentinel1ProductReaderPlugIn"},
            {"S1_ETAD/ETAD/IW-Philippines/S1A_IW_ETA__AXSV_20200124T095712_20200124T095837_030941_038D5C_270C.SAFE/manifest.safe", "Sentinel1ETADProductReaderPlugIn"},
            {"S1_ETAD/ETAD/ETAD-Surat/S1A_IW_ETA__AXSH_20230722T083317_20230722T083345_049533_05F4C7_4344.SAFE.zip", "Sentinel1ETADProductReaderPlugIn"},
            {"S1_ETAD/ETAD/ETAD-Surat/S1A_IW_SLC__1SSH_20230722T083317_20230722T083345_049533_05F4C7_7C1C.zip", "Sentinel1ProductReaderPlugIn"},
            {"Spacety/SLC/BC1_NS_SLC_1SSV_20210326T012419_000395_00018B/manifest.safe", "SpacetyProductReaderPlugIn"},
            {"Synspective/SLC/StrixA/STRIX-A_SM_SLC_CEOS_202111_044_2021-11-11T133724Z/VOL-STRIXA111111222222-211111-SMLSLCD", "StriXProductReaderPlugIn"},
            {"Synspective/GRD/STRIX-A_SM_GRD_GeoTIFF_202111_044_2021-11-11T133724Z/PAR-20211111133724_SMGRD.xml", "StriXGRDProductReaderPlugIn"},
            {"TerraSAR-X/Uluru_SlidingSpotlight/TSX1_SAR__SSC______HS_S_SRA_20090212T204239_20090212T204240/TSX1_SAR__SSC______HS_S_SRA_20090212T204239_20090212T204240.xml", "TerraSarXProductReaderPlugIn"},
            {"TanDEM-X/HintonTDX_20110829/TDM1_SAR__COS_BIST_SM_S_SRA_20110829T013013_20110829T013021.xml", "TerraSarXProductReaderPlugIn"},
            {"NISAR/NISAR_L1_PR_RIFG_035_056_A_045_036_7700_SH_20261109T020117_20261109T020123_20261121T020117_20261121T020124_P05036_N_P_J_001.h5", "NisarProductReaderPlugIn"},
    };

    /** Annotation files inside a product must not be claimed as products of their own. */
    private static final String[] NOT_PRODUCTS = {
            "TerraSAR-X/Uluru_SlidingSpotlight/TSX1_SAR__SSC______HS_S_SRA_20090212T204239_20090212T204240/ANNOTATION/GEOREF.xml",
            "Seasat/SS_00263_STD_F0886_tif/SS_00263_STD_F0886.iso.xml",
    };

    @Test
    @STTM("SNAP-4412")
    public void eachProductHasExactlyTheExpectedIntendedReader() {
        final List<String> problems = new ArrayList<>();
        int checked = 0;
        for (String[] row : MATRIX) {
            final File file = new File(TestData.inputSAR + row[0]);
            if (!TestData.checkAvailable(file)) {
                continue;
            }
            checked++;
            try {
                PluginSelection.assertSelected(file, row[1]);
            } catch (AssertionError e) {
                problems.add(e.getMessage());
            }
        }
        for (String rel : NOT_PRODUCTS) {
            final File file = new File(TestData.inputSAR + rel);
            if (!TestData.checkAvailable(file)) {
                continue;
            }
            checked++;
            try {
                PluginSelection.assertUnclaimed(file);
            } catch (AssertionError e) {
                problems.add(e.getMessage());
            }
        }
        assertTrue(problems.size() + " of " + checked + " inputs have the wrong reader selection:\n  "
                + String.join("\n  ", problems), problems.isEmpty());
    }

    @Test
    @STTM("SNAP-4412")
    public void saocomDeliveryZipIsReadable() throws Exception {
        // CONAE delivers <id>.zip = {.xemt, inner .zip}; no reader claims it, users must unpack first (N2)
        final File zip = new File(TestData.inputSAR + "SAOCOM/Stripmap/GEC/SinglePol/EOL1CSARSAO1A198523.zip");
        if (!TestData.checkAvailable(zip)) {
            return;
        }
        KnownDefect.expectFailure("N2", () -> PluginSelection.assertSelected(zip, "SaocomProductReaderPlugIn"));
    }
}
