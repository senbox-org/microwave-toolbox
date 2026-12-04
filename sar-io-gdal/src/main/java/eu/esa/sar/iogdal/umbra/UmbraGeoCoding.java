/*
 * Copyright (C) 2026 SkyWatch Space Applications Inc. https://www.skywatch.com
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

import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dataio.gdal.drivers.Dataset;
import org.esa.snap.dataio.gdal.drivers.GDAL;
import org.esa.snap.dataio.gdal.drivers.GDALConst;
import org.geotools.referencing.CRS;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.opengis.referencing.crs.CoordinateReferenceSystem;

import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.io.File;

/**
 * Geocoding of Umbra GEC / MM / CSI GeoTIFFs and SIDD NITFs.
 * <p>
 * These rasters are in the image (slant-to-ground) orientation, not north-up: their GDAL geotransform has non-zero
 * rotation terms (e.g. Port of Antwerp GEC: [4.38394, 3.03e-7, -3.12e-6, 51.28522, -1.96e-6, -1.90e-7]). SNAP's GDAL
 * product reader builds its CrsGeoCoding from the origin and the diagonal terms only, which drops the rotation and
 * misplaces the scene by several kilometres, and gives SIDD NITFs no geocoding at all. The full affine transform is
 * therefore taken from GDAL here.
 */
final class UmbraGeoCoding {

    private UmbraGeoCoding() {
    }

    /** CrsGeoCoding from the raster's full GDAL geotransform, or null if it has no usable georeferencing. */
    static GeoCoding fromGdal(final File raster, final int width, final int height) {
        try (Dataset ds = GDAL.open(raster.getPath(), GDALConst.gaReadonly())) {
            if (ds == null) {
                return null;
            }
            final double[] gt = new double[6];
            ds.getGeoTransform(gt);
            if (gt[1] == 0 && gt[2] == 0 || isDefault(gt)) {
                return null;
            }
            final CoordinateReferenceSystem crs = parseCrs(ds.getProjectionRef());
            if (crs == null) {
                return null;
            }
            return new CrsGeoCoding(crs, new Rectangle(width, height), imageToMap(gt));
        } catch (Throwable t) {
            SystemUtils.LOG.warning("Umbra: cannot build geocoding from " + raster.getName() + ": " + t.getMessage());
            return null;
        }
    }

    /** GDAL: X = gt0 + col*gt1 + row*gt2, Y = gt3 + col*gt4 + row*gt5 (pixel-corner convention, as SNAP's). */
    static AffineTransform imageToMap(final double[] gt) {
        return new AffineTransform(gt[1], gt[4], gt[2], gt[5], gt[0], gt[3]);
    }

    private static boolean isDefault(final double[] gt) {
        return gt[0] == 0 && gt[1] == 1 && gt[2] == 0 && gt[3] == 0 && gt[4] == 0 && gt[5] == 1;
    }

    private static CoordinateReferenceSystem parseCrs(final String wkt) {
        if (wkt == null || wkt.trim().isEmpty()) {
            return null;
        }
        try {
            // as GDALProductReader: GeoTools must not apply the WKT axis order (x stays longitude / easting)
            return CRS.parseWKT(wkt.replaceAll(",?(AXIS\\[\"([A-Za-z]*?)\",[A-Z]*?])", ""));
        } catch (Exception e) {
            final String u = wkt.toUpperCase();
            if (u.startsWith("GEOG") && u.contains("WGS") && u.contains("84")) {
                return DefaultGeographicCRS.WGS84;
            }
            SystemUtils.LOG.warning("Umbra: unsupported CRS " + wkt);
            return null;
        }
    }
}
