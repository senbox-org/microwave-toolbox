/*
 * Copyright (C) 2018 Skywatch. https://www.skywatch.com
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
package org.csa.rstb.io.rcm;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

/**
 * Test Product Reader.
 *
 * @author lveci
 */
public class TestEODMSRCMProductReader extends ReaderTest {

    private final static Path eodmsGRDZip = Path.of(TestData.inputSAR +"RCM/EODMS/GRD/RCM1_OK1024567_PK1025865_1_SC50MA_20191205_225938_HH_HV_GRD.zip");
    private final static Path eodmsGRDFolder = Path.of(TestData.inputSAR +"RCM/EODMS/GRD/RCM1_OK1024567_PK1025865_1_SC50MA_20191205_225938_HH_HV_GRD");
    private final static Path eodmsGRDManifest = Path.of(TestData.inputSAR +"RCM/EODMS/GRD/RCM1_OK1024567_PK1025865_1_SC50MA_20191205_225938_HH_HV_GRD/manifest.safe");

    private final static Path eodmsGRCZip = Path.of(TestData.inputSAR +"RCM/EODMS/GCD/RCM2_OK1028884_PK1029284_2_16M12_20191214_111155_HH_HV_GCD.zip");
    private final static Path eodmsGRCFolder = Path.of(TestData.inputSAR +"RCM/EODMS/GCD/RCM2_OK1028884_PK1029284_2_16M12_20191214_111155_HH_HV_GCD");
    private final static Path eodmsGRCManifest = Path.of(TestData.inputSAR +"RCM/EODMS/GCD/RCM2_OK1028884_PK1029284_2_16M12_20191214_111155_HH_HV_GCD/manifest.safe");

    private final static Path eodmsScanSAR_CX_SLCZip = Path.of(TestData.inputSAR +"RCM/EODMS/SLC/RCM1_OK1683816_PK1836418_1_SC30MCPB_20211026_112824_CH_CV_SLC.zip");

    private final static Path eodmsQP_SLCZip = Path.of(TestData.inputSAR +"RCM/EODMS/SLC/RCM1_OK1925486_PK1946630_1_QP8_20220103_110328_HH_VV_HV_VH_SLC.zip");

    private final static Path inputQP_SLC = Path.of(TestData.inputSAR + "RCM/OpenData/Quebec City/RCM3_OK1050546_PK1050547_1_QP8_20191229_110339_HH_VV_HV_VH_SLC");

    private final static Path inputCP_SLC = Path.of(TestData.inputSAR + "RCM/OpenData/Winnipeg/RCM1_OK1050595_PK1051816_1_3MCP24_20200219_123901_CH_CV_SLC");
    private final static Path inputCP_GCC = Path.of(TestData.inputSAR + "RCM/OpenData/Winnipeg/RCM1_OK1052791_PK1052794_1_3MCP24_20200219_123901_CH_CV_GCC");
    private final static Path inputCP_GRC = Path.of(TestData.inputSAR + "RCM/OpenData/Winnipeg/RCM1_OK1052791_PK1052795_1_3MCP24_20200219_123901_CH_CV_GRC");
    private final static Path inputCP_GRD = Path.of(TestData.inputSAR + "RCM/OpenData/Winnipeg/RCM1_OK1052791_PK1052796_1_3MCP24_20200219_123901_CH_CV_GCD");

    public TestEODMSRCMProductReader() {
        super(new RCMProductReaderPlugIn());
    }

