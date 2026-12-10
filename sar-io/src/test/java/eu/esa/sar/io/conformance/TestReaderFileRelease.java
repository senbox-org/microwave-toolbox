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
package eu.esa.sar.io.conformance;

import eu.esa.sar.commons.test.ReaderConformance;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.commons.test.TruncatedProduct;
import eu.esa.sar.io.ceos.alos.AlosPalsarProductReaderPlugIn;
import eu.esa.sar.io.ceos.alos2.Alos2ProductReaderPlugIn;
import eu.esa.sar.io.ceos.alos4.Alos4ProductReaderPlugIn;
import eu.esa.sar.io.ceos.ers.ERSProductReaderPlugIn;
import eu.esa.sar.io.cosmo.CosmoSkymedReaderPlugIn;
import eu.esa.sar.io.iceye.IceyeProductReaderPlugIn;
import eu.esa.sar.io.kompsat5.Kompsat5ReaderPlugIn;
import eu.esa.sar.io.nisar.NisarProductReaderPlugIn;
import eu.esa.sar.io.pcidsk.PCIReaderPlugIn;
import eu.esa.sar.io.risat1.Risat1ProductReaderPlugIn;
import eu.esa.sar.io.spacety.SpacetyProductReaderPlugIn;
import eu.esa.sar.io.strix.StriXProductReaderPlugIn;
import eu.esa.sar.io.terrasarx.TerraSarXProductReaderPlugIn;
import eu.esa.sar.io.uavsar.UAVSARReaderPlugIn;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collection;

import static org.junit.Assume.assumeTrue;

/**
 * Every file a reader opens is closed when the product is disposed, and when opening or reading fails part-way
 * (review X6: leaked handles lock the product on Windows). Each case runs on a hard-linked mirror of the product
 * folder under {@code target}, never on the shared test-data tree.
 */
@RunWith(Parameterized.class)
public class TestReaderFileRelease {

