/*
 * Copyright (C) 2014 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.insar.gpf.coregistration;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataio.ProductSubsetBuilder;
import org.esa.snap.core.dataio.ProductSubsetDef;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit test for GCPSelectionOp.
 */
public class TestCrossCorrelationOp {

    static {
        TestUtils.initTestEnvironment();
    }
    private final static OperatorSpi spi = new CrossCorrelationOp.Spi();

    @Test
    public void testSpiCreatesOperator() {
        final CrossCorrelationOp op = (CrossCorrelationOp) spi.createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = CrossCorrelationOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Cross-Correlation", md.alias());
    }

    @Test
    public void testOperator() throws Exception {

        final Product product = createTestReferenceProduct(200, 200);

        final ProductNodeGroup<Placemark> referenceGcpGroup = GCPManager.instance().getGcpGroup(product.getBandAt(0));
        assertTrue(referenceGcpGroup.getNodeCount() == 1);

        final CrossCorrelationOp op = (CrossCorrelationOp) spi.createOperator();
        assertNotNull(op);

        op.setSourceProduct(product);
        op.setTestParameters("32", "32", "2", "2", 2, 0.5);

        // get targetProduct gets initialize to be executed
        final Product targetProduct = op.getTargetProduct();
        assertNotNull(targetProduct);

        final Band band = targetProduct.getBandAt(1);
        assertNotNull(band);

        // readPixels gets computeTiles to be executed
        float[] floatValues = new float[1600];
        band.readPixels(0, 0, 40, 40, floatValues, ProgressMonitor.NULL);

        final ProductNodeGroup<Placemark> targetGcpGroup = GCPManager.instance().getGcpGroup(targetProduct.getBandAt(1));

    }

    private static Product createTestReferenceProduct(int w, int h) {

        final Product product = new Product("p", "ASA_IMP_1P", w, h);

        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.coregistered_stack, 1);

