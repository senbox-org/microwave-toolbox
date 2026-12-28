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
package eu.esa.sar.sar.gpf.geometric;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.SARGeometryValidator;
import eu.esa.sar.commons.test.ProcessorTest;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.OrbitStateVector;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.InputProductValidator;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Operators that model the radar geometry (terrain correction, ellipsoid correction, terrain
 * flattening, SAR simulation, GSLC geocoding) must refuse a product that a reader flags
 * {@code is_terrain_corrected = 1}, even when it carries a tie-point geo-coding and no
 * {@code map_projection} (RADARSAT-2 SSG/SPG, CSK/K5/SAOCOM GTC, TSX EEC, NISAR GSLC fallback, ...), and a
 * map-grid product that the reader marks only through {@code map_projection}.
 */
public class TestTerrainCorrectedInputRefusal extends ProcessorTest {

    private static final int W = 40, H = 40;
    private static final String ALREADY_TC = "already terrain corrected";

    private static final OperatorSpi[] REFUSING_SPIS = {
            new RangeDopplerGeocodingOp.Spi(),
            new EllipsoidCorrectionRDOp.Spi(),
            new GeolocationGridGeocodingOp.Spi(),
            new SARSimulationOp.Spi(),
            new SARSimTerrainCorrectionOp.Spi(),
            new TerrainFlatteningOp.Spi(),
            new GSLCGeocodingOp.Spi(),
    };

    @Test
    @STTM("SNAP-4380")
    public void testFlaggedTiePointProductIsRefused() {
        for (final OperatorSpi spi : REFUSING_SPIS) {
            final Product flagged = createRadarLikeProduct("RS2_SSG_flagged", true);
            try {
                final String m = initialiseAndGetFailure(spi, flagged);
                assertNotNull(alias(spi) + " accepted a product flagged is_terrain_corrected = 1", m);
                assertTrue(alias(spi) + " should say the product is already terrain corrected, was: " + m,
                        m.contains(ALREADY_TC));
                assertTrue(alias(spi) + " should name the product, was: " + m, m.contains("'RS2_SSG_flagged'"));
                assertTrue(alias(spi) + " should name the flag, was: " + m, m.contains("is_terrain_corrected = 1"));
                assertTrue(alias(spi) + " should start with the operator name, was: " + m,
                        m.startsWith(alias(spi) + ": "));
            } finally {
                flagged.dispose();
            }
        }
    }

