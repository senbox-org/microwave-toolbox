/*
 * Copyright (C) 2026 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.fex.gpf.oceantools;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.fex.gpf.oceantools.bathymetry.DispersionInversion;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.geotools.referencing.CRS;
import org.junit.Test;
import org.opengis.referencing.crs.CoordinateReferenceSystem;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit/integration tests for {@link BathymetryRetrievalOp}, covering
 * test-plan item 4 of {@code docs/SAR-Bathymetry-Op-Spec.md} §7 (items 5
 * and 6, the real-site and Copernicus Marine comparisons, need external
 * data and are not run here).
 * <p>
 * Uses an exact {@link CrsGeoCoding} (projected UTM, known meters/pixel)
 * rather than the default {@code TestUtils.createProduct} fixture: that
 * fixture's tie-point geocoding spans a fixed ~150km footprint regardless
 * of raster size, which makes pixel spacing far too coarse (hundreds of
 * meters/pixel) to resolve a 50-500m ocean-swell wavelength at any
 * reasonably-sized test raster.
 */
public class TestBathymetryRetrievalOp {

    private static final double GRAVITY = DispersionInversion.GRAVITY;

    @Test
    public void testSpiCreatesOperator() {
        final BathymetryRetrievalOp op = (BathymetryRetrievalOp) new BathymetryRetrievalOp.Spi().createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = BathymetryRetrievalOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("SAR-Bathymetry", md.alias());
    }

    @Test
    public void testRequiresCoastalMaskBand() throws Exception {
        final Product srcProduct = createUtmProduct(32, 32, 10.0);
        addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY, 32, 32, constant(32 * 32, 1.0f));

        final BathymetryRetrievalOp op = new BathymetryRetrievalOp();
        op.setSourceProduct(srcProduct);

