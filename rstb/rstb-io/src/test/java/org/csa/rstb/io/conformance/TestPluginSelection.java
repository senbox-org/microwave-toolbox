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
package org.csa.rstb.io.conformance;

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
 * (docs/io_modules_review.md X4, Phase 0 task 0.5). Covers the rstb-io readers plus the sar-io and snap-engine
 * readers on this module's classpath (sar-io included).
 */
@RunWith(LongTestRunner.class)
public class TestPluginSelection {

    private static final String[][] MATRIX = {
            {"RS1/RS1_m0700850_S7_20121103_232202_HH_SGF/RS1_m0700850_S7_20121103_232202_HH_SGF.vol", "RadarsatProductReaderPlugIn"},
            {"RS1/RS1_m0700850_S7_20121103_232202_HH_SGF.zip", "RadarsatProductReaderPlugIn"},
            {"RS1/RS1_A0631591_SCWA_20130328_113301_HH_SCW01f/RS1_A0631591_SCWA_20130328_113301_HH_SCW.vol", "RadarsatProductReaderPlugIn"},
            {"RS2/RS2_OK76385_PK678063_DK606752_FQ2_20080415_143807_HH_VV_HV_VH_SLC/product.xml", "Radarsat2ProductReaderPlugIn"},
            {"RS2/RS2_OK76385_PK678063_DK606752_FQ2_20080415_143807_HH_VV_HV_VH_SLC", "Radarsat2ProductReaderPlugIn"},
            {"RS2/RS2_OK76385_PK678063_DK606752_FQ2_20080415_143807_HH_VV_HV_VH_SLC.zip", "Radarsat2ProductReaderPlugIn"},
            {"RS2/RS2_OK76385_PK678077_DK606766_S7_20081111_141314_HH_HV_SGF.zip", "Radarsat2ProductReaderPlugIn"},
            {"RCM/OpenData/Winnipeg/RCM1_OK1050595_PK1051816_1_3MCP24_20200219_123901_CH_CV_SLC/manifest.safe", "RCMProductReaderPlugIn"},
            {"RCM/OpenData/Winnipeg/RCM1_OK1050595_PK1051816_1_3MCP24_20200219_123901_CH_CV_SLC", "RCMProductReaderPlugIn"},
            {"RCM/OpenData/Winnipeg/RCM1_OK1052791_PK1052794_1_3MCP24_20200219_123901_CH_CV_GCC/manifest.safe", "RCMProductReaderPlugIn"},
            {"RCM/QP/RCM1_OK21594_PK225278_4_QP15_20110624_225945_HH_VV_HV_VH_GRD.zip", "RCMProductReaderPlugIn"},
            {"RCM/CP/RCM1_OK21594_PK225278_6_16MCP9_20110624_225945_CH_CV_GRC.zip", "RCMProductReaderPlugIn"},
    };

    /** Annotation files inside a product must not be claimed as products of their own. */
    private static final String[] NOT_PRODUCTS = {
            "RS2/RS2_OK76385_PK678063_DK606752_FQ2_20080415_143807_HH_VV_HV_VH_SLC/lutSigma.xml",
            "RCM/OpenData/Winnipeg/RCM1_OK1050595_PK1051816_1_3MCP24_20200219_123901_CH_CV_SLC/metadata/calibration/lutSigma_CH.xml",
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
    public void rcmMetadataProductXmlIsNotTakenForRadarsat2() throws Exception {
        // metadata/product.xml belongs to the RCM product (the RS2 reader used to take it, review X4)
        final File xml = new File(TestData.inputSAR
                + "RCM/OpenData/Winnipeg/RCM1_OK1050595_PK1051816_1_3MCP24_20200219_123901_CH_CV_SLC/metadata/product.xml");
        if (!TestData.checkAvailable(xml)) {
            return;
        }
        PluginSelection.assertSelected(xml, "RCMProductReaderPlugIn");
    }
}
