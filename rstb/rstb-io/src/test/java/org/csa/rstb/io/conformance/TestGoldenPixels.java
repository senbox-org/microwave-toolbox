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
import com.bc.ceres.test.LongTestRunner;
import eu.esa.sar.commons.test.PixelExpectations;
import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Product;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * Pixel values from each reader must match an independent decode of the raw files
 * (tools/golden-pixels, docs/io_modules_review.md Phase 0 task 0.3).
 */
@RunWith(LongTestRunner.class)
public class TestGoldenPixels {

    private static void check(final String relPath, final Class<?> resourceBase, final String fixture) throws Exception {
        final File file = new File(TestData.inputSAR + relPath);
        assumeTrue(TestData.checkAvailable(file));
        final PixelExpectations expected = PixelExpectations.fromResource(resourceBase, fixture);
        final Product product = ProductIO.readProduct(file);
        assertNotNull("no reader for " + file, product);
        try {
            new ProductValidator(product).validatePixels(expected);
        } finally {
            product.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void radarsat2SlcDescending() throws Exception {
        check("RS2/RS2_OK76385_PK678063_DK606752_FQ2_20080415_143807_HH_VV_HV_VH_SLC/product.xml",
                org.csa.rstb.io.radarsat2.Radarsat2ProductReaderPlugIn.class, "rs2_fq2_slc_desc_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void radarsat2SlcAscending() throws Exception {
        check("RS2/RS2_OK2084_PK24911_DK25857_FQ14_20080802_225909_HH_VV_HV_VH_SLC/product.xml",
                org.csa.rstb.io.radarsat2.Radarsat2ProductReaderPlugIn.class, "rs2_fq14_slc_asc_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void rcmSlc() throws Exception {
        check("RCM/OpenData/Winnipeg/RCM1_OK1050595_PK1051816_1_3MCP24_20200219_123901_CH_CV_SLC/manifest.safe",
                org.csa.rstb.io.rcm.RCMProductReaderPlugIn.class, "rcm_slc_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void rcmGeocodedComplex() throws Exception {
        // GCC is complex: i/q (review B27, fixed; was Amplitude_<pol> = real part)
        check("RCM/OpenData/Winnipeg/RCM1_OK1052791_PK1052794_1_3MCP24_20200219_123901_CH_CV_GCC/manifest.safe",
                org.csa.rstb.io.rcm.RCMProductReaderPlugIn.class, "rcm_gcc_pixels.json");
    }

    @Test
    @STTM("SNAP-4412")
    public void radarsat1Sgf() throws Exception {
        // record = 12-byte header + 180-byte prefix + data; pixels start at 192 (review N4)
        check("RS1/RS1_m0700850_S7_20121103_232202_HH_SGF/RS1_m0700850_S7_20121103_232202_HH_SGF.vol",
                org.csa.rstb.io.radarsat1.RadarsatProductReaderPlugIn.class, "rs1_sgf_pixels.json");
    }
}
