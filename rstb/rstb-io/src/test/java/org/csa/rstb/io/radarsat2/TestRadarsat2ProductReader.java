/*
 * Copyright (C) 2024 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package org.csa.rstb.io.radarsat2;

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
public class TestRadarsat2ProductReader extends ReaderTest {

    private static final File folderSLC = new File(TestData.inputSAR +"RS2/RS2_OK76385_PK678063_DK606752_FQ2_20080415_143807_HH_VV_HV_VH_SLC");
    private static final File metadataSLC = new File(TestData.inputSAR +"RS2/RS2_OK76385_PK678063_DK606752_FQ2_20080415_143807_HH_VV_HV_VH_SLC/product.xml");
    private static final File slc2 = new File(TestData.inputSAR +"RS2/RS2_OK2084_PK24911_DK25857_FQ14_20080802_225909_HH_VV_HV_VH_SLC/product.xml");
    private static final File inputRS2_SQuadFile = TestData.inputRS2_SQuad;

    // The slow SGX/SGF zip products are covered by TestRadarsat2ProductReaderLongTest
    private static final File zipDP_SSG = new File(TestData.inputSAR +"RS2/RS2_OK76397_PK678155_DK606835_S7_20081111_141314_HH_HV_SSG.zip");

    private final static ProductValidator.Expected expectedSLC = new ProductValidator.Expected();

    @Before
    public void setUp() {
        // If any of the file does not exist: the test will be ignored
        assumeTrue(inputRS2_SQuadFile + " not found", TestData.checkAvailable(inputRS2_SQuadFile));
        assumeTrue(folderSLC + " not found", TestData.checkAvailable(folderSLC));
        assumeTrue(metadataSLC + " not found", TestData.checkAvailable(metadataSLC));
        assumeTrue(slc2 + " not found", TestData.checkAvailable(slc2));
        assumeTrue(zipDP_SSG + " not found", TestData.checkAvailable(zipDP_SSG));

        expectedSLC.isSAR = true;
        expectedSLC.isComplex = true;
        expectedSLC.productType = "SLC";
    }

    public TestRadarsat2ProductReader() {
        super(new Radarsat2ProductReaderPlugIn());
    }

    @Test
    public void testOpeningFolder() throws Exception {
        Product prod = testReader(folderSLC.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.setExpected(expectedSLC);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {
                "i_HH","q_HH","Intensity_HH",
                "i_HV","q_HV","Intensity_HV",
                "i_VV","q_VV","Intensity_VV",
                "i_VH","q_VH","Intensity_VH"});
    }

    @Test
    public void testOpeningMetadataFile() throws Exception {
        Product prod = testReader(metadataSLC.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.setExpected(expectedSLC);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {
                "i_HH","q_HH","Intensity_HH",
                "i_HV","q_HV","Intensity_HV",
                "i_VV","q_VV","Intensity_VV",
                "i_VH","q_VH","Intensity_VH"});
    }

    @Test
    public void testOpeningQP() throws Exception {
        Product prod = testReader(inputRS2_SQuadFile.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.setExpected(expectedSLC);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {
                "i_HH","q_HH","Intensity_HH",
                "i_HV","q_HV","Intensity_HV",
                "i_VV","q_VV","Intensity_VV",
                "i_VH","q_VH","Intensity_VH"});
    }

    @Test
    public void testOpeningSLC2() throws Exception {
        Product prod = testReader(slc2.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.setExpected(expectedSLC);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {
                "i_HH","q_HH","Intensity_HH",
                "i_HV","q_HV","Intensity_HV",
                "i_VV","q_VV","Intensity_VV",
                "i_VH","q_VH","Intensity_VH"});
    }

    @Test
    public void testOpeningDP_SSGZip() throws Exception {
        Product prod = testReader(zipDP_SSG.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {
                "Amplitude_HH","Intensity_HH",
                "Amplitude_HV","Intensity_HV"});
    }

    @Test
    @STTM("SNAP-4380")
    public void testSSGWithFineDEMIsFlaggedTerrainCorrected() throws Exception {
        // mapProjection/elevationCorrection is "Fine DEM" in this SSG
        final Product prod = testReader(zipDP_SSG.toPath());
        assertEquals(1, AbstractMetadata.getAbstractedMetadata(prod).getAttributeInt(AbstractMetadata.is_terrain_corrected));
    }

    @Test
    @STTM("SNAP-4380")
    public void testSLCIsNotFlaggedTerrainCorrected() throws Exception {
        final Product prod = testReader(metadataSLC.toPath());
        assertEquals(0, AbstractMetadata.getAbstractedMetadata(prod).getAttributeInt(AbstractMetadata.is_terrain_corrected));
    }

    @Test
    @STTM("SNAP-4380")
    public void testSSGIsMapProjected() throws Exception {
        final Product prod = testReader(zipDP_SSG.toPath());
        assertEquals("UTM Zone 10 N / WGS 1984",
                AbstractMetadata.getAbstractedMetadata(prod).getAttributeString(AbstractMetadata.map_projection));
        assertTrue(InputProductValidator.isMapProjected(prod));
    }

    @Test
    @STTM("SNAP-4380")
    public void testSLCIsNotMapProjected() throws Exception {
        final Product prod = testReader(metadataSLC.toPath());
        assertFalse(InputProductValidator.isMapProjected(prod));
    }

    /** Disposes every product read with testReader, also when a test fails. */
    @After
    public void tearDown() throws IOException {
        close();
    }
}
