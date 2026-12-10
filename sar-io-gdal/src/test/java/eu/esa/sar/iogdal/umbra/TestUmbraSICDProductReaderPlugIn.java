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
package eu.esa.sar.iogdal.umbra;


import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.iogdal.AbstractProductReaderPlugInGDALTest;
import org.esa.snap.core.dataio.ProductReader;
import org.junit.Before;
import org.junit.Test;

import static eu.esa.sar.iogdal.umbra.TestUmbraProductReader.inputSmallFolder;
import static eu.esa.sar.iogdal.umbra.TestUmbraProductReader.inputSmallMetadata;
import static eu.esa.sar.iogdal.umbra.TestUmbraProductReader.inputSmallTif;
import static eu.esa.sar.iogdal.umbra.TestUmbraProductReader.inputSmallZip;
import static eu.esa.sar.iogdal.umbra.TestUmbraSICDProductReader.inputCPHD;
import static eu.esa.sar.iogdal.umbra.TestUmbraSICDProductReader.inputFolder;
import static eu.esa.sar.iogdal.umbra.TestUmbraSICDProductReader.inputSICD;
import static eu.esa.sar.iogdal.umbra.TestUmbraSICDProductReader.inputSIDD;
import static eu.esa.sar.iogdal.umbra.TestUmbraSICDProductReader.inputZip;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

public class TestUmbraSICDProductReaderPlugIn extends AbstractProductReaderPlugInGDALTest {

    public TestUmbraSICDProductReaderPlugIn() {
        super(new UmbraSICDReaderPlugIn());
    }

    @Before
    public void setUp() {
        // If the file does not exist: the test will be ignored
        assumeTrue(inputSmallMetadata + " not found", TestData.checkAvailable(inputSmallMetadata));
    }

    @Test
    public void testCreateReaderInstance() {
        ProductReader productReader = plugin.createReaderInstance();
        assertNotNull(productReader);
        assertTrue(productReader instanceof UmbraSICDProductReader);
    }

    @Test
    public void testGetFormatNames() {
        assertArrayEquals(new String[]{"UmbraSICD"}, plugin.getFormatNames());
    }

    @Test
    public void testGetDefaultFileExtensions() {
        assertArrayEquals(new String[]{".json"}, plugin.getDefaultFileExtensions());
    }

    @Override
    protected String[] getValidPrimaryMetadataFileNames() {
        return new String[] {"XYZ_UMBRA_metadata.json","UMBRA_XYZ_METADATA.json"};
    }

    @Override
    protected String[] getInvalidPrimaryMetadataFileNames() {
        return new String[] {"SSC_XYZ_metadata.xml","UMBRA_XYZ.tif","XYZ_metadata.json"};
    }

    @Test
    public void testValidDecodeQualification() {
        isValidDecodeQualification(inputSIDD);
        // SICD goes to UmbraSICDNativeReaderPlugIn; CPHD has no reader yet
        isInValidDecodeQualification(inputSICD);
        isInValidDecodeQualification(inputCPHD);

        isInValidDecodeQualification(inputSmallFolder);
        isInValidDecodeQualification(inputFolder);
        isInValidDecodeQualification(inputZip);
        isInValidDecodeQualification(inputSmallZip);
        isInValidDecodeQualification(inputSmallTif);
        isInValidDecodeQualification(inputSmallMetadata);
    }
}