        // create a band: sinc function centre is at (19, 19)
        final Band band = product.addBand("amplitude_ref", ProductData.TYPE_FLOAT32);
        band.setUnit(Unit.AMPLITUDE);
        final float[] floatValues = new float[w * h];
        int i;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                i = y * w + x;
                floatValues[i] = sinc((float) (x - w / 2 + 1) / 4.0f) * sinc((float) (y - h / 2 + 1) / 4.0f);
            }
        }
        band.setData(ProductData.createInstance(floatValues));

        final Band secBand = createTestSecondaryBand(w, h);
        product.addBand(secBand);

        // create lat/lon tie point grids
        final float[] lat = new float[w * h];
        final float[] lon = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                i = y * w + x;
                lon[i] = 13.20f;
                lat[i] = 51.60f;
            }
        }
        final TiePointGrid latGrid = new TiePointGrid(OperatorUtils.TPG_LATITUDE, w, h, 0, 0, 1, 1, lat);
        final TiePointGrid lonGrid = new TiePointGrid(OperatorUtils.TPG_LONGITUDE, w, h, 0, 0, 1, 1, lon);
        product.addTiePointGrid(latGrid);
        product.addTiePointGrid(lonGrid);

        // create Geo coding
        product.setSceneGeoCoding(new TiePointGeoCoding(latGrid, lonGrid));

        // create GCP
        final ProductNodeGroup<Placemark> referenceGcpGroup = GCPManager.instance().getGcpGroup(band);
        final Placemark pin1 = Placemark.createPointPlacemark(
                GcpDescriptor.getInstance(),
                "gcp_1",
                "GCP 1",
                "",
                new PixelPos(19.0f, 19.0f),
                new GeoPos(lat[w * h / 2], lon[w * h / 2]),
                product.getSceneGeoCoding());

        referenceGcpGroup.add(pin1);

        return product;
    }

    private static Band createTestSecondaryBand(int w, int h) {

        // create a band: sinc function centre is at (16, 21)
        final Band band = new Band("amplitude_sec", ProductData.TYPE_FLOAT32, w, h);
        band.setUnit(Unit.AMPLITUDE);
        float[] floatValues = new float[w * h];
        int i;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                i = y * w + x;
                floatValues[i] = sinc((float) (x - w / 2 + 4) / 4.0f) * sinc((float) (y - h / 2 - 1) / 4.0f);
            }
        }
        band.setData(ProductData.createInstance(floatValues));

        return band;
    }

    private static float sinc(float x) {

        if (Float.compare(x, 0.0f) == 0) {
            return 0.0f;
        } else {
            return (float) (Math.sin(x * Constants.PI) / (x * Constants.PI));
        }
    }

    /**
     * Two spotlight products of one place seldom have the same line interval. With 3 % between them the offset
     * runs from -60 to +60 lines around the one CreateStack removes, and a 64-line window finds nothing there
     * when it starts at the reference position. The orbits say where each point is.
     */
    @Test
    public void testDifferentLineIntervals() throws Exception {
        final int w = 256, h = 4000;
        final double secondaryLineTime = 1.03 * SyntheticScene.LINE_TIME;
        final CreateStackOp stack = (CreateStackOp) new CreateStackOp.Spi().createOperator();
        stack.setSourceProducts(texturedScene(w, h, SyntheticScene.LINE_TIME), texturedScene(w, h, secondaryLineTime));
        stack.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        final Product stackProduct = stack.getTargetProduct();
        final int offset = AbstractMetadata.getAbstractedMetadata(stackProduct).getElement("Orbit_Offsets")
                .getElementAt(0).getAttributeInt("init_offset_Y");

        final CrossCorrelationOp op = (CrossCorrelationOp) spi.createOperator();
        op.setSourceProduct(stackProduct);
        op.setParameter("numGCPtoGenerate", 200);
        op.setParameter("applyFineRegistration", false);
        op.setTestParameters("64", "64", "4", "4", 10, 0.5);
        final Product target = op.getTargetProduct();
        final Band secondary = target.getBandAt(2);
        secondary.readPixels(0, 0, 10, 10, new float[100], ProgressMonitor.NULL);

        final ProductNodeGroup<Placemark> reference = GCPManager.instance().getGcpGroup(target.getBandAt(0));
        final ProductNodeGroup<Placemark> found = GCPManager.instance().getGcpGroup(secondary);
        int good = 0, early = 0, late = 0;
        for (int i = 0; i < found.getNodeCount(); i++) {
            final PixelPos ref = reference.get(found.get(i).getName()).getPixelPos();
            final PixelPos sec = found.get(i).getPixelPos();
            if (Math.abs(sec.x - ref.x) < 1.5 && Math.abs(sec.y + offset - ref.y / 1.03) < 1.5) {
                good++;
                if (ref.y < h * 0.15) early++;
                if (ref.y > h * 0.85) late++;
            }
        }
        assertTrue(good + " good of " + found.getNodeCount(), good > 0.9 * found.getNodeCount());
        assertTrue("first lines: " + early, early > 8);
        assertTrue("last lines: " + late, late > 8);
    }

    /**
     * Subset moves the reference's metadata to the cut but leaves the secondary's, so in a stack cut after
     * CreateStack the orbits put every point off by the origin of the cut. The reference positions, right up
     * to the drift, have to be used there.
     */
    @Test
    public void testStackCutAfterCreateStack() throws Exception {
        final int w = 256, h = 1600;
        final Product stackProduct = stack(texturedScene(w, h, SyntheticScene.LINE_TIME),
                texturedScene(w, h, SyntheticScene.LINE_TIME));
        final ProductSubsetDef cut = new ProductSubsetDef();
        cut.setRegion(0, 500, w, 800);
        cut.setIgnoreMetadata(false);
        final Product subset = ProductSubsetBuilder.createProductSubset(stackProduct, cut, "cut", "");
        assertEquals("the cut has its own first line time", 0.5, 86400 * (
                AbstractMetadata.getAbstractedMetadata(subset).getAttributeUTC(AbstractMetadata.first_line_time).getMJD()
                - AbstractMetadata.getAbstractedMetadata(stackProduct).getAttributeUTC(AbstractMetadata.first_line_time).getMJD()), 1e-3);

        assertGcpsOnReferencePositions(correlate(subset));
    }

    /** After Warp the secondary lies on the reference grid, whatever the offset was that CreateStack removed. */
    @Test
    public void testStackThatIsAlreadyWarped() throws Exception {
        final int w = 256, h = 4000;
        final Product stackProduct = stack(texturedScene(w, h, SyntheticScene.LINE_TIME),
                texturedScene(w, h, 1.03 * SyntheticScene.LINE_TIME));
        for (String part : new String[]{"i_", "q_"}) {
            Band ref = null, sec = null;
            for (Band band : stackProduct.getBands()) {
                if (band.getName().startsWith(part)) {
                    if (band.getName().contains("_sec")) sec = band; else ref = band;
                }
            }
            sec.setSourceImage(ref.getSourceImage());
        }
        AbstractMetadata.getBandAbsMetadata(AbstractMetadata.getAbstractedMetadata(stackProduct),
                stackProduct.getBandAt(2).getName(), true).addElement(new MetadataElement("WarpData"));

        assertGcpsOnReferencePositions(correlate(stackProduct));
    }

    private static Product stack(final Product... products) {
        final CreateStackOp stack = (CreateStackOp) new CreateStackOp.Spi().createOperator();
        stack.setSourceProducts(products);
        stack.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        return stack.getTargetProduct();
    }

    private static Product correlate(final Product stack) throws Exception {
        final CrossCorrelationOp op = (CrossCorrelationOp) spi.createOperator();
        op.setSourceProduct(stack);
        op.setParameter("numGCPtoGenerate", 200);
        op.setParameter("applyFineRegistration", false);
        op.setTestParameters("64", "64", "4", "4", 10, 0.5);
        final Product target = op.getTargetProduct();
        target.getBandAt(2).readPixels(0, 0, 10, 10, new float[100], ProgressMonitor.NULL);
        return target;
    }

    private static void assertGcpsOnReferencePositions(final Product target) {
        final ProductNodeGroup<Placemark> reference = GCPManager.instance().getGcpGroup(target.getBandAt(0));
        final ProductNodeGroup<Placemark> found = GCPManager.instance().getGcpGroup(target.getBandAt(2));
        int good = 0;
        for (int i = 0; i < found.getNodeCount(); i++) {
            final PixelPos ref = reference.get(found.get(i).getName()).getPixelPos();
            final PixelPos sec = found.get(i).getPixelPos();
            if (Math.abs(sec.x - ref.x) < 1.5 && Math.abs(sec.y - ref.y) < 1.5) {
                good++;
            }
        }
        assertTrue(good + " good of " + found.getNodeCount(), good > 100 && good > 0.9 * found.getNodeCount());
    }

    /** Complex samples whose magnitude is a random texture fixed to the ground, about 4 samples by 5 ms fine. */
    private static Product texturedScene(final int w, final int h, final double lineTime) throws Exception {
        final Product product = SyntheticScene.create(w, h, lineTime);
        final float[] real = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                real[y * w + x] = texture(x / 4.0, y * lineTime / 5e-3);
            }
        }
        final Band i = product.addBand("i_VV", ProductData.TYPE_FLOAT32);
        i.setUnit(Unit.REAL);
        i.setData(ProductData.createInstance(real));
        final Band q = product.addBand("q_VV", ProductData.TYPE_FLOAT32);
        q.setUnit(Unit.IMAGINARY);
        q.setData(ProductData.createInstance(real.clone()));
        return product;
    }

    private static float texture(final double u, final double v) {
        final int i = (int) u, j = (int) v;
        final double a = u - i, b = v - j;
        return (float) ((1 - a) * (1 - b) * noise(i, j) + a * (1 - b) * noise(i + 1, j)
                + (1 - a) * b * noise(i, j + 1) + a * b * noise(i + 1, j + 1));
    }

    private static double noise(final int i, final int j) {
        return 1 + 10 * new java.util.Random(i * 7919L + j * 104729L * 31).nextDouble();
    }
}
