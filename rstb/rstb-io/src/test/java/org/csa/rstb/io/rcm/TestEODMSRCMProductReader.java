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
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.gpf.InputProductValidator;
import org.junit.Before;
import org.junit.Test;
import org.junit.After;

import java.io.File;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Test Product Reader.
 *
 * @author lveci
 */
public class TestEODMSRCMProductReader extends ReaderTest {

    private final static File eodmsGRDZip = new File(TestData.inputSAR +"RCM/EODMS/GRD/RCM1_OK1024567_PK1025865_1_SC50MA_20191205_225938_HH_HV_GRD.zip");
    private final static File eodmsGRDFolder = new File(TestData.inputSAR +"RCM/EODMS/GRD/RCM1_OK1024567_PK1025865_1_SC50MA_20191205_225938_HH_HV_GRD");
    private final static File eodmsGRDManifest = new File(TestData.inputSAR +"RCM/EODMS/GRD/RCM1_OK1024567_PK1025865_1_SC50MA_20191205_225938_HH_HV_GRD/manifest.safe");

    private final static File eodmsGCDZip = new File(TestData.inputSAR +"RCM/EODMS/GCD/RCM2_OK1028884_PK1029284_2_16M12_20191214_111155_HH_HV_GCD.zip");
    private final static File eodmsGCDFolder = new File(TestData.inputSAR +"RCM/EODMS/GCD/RCM2_OK1028884_PK1029284_2_16M12_20191214_111155_HH_HV_GCD");
    private final static File eodmsGCDManifest = new File(TestData.inputSAR +"RCM/EODMS/GCD/RCM2_OK1028884_PK1029284_2_16M12_20191214_111155_HH_HV_GCD/manifest.safe");

    // The slow SLC/GCC/GRC products are covered by TestEODMSRCMProductReaderLongTest
    private final static File inputQP_SLC = new File(TestData.inputSAR + "RCM/OpenData/Quebec City/RCM3_OK1050546_PK1050547_1_QP8_20191229_110339_HH_VV_HV_VH_SLC");

    private final static File inputCP_GCD = new File(TestData.inputSAR + "RCM/OpenData/Winnipeg/RCM1_OK1052791_PK1052796_1_3MCP24_20200219_123901_CH_CV_GCD");

    public TestEODMSRCMProductReader() {
        super(new RCMProductReaderPlugIn());
    }

    @Before
    public void setUp() {
        // If any of the file does not exist: the test will be ignored
        assumeTrue(eodmsGRDZip + " not found", TestData.checkAvailable(eodmsGRDZip));
        assumeTrue(eodmsGRDFolder + " not found", TestData.checkAvailable(eodmsGRDFolder));
        assumeTrue(eodmsGRDManifest + " not found", TestData.checkAvailable(eodmsGRDManifest));

        assumeTrue(eodmsGCDFolder + " not found", TestData.checkAvailable(eodmsGCDFolder));
        assumeTrue(eodmsGCDManifest + " not found", TestData.checkAvailable(eodmsGCDManifest));
        assumeTrue(eodmsGCDZip + " not found", TestData.checkAvailable(eodmsGCDZip));

        assumeTrue(inputQP_SLC + " not found", TestData.checkAvailable(inputQP_SLC));
        assumeTrue(inputCP_GCD + " not found", TestData.checkAvailable(inputCP_GCD));
    }

    @Test
    public void testOpeningGRDManifest() throws Exception {
        Product prod = testReader(eodmsGRDManifest.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH", "Amplitude_HV","Intensity_HV"});
    }

    @Test
    public void testOpeningGRDFolder() throws Exception {
        Product prod = testReader(eodmsGRDFolder.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH", "Amplitude_HV","Intensity_HV"});
    }

    @Test
    public void testOpeningGCDManifest() throws Exception {
        Product prod = testReader(eodmsGCDManifest.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH", "Amplitude_HV","Intensity_HV"});
    }

    @Test
    public void testOpeningGCDFolder() throws Exception {
        Product prod = testReader(eodmsGCDFolder.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH", "Amplitude_HV","Intensity_HV"});
    }

    @Test
    public void testOpeningGCDZip() throws Exception {
        Product prod = testReader(eodmsGCDZip.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH", "Amplitude_HV","Intensity_HV"});
    }

    @Test
    public void testOpeningQP_SLC() throws Exception {
        Product prod = testReader(inputQP_SLC.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH","q_HH","Intensity_HH", "i_HV","q_HV","Intensity_HV","i_VV","q_VV","Intensity_VV", "i_VH","q_VH","Intensity_VH"});
    }

    @Test
    public void testOpeningCP_GCD() throws Exception {
        Product prod = testReader(inputCP_GCD.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_RCH","Intensity_RCH", "Amplitude_RCV","Intensity_RCV"});
    }

    @Test
    @STTM("SNAP-4380")
    public void testGCDWithCoarseDEMIsFlaggedTerrainCorrected() throws Exception {
        // mapProjection/elevationCorrection is "Coarse DEM" in this GCD
        final Product prod = testReader(inputCP_GCD.toPath());
        assertEquals(1, AbstractMetadata.getAbstractedMetadata(prod).getAttributeInt(AbstractMetadata.is_terrain_corrected));
    }

    @Test
    @STTM("SNAP-4380")
    public void testGCDWithBaseElevationIsNotFlaggedTerrainCorrected() throws Exception {
        // mapProjection/elevationCorrection is "Base" in this GCD: geocoded at a single base elevation
        final Product prod = testReader(eodmsGCDManifest.toPath());
        assertEquals(0, AbstractMetadata.getAbstractedMetadata(prod).getAttributeInt(AbstractMetadata.is_terrain_corrected));
    }

    @Test
    @STTM("SNAP-4380")
    public void testGRDIsNotFlaggedTerrainCorrected() throws Exception {
        final Product prod = testReader(eodmsGRDManifest.toPath());
        assertEquals(0, AbstractMetadata.getAbstractedMetadata(prod).getAttributeInt(AbstractMetadata.is_terrain_corrected));
    }

    @Test
    @STTM("SNAP-4380")
    public void testGCDWithBaseElevationIsMapProjected() throws Exception {
        // geocoded at a single base elevation, on an LCC map grid with a tie-point geo-coding
        final Product prod = testReader(eodmsGCDManifest.toPath());
        assertEquals("LCC / WGS 1984",
                AbstractMetadata.getAbstractedMetadata(prod).getAttributeString(AbstractMetadata.map_projection));
        assertTrue(InputProductValidator.isMapProjected(prod));
    }

    @Test
    @STTM("SNAP-4380")
    public void testGCDWithCoarseDEMIsMapProjected() throws Exception {
        final Product prod = testReader(inputCP_GCD.toPath());
        assertEquals("UTM Zone 14 N / WGS 1984",
                AbstractMetadata.getAbstractedMetadata(prod).getAttributeString(AbstractMetadata.map_projection));
        assertTrue(InputProductValidator.isMapProjected(prod));
    }

    @Test
    @STTM("SNAP-4380")
    public void testGRDIsNotMapProjected() throws Exception {
        final Product prod = testReader(eodmsGRDManifest.toPath());
        assertFalse(InputProductValidator.isMapProjected(prod));
    }

    /** Disposes every product read with testReader, also when a test fails. */
    @After
    public void tearDown() throws IOException {
        close();
    }
}
