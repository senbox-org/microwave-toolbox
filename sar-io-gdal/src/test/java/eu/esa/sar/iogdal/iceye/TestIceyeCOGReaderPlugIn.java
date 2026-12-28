package eu.esa.sar.iogdal.iceye;

import eu.esa.sar.iogdal.AbstractProductReaderPlugInGDALTest;
import org.esa.snap.core.dataio.ProductReader;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class TestIceyeCOGReaderPlugIn extends AbstractProductReaderPlugInGDALTest {

    public TestIceyeCOGReaderPlugIn() {
        super(new IceyeCOGReaderPlugIn());
    }

    @Test
    public void testCreateReaderInstance() {
        ProductReader productReader = plugin.createReaderInstance();
        assertNotNull(productReader);
        assertTrue(productReader instanceof IceyeCOGReader);
    }

    @Test
    public void testGetFormatNames() {
        assertArrayEquals(new String[]{"ICEYE COG"}, plugin.getFormatNames());
    }

    @Test
    public void testGetDefaultFileExtensions() {
        assertArrayEquals(new String[]{ ".TIF", ".XML", ".JSON" }, plugin.getDefaultFileExtensions());
    }

    @Override
    protected String[] getValidPrimaryMetadataFileNames() {
        return new String[] {"ICEYE_XYZ_EXTENDED.xml", "ICEYE_XYZ_EXTENDED.json"};
    }

    @Override
    protected String[] getInvalidPrimaryMetadataFileNames() {
        return new String[] {"Iceye_xyz_extended.txt"};
    }

    /** No real AML/CPX product is available; the synthetic fixtures carry the ICEYE TIFF tags the plug-in checks. */
    @Test
    public void testValidDecodeQualification() throws Exception {
        for (String name : new String[]{"ICEYE_SYNTHETIC_LOOKLEFT_AML.tif", "ICEYE_SYNTHETIC_LOOKLEFT_CPX.tif"}) {
            isValidDecodeQualification(new File(getClass().getResource("/eu/esa/sar/iogdal/iceye/amlcpx/" + name).toURI()));
        }
    }

    /** The Open Data Initiative delivers ICEYE_*_GRD/_SLC as .tif plus a STAC .json. */
    @Test
    public void testValidDecodeQualificationOpenData() {
        isValidDecodeQualification(IceyeOpenDataFixtures.grdCog());
        isValidDecodeQualification(IceyeOpenDataFixtures.grdStacItem());
        isValidDecodeQualification(IceyeOpenDataFixtures.slcCog());
        isValidDecodeQualification(IceyeOpenDataFixtures.slcStacItem());
    }
}
