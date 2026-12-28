/*
 * Copyright (C) 2019 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.io.saocom;


import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.SARTests;
import org.esa.snap.core.datamodel.Product;
import org.junit.Before;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * Test Product Reader.
 *
 * @author lveci
 */
public class TestSaocomTOPSProductReader extends ReaderTest {

    //GEC
    private final static File TS_GEC_QP_MetadataFile = new File(SARTests.inputPathProperty + "/SAR/SAOCOM/TOPSAR/GEC/41363-EOL1CSARSAO1A387058/S1A_OPER_SAR_EOSSP__CORE_L1C_OLF_20191228T014911.xemt");

    //DI
    private final static File TS_DI_QP_MetadataFile = new File(SARTests.inputPathProperty + "/SAR/SAOCOM/TOPSAR/DI/42029-EOL1BSARSAO1A390515/S1A_OPER_SAR_EOSSP__CORE_L1B_OLF_20191228T014903.xemt");

    //SLC
    private final static File TS_SLC_QP_MetadataFile = new File(SARTests.inputPathProperty + "/SAR/SAOCOM/TOPSAR/SLC/41365-EOL1ASARSAO1A387069/S1A_OPER_SAR_EOSSP__CORE_L1A_OLF_20191228T014855.xemt");


    @Before
    public void setUp() {
        // If the file does not exist: the test will be ignored
        assumeTrue(TS_GEC_QP_MetadataFile + " not found", TestData.checkAvailable(TS_GEC_QP_MetadataFile));

        assumeTrue(TS_DI_QP_MetadataFile + " not found", TestData.checkAvailable(TS_DI_QP_MetadataFile));

        assumeTrue(TS_SLC_QP_MetadataFile + " not found", TestData.checkAvailable(TS_SLC_QP_MetadataFile));
    }

    public TestSaocomTOPSProductReader() {
        super(new SaocomProductReaderPlugIn());
    }

    @Test
    public void testReadTS_GEC_QP_Metadata2() throws Exception {
        Product prod = testReader(TS_GEC_QP_MetadataFile.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Sigma0_HH","Sigma0_HV","Sigma0_VV","Sigma0_VH"});
        validator.validateBandData();
    }

    @Test
    public void testReadTS_DI_QP_FolderMetadata() throws Exception {
        Product prod = testReader(TS_DI_QP_MetadataFile.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Sigma0_HH","Sigma0_HV","Sigma0_VV","Sigma0_VH"});
        validator.validateBandData();
    }

    @Test
    public void testReadTS_SLC_QP_FolderMetadata() throws Exception {
        Product prod = testReader(TS_SLC_QP_MetadataFile.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBandData();
    }

    /**
     * Each TOPS swath keeps its own size (review B5: all were sized from swath 1, so S4 lost 1400 columns and
     * S5 read past its edge). Sizes from Data/slc-...-sNqp-xx.xml RasterInfo Samples x Lines in the delivery zip.
     */
    @Test
    @STTM("SNAP-4412")
    public void testTopsSwathBandsHaveTheirOwnSize() throws Exception {
        final Product prod = testReader(TS_SLC_QP_MetadataFile.toPath());
        final int[][] samplesLines = {{3077, 5256}, {3333, 5262}, {3513, 5262}, {4477, 5244}, {2985, 5274}};
        for (int sw = 1; sw <= 5; sw++) {
            for (String pol : new String[]{"HH", "HV", "VH", "VV"}) {
                for (String part : new String[]{"i", "q"}) {
                    final String name = part + "_S" + sw + '_' + pol;
                    final org.esa.snap.core.datamodel.Band band = prod.getBand(name);
                    assertNotNull(name + " missing", band);
                    assertEquals(name + " width", samplesLines[sw - 1][0], band.getRasterWidth());
                    assertEquals(name + " height", samplesLines[sw - 1][1], band.getRasterHeight());
                }
            }
        }
        assertEquals("scene width = widest swath", 4477, prod.getSceneRasterWidth());
        assertEquals("scene height = longest swath", 5274, prod.getSceneRasterHeight());
    }
}
