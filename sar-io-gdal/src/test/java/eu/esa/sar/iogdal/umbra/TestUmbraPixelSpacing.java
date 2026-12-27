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
package eu.esa.sar.iogdal.umbra;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.geotools.referencing.CRS;
import org.junit.Test;

import java.awt.Rectangle;
import java.awt.geom.AffineTransform;

import static org.junit.Assert.assertEquals;

/** Umbra range/azimuth spacing is the raster's ground pixel spacing, not the resolution (review 2d). */
public class TestUmbraPixelSpacing {

    @Test
    @STTM("SNAP-4412")
    public void spacingOfARotatedUtmRaster() throws Exception {
        // 0.40 m columns, 0.60 m rows, rotated 36 degrees from north (as Umbra's image-orientation rasters)
        final double a = Math.toRadians(36), sx = 0.40, sy = 0.60;
        final AffineTransform imageToMap = new AffineTransform(
                sx * Math.cos(a), -sx * Math.sin(a), sy * Math.sin(a), sy * Math.cos(a), 500000, 4500000);
        final CrsGeoCoding gc = new CrsGeoCoding(CRS.decode("EPSG:32632"), new Rectangle(2000, 1500), imageToMap);

        final double[] spacing = UmbraGeoCoding.groundPixelSpacing(gc, 2000, 1500);
        // UTM scale factor near the central meridian is 0.9996: ground = grid / k
        assertEquals(sx / 0.9996, spacing[0], 2e-4);
        assertEquals(sy / 0.9996, spacing[1], 3e-4);
    }
}
