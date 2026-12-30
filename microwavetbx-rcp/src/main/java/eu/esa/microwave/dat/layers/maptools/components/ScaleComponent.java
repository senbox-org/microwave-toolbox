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

import eu.esa.sar.commons.graphics.GraphicText;
import eu.esa.microwave.dat.layers.ScreenPixelConverter;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.RasterDataNode;
import org.esa.snap.engine_utilities.eo.GeoUtils;

import java.awt.*;

/**
 * map tools scale component
 */
public class ScaleComponent implements MapToolsComponent {

    private final static double marginPct = 0.05;
    private final int margin;
    private final static int tick = 5;
    private final static int h = 3;
    private final double[] pts, vpts;
    private final BasicStroke stroke = new BasicStroke(1);
    private boolean use500k, use100k, use50k, use10k, use5k, use1k;

    public ScaleComponent(final RasterDataNode raster) {
        final int rasterWidth = raster.getRasterWidth();
        final int rasterHeight = raster.getRasterHeight();
        final int thirdWidth = rasterWidth / 3;

        margin = (int) (Math.min(rasterWidth, rasterHeight) * marginPct);
        final int length = 100;
        final GeoCoding geoCoding = raster.getGeoCoding();
        if (geoCoding == null) {
            pts = vpts = null;
            return;
        }
        final PixelPos startPix = new PixelPos(0 + margin, rasterHeight - margin);
        final PixelPos endPix = new PixelPos(margin + length, rasterHeight - margin);
        final GeoPos startGeo = geoCoding.getGeoPos(startPix, null);
        final GeoPos endGeo = geoCoding.getGeoPos(endPix, null);
        if (!isValid(startGeo) || !isValid(endGeo)) { // the corner is outside the geocoding: no scale
            pts = vpts = null;
            return;
        }

        // get heading in x direction
        GeoUtils.DistanceHeading heading = GeoUtils.vincenty_inverse(startGeo, endGeo);
        // get position for 1000m at that heading
        GeoUtils.LatLonHeading LatLon = GeoUtils.vincenty_direct(startGeo, 1000, heading.heading1);
        final PixelPos pix1K = geoCoding.getPixelPos(new GeoPos(LatLon.lat, LatLon.lon), null);
        LatLon = GeoUtils.vincenty_direct(startGeo, 2000, heading.heading1);
        final PixelPos pix2K = geoCoding.getPixelPos(new GeoPos(LatLon.lat, LatLon.lon), null);
        LatLon = GeoUtils.vincenty_direct(startGeo, 3000, heading.heading1);
        final PixelPos pix3K = geoCoding.getPixelPos(new GeoPos(LatLon.lat, LatLon.lon), null);
        LatLon = GeoUtils.vincenty_direct(startGeo, 4000, heading.heading1);
        final PixelPos pix4K = geoCoding.getPixelPos(new GeoPos(LatLon.lat, LatLon.lon), null);
        LatLon = GeoUtils.vincenty_direct(startGeo, 5000, heading.heading1);
        final PixelPos pix5K = geoCoding.getPixelPos(new GeoPos(LatLon.lat, LatLon.lon), null);
        LatLon = GeoUtils.vincenty_direct(startGeo, 10000, heading.heading1);
        final PixelPos pix10K = geoCoding.getPixelPos(new GeoPos(LatLon.lat, LatLon.lon), null);
        LatLon = GeoUtils.vincenty_direct(startGeo, 50000, heading.heading1);
        final PixelPos pix50K = geoCoding.getPixelPos(new GeoPos(LatLon.lat, LatLon.lon), null);
        LatLon = GeoUtils.vincenty_direct(startGeo, 100000, heading.heading1);
        final PixelPos pix100K = geoCoding.getPixelPos(new GeoPos(LatLon.lat, LatLon.lon), null);
        // 500 km: 200 km were measured and labelled 500km
        LatLon = GeoUtils.vincenty_direct(startGeo, 500000, heading.heading1);
        final PixelPos pix500K = geoCoding.getPixelPos(new GeoPos(LatLon.lat, LatLon.lon), null);

        // a mark is shown when it falls in the image (a NaN position, off the geocoding, is not)
        final boolean upTo5k = isValid(pix1K) && isValid(pix2K) && isValid(pix3K) && isValid(pix4K);
        // and right of the start: across the antimeridian a mark came back at negative x
        final double x0 = startPix.getX();
        use1k = upTo(pix1K, x0, rasterWidth);
        use5k = upTo5k && use1k && upTo(pix5K, x0, rasterWidth / 2.0);
        use10k = use5k && upTo(pix10K, x0, thirdWidth);
        use50k = use10k && upTo(pix50K, x0, thirdWidth);
        use100k = use50k && upTo(pix100K, x0, thirdWidth);
        use500k = use100k && upTo(pix500K, x0, thirdWidth);

        pts = new double[]{startPix.getX(), startPix.getY(),
                pix1K.getX(), pix1K.getY(), pix2K.getX(), pix2K.getY(), pix3K.getX(), pix3K.getY(),
                pix4K.getX(), pix4K.getY(), pix5K.getX(), pix5K.getY(),
                pix10K.getX(), pix10K.getY(), pix50K.getX(), pix50K.getY(),
                pix100K.getX(), pix100K.getY(), pix500K.getX(), pix500K.getY()};
        vpts = new double[pts.length];
    }

