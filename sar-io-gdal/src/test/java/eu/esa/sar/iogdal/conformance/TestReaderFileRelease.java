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
package eu.esa.sar.iogdal.conformance;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ReaderConformance;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.commons.test.TruncatedProduct;
import eu.esa.sar.iogdal.alos2.Alos2GeoTiffProductReaderPlugIn;
import eu.esa.sar.iogdal.biomass.BiomassProductReaderPlugIn;
import eu.esa.sar.iogdal.cosmo.CosmoSkymedGDALReaderPlugIn;
import eu.esa.sar.iogdal.iceye.IceyeCOGReaderPlugIn;
import eu.esa.sar.iogdal.sentinel1.Sentinel1GDALProductReaderPlugIn;
import eu.esa.sar.iogdal.umbra.UmbraReaderPlugIn;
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
        return Arrays.asList(new Object[][]{
                // name, plugin, product folder, input (relative to the folder), file to truncate or null
                {"ALOS-2 GeoTIFF", new Alos2GeoTiffProductReaderPlugIn(),
                        "ALOS2/GeoTiff/0000021461_001001_ALOS2004060740-140620", "summary.txt", null},
                {"BIOMASS DGM", new BiomassProductReaderPlugIn(),
                        "BIOMASS/BIO_S1_DGM__1S_20250606T095637_20250606T095658_C_G___M___C___T____F308_01_DEFQS6",
                        "bio_s1_dgm__1s_20250606t095637_20250606t095658_c_g___m___c___t____f308_01_defqs6.xml",
                        "measurement/bio_s1_dgm__1s_20250606t095637_20250606t095658_c_g___m___c___t____f308_i_abs.tiff"},
                {"CSG DGM GeoTIFF", new CosmoSkymedGDALReaderPlugIn(), "Cosmo/STRIPMAP/HH_Level_1B_TIFF",
                        "CSG_SSAR1_DGM_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.attribs.xml", null},
                {"ICEYE Open Data COG", new IceyeCOGReaderPlugIn(), "Iceye/OpenData",
                        "ICEYE_6Q31WW_20251110T182058Z_7010715_X56_SLEDF_GRD.tif", null},
                {"S1 GRD COG (GDAL)", new Sentinel1GDALProductReaderPlugIn(),
                        "S1/AWS/S1A_IW_GRDH_1SDV_20180719T002854_20180719T002919_022856_027A78_042A", "manifest.safe", null},
                {"Umbra GEC", new UmbraReaderPlugIn(), "Umbra/small", "2023-04-01-02-38-30_UMBRA-05_METADATA.json", null},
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
    @STTM("SNAP-4412")
    public void disposeReleasesFiles() throws Exception {
        assumeTrue(TestData.checkAvailable(folder.resolve(input).toFile()));
        try (TruncatedProduct mirror = TruncatedProduct.mirrorOf(folder, WORK)) {
            ReaderConformance.assertReleasesFiles(plugIn, mirror, mirror.getRoot().resolve(input));
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void failureReleasesFiles() throws Exception {
        assumeTrue(damaged != null && TestData.checkAvailable(folder.resolve(input).toFile()));
        final File target = folder.resolve(damaged).toFile();
        assumeTrue(target.isFile());
        try (TruncatedProduct mirror = TruncatedProduct.create(folder, WORK, 0.5, target.toPath())) {
            ReaderConformance.assertFailureReleasesFiles(plugIn, mirror, mirror.getRoot().resolve(input));
        }
    }
}
