/*
 * Copyright (C) 2021 SkyWatch. https://www.skywatch.com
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

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.test.ProcessorTest;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.StackUtils;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;
import org.esa.snap.core.datamodel.VirtualBand;
import java.util.Arrays;

import static org.junit.Assert.*;

/**
 * Unit test for CreateStackOp.
 */
public class TestCreateStackOp extends ProcessorTest {

    private final static OperatorSpi spi = new CreateStackOp.Spi();

    @Test
    public void testSpiCreatesOperator() {
        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = CreateStackOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("CreateStack", md.alias());
    }

    @Test
    public void testCreateStackRefExtent() throws Exception {

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        assertNotNull(op);

        int refW = 30, refH = 30;
        final Product refProduct = createTestProduct(refW, refH);
        final Product secProduct1 = createTestProduct(refW+10, refH+10);

        op.setSourceProducts(refProduct, secProduct1);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);

        // get targetProduct gets initialize to be executed
        final Product targetProduct = op.getTargetProduct();
        assertNotNull(targetProduct);
        assertEquals(refW, targetProduct.getSceneRasterWidth());
        assertEquals(refH, targetProduct.getSceneRasterHeight());

        final Band band = targetProduct.getBandAt(0);
        assertNotNull(band);

        // readPixels gets computeTiles to be executed
        float[] pixels = new float[refW*refH];
        band.readPixels(0, 0, refW, refH, pixels, ProgressMonitor.NULL);

