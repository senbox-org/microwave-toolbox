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
package eu.esa.sar.io.nisar;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.SARTests;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.Product;
import org.junit.Before;
import org.junit.Test;

import java.io.File;

import static org.junit.Assume.assumeTrue;

/**
 * Test Product Reader.
 *
 * @author lveci
 */
public class TestNISARReader extends ReaderTest {

    public final static File input_L1_RIFG_H5 = new File(TestData.inputSAR + "NISAR/NISAR_L1_PR_RIFG_035_056_A_045_036_7700_SH_20261109T020117_20261109T020123_20261121T020117_20261121T020124_P05036_N_P_J_001.h5");
    public final static File input_L1_ROFF_H5 = new File(TestData.inputSAR + "NISAR/NISAR_L1_PR_ROFF_033_044_D_123_036_4000_SH_20261015T064628_20261015T064656_20261120T064629_20261120T064650_P05036_N_P_J_001.h5");
    public final static File input_L1_RUNW_H5 = new File(TestData.inputSAR + "NISAR/NISAR_L1_PR_RUNW_035_056_A_045_036_7700_SH_20261109T020117_20261109T020123_20261121T020117_20261121T020124_P05036_N_P_J_001.h5");
    public final static File input_L1_RSLC_H5 = new File(TestData.inputSAR + "NISAR/NISAR_L1_PR_RSLC_036_079_D_076_0005_NASV_A_20261122T163605_20261122T163610_P05036_N_P_J_001.h5");

    // current operational products (ASF, 2026-11); the 2024 pre-launch GCOV/GSLC samples were HDF5 superblock v3, which NetCDF-Java cannot open
    public final static File input_L2_GCOV_H5 = new File(TestData.inputSAR + "NISAR/NISAR_L2_PR_GCOV_036_066_A_004_2005_DHDH_A_20261121T181649_20261121T181653_P05036_N_P_J_001.h5");
    public final static File input_L2_GSLC_H5 = new File(TestData.inputSAR + "NISAR/NISAR_L2_PR_GSLC_036_034_A_019_4005_DHDH_A_20261119T130824_20261119T130859_P05036_N_F_J_001.h5");
    public final static File input_L2_GOFF_H5 = new File(TestData.inputSAR + "NISAR/NISAR_L2_UR_GOFF_033_004_A_016_035_4000_SH_20261012T111038_20261012T111044_20261105T111039_20261105T111045_P05023_F_P_J_001.h5");
    public final static File input_L2_GUNW_H5 = new File(TestData.inputSAR + "NISAR/NISAR_L2_PR_GUNW_035_064_D_097_036_4000_SH_20261109T154941_20261109T154944_20261121T154941_20261121T154944_P05036_N_P_J_001.h5");

    /** Operational SME2: the plug-in claims it, but its layout is not read yet (see TestNisarCurrentProducts). */
    public final static File input_L3_SME2_H5 = new File(TestData.inputSAR + "NISAR/NISAR_L3_PR_SME2_033_137_D_116_0005_NASV_A_20261021T173144_20261021T173203_P05023_N_P_J_001.h5");

    public final static String inputNISAR = SARTests.inputPathProperty + "SAR/NISAR/";
    public final static File[] rootPathNISAR = SARTests.loadFilePath(inputNISAR);

    @Before
    public void setUp() {
        // If the file does not exist: the test will be ignored
        assumeTrue(input_L1_RIFG_H5 + " not found", TestData.checkAvailable(input_L1_RIFG_H5));
        assumeTrue(input_L1_ROFF_H5 + " not found", TestData.checkAvailable(input_L1_ROFF_H5));
        assumeTrue(input_L1_RUNW_H5 + " not found", TestData.checkAvailable(input_L1_RUNW_H5));

        assumeTrue(input_L2_GOFF_H5 + " not found", TestData.checkAvailable(input_L2_GOFF_H5));
        assumeTrue(input_L2_GUNW_H5 + " not found", TestData.checkAvailable(input_L2_GUNW_H5));

    }

    public TestNISARReader() {
        super(new NisarProductReaderPlugIn());
    }

