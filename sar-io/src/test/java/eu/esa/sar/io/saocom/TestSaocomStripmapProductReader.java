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

import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.SARTests;
import org.esa.snap.core.datamodel.Product;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assume.assumeTrue;

/**
 * Test Product Reader.
 *
 * @author lveci
 */
public class TestSaocomStripmapProductReader extends ReaderTest {

    // GEC
    final static Path SM_GEC_DP_MetadataFile = Path.of(SARTests.inputPathProperty + "/SAR/SAOCOM/Stripmap/GEC/DualPol/10793-EOL1CSARSAO1A185028/S1A_OPER_SAR_EOSSP__CORE_L1C_OLVF_20190801T145831.xemt");
    final static Path SM_GEC_SP_MetadataFile2 = Path.of(SARTests.inputPathProperty + "/SAR/SAOCOM/Stripmap/GEC/SinglePol/11245-EOL1CSARSAO1A198523/S1A_OPER_SAR_EOSSP__CORE_L1C_OLVF_20190814T135710.xemt");
    final static Path SM_GEC_SP_Folder = Path.of(SARTests.inputPathProperty + "/SAR/SAOCOM/Stripmap/GEC/SinglePol/32895-EOL1CSARSAO1A329562/S1A_OPER_SAR_EOSSP__CORE_L1C_OLF_20191120T234028.xemt");
    final static Path SM_GEC_QP_MetadataFile = Path.of(SARTests.inputPathProperty + "/SAR/SAOCOM/Stripmap/GEC/QuadPol/11248-EOL1CSARSAO1A198533/S1A_OPER_SAR_EOSSP__CORE_L1C_OLVF_20190814T135731.xemt");

    //GTC
    final static Path SM_GTC_QP_MetadataFile = Path.of(SARTests.inputPathProperty + "/SAR/SAOCOM/Stripmap/GTC/QuadPol/EOL1DSARSAO1A198541/11250-EOL1DSARSAO1A198541/S1A_OPER_SAR_EOSSP__CORE_L1D_OLVF_20190814T135724.xemt");

    //DI
    final static Path SM_DI_SP_MetadataFile = Path.of(SARTests.inputPathProperty + "/SAR/SAOCOM/Stripmap/DI/SinglePol/32897-EOL1BSARSAO1A329557/S1A_OPER_SAR_EOSSP__CORE_L1B_OLF_20191120T233614.xemt");
    final static Path SM_DI_DP_MetadataFile = Path.of(SARTests.inputPathProperty + "/SAR/SAOCOM/Stripmap/DI/DualPol/36579-EOL1BSARSAO1A339522/S1A_OPER_SAR_EOSSP__CORE_L1B_OLVF_20191128T135208.xemt");
    final static Path SM_DI_QP_MetadataFile = Path.of(SARTests.inputPathProperty + "/SAR/SAOCOM/Stripmap/DI/QuadPol/45116-EOL1BSARSAO1A403377/S1A_OPER_SAR_EOSSP__CORE_L1B_OLVF_20200103T183600.xemt");

    //SLC
    final static Path SM_SLC_SP_MetadataFile = Path.of(SARTests.inputPathProperty + "/SAR/SAOCOM/Stripmap/SLC/SinglePol/33481-EOL1ASARSAO1A339416/S1A_OPER_SAR_EOSSP__CORE_L1A_OLF_20191128T125338.xemt");
    final static Path SM_SLC_DP_MetadataFile = Path.of(SARTests.inputPathProperty + "/SAR/SAOCOM/Stripmap/SLC/DualPol/36587-EOL1ASARSAO1A339528/S1A_OPER_SAR_EOSSP__CORE_L1A_OLVF_20191128T135208.xemt");
    final static Path SM_SLC_QP_MetadataFile = Path.of(SARTests.inputPathProperty + "/SAR/SAOCOM/Stripmap/SLC/QuadPol/45086-EOL1ASARSAO1A382215/S1A_OPER_SAR_EOSSP__CORE_L1A_OLVF_20191225T214531.xemt");