    private static final Path WORK = Paths.get("target");

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> cases() {
        final String tsx = "TerraSAR-X/Uluru_SlidingSpotlight/TSX1_SAR__SSC______HS_S_SRA_20090212T204239_20090212T204240";
        final String iceye = "Iceye/SLC/ICEYE_SLC_GRD_Example_Spotlight_SAR_Imagery/ICEYE_SLC_Data_Jurong_Island_Singapore_SL_092019";
        final String csk = "Cosmo/level1B/hdf5/EL20100624_102783_1129476.6.2";
        final String alos2 = "ALOS2/GRD/0000021462_001001_ALOS2004060740-140620";
        final String alos4 = "ALOS4/ALOS40182900250502UWDPRD0107_1.1__-/ALOS40182900250502UWDPRD0107_1.1__-";
        final String strix = "Synspective/SLC/StrixA/STRIX-A_SM_SLC_CEOS_202111_044_2021-11-11T133724Z";
        final String k5 = "K5/HDF/K5_20170125111222_000000_18823_A_UH28_HH_SCS_B_L1A";
        return Arrays.asList(new Object[][]{
                // name, plugin, product folder, input (relative to the folder), file to truncate or null
                {"S1 SM SLC", new eu.esa.sar.io.sentinel1.Sentinel1ProductReaderPlugIn(),
                        "S1/Stripmap/S1A_S1_SLC__1SSV_20140807T142342_20140807T142411_001835_001BC1_05AA.SAFE",
                        "manifest.safe",
                        "measurement/s1a-s1-slc-vv-20140807t142342-20140807t142411-001835-001bc1-001.tiff"},
                {"Capella SLC", new eu.esa.sar.io.capella.CapellaProductReaderPlugIn(), "Capella/Spot/SLC",
                        "CAPELLA_C02_SP_SLC_HH_20201209213329_20201209213332.json", null},
                {"ERS CEOS", new ERSProductReaderPlugIn(),
                        "ERS/ERS2.SAR.PRI_29JAN1996_orbit04055_frame2714/SCENE1", "VDF_DAT.001", "DAT_01.001"},
                {"ALOS-1 zip", new AlosPalsarProductReaderPlugIn(), "ALOS", "ALPSRS267172700-L1.5.zip", null},
                {"ALOS-2 CEOS", new Alos2ProductReaderPlugIn(), alos2,
                        "VOL-ALOS2004060740-140620-UBDL1.5GUA", null},
                {"ALOS-4 CEOS", new Alos4ProductReaderPlugIn(), alos4,
                        "VOL-ALOS40182900250502UWDPRD0107-1.1__-", null},
                {"StriX CEOS", new StriXProductReaderPlugIn(), strix,
                        "VOL-STRIXA111111222222-211111-SMLSLCD", null},
                {"RISAT-1", new Risat1ProductReaderPlugIn(), "RISAT1/FRS-1/9441sd1_s33_GroundRange", "BAND_META.txt",
                        "scene_RH/dat_01.001"},
                {"TSX SSC", new TerraSarXProductReaderPlugIn(), tsx,
                        "TSX1_SAR__SSC______HS_S_SRA_20090212T204239_20090212T204240.xml",
                        "IMAGEDATA/IMAGE_HH_SRA_spot_068.cos"},
                {"ICEYE H5", new IceyeProductReaderPlugIn(), iceye, "ICEYE_SLC_SL_10402_20190920T075151.h5",
                        "ICEYE_SLC_SL_10402_20190920T075151.h5"},
                {"CSK HDF5", new CosmoSkymedReaderPlugIn(), csk,
                        "CSKS2_SCS_B_S2_01_VV_RA_SF_20100623045532_20100623045540.h5",
                        "CSKS2_SCS_B_S2_01_VV_RA_SF_20100623045532_20100623045540.h5"},
                {"K5 HDF5", new Kompsat5ReaderPlugIn(), k5, "K5_20170125111222_000000_18823_A_UH28_HH_SCS_B_L1A.h5",
                        "K5_20170125111222_000000_18823_A_UH28_HH_SCS_B_L1A.h5"},
                {"NISAR RSLC", new NisarProductReaderPlugIn(), "NISAR",
                        "NISAR_L1_PR_RSLC_001_005_A_219_2005_DHDH_A_20081012T060910_20081012T060926_P01101_F_N_J_001.h5",
                        "NISAR_L1_PR_RSLC_001_005_A_219_2005_DHDH_A_20081012T060910_20081012T060926_P01101_F_N_J_001.h5"},
                {"PCIDSK", new PCIReaderPlugIn(), "pcidsk", "kompsat2_pcidsk_msc.pix", "kompsat2_pcidsk_msc.pix"},
                {"Spacety SLC", new SpacetyProductReaderPlugIn(), "Spacety/SLC/BC1_NS_SLC_1SSV_20210326T012419_000395_00018B",
                        "manifest.safe", null},
                {"UAVSAR", new UAVSARReaderPlugIn(), "UAVSAR/UA_HaitiQ_05701_10011_008_100127_L090_CX_01",
                        "HaitiQ_05701_10011_008_100127_L090HHHH_CX_01.mlc", null},
        });
    }

    private final ProductReaderPlugIn plugIn;
    private final Path folder;
    private final String input;
    private final String damaged;

    public TestReaderFileRelease(final String name, final ProductReaderPlugIn plugIn, final String folder,
                                 final String input, final String damaged) {
        this.plugIn = plugIn;
        this.folder = Paths.get(TestData.inputSAR + folder);
        this.input = input;
        this.damaged = damaged;
    }

    @Before
    public void onlyWhereOpenFilesCanBeDetected() {
        // the check renames the mirror folder, which only Windows refuses while a file below it is open: elsewhere
        // these tests report skipped instead of passing without checking
        Assume.assumeTrue("open files are only detectable on Windows", TruncatedProduct.canCheckOpenFiles());
    }

    @Test
    public void disposeReleasesFiles() throws Exception {
        assumeTrue(TestData.checkAvailable(folder.resolve(input).toFile()));
        try (TruncatedProduct mirror = TruncatedProduct.mirrorOf(folder, WORK)) {
            ReaderConformance.assertReleasesFiles(plugIn, mirror, mirror.getRoot().resolve(input));
        }
    }

    @Test
    public void failureReleasesFiles() throws Exception {
        assumeTrue(damaged != null && TestData.checkAvailable(folder.resolve(input).toFile()));
        final File target = folder.resolve(damaged).toFile();
        assumeTrue(target.isFile());
        try (TruncatedProduct mirror = TruncatedProduct.create(folder, WORK, 0.5, target.toPath())) {
            ReaderConformance.assertFailureReleasesFiles(plugIn, mirror, mirror.getRoot().resolve(input));
        }
    }
}
