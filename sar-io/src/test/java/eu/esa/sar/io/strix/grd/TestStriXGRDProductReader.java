
package eu.esa.sar.io.strix.grd;

import eu.esa.sar.commons.test.MetadataValidator;
import eu.esa.sar.commons.test.ProductValidator;
import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.SARTests;
import org.esa.snap.core.datamodel.Product;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assume.assumeTrue;

/**
 * Test Product Reader.
 *
 */
public class TestStriXGRDProductReader extends ReaderTest {

    final static Path inputSMGRDMeta = Path.of(SARTests.inputPathProperty + "/SAR/Synspective/GRD/STRIX-A_SM_GRD_GeoTIFF_202111_044_2021-11-11T133724Z/PAR-20211111133724_SMGRD.xml");
    final static Path inputSMGRDFolder = Path.of(SARTests.inputPathProperty + "/SAR/Synspective/GRD/STRIX-A_SM_GRD_GeoTIFF_202111_044_2021-11-11T133724Z");

    final static Path inputSLGRDMeta = Path.of(SARTests.inputPathProperty + "/SAR/Synspective/GRD/STRIX-A_SL_GRD_GeoTIFF_202202-00075_2022-02-15T143911Z/PAR-20220215143910_SLGRD.xml");
    final static Path inputSLGRDFolder = Path.of(SARTests.inputPathProperty + "/SAR/Synspective/GRD/STRIX-A_SL_GRD_GeoTIFF_202202-00075_2022-02-15T143911Z");

    final static MetadataValidator.Options options = new MetadataValidator.Options();

    public TestStriXGRDProductReader() {
        super(new StriXGRDProductReaderPlugIn());
    }

    @Before
    public void setUp() {
        // If any of the file does not exist: the test will be ignored
        assumeTrue(inputSMGRDMeta + " not found", Files.exists(inputSMGRDMeta));
        assumeTrue(inputSMGRDFolder + " not found", Files.exists(inputSMGRDFolder));
        assumeTrue(inputSLGRDMeta + " not found", Files.exists(inputSLGRDMeta));
        assumeTrue(inputSLGRDFolder + " not found", Files.exists(inputSLGRDFolder));

        options.validateOrbitStateVectors = false;
        options.validateSRGR = false;
        options.validateDopplerCentroids = false;
    }

    @Test
    public void testOpeningSM_GRD_Folder() throws Exception {
        Product prod = testReader(inputSMGRDFolder);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata(options);
        validator.validateBands(new String[] {"Amplitude_VV", "Intensity_VV"});
        validator.validateBandData();
    }

    @Test
    public void testOpeningSM_GRD_Metadata() throws Exception {
        Product prod = testReader(inputSMGRDMeta);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata(options);
        validator.validateBands(new String[] {"Amplitude_VV", "Intensity_VV"});
        validator.validateBandData();
    }

    @Test
    @Ignore("range spacing missing in metadata")
    public void testOpeningSL_GRD_Folder() throws Exception {
        Product prod = testReader(inputSLGRDFolder);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata(options);
        validator.validateBands(new String[] {"Amplitude_VV", "Intensity_VV"});
        validator.validateBandData();
    }

    @Test
    @Ignore("range spacing missing in metadata")
    public void testOpeningSL_GRD_Metadata() throws Exception {
        Product prod = testReader(inputSLGRDMeta);

        final ProductValidator validator = new ProductValidator(prod);
        validator.validateProduct();
        validator.validateMetadata(options);
        validator.validateBands(new String[] {"Amplitude_VV", "Intensity_VV"});
        validator.validateBandData();
    }
}
