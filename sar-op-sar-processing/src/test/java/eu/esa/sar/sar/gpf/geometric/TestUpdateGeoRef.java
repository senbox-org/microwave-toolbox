package eu.esa.sar.sar.gpf.geometric;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.test.ProcessorTest;
import eu.esa.sar.commons.test.SARTests;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.engine_utilities.gpf.TestProcessor;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import java.io.File;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * Created by lveci on 24/10/2014.
 */
public class TestUpdateGeoRef extends ProcessorTest {

    private final static File inputFile = TestData.inputASAR_WSM;

    // testProcessing gates itself on inputFile;
    // testProcessAllALOS scans its own roots and skips via TestProcessor.

    private final static OperatorSpi spi = new UpdateGeoRefOp.Spi();

    private String[] exceptionExemptions = {};

    /**
     * Processes a product and compares it to processed product known to be correct
     *
     * @throws Exception general exception
     */
    @Test
    @STTM("SNAP-3719")
    public void testProcessing() throws Exception {
        assumeTrue(inputFile + " not found", inputFile.exists());
        try(final Product sourceProduct = TestUtils.readSourceProduct(inputFile)) {

            final UpdateGeoRefOp op = (UpdateGeoRefOp) spi.createOperator();
            assertNotNull(op);
            op.setSourceProduct(sourceProduct);

            // get targetProduct: execute initialize()
            final Product targetProduct = op.getTargetProduct();
            TestUtils.verifyProduct(targetProduct, true, true, true);

            final Band band = targetProduct.getBandAt(0);
            assertNotNull(band);

            // readPixels gets computeTiles to be executed
            final float[] floatValues = new float[4];
            band.readPixels(0, 0, 2, 2, floatValues, ProgressMonitor.NULL);

            // compare with expected outputs:
            final float[] expected = new float[]{446224.0f, 318096.0f, 403225.0f, 330625.0f};
            assertArrayEquals(Arrays.toString(floatValues), expected, floatValues, 0.0001f);

            final GeoCoding geoCoding = targetProduct.getSceneGeoCoding();
            final GeoPos geoPos = geoCoding.getGeoPos(new PixelPos(100, 100), null);
            //assertEquals(46.72579102050234, geoPos.getLat(), 0.00001);
            //assertEquals(10.359693240977476, geoPos.getLon(), 0.00001);
        }
    }

    /**
     * The operator's output is its latitude/longitude bands (the image bands are copies of the source).
     * They must agree with the source geocoding to within the terrain displacement and match the
     * recorded values.
     */
    @Test
    @STTM("SNAP-4397")
    public void testLatLonBands() throws Exception {
        assumeTrue(inputFile + " not found", inputFile.exists());
        try (final Product sourceProduct = TestUtils.readSourceProduct(inputFile)) {
            final UpdateGeoRefOp op = (UpdateGeoRefOp) spi.createOperator();
            op.setSourceProduct(sourceProduct);
            final Product targetProduct = op.getTargetProduct();

            final Band latBand = targetProduct.getBand(UpdateGeoRefOp.LATITUDE_BAND_NAME);
            final Band lonBand = targetProduct.getBand(UpdateGeoRefOp.LONGITUDE_BAND_NAME);
            assertNotNull(latBand);
            assertNotNull(lonBand);
            final double[] lat = new double[4];
            final double[] lon = new double[4];
            final int x0 = latBand.getRasterWidth() / 2, y0 = latBand.getRasterHeight() / 2;
            latBand.readPixels(x0, y0, 2, 2, lat, ProgressMonitor.NULL);
            lonBand.readPixels(x0, y0, 2, 2, lon, ProgressMonitor.NULL);

            final GeoCoding srcGeoCoding = sourceProduct.getSceneGeoCoding();
            for (int i = 0; i < 4; i++) {
                final GeoPos src = srcGeoCoding.getGeoPos(new PixelPos(x0 + i % 2 + 0.5, y0 + i / 2 + 0.5), null);
                assertEquals("lat near the source geocoding", src.getLat(), lat[i], 0.1);
                assertEquals("lon near the source geocoding", src.getLon(), lon[i], 0.1);
            }
            assertArrayEquals(Arrays.toString(lat), EXPECTED_LAT, lat, 1e-6);
            assertArrayEquals(Arrays.toString(lon), EXPECTED_LON, lon, 1e-6);
        }
    }

    private static final double[] EXPECTED_LAT = {46.514360821212655, 46.51442753374968, 46.51369502304544, 46.51382844829484};
    private static final double[] EXPECTED_LON = {9.902785520298815, 9.902306795972716, 9.902594288055205, 9.901636833558367};

    @Test
    public void testProcessAllALOS() throws Exception {
        TestProcessor testProcessor = SARTests.createTestProcessor();
        testProcessor.testProcessAllInPath(spi, SARTests.rootPathsALOS, "ALOS PALSAR CEOS", null, exceptionExemptions);
    }
}
