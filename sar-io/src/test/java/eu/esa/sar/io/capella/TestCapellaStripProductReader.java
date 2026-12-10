/*
 * Copyright (C) 2021 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.io.capella;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.multilevel.MultiLevelImage;
import eu.esa.sar.commons.test.MetadataValidator;
import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Before;
import org.junit.Test;
import org.junit.After;

import java.awt.*;
import java.awt.image.Raster;
import java.io.File;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

/**
 * Test Product Reader.
 *
 * @author lveci
 */
public class TestCapellaStripProductReader extends ReaderTest {

    final static File inputSMGEOMeta = new File(TestData.inputSAR + "Capella/Strip/GEO/CAPELLA_C02_SM_GEO_HH_20201118185123_20201118185127.json");
    final static File inputSMGEOTif = new File(TestData.inputSAR + "Capella/Strip/GEO/CAPELLA_C02_SM_GEO_HH_20201118185123_20201118185127.tif");
    final static File inputSMGEOFolder = new File(TestData.inputSAR + "Capella/Strip/GEO");

    final static File inputSMSLCMeta = new File(TestData.inputSAR + "Capella/Strip/SLC/CAPELLA_C02_SM_SLC_HH_20201118185123_20201118185127.json");
    final static File inputSMSLCTif = new File(TestData.inputSAR + "Capella/Strip/SLC/CAPELLA_C02_SM_SLC_HH_20201118185123_20201118185127.tif");
    final static File inputSMSLCFolder = new File(TestData.inputSAR + "Capella/Strip/SLC");

    final static MetadataValidator.Options options = new MetadataValidator.Options();

    public TestCapellaStripProductReader() {
        super(new CapellaProductReaderPlugIn());
    }

    @Before
    public void setUp() {
        // If any of the file does not exist: the test will be ignored
        assumeTrue(inputSMGEOMeta + " not found", TestData.checkAvailable(inputSMGEOMeta));
        assumeTrue(inputSMGEOFolder + " not found", TestData.checkAvailable(inputSMGEOFolder));
        assumeTrue(inputSMSLCMeta + " not found", TestData.checkAvailable(inputSMSLCMeta));
        assumeTrue(inputSMSLCFolder + " not found", TestData.checkAvailable(inputSMSLCFolder));

        options.validateSRGR = false;
        options.validateDopplerCentroids = false;
    }

    @Test
    public void testOpeningGEOFolder() throws Exception {
        Product prod = testReader(inputSMGEOFolder.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata(options);
        validator.validateBands(new String[] {"Sigma0_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningGEOMetadata() throws Exception {
        Product prod = testReader(inputSMGEOMeta.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata(options);
        validator.validateBands(new String[] {"Sigma0_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningGEOTif() throws Exception {
        Product prod = testReader(inputSMGEOTif.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata(options);
        validator.validateBands(new String[] {"Sigma0_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningSLCFolder() throws Exception {
        Product prod = testReader(inputSMSLCFolder.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata(options);
        validator.validateBands(new String[] {"i_HH", "q_HH", "Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningSLCMetadata() throws Exception {
        Product prod = testReader(inputSMSLCMeta.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata(options);
        validator.validateBands(new String[] {"i_HH","q_HH","Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningSLCTif() throws Exception {
        Product prod = testReader(inputSMSLCTif.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata(options);
        validator.validateBands(new String[] {"i_HH","q_HH","Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    @STTM("SNAP-3628")
    public void testReadingSLCTif() throws Exception {

        // I = real part of the CInt16 sample * scale_factor, decoded independently with tifffile.
        // Until review blocker B1 (I/Q swapped) is fixed the reader returns the imaginary part.
        final float[] expected = new float[] {
                -0.0279013366f, 0.203281179f, 0.196372271f, 0.111073896f, 0.122633018f,
                -0.152527317f, 0.222147793f, 0.293894082f, 0.330697268f, 0.277286142f,
                -0.0510195866f, 0.175246969f, 0.198763818f, 0.143094003f, 0.0818439201f,
                0.0580613539f, 0.0786551982f, 0.0910115018f, -0.0794523805f, -0.238091409f,
                0.0156778935f, -0.130604833f, -0.0655017123f, -0.0738721117f, -0.161030576f
        };

        Product prod = testReader(inputSMSLCTif.toPath());
        final Band band = prod.getBand("i_HH");
        final MultiLevelImage image = band.getSourceImage();
        final Raster raster = image.getData(new Rectangle(0, 0, 5, 5));
        int i = 0;
        for (int y = 0; y < 5; ++y) {
            for (int x = 0; x < 5; ++x) {
                assertEquals("i_HH(" + x + "," + y + ")", expected[i++], raster.getSampleFloat(x, y, 0), 1e-7);
            }
        }
    }

    @Test
    @STTM("SNAP-4380")
    public void testGEOIsFlaggedTerrainCorrected() throws Exception {
        // GEO is Capella's Geocoded Terrain Corrected product
        final Product prod = testReader(inputSMGEOMeta.toPath());
        assertEquals(1, AbstractMetadata.getAbstractedMetadata(prod).getAttributeInt(AbstractMetadata.is_terrain_corrected));
    }

    @Test
    @STTM("SNAP-4380")
    public void testGEOProductTypeAndDescriptionComeFromTheMetadata() throws Exception {
        final Product prod = testReader(inputSMGEOMeta.toPath());
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(prod);
        assertEquals("GEO", absRoot.getAttributeString(AbstractMetadata.PRODUCT_TYPE));
        assertEquals("GEO", absRoot.getAttributeString(AbstractMetadata.SPH_DESCRIPTOR));
        assertEquals("GEO", prod.getProductType());
    }

    @Test
    @STTM("SNAP-4380")
    public void testSLCProductTypeAndDescriptionAreUnchanged() throws Exception {
        final Product prod = testReader(inputSMSLCMeta.toPath());
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(prod);
        assertEquals("SLC", absRoot.getAttributeString(AbstractMetadata.PRODUCT_TYPE));
        assertEquals("Single Look Complex", absRoot.getAttributeString(AbstractMetadata.SPH_DESCRIPTOR));
        assertEquals("COMPLEX", absRoot.getAttributeString(AbstractMetadata.SAMPLE_TYPE));
        assertEquals("SLC", prod.getProductType());
    }

    @Test
    @STTM("SNAP-4380")
    public void testSLCIsNotFlaggedTerrainCorrected() throws Exception {
        final Product prod = testReader(inputSMSLCMeta.toPath());
        assertEquals(0, AbstractMetadata.getAbstractedMetadata(prod).getAttributeInt(AbstractMetadata.is_terrain_corrected));
    }

    /** Disposes every product read with testReader, also when a test fails. */
    @After
    public void tearDown() throws IOException {
        close();
    }
}
