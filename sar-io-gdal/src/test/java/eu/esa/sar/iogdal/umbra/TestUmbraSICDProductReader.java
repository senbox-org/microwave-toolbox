/*
 * Copyright (C) 2024 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Before;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

/**
 * Test Umbra SIDD reading (SICD is covered by TestUmbraSICDNativeProductReader).
 *
 * @author lveci
 */
public class TestUmbraSICDProductReader extends ReaderTest {

    public final static File inputSICD = new File(TestData.inputSAR+"Umbra/29d01dd8-fc23-48e7-8b9e-bda685cf97d7/2023-05-08-02-50-44_UMBRA-05/2023-05-08-02-50-44_UMBRA-05_SICD.nitf");
    public final static File inputSIDD = new File(TestData.inputSAR+"Umbra/29d01dd8-fc23-48e7-8b9e-bda685cf97d7/2023-05-08-02-50-44_UMBRA-05/2023-05-08-02-50-44_UMBRA-05_SIDD.nitf");
    public final static File inputCPHD = new File(TestData.inputSAR+"Umbra/29d01dd8-fc23-48e7-8b9e-bda685cf97d7/2023-05-08-02-50-44_UMBRA-05/2023-05-08-02-50-44_UMBRA-05_CPHD.cphd");
    public final static File inputFolder = new File(TestData.inputSAR+"Umbra/29d01dd8-fc23-48e7-8b9e-bda685cf97d7/2023-05-08-02-50-44_UMBRA-05");
    public final static File inputZip = new File(TestData.inputSAR+"Umbra/29d01dd8-fc23-48e7-8b9e-bda685cf97d7/2023-05-08-02-50-44_UMBRA-05/2023-05-08-02-50-44_UMBRA-05.zip");

    final static ProductValidator.Options productOptions = new ProductValidator.Options();

    @Before
    public void setUp() {
        // If the file does not exist: the test will be ignored
        assumeTrue(inputSIDD + " not found", TestData.checkAvailable(inputSIDD));
    }

    public TestUmbraSICDProductReader() {
        super(new UmbraSICDReaderPlugIn());
    }


    @Test
    public void testOpeningSIDD() throws Exception {
        try(Product prod = testReader(inputSIDD.toPath())) {

            final ProductValidator validator = new ProductValidator(prod);
            validator.validateProduct();
            //validator.validateMetadata();
            validator.validateBands(new String[]{"Amplitude_VV", "Intensity_VV"});
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void siddMetadataGeocodingAndTimes() throws Exception {
        try (Product prod = testReader(inputSIDD.toPath())) {
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(prod);
            assertEquals(prod.getSceneRasterWidth(), abs.getAttributeInt(AbstractMetadata.num_samples_per_line));
            assertEquals(prod.getSceneRasterHeight(), abs.getAttributeInt(AbstractMetadata.num_output_lines));
            assertEquals("08-MAY-2023 02:50:46.644756", abs.getAttributeUTC(AbstractMetadata.first_line_time).format());
            // the JSON labels this collect DESCENDING; its orbit (ARP polynomial / SICD) is ascending
            assertEquals("ASCENDING", abs.getAttributeString(AbstractMetadata.PASS));
            assertEquals("SIDD", prod.getProductType());
            // rotated GDAL geotransform: centre pixel at the scene centre point (25.7814, -80.1865)
            final GeoPos c = prod.getSceneGeoCoding().getGeoPos(
                    new PixelPos(prod.getSceneRasterWidth() / 2.0, prod.getSceneRasterHeight() / 2.0), null);
            assertEquals(25.781397505106774, c.lat, 0.001);
            assertEquals(-80.18650839666049, c.lon, 0.001);
        }
    }
}
