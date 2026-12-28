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


import eu.esa.sar.commons.test.TestData;
import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.SARTests;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Before;
import org.junit.Test;
import org.esa.snap.engine_utilities.gpf.InputProductValidator;
import org.junit.After;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Test Product Reader.
 *
 * @author lveci
 */
public class TestKompsat5ProductReader extends ReaderTest {

    private static final File inputHDF_GTCFolder = new File(SARTests.inputPathProperty + "/SAR/K5/HDF/K5_20170125111222_000000_18823_A_UH28_HH_GTC_B_L1D");
    private final static File inputHDF_GTCMetaXML = new File(SARTests.inputPathProperty + "/SAR/K5/HDF/K5_20170125111222_000000_18823_A_UH28_HH_GTC_B_L1D/K5_20170125111222_000000_18823_A_UH28_HH_GTC_B_L1D_Aux.xml");

    private static final File inputHDF_SCSFolder = new File(SARTests.inputPathProperty + "/SAR/K5/HDF/K5_20170125111222_000000_18823_A_UH28_HH_SCS_B_L1A");
    private final static File inputHDF_SCSMetaXML = new File(SARTests.inputPathProperty + "/SAR/K5/HDF/K5_20170125111222_000000_18823_A_UH28_HH_SCS_B_L1A/K5_20170125111222_000000_18823_A_UH28_HH_SCS_B_L1A_Aux.xml");

    private final static File inputGeoTiffFolder = new File(SARTests.inputPathProperty + "/SAR/K5/GeoTiff/K5_20190215223304_000000_30122_A_UH27_HH_GEC_B_L1C");
    private final static File inputGeoTiffMetaXML = new File(SARTests.inputPathProperty + "/SAR/K5/GeoTiff/K5_20190215223304_000000_30122_A_UH27_HH_GEC_B_L1C/K5_20190215223304_000000_30122_A_UH27_HH_GEC_B_L1C_Aux.xml");

    @org.junit.Rule
    public final org.junit.rules.TemporaryFolder tmp = new org.junit.rules.TemporaryFolder();

    public TestKompsat5ProductReader() {
        super(new Kompsat5ReaderPlugIn());
    }

    @Before
    public void setUp() {
        // If any of the file does not exist: the test will be ignored
        assumeTrue(inputHDF_GTCMetaXML + " not found", TestData.checkAvailable(inputHDF_GTCMetaXML));
        assumeTrue(inputHDF_SCSMetaXML + " not found", TestData.checkAvailable(inputHDF_SCSMetaXML));
        assumeTrue(inputGeoTiffMetaXML + " not found", TestData.checkAvailable(inputGeoTiffMetaXML));
    }

