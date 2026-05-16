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
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.junit.Before;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assume.assumeTrue;

/**
 * Test Product Reader.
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
        assumeTrue(inputSICD + " not found", inputSICD.exists());
        assumeTrue(inputSIDD + " not found", inputSIDD.exists());
        assumeTrue(inputCPHD + " not found", inputCPHD.exists());
    }

    public TestUmbraSICDProductReader() {
        super(new UmbraSICDReaderPlugIn());
    }


    @Test
    public void testOpeningSICD() throws Exception {
        try(Product prod = testReader(inputSICD.toPath())) {

            final ProductValidator validator = new ProductValidator(prod, productOptions);
            validator.validateProduct();
            //validator.validateMetadata();
            validator.validateBands(new String[]{"i_VV", "q_VV", "Intensity_VV"});

            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(prod);

            // Real metadata that must remain
            assertEquals("PFA", absRoot.getAttributeString(AbstractMetadata.algorithm));
            assertEquals("SICD", absRoot.getAttributeString(AbstractMetadata.PRODUCT_TYPE));
            assertEquals("COMPLEX", absRoot.getAttributeString(AbstractMetadata.SAMPLE_TYPE));

            // OSVs must still be present (synthesized from ARP polynomial — physically correct)
            final MetadataElement osvList = absRoot.getElement(AbstractMetadata.orbit_state_vectors);
            assertNotNull(osvList);
            assertEquals(21, osvList.getNumElements());

            // Fake fields must be GONE
            assertEquals("Doppler centroid polynomial was synthesized as zero — must be absent for PFA",
                    0, absRoot.getElement(AbstractMetadata.dop_coefficients).getNumElements());
            assertEquals("slant_range_to_first_pixel must be NO_METADATA for a PFA product",
                    AbstractMetadata.NO_METADATA, absRoot.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel),
                    1e-9);
            assertEquals("bistatic_correction_applied must be 0 for a PFA product",
                    0, absRoot.getAttributeInt(AbstractMetadata.bistatic_correction_applied));
            assertNull("slant_range_time TPG must not be synthesized for PFA",
                    prod.getTiePointGrid(OperatorUtils.TPG_SLANT_RANGE_TIME));
            assertNull("incident_angle TPG must not be synthesized for PFA",
                    prod.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE));
            assertNull("zero_doppler_time TPG must not be synthesized for PFA",
                    prod.getTiePointGrid("zero_doppler_time"));
        }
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
}
