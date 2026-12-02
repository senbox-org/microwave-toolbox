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
package eu.esa.sar.iogdal.cosmo;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.SARTests;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.gpf.TestProcessor;
import org.junit.Before;
import org.junit.Test;
import org.esa.snap.engine_utilities.gpf.InputProductValidator;
import org.junit.After;

import java.io.File;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Tests the GDAL-backed COSMO-SkyMed GeoTIFF reader.
 */
public class TestCosmoSkymedGDALReader extends ReaderTest {

    public final static File inputSM_GeoTiff_1B_tif = new File(TestData.inputSAR + "Cosmo/STRIPMAP/HH_Level_1B_TIFF/CSG_SSAR1_DGM_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.IMG.tif");
    public final static File inputSM_GeoTiff_1B_xml = new File(TestData.inputSAR + "Cosmo/STRIPMAP/HH_Level_1B_TIFF/CSG_SSAR1_DGM_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.attribs.xml");
    public final static File inputSM_GeoTiff_1C_tif = new File(TestData.inputSAR + "Cosmo/STRIPMAP/HH_Level_1C_GeoTIFF/CSG_SSAR1_GEC_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.IMG.tif");

    public final static File inputSC_GeoTiff_DGM_tif = new File(TestData.inputSAR + "Cosmo/SCANSAR-1/HH_Level_1B_TIFF/CSG_SSAR1_DGM_B_0301_SC1_001_HH_RA_F_20200923102555_20200923102610_1_F_41N_Z18_N00.IMG.tif");
    public final static File inputSC_GeoTiff_GEC_tif = new File(TestData.inputSAR + "Cosmo/SCANSAR-1/HH_Level_1C_GeoTIFF/CSG_SSAR1_GEC_B_0301_SC1_001_HH_RA_F_20200923102555_20200923102610_1_F_41N_Z18_N00.IMG.tif");

    public final static File inputNG_tif = new File(TestData.inputSAR + "Cosmo/NG/GEC_B_GeoTIFF_HH/CSG_SSAR2_GEC_B_0101_STR_020_HH_RD_F_20220925165358_20220925165404_1_F_53N_Z33_N00.IMG.tif");

    private final static String inputCosmo = SARTests.inputPathProperty + "SAR/Cosmo/";
    private final static File[] rootPathsCosmoSkymed = SARTests.loadFilePath(inputCosmo);

    private final String[] exceptionExemptions = {"not supported"};

    @Before
    public void setUp() {
        // If the file does not exist: the test will be ignored
        assumeTrue(inputSM_GeoTiff_1B_tif + " not found", inputSM_GeoTiff_1B_tif.exists());
        assumeTrue(inputSM_GeoTiff_1B_xml + " not found", inputSM_GeoTiff_1B_xml.exists());
        assumeTrue(inputSM_GeoTiff_1C_tif + " not found", inputSM_GeoTiff_1C_tif.exists());

        assumeTrue(inputSC_GeoTiff_DGM_tif + " not found", inputSC_GeoTiff_DGM_tif.exists());
        assumeTrue(inputSC_GeoTiff_GEC_tif + " not found", inputSC_GeoTiff_GEC_tif.exists());
    }

    public TestCosmoSkymedGDALReader() {
        super(new CosmoSkymedGDALReaderPlugIn());
    }

    @Test
    @STTM("SNAP-2602")
    public void testOpeningSM_GeoTiff_1B_tif() throws Exception {
        Product prod = testReader(inputSM_GeoTiff_1B_tif.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[]{"Amplitude_HH", "Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    @STTM("SNAP-2602")
    public void testOpeningSM_GeoTiff_1B_xml() throws Exception {
        Product prod = testReader(inputSM_GeoTiff_1B_xml.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[]{"Amplitude_HH", "Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    @STTM("SNAP-2602")
    public void testOpeningSM_GeoTiff_1C_tif() throws Exception {
        Product prod = testReader(inputSM_GeoTiff_1C_tif.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[]{"Amplitude_HH", "Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    @STTM("SNAP-2602")
    public void testOpeningSC_GeoTiff_DGM_tif() throws Exception {
        Product prod = testReader(inputSC_GeoTiff_DGM_tif.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[]{"Amplitude_HH", "Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    @STTM("SNAP-2602")
    public void testOpeningSC_GeoTiff_GEC_tif() throws Exception {
        Product prod = testReader(inputSC_GeoTiff_GEC_tif.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[]{"Amplitude_HH", "Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningNG_GeoTiff_GEC_tif() throws Exception {
        if (!inputNG_tif.exists())
            return;
        Product prod = testReader(inputNG_tif.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[]{"Amplitude_HH", "Intensity_HH"});
    }

    /**
     * GEC (geocoded on the ellipsoid, no DEM) GeoTIFFs must not be flagged terrain-corrected:
     * the stripmap and ScanSAR CSK samples and the CSG (NG) stripmap sample.
     */
    @Test
    @STTM("SNAP-4380")
    public void testGECGeoTiffsAreNotFlaggedTerrainCorrected() throws Exception {
        assumeTrue(inputNG_tif + " not found", inputNG_tif.exists());
        for (final File gec : new File[]{inputSM_GeoTiff_1C_tif, inputSC_GeoTiff_GEC_tif, inputNG_tif}) {
            final Product prod = testReader(gec.toPath());
            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(prod);
            assertTrue(gec.getName() + " product type " + absRoot.getAttributeString(AbstractMetadata.PRODUCT_TYPE),
                    absRoot.getAttributeString(AbstractMetadata.PRODUCT_TYPE).startsWith("GEC"));
            assertEquals(gec.getName(), 0, absRoot.getAttributeInt(AbstractMetadata.is_terrain_corrected));
        }
    }

    /**
     * Open all files in a folder recursively
     */
    @Test
    @STTM("SNAP-2602")
    public void testOpenAll() throws Exception {
        TestProcessor testProcessor = SARTests.createTestProcessor();
        testProcessor.recurseReadFolder(this, rootPathsCosmoSkymed, readerPlugIn, reader, null, exceptionExemptions);
    }

    @Test
    @STTM("SNAP-4380")
    public void testGECGeoTiffsAreMapProjected() throws Exception {
        assumeTrue(inputNG_tif + " not found", inputNG_tif.exists());
        for (final File gec : new File[]{inputSM_GeoTiff_1C_tif, inputSC_GeoTiff_GEC_tif, inputNG_tif}) {
            final Product prod = testReader(gec.toPath());
            assertTrue(gec.getName(), InputProductValidator.isMapProjected(prod));
        }
    }

    /** The DGM GeoTIFF annotates "Projection ID" = "GROUND RANGE/AZIMUTH": it is in radar geometry. */
    @Test
    @STTM("SNAP-4380")
    public void testDGMGeoTiffIsNotMapProjected() throws Exception {
        final Product prod = testReader(inputSM_GeoTiff_1B_xml.toPath());
        assertFalse(InputProductValidator.isMapProjected(prod));
    }

    /** Disposes every product read with testReader, also when a test fails. */
    @After
    public void tearDown() throws IOException {
        close();
    }
}
