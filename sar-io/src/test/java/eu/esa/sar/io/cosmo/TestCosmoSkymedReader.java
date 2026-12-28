/*
 * Copyright (C) 2023 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.io.cosmo;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.SARTests;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.Stx;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.gpf.TestProcessor;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Test;
import org.junit.After;

import java.io.File;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Test Product Reader.
 *
 * @author lveci
 */
public class TestCosmoSkymedReader extends ReaderTest {

    public final static File inputSCS_H5 = new File(TestData.inputSAR + "Cosmo/level1B/hdf5/EL20100624_102783_1129476.6.2/CSKS2_SCS_B_S2_01_VV_RA_SF_20100623045532_20100623045540.h5");
    public final static File inputDGM_H5 = new File(TestData.inputSAR + "Cosmo/level1B/hdf5/EL20141029_928699_3776081.6.2/CSKS4_DGM_B_WR_03_VV_RA_SF_20141001061215_20141001061230.h5");

    public final static File inputSM_SCS_H5 = new File(TestData.inputSAR + "Cosmo/STRIPMAP/HH_Level_1A_hdf5/CSG_SSAR1_SCS_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.h5");
    public final static File inputSM_DGM_H5 = new File(TestData.inputSAR + "Cosmo/STRIPMAP/HH_Level_1B_hdf5/CSG_SSAR1_DGM_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.h5");

    public final static File inputSC_SCS_H5 = new File(TestData.inputSAR + "Cosmo/SCANSAR-1/HH_Level_1A_hdf5/CSG_SSAR1_SCS_B_0101_SC1_001_HH_RA_F_20200923102555_20200923102610_1_F_41N_Z18_N00.h5");
    public final static File inputSC_DGM_H5 = new File(TestData.inputSAR + "Cosmo/SCANSAR-1/HH_Level_1B_hdf5/CSG_SSAR1_DGM_B_0301_SC1_001_HH_RA_F_20200923102555_20200923102610_1_F_41N_Z18_N00.h5");

    public final static File inputNG_DGM_H5 = new File(TestData.inputSAR + "Cosmo/NG/DGM_B_hdf5_HH/CSG_SSAR2_DGM_B_0401_SC2_003_HH_RA_F_20220822043643_20220822043712_1_F_53N_Z33_N00.h5");
    public final static File inputNG_SCS_H5 = new File(TestData.inputSAR + "Cosmo/NG/SCS_B_hdf5_HH/CSG_SSAR2_SCS_B_0101_QPS_012_HH_RD_F_20220926171205_20220926171211_1_F_53N_Z33_N00.h5");

    public final static String inputCosmo = SARTests.inputPathProperty + "SAR/Cosmo/";
    public final static File[] rootPathsCosmoSkymed = SARTests.loadFilePath(inputCosmo);

    private String[] exceptionExemptions = {"not supported"};

    @Before
    public void setUp() {
        // If the file does not exist: the test will be ignored
        assumeTrue(inputSCS_H5 + " not found", TestData.checkAvailable(inputSCS_H5));
        assumeTrue(inputDGM_H5 + " not found", TestData.checkAvailable(inputDGM_H5));

        assumeTrue(inputSM_SCS_H5 + " not found", TestData.checkAvailable(inputSM_SCS_H5));
        assumeTrue(inputSM_DGM_H5 + " not found", TestData.checkAvailable(inputSM_DGM_H5));

        assumeTrue(inputSC_SCS_H5 + " not found", TestData.checkAvailable(inputSC_SCS_H5));
        assumeTrue(inputSC_DGM_H5 + " not found", TestData.checkAvailable(inputSC_DGM_H5));
    }

    public TestCosmoSkymedReader() {
        super(new CosmoSkymedReaderPlugIn());
    }