    @Test
    public void testOpeningHDF_GTCFolder() throws Exception {
        Product prod = testReader(inputHDF_GTCFolder.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningHDF_GTCMetadata() throws Exception {
        Product prod = testReader(inputHDF_GTCMetaXML.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningHDF_SCSFolder() throws Exception {
        Product prod = testReader(inputHDF_SCSFolder.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH", "q_HH", "Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningHDF_SCSMetadata() throws Exception {
        Product prod = testReader(inputHDF_SCSMetaXML.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"i_HH", "q_HH", "Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningGeoTiffFolder() throws Exception {
        Product prod = testReader(inputGeoTiffFolder.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningGeotiffMetadata() throws Exception {
        Product prod = testReader(inputGeoTiffMetaXML.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata();
        validator.validateBands(new String[] {"Amplitude_HH","Intensity_HH"});
        validator.validateBandData();
    }

    @Test
    @STTM("SNAP-4380")
    public void testGTCIsFlaggedTerrainCorrected() throws Exception {
        // Ground Projection Reference Surface "EGM96+EQPS+DTM": orthorectified with a DTM
        final Product prod = testReader(inputHDF_GTCMetaXML.toPath());
        assertEquals(1, AbstractMetadata.getAbstractedMetadata(prod).getAttributeInt(AbstractMetadata.is_terrain_corrected));
    }

    @Test
    @STTM("SNAP-4380")
    public void testGTCAndGECAreMapProjected() throws Exception {
        // both are on a UTM grid with a tie-point geo-coding
        for (final File file : new File[]{inputHDF_GTCMetaXML, inputGeoTiffMetaXML}) {
            final Product prod = testReader(file.toPath());
            final String mapProjection = AbstractMetadata.getAbstractedMetadata(prod)
                    .getAttributeString(AbstractMetadata.map_projection);
            assertFalse(file.getName() + " has no map_projection", mapProjection.trim().isEmpty() ||
                    mapProjection.equals(AbstractMetadata.NO_METADATA_STRING));
            assertTrue(InputProductValidator.isMapProjected(prod));
        }
        final Product scs = testReader(inputHDF_SCSMetaXML.toPath());
        assertFalse(InputProductValidator.isMapProjected(scs));
    }

    @Test
    @STTM("SNAP-4380")
    public void testGECAndSCSAreNotFlaggedTerrainCorrected() throws Exception {
        // GEC is ellipsoid corrected ("EGM96+EQPS"); SCS is in radar geometry
        final Product gec = testReader(inputGeoTiffMetaXML.toPath());
        assertEquals(0, AbstractMetadata.getAbstractedMetadata(gec).getAttributeInt(AbstractMetadata.is_terrain_corrected));
        final Product scs = testReader(inputHDF_SCSMetaXML.toPath());
        assertEquals(0, AbstractMetadata.getAbstractedMetadata(scs).getAttributeInt(AbstractMetadata.is_terrain_corrected));
    }

    /**
     * There is no KOMPSAT-5 GeoTIFF GTC sample, so the GeoTIFF GTC path is exercised on a product built
     * from the GEC sample's annotation with the product type changed to GTC_B (Level 1D) and a small
     * GeoTIFF raster in place of the 650 MB image. Only the metadata path is under test here.
     */
    @Test
    @STTM("SNAP-4380")
    public void testGeoTiffGTCIsFlaggedTerrainCorrected() throws Exception {
        final String name = "K5_20190215223304_000000_30122_A_UH27_HH_GTC_B_L1D";
        // under target/ so a file the GeoTIFF reader still holds open on Windows is removed by mvn clean
        final Path buildDir = Paths.get("target");
        Files.createDirectories(buildDir);
        final Path dir = Files.createTempDirectory(buildDir, "k5_geotiff_gtc");
        final ProductReader k5Reader = readerPlugIn.createReaderInstance();
        Product prod = null;
        try {
            final String aux = new String(Files.readAllBytes(inputGeoTiffMetaXML.toPath()), StandardCharsets.UTF_8)
                    .replace("GEC_B_L1C", "GTC_B_L1D")
                    .replace(">GEC_B<", ">GTC_B<");
            assertTrue("annotation must now declare GTC_B", aux.contains(">GTC_B<"));
            final Path auxFile = dir.resolve(name + "_Aux.xml");
            Files.write(auxFile, aux.getBytes(StandardCharsets.UTF_8));

            final Product raster = new Product(name, "GTC_B", 8, 8);
            final Band band = raster.addBand("band_1", ProductData.TYPE_UINT16);
            band.setData(ProductData.createInstance(ProductData.TYPE_UINT16, 64));
            ProductIO.writeProduct(raster, dir.resolve(name + ".tif").toFile(), "GeoTIFF", false);
            raster.dispose();

            prod = k5Reader.readProductNodes(auxFile.toFile(), null);
            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(prod);
            assertEquals("GTC_B", absRoot.getAttributeString(AbstractMetadata.PRODUCT_TYPE));
            assertEquals(1, absRoot.getAttributeInt(AbstractMetadata.is_terrain_corrected));
            assertTrue("a GTC product is on a map grid", InputProductValidator.isMapProjected(prod));
        } finally {
            if (prod != null) {
                prod.dispose();
            }
            k5Reader.close();
            // best effort: a failed clean-up must not hide an assertion failure
            try (Stream<Path> files = Files.list(dir)) {
                files.forEach(f -> {
                    if (!f.toFile().delete()) {
                        f.toFile().deleteOnExit();
                    }
                });
            }
            if (!dir.toFile().delete()) {
                dir.toFile().deleteOnExit();
            }
        }
    }

    /** A reader that never read a product must close cleanly (ReaderTest.close() closes one). */
    @Test
    @STTM("SNAP-4380")
    public void testCloseWithoutReadingAProduct() throws Exception {
        new Kompsat5ReaderPlugIn().createReaderInstance().close();
    }

    /** Disposes every product read with testReader, also when a test fails. */
    @After
    public void tearDown() throws IOException {
        close();
    }

    /** Wide-swath map products describe their image in an MBI element, not in SBI. */
    @Test
    @STTM("SNAP-4412")
    public void wideSwathGeoTiffIsRead() throws Exception {
        final String name = "K5_20190215223304_000000_30122_A_UH27_HH_GEC_B_L1C";
        String xml = new String(Files.readAllBytes(inputGeoTiffMetaXML.toPath()), StandardCharsets.UTF_8);
        final int start = xml.indexOf("<SBI>"), end = xml.indexOf("</SBI>") + "</SBI>".length();
        final String image = xml.substring(start, end).replace("SBI>", "MBI>");
        xml = (xml.substring(0, start) + xml.substring(end)).replace("</SubSwaths>", "</SubSwaths>" + image)
                .replace("HIGH RESOLUTION", "WIDE SWATH");
        final Path folder = tmp.newFolder().toPath();
        final Path meta = folder.resolve(name + "_Aux.xml"), tif = folder.resolve(name + ".tif");
        Files.write(meta, xml.getBytes(StandardCharsets.UTF_8));
        assertTrue(javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(40, 30,
                java.awt.image.BufferedImage.TYPE_USHORT_GRAY), "TIFF", tif.toFile()));
        final Product product = new Kompsat5ReaderPlugIn().createReaderInstance().readProductNodes(meta.toFile(), null);
        try {
            assertTrue(product.containsBand("Amplitude_HH"));
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(product);
            assertTrue(abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel) > 500_000);
            assertEquals("15-FEB-2019", abs.getAttributeString(AbstractMetadata.first_line_time).substring(0, 11));
        } finally {
            product.dispose();
        }
        Files.delete(tif); // Windows: fails while the image is open
    }
}
