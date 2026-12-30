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
package eu.esa.sar.fex.gpf.oceantools;

import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;
import org.opengis.feature.simple.SimpleFeature;

import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * Unit tests for {@link WindFieldEstimationOp}.
 */
public class TestWindFieldEstimationOp {

    @Test
    public void testSpiCreatesOperator() {
        final WindFieldEstimationOp op = (WindFieldEstimationOp) new WindFieldEstimationOp.Spi().createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = WindFieldEstimationOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("Wind-Field-Estimation", md.alias());
        assertEquals("Radar/SAR Applications/Ocean", md.category());
    }

    private static double cmod5(double v, double cosFI, double incidenceDeg) throws Exception {
        Class<?> cmod5 = null;
        for (Class<?> c : WindFieldEstimationOp.class.getDeclaredClasses()) {
            if (c.getSimpleName().equals("CMOD5")) {
                cmod5 = c;
            }
        }
        assertNotNull(cmod5);
        final Method m = cmod5.getDeclaredMethod("compute", double.class, double.class, double.class);
        m.setAccessible(true);
        return (Double) m.invoke(null, v, cosFI, incidenceDeg);
    }

    /**
     * CMOD5 (Hersbach, Stoffelen and de Haan 2007, JGR 112 C03006, Table 1; ECMWF TM 395) evaluated
     * with the published coefficients, upwind (cos phi = 1). The expected values are the closed-form
     * GMF with c9..c11 = 6.34, 2.57, -2.18. The previous hybrid c9..c11 (6.7329, 2.7541, -2.2918)
     * gave sigma0 0.4-0.8 dB lower, i.e. about +0.6 m/s wind-speed bias on inversion.
     */
    @Test
    public void testCmod5MatchesPublishedCoefficients() throws Exception {
        assertEquals(5.825847e-02, cmod5(10.0, 1.0, 40.0), 1e-7);  // x = 0: gamma = c9
        assertEquals(1.574314e-01, cmod5(10.0, 1.0, 30.0), 1e-6);  // x = -0.4: c10, c11 matter
        assertEquals(4.412607e-01, cmod5(5.0, 1.0, 20.0), 1e-6);
        assertEquals(1.183246e-01, cmod5(15.0, 1.0, 40.0), 1e-6);
    }

    /** A 20 km north-up frame at 100 m with streaks along the given azimuth (degrees clockwise from north). */
    private static Product newStreaks(final double azimuthDeg) throws Exception {
        final int size = 200;
        final double spacing = 100.0;
        final double degrees = spacing / 111320.0;
        final Product p = new Product("streaks", "GRD", size, size);
        p.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, size, size, 0.0, 0.0, degrees, degrees, 0.0, 0.0));
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        abs.setAttributeInt(AbstractMetadata.abs_calibration_flag, 1);
        abs.setAttributeString(AbstractMetadata.MISSION, "SENTINEL-1A");
        abs.setAttributeString(AbstractMetadata.mds1_tx_rx_polar, "VV");
        abs.setAttributeDouble(AbstractMetadata.range_spacing, spacing);
        abs.setAttributeDouble(AbstractMetadata.azimuth_spacing, spacing);

        final double azimuth = Math.toRadians(azimuthDeg);
        final float[] sigma0 = new float[size * size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                final double across = spacing * (x * Math.cos(azimuth) + y * Math.sin(azimuth));
                double streaks = 0.0;
                for (int k = 0; k < 12; k++) {
                    streaks += Math.cos(2.0 * Math.PI * across / (600.0 + 110.0 * k) + k);
                }
                sigma0[y * size + x] = (float) (0.05 * (1.0 + 0.04 * streaks));
            }
        }
        final Band band = new Band("Sigma0_VV", ProductData.TYPE_FLOAT32, size, size);
        band.setUnit(Unit.INTENSITY);
        band.setNoDataValue(0.0);
        band.setNoDataValueUsed(true);
        band.setData(ProductData.createInstance(sigma0));
        p.addBand(band);
        final TiePointGrid incidence = new TiePointGrid("incident_angle", 2, 2, 0.0, 0.0, size, size,
                new float[]{35f, 35f, 35f, 35f});
        incidence.setUnit(Unit.DEGREES);
        p.addTiePointGrid(incidence);
        return p;
    }

    /** The direction lies along the streaks. It is ambiguous by 180 degrees. */
    @Test
    public void testDirectionFollowsStreaks() throws Exception {
        for (double azimuth : new double[]{0, 20, 45, 70, 90, 110, 135, 160}) {
            final WindFieldEstimationOp op = new WindFieldEstimationOp();
            op.setParameterDefaultValues();
            op.setSourceProduct(newStreaks(azimuth));
            final Product target = op.getTargetProduct();
            target.getBand("Sigma0_VV").readPixels(0, 0, 200, 200, new float[200 * 200]);

            final Object[] features = target.getVectorDataGroup().get("WindField").getFeatureCollection().toArray();
            assertEquals(1, features.length);
            final SimpleFeature wind = (SimpleFeature) features[0];
            final double heading = (Double) wind.getAttribute("heading");
            assertEquals("heading, streaks at " + azimuth, 0.0, difference(heading, azimuth), 4.0);

            // the arrow is drawn from (x, y) to (x + dx, y + dy) in pixels, y pointing down
            final double arrow = Math.toDegrees(Math.atan2((Double) wind.getAttribute("dx"), -(Double) wind.getAttribute("dy")));
            assertEquals("arrow, streaks at " + azimuth, 0.0, difference(arrow, azimuth), 4.0);
        }
    }

    private static double difference(final double a, final double b) {
        return Math.abs(((a - b + 90.0) % 180.0 + 180.0) % 180.0 - 90.0);
    }
}
