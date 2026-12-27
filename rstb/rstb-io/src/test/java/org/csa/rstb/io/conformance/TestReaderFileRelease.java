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
package org.csa.rstb.io.conformance;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ReaderConformance;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.commons.test.TruncatedProduct;
import org.csa.rstb.io.radarsat2.Radarsat2ProductReaderPlugIn;
import org.csa.rstb.io.rcm.RCMProductReaderPlugIn;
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
                {"RS2 SLC", new Radarsat2ProductReaderPlugIn(),
                        "RS2/RS2_OK2084_PK24911_DK25857_FQ14_20080802_225909_HH_VV_HV_VH_SLC", "product.xml", null},
                {"RCM SLC", new RCMProductReaderPlugIn(),
                        "RCM/OpenData/Winnipeg/RCM1_OK1050595_PK1051816_1_3MCP24_20200219_123901_CH_CV_SLC",
                        "manifest.safe", "imagery/1051816_1_CH.tif"},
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
