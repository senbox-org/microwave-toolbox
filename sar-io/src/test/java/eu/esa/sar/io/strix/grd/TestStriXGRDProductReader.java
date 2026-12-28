
package eu.esa.sar.io.strix.grd;


import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.commons.test.MetadataValidator;
import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.SARTests;
import org.esa.snap.core.datamodel.Product;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Test Product Reader.
 *
 */
public class TestStriXGRDProductReader extends ReaderTest {

    final static File inputSMGRDMeta = new File(SARTests.inputPathProperty + "/SAR/Synspective/GRD/STRIX-A_SM_GRD_GeoTIFF_202111_044_2021-11-11T133724Z/PAR-20211111133724_SMGRD.xml");
    final static File inputSMGRDFolder = new File(SARTests.inputPathProperty + "/SAR/Synspective/GRD/STRIX-A_SM_GRD_GeoTIFF_202111_044_2021-11-11T133724Z");

    final static File inputSLGRDMeta = new File(SARTests.inputPathProperty + "/SAR/Synspective/GRD/STRIX-A_SL_GRD_GeoTIFF_202202-00075_2022-02-15T143911Z/PAR-20220215143910_SLGRD.xml");
    final static File inputSLGRDFolder = new File(SARTests.inputPathProperty + "/SAR/Synspective/GRD/STRIX-A_SL_GRD_GeoTIFF_202202-00075_2022-02-15T143911Z");

    final static MetadataValidator.Options options = new MetadataValidator.Options();

    public TestStriXGRDProductReader() {
        super(new StriXGRDProductReaderPlugIn());
    }

    @Before
    public void setUp() {
        // If any of the file does not exist: the test will be ignored
        assumeTrue(inputSMGRDMeta + " not found", TestData.checkAvailable(inputSMGRDMeta));
        assumeTrue(inputSMGRDFolder + " not found", TestData.checkAvailable(inputSMGRDFolder));
        assumeTrue(inputSLGRDMeta + " not found", TestData.checkAvailable(inputSLGRDMeta));
        assumeTrue(inputSLGRDFolder + " not found", TestData.checkAvailable(inputSLGRDFolder));

        options.validateOrbitStateVectors = false;
        options.validateSRGR = false;
        options.validateDopplerCentroids = false;
    }

    @Test
    public void testOpeningSM_GRD_Folder() throws Exception {
        Product prod = testReader(inputSMGRDFolder.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata(options);
        validator.validateBands(new String[] {"Amplitude_VV", "Intensity_VV"});
        // Intensity_VV must be built from Amplitude_VV, not the GeoTIFF band "band_1" (review B6/N1)
        validator.validateBandData();
    }

    @Test
    @STTM("SNAP-4412")
    public void smGrdRecordsProcessingTimeAndMapProjection() throws Exception {
        // review 3f: PROC_TIME was looked up on the wrong element; the warped GeoTIFF is EPSG:4326 on the ellipsoid
        final Product prod = testReader(inputSMGRDMeta.toPath());
        final org.esa.snap.core.datamodel.MetadataElement abs =
                org.esa.snap.engine_utilities.datamodel.AbstractMetadata.getAbstractedMetadata(prod);
        org.junit.Assert.assertEquals("18-NOV-2021 07:13:59.000000",
                abs.getAttributeUTC(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.PROC_TIME).format());
        org.junit.Assert.assertEquals("Geographic Lat/Lon (WGS84)",
                abs.getAttributeString(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.map_projection));
        org.junit.Assert.assertEquals(0,
                abs.getAttributeInt(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.is_terrain_corrected, 0));
    }

    @Test
    public void testOpeningSM_GRD_Metadata() throws Exception {
        Product prod = testReader(inputSMGRDMeta.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata(options);
        validator.validateBands(new String[] {"Amplitude_VV", "Intensity_VV"});
        // Intensity_VV must be built from Amplitude_VV, not the GeoTIFF band "band_1" (review B6/N1)
        validator.validateBandData();
    }

    @Test
    @Ignore("range spacing missing in metadata")
    public void testOpeningSL_GRD_Folder() throws Exception {
        Product prod = testReader(inputSLGRDFolder.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata(options);
        validator.validateBands(new String[] {"Amplitude_VV", "Intensity_VV"});
        validator.validateBandData();
    }

    @Test
    @Ignore("range spacing missing in metadata")
    public void testOpeningSL_GRD_Metadata() throws Exception {
        Product prod = testReader(inputSLGRDMeta.toPath());

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata(options);
        validator.validateBands(new String[] {"Amplitude_VV", "Intensity_VV"});
        validator.validateBandData();
    }

    /**
     * Zipped GRD products used to open with bands whose reads were a no-op, so every pixel was 0 (review B7).
     * The SL GRD folder is zipped into target/ and read back; its pixels must equal the unzipped product's.
     */
    @Test
    @STTM("SNAP-4412")
    public void testZippedGRDReadsTheSamePixelsAsTheFolder() throws Exception {
        final java.nio.file.Path zip = java.nio.file.Paths.get("target", "strix-grd-zip-test", "PAR-20220215143910_SLGRD.zip");
        java.nio.file.Files.createDirectories(zip.getParent());
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(java.nio.file.Files.newOutputStream(zip))) {
            final File[] files = inputSLGRDFolder.listFiles();
            assertNotNull(files);
            for (File f : files) {
                out.putNextEntry(new java.util.zip.ZipEntry(f.getName()));
                java.nio.file.Files.copy(f.toPath(), out);
                out.closeEntry();
            }
        }
        final Product zipped = new StriXGRDProductReaderPlugIn().createReaderInstance().readProductNodes(zip.toFile(), null);
        final Product folder = new StriXGRDProductReaderPlugIn().createReaderInstance().readProductNodes(inputSLGRDMeta, null);
        try {
            final org.esa.snap.core.datamodel.Band zb = zipped.getBand("Amplitude_VV");
            final org.esa.snap.core.datamodel.Band fb = folder.getBand("Amplitude_VV");
            assertNotNull(zb);
            assertNotNull(fb);
            final int w = fb.getRasterWidth(), h = fb.getRasterHeight();
            assertEquals(w, zb.getRasterWidth());
            assertEquals(h, zb.getRasterHeight());
            int nonZero = 0;
            for (java.awt.Rectangle r : new java.awt.Rectangle[]{
                    new java.awt.Rectangle(w / 2, h / 2, 64, 32), new java.awt.Rectangle(w - 40, h - 20, 40, 20)}) {
                final int[] zp = zb.getSourceImage().getData(r).getSamples(r.x, r.y, r.width, r.height, 0, (int[]) null);
                final int[] fp = fb.getSourceImage().getData(r).getSamples(r.x, r.y, r.width, r.height, 0, (int[]) null);
                assertArrayEquals("Amplitude_VV at " + r, fp, zp);
                for (int v : zp) {
                    if (v != 0) {
                        nonZero++;
                    }
                }
            }
            assertTrue("the compared pixels are all zero", nonZero > 0);
            // sub-sampled read through the reader's own path
            final int[] step = new int[16];
            zipped.getProductReader().readBandRasterData(zb, w / 2, h / 2, 4, 4,
                    org.esa.snap.core.datamodel.ProductData.createInstance(step), com.bc.ceres.core.ProgressMonitor.NULL);
            final int[] full = fb.getSourceImage().getData(new java.awt.Rectangle(w / 2, h / 2, 4, 4))
                    .getSamples(w / 2, h / 2, 4, 4, 0, (int[]) null);
            assertArrayEquals(full, step);
        } finally {
            zipped.dispose();
            folder.dispose();
        }
    }
}
