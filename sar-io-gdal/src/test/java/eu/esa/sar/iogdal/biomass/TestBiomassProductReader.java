/*
 * Copyright (C) 2025 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.iogdal.biomass;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.Product;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Test;

import java.io.File;

import static org.junit.Assume.assumeTrue;

/**
 * Test Product Reader.
 *
 * @author lveci
 */
public class TestBiomassProductReader extends ReaderTest {

    private static String pathPrefix = TestData.inputSAR;
    // operational products (2025-06-06, frame 308); the 2017 pre-launch simulations were removed from the test tree
    public final static File input_L1B_DGM = new File(pathPrefix+"BIOMASS/BIO_S1_DGM__1S_20250606T095637_20250606T095658_C_G___M___C___T____F308_01_DEFQS6/bio_s1_dgm__1s_20250606t095637_20250606t095658_c_g___m___c___t____f308_01_defqs6.xml");

    public final static File input_L1B_DGM_ZIP = new File(pathPrefix+"BIOMASS/BIO_S1_DGM__1S_20250606T095637_20250606T095658_C_G___M___C___T____F308_01_DEFQS6.ZIP");
    public final static File input_L1B_DGM_Folder = new File(pathPrefix+"BIOMASS/BIO_S1_DGM__1S_20250606T095637_20250606T095658_C_G___M___C___T____F308_01_DEFQS6");

    public final static File input_L1A_SCS = new File(pathPrefix+"BIOMASS/BIO_S1_SCS__1S_20250606T095637_20250606T095658_C_G___M___C___T____F308_01_DEFQRD.ZIP");

    public final static File input_L1C_STA = new File(pathPrefix+"BIOMASS/BIO_S1_STA__1S_20250606T095637_20250606T095658_C_G___M___C___T____F308_01_DEMUEF/bio_s1_sta__1s_20250606t095637_20250606t095658_c_g___m___c___t____f308_01_demuef.xml");

    final static ProductValidator.Options productOptions = new ProductValidator.Options();

    @Before
    public void setUp() {
        // If the file does not exist: the test will be ignored
        assumeTrue(input_L1B_DGM + " not found", TestData.checkAvailable(input_L1B_DGM));
        assumeTrue(input_L1B_DGM_ZIP + " not found", TestData.checkAvailable(input_L1B_DGM_ZIP));
        assumeTrue(input_L1A_SCS + " not found", TestData.checkAvailable(input_L1A_SCS));
    }

    public TestBiomassProductReader() {
        super(new BiomassProductReaderPlugIn());
    }


    @Test
    public void testOpeningFileDGM() throws Exception {
        try(Product prod = testReader(input_L1B_DGM.toPath())) {

            final ProductValidator validator = new ProductValidator(prod, productOptions);
            validator.validateProduct();
            validator.validateMetadata();
            validator.validateBands(new String[]{"Amplitude_HH", "Intensity_HH", "Amplitude_HV", "Intensity_HV", "Amplitude_VH", "Intensity_VH", "Amplitude_VV", "Intensity_VV"});
            validator.validateBandData();
            assertDopplerCentroidInHz(prod);
        }
    }

    @Test
    public void testOpeningZipDGM() throws Exception {
        try(Product prod = testReader(input_L1B_DGM_ZIP.toPath())) {

            final ProductValidator validator = new ProductValidator(prod);
            validator.validateProduct();
            validator.validateMetadata();
            validator.validateBands(new String[]{"Amplitude_HH", "Intensity_HH", "Amplitude_HV", "Intensity_HV", "Amplitude_VH", "Intensity_VH", "Amplitude_VV", "Intensity_VV"});
            validator.validateBandData();
            assertDopplerCentroidInHz(prod);
        }
    }

    @Test
    public void testOpeningFolderDGM() throws Exception {
        try(Product prod = testReader(input_L1B_DGM_Folder.toPath())) {

            final ProductValidator validator = new ProductValidator(prod);
            validator.validateProduct();
            validator.validateMetadata();
            validator.validateBands(new String[]{"Amplitude_HH", "Intensity_HH", "Amplitude_HV", "Intensity_HV", "Amplitude_VH", "Intensity_VH", "Amplitude_VV", "Intensity_VV"});
            validator.validateBandData();
            assertDopplerCentroidInHz(prod);
        }
    }

    @Test
    public void testOpeningFile_L1A_SCS() throws Exception {
        try(Product prod = testReader(input_L1A_SCS.toPath())) {

            final ProductValidator validator = new ProductValidator(prod, productOptions);
            validator.validateProduct();
            validator.validateMetadata();
            validator.validateBands(new String[]{"Amplitude_HH", "Phase_HH", "i_HH", "q_HH", "Intensity_HH", "Amplitude_HV", "Phase_HV", "i_HV", "q_HV", "Intensity_HV", "Amplitude_VH", "Phase_VH", "i_VH", "q_VH", "Intensity_VH", "Amplitude_VV", "Phase_VV", "i_VV", "q_VV", "Intensity_VV"});
            validator.validateBandData();
            assertDopplerCentroidInHz(prod);
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void testOpeningFile_L1C_STA() throws Exception {
        try(Product prod = testReader(input_L1C_STA.toPath())) {

            final ProductValidator validator = new ProductValidator(prod, productOptions);
            validator.validateProduct();
            validator.validateMetadata();
            validator.validateBands(new String[]{"Amplitude_HH", "Phase_HH", "i_HH", "q_HH", "Intensity_HH", "Amplitude_VV", "Phase_VV", "i_VV", "q_VV", "Intensity_VV", "Amplitude_XX", "Phase_XX", "i_XX", "q_XX", "Intensity_XX"});
            validator.validateBandData();
            assertDopplerCentroidInHz(prod);
        }
    }

    /**
     * The Doppler centroid is in Hz, within +-PRF/2 (a few kHz at most): the SRGR time-to-metres scaling was once
     * applied to it, turning ~0.05 Hz into ~7.6 MHz.
     */
    private static void assertDopplerCentroidInHz(final Product prod) {
        final org.esa.snap.core.datamodel.MetadataElement abs =
                org.esa.snap.engine_utilities.datamodel.AbstractMetadata.getAbstractedMetadata(prod);
        final org.esa.snap.core.datamodel.MetadataElement dop =
                abs.getElement(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.dop_coefficients);
        org.junit.Assert.assertNotNull("no Doppler centroid coefficients", dop);
        int checked = 0;
        for (org.esa.snap.core.datamodel.MetadataElement list : dop.getElements()) {
            final org.esa.snap.core.datamodel.MetadataElement c0 =
                    list.getElement(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.coefficient + ".1");
            if (c0 != null) {
                final double hz = c0.getAttributeDouble(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.dop_coef);
                org.junit.Assert.assertTrue("Doppler centroid " + hz + " Hz", Math.abs(hz) < 5000);
                checked++;
            }
        }
        org.junit.Assert.assertTrue("no Doppler centroid estimate", checked > 0);
    }
}