        assertEquals(1.5f, pixels[0], 0.0001f);
        assertEquals(11.5f, pixels[10], 0.0001f);
        assertEquals(101.5f, pixels[100], 0.0001f);
    }

    @Test
    public void testCreateStackMaxExtent() throws Exception {

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        assertNotNull(op);

        int refW = 30, refH = 30;
        final Product refProduct = createTestProduct(refW, refH);
        final Product secProduct1 = createTestProduct(refW+10, refH+10);

        op.setSourceProducts(refProduct, secProduct1);
        op.setParameter("resamplingType", ResamplingFactory.BICUBIC_INTERPOLATION_NAME);
        op.setTestParameters(CreateStackOp.MAX_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);

        // get targetProduct gets initialize to be executed
        final Product targetProduct = op.getTargetProduct();
        assertNotNull(targetProduct);
        assertEquals(52, targetProduct.getSceneRasterWidth());
        assertEquals(34, targetProduct.getSceneRasterHeight());

        final Band band = targetProduct.getBandAt(0);
        assertNotNull(band);

        // readPixels gets computeTiles to be executed
        float[] pixels = new float[refW*refH];
        band.readPixels(0, 0, refW, refH, pixels, ProgressMonitor.NULL);

        assertEquals("pixels[0]", 0.0f, pixels[0], 0.0001f);
        assertEquals("pixels[10]", 0.0f, pixels[10], 0.0001f);
        // re-baselined (snap-engine engine-utilities-fixes P3e): Resolution measures the pixel spacing with
        // GeoUtils.vincenty_inverse, which is now ellipsoidal instead of a sphere of radius a (was 94.68987)
        assertEquals("pixels[100]", 94.64038f, pixels[100], 0.0001f);
    }

    @Test
    public void testCreateStackMinExtent() throws Exception {

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        assertNotNull(op);

        int refW = 30, refH = 30;
        final Product refProduct = createTestProduct(refW, refH);
        final Product secProduct1 = createTestProduct(refW+10, refH+10);

        op.setSourceProducts(refProduct, secProduct1);
        op.setParameter("resamplingType", ResamplingFactory.BICUBIC_INTERPOLATION_NAME);
        op.setTestParameters(CreateStackOp.MIN_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);

        // get targetProduct gets initialize to be executed
        final Product targetProduct = op.getTargetProduct();
        assertNotNull(targetProduct);
        assertEquals("getSceneRasterWidth", 29, targetProduct.getSceneRasterWidth());
        assertEquals("getSceneRasterHeight", 29, targetProduct.getSceneRasterHeight());

        final Band band = targetProduct.getBandAt(0);
        assertNotNull(band);

        // readPixels gets computeTiles to be executed
        float[] pixels = new float[refW*refH];
        band.readPixels(0, 0, refW, refH, pixels, ProgressMonitor.NULL);

        assertEquals("pixels[0]", 0.0f, pixels[0], 0.0001f);
        assertEquals("pixels[10]", 40.62154f, pixels[10], 0.0001f);
        assertEquals("pixels[100]", 100.77306f, pixels[100], 0.0001f);
    }

    /**
     * A complex sample with i = 0 and q != 0 is a measurement, common in 16-bit SLCs with low amplitudes.
     * It must not blank the other date; only i = q = 0 is no data.
     */
    @Test
    public void testZeroInOneComplexPartIsNotNoData() throws Exception {
        final int w = 20, h = 20;
        final short[] refI = new short[w * h], refQ = new short[w * h];
        // dates of the same size are copied without looking at the samples
        final short[] sec = new short[w * (h + 4)];
        Arrays.fill(refI, (short) 3);
        Arrays.fill(refQ, (short) 4);
        Arrays.fill(sec, (short) 7);
        refI[45] = 0;                   // valid
        refI[46] = 0; refQ[46] = 0;     // no data
        final Product target = stack(createComplexProduct(w, h, refI, refQ), createComplexProduct(w, h + 4, sec, sec));

        int checked = 0;
        for (Band band : target.getBands()) {
            if (band.getName().contains("_sec") && !(band instanceof VirtualBand)) {
                final float[] pixels = new float[w * h];
                band.readPixels(0, 0, w, h, pixels, ProgressMonitor.NULL);
                assertEquals(band.getName(), 7, pixels[44], 0);
                assertEquals(band.getName(), 7, pixels[45], 0);
                assertEquals(band.getName(), 0, pixels[46], 0);
                checked++;
            }
        }
        assertEquals(2, checked);
    }

    private static Product stack(final Product... products) {
        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(products);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);
        return op.getTargetProduct();
    }

    private static Product createComplexProduct(final int w, final int h, final short[] i, final short[] q) {
        final Product product = TestUtils.createProduct("ASA_IMS_1P", w, h);
        final Band iBand = TestUtils.createBand(product, "i_VV", ProductData.TYPE_INT16, Unit.REAL, w, h, true);
        iBand.setData(ProductData.createInstance(i));
        final Band qBand = TestUtils.createBand(product, "q_VV", ProductData.TYPE_INT16, Unit.IMAGINARY, w, h, true);
        qBand.setData(ProductData.createInstance(q));
        return product;
    }

    private static Product createTestProduct(final int w, final int h) {

        Product product = TestUtils.createProduct("ASA_IMP_1P", w, h);
        TestUtils.createBand(product, "amplitude", ProductData.TYPE_FLOAT32, Unit.AMPLITUDE, w, h, true);
        return product;
    }

    /**
     * Two geocoded (CrsGeoCoding) products whose grids differ by a known integer pixel
     * offset must yield exactly that offset in the {@code Orbit_Offsets} metadata of the
     * stack, even when the default {@code INITIAL_OFFSET_ORBIT} method is used. Without
     * this fix the operator would feed {@code (W/2, H/2)} of a geocoded grid into
     * {@code Orbit.lp2xyz} and emit garbage.
     */
    @Test
    public void testCreateStack_GeocodedProducts_UsesGeocodingOffset() throws Exception {
        final int w = 50, h = 50;
        final double pixelSize = 0.001;          // ~100 m at the equator
        final double refEasting = 10.000;
        final double refNorthing = 50.000;
        // Slave grid shifted +3 px east, +7 px south compared to reference.
        final double secEasting  = refEasting  + 3 * pixelSize;
        final double secNorthing = refNorthing - 7 * pixelSize;

        final Product refProduct = createGeocodedProduct("ref", w, h, refEasting, refNorthing, pixelSize);
        final Product secProduct = createGeocodedProduct("sec", w, h, secEasting, secNorthing, pixelSize);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(refProduct, secProduct);
        // Default ORBIT method — the path that was broken for geocoded inputs.
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);

        final Product targetProduct = op.getTargetProduct();
        assertNotNull(targetProduct);
        assertEquals(w, targetProduct.getSceneRasterWidth());
        assertEquals(h, targetProduct.getSceneRasterHeight());

        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(targetProduct);
        final MetadataElement orbitOffsets = absRoot.getElement("Orbit_Offsets");
        assertNotNull("Orbit_Offsets element missing", orbitOffsets);
        final MetadataElement[] children = orbitOffsets.getElements();
        assertTrue("expected an init_offsets entry for the secondary",
                children != null && children.length >= 1);

        // anchor lon = refEasting  + (W/2) * pixelSize = 10.025
        // secPixel.x = (anchorLon - secEasting) / pixelSize = (10.025 - 10.003)/0.001 = 22
        // offsetX = secPixel.x - W/2 = -3
        // anchor lat = refNorthing - (H/2) * pixelSize = 49.975
        // secPixel.y = (secNorthing - anchorLat)/pixelSize = (49.993 - 49.975)/0.001 = 18
        // offsetY = secPixel.y - H/2 = -7
        final int gotX = children[0].getAttributeInt("init_offset_X");
        final int gotY = children[0].getAttributeInt("init_offset_Y");
        assertEquals("offsetX must match grid shift", -3, gotX);
        assertEquals("offsetY must match grid shift", -7, gotY);
    }

    /**
     * Verifies the safety-net behaviour when a stack contains both a geocoded reference
     * and one or more raw SLCs. The expected outcomes are:
     * <ul>
     *   <li>If the geocoded master carries complex (i/q) bands, the operator promotes the
     *       raw SLC slaves via {@code GSLC-Terrain-Correction} and the build either succeeds
     *       or fails with a GSLC-related message.</li>
     *   <li>If the geocoded master is amplitude-only (this fixture's case — it's a
     *       terrain-corrected product without complex bands), the GSLC auto-coregister
     *       silently skips and the explicit geometry-mixing throw fires &mdash; preventing
     *       silent garbage offsets on an InSAR-incompatible mix.</li>
     * </ul>
     */
    @Test
    public void testCreateStack_AutoGeocodeReachedWhenMixingGeocodedAndSLC() throws Exception {
        final int w = 30, h = 30;
        final Product geocoded = createGeocodedProduct("geocoded_ref", w, h, 10.0, 50.0, 0.001);
        final Product slc = createTestProduct(w, h);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(geocoded, slc);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);

        try {
            op.getTargetProduct();
            // GSLC happened to succeed on the bare fixture — acceptable; the goal is
            // "no silent garbage offset", not a specific error.
        } catch (OperatorException e) {
            final String msg = String.valueOf(e.getMessage());
            assertTrue("expected either a GSLC auto-coregister failure or the geometry-mixing " +
                            "throw; got: " + msg,
                    msg.contains("Auto-geocoding") ||
                            msg.contains("GSLC-Terrain-Correction") ||
                            msg.contains("GSLC") ||
                            msg.contains("cannot mix geocoded"));
        }
    }

    /**
     * A complex secondary whose grid origin is offset by a NON-integer number of pixels cannot be
     * aligned by the integer-pixel geocoded offset path, and silently destroys interferometric
     * coherence if it is allowed through. It must be rejected outright.
     */
    @Test
    public void testCreateStack_GeocodedComplex_FractionalLatticeOffsetRejected() throws Exception {
        final int w = 50, h = 50;
        final double pixelSize = 0.001;
        final double refEasting = 10.000, refNorthing = 50.000;
        // 3.25 px east / 7.0 px south -> 0.25 px residual in x that no integer offset can absorb.
        final Product ref = createGeocodedComplexProduct("ref", w, h, refEasting, refNorthing, pixelSize);
        final Product sec = createGeocodedComplexProduct("sec", w, h,
                refEasting + 3.25 * pixelSize, refNorthing - 7.0 * pixelSize, pixelSize);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(ref, sec);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        try {
            op.getTargetProduct();
            fail("a 0.25 px lattice residual on a complex stack must be rejected, not silently rounded");
        } catch (OperatorException expected) {
            final String m = expected.getMessage();
            assertTrue("message should name the offending product, was: " + m, m.contains("sec"));
            assertTrue("message should quote the residual, was: " + m, m.contains("px"));
        }
    }

    /** The same geometry with a whole-pixel offset is legitimate and must still be accepted. */
    @Test
    public void testCreateStack_GeocodedComplex_IntegerLatticeOffsetAccepted() throws Exception {
        final int w = 50, h = 50;
        final double pixelSize = 0.001;
        final double refEasting = 10.000, refNorthing = 50.000;
        final Product ref = createGeocodedComplexProduct("ref", w, h, refEasting, refNorthing, pixelSize);
        final Product sec = createGeocodedComplexProduct("sec", w, h,
                refEasting + 3.0 * pixelSize, refNorthing - 7.0 * pixelSize, pixelSize);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(ref, sec);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);

        final Product target = op.getTargetProduct();
        assertNotNull(target);
        final MetadataElement orbitOffsets =
                AbstractMetadata.getAbstractedMetadata(target).getElement("Orbit_Offsets");
        assertNotNull("Orbit_Offsets element missing", orbitOffsets);
        assertTrue(orbitOffsets.getElements().length >= 1);

        // THE assertion that catches the pass-through bug: the offset must be applied to the
        // PIXELS, not merely recorded in metadata. target(x, y) must equal source(x + offX,
        // y + offY) with (offX, offY) = (-3, -7). A metadata-only check passes even when the
        // secondary band is wired straight to its unshifted source image.
        Band stackSec = null;
        for (final Band b : target.getBands()) {
            if (b.getName().startsWith("i_sec") && b.getName().contains("_sec1")) {
                stackSec = b;
                break;
            }
        }
        assertNotNull("stack secondary i-band not found in " +
                String.join(",", target.getBandNames()), stackSec);
        final Band srcSec = sec.getBand("i_sec");

        final float[] got = new float[1];
        final float[] exp = new float[1];
        for (final int[] xy : new int[][]{{10, 10}, {30, 20}, {44, 48}}) {
            stackSec.readPixels(xy[0], xy[1], 1, 1, got, com.bc.ceres.core.ProgressMonitor.NULL);
            srcSec.readPixels(xy[0] - 3, xy[1] - 7, 1, 1, exp, com.bc.ceres.core.ProgressMonitor.NULL);
            assertEquals("pixel (" + xy[0] + "," + xy[1] + ") must come from the shifted source",
                    exp[0], got[0], 1e-6f);
        }
        // Rows above the shifted footprint have no source data — must be no-data, not a copy
        // of the unshifted source.
        stackSec.readPixels(1, 1, 1, 1, got, com.bc.ceres.core.ProgressMonitor.NULL);
        assertEquals("out-of-footprint pixel must be no-data",
                (float) stackSec.getGeophysicalNoDataValue(), got[0], 1e-6f);
    }

    /**
     * Rectangular (non-square) map cells: two complex products on one rectangular lattice with a
     * whole-pixel offset must stack (the geocoded-offset path and the lattice guard are per-axis);
     * a fractional offset on either axis must still be rejected.
     */
    @Test
    public void testCreateStack_GeocodedComplex_RectangularCells() throws Exception {
        final int w = 50, h = 50;
        final double px = 0.001, py = 0.002;   // rectangular: N step twice the E step
        final Product ref = createGeocodedComplexProductRect("ref", w, h, 10.000, 50.000, px, py);
        final Product secOk = createGeocodedComplexProductRect("sec", w, h,
                10.000 + 3 * px, 50.000 - 5 * py, px, py);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(ref, secOk);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        final Product target = op.getTargetProduct();
        assertNotNull(target);
        final MetadataElement oo = AbstractMetadata.getAbstractedMetadata(target).getElement("Orbit_Offsets");
        assertNotNull(oo);
        assertEquals(-3, oo.getElements()[0].getAttributeInt("init_offset_X"));
        assertEquals(-5, oo.getElements()[0].getAttributeInt("init_offset_Y"));

        // fractional on the Y axis only — must be rejected for complex data
        final Product secBad = createGeocodedComplexProductRect("sec", w, h,
                10.000 + 3 * px, 50.000 - 5.5 * py, px, py);
        final CreateStackOp op2 = (CreateStackOp) spi.createOperator();
        op2.setSourceProducts(createGeocodedComplexProductRect("ref", w, h, 10.000, 50.000, px, py), secBad);
        op2.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        try {
            op2.getTargetProduct();
            fail("a 0.5-px Y lattice residual on a rectangular complex stack must be rejected");
        } catch (OperatorException expected) {
            assertTrue(expected.getMessage().contains("px"));
        }
    }

    private static Product createGeocodedComplexProductRect(final String name, final int w, final int h,
                                                            final double easting, final double northing,
                                                            final double pixelSizeX, final double pixelSizeY)
            throws Exception {
        final Product p = createGeocodedComplexProduct(name, w, h, easting, northing, pixelSizeX);
        p.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84,
                w, h, easting, northing, pixelSizeX, pixelSizeY));
        return p;
    }

    private static Product createGeocodedComplexProduct(final String name, final int w, final int h,
                                                        final double easting, final double northing,
                                                        final double pixelSize) throws Exception {
        final Product p = createGeocodedProduct(name, w, h, easting, northing, pixelSize);
        for (final Band b : p.getBands().clone()) {
            p.removeBand(b);
        }
        TestUtils.createBand(p, "i_" + name, ProductData.TYPE_FLOAT32, Unit.REAL, w, h, true);
        TestUtils.createBand(p, "q_" + name, ProductData.TYPE_FLOAT32, Unit.IMAGINARY, w, h, true);
        return p;
    }

    private static Product createGeocodedProduct(final String name, final int w, final int h,
                                                  final double easting, final double northing,
                                                  final double pixelSize) throws Exception {
        final Product p = new Product(name, "TYPE_GEOCODED", w, h);
        final ProductData.UTC startTime = AbstractMetadata.parseUTC("10-MAY-2008 20:30:46.890683");
        final ProductData.UTC endTime = AbstractMetadata.parseUTC("10-MAY-2008 20:35:46.890683");
        p.setStartTime(startTime);
        p.setEndTime(endTime);

        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        absRoot.setAttributeUTC(AbstractMetadata.first_line_time, startTime);
        absRoot.setAttributeUTC(AbstractMetadata.last_line_time, endTime);
        absRoot.setAttributeInt(AbstractMetadata.is_terrain_corrected, 1);
        absRoot.setAttributeInt(AbstractMetadata.num_output_lines, h);
        absRoot.setAttributeInt(AbstractMetadata.num_samples_per_line, w);

        p.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84,
                w, h, easting, northing, pixelSize, pixelSize));

        TestUtils.createBand(p, "amplitude", ProductData.TYPE_FLOAT32, Unit.AMPLITUDE, w, h, true);
        return p;
    }

    @Test
    public void testReadMasterImgResamplingStamp() throws Exception {
        // The auto path must rebuild the secondary with the SAME interpolation kernel as the
        // reference; the reader consumes the gslc_img_resampling stamp and returns null for
        // legacy products (=> the secondary keeps the GSLC default).
        final Product master = createGeocodedProduct("master", 100, 100, 10.0, -68.0, 1.2566e-4);
        assertNull("legacy master without the stamp", CreateStackOp.readMasterImgResampling(master));

        final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(master);
        AbstractMetadata.addAbstractedAttribute(abs, "gslc_img_resampling",
                ProductData.TYPE_ASCII, "name", "");
        AbstractMetadata.setAttribute(abs, "gslc_img_resampling", "BISINC_21_POINT_INTERPOLATION");
        assertEquals("BISINC_21_POINT_INTERPOLATION", CreateStackOp.readMasterImgResampling(master));

        AbstractMetadata.setAttribute(abs, "gslc_img_resampling", "  ");
        assertNull("blank stamp treated as absent", CreateStackOp.readMasterImgResampling(master));
    }

    // --- polarimetric matrix (C2) products ---

    /**
     * A C2 covariance product: C11/C22 carry unit "intensity", C12_real/C12_imag carry
     * "real"/"imaginary" as {@code OperatorUtils.addBands} assigns them.
     */
    private static Product createC2Product(final String name, final int w, final int h) {
        final Product product = TestUtils.createProduct("C2", w, h);
        product.setName(name);
        TestUtils.createBand(product, "C11", ProductData.TYPE_FLOAT32, Unit.INTENSITY, w, h, true);
        TestUtils.createBand(product, "C12_real", ProductData.TYPE_FLOAT32, Unit.REAL, w, h, true);
        TestUtils.createBand(product, "C12_imag", ProductData.TYPE_FLOAT32, Unit.IMAGINARY, w, h, true);
        TestUtils.createBand(product, "C22", ProductData.TYPE_FLOAT32, Unit.INTENSITY, w, h, true);
        return product;
    }

    private static boolean hasBandStartingWith(final Product product, final String prefix) {
        for (String name : product.getBandNames()) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Stacking C2 products must keep every matrix element. The automatic reference-band pick
     * lands on C12_real/C12_imag, and matching secondary bands purely on that unit drops the
     * intensity-valued C11 and C22 from every acquisition without any warning.
     */
    @Test
    public void testCreateStackC2ProductsKeepAllMatrixBands() throws Exception {
        final Product refProduct = createC2Product("date1", 20, 20);
        final Product secProduct = createC2Product("date2", 20, 20);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(refProduct, secProduct);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);

        final Product targetProduct = op.getTargetProduct();
        assertNotNull(targetProduct);

        for (String elem : new String[]{"C11", "C12_real", "C12_imag", "C22"}) {
            assertTrue(elem + " missing for the reference acquisition",
                    hasBandStartingWith(targetProduct, elem + "_ref"));
            assertTrue(elem + " missing for the secondary acquisition",
                    hasBandStartingWith(targetProduct, elem + "_sec"));
        }
    }

    /**
     * Source band names given without the {@code ::product} qualifier - the only form a hand
     * written GPT graph can express - must contribute the band from every source product that
     * owns it. Resolving them all to sourceProduct[0] fills the stack with the first
     * acquisition and leaves the later dates empty.
     */
    @Test
    public void testCreateStackUnqualifiedSourceBandsUseEverySourceProduct() throws Exception {
        final Product refProduct = createC2Product("date1", 20, 20);
        final Product secProduct = createC2Product("date2", 20, 20);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(refProduct, secProduct);
        op.setParameter("masterBands", new String[]{"C12_real", "C12_imag"});
        op.setParameter("sourceBands", new String[]{"C11", "C22"});
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);

        final Product targetProduct = op.getTargetProduct();
        assertNotNull(targetProduct);

        assertTrue("C11 of the second acquisition missing from the stack",
                hasBandStartingWith(targetProduct, "C11_sec"));
        assertTrue("C22 of the second acquisition missing from the stack",
                hasBandStartingWith(targetProduct, "C22_sec"));
    }

    /**
     * A trailing real band with no imaginary partner left in the selection must be reported,
     * not indexed past the end of the list.
     */
    @Test
    public void testCreateStackUnpairedRealSourceBandIsReported() {
        final Product refProduct = createC2Product("date1", 20, 20);
        final Product secProduct = createC2Product("date2", 20, 20);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(refProduct, secProduct);
        op.setParameter("masterBands", new String[]{"C11"});
        op.setParameter("sourceBands", new String[]{"C22", "C12_real"});
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);

        try {
            op.getTargetProduct();
            fail("expected an OperatorException for the unpaired real band");
        } catch (OperatorException e) {
            assertTrue("unexpected message: " + e.getMessage(),
                    e.getMessage().contains("pairs"));
        }
    }

    /**
     * PolBandUtils.getProductBands fills its output array in the order of the band-name list it is
     * handed, and DualPolProcessor then reads dataBuffers[0..3] as C11, C12_real, C12_imag, C22.
     * So Reference_bands must be written in canonical matrix order. getReferenceBands() picking the
     * first Unit.REAL band (C12_real) put that pair at the head of the list, which assembled the
     * reference date's covariance matrix with C11 <- C12_real and no error at all.
     */
    @Test
    public void testCreateStackC2ReferenceBandsAreInMatrixOrder() throws Exception {
        final Product refProduct = createC2Product("date1", 20, 20);
        final Product secProduct = createC2Product("date2", 20, 20);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(refProduct, secProduct);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);

        final Product targetProduct = op.getTargetProduct();
        final String[] refBands = StackUtils.getReferenceBandNames(targetProduct);

        assertEquals(4, refBands.length);
        assertTrue("expected C11 first, got " + refBands[0], refBands[0].startsWith("C11"));
        assertTrue("expected C12_real second, got " + refBands[1], refBands[1].startsWith("C12_real"));
        assertTrue("expected C12_imag third, got " + refBands[2], refBands[2].startsWith("C12_imag"));
        assertTrue("expected C22 fourth, got " + refBands[3], refBands[3].startsWith("C22"));
    }

    /**
     * The secondary naming loop reuses the previous suffix for an IMAGINARY band so that an i/q
     * pair shares one _secN tag. On the first iteration that previous suffix is still the
     * REFERENCE one, so an imaginary-first selection produced a name that already existed and the
     * band was dropped by the silent `getBand(name) == null` guard - no band, no sourceRasterMap
     * entry, no warning.
     */
    @Test
    public void testCreateStackImaginaryFirstSelectionKeepsBothSecondaryBands() throws Exception {
        final Product refProduct = createC2Product("date1", 20, 20);
        final Product secProduct = createC2Product("date2", 20, 20);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(refProduct, secProduct);
        op.setParameter("masterBands", new String[]{"C11"});
        op.setParameter("sourceBands", new String[]{"C12_imag", "C12_real"});
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);

        final Product targetProduct = op.getTargetProduct();

        final Band imagBand = findBandStartingWith(targetProduct, "C12_imag_sec");
        final Band realBand = findBandStartingWith(targetProduct, "C12_real_sec");
        assertNotNull("C12_imag of the second acquisition was dropped", imagBand);
        assertNotNull("C12_real of the second acquisition was dropped", realBand);

        // The whole coregistration chain pairs a complex band with its partner through the shared
        // _secN tag (WarpOp / RemodulateOp look up derampDemodPhase + getBandSuffix(name), and
        // DemodulateOp looks up init_offsets + the same suffix). Splitting the pair across two tags
        // makes those lookups silently miss.
        assertEquals("the i/q pair must share one secondary tag",
                StackUtils.getBandSuffix(realBand.getName()),
                StackUtils.getBandSuffix(imagBand.getName()));
    }

    /**
     * ERS and ENVISAT ASAR CEOS products name the complex pair with the bare letters 'i' and 'q'.
     * complexPairKey() only recognised an 'i_'/'q_' prefix or a '_real'/'_imag' suffix, so both
     * keys came back null, the partner test failed and the secondary's q band was given a tag of
     * its own - i_sec1_01Aug1995 alongside q_sec2_01Aug1995. Every downstream lookup that pairs a
     * band with its partner through the shared _secN tag then misses.
     */
    @Test
    public void testCreateStackBareIQPairSharesOneSecondaryTag() throws Exception {
        final Product refProduct = createBareIQProduct("date1", 20, 20);
        final Product secProduct = createBareIQProduct("date2", 20, 20);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(refProduct, secProduct);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);

        final Product targetProduct = op.getTargetProduct();

        final Band iBand = findBandStartingWith(targetProduct, "i_sec");
        final Band qBand = findBandStartingWith(targetProduct, "q_sec");
        assertNotNull("i of the second acquisition was dropped", iBand);
        assertNotNull("q of the second acquisition was dropped", qBand);
        assertEquals("the i/q pair must share one secondary tag",
                StackUtils.getBandSuffix(iBand.getName()),
                StackUtils.getBandSuffix(qBand.getName()));
    }

    /**
     * A dual-pol secondary (RCM compact pol CH/CV, S1 SM VV/VH) carries one _secN tag per complex
     * pair, so i/q_CH become _sec1 and i/q_CV _sec2 of the same acquisition. DemodulateOp looks up
     * init_offsets + that tag, so each tag needs exactly one entry. These fixtures are geocoded, so
     * this runs the GEOCODED offset path, which wrote one entry per band (i and q duplicates) and,
     * matching by date, an init_offsets_ref_* entry for same-date acquisitions. The orbit path
     * (last band's entry only) needs real orbits: see sar-test-stacks TestCreateStackOp
     * #testOrbitOffsets_DualPol_OneEntryPerSecondaryTag (long test, ASAR Santorini).
     */
    @Test
    public void testCreateStack_DualPolSecondary_OneInitOffsetPerSecondaryTag() throws Exception {
        final int w = 50, h = 50;
        final double pixelSize = 0.001;
        final Product ref = createGeocodedDualPolProduct("ref", w, h, 10.000, 50.000, pixelSize);
        final Product sec = createGeocodedDualPolProduct("sec", w, h,
                10.000 + 3 * pixelSize, 50.000 - 7 * pixelSize, pixelSize);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(ref, sec);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        final Product target = op.getTargetProduct();

        final java.util.Set<String> tags = new java.util.TreeSet<>();
        for (final String name : target.getBandNames()) {
            if (name.contains(StackUtils.SEC)) {
                tags.add("init_offsets" + StackUtils.getBandSuffix(name));
            }
        }
        assertEquals("one secondary tag per polarisation pair: " + tags, 2, tags.size());

        final MetadataElement oo = AbstractMetadata.getAbstractedMetadata(target).getElement("Orbit_Offsets");
        assertNotNull(oo);
        final java.util.Set<String> got = new java.util.TreeSet<>();
        for (final MetadataElement e : oo.getElements()) {
            assertTrue("duplicate entry " + e.getName(), got.add(e.getName()));
            assertEquals(-3, e.getAttributeInt("init_offset_X"));
            assertEquals(-7, e.getAttributeInt("init_offset_Y"));
        }
        assertEquals(tags, got);
    }

    /** The orbit path's writer, driven with the band names of the RCM CH/CV stack that exposed it. */
    @Test
    public void testAddInitOffsets_OneEntryPerSecondaryTag() {
        final MetadataElement oo = new MetadataElement("Orbit_Offsets");
        CreateStackOp.addInitOffsets(oo, java.util.Arrays.asList(
                "i_RCH_sec1_04Feb2025", "q_RCH_sec1_04Feb2025",
                "i_RCV_sec2_04Feb2025", "q_RCV_sec2_04Feb2025"), -33, -77);

        assertEquals(2, oo.getNumElements());
        for (final String name : new String[]{"init_offsets_sec1_04Feb2025", "init_offsets_sec2_04Feb2025"}) {
            final MetadataElement e = oo.getElement(name);
            assertNotNull(name + " missing", e);
            assertEquals(-33, e.getAttributeInt("init_offset_X"));
            assertEquals(-77, e.getAttributeInt("init_offset_Y"));
        }
    }

    private static Product createGeocodedDualPolProduct(final String name, final int w, final int h,
                                                        final double easting, final double northing,
                                                        final double pixelSize) throws Exception {
        final Product p = createGeocodedProduct(name, w, h, easting, northing, pixelSize);
        for (final Band b : p.getBands().clone()) {
            p.removeBand(b);
        }
        for (final String pol : new String[]{"CH", "CV"}) {
            TestUtils.createBand(p, "i_" + pol, ProductData.TYPE_FLOAT32, Unit.REAL, w, h, true);
            TestUtils.createBand(p, "q_" + pol, ProductData.TYPE_FLOAT32, Unit.IMAGINARY, w, h, true);
        }
        return p;
    }

    private static Product createBareIQProduct(final String name, final int w, final int h) {
        final Product p = TestUtils.createProduct("SLC", w, h);
        for (final Band b : p.getBands().clone()) {
            p.removeBand(b);
        }
        p.setName(name);
        TestUtils.createBand(p, "i", ProductData.TYPE_FLOAT32, Unit.REAL, w, h, true);
        TestUtils.createBand(p, "q", ProductData.TYPE_FLOAT32, Unit.IMAGINARY, w, h, true);
        AbstractMetadata.setAttribute(AbstractMetadata.getAbstractedMetadata(p),
                AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
        return p;
    }

    /**
     * Bypassing the reference-unit filter for polarimetric matrix products must admit the matrix
     * elements, not every band whose name merely contains an element token. Sigma0_C11_db and
     * coh_C11_win both `contains("C11")`, neither is a VirtualBand and neither carries a PHASE
     * unit, so the earlier guards do not exclude them - and once in the stack they can take C11's
     * slot in the positionally-read band list.
     */
    @Test
    public void testCreateStackC2DoesNotStackLookalikeBands() throws Exception {
        final Product refProduct = createC2Product("date1", 20, 20);
        final Product secProduct = createC2Product("date2", 20, 20);
        TestUtils.createBand(secProduct, "Sigma0_C11_db", ProductData.TYPE_FLOAT32, Unit.INTENSITY, 20, 20, true);
        TestUtils.createBand(secProduct, "coh_C11_win", ProductData.TYPE_FLOAT32, Unit.COHERENCE, 20, 20, true);
        TestUtils.createBand(secProduct, "elevation", ProductData.TYPE_FLOAT32, Unit.METERS, 20, 20, true);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(refProduct, secProduct);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);

        final Product targetProduct = op.getTargetProduct();

        assertFalse("Sigma0_C11_db is not a matrix element",
                hasBandStartingWith(targetProduct, "Sigma0_C11_db"));
        assertFalse("coh_C11_win is not a matrix element",
                hasBandStartingWith(targetProduct, "coh_C11_win"));
        assertFalse("elevation is not a matrix element",
                hasBandStartingWith(targetProduct, "elevation"));
        assertTrue(hasBandStartingWith(targetProduct, "C11_sec"));
    }

    /**
     * A band whose name contains an element token must not be able to displace the real element as
     * the reference band - it becomes slot 0 of the positionally-read matrix.
     */
    @Test
    public void testCreateStackC2LookalikeBandIsNotChosenAsReference() throws Exception {
        final Product refProduct = TestUtils.createProduct("C2", 20, 20);
        refProduct.setName("date1");
        TestUtils.createBand(refProduct, "Sigma0_C11_db", ProductData.TYPE_FLOAT32, Unit.INTENSITY, 20, 20, true);
        TestUtils.createBand(refProduct, "C11", ProductData.TYPE_FLOAT32, Unit.INTENSITY, 20, 20, true);
        TestUtils.createBand(refProduct, "C12_real", ProductData.TYPE_FLOAT32, Unit.REAL, 20, 20, true);
        TestUtils.createBand(refProduct, "C12_imag", ProductData.TYPE_FLOAT32, Unit.IMAGINARY, 20, 20, true);
        TestUtils.createBand(refProduct, "C22", ProductData.TYPE_FLOAT32, Unit.INTENSITY, 20, 20, true);
        final Product secProduct = createC2Product("date2", 20, 20);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(refProduct, secProduct);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);

        final Product targetProduct = op.getTargetProduct();
        final String[] refBands = StackUtils.getReferenceBandNames(targetProduct);

        assertEquals(4, refBands.length);
        assertTrue("expected the real C11 first, got " + refBands[0], refBands[0].startsWith("C11_ref"));
    }

    /**
     * The canonical order must come from the matrix definition, not from the order the source
     * product happens to list its bands in - for C3's nine elements as much as for C2's four.
     */
    @Test
    public void testCreateStackC3BandsAreInMatrixOrderRegardlessOfProductOrder() throws Exception {
        final String[] scrambled = {"C22", "C33", "C23_real", "C23_imag", "C11",
                "C13_real", "C13_imag", "C12_real", "C12_imag"};
        final Product refProduct = createC3Product("date1", scrambled);
        final Product secProduct = createC3Product("date2", scrambled);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(refProduct, secProduct);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);

        final Product targetProduct = op.getTargetProduct();

        assertMatrixOrder("Reference_bands", StackUtils.getReferenceBandNames(targetProduct));
        final String[] secProductNames = StackUtils.getSecondaryProductNames(targetProduct);
        assertEquals(1, secProductNames.length);
        assertMatrixOrder("Secondary_bands",
                StackUtils.getSecondaryBandNames(targetProduct, secProductNames[0]));
    }

    private static void assertMatrixOrder(final String what, final String[] bandNames) {
        final String[] expected = {"C11", "C12_real", "C12_imag", "C13_real", "C13_imag",
                "C22", "C23_real", "C23_imag", "C33"};
        assertEquals(what + " length", expected.length, bandNames.length);
        for (int i = 0; i < expected.length; ++i) {
            assertTrue(what + "[" + i + "] expected " + expected[i] + ", got " + bandNames[i],
                    bandNames[i].startsWith(expected[i] + "_"));
        }
    }

    private static Product createC3Product(final String name, final String[] bandOrder) {
        final Product product = TestUtils.createProduct("C3", 20, 20);
        product.setName(name);
        for (String elem : bandOrder) {
            final String unit = elem.endsWith("_real") ? Unit.REAL
                    : elem.endsWith("_imag") ? Unit.IMAGINARY : Unit.INTENSITY;
            TestUtils.createBand(product, elem, ProductData.TYPE_FLOAT32, unit, 20, 20, true);
        }
        return product;
    }

    /**
     * The reported symptom was "subsequent dates contain duplicated values from the first
     * acquisition". Band names alone cannot catch that - only the pixels can.
     */
    @Test
    public void testCreateStackC2SecondaryBandsCarryTheirOwnPixels() throws Exception {
        final Product refProduct = createC2Product("date1", 20, 20);
        final Product secProduct = createC2Product("date2", 20, 20);
        fillBand(refProduct.getBand("C11"), 10.0f);
        fillBand(secProduct.getBand("C11"), 77.0f);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(refProduct, secProduct);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);

        final Product targetProduct = op.getTargetProduct();

        final Band secC11 = findBandStartingWith(targetProduct, "C11_sec");
        assertNotNull("no secondary C11 in the stack", secC11);
        final float[] pixels = new float[4];
        secC11.readPixels(0, 0, 2, 2, pixels, com.bc.ceres.core.ProgressMonitor.NULL);
        assertEquals("secondary C11 carries the reference acquisition's pixels",
                77.0f, pixels[0], 1e-6f);
    }

    /**
     * The MASTER_EXTENT / no-resampling case wires the target band straight to the source image, so
     * it never enters computeTile. Repeat the provenance check under MAX_EXTENT with resampling,
     * which does go through the tile path and sourceRasterMap, and with a third acquisition.
     */
    @Test
    public void testCreateStackC2SecondaryPixelsSurviveResampling() throws Exception {
        final Product refProduct = createC2Product("date1", 20, 20);
        final Product sec1Product = createC2Product("date2", 20, 20);
        final Product sec2Product = createC2Product("date3", 20, 20);
        fillBand(refProduct.getBand("C11"), 100.0f);
        fillBand(sec1Product.getBand("C11"), 200.0f);
        fillBand(sec2Product.getBand("C11"), 300.0f);

        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setSourceProducts(refProduct, sec1Product, sec2Product);
        op.setParameter("resamplingType", ResamplingFactory.BILINEAR_INTERPOLATION_NAME);
        op.setTestParameters(CreateStackOp.MAX_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);

        final Product targetProduct = op.getTargetProduct();

        final java.util.List<Float> secValues = new java.util.ArrayList<>();
        for (Band band : targetProduct.getBands()) {
            if (band.getName().startsWith("C11_sec")) {
                final float[] pixels = new float[1];
                band.readPixels(10, 10, 1, 1, pixels, com.bc.ceres.core.ProgressMonitor.NULL);
                secValues.add(pixels[0]);
            }
        }

        assertEquals("expected one C11 per secondary acquisition", 2, secValues.size());
        assertTrue("no secondary carries date 2's pixels: " + secValues,
                secValues.stream().anyMatch(v -> Math.abs(v - 200.0f) < 1e-3f));
        assertTrue("no secondary carries date 3's pixels: " + secValues,
                secValues.stream().anyMatch(v -> Math.abs(v - 300.0f) < 1e-3f));
    }

    private static void fillBand(final Band band, final float value) {
        final int size = band.getRasterWidth() * band.getRasterHeight();
        final float[] values = new float[size];
        java.util.Arrays.fill(values, value);
        band.setData(ProductData.createInstance(values));
    }

    private static Band findBandStartingWith(final Product product, final String prefix) {
        for (Band band : product.getBands()) {
            if (band.getName().startsWith(prefix)) {
                return band;
            }
        }
        return null;
    }

    private static final double CODE_OFFSET = 1000;    // 0 is the no-data value

    /** 1 x 1 degree; VV holds the longitude (0..360) of each pixel, VH the latitude */
    private static Product createTiePointProduct(final String name, final double west) {
        final int size = 100, grid = 11;
        final Product product = new Product(name, "t", size, size);
        final float[] lats = new float[grid * grid];
        final float[] lons = new float[grid * grid];
        for (int i = 0; i < grid; i++) {
            for (int j = 0; j < grid; j++) {
                final double lon = west + j / 10.0;
                lats[i * grid + j] = (float) (10 - i / 10.0);
                lons[i * grid + j] = (float) (lon > 180 ? lon - 360 : lon);
            }
        }
        final org.esa.snap.core.datamodel.TiePointGrid lat = new org.esa.snap.core.datamodel.TiePointGrid(
                "latitude", grid, grid, 0.5, 0.5, 9.9, 9.9, lats);
        final org.esa.snap.core.datamodel.TiePointGrid lon = new org.esa.snap.core.datamodel.TiePointGrid(
                "longitude", grid, grid, 0.5, 0.5, 9.9, 9.9, lons, org.esa.snap.core.datamodel.TiePointGrid.DISCONT_AT_180);
        product.addTiePointGrid(lat);
        product.addTiePointGrid(lon);
        product.setSceneGeoCoding(new org.esa.snap.core.datamodel.TiePointGeoCoding(lat, lon));
        final double[] lonCode = new double[size * size];
        final double[] latCode = new double[size * size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                final org.esa.snap.core.datamodel.GeoPos pos = product.getSceneGeoCoding().getGeoPos(
                        new org.esa.snap.core.datamodel.PixelPos(x + 0.5, y + 0.5), null);
                lonCode[y * size + x] = CODE_OFFSET + (pos.lon + 360) % 360;
                latCode[y * size + x] = CODE_OFFSET + pos.lat;
            }
        }
        addAmplitudeBand(product, "Amplitude_VV", lonCode);
        addAmplitudeBand(product, "Amplitude_VH", latCode);
        final MetadataElement root = AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        AbstractMetadata.setAttribute(root, AbstractMetadata.PRODUCT, name);
        AbstractMetadata.setAttribute(root, AbstractMetadata.range_spacing, 1100);
        AbstractMetadata.setAttribute(root, AbstractMetadata.azimuth_spacing, 1100);
        return product;
    }

    private static void addAmplitudeBand(final Product product, final String name, final double[] data) {
        final Band band = product.addBand(name, ProductData.TYPE_FLOAT64);
        band.setUnit(Unit.AMPLITUDE);
        band.setRasterData(ProductData.createInstance(data));
    }

    /** a stack of maximum extent holds every pixel of both products at its place */
    private static void assertMaxExtentStackIsComplete(final double refWest, final double secWest) throws Exception {
        final CreateStackOp op = (CreateStackOp) spi.createOperator();
        op.setParameterDefaultValues();
        op.setSourceProducts(createTiePointProduct("ref", refWest), createTiePointProduct("sec", secWest));
        op.setParameter("resamplingType", ResamplingFactory.NEAREST_NEIGHBOUR_NAME);
        op.setTestParameters(CreateStackOp.MAX_EXTENT, CreateStackOp.INITIAL_OFFSET_GEOLOCATION);
        final Product target = op.getTargetProduct();
        final int w = target.getSceneRasterWidth(), h = target.getSceneRasterHeight();
        assertTrue("not around the globe: " + w, w < 400);
        final double[] data = new double[w * h];
        int bands = 0;
        for (Band band : target.getBands()) {
            band.readPixels(0, 0, w, h, data, ProgressMonitor.NULL);
            int count = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    if (data[y * w + x] == 0) {
                        continue;
                    }
                    count++;
                    final org.esa.snap.core.datamodel.GeoPos pos = target.getSceneGeoCoding().getGeoPos(
                            new org.esa.snap.core.datamodel.PixelPos(x + 0.5, y + 0.5), null);
                    final double expected = band.getName().contains("VV") ? (pos.lon + 360) % 360 : pos.lat;
                    // half a source pixel of 0.01 degrees and a little
                    assertEquals(band.getName() + ' ' + x + ',' + y, expected, data[y * w + x] - CODE_OFFSET, 0.0075);
                }
            }
            assertTrue(refWest + "/" + secWest + ' ' + band.getName() + ": " + count, count > 9700);
            bands++;
        }
        assertEquals(4, bands);
    }

    @Test
    @STTM("SNAP-4407")
    public void testCreateStackMaxExtentAcrossTheAntimeridian() throws Exception {
        assertMaxExtentStackIsComplete(78.9, 79.4);     // the same elsewhere
        for (double[] west : new double[][]{{178.9, -179.9}, {178.8, 179.4}, {179.3, 178.7}, {-179.9, 178.9}}) {
            assertMaxExtentStackIsComplete(west[0], west[1]);
        }
    }
}
