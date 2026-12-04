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

import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.TestData;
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
public class TestRCMProductReader extends ReaderTest {

    private final static Path inputGRDZip = Path.of(TestData.inputSAR +"RCM/QP/RCM1_OK21594_PK225278_4_QP15_20110624_225945_HH_VV_HV_VH_GRD.zip");
    private final static Path inputGRDFolder = Path.of(TestData.inputSAR +"RCM/QP/RCM1_OK21594_PK225278_4_QP15_20110624_225945_HH_VV_HV_VH_GRD");
    private final static Path inputGRDManifest = Path.of(TestData.inputSAR +"RCM/QP/RCM1_OK21594_PK225278_4_QP15_20110624_225945_HH_VV_HV_VH_GRD/manifest.safe");

    private final static Path inputGRCFolder = Path.of(TestData.inputSAR +"RCM/QP/RCM1_OK21594_PK225278_6_QP15_20110624_225945_HH_VV_HV_VH_GRC");
    private final static Path inputGRCManifest = Path.of(TestData.inputSAR +"RCM/QP/RCM1_OK21594_PK225278_6_QP15_20110624_225945_HH_VV_HV_VH_GRC/manifest.safe");

    //private final static Path inputSLCZip = Path.of(TestData.inputSAR +"RCM/QP/RCM1_OK77686_PK688502_2_3M26_20130822_020936_HH_SLC.zip");
    private final static Path inputSLCFolder = Path.of(TestData.inputSAR +"RCM/QP/RCM1_OK21594_PK225278_2_QP15_20110624_225945_HH_VV_HV_VH_SLC");
    private final static Path inputSLCManifest = Path.of(TestData.inputSAR +"RCM/QP/RCM1_OK21594_PK225278_2_QP15_20110624_225945_HH_VV_HV_VH_SLC/manifest.safe");

    private final static Path inputCPSLC = Path.of(TestData.inputSAR +"RCM/CP/RCM1_OK21594_PK225278_2_16MCP9_20110624_225945_CH_CV_SLC");
    private final static Path inputCPGRC = Path.of(TestData.inputSAR +"RCM/CP/RCM1_OK21594_PK225278_6_16MCP9_20110624_225945_CH_CV_GRC");
    private final static Path inputCPGRD = Path.of(TestData.inputSAR +"RCM/CP/RCM1_OK21594_PK225278_4_16MCP9_20110624_225945_CH_CV_GRD");
    private final static Path inputCPGRCZip = Path.of(TestData.inputSAR +"RCM/CP/RCM1_OK21594_PK225278_6_16MCP9_20110624_225945_CH_CV_GRC.zip");

    public TestRCMProductReader() {
        super(new RCMProductReaderPlugIn());
    }

    @Before
    public void setUp() {
        // If any of the file does not exist: the test will be ignored
        assumeTrue(inputGRDZip + " not found", Files.exists(inputGRDZip));
        assumeTrue(inputGRDFolder + " not found", Files.exists(inputGRDFolder));
        assumeTrue(inputGRDManifest + " not found", Files.exists(inputGRDManifest));

        assumeTrue(inputGRCFolder + " not found", Files.exists(inputGRCFolder));
        assumeTrue(inputGRCManifest + " not found", Files.exists(inputGRCManifest));

        assumeTrue(inputSLCFolder + " not found", Files.exists(inputSLCFolder));
        assumeTrue(inputSLCManifest + " not found", Files.exists(inputSLCManifest));

        assumeTrue(inputCPSLC + " not found", Files.exists(inputCPSLC));
        assumeTrue(inputCPGRC + " not found", Files.exists(inputCPGRC));
        assumeTrue(inputCPGRD + " not found", Files.exists(inputCPGRD));
        assumeTrue(inputCPGRCZip + " not found", Files.exists(inputCPGRCZip));
    }

    @Test
    public void testOpeningGRDManifest() throws Exception {
        Product prod = testReader(inputGRDManifest);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH", "Amplitude_HV","Intensity_HV","Amplitude_VV","Intensity_VV", "Amplitude_VH","Intensity_VH"});
    }

    @Test
    public void testOpeningGRDFolder() throws Exception {
        Product prod = testReader(inputGRDFolder);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH", "Amplitude_HV","Intensity_HV","Amplitude_VV","Intensity_VV", "Amplitude_VH","Intensity_VH"});
    }

    @Test
    public void testOpeningGRCManifest() throws Exception {
        Product prod = testReader(inputGRCManifest);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH","q_HH","Intensity_HH", "i_HV","q_HV","Intensity_HV","i_VV","q_VV","Intensity_VV", "i_VH","q_VH","Intensity_VH"});
    }

    @Test
    public void testOpeningGRCFolder() throws Exception {
        Product prod = testReader(inputGRCFolder);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH","q_HH","Intensity_HH", "i_HV","q_HV","Intensity_HV","i_VV","q_VV","Intensity_VV", "i_VH","q_VH","Intensity_VH"});
    }

    @Test
    public void testOpeningSLCManifest() throws Exception {
        Product prod = testReader(inputSLCManifest);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH","q_HH","Intensity_HH", "i_HV","q_HV","Intensity_HV","i_VV","q_VV","Intensity_VV", "i_VH","q_VH","Intensity_VH"});
    }

    @Test
    public void testOpeningSLCFolder() throws Exception {
        Product prod = testReader(inputSLCFolder);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH","q_HH","Intensity_HH", "i_HV","q_HV","Intensity_HV","i_VV","q_VV","Intensity_VV", "i_VH","q_VH","Intensity_VH"});
    }

    @Test
    public void testOpeningCPSLC() throws Exception {
        Product prod = testReader(inputCPSLC);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_RCH","q_RCH","Intensity_RCH", "i_RCV","q_RCV","Intensity_RCV"});
    }

    @Test
    public void testOpeningCPGRC() throws Exception {
        Product prod = testReader(inputCPGRC);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_RCH","q_RCH","Intensity_RCH", "i_RCV","q_RCV","Intensity_RCV"});
    }

    @Test
    public void testOpeningCPGRD() throws Exception {
        Product prod = testReader(inputCPGRD);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_RCH","Intensity_RCH", "Amplitude_RCV","Intensity_RCV"});
    }
}