    @Before
    public void setUp() {
        // If any of the file does not exist: the test will be ignored
        assumeTrue(eodmsGRDZip + " not found", Files.exists(eodmsGRDZip));
        assumeTrue(eodmsGRDFolder + " not found", Files.exists(eodmsGRDFolder));
        assumeTrue(eodmsGRDManifest + " not found", Files.exists(eodmsGRDManifest));

        assumeTrue(eodmsGRCFolder + " not found", Files.exists(eodmsGRCFolder));
        assumeTrue(eodmsGRCManifest + " not found", Files.exists(eodmsGRCManifest));

        //assumeTrue(eodmsScanSAR_CX_SLCZip + " not found", Files.exists(eodmsScanSAR_CX_SLCZip));
        assumeTrue(eodmsQP_SLCZip + " not found", Files.exists(eodmsQP_SLCZip));

        assumeTrue(inputQP_SLC + " not found", Files.exists(inputQP_SLC));
        assumeTrue(inputCP_SLC + " not found", Files.exists(inputCP_SLC));
        assumeTrue(inputCP_GCC + " not found", Files.exists(inputCP_GCC));
        assumeTrue(inputCP_GRC + " not found", Files.exists(inputCP_GRC));
        assumeTrue(inputCP_GRD + " not found", Files.exists(inputCP_GRD));
    }

    @Test
    public void testOpeningGRDManifest() throws Exception {
        Product prod = testReader(eodmsGRDManifest);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH", "Amplitude_HV","Intensity_HV"});
    }

    @Test
    public void testOpeningGRDFolder() throws Exception {
        Product prod = testReader(eodmsGRDFolder);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH", "Amplitude_HV","Intensity_HV"});
    }

    @Test
    public void testOpeningGRCManifest() throws Exception {
        Product prod = testReader(eodmsGRCManifest);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH", "Amplitude_HV","Intensity_HV"});
    }

    @Test
    public void testOpeningGRCFolder() throws Exception {
        Product prod = testReader(eodmsGRCFolder);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH", "Amplitude_HV","Intensity_HV"});
    }

    @Test
    public void testOpeningGRCZip() throws Exception {
        Product prod = testReader(eodmsGRCZip);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH", "Amplitude_HV","Intensity_HV"});
    }

//    @Test
//    public void testOpeningScanSAR_CX_SLCZip() throws Exception {
//        Product prod = testReader(eodmsScanSAR_CX_SLCZip);
//
//        final ProductValidator validator = new ProductValidator(prod);
//        validator.validateProduct();
//        validator.validateMetadata();
//        validator.validateBands(new String[] {"i_RCH","q_RCH","Intensity_RCH","i_RCV","q_RCV","Intensity_RCV"});
//    }

    @Test
    public void testOpeningQP_SLCZip() throws Exception {
        Product prod = testReader(eodmsQP_SLCZip);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH","q_HH","Intensity_HH", "i_HV","q_HV","Intensity_HV","i_VV","q_VV","Intensity_VV", "i_VH","q_VH","Intensity_VH"});
    }

    @Test
    public void testOpeningQP_SLC() throws Exception {
        Product prod = testReader(inputQP_SLC);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH","q_HH","Intensity_HH", "i_HV","q_HV","Intensity_HV","i_VV","q_VV","Intensity_VV", "i_VH","q_VH","Intensity_VH"});
    }

    @Test
    public void testOpeningCP_SLC() throws Exception {
        Product prod = testReader(inputCP_SLC);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_RCH","q_RCH","Intensity_RCH","i_RCV","q_RCV","Intensity_RCV"});
    }

    @Test
    public void testOpeningCP_GCC() throws Exception {
        Product prod = testReader(inputCP_GCC);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_RCH","Intensity_RCH","Amplitude_RCV","Intensity_RCV"});
    }

    @Test
    @STTM("SNAP-3547")
    public void testOpeningCP_GRC() throws Exception {
        Product prod = testReader(inputCP_GRC);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_RCH","q_RCH","Intensity_RCH","i_RCV","q_RCV","Intensity_RCV"});

        MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(prod);
        String mode = absRoot.getAttributeString(AbstractMetadata.ACQUISITION_MODE);
        assertEquals("Stripmap", mode);
    }

    @Test
    public void testOpeningCP_GRD() throws Exception {
        Product prod = testReader(inputCP_GRD);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_RCH","Intensity_RCH", "Amplitude_RCV","Intensity_RCV"});
    }
}