    private static boolean upTo(final PixelPos p, final double start, final double limit) {
        return isValid(p) && p.getX() > start && p.getX() < limit;
    }

    private static boolean isValid(final GeoPos p) {
        return p != null && p.isValid() && !Double.isNaN(p.getLat()) && !Double.isNaN(p.getLon());
    }

    private static boolean isValid(final PixelPos p) {
        return p != null && !Double.isNaN(p.getX()) && !Double.isNaN(p.getY());
    }

    /** The largest distance marked, in km; 0 when there is no scale. */
    int largestMarkKm() {
        if (pts == null || !use1k) return 0;
        if (use500k) return 500;
        if (use100k) return 100;
        if (use50k) return 50;
        if (use10k) return 10;
        if (use5k) return 5;
        return 1;
    }

    /** The image pixel x of the 500 km mark. */
    double pixelX500km() {
        return pts == null ? Double.NaN : pts[18];
    }

    public void render(final Graphics2D g, final ScreenPixelConverter screenPixel) {
        if (pts == null || !use1k)
            return;
        final Color oldColor = g.getColor();
        final Stroke oldStroke = g.getStroke();
        try {
            draw(g, screenPixel);
        } finally {
            g.setColor(oldColor);
            g.setStroke(oldStroke);
        }
    }

    private void draw(final Graphics2D g, final ScreenPixelConverter screenPixel) {

        screenPixel.pixelToScreen(pts, vpts);
        final Point[] pt = ScreenPixelConverter.arrayToPoints(vpts);

        final int y = pt[0].y;

        g.setStroke(stroke);
        g.setColor(Color.YELLOW);

        //ticks
        g.drawLine(pt[0].x, y - h, pt[0].x, y - h - tick); // 0
        g.drawLine(pt[1].x, y - h, pt[1].x, y - h - tick); // 1
        if (use5k)
            g.drawLine(pt[5].x, y - h, pt[5].x, y - h - tick); // 5
        if (use10k)
            g.drawLine(pt[6].x, y - h, pt[6].x, y - h - tick); // 10
        if (use50k)
            g.drawLine(pt[7].x, y - h, pt[7].x, y - h - tick); // 50
        if (use100k)
            g.drawLine(pt[8].x, y - h, pt[8].x, y - h - tick); // 100
        if (use500k)
            g.drawLine(pt[9].x, y - h, pt[9].x, y - h - tick); // 500

        //labels
        GraphicText.outlineText(g, Color.YELLOW, "1km", pt[1].x + 2, y - h - tick);
        if (use5k)
            GraphicText.outlineText(g, Color.YELLOW, "5km", pt[5].x + 2, y - h - tick);
        if (use10k)
            GraphicText.outlineText(g, Color.YELLOW, "10km", pt[6].x + 2, y - h - tick);
        if (use50k)
            GraphicText.outlineText(g, Color.YELLOW, "50km", pt[7].x + 2, y - h - tick);
        if (use100k)
            GraphicText.outlineText(g, Color.YELLOW, "100km", pt[8].x + 2, y - h - tick);
        if (use500k)
            GraphicText.outlineText(g, Color.YELLOW, "500km", pt[9].x + 2, y - h - tick);

        //fill rects
        g.setColor(Color.BLACK);
        g.fillRect(pt[0].x, y - h, pt[1].x - pt[0].x, h);
        if (use5k) {
            g.fillRect(pt[2].x, y - h, pt[3].x - pt[2].x, h);
            g.fillRect(pt[4].x, y - h, pt[5].x - pt[4].x, h);
        }

        g.setColor(Color.WHITE);
        if (use5k) {
            g.fillRect(pt[1].x, y - h, pt[2].x - pt[1].x, h);
            g.fillRect(pt[3].x, y - h, pt[4].x - pt[3].x, h);
        }
        if (use10k)
            g.fillRect(pt[5].x, y - h, pt[6].x - pt[5].x, h);
        if (use100k)
            g.fillRect(pt[7].x, y - h, pt[8].x - pt[7].x, h);

        g.setColor(Color.YELLOW);
        if (use500k)
            g.drawRect(pt[0].x, y - h, pt[9].x - pt[0].x, h);
        else if (use100k)
            g.drawRect(pt[0].x, y - h, pt[8].x - pt[0].x, h);
        else if (use50k)
            g.drawRect(pt[0].x, y - h, pt[7].x - pt[0].x, h);
        else if (use10k)
            g.drawRect(pt[0].x, y - h, pt[6].x - pt[0].x, h);
        else if (use5k)
            g.drawRect(pt[0].x, y - h, pt[5].x - pt[0].x, h);
        else
            g.drawRect(pt[0].x, y - h, pt[1].x - pt[0].x, h);
    }
}
