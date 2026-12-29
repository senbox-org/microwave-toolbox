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
package eu.esa.sar.insar.gpf.coregistration;

import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.OrbitStateVector;
import org.esa.snap.engine_utilities.datamodel.PosVector;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.util.TestUtils;

/**
 * A slant-range scene seen from a satellite that flies north along the Greenwich meridian and looks east.
 * The products have no bands.
 */
final class SyntheticScene {

    static final double NEAR_RANGE = 580000.0;
    static final double RANGE_SPACING = 1.0;
    static final double LINE_TIME = 1e-3;
    static final double ORBIT_RADIUS = 6878137.0;
    static final double ANGULAR_RATE = 7600.0 / ORBIT_RADIUS;   // rad/s
    static final double START_LATITUDE = Math.toRadians(28.0);

    private SyntheticScene() {
    }

    static Product create(final int width, final int height, final double lineTime) throws Exception {
        return create(width, height, lineTime, 0);
    }

    /** @param longitude of the meridian that the satellite flies along, in degrees */
    static Product create(final int width, final int height, final double lineTime, final double longitude) throws Exception {
        return create(width, height, lineTime, longitude, 0);
    }

    /** @param higher metres that the orbit lies above the usual one */
    static Product create(final int width, final int height, final double lineTime, final double longitude,
                          final double higher) throws Exception {
        final double radius = ORBIT_RADIUS + higher;
        final Product product = TestUtils.createProduct("SLC", width, height);
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        final double start = AbstractMetadata.parseUTC("10-MAY-2008 20:30:46.000000").getMJD();
        final double lineTimeDays = lineTime / Constants.secondsInDay;
        absRoot.setAttributeDouble(AbstractMetadata.radar_frequency, 9650.0);
        absRoot.setAttributeUTC(AbstractMetadata.first_line_time, new ProductData.UTC(start));
        absRoot.setAttributeUTC(AbstractMetadata.last_line_time,
                new ProductData.UTC(start + (height - 1) * lineTimeDays));
        absRoot.setAttributeDouble(AbstractMetadata.line_time_interval, lineTime);
        absRoot.setAttributeDouble(AbstractMetadata.pulse_repetition_frequency, 1 / lineTime);
        absRoot.setAttributeDouble(AbstractMetadata.slant_range_to_first_pixel, NEAR_RANGE);
        absRoot.setAttributeDouble(AbstractMetadata.range_spacing, RANGE_SPACING);
        absRoot.setAttributeDouble(AbstractMetadata.azimuth_spacing, 7000 * lineTime);
        absRoot.setAttributeDouble(AbstractMetadata.range_sampling_rate,
                Constants.lightSpeed / (2 * RANGE_SPACING) / 1e6);
        absRoot.setAttributeInt(AbstractMetadata.srgr_flag, 0);
        absRoot.setAttributeInt(AbstractMetadata.num_samples_per_line, width);
        absRoot.setAttributeInt(AbstractMetadata.num_output_lines, height);
        addZeroDopplerCentroid(absRoot, new ProductData.UTC(start));

        final OrbitStateVector[] vectors = new OrbitStateVector[21];
        final double speed = radius * ANGULAR_RATE;
        final double meridian = Math.toRadians(longitude);
        for (int i = 0; i < vectors.length; i++) {
            final double t = i - 10.0;
            final double angle = START_LATITUDE + ANGULAR_RATE * t;
            vectors[i] = new OrbitStateVector(new ProductData.UTC(start + t / Constants.secondsInDay),
                    radius * Math.cos(angle) * Math.cos(meridian), radius * Math.cos(angle) * Math.sin(meridian),
                    radius * Math.sin(angle), -speed * Math.sin(angle) * Math.cos(meridian),
                    -speed * Math.sin(angle) * Math.sin(meridian), speed * Math.cos(angle));
        }
        AbstractMetadata.setOrbitStateVectors(absRoot, vectors);

        final float[] lats = new float[4];
        final float[] lons = new float[4];
        for (int i = 0; i < 4; i++) {
            final double[] point = groundPoint((i % 2) * (width - 1), (i / 2) * (height - 1) * lineTime);
            lats[i] = (float) point[0];
            final double lon = point[1] + longitude;
            lons[i] = (float) (lon > 180 ? lon - 360 : lon);
        }
        product.removeTiePointGrid(product.getTiePointGrid(OperatorUtils.TPG_LATITUDE));
        product.removeTiePointGrid(product.getTiePointGrid(OperatorUtils.TPG_LONGITUDE));
        final TiePointGrid latGrid = new TiePointGrid(OperatorUtils.TPG_LATITUDE, 2, 2, 0.5, 0.5, width - 1, height - 1, lats);
        final TiePointGrid lonGrid = new TiePointGrid(OperatorUtils.TPG_LONGITUDE, 2, 2, 0.5, 0.5, width - 1, height - 1, lons,
                TiePointGrid.DISCONT_AT_180);
        product.addTiePointGrid(latGrid);
        product.addTiePointGrid(lonGrid);
        product.setSceneGeoCoding(new TiePointGeoCoding(latGrid, lonGrid));
        return product;
    }

    private static void addZeroDopplerCentroid(final MetadataElement absRoot, final ProductData.UTC time) {
        final MetadataElement list = new MetadataElement(AbstractMetadata.dop_coef_list + ".1");
        absRoot.getElement(AbstractMetadata.dop_coefficients).addElement(list);
        list.setAttributeUTC(AbstractMetadata.dop_coef_time, time);
        AbstractMetadata.addAbstractedAttribute(list, AbstractMetadata.slant_range_time, ProductData.TYPE_FLOAT64, "ns", "");
        for (int i = 1; i <= 3; i++) {
            final MetadataElement coefficient = new MetadataElement(AbstractMetadata.coefficient + '.' + i);
            list.addElement(coefficient);
            AbstractMetadata.addAbstractedAttribute(coefficient, AbstractMetadata.dop_coef, ProductData.TYPE_FLOAT64, "", "");
        }
    }

    /**
     * Latitude and longitude at height 0 of a pixel, by bisection in longitude and iteration in latitude.
     *
     * @param seconds time since the first line
     */
    static double[] groundPoint(final double pixel, final double seconds) {
        final double angle = START_LATITUDE + ANGULAR_RATE * seconds;
        final double sx = ORBIT_RADIUS * Math.cos(angle), sz = ORBIT_RADIUS * Math.sin(angle);
        double lat = Math.toDegrees(angle), lon = 0;
        final PosVector p = new PosVector();
        for (int n = 0; n < 30; n++) {
            double low = 0, high = 20;
            for (int k = 0; k < 60; k++) {
                lon = 0.5 * (low + high);
                GeoUtils.geo2xyzWGS84(lat, lon, 0, p);
                if (Math.sqrt((p.x - sx) * (p.x - sx) + p.y * p.y + (p.z - sz) * (p.z - sz)) > NEAR_RANGE + pixel * RANGE_SPACING) {
                    high = lon;
                } else {
                    low = lon;
                }
            }
            // distance to the zero-Doppler plane, along the track
            final double along = -(p.x - sx) * Math.sin(angle) + (p.z - sz) * Math.cos(angle);
            lat -= Math.toDegrees(along / 6371000.0);
        }
        return new double[]{lat, lon};
    }
}