    @Before
    public void setUp() {
        // If the file does not exist: the test will be ignored
        assumeTrue(SM_GEC_DP_MetadataFile + " not found", Files.exists(SM_GEC_DP_MetadataFile));
        assumeTrue(SM_GEC_SP_MetadataFile2 + " not found", Files.exists(SM_GEC_SP_MetadataFile2));
        assumeTrue(SM_GEC_SP_Folder + " not found", Files.exists(SM_GEC_SP_Folder));
        assumeTrue(SM_GEC_QP_MetadataFile + " not found", Files.exists(SM_GEC_QP_MetadataFile));

        assumeTrue(SM_GTC_QP_MetadataFile + " not found", Files.exists(SM_GTC_QP_MetadataFile));

        assumeTrue(SM_DI_SP_MetadataFile + " not found", Files.exists(SM_DI_SP_MetadataFile));
        assumeTrue(SM_DI_DP_MetadataFile + " not found", Files.exists(SM_DI_DP_MetadataFile));
        assumeTrue(SM_DI_QP_MetadataFile + " not found", Files.exists(SM_DI_QP_MetadataFile));

        assumeTrue(SM_SLC_SP_MetadataFile + " not found", Files.exists(SM_SLC_SP_MetadataFile));
        assumeTrue(SM_SLC_DP_MetadataFile + " not found", Files.exists(SM_SLC_DP_MetadataFile));
        assumeTrue(SM_SLC_QP_MetadataFile + " not found", Files.exists(SM_SLC_QP_MetadataFile));
    }

    public TestSaocomStripmapProductReader() {
        super(new SaocomProductReaderPlugIn());
    }

    @Test
    public void testReadSM_GEC_SP_Metadata2() throws Exception {
        Product prod = testReader(SM_GEC_SP_MetadataFile2);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Sigma0_VV"});
        validator.validateBandData();
    }

    @Test
    public void testReadSM_GEC_SP_FolderMetadata() throws Exception {
        Product prod = testReader(SM_GEC_SP_Folder);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Sigma0_VV"});
        validator.validateBandData();
    }

    @Test
    public void testReadSM_GEC_DP_Metadata() throws Exception {
        Product prod = testReader(SM_GEC_DP_MetadataFile);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Sigma0_HH","Sigma0_HV"});
        validator.validateBandData();
    }

    @Test
    public void testReadSM_GEC_QP_FolderMetadata() throws Exception {
        Product prod = testReader(SM_GEC_QP_MetadataFile);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Sigma0_HH","Sigma0_HV","Sigma0_VV","Sigma0_VH"});
        validator.validateBandData();
    }

    @Test
    public void testReadSM_GTC_QP_FolderMetadata() throws Exception {
        Product prod = testReader(SM_GTC_QP_MetadataFile);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Sigma0_HH","Sigma0_HV","Sigma0_VV","Sigma0_VH"});
        validator.validateBandData();
    }

    @Test
    public void testReadSM_DI_SP_FolderMetadata() throws Exception {
        Product prod = testReader(SM_DI_SP_MetadataFile);
        assumeTrue("Product has no bands (test data incomplete)", prod.getNumBands() > 0);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Sigma0_VV"});
        validator.validateBandData();
    }

    @Test
    public void testReadSM_DI_DP_Metadata() throws Exception {
        Product prod = testReader(SM_DI_DP_MetadataFile);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Sigma0_HH","Sigma0_HV"});
        validator.validateBandData();
    }

    @Test
    public void testReadSM_DI_QP_FolderMetadata() throws Exception {
        Product prod = testReader(SM_DI_QP_MetadataFile);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Sigma0_HH","Sigma0_HV","Sigma0_VV","Sigma0_VH"});
        validator.validateBandData();
    }

    @Test
    public void testReadSM_SLC_SP_FolderMetadata() throws Exception {
        Product prod = testReader(SM_SLC_SP_MetadataFile);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_VV","q_VV","Intensity_VV"});
        validator.validateBandData();
    }

    @Test
    public void testReadSM_SLC_DP_Metadata() throws Exception {
        Product prod = testReader(SM_SLC_DP_MetadataFile);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH","q_HH","Intensity_HH","i_HV","q_HV","Intensity_HV"});
        validator.validateBandData();
    }

    @Test
    public void testReadSM_SLC_QP_FolderMetadata() throws Exception {
        Product prod = testReader(SM_SLC_QP_MetadataFile);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {
                "i_HH","q_HH","Intensity_HH",
                "i_HV","q_HV","Intensity_HV",
                "i_VV","q_VV","Intensity_VV",
                "i_VH","q_VH","Intensity_VH"});
        validator.validateBandData();
    }
}