    @Test
    @STTM("SNAP-4380")
    public void testMapProjectedProductIsStillRefused() throws Exception {
        for (final OperatorSpi spi : REFUSING_SPIS) {
            final Product mapProjected = createRadarLikeProduct("map_projected", false);
            mapProjected.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, W, H, 10.0, 50.0, 0.001, 0.001));
            try {
                final String m = initialiseAndGetFailure(spi, mapProjected);
                assertNotNull(alias(spi) + " accepted a map-projected product", m);
                assertTrue(alias(spi) + " should refuse it as map projected, was: " + m,
                        m.contains("should not be map projected"));
            } finally {
                mapProjected.dispose();
            }
        }
    }

    /**
     * RADARSAT-2 SSG/SPG and RCM GCD/GCC geocoded at a base elevation: a tie-point geo-coding, not
     * flagged, but on a map grid. The readers name the projection in map_projection, so every operator
     * refuses them as map projected.
     */
    @Test
    @STTM("SNAP-4380")
    public void testEllipsoidGeocodedTiePointProductIsRefusedAsMapProjected() {
        for (final OperatorSpi spi : REFUSING_SPIS) {
            final Product ssg = createRadarLikeProduct("RS2_SSG_base", false);
            AbstractMetadata.getAbstractedMetadata(ssg).setAttributeString(AbstractMetadata.map_projection,
                    "UTM Zone 10 N / WGS 1984");
            try {
                final String m = initialiseAndGetFailure(spi, ssg);
                assertNotNull(alias(spi) + " accepted an ellipsoid-geocoded tie-point product", m);
                assertTrue(alias(spi) + " should refuse it as map projected, was: " + m,
                        m.contains("should not be map projected"));
            } finally {
                ssg.dispose();
            }
        }
    }

    /**
     * A radar-geometry product passes both geometry checks of every operator. The synthetic product has
     * no orbit, DEM or calibration support, so most operators still fail later, for a reason that must
     * not be a geometry refusal; Ellipsoid-Correction-GG needs only tie-point grids and initialises fully.
     */
    @Test
    @STTM("SNAP-4380")
    public void testRadarGeometryProductIsNotRefused() {
        for (final OperatorSpi spi : REFUSING_SPIS) {
            final Product radar = createRadarLikeProduct("radar_geometry", false);
            try {
                assertFalse(InputProductValidator.isMapProjected(radar));
                SARGeometryValidator.checkIfTerrainCorrected(radar, alias(spi));

                final String m = initialiseAndGetFailure(spi, radar);
                if (m != null) {
                    assertFalse(alias(spi) + " refused a radar-geometry product as terrain corrected: " + m,
                            m.contains(ALREADY_TC));
                    assertFalse(alias(spi) + " refused a radar-geometry product as map projected: " + m,
                            m.contains("map projected"));
                }
                if (spi instanceof GeolocationGridGeocodingOp.Spi) {
                    assertNull(alias(spi) + " should initialise on a radar-geometry product, failed with: " + m, m);
                }
            } finally {
                radar.dispose();
            }
        }
    }

    /** Calibrating ALOS-2 once more was off by tens of dB; i and q in complex output were taken for a power each. */
    @Test
    @STTM("SNAP-4412")
    public void testNormalisationRefusesCalibratedInputAndComplexOutput() {
        for (final OperatorSpi spi : new OperatorSpi[]{new RangeDopplerGeocodingOp.Spi(), new SARSimTerrainCorrectionOp.Spi()}) {
            for (boolean calibrated : new boolean[]{true, false}) {
                final Product p = createRadarLikeProduct("alos2", false);
                final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(p);
                abs.setAttributeString(AbstractMetadata.MISSION, "ALOS2");
                abs.setAttributeInt(AbstractMetadata.abs_calibration_flag, calibrated ? 1 : 0);
                abs.setAttributeDouble(AbstractMetadata.calibration_factor, 1);
                abs.setAttributeDouble(AbstractMetadata.line_time_interval, 0.001);
                abs.setAttributeDouble(AbstractMetadata.slant_range_to_first_pixel, 800000);
                final ProductData.UTC first = new ProductData.UTC(8000);
                AbstractMetadata.setAttribute(abs, AbstractMetadata.first_line_time, first);
                AbstractMetadata.setAttribute(abs, AbstractMetadata.last_line_time, new ProductData.UTC(8000 + 0.04 / 86400));
                final OrbitStateVector[] orbit = new OrbitStateVector[8];
                for (int i = 0; i < orbit.length; i++) {
                    final double t = 10 * (i - 4);
                    orbit[i] = new OrbitStateVector(new ProductData.UTC(8000 + t / 86400), 7e6, 7500 * t, 0, 0, 7500, 0);
                }
                try {
                    AbstractMetadata.setOrbitStateVectors(abs, orbit);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                abs.setAttributeString(AbstractMetadata.DEM, "SRTM 3Sec");
                abs.setAttributeString("processed_slave", "Amplitude_HH");
                abs.setAttributeString("DEM resampling method", "BILINEAR_INTERPOLATION");
                TestUtils.createBand(p, "Simulated_Intensity", ProductData.TYPE_FLOAT32, Unit.INTENSITY, W, H, true);
                if (!calibrated) {
                    TestUtils.createBand(p, "i_HH", ProductData.TYPE_FLOAT32, Unit.REAL, W, H, true);
                    TestUtils.createBand(p, "q_HH", ProductData.TYPE_FLOAT32, Unit.IMAGINARY, W, H, true);
                }
                final Operator op = spi.createOperator();
                op.setSourceProduct(p);
                op.setParameter("applyRadiometricNormalization", true);
                op.setParameter("saveSigmaNought", true);
                op.setParameter("outputComplex", !calibrated);
                try {
                    op.getTargetProduct();
                    org.junit.Assert.fail(alias(spi) + " accepted it");
                } catch (OperatorException e) {
                    assertTrue(alias(spi) + ": " + e.getMessage(),
                            e.getMessage().contains(calibrated ? "calibrated already" : "complex output"));
                } finally {
                    op.dispose();
                    p.dispose();
                }
            }
        }
    }

    private static String alias(final OperatorSpi spi) {
        return spi.getOperatorAlias();
    }

    /** The initialisation failure message, or {@code null} when the operator initialised. */
    private static String initialiseAndGetFailure(final OperatorSpi spi, final Product source) {
        final Operator op = spi.createOperator();
        op.setSourceProduct(source);
        try {
            op.getTargetProduct();
            return null;
        } catch (OperatorException e) {
            return String.valueOf(e.getMessage());
        } catch (RuntimeException e) {
            // anything else is an unrelated failure of the synthetic product
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            op.dispose();
        }
    }

    /** A detected SAR product with a tie-point geo-coding, no map projection, optionally flagged. */
    private static Product createRadarLikeProduct(final String name, final boolean flagged) {
        final Product p = TestUtils.createProduct("SSG", W, H);
        p.setName(name);
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(p);
        absRoot.setAttributeDouble(AbstractMetadata.radar_frequency, 5405.0);
        absRoot.setAttributeString(AbstractMetadata.MISSION, "RS2");
        absRoot.setAttributeInt(AbstractMetadata.is_terrain_corrected, flagged ? 1 : 0);
        absRoot.setAttributeDouble(AbstractMetadata.range_spacing, 12.5);
        absRoot.setAttributeDouble(AbstractMetadata.azimuth_spacing, 12.5);
        TestUtils.createBand(p, "Amplitude_HH", ProductData.TYPE_FLOAT32, Unit.AMPLITUDE, W, H, true);
        addRangeTiePointGrid(p, OperatorUtils.TPG_SLANT_RANGE_TIME, 5.5e6, 1000.0);   // ns
        addRangeTiePointGrid(p, OperatorUtils.TPG_INCIDENT_ANGLE, 30.0, 2.0);        // degrees
        return p;
    }

    /** A 5 x 5 tie-point grid that varies across range only, unless the product already has it. */
    private static void addRangeTiePointGrid(final Product p, final String name, final double first,
                                             final double stepPerColumn) {
        if (p.getTiePointGrid(name) != null) {
            return;
        }
        final int gw = 5, gh = 5;
        final float[] values = new float[gw * gh];
        for (int j = 0; j < gh; j++) {
            for (int i = 0; i < gw; i++) {
                values[j * gw + i] = (float) (first + i * stepPerColumn);
            }
        }
        p.addTiePointGrid(new TiePointGrid(name, gw, gh, 0.5, 0.5, (W - 1) / (gw - 1.0), (H - 1) / (gh - 1.0), values));
    }
}
