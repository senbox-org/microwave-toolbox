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
package eu.esa.microwave.dat.layers.maptools.components;

import eu.esa.microwave.dat.layers.ArrowOverlay;
import eu.esa.microwave.dat.layers.ScreenPixelConverter;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.RasterDataNode;
import org.esa.snap.engine_utilities.eo.GeoUtils;

import java.awt.*;

/**
 * map tools compass component
 */
public class NorthArrowComponent implements MapToolsComponent {

    private ArrowOverlay arrow;
    private PixelPos tail;
    private PixelPos head;

    public NorthArrowComponent(final RasterDataNode raster) {
        final int rasterWidth = raster.getRasterWidth();
        final int rasterHeight = raster.getRasterHeight();
        // from the shorter side: from the diagonal the tail was outside a thin strip
        final int margin = Math.max(1, (int) (0.05 * Math.min(rasterWidth, rasterHeight)));

        final GeoCoding geoCoding = raster.getGeoCoding();
        if (geoCoding == null || !geoCoding.canGetGeoPos() || !geoCoding.canGetPixelPos()) {
            return;
        }

        PixelPos point1 = new PixelPos(margin, margin);
        GeoPos point1Geo = geoCoding.getGeoPos(point1, null);
        final GeoPos centrePointGeo = geoCoding.getGeoPos(new PixelPos(rasterWidth / 2.0, rasterHeight / 2.0), null);
        if (!isValid(centrePointGeo)) {
            return;
        }
        if (!isValid(point1Geo) || !isValid(geoCoding.getPixelPos(
                new GeoPos(centrePointGeo.getLat(), point1Geo.getLon()), null))) {
            // the corner's meridian leaves the raster: the tail goes on the centre's meridian, at the corner's
            // latitude. Its geo position is taken again: the corner's was kept, and the arrow started at a point
            // that was not the tail.
            if (!isValid(point1Geo)) {
                return;
            }
            point1 = geoCoding.getPixelPos(new GeoPos(point1Geo.getLat(), centrePointGeo.getLon()), null);
            if (!isValid(point1)) {
                return;
            }
            point1Geo = geoCoding.getGeoPos(point1, null);
            if (!isValid(point1Geo)) {
                return;
            }
        }

        // the length: half a margin of the image, in metres
        final GeoPos x5Geo = geoCoding.getGeoPos(new PixelPos(point1.x + margin * 0.5, point1.y), null);
        if (!isValid(x5Geo)) {
            return;
        }
        final GeoUtils.DistanceHeading dist = GeoUtils.vincenty_inverse(point1Geo, x5Geo);
        if (!(dist.distance > 0)) {
            return;
        }

        // the arrow head is the point due north of the tail (heading 0 degrees); projected back to pixels it gives the
        // direction of north in the image.
        final GeoUtils.LatLonHeading coord = GeoUtils.vincenty_direct(point1Geo, dist.distance, 0.0);
        final PixelPos point3 = geoCoding.getPixelPos(new GeoPos(coord.lat, coord.lon), null);
        if (!isValid(point3)) {
            return; // north of the tail is outside the geocoding (a pole, a strip)
        }

        tail = point1;
        head = point3;
        arrow = new ArrowOverlay((int) tail.getX(), (int) tail.getY(), (int) head.getX(), (int) head.getY());
        arrow.setText("N");
    }

    private static boolean isValid(final GeoPos p) {
        return p != null && p.isValid() && !Double.isNaN(p.getLat()) && !Double.isNaN(p.getLon());
    }

    private static boolean isValid(final PixelPos p) {
        return p != null && p.isValid() && !Double.isNaN(p.getX()) && !Double.isNaN(p.getY());
    }

    /** the arrow's tail and head in image pixels (null without geocoding) */
    PixelPos getTail() {
        return tail;
    }

    PixelPos getHead() {
        return head;
    }

    public void render(final Graphics2D g, final ScreenPixelConverter screenPixel) {
        if (arrow == null)
            return;

        arrow.drawArrow(g, screenPixel);
    }
}
