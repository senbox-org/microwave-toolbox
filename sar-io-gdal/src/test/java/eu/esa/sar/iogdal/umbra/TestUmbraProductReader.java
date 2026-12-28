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
import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Before;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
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
        assumeTrue(inputSmallMetadata + " not found", TestData.checkAvailable(inputSmallMetadata));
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
        final Product prod = testReader(inputSmallTif.toPath());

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
    @STTM("SNAP-4345")
    public void smallGecMetadataMatchesTheRaster() throws Exception {
        final Product prod = testReader(inputSmallTif.toPath());
        try {
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(prod);
            // the raster is a 3738 x 2670 cut of the full GEC; its size wins over the JSON
            assertEquals(3738, prod.getSceneRasterWidth());
            assertEquals(2670, prod.getSceneRasterHeight());
            assertEquals(3738, abs.getAttributeInt(AbstractMetadata.num_samples_per_line));
            assertEquals(2670, abs.getAttributeInt(AbstractMetadata.num_output_lines));
            assertEquals("01-APR-2023 02:38:32.735236", abs.getAttributeUTC(AbstractMetadata.first_line_time).format());
            assertEquals("01-APR-2023 02:38:34.969248", abs.getAttributeUTC(AbstractMetadata.last_line_time).format());
            assertEquals("VV", abs.getAttributeString(AbstractMetadata.mds1_tx_rx_polar));
            assertEquals("ASCENDING", abs.getAttributeString(AbstractMetadata.PASS));
            assertEquals("left", abs.getAttributeString(AbstractMetadata.antenna_pointing));
            assertEquals(9799.999, abs.getAttributeDouble(AbstractMetadata.radar_frequency), 1e-3);
            assertEquals("GEC", prod.getProductType());
            assertTrue(prod.getSceneGeoCoding() instanceof CrsGeoCoding);
            // spacing is the GeoTIFF pixel (ModelTransformation 0.0692 m, UTM 17N), not the JSON resolution
            assertEquals(0.0692, abs.getAttributeDouble(AbstractMetadata.range_spacing), 1e-3);
            assertEquals(0.0692, abs.getAttributeDouble(AbstractMetadata.azimuth_spacing), 1e-3);
        } finally {
            prod.dispose();
        }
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