        try {
            op.getTargetProduct();
            fail("Expected an OperatorException when Coastal Mask Band is not supplied");
        } catch (OperatorException e) {
            // expected
        }
    }

    /**
     * Test-plan item 4: a synthetic shoaling scene, built as two discrete depth zones rather than
     * a continuous gradient — the same pattern the other three specs in this batch use for their
     * synthetic tests, and necessary here for reasons specific to this op, discovered by direct
     * numerical diagnosis while writing this fixture (not guessed):
     * <ol>
     *   <li>A first attempt at a continuous linear depth gradient (640px scene, 128px tiles)
     *       produced a true-wavenumber range across the WHOLE scene narrower than one FFT bin
     *       width — adjacent tiles' depths were fundamentally unresolvable by construction.</li>
     *   <li>A first attempt at discrete zones used depth=45m, which is close enough to this
     *       method's deep-water asymptote (d/wavelength ~0.3) that dDepth/dWavenumber is
     *       extremely steep there (verified: ~-2500 m per unit k) — a small, FFT-resolution-limited
     *       wavenumber error that would be a ~3m depth error at depth=20m becomes a ~13m error at
     *       depth=45m. This is the method's own well-known conditioning near its validity ceiling
     *       (the spec's own test-plan item 2 names this explicitly for the solver in isolation),
     *       not an implementation bug — confirmed by feeding the FFT's actual recovered wavenumber
     *       into {@code DispersionInversion.solve} directly and getting the exact same "wrong"
     *       depth the full operator produced, with no discrepancy between the two call paths.</li>
     * </ol>
     * The depths below (25m/10m) and tile size (512px) were chosen by direct calculation to sit
     * in a well-conditioned region with several FFT bins of separation between the two zones.
     * <p>
     * Uses {@code interpolationMethod=nearest} rather than the IDW default, to isolate the
     * tiling/FFT/dispersion-inversion pipeline's correctness from IDW's cross-zone blending at a
     * sharp depth discontinuity (an unrealistic scenario IDW isn't designed for and the default
     * production path doesn't need to be validated against here) — IDW itself is already
     * unit-tested in isolation by {@code TestIDWInterpolator}.
     */
    @Test
    public void testSyntheticShoalingSceneRecoversDepthProfile() throws Exception {
        final int width = 4096, height = 64;
        final double spacing = 3.0; // meters/pixel, exact
        final double period = 10.0; // seconds
        final double omega = 2.0 * Math.PI / period;
        final double depthDeep = 25.0;
        final double depthShallow = 10.0;
        final int boundaryX = width / 2;

        final Product srcProduct = createUtmProduct(width, height, spacing);

        // Build the wave train: phase(x) = integral of k(x') dx' from 0 to x, where k(x) solves
        // g*k*tanh(k*depth(x)) = omega^2 (the forward problem - the inverse of what
        // DispersionInversion.solve does, re-derived here as an independent check rather than
        // reusing that solver to generate the fixture it's being tested against).
        final float[] amplitude = new float[width * height];
        double phase = 0.0;
        for (int x = 0; x < width; x++) {
            final double depth = (x < boundaryX) ? depthDeep : depthShallow;
            final double k = solveKForDepth(omega, depth);
            if (x > 0) {
                phase += k * spacing;
            }
            final float value = (float) (1.0 + 0.5 * Math.cos(phase));
            for (int y = 0; y < height; y++) {
                amplitude[y * width + x] = value;
            }
        }
        addFloatBand(srcProduct, "Sigma0_VV", Unit.INTENSITY, width, height, amplitude);
        addFloatBand(srcProduct, "coastal_mask", Unit.INDEX, width, height, constant(width * height, 1.0f));

        final BathymetryRetrievalOp op = new BathymetryRetrievalOp();
        op.setSourceProduct(srcProduct);
        op.setParameter("coastalMaskBandName", "coastal_mask");
        op.setParameter("tileSize", 1536.0); // 512 px at 3 m/pixel
        op.setParameter("tileOverlap", 0.5);
        op.setParameter("depthMax", 60.0);
        op.setParameter("interpolationMethod", "nearest");
        op.setParameter("azimuthCutoffWavelength", 0.0); // a 1-D wave train has no azimuth component to compensate
        op.setParameter("wavePeriodMode", "userSupplied");
        op.setParameter("wavePeriod", period);

        final Product target = op.getTargetProduct();
        final Band bathymetryBand = target.getBand(BathymetryRetrievalOp.BATHYMETRY_BAND_NAME);
        assertNotNull(bathymetryBand);

        // Sample well inside each zone so the nearest tile center is unambiguously within that
        // zone, not one straddling the discontinuity (tileSizePx=512, so stay >> that from boundaryX).
        assertDepthNear(bathymetryBand, width, height, 800, depthDeep, 3.0);
        assertDepthNear(bathymetryBand, width, height, 3200, depthShallow, 3.0);
    }

    private static void assertDepthNear(final Band band, final int width, final int height,
                                         final int x, final double expectedDepth, final double tolerance)
            throws Exception {
        final float[] value = new float[1];
        band.readPixels(x, height / 2, 1, 1, value, ProgressMonitor.NULL);
        assertTrue("depth at x=" + x + " was " + value[0] + ", expected ~" + expectedDepth,
                Math.abs(value[0] - expectedDepth) < tolerance);
    }

    /** Forward Newton solve for k given depth and omega: g*k*tanh(k*depth) = omega^2. */
    private static double solveKForDepth(final double omega, final double depth) {
        final double omega2 = omega * omega;
        double k = omega2 / GRAVITY; // deep-water guess
        for (int i = 0; i < 50; i++) {
            final double tanh = Math.tanh(k * depth);
            final double f = GRAVITY * k * tanh - omega2;
            final double sech = 1.0 / Math.cosh(k * depth);
            final double fPrime = GRAVITY * tanh + GRAVITY * k * depth * sech * sech;
            k -= f / fPrime;
        }
        return k;
    }

    private static Product createUtmProduct(final int width, final int height, final double pixelSpacing)
            throws Exception {
        final Product product = new Product("test", "GRD", width, height);
        AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());

        final CoordinateReferenceSystem utm = CRS.decode("EPSG:32632", true); // UTM zone 32N, meters
        final CrsGeoCoding geoCoding = new CrsGeoCoding(utm, width, height,
                500000.0, 5000000.0, pixelSpacing, pixelSpacing);
        product.setSceneGeoCoding(geoCoding);
        return product;
    }

    private static Band addFloatBand(final Product product, final String name, final String unit,
                                      final int w, final int h, final float[] data) {
        final Band band = new Band(name, ProductData.TYPE_FLOAT32, w, h);
        band.setUnit(unit);
        product.addBand(band);
        band.setData(ProductData.createInstance(data));
        return band;
    }

    private static float[] constant(final int size, final float value) {
        final float[] data = new float[size];
        java.util.Arrays.fill(data, value);
        return data;
    }
}
