package org.jlinda.nest.gpf;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.dem.ElevationModelDescriptor;
import org.esa.snap.core.dataop.dem.ElevationModelRegistry;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.jlinda.core.geom.DemReadException;
import org.junit.Test;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.util.TestUtils;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.concurrent.CancellationException;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class SubtRefDemOpTest {

    private final static OperatorSpi spi = new SubtRefDemOp.Spi();

    @Test
    @STTM("SNAP-3827")
    public void testDualPolInput() throws IOException {

        Product srcProduct = createDualPolProduct();

        SubtRefDemOp op = (SubtRefDemOp) spi.createOperator();
        op.setSourceProduct(srcProduct);
        op.setParameter("orbitDegree", 3);
        op.setParameter("demName", "SRTM 3Sec");
        op.setParameter("tileExtensionPercent", "20");
        Product trgProduct = op.getTargetProduct();

        assertNotNull(trgProduct);
        assertNotNull(trgProduct.getBand("i_ifg_VV_10Jul2018_22Jul2018"));
        assertNotNull(trgProduct.getBand("q_ifg_VV_10Jul2018_22Jul2018"));
        assertNotNull(trgProduct.getBand("coh_IW1_VV_10Jul2018_22Jul2018"));
        assertNotNull(trgProduct.getBand("i_ifg_VH_10Jul2018_22Jul2018"));
        assertNotNull(trgProduct.getBand("q_ifg_VH_10Jul2018_22Jul2018"));
        assertNotNull(trgProduct.getBand("coh_IW1_VH_10Jul2018_22Jul2018"));

        assertNotNull(trgProduct.getBand("i_ifg_VH_10Jul2018_27Aug2018"));
        assertNotNull(trgProduct.getBand("q_ifg_VH_10Jul2018_27Aug2018"));
        assertNotNull(trgProduct.getBand("coh_IW1_VH_10Jul2018_27Aug2018"));
        assertNotNull(trgProduct.getBand("i_ifg_VV_10Jul2018_27Aug2018"));
        assertNotNull(trgProduct.getBand("q_ifg_VV_10Jul2018_27Aug2018"));
        assertNotNull(trgProduct.getBand("coh_IW1_VV_10Jul2018_27Aug2018"));

        assertNotNull(trgProduct.getBand("i_ifg_VV_10Jul2018_20Sep2018"));
        assertNotNull(trgProduct.getBand("q_ifg_VV_10Jul2018_20Sep2018"));
        assertNotNull(trgProduct.getBand("coh_IW1_VV_10Jul2018_20Sep2018"));
        assertNotNull(trgProduct.getBand("i_ifg_VH_10Jul2018_20Sep2018"));
        assertNotNull(trgProduct.getBand("q_ifg_VH_10Jul2018_20Sep2018"));
        assertNotNull(trgProduct.getBand("coh_IW1_VH_10Jul2018_20Sep2018"));
    }

    @Test
    @STTM("SNAP-3829")
    public void testMultiReferenceInput() throws IOException {

        Product srcProduct = createMultiRefProduct();

        SubtRefDemOp op = (SubtRefDemOp) spi.createOperator();
        op.setSourceProduct(srcProduct);
        op.setParameter("orbitDegree", 3);
        op.setParameter("demName", "SRTM 3Sec");
        op.setParameter("tileExtensionPercent", "20");
        Product trgProduct = op.getTargetProduct();

        assertNotNull(trgProduct);
        assertNotNull(trgProduct.getBand("i_ifg_VV_19Oct2016_12Nov2016"));
        assertNotNull(trgProduct.getBand("q_ifg_VV_19Oct2016_12Nov2016"));
        assertNotNull(trgProduct.getBand("coh_IW1_VV_19Oct2016_12Nov2016"));
        assertNotNull(trgProduct.getBand("i_ifg_VV_19Oct2016_12Nov2016"));
        assertNotNull(trgProduct.getBand("q_ifg_VV_19Oct2016_12Nov2016"));
        assertNotNull(trgProduct.getBand("coh_IW1_VV_19Oct2016_12Nov2016"));

        assertNotNull(trgProduct.getBand("i_ifg_VV_12Nov2016_06Dec2016"));
        assertNotNull(trgProduct.getBand("q_ifg_VV_12Nov2016_06Dec2016"));
        assertNotNull(trgProduct.getBand("coh_IW1_VV_12Nov2016_06Dec2016"));
        assertNotNull(trgProduct.getBand("i_ifg_VH_12Nov2016_06Dec2016"));
        assertNotNull(trgProduct.getBand("q_ifg_VH_12Nov2016_06Dec2016"));
        assertNotNull(trgProduct.getBand("coh_IW1_VH_12Nov2016_06Dec2016"));
    }

    private static final String DEM_NAME = "SubtRefDem test DEM";
    private static Exception demFailure;
    private static boolean demInvalid;

    /** A DEM that cannot be read must stop the run instead of leaving the interferogram empty. */
    @Test
    @STTM("SNAP-4411")
    public void testDemFailureStopsTheRun() throws Exception {
        final ElevationModelDescriptor[] descriptor = new ElevationModelDescriptor[1];
        final InvocationHandler handler = (proxy, m, args) -> {
            switch (m.getName()) {
                case "createDem": return Proxy.newProxyInstance(SubtRefDemOpTest.class.getClassLoader(),
                        new Class<?>[]{ElevationModel.class}, Proxy.getInvocationHandler(proxy));
                case "getDescriptor": return descriptor[0];
                case "getName": return DEM_NAME;
                case "getNoDataValue": return -32768f;
                case "getTileWidthInDegrees": return 1;
                case "getTileWidth": case "getTileHeight": return 1200;
                case "getNumXTiles": return 360;
                case "getNumYTiles": return 180;
                case "canBeDownloaded": return false;
                case "getIndex": {
                    final GeoPos g = (GeoPos) args[0];
                    return demInvalid ? new PixelPos(Double.NaN, Double.NaN)
                            : new PixelPos((g.lon + 180) * 1200, (90 - g.lat) * 1200);
                }
                case "getGeoPos": {
                    final PixelPos p = (PixelPos) args[0];
                    return new GeoPos(90 - p.y / 1200, p.x / 1200 - 180);
                }
                case "getElevation": case "getSample":
                    if (demFailure != null) {
                        throw demFailure;
                    }
                    return 100.0;
                case "equals": return proxy == args[0];
                case "hashCode": return System.identityHashCode(proxy);
                case "toString": return DEM_NAME;
                default: return null;
            }
        };
        descriptor[0] = (ElevationModelDescriptor) Proxy.newProxyInstance(SubtRefDemOpTest.class.getClassLoader(),
                new Class<?>[]{ElevationModelDescriptor.class}, handler);
        ElevationModelRegistry.getInstance().addDescriptor(descriptor[0]);
        try {
            demFailure = null;
            demInvalid = false;
            readInterferogram();

            demFailure = new IOException("tile download failed");
            try {
                readInterferogram();
                fail("the DEM failure was hidden");
            } catch (DemReadException e) {
                assertSame(demFailure, e.getCause());
            }

            demFailure = new CancellationException();
            try {
                readInterferogram();
                fail("the cancellation was hidden");
            } catch (CancellationException e) {
                assertSame(demFailure, e);
            }

            demFailure = null;
            demInvalid = true;
            try {
                readInterferogram();
                fail("a DEM without a position was used");
            } catch (OperatorException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("The selected DEM has no overlap with the image"));
            }
        } finally {
            ElevationModelRegistry.getInstance().removeDescriptor(descriptor[0]);
        }
    }

    private static void readInterferogram() throws Exception {
        final SubtRefDemOp op = (SubtRefDemOp) spi.createOperator();
        op.setSourceProduct(createDualPolProduct());
        op.setParameter("orbitDegree", 3);
        op.setParameter("demName", DEM_NAME);
        op.setParameter("tileExtensionPercent", "20");
        op.getTargetProduct().getBand("i_ifg_VV_10Jul2018_22Jul2018").readPixels(0, 0, 10, 10, new float[100]);
    }

    /**
     * Create a dummy dual-pol product
     */
    private static Product createDualPolProduct() throws IOException {

        int size = 10;
        final Product testProduct = TestUtils.createProduct("SLC", size, size);
        TestUtils.createBand(testProduct, "i_ifg_IW1_VV_10Jul2018_22Jul2018", ProductData.TYPE_FLOAT32,
                Unit.REAL, size, size, true);
        TestUtils.createBand(testProduct, "q_ifg_IW1_VV_10Jul2018_22Jul2018", ProductData.TYPE_FLOAT32,
                Unit.IMAGINARY, size, size, true);
        TestUtils.createBand(testProduct, "coh_IW1_VV_10Jul2018_22Jul2018", ProductData.TYPE_FLOAT32,
                Unit.COHERENCE, size, size, true);
        TestUtils.createBand(testProduct, "i_ifg_IW1_VH_10Jul2018_22Jul2018", ProductData.TYPE_FLOAT32,
                Unit.REAL, size, size, true);
        TestUtils.createBand(testProduct, "q_ifg_IW1_VH_10Jul2018_22Jul2018", ProductData.TYPE_FLOAT32,
                Unit.IMAGINARY, size, size, true);
        TestUtils.createBand(testProduct, "coh_IW1_VH_10Jul2018_22Jul2018", ProductData.TYPE_FLOAT32,
                Unit.COHERENCE, size, size, true);

        TestUtils.createBand(testProduct, "i_ifg_IW1_VV_10Jul2018_27Aug2018", ProductData.TYPE_FLOAT32,
                Unit.REAL, size, size, true);
        TestUtils.createBand(testProduct, "q_ifg_IW1_VV_10Jul2018_27Aug2018", ProductData.TYPE_FLOAT32,
                Unit.IMAGINARY, size, size, true);
        TestUtils.createBand(testProduct, "coh_IW1_VV_10Jul2018_27Aug2018", ProductData.TYPE_FLOAT32,
                Unit.COHERENCE, size, size, true);
        TestUtils.createBand(testProduct, "i_ifg_IW1_VH_10Jul2018_27Aug2018", ProductData.TYPE_FLOAT32,
                Unit.REAL, size, size, true);
        TestUtils.createBand(testProduct, "q_ifg_IW1_VH_10Jul2018_27Aug2018", ProductData.TYPE_FLOAT32,
                Unit.IMAGINARY, size, size, true);
        TestUtils.createBand(testProduct, "coh_IW1_VH_10Jul2018_27Aug2018", ProductData.TYPE_FLOAT32,
                Unit.COHERENCE, size, size, true);

        TestUtils.createBand(testProduct, "i_ifg_IW1_VV_10Jul2018_20Sep2018", ProductData.TYPE_FLOAT32,
                Unit.REAL, size, size, true);
        TestUtils.createBand(testProduct, "q_ifg_IW1_VV_10Jul2018_20Sep2018", ProductData.TYPE_FLOAT32,
                Unit.IMAGINARY, size, size, true);
        TestUtils.createBand(testProduct, "coh_IW1_VV_10Jul2018_20Sep2018", ProductData.TYPE_FLOAT32,
                Unit.COHERENCE, size, size, true);
        TestUtils.createBand(testProduct, "i_ifg_IW1_VH_10Jul2018_20Sep2018", ProductData.TYPE_FLOAT32,
                Unit.REAL, size, size, true);
        TestUtils.createBand(testProduct, "q_ifg_IW1_VH_10Jul2018_20Sep2018", ProductData.TYPE_FLOAT32,
                Unit.IMAGINARY, size, size, true);
        TestUtils.createBand(testProduct, "coh_IW1_VH_10Jul2018_20Sep2018", ProductData.TYPE_FLOAT32,
                Unit.COHERENCE, size, size, true);

        AbstractMetadataIO.Load(testProduct, testProduct.getMetadataRoot(), new File("src/test/resources/dualPolMetadata.xml"));

        setGeocoding(testProduct);

        return testProduct;
    }

    private static void setGeocoding(final Product testProduct) {
        final TiePointGrid latGrid = new TiePointGrid(OperatorUtils.TPG_LATITUDE, 2, 2, 0.0f, 0.0f,
                10, 10,
                new float[]{30.79669952392578f, 30.947656631469727f, 31.480817794799805f, 31.631608963012695f});

        final TiePointGrid lonGrid = new TiePointGrid(OperatorUtils.TPG_LONGITUDE, 2, 2, 0.0f, 0.0f,
                10, 10,
                new float[]{34.09899139404297f, 35.03065872192383f, 33.944305419921875f, 34.88310241699219f},
                TiePointGrid.DISCONT_AT_360);

        for (TiePointGrid tpg : testProduct.getTiePointGrids()) {
            testProduct.removeTiePointGrid(tpg);
        }

        final TiePointGeoCoding tpGeoCoding = new TiePointGeoCoding(latGrid, lonGrid);
        testProduct.addTiePointGrid(latGrid);
        testProduct.addTiePointGrid(lonGrid);
        testProduct.setSceneGeoCoding(tpGeoCoding);
    }

    private Product createMultiRefProduct() throws IOException {

        int size = 10;
        final Product testProduct = TestUtils.createProduct("SLC", size, size);

        TestUtils.createBand(testProduct, "i_ifg_IW1_VV_19Oct2016_12Nov2016", ProductData.TYPE_FLOAT32,
                Unit.REAL, size, size, true);
        TestUtils.createBand(testProduct, "q_ifg_IW1_VV_19Oct2016_12Nov2016", ProductData.TYPE_FLOAT32,
                Unit.IMAGINARY, size, size, true);
        TestUtils.createBand(testProduct, "coh_IW1_VV_19Oct2016_12Nov2016", ProductData.TYPE_FLOAT32,
                Unit.COHERENCE, size, size, true);
        TestUtils.createBand(testProduct, "i_ifg_IW1_VH_19Oct2016_12Nov2016", ProductData.TYPE_FLOAT32,
                Unit.REAL, size, size, true);
        TestUtils.createBand(testProduct, "q_ifg_IW1_VH_19Oct2016_12Nov2016", ProductData.TYPE_FLOAT32,
                Unit.IMAGINARY, size, size, true);
        TestUtils.createBand(testProduct, "coh_IW1_VH_19Oct2016_12Nov2016", ProductData.TYPE_FLOAT32,
                Unit.COHERENCE, size, size, true);

        TestUtils.createBand(testProduct, "i_ifg_IW1_VV_12Nov2016_06Dec2016", ProductData.TYPE_FLOAT32,
                Unit.REAL, size, size, true);
        TestUtils.createBand(testProduct, "q_ifg_IW1_VV_12Nov2016_06Dec2016", ProductData.TYPE_FLOAT32,
                Unit.IMAGINARY, size, size, true);
        TestUtils.createBand(testProduct, "coh_IW1_VV_12Nov2016_06Dec2016", ProductData.TYPE_FLOAT32,
                Unit.COHERENCE, size, size, true);
        TestUtils.createBand(testProduct, "i_ifg_IW1_VH_12Nov2016_06Dec2016", ProductData.TYPE_FLOAT32,
                Unit.REAL, size, size, true);
        TestUtils.createBand(testProduct, "q_ifg_IW1_VH_12Nov2016_06Dec2016", ProductData.TYPE_FLOAT32,
                Unit.IMAGINARY, size, size, true);
        TestUtils.createBand(testProduct, "coh_IW1_VH_12Nov2016_06Dec2016", ProductData.TYPE_FLOAT32,
                Unit.COHERENCE, size, size, true);

        AbstractMetadataIO.Load(testProduct, testProduct.getMetadataRoot(), new File("src/test/resources/multiRefMetadata.xml"));

        return testProduct;
    }
}
