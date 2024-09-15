/*
 * Copyright (C) 2024 Skywatch Space Applications Inc. https://www.skywatch.com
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
package eu.esa.sar.iogdal.umbra;

import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderTest;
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
public class TestUmbraProductReader extends ReaderTest {

    final static File inputSmallFolder = new File(TestData.inputSAR+"Umbra/small");
    final static File inputSmallTif = new File(TestData.inputSAR+"Umbra/small/2023-04-01-02-38-30_UMBRA-05_GEC_sm.tif");
    final static File inputSmallMetadata = new File(TestData.inputSAR+"Umbra/small/2023-04-01-02-38-30_UMBRA-05_METADATA.json");
    final static File inputSmallZip = new File(TestData.inputSAR+"Umbra/small/2023-04-01-02-38-30_UMBRA-05.zip");

    @Before
    public void setUp() {
        // If the file does not exist: the test will be ignored
        assumeTrue(inputSmallMetadata + " not found", inputSmallMetadata.exists());
    }

    public TestUmbraProductReader() {
        super(new UmbraReaderPlugIn());
    }

    @Test
    public void testOpeningFolder() throws Exception {
        final Product prod = testReader(inputSmallFolder.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        //validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_VV","Intensity_VV"});
    }

    @Test
    public void testOpeningTif() throws Exception {
        final Product prod = testReader(inputSmallFolder.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        //validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_VV","Intensity_VV"});
    }

    @Test
    public void testOpeningMetadata() throws Exception {
        final Product prod = testReader(inputSmallMetadata.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        //validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_VV","Intensity_VV"});
    }

    @Test
    public void testOpeningZip() throws Exception {
        final Product prod = testReader(inputSmallZip.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        //validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_VV","Intensity_VV"});
    }
}
