/*
 * Copyright (C) 2019 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.io.kompsat5;

import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.SARTests;
import org.esa.snap.core.datamodel.Product;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assume.assumeTrue;

/**
 * Test Product Reader.
 *
 * @author lveci
 */
public class TestKompsat5ProductReader extends ReaderTest {

    private static final Path inputHDF_GTCFolder = Path.of(SARTests.inputPathProperty + "/SAR/K5/HDF/K5_20170125111222_000000_18823_A_UH28_HH_GTC_B_L1D");
    private final static Path inputHDF_GTCMetaXML = Path.of(SARTests.inputPathProperty + "/SAR/K5/HDF/K5_20170125111222_000000_18823_A_UH28_HH_GTC_B_L1D/K5_20170125111222_000000_18823_A_UH28_HH_GTC_B_L1D_Aux.xml");

    private static final Path inputHDF_SCSFolder = Path.of(SARTests.inputPathProperty + "/SAR/K5/HDF/K5_20170125111222_000000_18823_A_UH28_HH_SCS_B_L1A");
    private final static Path inputHDF_SCSMetaXML = Path.of(SARTests.inputPathProperty + "/SAR/K5/HDF/K5_20170125111222_000000_18823_A_UH28_HH_SCS_B_L1A/K5_20170125111222_000000_18823_A_UH28_HH_SCS_B_L1A_Aux.xml");

    private final static Path inputGeoTiffFolder = Path.of(SARTests.inputPathProperty + "/SAR/K5/GeoTiff/K5_20190215223304_000000_30122_A_UH27_HH_GEC_B_L1C");
    private final static Path inputGeoTiffMetaXML = Path.of(SARTests.inputPathProperty + "/SAR/K5/GeoTiff/K5_20190215223304_000000_30122_A_UH27_HH_GEC_B_L1C/K5_20190215223304_000000_30122_A_UH27_HH_GEC_B_L1C_Aux.xml");

    public TestKompsat5ProductReader() {
        super(new Kompsat5ReaderPlugIn());
    }

    @Before
    public void setUp() {
        // If any of the file does not exist: the test will be ignored
        assumeTrue(inputHDF_GTCMetaXML + " not found", Files.exists(inputHDF_GTCMetaXML));
        assumeTrue(inputHDF_SCSMetaXML + " not found", Files.exists(inputHDF_SCSMetaXML));
        assumeTrue(inputGeoTiffMetaXML + " not found", Files.exists(inputGeoTiffMetaXML));
    }

    @Test
    public void testOpeningHDF_GTCFolder() throws Exception {
        Product prod = testReader(inputHDF_GTCFolder);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningHDF_GTCMetadata() throws Exception {
        Product prod = testReader(inputHDF_GTCMetaXML);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningHDF_SCSFolder() throws Exception {
        Product prod = testReader(inputHDF_SCSFolder);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH", "q_HH", "Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningHDF_SCSMetadata() throws Exception {
        Product prod = testReader(inputHDF_SCSMetaXML);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH", "q_HH", "Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningGeoTiffFolder() throws Exception {
        Product prod = testReader(inputGeoTiffFolder);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningGeotiffMetadata() throws Exception {
        Product prod = testReader(inputGeoTiffMetaXML);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH"});
        validator.validateBandData();
    }
}