    @Test
    public void testOpeningSCS_H5() throws Exception {
        Product prod = testReader(inputSCS_H5.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_VV","q_VV","Intensity_VV"});
        validator.validateBandData();
        validateBandStats(prod, "i_VV", "q_VV");
    }

    @Test
    public void testOpeningDGM_H5() throws Exception {
        Product prod = testReader(inputDGM_H5.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_VV","Intensity_VV"});
        validator.validateBandData();
        validateBandStats(prod, "Amplitude_VV");
    }


    @Test
    public void testOpeningSM_SCS_H5() throws Exception {
        Product prod = testReader(inputSM_SCS_H5.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH","q_HH","Intensity_HH"});
        validator.validateBandData();
        validateBandStats(prod, "i_HH", "q_HH");
    }

    @Test
    public void testOpeningSM_DGM_H5() throws Exception {
        Product prod = testReader(inputSM_DGM_H5.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH"});
        validator.validateBandData();
        validateBandStats(prod, "Amplitude_HH");
    }

    @Test
    public void testOpeningSC_SCS_H5() throws Exception {
        Product prod = testReader(inputSC_SCS_H5.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH","q_HH","Intensity_HH"});
        validator.validateBandData();
        validateBandStats(prod, "i_HH", "q_HH");
    }

    @Test
    public void testOpeningSC_DGM_H5() throws Exception {
        Product prod = testReader(inputSC_DGM_H5.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH"});
        validator.validateBandData();
        validateBandStats(prod, "Amplitude_HH");
    }


    // NG
    @Test
    public void testOpeningNG_DGM_H5() throws Exception {
        assumeTrue(TestData.checkAvailable(inputNG_DGM_H5));
        Product prod = testReader(inputNG_DGM_H5.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH"});
        validator.validateBandData();
        validateBandStats(prod, "Amplitude_HH");
    }

    @Test
    public void testOpeningNG_SCS_H5() throws Exception {
        assumeTrue(TestData.checkAvailable(inputNG_SCS_H5));
        Product prod = testReader(inputNG_SCS_H5.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH","q_HH","Intensity_HH"});
        validator.validateBandData();
        validateBandStats(prod, "i_HH", "q_HH");
    }

    /** SCS (slant range) and DGM (ground range on the ellipsoid), CSK and CSG, are not DEM terrain corrected. */
    @Test
    @STTM("SNAP-4380")
    public void testSCSAndDGMAreNotFlaggedTerrainCorrected() throws Exception {
        for (File file : new File[]{inputSCS_H5, inputDGM_H5, inputSM_SCS_H5, inputSM_DGM_H5}) {
            final Product prod = testReader(file.toPath());
            assertEquals(file.getName(), 0,
                    AbstractMetadata.getAbstractedMetadata(prod).getAttributeInt(AbstractMetadata.is_terrain_corrected));
        }
    }

    /**
     * Asserts that each named band has its default Stx populated from the NetCDF
     * "Image Min" / "Image Max" attributes (or their indexed / underscore variants).
     * Regression guard for CosmoSkymedNetCDFReader.applyImageStats — without that fix,
     * NG-generation complex products would leave Stx unset because they use
     * "Image_Min.1"/"Image_Min.2" rather than plain "Image Min".
     */
    private static void validateBandStats(final Product prod, final String... bandNames) {
        for (final String bandName : bandNames) {
            final Band band = prod.getBand(bandName);
            assertNotNull("Band " + bandName + " not found", band);
            assertTrue("Band " + bandName + " has no Stx set (Image Min/Max attributes were not applied)",
                    band.isStxSet());
            final Stx stx = band.getStx();
            final double min = stx.getMinimum();
            final double max = stx.getMaximum();
            assertTrue("Band " + bandName + " has invalid Stx range [" + min + ", " + max + "]",
                    Double.isFinite(min) && Double.isFinite(max) && min <= max);
        }
    }

    /**
     * Open all files in a folder recursively
     *
     * @throws Exception anything
     */
    @Test
    public void testOpenAll() throws Exception {
        TestProcessor testProcessor = SARTests.createTestProcessor();
        testProcessor.recurseReadFolder(this, rootPathsCosmoSkymed, readerPlugIn, reader, null, exceptionExemptions);
    }

    /** Disposes every product read with testReader, also when a test fails. */
    @After
    public void tearDown() throws IOException {
        close();
    }
}