    @Test
    public void testOpening_L1_RIFG_H5() throws Exception {
        Product prod = testReader(input_L1_RIFG_H5.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"digitalElevationModel", "digitalElevationModel_pixelOffsets", "i_ifg_HH", "q_ifg_HH", "Intensity_ifg_HH", "Phase_HH", "coherenceMagnitude_HH", "alongTrackOffset_HH", "slantRangeOffset_HH", "correlationSurfacePeak_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpening_L1_ROFF_H5() throws Exception {
        Product prod = testReader(input_L1_ROFF_H5.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"L1_alongTrackOffsetVariance_HH", "L2_alongTrackOffset_HH", "L1_slantRangeOffset_HH", "L1_slantRangeOffsetVariance_HH", "L2_snr_HH", "L3_slantRangeOffsetVariance_HH", "L2_crossOffsetVariance_HH", "L2_slantRangeOffset_HH", "L2_slantRangeOffsetVariance_HH", "L1_crossOffsetVariance_HH", "L2_alongTrackOffsetVariance_HH", "L1_correlationSurfacePeak_HH", "L1_alongTrackOffset_HH", "L1_snr_HH", "L3_alongTrackOffset_HH", "L3_alongTrackOffsetVariance_HH", "L3_snr_HH", "L2_correlationSurfacePeak_HH", "L3_correlationSurfacePeak_HH", "L3_crossOffsetVariance_HH", "L3_slantRangeOffset_HH"});
        validator.validateBandData();
    }


    @Test
    public void testOpening_L1_RUNW_H5() throws Exception {
        Product prod = testReader(input_L1_RUNW_H5.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"digitalElevationModel", "digitalElevationModel_pixelOffsets", "coherenceMagnitude_HH", "connectedComponents_HH", "ionospherePhaseScreen_HH",
                "ionospherePhaseScreenUncertainty_HH", "unwrappedPhase_HH", "alongTrackOffset_HH", "slantRangeOffset_HH", "correlationSurfacePeak_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpening_L2_GOFF_H5() throws Exception {
        Product prod = testReader(input_L2_GOFF_H5.toPath());

        // a 6 s frame on a grid of the whole track: the sampled tiles are fill
        final ProductValidator.Options options = new ProductValidator.Options();
        options.allowEmptyBands = ".*";
        final ProductValidator validator = new ProductValidator(prod, options);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"L1_alongTrackOffset_HH", "L1_alongTrackOffsetVariance_HH", "L1_slantRangeOffset_HH", "L1_slantRangeOffsetVariance_HH", "L1_correlationSurfacePeak_HH", "L1_crossOffsetVariance_HH", "L1_snr_HH",
                "L2_alongTrackOffset_HH", "L2_alongTrackOffsetVariance_HH", "L2_slantRangeOffset_HH", "L2_slantRangeOffsetVariance_HH", "L2_correlationSurfacePeak_HH", "L2_crossOffsetVariance_HH", "L2_snr_HH"});
        validator.validateBandData();
    }

    @Test
    @STTM("SNAP-4384")
    public void testOpening_L2_GUNW_H5() throws Exception {
        Product prod = testReader(input_L2_GUNW_H5.toPath());

        // a 3 s frame on a 80 m grid of the whole track: the sampled tiles are fill. Values: TestNisarBandGeocoding.
        final ProductValidator.Options options = new ProductValidator.Options();
        options.allowEmptyBands = ".*";
        final ProductValidator validator = new ProductValidator(prod, options);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"coherenceMagnitude_HH", "connectedComponents_HH", "ionospherePhaseScreen_HH", "ionospherePhaseScreenUncertainty_HH", "unwrappedPhase_HH", "i_wrappedInterferogram_HH", "q_wrappedInterferogram_HH", "wrappedInterferogram_HH", "wrappedCoherenceMagnitude_HH", "alongTrackOffset_HH", "slantRangeOffset_HH", "correlationSurfacePeak_HH"});
        validator.validateBandData();
    }

    // RSLC/GCOV/GSLC: covered by TestNisarCurrentProducts (RSLC-AB for frequencies A+B, GCOV-DHDH, GSLC).
    // SME2: the operational layout (grids/algorithmCandidate*) is not read yet; TestNisarCurrentProducts records it.
}
