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
package eu.esa.sar.iogdal.conformance;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.test.LongTestRunner;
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
 * (docs/io_modules_review.md X4, Phase 0 task 0.5). Covers the sar-io-gdal readers plus the sar-io and snap-engine (incl. GDAL)
 * readers on this module's classpath (sar-io is a test dependency for this).
 */
@RunWith(LongTestRunner.class)
public class TestPluginSelection {

    private static final String[][] MATRIX = {
            {"Iceye/GRD/ICEYE_GRD_SM_7247_20190801T043405.xml", "IceyeCOGReaderPlugIn"},
            {"Iceye/ICEYE_SLH_SLC_GRD_Example_SAR_Dataset_London_UK_2020/ICEYE_GRD_SLH_30180_20200603T035624.xml", "IceyeCOGReaderPlugIn"},
            {"Cosmo/STRIPMAP/HH_Level_1B_TIFF/CSG_SSAR1_DGM_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.IMG.tif", "CosmoSkymedGDALReaderPlugIn"},
            {"Cosmo/STRIPMAP/HH_Level_1B_TIFF/CSG_SSAR1_DGM_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.attribs.xml", "CosmoSkymedGDALReaderPlugIn"},
            {"Cosmo/STRIPMAP/HH_Level_1C_GeoTIFF/CSG_SSAR1_GEC_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.IMG.tif", "CosmoSkymedGDALReaderPlugIn"},
            {"Cosmo/STRIPMAP/HH_Level_1A_hdf5/CSG_SSAR1_SCS_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.h5", "CosmoSkymedReaderPlugIn"},
            {"S1/COG/S1A_EW_GRDM_1SSH_20220225T025010_20220225T025115_042063_0502C8_6675_COG.SAFE/manifest.safe", "Sentinel1GDALProductReaderPlugIn"},
            {"S1/COG/S1A_IW_GRDH_1SDV_20231030T181230_20231030T181255_050998_062611_D4AC_COG.SAFE.zip", "Sentinel1GDALProductReaderPlugIn"},
            {"S1/AWS/S1A_IW_GRDH_1SDV_20180719T002854_20180719T002919_022856_027A78_042A/manifest.safe", "Sentinel1ProductReaderPlugIn"},
            {"ALOS2/GeoTiff/0000021461_001001_ALOS2004060740-140620/IMG-HH-ALOS2004060740-140620-UBDL1.5GUA.tif", "Alos2GeoTiffProductReaderPlugIn"},
            {"ALOS2/GRD/0000021462_001001_ALOS2004060740-140620/VOL-ALOS2004060740-140620-UBDL1.5GUA", "Alos2ProductReaderPlugIn"},
            {"ALOS4/ALOS40182900250502UWDPRD0107_2.1GU-/ALOS40182900250502UWDPRD0107_2.1GU-/summary-ALOS40182900250502UWDPRD0107-2.1GU-.txt", "Alos4GeoTiffProductReaderPlugIn"},
            {"ALOS4/ALOS40182900250502UWDPRD0107_1.1__-/ALOS40182900250502UWDPRD0107_1.1__-/VOL-ALOS40182900250502UWDPRD0107-1.1__-", "Alos4ProductReaderPlugIn"},
            {"Umbra/small/2023-04-01-02-38-30_UMBRA-05_METADATA.json", "UmbraReaderPlugIn"},
            {"Umbra/small/2023-04-01-02-38-30_UMBRA-05.zip", "UmbraReaderPlugIn"},
            {"Umbra/29d01dd8-fc23-48e7-8b9e-bda685cf97d7/2023-05-08-02-50-44_UMBRA-05/2023-05-08-02-50-44_UMBRA-05_SICD.nitf", "UmbraSICDNativeReaderPlugIn"},
            {"BIOMASS/BIO_S1_SCS__1S_20250606T095637_20250606T095658_C_G___M___C___T____F308_01_DEFQRD.ZIP", "BiomassProductReaderPlugIn"},
            {"Capella/Strip/SLC/CAPELLA_C02_SM_SLC_HH_20201118185123_20201118185127.tif", "CapellaProductReaderPlugIn"},
    };

    /** Files that are part of a product but are not products of their own. */
    private static final String[] NOT_PRODUCTS = {
            "Umbra/29d01dd8-fc23-48e7-8b9e-bda685cf97d7/2023-05-08-02-50-44_UMBRA-05/2023-05-08-02-50-44_UMBRA-05_CPHD.cphd",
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
        // with no data it passed having checked nothing
        org.junit.Assume.assumeTrue("none of the inputs is available", checked > 0);
        assertTrue(problems.size() + " of " + checked + " inputs have the wrong reader selection:\n  "
                + String.join("\n  ", problems), problems.isEmpty());
    }

    @Test
    @STTM("SNAP-4412")
    public void iceyeSlcXmlHasOneOwner() throws Exception {
        // the XML of an HDF5 SLC is the sar-io ICEYE reader's; the GDAL COG reader needs the .tif beside it (review X4)
        final File xml = new File(TestData.inputSAR
                + "Iceye/ICEYE_SLH_SLC_GRD_Example_SAR_Dataset_London_UK_2020/ICEYE_SLC_SLH_30180_20200603T035624.xml");
        org.junit.Assume.assumeTrue(xml + " not found", TestData.checkAvailable(xml));
        PluginSelection.assertSelected(xml, "IceyeProductReaderPlugIn");
    }
}
